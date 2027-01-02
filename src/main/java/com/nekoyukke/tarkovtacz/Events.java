package com.nekoyukke.tarkovtacz;

import com.mojang.brigadier.arguments.*;
import com.nekoyukke.tarkovtacz.grid.*;
import com.nekoyukke.tarkovtacz.gun.*;
import com.nekoyukke.tarkovtacz.item.*;
import com.nekoyukke.tarkovtacz.health.BodyHealth;
import com.nekoyukke.tarkovtacz.player.PlayerData;
import com.nekoyukke.tarkovtacz.player.Loadout;
import com.nekoyukke.tarkovtacz.player.StashMail;
import com.nekoyukke.tarkovtacz.weight.Weights;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.event.common.*;
import com.tacz.guns.api.item.*;
import com.tacz.guns.resource.index.CommonGunIndex;
import com.tacz.guns.resource.pojo.data.gun.FeedType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.*;
import net.minecraft.world.effect.*;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.*;
import net.minecraftforge.event.entity.living.*;
import net.minecraftforge.event.entity.player.*;
import net.minecraftforge.eventbus.api.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class Events {
    private Events() {}
    private record SlotAmmo(String ammoId, AmmoType type, String ammoTypeId, int count, boolean box) {}
    private record Snapshot(ItemStack gun, String gunId, int totalBefore, List<GunState.Round> queueBefore, Map<String, SlotAmmo> slots) {}
    private record MagTask(ItemStack gun, String gunId, long finishTick, long startTick, boolean fast) {}
    private record ClearTask(ItemStack gun, String jam, long finishTick) {}
    private record InternalTask(ItemStack gun, String gunId, long finishTick) {}
    private record Fired(AmmoType type, String ammoTypeId, String ammoId, String gunId, long tick, boolean named) {}
    private static final Map<UUID, Snapshot> SNAPSHOTS = new ConcurrentHashMap<>();
    private static final Map<UUID, MagTask> MAG_TASKS = new ConcurrentHashMap<>();
    private static final Map<UUID, ClearTask> CLEAR_TASKS = new ConcurrentHashMap<>();
    private static final Map<UUID, InternalTask> INTERNAL_TASKS = new ConcurrentHashMap<>();
    private static final Map<UUID, java.util.ArrayDeque<Fired>> LAST_FIRED = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> SHOT_COUNTER = new ConcurrentHashMap<>();
    private static final Random RNG = new Random();
    // Task timing uses a server-global tick counter, not per-dimension gameTime
    // (dimensions can drift after /time set, which would shift completion).
    private static volatile long SERVER_TICKS = 0;
    private static long now() { return SERVER_TICKS; }
    private record MobJam(ItemStack gun, long finishTick) {}
    private static final Map<UUID, MobJam> MOB_JAM_CLEAR = new ConcurrentHashMap<>();
    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent e) {
        if (e.phase != TickEvent.Phase.END) return;
        SERVER_TICKS++;
        long now = SERVER_TICKS;
        MOB_JAM_CLEAR.entrySet().removeIf(en -> {
            if (now < en.getValue().finishTick()) return false;
            // Only auto-clear while the same mob still holds the gun:
            // a player who looted it must clear the jam themselves.
            var server = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
            net.minecraft.world.entity.Entity holder = null;
            if (server != null)
                for (var level : server.getAllLevels()) {
                    holder = level.getEntity(en.getKey());
                    if (holder != null) break;
                }
            if (holder == null) return now > en.getValue().finishTick() + 1200; // unloaded: wait, bounded
            if (holder instanceof LivingEntity living
                    && !(holder instanceof Player)
                    && living.getMainHandItem() == en.getValue().gun())
                GunState.setJam(en.getValue().gun(), null); // mobs cannot clear jams: auto-clear
            return true;
        });
        if (now % 200 == 0) LAST_FIRED.values().forEach(q -> q.removeIf(f -> now - f.tick() > 200));
    }
    private static boolean jamEnabled(Profile prof) {
        return Config.ENABLE_JAM.get() && prof != null && prof.jam;
    }
    private static boolean typesEnabled(Profile prof) {
        return Config.ENABLE_AMMO_TYPES.get() && prof != null && prof.ammoTypes;
    }

    private static boolean serverPlayer(LivingEntity e) { return e instanceof ServerPlayer; }
    private static String gunIdOf(ItemStack s) { IGun g = IGun.getIGunOrNull(s); return g == null ? "" : g.getGunId(s).toString(); }
    private static String caliberOf(ItemStack gun) {
        return TarkovTacz.indexOf(gun).map(i -> String.valueOf(i.getGunData().getAmmoId())).orElse(null);
    }
    private static Profile profileByGunId(String gunId) {
        ResourceLocation id = ResourceLocation.tryParse(gunId);
        if (id == null) return null;
        return TimelessAPI.getCommonGunIndex(id).map(idx -> {
            String feed = idx.getGunData().getReloadData().getType() == FeedType.MAGAZINE ? "magazine" : "internal";
            if (!Config.ENABLE_MAGAZINES.get()) feed = "internal";
            return Profile.resolve(gunId, id.getPath(),
                idx.getGunData().getAmmoId() == null ? null : idx.getGunData().getAmmoId().toString(), feed,
                idx.getType());
        }).orElseGet(() -> Profile.resolve(gunId, id.getPath(), null, "internal"));
    }

    private static boolean explosive(ItemStack gun, Profile prof) {
        return (prof != null && prof.explosive) || GunState.isExplosiveCaliber(caliberOf(gun));
    }
    /** Detect an external Arcana ammo-type switch and clear stale queue/mag
     *  state (Arcana returns the loaded rounds on switch, so the old queue no
     *  longer describes the gun). No-op when the selection is not readable. */
    private static void checkArcanaSwitch(ItemStack gun) {
        if (IGun.getIGunOrNull(gun) == null) return;
        String base = caliberOf(gun);
        if (base == null) return;
        String current = ArcanaCompat.currentAmmoId(gun, base);
        if (current == null) return;
        String last = ArcanaCompat.lastSeen(gun);
        if (current.equals(last)) return;
        // First sighting also validates: a pre-existing mismatch (login,
        // pickup) must not freeze stale queue/mag state until next switch.
        int total = TarkovTacz.totalRounds(gun);
        List<GunState.Round> q = GunState.queue(gun);
        boolean queueMatches = !q.isEmpty() && q.get(0).ammoId().equals(current);
        if (!queueMatches) {
            GunState.setQueueExact(gun, GunState.resync(List.of(), total, current));
            GunState.tag(gun).remove("magFamily");
            GunState.tag(gun).remove("magCapacity");
            GunState.tag(gun).putBoolean("checked", false);
        }
        ArcanaCompat.remember(gun, current);
    }

    // ---------- reload ----------
    /**
     * Entry point for the client reload-key packet. TaCZ's own reload path
     * refuses to start when the player carries no loose ammo (canReload checks
     * inventory ammo / ammo box), so magazine-only players never reach
     * GunReloadEvent. The client detects the key, plays the animation, and
     * asks the server here; all validation still happens in onReload.
     */
    private static final Map<UUID, Long> LAST_MAG_PACKET = new ConcurrentHashMap<>();
    public static void requestMagReload(ServerPlayer player) {
        if (!player.isAlive() || player.isSpectator() || player.containerMenu != player.inventoryMenu) return;
        long now = now();
        Long last = LAST_MAG_PACKET.get(player.getUUID());
        if (last != null && now - last < 5) return; // packet spam guard
        LAST_MAG_PACKET.put(player.getUUID(), now);
        handleReload(player, player.getMainHandItem(), () -> {}, true);
    }
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onReload(GunReloadEvent e) {
        if (e.getLogicalSide().isClient() || !(e.getEntity() instanceof ServerPlayer player)) return;
        handleReload(player, e.getGunItemStack(), () -> e.setCanceled(true), false);
    }
    private static void handleReload(ServerPlayer player, ItemStack gun, Runnable cancel, boolean viaPacket) {
        Profile prof = TarkovTacz.profileOf(gun);
        if (prof == null || !prof.enabled) return;
        checkArcanaSwitch(gun);
        if (jamEnabled(prof) && GunState.jam(gun) != null) { cancel.run(); msg(player, "msg.tarkovtacz.jammed"); return; }
        CHECK_TASKS.remove(player.getUUID()); // reload supersedes mag check
        if (CLEAR_TASKS.containsKey(player.getUUID()) || INTERNAL_TASKS.containsKey(player.getUUID())) {
            cancel.run(); return;
        }
        MagTask existing = MAG_TASKS.get(player.getUUID());
        if (existing != null) {
            cancel.run();
            if (existing.gun() != gun) return; // reloading another gun: do not fast-toggle its task
            long now0 = now();
            if (!existing.fast() && now0 - existing.startTick() >= 10) { // double-tap: faster, old mag dropped
                long now = now0;
                long remaining = Math.max(1, existing.finishTick() - now);
                MAG_TASKS.put(player.getUUID(), new MagTask(existing.gun(), existing.gunId(),
                    now + Math.max(1, Math.round(remaining * Config.FAST_RELOAD_FACTOR.get())), existing.startTick(), true));
                msg(player, "msg.tarkovtacz.fast_reload");
            }
            return;
        }
        boolean magazineFeed = Config.ENABLE_MAGAZINES.get() && prof.magazine && "magazine".equals(prof.feed)
            && !player.getAbilities().instabuild && !explosive(gun, prof);
        if (magazineFeed) {
            ItemStack candidate = findMagazine(player, gun, prof, false);
            if (candidate.isEmpty() && !Config.MAG_FALLBACK_LOOSE.get()) {
                cancel.run();
                msg(player, "msg.tarkovtacz.no_magazine", prof.family);
                return;
            }
            if (!candidate.isEmpty()) {
                // swapping to a magazine with no more rounds than the current one is pointless
                int currentMagRounds = Math.max(0, TarkovTacz.totalRounds(gun)
                    - TarkovTacz.chamberRounds(gun));
                if (GunState.queue(candidate).size() <= currentMagRounds) {
                    cancel.run();
                    msg(player, "msg.tarkovtacz.no_better_magazine");
                    return;
                }
                cancel.run();
                double seconds = TarkovTacz.indexOf(gun).map(i -> {
                    var feed = i.getGunData().getReloadData().getFeed();
                    return (double) (TarkovTacz.totalRounds(gun) == 0 ? feed.getEmptyTime() : feed.getTacticalTime());
                }).orElse(2.0);
                int cap = GunState.magCapacity(candidate);
                double capFactor = cap >= 100 ? 1.6 : cap >= 60 ? 1.3 : cap >= 40 ? 1.1 : 1.0;
                long ticks = reloadTicks(seconds, prof.reloadMul * capFactor * armReloadFactor(player));
                long now = now();
                MAG_TASKS.put(player.getUUID(), new MagTask(gun, gunIdOf(gun), now + ticks, now, false));
                player.level().playSound(null, player.blockPosition(), SoundEvents.CROSSBOW_LOADING_START, SoundSource.PLAYERS, 0.6f, 0.8f);
                return;
            }
        }
        if (viaPacket && !explosive(gun, prof) && !player.getAbilities().instabuild) {
            // TaCZ never started this reload (its canReload cannot see
            // pocket/container loose ammo), so run our own timed reload
            // consuming from every loose-ammo location. Also covers
            // magazine-feed fallback-to-loose with only stored ammo.
            if (INTERNAL_TASKS.containsKey(player.getUUID())) return;
            String caliberKey = AmmoTypes.canonicalCaliber(caliberOf(gun));
            if (TarkovTacz.findLooseAmmoByCaliber(player, caliberKey) == null) return;
            double seconds = TarkovTacz.indexOf(gun).map(i -> {
                var feed = i.getGunData().getReloadData().getFeed();
                return (double) (TarkovTacz.totalRounds(gun) == 0 ? feed.getEmptyTime() : feed.getTacticalTime());
            }).orElse(2.0);
            long ticks = reloadTicks(seconds, prof.reloadMul * armReloadFactor(player));
            INTERNAL_TASKS.put(player.getUUID(), new InternalTask(gun, gunIdOf(gun), now() + ticks));
            player.level().playSound(null, player.blockPosition(), SoundEvents.CROSSBOW_LOADING_START, SoundSource.PLAYERS, 0.6f, 0.8f);
            return;
        }
        // internal feed: snapshot inventory ammo for queue reconstruction at finish.
        // Slot -1 is the offhand (TaCZ may consume from there); the gun stack
        // identity is kept so the queue cannot land on a second gun of same type.
        if (explosive(gun, prof)) { SNAPSHOTS.remove(player.getUUID()); return; }
        SNAPSHOTS.put(player.getUUID(), new Snapshot(gun, gunIdOf(gun), TarkovTacz.totalRounds(gun),
            GunState.resync(GunState.queue(gun), TarkovTacz.totalRounds(gun), caliberOf(gun)),
            snapshotSlots(player, gun)));
    }

    /** Reload duration clamped: gunpack seconds / config multipliers at
     *  extremes must not overflow into an instant (or never) reload. */
    /** Internal-feed capacity ceiling (v1.7.0): base tube/bolt capacity
     *  plus chamber; with extended-mag attachments allowed, the largest
     *  extended amount is the ceiling instead. The in-gun state must
     *  never exceed this, whatever path loaded it. */
    static int internalCapTotal(int baseCap, int extendedMax, boolean disableExtended, int chamber) {
        int cap = Math.max(0, baseCap);
        if (!disableExtended) cap = Math.max(cap, Math.max(0, extendedMax));
        return cap + Math.max(0, Math.min(1, chamber));
    }
    private static int internalCapTotal(ItemStack gun, int total) {
        int baseCap = TarkovTacz.indexOf(gun).map(i -> i.getGunData().getAmmoAmount()).orElse(total);
        int extMax = TarkovTacz.indexOf(gun).map(i -> {
            int[] ext = i.getGunData().getExtendedMagAmmoAmount();
            int m = 0;
            if (ext != null) for (int v : ext) m = Math.max(m, v);
            return m;
        }).orElse(0);
        return internalCapTotal(baseCap, extMax,
            Config.DISABLE_EXTENDED_MAG_ATTACHMENT.get(), TarkovTacz.chamberRounds(gun));
    }
    static long reloadTicks(double seconds, double mul) {
        double t = seconds * 20 * mul;
        if (Double.isNaN(t) || t <= 0) return 40;
        return Math.max(10, Math.min(12000, Math.round(t)));
    }
    private static void completeInternalReload(ServerPlayer player, InternalTask task) {
        if (!player.isAlive() || player.isSpectator() || player.getAbilities().instabuild
                || player.containerMenu != player.inventoryMenu) return;
        ItemStack gun = task.gun();
        Profile prof = TarkovTacz.profileOf(gun);
        if (prof == null || !prof.enabled || explosive(gun, prof)) return;
        int total = TarkovTacz.totalRounds(gun);
        int capTotal = "magazine".equals(prof.feed)
            ? TarkovTacz.standardCapacity(gun) + (total > 0 ? TarkovTacz.chamberRounds(gun) : 0)
            : internalCapTotal(gun, total);
        if (!"magazine".equals(prof.feed) && total > capTotal) {
            trimOverCapacity(player, gun); // state above capacity: return excess, load nothing
            return;
        }
        int need = Math.max(0, capTotal - total);
        String caliberKey = AmmoTypes.canonicalCaliber(caliberOf(gun));
        List<GunState.Round> queue = GunState.resync(GunState.queue(gun), total, caliberOf(gun));
        java.util.List<GunState.Round> rounds =
            TarkovTacz.consumeLooseRounds(player, caliberKey, need);
        queue.addAll(rounds);
        int loaded = rounds.size();
        if (loaded == 0) { msg(player, "msg.tarkovtacz.no_loose_ammo"); return; }
        GunState.setQueue(gun, queue);
        TarkovTacz.syncCounts(gun, total + loaded);
        GunState.tag(gun).putBoolean("checked", false);
        player.level().playSound(null, player.blockPosition(), SoundEvents.CROSSBOW_LOADING_END, SoundSource.PLAYERS, 0.7f, 0.9f);
        player.getInventory().setChanged();
        syncStatus(player);
    }
    /** Aggregate loose-ammo counts by round identity across every
     *  location the player controls. Slot-based snapshots fabricated
     *  consumed types when stacks moved between slots during reload;
     *  aggregate diff only sees rounds actually leaving the player. */
    private static Map<String, SlotAmmo> snapshotSlots(ServerPlayer player, ItemStack gun) {
        Map<String, SlotAmmo> out = new LinkedHashMap<>();
        List<ItemStack> stacks = new ArrayList<>(player.getInventory().items);
        stacks.add(player.getOffhandItem());
        stacks.add(player.containerMenu.getCarried());
        if (Loadout.overhaulEnabled()) stacks.addAll(Loadout.pocketContents(player));
        for (ItemStack worn : PlayerData.equippedStacks(player))
            if (worn.getItem() instanceof ContainerItem ci && !ci.secure)
                for (var pl : GridStore.load(worn)) stacks.add(pl.stack);
        List<ItemStack> carried = new ArrayList<>(player.getInventory().items);
        carried.add(player.getOffhandItem());
        for (ItemStack c : carried)
            if (c.getItem() instanceof ContainerItem ci && !ci.secure)
                for (var pl : GridStore.load(c)) stacks.add(pl.stack);
        for (ItemStack s : stacks) {
            if (s == null || s.isEmpty()) continue;
            IAmmo a = IAmmo.getIAmmoOrNull(s);
            if (a != null && a.isAmmoOfGun(gun, s)) {
                String ammoId = String.valueOf(a.getAmmoId(s));
                String defId = GunState.ammoDefOf(s, ammoId).id();
                String key = ammoId + "|" + defId;
                out.merge(key, new SlotAmmo(ammoId, GunState.ammoTypeOf(s), defId, s.getCount(), false),
                    (x, y) -> new SlotAmmo(x.ammoId(), x.type(), x.ammoTypeId(), x.count() + y.count(), false));
            }
            if (s.getItem() instanceof IAmmoBox box && box.isAmmoBoxOfGun(gun, s)) {
                String ammoId = String.valueOf(box.getAmmoId(s));
                String defId = AmmoTypes.representative(ammoId, AmmoType.FMJ).id();
                String key = ammoId + "|" + defId;
                out.merge(key, new SlotAmmo(ammoId, AmmoType.FMJ, defId, box.getAmmoCount(s), true),
                    (x, y) -> new SlotAmmo(x.ammoId(), x.type(), x.ammoTypeId(), x.count() + y.count(), x.box()));
            }
        }
        return out;
    }
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onFinishReload(GunFinishReloadEvent e) {
        if (e.getLogicalSide().isClient() || !(e.getEntity() instanceof ServerPlayer player)) return;
        ItemStack gun = e.getGunItemStack();
        Profile prof = TarkovTacz.profileOf(gun);
        if (prof == null || !prof.enabled) { SNAPSHOTS.remove(player.getUUID()); return; }
        if (explosive(gun, prof)) {
            SNAPSHOTS.remove(player.getUUID());
            GunState.setQueueExact(gun, List.of()); // grenade/rocket: no def queue at all
            return;
        }
        Snapshot snap = SNAPSHOTS.get(player.getUUID());
        boolean typesEnabled = typesEnabled(prof);
        List<GunState.Round> queue;
        if (!typesEnabled || snap == null || snap.gun() != gun || !snap.gunId().equals(gunIdOf(gun))) {
            SNAPSHOTS.remove(player.getUUID());
            queue = GunState.resync(GunState.queue(gun), TarkovTacz.totalRounds(gun), caliberOf(gun));
        } else {
            List<GunState.Round> consumed = new ArrayList<>();
            Map<String, SlotAmmo> nowSlots = snapshotSlots(player, gun);
            for (Map.Entry<String, SlotAmmo> en : snap.slots().entrySet()) {
                SlotAmmo before = en.getValue();
                SlotAmmo nowAmmo = nowSlots.get(en.getKey());
                int nowCount = nowAmmo == null ? 0 : nowAmmo.count();
                for (int i = 0; i < Math.max(0, before.count() - nowCount); i++)
                    consumed.add(new GunState.Round(before.ammoId(), before.type(), before.ammoTypeId()));
            }
            queue = new ArrayList<>(snap.queueBefore());
            queue.addAll(consumed);
        }
        int total = TarkovTacz.totalRounds(gun);
        boolean internalFeed = !"magazine".equals(prof.feed);
        // Capacity ceiling (v1.7.0): internal-feed state never exceeds
        // its capacity (base, or largest extended amount when extended
        // attachments are allowed); magazine-fed guns are capped at
        // standard capacity only while extended attachments are
        // neutralized. Applies even when ammo types are disabled;
        // excess rounds are returned, never deleted.
        if (internalFeed || Config.DISABLE_EXTENDED_MAG_ATTACHMENT.get()) {
            int capTotal = internalFeed ? internalCapTotal(gun, total)
                : TarkovTacz.standardCapacity(gun) + TarkovTacz.chamberRounds(gun);
            if (total > capTotal) {
                List<GunState.Round> full = GunState.resync(queue, total, caliberOf(gun));
                List<GunState.Round> excess = new ArrayList<>(full.subList(capTotal, full.size()));
                excess.addAll(GunState.drainOverflow(gun)); // crafted over-queue: return, never truncate
                Map<String, Integer> grouped = new LinkedHashMap<>();
                for (GunState.Round r : excess) grouped.merge(r.encode(), 1, Integer::sum);
                grouped.forEach((k, n) -> { GunState.Round r = GunState.Round.decode(k); giveOrOverflow(player, TarkovTacz.makeAmmoDef(r.ammoId(), r.def(), n)); });
                queue = new ArrayList<>(full.subList(0, capTotal));
                TarkovTacz.syncCounts(gun, capTotal);
                total = capTotal;
            }
        }
        // Internal-feed combined reload (v1.7.0): TaCZ's own reload only
        // sees inventory loose ammo, so one reload action tops up from
        // pockets/worn/carried containers too instead of needing a
        // second press for the stored remainder. Capped at capacity.
        if (internalFeed && !player.getAbilities().instabuild) {
            int capTotal = internalCapTotal(gun, total);
            if (total < capTotal) {
                List<GunState.Round> extra = TarkovTacz.consumeLooseRounds(player,
                    AmmoTypes.canonicalCaliber(caliberOf(gun)), capTotal - total);
                if (!extra.isEmpty()) {
                    queue = GunState.resync(queue, total, caliberOf(gun));
                    queue.addAll(extra);
                    total += extra.size();
                    TarkovTacz.syncCounts(gun, total);
                    player.getInventory().setChanged();
                }
            }
        }
        List<GunState.Round> finalQueue = GunState.resync(queue, total, caliberOf(gun));
        GunState.setQueue(gun, finalQueue);
        // Shell-by-shell reloads may fire finish per shell: keep the snapshot
        // (refreshed) while the gun is below capacity and matching ammo remains,
        // so later shells keep their def instead of padding FMJ. The next
        // GunReloadEvent overwrites it; death/logout cleanup removes it.
        if (typesEnabled && snap != null && snap.gun() == gun) {
            int capTotal = "magazine".equals(prof.feed)
                ? TarkovTacz.standardCapacity(gun) + TarkovTacz.chamberRounds(gun)
                : internalCapTotal(gun, total);
            Map<String, SlotAmmo> remaining = snapshotSlots(player, gun);
            if (total < capTotal && !remaining.isEmpty())
                SNAPSHOTS.put(player.getUUID(), new Snapshot(gun, snap.gunId(), total, finalQueue, remaining));
            else SNAPSHOTS.remove(player.getUUID());
        }
    }

    /** Find best fitting magazine (fullest) across the configured search
     *  scope (inventory + carried/equipped containers). Snapshot only. */
    static ItemStack findMagazine(ServerPlayer player, ItemStack gun, Profile prof, boolean allowEmpty) {
        return MagSearch.findBest(player, gun, prof, allowEmpty)
            .map(c -> c.snapshot()).orElse(ItemStack.EMPTY);
    }
    private static void returnMagazine(ServerPlayer player, ItemStack mag) {
        MagSearch.returnMagazine(player, mag);
    }
    private static int currentMagRounds(ItemStack gun) {
        IGun g = IGun.getIGunOrNull(gun);
        return Math.max(0, TarkovTacz.totalRounds(gun) - TarkovTacz.chamberRounds(gun));
    }
    private static void completeMagSwap(ServerPlayer player, MagTask task) {
        if (!player.isAlive() || player.isSpectator() || player.getAbilities().instabuild
                || player.containerMenu != player.inventoryMenu) return;
        ItemStack gun = task.gun();
        Profile prof = TarkovTacz.profileOf(gun);
        if (prof == null || !prof.enabled) return;
        var candOpt = MagSearch.findBest(player, gun, prof, false);
        if (candOpt.isEmpty()) { msg(player, "msg.tarkovtacz.no_magazine", prof.family); return; }
        MagSearch.Candidate candRef = candOpt.get();
        ItemStack candidate = candRef.snapshot();
        // Re-validate at completion: state may have changed during the swap timer.
        if (GunState.queue(candidate).size() <= currentMagRounds(gun)) {
            msg(player, "msg.tarkovtacz.no_better_magazine"); return;
        }
        if (GunState.magCapacity(candidate) > prof.capFor(prof.family)) {
            msg(player, "msg.tarkovtacz.mag_over_capacity", prof.capFor(prof.family)); return;
        }
        boolean willReturnOld = !GunState.magFamilyInGun(gun).isEmpty() || currentMagRounds(gun) > 0;
        // Judge return space by the OLD magazine's real family/capacity
        // (its footprint), not the incoming magazine's.
        String oldFamPre = GunState.magFamilyInGun(gun).isEmpty() ? prof.family : GunState.magFamilyInGun(gun);
        // Actual old magazine capacity is max(rounds inside, capped stored
        // capacity); estimate with the same formula (overflow included) so
        // the footprint judged here matches the magazine returned below.
        int oldRoundsEst = currentMagRounds(gun) + GunState.overflowSize(gun);
        int oldCapPre = Math.max(1, Math.max(oldRoundsEst,
            Math.min(GunState.magCapacityInGun(gun), prof.capFor(oldFamPre))));
        boolean spaceAfterExtract = MagSearch.hasReturnSpace(player,
            TarkovTacz.makeMagazine(oldFamPre, oldCapPre),
            MagSearch.Scope.fromConfig(), candRef);
        if (willReturnOld && !task.fast() && !Config.DROP_OLD_MAG_IF_FULL.get() && !spaceAfterExtract) {
            msg(player, "msg.tarkovtacz.no_space_old_mag"); return; // abort: nothing moved
        }
        ItemStack newMag = MagSearch.extract(player, candRef);
        if (newMag.isEmpty()) return; // vanished/changed: abort, nothing lost
        int total = TarkovTacz.totalRounds(gun);
        List<GunState.Round> oldQueue = GunState.resync(GunState.queue(gun), total, caliberOf(gun));
        IGun iGun = IGun.getIGunOrNull(gun);
        boolean barrel = TarkovTacz.chamberRounds(gun) > 0 && total > 0;
        List<GunState.Round> oldMagQueue = new ArrayList<>(
            barrel && !oldQueue.isEmpty() ? oldQueue.subList(1, oldQueue.size()) : oldQueue);
        oldMagQueue.addAll(GunState.drainOverflow(gun)); // over-queue rounds stay with the old magazine
        String oldFamily = GunState.magFamilyInGun(gun);
        if (!oldFamily.isEmpty() || !oldMagQueue.isEmpty()) {
            String oldFam = oldFamily.isEmpty() ? prof.family : oldFamily;
            // Clamp regenerated capacity to the family/profile cap (NBT must not
            // resurrect an over-cap magazine), but never below the rounds inside.
            int oldCap = Math.max(oldMagQueue.size(),
                Math.min(GunState.magCapacityInGun(gun), prof.capFor(oldFam)));
            ItemStack oldMag = TarkovTacz.makeMagazine(oldFam, Math.max(1, oldCap));
            GunState.setQueue(oldMag, oldMagQueue);
            if (!oldMagQueue.isEmpty()) GunState.tag(oldMag).putString("ammoId", oldMagQueue.get(0).ammoId());
            GunState.setCondition(oldMag, GunState.magConditionInGun(gun));
            GunState.tag(oldMag).putBoolean("checked", false);
            if (task.fast()) {
                GunState.setCondition(oldMag, GunState.condition(oldMag) - Config.DROPPED_MAG_CONDITION_DAMAGE.get());
                ItemEntity dropped = player.drop(oldMag, false);
                if (dropped != null) dropped.setPickUpDelay(Config.DROPPED_MAG_PICKUP_DELAY.get());
            } else returnMagazine(player, oldMag);
        }
        List<GunState.Round> newMagQueue = GunState.queue(newMag);
        List<GunState.Round> newOverflow = GunState.drainOverflow(newMag);
        if (newMagQueue.size() > GunState.magCapacity(newMag) || !newOverflow.isEmpty()) {
            // Overfilled magazine (NBT): excess rounds return as loose ammo, not lost.
            List<GunState.Round> excess = new ArrayList<>(
                newMagQueue.subList(Math.min(GunState.magCapacity(newMag), newMagQueue.size()), newMagQueue.size()));
            excess.addAll(newOverflow);
            Map<String, Integer> grouped = new LinkedHashMap<>();
            for (GunState.Round r : excess) grouped.merge(r.encode(), 1, Integer::sum);
            grouped.forEach((k, n) -> { GunState.Round r = GunState.Round.decode(k);
                giveOrOverflow(player, TarkovTacz.makeAmmoDef(r.ammoId(), r.def(), n)); });
            newMagQueue = new ArrayList<>(newMagQueue.subList(0, GunState.magCapacity(newMag)));
        }
        List<GunState.Round> newQueue = new ArrayList<>();
        if (barrel && !oldQueue.isEmpty()) newQueue.add(oldQueue.get(0));
        newQueue.addAll(newMagQueue);
        GunState.setQueue(gun, newQueue);
        // Point Arcana's selection at the head round so its bullet data matches
        // the magazine; if the stored entry cannot be identified, leave it and
        // remember the observed selection (no false switch detection later).
        if (!newQueue.isEmpty()) {
            String base = caliberOf(gun);
            String observed = base == null ? null : ArcanaCompat.currentAmmoId(gun, base);
            boolean written = observed != null
                && ArcanaCompat.writeCurrentAmmoId(gun, observed, newQueue.get(0).ammoId());
            ArcanaCompat.remember(gun, written ? newQueue.get(0).ammoId() : observed);
        }
        GunState.tag(gun).putString("magFamily", GunState.magFamily(newMag));
        GunState.tag(gun).putInt("magCapacity", GunState.magCapacity(newMag));
        GunState.tag(gun).putDouble("magCondition", GunState.condition(newMag));
        GunState.tag(gun).putBoolean("checked", false);
        TarkovTacz.syncCounts(gun, newQueue.size());
        player.level().playSound(null, player.blockPosition(), SoundEvents.CROSSBOW_LOADING_END, SoundSource.PLAYERS, 0.7f, 0.9f);
        msg(player, "msg.tarkovtacz.mag_swapped", newMagQueue.size());
        player.getInventory().setChanged();
        syncStatus(player); // worn-container contents changed: client reload detection must see it
    }

    // ---------- firing / jam ----------
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onFire(GunFireEvent e) {
        if (e.getLogicalSide().isClient()) return;
        ItemStack gun = e.getGunItemStack();
        Profile prof = TarkovTacz.profileOf(gun);
        if (prof == null || !prof.enabled) return;
        LivingEntity shooter = e.getShooter();
        if (shooter instanceof ServerPlayer sp) {
            MagTask task = MAG_TASKS.get(sp.getUUID());
            if (task != null && task.gun() == gun) { e.setCanceled(true); return; } // hands are busy swapping mags
            InternalTask internal = INTERNAL_TASKS.get(sp.getUUID());
            if (internal != null && internal.gun() == gun) { e.setCanceled(true); return; }
        }
        if (jamEnabled(prof) && GunState.jam(gun) != null) {
            e.setCanceled(true);
            if (shooter instanceof ServerPlayer p) { msg(p, "msg.tarkovtacz.jammed"); click(p); }
            else if (shooter != null) MOB_JAM_CLEAR.putIfAbsent(shooter.getUUID(),
                new MobJam(gun, now() + 60)); // pre-existing mob jam: auto-clear
            return;
        }
        if (shooter instanceof ServerPlayer) checkArcanaSwitch(gun);
        if (!jamEnabled(prof)) return;
        if (!(shooter instanceof Player) && !Config.APPLY_TO_MOBS.get()) return;
        if (explosive(gun, prof)) return;
        if (TarkovTacz.totalRounds(gun) <= 0) return; // dry click cannot jam
        if (shooter instanceof Player p && p.getAbilities().instabuild) return;
        List<GunState.Round> q = GunState.queue(gun);
        boolean headMatchesCaliber = !q.isEmpty()
            && AmmoTypes.canonicalCaliber(q.get(0).ammoId()).equals(AmmoTypes.canonicalCaliber(caliberOf(gun)));
        double nextJamMul = (!headMatchesCaliber || !typesEnabled(prof)) ? 1.0 : q.get(0).def().jamMultiplier();
        double chance = JamMath.chance(Config.JAM_BASE.get(), Config.JAM_CONDITION_FACTOR.get(), Config.JAM_HEAT_FACTOR.get(),
            GunState.condition(gun), GunState.heat(gun), GunState.magConditionInGun(gun), nextJamMul,
            GunState.magCapacityInGun(gun), prof.jamMul);
        if (RNG.nextDouble() < chance) {
            JamMath.JamType type = JamMath.pickType(RNG, GunState.heat(gun), GunState.magConditionInGun(gun));
            GunState.setJam(gun, type.name().toLowerCase());
            e.setCanceled(true);
            if (shooter instanceof ServerPlayer p) { msg(p, "msg.tarkovtacz.jam_occurred", type.name().toLowerCase()); click(p); }
            else if (shooter != null) MOB_JAM_CLEAR.put(shooter.getUUID(),
                new MobJam(gun, now() + type.clearTicks));
        }
    }
    private static void click(ServerPlayer p) {
        p.level().playSound(null, p.blockPosition(), SoundEvents.LEVER_CLICK, SoundSource.PLAYERS, 0.8f, 0.6f);
    }
    @SubscribeEvent
    public static void onFirePost(GunFirePostEvent e) {
        if (e.getLogicalSide().isClient()) return;
        ItemStack gun = e.getGunItemStack();
        Profile prof = TarkovTacz.profileOf(gun);
        if (prof == null || !prof.enabled) return;
        if (explosive(gun, prof)) return; // no def queue/wear/heat for grenades/rockets
        LivingEntity shooter = e.getShooter();
        if (shooter != null && !(shooter instanceof Player) && !Config.APPLY_TO_MOBS.get()) return;
        if (shooter instanceof Player p && p.getAbilities().instabuild) {
            return; // creative: queue/wear/heat untouched, no def damage
        }
        List<GunState.Round> q = GunState.queue(gun);
        String currentAmmoId = ArcanaCompat.currentAmmoId(gun, caliberOf(gun));
        if (currentAmmoId == null) currentAmmoId = ArcanaCompat.lastSeen(gun); // ambiguous scan: last known
        if (currentAmmoId == null) currentAmmoId = caliberOf(gun);
        AmmoTypes.AmmoDef fired = AmmoTypes.resolve(currentAmmoId, null, AmmoType.FMJ);
        String firedAmmoId = currentAmmoId;
        IGun iGun = IGun.getIGunOrNull(gun);
        if (!q.isEmpty()) {
            GunState.Round r = q.remove(0);
            if (AmmoTypes.canonicalCaliber(r.ammoId())
                    .equals(AmmoTypes.canonicalCaliber(caliberOf(gun)))) {
                fired = r.def(); firedAmmoId = r.ammoId();
            }
            // else: caliber was switched while loaded (e.g. Arcana): old def
            // performance must not apply; fall back to the current type.
        }
        else if (iGun != null && iGun.useInventoryAmmo(gun) && e.getShooter() instanceof Player p) {
            // inventory-fed gun with no queue: the round came from loose ammo
            ItemStack loose = TarkovTacz.findLooseAmmoByCaliber(p, AmmoTypes.canonicalCaliber(caliberOf(gun)));
            if (loose != null) {
                firedAmmoId = String.valueOf(IAmmo.getIAmmoOrNull(loose).getAmmoId(loose));
                fired = GunState.ammoDefOf(loose, firedAmmoId);
            }
        }
        GunState.setQueue(gun, GunState.resync(q, TarkovTacz.totalRounds(gun), currentAmmoId));
        GunState.setCondition(gun, GunState.condition(gun) - Config.CONDITION_WEAR.get() * prof.wearMul);
        GunState.setHeat(gun, GunState.heat(gun) + Config.HEAT_PER_SHOT.get());
        GunState.tag(gun).putDouble("magCondition", Math.max(0, GunState.magConditionInGun(gun) - 0.005));
        if (shooter != null) {
            var firedQueue = LAST_FIRED.computeIfAbsent(shooter.getUUID(), k -> new java.util.ArrayDeque<>());
            firedQueue.addLast(new Fired(fired.type(), fired.id(), firedAmmoId, gunIdOf(gun), now(),
                AmmoTypes.parseAmmoId(firedAmmoId).named()));
            while (firedQueue.size() > 64) firedQueue.pollFirst();
            spawnGlowTrail(shooter, fired);
        }
        GunState.tag(gun).putBoolean("checked", false); // count changed: re-check to know exactly
    }
    /** Tracer glow trail: colored dust along the aim direction every Nth shot.
     *  TaCZ's own bullet rendering cannot be recolored without mixins, so the
     *  glow is expressed as particles (color/intensity/interval from config). */
    private static void spawnGlowTrail(LivingEntity shooter, AmmoTypes.AmmoDef def) {
        long shots = SHOT_COUNTER.merge(shooter.getUUID(), 1L, Long::sum);
        if (def.glowEvery() <= 0 || def.glowIntensity() <= 0 || shots % def.glowEvery() != 0) return;
        if (!(shooter.level() instanceof net.minecraft.server.level.ServerLevel level)) return;
        var particle = new net.minecraft.core.particles.DustParticleOptions(
            new org.joml.Vector3f(def.glowR(), def.glowG(), def.glowB()),
            (float) (0.5 + def.glowIntensity() * 0.7));
        var eye = shooter.getEyePosition();
        var dir = shooter.getLookAngle();
        int perPoint = Math.max(1, (int) Math.round(def.glowIntensity() * 2));
        for (double d = 2.0; d <= 12.0; d += 2.0) {
            var pos = eye.add(dir.scale(d));
            level.sendParticles(particle, pos.x, pos.y, pos.z, perPoint, 0.03, 0.03, 0.03, 0.0);
        }
    }
    private static void spawnHitGlow(LivingEntity target, AmmoTypes.AmmoDef def) {
        if (!def.hitGlow() || def.glowIntensity() <= 0) return;
        target.addEffect(new MobEffectInstance(MobEffects.GLOWING,
            (int) Math.round(60 * def.glowIntensity()), 0));
        if (target.level() instanceof net.minecraft.server.level.ServerLevel level) {
            var particle = new net.minecraft.core.particles.DustParticleOptions(
                new org.joml.Vector3f(def.glowR(), def.glowG(), def.glowB()),
                (float) (0.6 + def.glowIntensity() * 0.8));
            var pos = target.position().add(0, target.getBbHeight() * 0.6, 0);
            level.sendParticles(particle, pos.x, pos.y, pos.z,
                Math.max(2, (int) Math.round(def.glowIntensity() * 8)), 0.25, 0.35, 0.25, 0.01);
        }
    }
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onHurt(EntityHurtByGunEvent.Pre e) {
        if (e.getLogicalSide().isClient() || e.isCanceled()) return;
        LivingEntity attacker = e.getAttacker();
        if (attacker == null || !Config.ENABLE_AMMO_TYPES.get()) return;
        if (!(attacker instanceof Player) && !Config.APPLY_TO_MOBS.get()) return;
        // FIFO: the oldest unconsumed shot is the one landing now; a
        // single-slot map let a later shot overwrite a projectile still
        // in flight and apply the wrong def to its hit.
        var firedQueue = LAST_FIRED.get(attacker.getUUID());
        if (firedQueue == null) return;
        firedQueue.removeIf(f -> now() - f.tick() > 100);
        Fired fired = null;
        for (var it = firedQueue.iterator(); it.hasNext();) {
            Fired f = it.next();
            if (f.gunId().equals(String.valueOf(e.getGunId()))) { fired = f; it.remove(); break; }
        }
        if (fired == null) return;
        if (GunState.isExplosiveCaliber(fired.ammoId())) return; // grenade/rocket damage untouched
        if (AmmoTypes.isDisabled(fired.ammoId())) return; // caliber disabled in ammo_types.json: no adjustment
        Profile prof = profileByGunId(fired.gunId());
        if (prof != null && (!prof.enabled || !prof.ammoTypes)) return;
        AmmoTypes.AmmoDef def = AmmoTypes.resolve(fired.ammoId(), fired.ammoTypeId(), fired.type());
        // Ammo type damage (multiplier on gun base damage) x penetration-vs-armor curve.
        // Both TaCZ damage parts are routed through the armor-piercing source so the
        // curve below is the single armor model (vanilla armor reduction would
        // otherwise double-count). Approximation, see README.
        double armorRating = 0;
        if (e.getHurtEntity() instanceof LivingEntity target) {
            double toughness = target.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR_TOUGHNESS);
            armorRating = (target.getArmorValue() + toughness * 0.5) * Config.ARMOR_RATING_PER_POINT.get();
        }
        double penFactor = AmmoTypes.penFactor(def.penetration(), armorRating,
            Config.PEN_CURVE_STEEPNESS.get(), Config.MIN_PEN_FACTOR.get());
        double distance = e.getHurtEntity() == null ? 0 : attacker.distanceTo(e.getHurtEntity());
        // Named ammo (eft:556x45_m995): the gunpack's bullet data already
        // carries per-type damage, speed and distance adjust, so applying our
        // damage multiplier / velocity falloff would double-count. Only the
        // penetration curve (single armor model, see below) is layered on.
        // Caliber-only ammo with our NBT type gets the full formula.
        double mul = AmmoTypes.damageMultiplier(fired.named(), def, Config.AMMO_DAMAGE_MUL.get(),
            penFactor, distance, Config.VELOCITY_FALLOFF.get());
        if (prof != null) mul *= prof.damageMul;
        mul = Math.max(0, Math.min(mul, Config.DMG_CAP.get()));
        try {
            e.setDamageSource(GunDamageSourcePart.NON_ARMOR_PIERCING, e.getDamageSource(GunDamageSourcePart.ARMOR_PIERCING));
        } catch (Exception ignored) {}
        e.setBaseAmount((float) (e.getBaseAmount() * mul));
        if (e.getHurtEntity() instanceof LivingEntity target) spawnHitGlow(target, def);
    }

    // ---------- magazine check (takes time) ----------
    private record CheckTask(ItemStack stack, long finishTick) {}
    private static final Map<UUID, CheckTask> CHECK_TASKS = new ConcurrentHashMap<>();
    public static void startMagCheck(ServerPlayer player) {
        if (!player.isAlive() || player.isSpectator() || player.containerMenu != player.inventoryMenu) return;
        ItemStack hand = player.getMainHandItem();
        if (IGun.getIGunOrNull(hand) == null && !(hand.getItem() instanceof MagazineItem)) return;
        if (hand.getItem() instanceof MagazineItem && !Config.ENABLE_MAGAZINES.get()) return;
        if (CHECK_TASKS.containsKey(player.getUUID()) || MAG_TASKS.containsKey(player.getUUID())
                || INTERNAL_TASKS.containsKey(player.getUUID()) || CLEAR_TASKS.containsKey(player.getUUID())) return;
        CHECK_TASKS.put(player.getUUID(), new CheckTask(hand, now() + 20));
        msg(player, "msg.tarkovtacz.mag_checking");
    }
    private static void processMagCheck(ServerPlayer player, long now) {
        CheckTask t = CHECK_TASKS.get(player.getUUID());
        if (t == null) return;
        if (player.getMainHandItem() != t.stack() || player.isDeadOrDying()) { CHECK_TASKS.remove(player.getUUID()); return; }
        if (now < t.finishTick()) return;
        CHECK_TASKS.remove(player.getUUID());
        ItemStack hand = t.stack();
        GunState.tag(hand).putBoolean("checked", true);
        if (IGun.getIGunOrNull(hand) != null) {
            List<GunState.Round> q = GunState.queue(hand);
            player.displayClientMessage(Component.translatable("msg.tarkovtacz.mag_check_gun",
                TarkovTacz.totalRounds(hand), q.isEmpty() ? "-" : q.get(0).def().displayName(),
                String.format("%.0f", GunState.condition(hand))), true);
        } else {
            player.displayClientMessage(Component.translatable("msg.tarkovtacz.mag_count",
                GunState.queue(hand).size(), GunState.magCapacity(hand)), true);
        }
    }

    public static void startClearJam(ServerPlayer player) {
        if (!player.isAlive() || player.isSpectator() || player.containerMenu != player.inventoryMenu) return;
        ItemStack gun = player.getMainHandItem();
        String jam = GunState.jam(gun);
        if (jam == null || IGun.getIGunOrNull(gun) == null) return;
        if (CLEAR_TASKS.containsKey(player.getUUID()) || MAG_TASKS.containsKey(player.getUUID())
                || INTERNAL_TASKS.containsKey(player.getUUID())) return;
        CHECK_TASKS.remove(player.getUUID());
        int ticks;
        try { ticks = JamMath.JamType.valueOf(jam.toUpperCase()).clearTicks; }
        catch (IllegalArgumentException ex) { GunState.setJam(gun, null); return; } // corrupt jam tag: clear it
        CLEAR_TASKS.put(player.getUUID(), new ClearTask(gun, jam, now() + ticks));
        msg(player, "msg.tarkovtacz.clearing_jam", jam);
    }
    private static void completeClearJam(ServerPlayer player, ClearTask task) {
        ItemStack gun = task.gun();
        if (!task.jam().equals(GunState.jam(gun))) return; // jam state changed meanwhile: do not eject a round
        GunState.setJam(gun, null);
        if (player.getAbilities().instabuild || player.isSpectator()) return; // no round ejection in creative
        if (!task.jam().equals("stuck")) { // eject the dud / stuck round
            int total = TarkovTacz.totalRounds(gun);
            List<GunState.Round> q = GunState.resync(GunState.queue(gun), total, caliberOf(gun));
            if (!q.isEmpty()) q.remove(0);
            GunState.setQueue(gun, q);
            TarkovTacz.syncCounts(gun, Math.max(0, total - 1));
        }
        player.level().playSound(null, player.blockPosition(), SoundEvents.CROSSBOW_LOADING_END, SoundSource.PLAYERS, 0.7f, 1.1f);
        msg(player, "msg.tarkovtacz.jam_cleared");
    }

    // ---------- tick ----------
    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent e) {
        if (e.phase != TickEvent.Phase.END || !(e.player instanceof ServerPlayer player)) return;
        long now = now();
        if ((now + player.getId()) % 10 == 0) checkArcanaSwitch(player.getMainHandItem());
        processStarter(player);
        processLoadout(player, now, PENDING_ENFORCE.remove(player.getUUID()));
        processMagCheck(player, now);
        processWeightAndBody(player, now);
        if (player.containerMenu instanceof ChestGridMenu chestMenu) {
            chestMenu.validateContents();
            if (!player.isSpectator()) {
                // Creative reveals instantly; survival searches over time.
                int ticks = player.getAbilities().instabuild ? 0 : Config.CHEST_SEARCH_TICKS.get();
                if (chestMenu.advanceSearch(ticks))
                    player.level().playSound(null, player.blockPosition(), SoundEvents.ITEM_PICKUP, SoundSource.PLAYERS, 0.3f, 1.2f);
            }
            if (now % 20 == 0) saveSearchState(player, chestMenu);
        }
        processPendingLethal(player, now);
        MagTask mag = MAG_TASKS.get(player.getUUID());
        if (mag != null) {
            if (player.getMainHandItem() != mag.gun() || player.isDeadOrDying()) {
                MAG_TASKS.remove(player.getUUID());
                msg(player, "msg.tarkovtacz.mag_reload_cancelled");
            } else if (now >= mag.finishTick()) {
                MAG_TASKS.remove(player.getUUID());
                completeMagSwap(player, mag);
            } else if (now % 10 == 0) {
                long total = Math.max(1, mag.finishTick() - mag.startTick());
                msg(player, "msg.tarkovtacz.mag_reloading", (now - mag.startTick()) * 100 / total);
            }
        }
        InternalTask internal = INTERNAL_TASKS.get(player.getUUID());
        if (internal != null) {
            if (player.getMainHandItem() != internal.gun() || player.isDeadOrDying())
                INTERNAL_TASKS.remove(player.getUUID());
            else if (now >= internal.finishTick()) {
                INTERNAL_TASKS.remove(player.getUUID());
                completeInternalReload(player, internal);
            }
        }
        ClearTask clear = CLEAR_TASKS.get(player.getUUID());
        if (clear != null) {
            if (player.getMainHandItem() != clear.gun() || player.isDeadOrDying()) CLEAR_TASKS.remove(player.getUUID());
            else if (now >= clear.finishTick()) { CLEAR_TASKS.remove(player.getUUID()); completeClearJam(player, clear); }
        }
        if ((now + player.getId()) % 20 == 0) coolStoredGuns(player);
    }

    /** Heat cooling everywhere a gun can sit: inventory, pockets, worn
     *  and carried containers (pocket/worn guns used to stay hot forever). */
    private static boolean coolStack(ItemStack s) {
        if (IGun.getIGunOrNull(s) != null && GunState.heat(s) > 0) {
            GunState.setHeat(s, GunState.heat(s) - 2);
            return true;
        }
        return false;
    }
    private static boolean coolPlacements(ItemStack container) {
        var placements = GridStore.load(container);
        boolean changed = false;
        for (var pl : placements) if (!pl.isRaw() && coolStack(pl.stack)) changed = true;
        if (changed) GridStore.save(container, placements);
        return changed;
    }
    private static void coolStoredGuns(ServerPlayer player) {
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) coolStack(inv.getItem(i));
        if (Loadout.overhaulEnabled()) {
            ItemStack pockets = Loadout.pocketsStack(player);
            if (coolPlacements(pockets)) Loadout.setPocketsStack(player, pockets);
        }
        for (PlayerData.EquipSlot slot : PlayerData.EquipSlot.values()) {
            ItemStack worn = PlayerData.get(player, slot);
            if (PlayerData.slotOf(worn) == slot && coolPlacements(worn))
                PlayerData.set(player, slot, worn);
        }
        List<ItemStack> all = new ArrayList<>(inv.items);
        all.add(player.getOffhandItem());
        for (ItemStack c : all)
            if (c.getItem() instanceof ContainerItem ci && !ci.secure) coolPlacements(c);
    }

    // ---------- tooltip ----------
    @SubscribeEvent
    public static void onTooltip(ItemTooltipEvent e) {
        ItemStack stack = e.getItemStack();
        if (IGun.getIGunOrNull(stack) != null) {
            Profile prof = TarkovTacz.profileOf(stack);
            if (typesEnabled(prof)) {
                GunState.Round head = GunState.headRound(stack);
                e.getToolTip().add(Component.translatable("tooltip.tarkovtacz.next_round",
                    head == null ? "-" : head.def().displayName()));
            }
            e.getToolTip().add(Component.translatable("tooltip.tarkovtacz.condition", String.format("%.0f", GunState.condition(stack))));
            if (prof != null) e.getToolTip().add(Component.translatable("tooltip.tarkovtacz.feed_family",
                prof.feed, "magazine".equals(prof.feed) ? prof.family : "-"));
            String jam = GunState.jam(stack);
            if (jam != null && jamEnabled(prof)) e.getToolTip().add(Component.translatable("tooltip.tarkovtacz.jammed", jam));
        } else if (IAmmo.getIAmmoOrNull(stack) != null && Config.ENABLE_AMMO_TYPES.get()
                && !GunState.isExplosiveCaliber(String.valueOf(IAmmo.getIAmmoOrNull(stack).getAmmoId(stack)))) {
            String caliber = String.valueOf(IAmmo.getIAmmoOrNull(stack).getAmmoId(stack));
            AmmoTypes.AmmoDef v = GunState.ammoDefOf(stack, caliber);
            e.getToolTip().add(Component.translatable("tooltip.tarkovtacz.ammo_type_name", v.displayName()));
            e.getToolTip().add(Component.translatable("tooltip.tarkovtacz.ammo_stats",
                String.format("%.0f", v.penetration()), String.format("%.2f", v.damage()),
                String.format("%.0f", v.velocity()),
                v.tracer() ? " tracer" : "", v.subsonic() ? " subsonic" : ""));
        } else {
            IAttachment att = IAttachment.getIAttachmentOrNull(stack);
            if (att != null && att.getType(stack) == com.tacz.guns.api.item.attachment.AttachmentType.EXTENDED_MAG
                && Config.DISABLE_EXTENDED_MAG_ATTACHMENT.get())
                e.getToolTip().add(Component.translatable("tooltip.tarkovtacz.extended_mag_disabled"));
        }
    }

    // ---------- secure pouch ----------
    // Stash lives in the player's persistent data, so disconnecting while dead
    // (or a server restart) does not lose the pouch.
    private static final String POUCH_STASH_KEY = "tarkovtacz_pouch_stash";
    // Entity#getPersistentData is a Forge-added method absent from plain Mojang
    // mappings; reflective access compiles and runs in both environments.
    private static java.lang.reflect.Method persistentDataMethod;
    private static net.minecraft.nbt.CompoundTag persistentData(Player p) {
        try {
            if (persistentDataMethod == null)
                persistentDataMethod = p.getClass().getMethod("getPersistentData");
            return (net.minecraft.nbt.CompoundTag) persistentDataMethod.invoke(p);
        } catch (Exception ex) { throw new IllegalStateException("getPersistentData unavailable", ex); }
    }
    /**
     * Menu closing (incl. disconnect) returns the carried stack to the
     * inventory, or drops it when full. A carried secure pouch with a full
     * inventory would drop and could despawn; stash it instead (restored
     * on login). Returns true when stashed. Called by our menus' removed().
     */
    public static boolean stashCarriedPouchIfNoRoom(Player player) {
        if (!(player instanceof ServerPlayer sp) || !Config.SECURE_POUCH_KEEP.get()) return false;
        ItemStack carried = sp.containerMenu.getCarried();
        if (!(carried.getItem() instanceof ContainerItem ci) || !ci.secure) return false;
        if (sp.getInventory().getFreeSlot() >= 0) return false; // vanilla return will work
        if (sp.getOffhandItem().isEmpty()) {
            sp.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, carried);
            sp.containerMenu.setCarried(ItemStack.EMPTY);
            sp.getInventory().setChanged();
            return true;
        }
        stashPouch(sp, carried);
        sp.containerMenu.setCarried(ItemStack.EMPTY);
        msg(sp, "msg.tarkovtacz.pouch_stashed");
        return true;
    }
    private static void restorePouchStash(ServerPlayer player) {
        var data = persistentData(player);
        if (!data.contains(POUCH_STASH_KEY)) return;
        net.minecraft.nbt.ListTag stash = data.getList(POUCH_STASH_KEY, net.minecraft.nbt.Tag.TAG_COMPOUND);
        data.remove(POUCH_STASH_KEY);
        for (int i = 0; i < stash.size(); i++) {
            ItemStack s = ItemStack.of(stash.getCompound(i));
            if (!s.isEmpty()) giveOrOverflow(player, s);
        }
    }
    /** Menu-close return that is safe when dead/disconnected: secure
     *  pouch goes to the pouch stash, everything else drops when dead
     *  or disconnected (never into a corpse or an already-saved
     *  inventory, and never into stash/mail as a death-keep bypass).
     *  Alive and connected: inventory first, then stash/mail. */
    public static void returnMenuStack(Player player, ItemStack stack) {
        if (stack == null || stack.isEmpty()) return;
        boolean gone = !player.isAlive()
            || (player instanceof ServerPlayer sp && sp.hasDisconnected());
        if (gone && player instanceof ServerPlayer sp && Config.SECURE_POUCH_KEEP.get()
                && stack.getItem() instanceof ContainerItem ci && ci.secure) {
            stashPouch(sp, stack);
            return;
        }
        giveOrOverflow(player, stack);
    }
    /** Restore stashed pouches once there is a fitting free slot
     *  (End return / menu-close stash must not wait for relog). */
    private static void restorePouchStashIfRoom(ServerPlayer player) {
        var data = persistentData(player);
        if (!data.contains(POUCH_STASH_KEY)) return;
        boolean room = player.getOffhandItem().isEmpty();
        for (int i = 0; i <= Loadout.MAIN_LAST && !room; i++)
            if (player.getInventory().getItem(i).isEmpty()
                    && Loadout.fitsInventorySlot(i,
                        new ItemStack(TarkovTacz.SECURE_POUCH.get()))) room = true;
        if (room) restorePouchStash(player);
    }
    private static void stashPouch(ServerPlayer player, ItemStack pouch) {
        var data = persistentData(player);
        net.minecraft.nbt.ListTag stash = data.contains(POUCH_STASH_KEY)
            ? data.getList(POUCH_STASH_KEY, net.minecraft.nbt.Tag.TAG_COMPOUND) : new net.minecraft.nbt.ListTag();
        // Split over-max counts: stack NBT count is a byte and would wrap.
        while (!pouch.isEmpty()) {
            int chunk = Math.min(pouch.getCount(), Math.max(1, pouch.getMaxStackSize()));
            ItemStack part = pouch.copy(); part.setCount(chunk);
            pouch.shrink(chunk);
            stash.add(part.save(new net.minecraft.nbt.CompoundTag()));
        }
        data.put(POUCH_STASH_KEY, stash);
    }
    // ---------- overflow: stash -> mail -> drop ----------
    private static final Map<UUID, Long> LAST_OVERFLOW_MSG = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> LAST_MAIL_WARN = new ConcurrentHashMap<>();
    private static void notifyOverflow(ServerPlayer player, ItemStack stack, boolean toStash, String reasonKey) {
        long now = now();
        Long last = LAST_OVERFLOW_MSG.get(player.getUUID());
        if (last != null && now - last < 20) return; // one message per second at most
        LAST_OVERFLOW_MSG.put(player.getUUID(), now);
        if (reasonKey != null) msg(player, reasonKey, stack.getHoverName());
        else msg(player, toStash ? "msg.tarkovtacz.overflow_stash" : "msg.tarkovtacz.overflow_mail",
            stack.getHoverName());
    }
    /**
     * Homeless-item destination, in priority order: stash grid, then
     * mail inbox, then (only when both are disabled/full) a ground
     * drop. This replaces the drop fallback of giveOrDrop on overflow
     * paths (sanitize ejections, pocket evacuation, old-magazine return
     * failure, rule violations, menu returns). Legitimate drops (death,
     * fast reload) do not come through here and are unchanged.
     * Dead players: only a secure pouch may be stashed/mailed (that is
     * its death-keep); anything else drops like a death drop, so this
     * helper can never become a death-keep bypass. Disconnected
     * players drop too: persistent data may already be saved, so a
     * stash/mail write could vanish on relog.
     */
    public static void returnOverflow(Player player, ItemStack stack) {
        returnOverflow(player, stack, false, null);
    }
    static void returnOverflow(Player player, ItemStack stack, String reasonKey) {
        returnOverflow(player, stack, false, reasonKey);
    }
    private static void returnOverflow(Player player, ItemStack stack, boolean skipStash, String reasonKey) {
        if (stack == null || stack.isEmpty()) return;
        while (!stack.isEmpty()) {
            int chunk = Math.min(stack.getCount(), Math.max(1, stack.getMaxStackSize()));
            ItemStack part = stack.copy(); part.setCount(chunk);
            stack.shrink(chunk);
            if (!(player instanceof ServerPlayer sp) || sp.hasDisconnected()
                    || (!player.isAlive() && !Nesting.isSecurePouch(part))) {
                player.drop(part, false);
                continue;
            }
            ItemStack rest = part;
            if (!skipStash && StashMail.stashEnabled()) {
                int leftover = StashMail.insertStash(sp, rest,
                    s -> giveOrOverflow(sp, s, true));
                if (leftover <= 0) { notifyOverflow(sp, part, true, reasonKey); continue; }
                rest = part.copy(); rest.setCount(leftover);
            }
            if (StashMail.mailEnabled()) {
                int total = StashMail.addMail(sp, rest, System.currentTimeMillis());
                if (total >= 0) {
                    notifyOverflow(sp, rest, false, reasonKey);
                    int softMax = Config.MAIL_MAX_ENTRIES.get();
                    if (StashMail.mailOverSoftLimit(total, softMax)) {
                        long now = now();
                        Long last = LAST_MAIL_WARN.get(sp.getUUID());
                        if (last == null || now - last >= 200) {
                            LAST_MAIL_WARN.put(sp.getUUID(), now);
                            msg(sp, "msg.tarkovtacz.mail_over_limit", total, softMax);
                        }
                    }
                    continue;
                }
            }
            player.drop(rest, false); // stash+mail disabled/full: old drop fallback
        }
    }
    /**
     * Inventory first (respecting weapon/quick slot rules), then
     * stash -> mail -> drop for whatever does not fit. Replaces
     * giveOrDrop on ejection/return paths; dead/disconnected players
     * drop exactly like giveOrDrop (menu-close death/disconnect
     * semantics are unchanged, secure pouch handled by callers).
     */
    public static void giveOrOverflow(Player player, ItemStack stack) {
        giveOrOverflow(player, stack, false);
    }
    /** skipStash variant for stash sanitize ejections (an item ejected
     *  from the stash must not be re-filed straight back into it). */
    public static void giveOrOverflow(Player player, ItemStack stack, boolean skipStash) {
        if (stack == null || stack.isEmpty()) return;
        if (!player.isAlive()
                || (player instanceof ServerPlayer sp && sp.hasDisconnected())) {
            TarkovTacz.giveOrDrop(player, stack);
            return;
        }
        Loadout.addToInventory(player, stack);
        if (!stack.isEmpty()) returnOverflow(player, stack, skipStash, null);
    }
    /** File a homeless stack into the stash, then the mail, mutating
     *  its count down by whatever landed. Never drops and never uses
     *  the main inventory: the leftover stays with the caller (sorting
     *  leaves it in place and retries). This is where main-inventory
     *  leftovers go now that the loadout screen has no overflow
     *  section. Dead/disconnected players: no-op (callers keep the
     *  stack where it is; death-drop paths are separate). */
    public static int fileToStashMail(Player player, ItemStack stack) {
        return fileToStashMail(player, stack, false);
    }
    /** skipStash variant for shift-clicking out of the stash itself. */
    public static int fileToStashMail(Player player, ItemStack stack, boolean skipStash) {
        if (stack == null || stack.isEmpty()) return 0;
        if (!(player instanceof ServerPlayer sp) || sp.hasDisconnected()
                || !player.isAlive()) return stack.getCount();
        if (!skipStash && StashMail.stashEnabled()) {
            int leftover = StashMail.insertStash(sp, stack,
                s -> giveOrOverflow(sp, s, true));
            if (leftover < stack.getCount())
                notifyOverflow(sp, stack, true, null);
            stack.setCount(leftover);
            if (stack.isEmpty()) return 0;
        }
        if (StashMail.mailEnabled()) {
            int total = StashMail.addMail(sp, stack, System.currentTimeMillis());
            if (total >= 0) {
                notifyOverflow(sp, stack, false, null);
                stack.setCount(0);
            }
        }
        return stack.getCount();
    }
    /** Medical cancel key: stop treating, consume nothing. */
    public static void cancelMedical(ServerPlayer player) {
        if (!Config.ENABLE_MEDICAL_CANCEL.get()) return;
        if (MedicalItems.cancelUse(player)) msg(player, "msg.tarkovtacz.medical_cancelled");
    }

    // ---------- carried-rule enforcement (pouch limit / offhand / nesting) ----------
    private static final java.util.Set<UUID> PENDING_ENFORCE = ConcurrentHashMap.newKeySet();
    /**
     * Sorting enforcement for the carried rules, run from processLoadout
     * (every 10 ticks, forced on login/pickup): pouches hidden in
     * shulker boxes/bundles are extracted, illegal grid nesting is
     * evacuated, excess secure pouches go to stash/mail, and guns leave
     * the offhand. Creative/spectator exempt (consistent with weapon
     * slot enforcement). Grid-content extraction is skipped while one
     * of our menus is open so section dummies cannot diverge; inventory
     * / offhand / cursor rules still apply. Nothing is ever deleted:
     * every evacuated stack goes through giveOrOverflow/returnOverflow.
     */
    private static void enforceCarriedRules(ServerPlayer player) {
        if (!player.isAlive() || player.isSpectator() || player.getAbilities().instabuild) return;
        boolean ownMenu = player.containerMenu instanceof LoadoutMenu
            || player.containerMenu instanceof GridMenu
            || player.containerMenu instanceof ChestGridMenu;
        if (!ownMenu) extractIllegalNesting(player);
        extractPouchesFromVanillaContainers(player);
        enforcePouchLimit(player, ownMenu);
        enforceOffhandGun(player);
    }
    /** Pouch inside a shulker box/bundle: extract it to stash/mail. It
     *  does not gain death-keep through the box; if enforcement somehow
     *  misses it (picked up and died within the sorting interval), it
     *  drops inside the box like any other loot. */
    private static void extractPouchesFromVanillaContainers(ServerPlayer player) {
        List<ItemStack> scan = new ArrayList<>(player.getInventory().items);
        scan.add(player.getOffhandItem());
        scan.add(player.containerMenu.getCarried());
        for (ItemStack s : scan) {
            if (!Nesting.isShulkerOrBundle(s)) continue;
            List<net.minecraft.nbt.CompoundTag> extracted = Nesting.extractSecurePouches(s);
            if (extracted.isEmpty()) continue;
            player.getInventory().setChanged();
            for (var tag : extracted) {
                ItemStack pouch = ItemStack.of(tag);
                if (!pouch.isEmpty())
                    returnOverflow(player, pouch, "msg.tarkovtacz.pouch_extracted");
                else if (StashMail.mailEnabled()) {
                    // Unknown-item pouch entry (mod mismatch): keep the
                    // raw entry in mail rather than deleting it.
                    var entry = new StashMail.MailEntry(ItemStack.EMPTY, System.currentTimeMillis());
                    var raw = new net.minecraft.nbt.CompoundTag();
                    raw.put("stack", tag);
                    raw.putLong("time", entry.timeMs);
                    entry.raw = raw;
                    var entries = StashMail.mailEntries(player);
                    entries.add(entry);
                    StashMail.saveMail(player, entries);
                }
            }
        }
    }
    /** Illegal placements in carried grids (SICC outside the pouch,
     *  shulker/bundle or other containers inside pouch/case, containers
     *  nested in rig/backpack/pockets) are evacuated to inventory, then
     *  stash/mail. Legacy/corrupt nesting only: click rules already
     *  refuse to create these. */
    private static void extractIllegalNesting(ServerPlayer player) {
        // pockets
        if (Loadout.overhaulEnabled()) {
            ItemStack pockets = Loadout.pocketsStack(player);
            List<ItemStack> bad = extractIllegalPlacements(pockets, Nesting.GridKind.POCKETS);
            if (!bad.isEmpty()) {
                Loadout.setPocketsStack(player, pockets);
                bad.forEach(s -> giveOrOverflow(player, s));
            }
        }
        // worn rig/backpack
        for (PlayerData.EquipSlot slot : PlayerData.EquipSlot.values()) {
            ItemStack worn = PlayerData.get(player, slot);
            if (PlayerData.slotOf(worn) != slot) continue;
            List<ItemStack> bad = extractIllegalPlacements(worn, Nesting.kindOfContainer(worn));
            if (!bad.isEmpty() && PlayerData.set(player, slot, worn))
                bad.forEach(s -> giveOrOverflow(player, s));
        }
        // carried containers (inventory + offhand)
        List<ItemStack> carried = new ArrayList<>(player.getInventory().items);
        carried.add(player.getOffhandItem());
        for (ItemStack c : carried) {
            if (!(c.getItem() instanceof ContainerItem)) continue;
            List<ItemStack> bad = extractIllegalPlacements(c, Nesting.kindOfContainer(c));
            if (!bad.isEmpty()) {
                player.getInventory().setChanged();
                bad.forEach(s -> giveOrOverflow(player, s));
            }
        }
    }
    /** Remove placements that may not sit in this grid kind; mutates the
     *  container stack's grid NBT. Raw placements are left alone. */
    private static List<ItemStack> extractIllegalPlacements(ItemStack container, Nesting.GridKind kind) {
        var placements = GridStore.load(container);
        List<ItemStack> bad = new ArrayList<>();
        boolean changed = false;
        for (int i = placements.size() - 1; i >= 0; i--) {
            var p = placements.get(i);
            if (p.isRaw() || p.stack.isEmpty()) continue;
            if (!Nesting.canPlaceInGrid(kind, p.stack, Nesting.siccEnabled())) {
                bad.add(p.stack);
                placements.remove(i);
                changed = true;
            }
        }
        if (changed) GridStore.save(container, placements);
        return bad;
    }
    /**
     * Secure pouch limit (config securePouchLimit, 0 = unlimited).
     * Counted: inventory, offhand, pockets, worn/carried container
     * grids, cursor. Not counted: stash, mail, chests. The first
     * pouches in that priority order stay; excess units are evacuated
     * to stash/mail (migration-compatible: pre-limit saves sort
     * themselves on login). Grid locations are skipped while our menu
     * is open (dummy divergence) and sorted after it closes.
     */
    private static void enforcePouchLimit(ServerPlayer player, boolean ownMenu) {
        int limit = Config.SECURE_POUCH_LIMIT.get();
        if (limit <= 0) return;
        int[] allowance = {limit};
        var inv = player.getInventory();
        for (int i = 0; i <= Loadout.MAIN_LAST; i++) {
            ItemStack s = inv.getItem(i);
            if (!Nesting.isSecurePouch(s)) continue;
            int excess = takeExcess(s, allowance);
            if (excess > 0) {
                ItemStack out = s.copy(); out.setCount(excess);
                if (s.getCount() <= excess) inv.setItem(i, ItemStack.EMPTY);
                else s.shrink(excess);
                inv.setChanged();
                returnOverflow(player, out, "msg.tarkovtacz.pouch_limit");
            }
        }
        ItemStack off = player.getOffhandItem();
        if (Nesting.isSecurePouch(off)) {
            int excess = takeExcess(off, allowance);
            if (excess > 0) {
                ItemStack out = off.copy(); out.setCount(excess);
                if (off.getCount() <= excess)
                    player.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, ItemStack.EMPTY);
                else off.shrink(excess);
                inv.setChanged();
                returnOverflow(player, out, "msg.tarkovtacz.pouch_limit");
            }
        }
        if (!ownMenu) {
            if (Loadout.overhaulEnabled()) {
                ItemStack pockets = Loadout.pocketsStack(player);
                List<ItemStack> out = pouchExcessFromGrid(pockets, allowance);
                if (!out.isEmpty()) {
                    Loadout.setPocketsStack(player, pockets);
                    out.forEach(s -> returnOverflow(player, s, "msg.tarkovtacz.pouch_limit"));
                }
            }
            for (PlayerData.EquipSlot slot : PlayerData.EquipSlot.values()) {
                ItemStack worn = PlayerData.get(player, slot);
                if (PlayerData.slotOf(worn) != slot) continue;
                List<ItemStack> out = pouchExcessFromGrid(worn, allowance);
                if (!out.isEmpty() && PlayerData.set(player, slot, worn))
                    out.forEach(s -> returnOverflow(player, s, "msg.tarkovtacz.pouch_limit"));
            }
            List<ItemStack> carried = new ArrayList<>(inv.items);
            carried.add(player.getOffhandItem());
            for (ItemStack c : carried) {
                if (!(c.getItem() instanceof ContainerItem)) continue;
                List<ItemStack> out = pouchExcessFromGrid(c, allowance);
                if (!out.isEmpty()) {
                    inv.setChanged();
                    out.forEach(s -> returnOverflow(player, s, "msg.tarkovtacz.pouch_limit"));
                }
            }
        }
        ItemStack cursor = player.containerMenu.getCarried();
        if (Nesting.isSecurePouch(cursor)) {
            int excess = takeExcess(cursor, allowance);
            if (excess > 0) {
                ItemStack out = cursor.copy(); out.setCount(excess);
                if (cursor.getCount() <= excess) player.containerMenu.setCarried(ItemStack.EMPTY);
                else cursor.shrink(excess);
                returnOverflow(player, out, "msg.tarkovtacz.pouch_limit");
            }
        }
    }
    /** Consume allowance for this stack; returns excess unit count. */
    private static int takeExcess(ItemStack stack, int[] allowance) {
        int keep = Math.min(stack.getCount(), Math.max(0, allowance[0]));
        allowance[0] -= keep;
        return stack.getCount() - keep;
    }
    private static List<ItemStack> pouchExcessFromGrid(ItemStack container, int[] allowance) {
        var placements = GridStore.load(container);
        List<ItemStack> out = new ArrayList<>();
        boolean changed = false;
        for (int i = placements.size() - 1; i >= 0; i--) {
            var p = placements.get(i);
            if (p.isRaw() || !Nesting.isSecurePouch(p.stack)) continue;
            int excess = takeExcess(p.stack, allowance);
            if (excess <= 0) continue;
            ItemStack o = p.stack.copy(); o.setCount(excess);
            out.add(o);
            if (p.stack.getCount() <= excess) placements.remove(i);
            else p.stack.shrink(excess);
            changed = true;
        }
        if (changed) GridStore.save(container, placements);
        return out;
    }
    /** Guns do not belong in the offhand (config offhandAllowGuns):
     *  re-file to a fitting weapon slot, grids, then stash/mail.
     *  With nowhere to go and stash/mail disabled it stays
     *  put and retries, never drops. */
    private static void enforceOffhandGun(ServerPlayer player) {
        ItemStack off = player.getOffhandItem();
        if (Loadout.fitsOffhand(off)) return;
        if (player.isUsingItem()
                && player.getUsedItemHand() == net.minecraft.world.InteractionHand.OFF_HAND)
            return; // do not yank the stack mid-use; retry after
        ItemStack moving = off.copy();
        for (int slot : new int[]{Loadout.PRIMARY_1, Loadout.PRIMARY_2, Loadout.SIDEARM}) {
            if (player.getInventory().getItem(slot).isEmpty()
                    && Loadout.fitsWeaponSlot(slot, moving)) {
                player.getInventory().setItem(slot, moving.copy());
                player.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, ItemStack.EMPTY);
                player.getInventory().setChanged();
                msg(player, "msg.tarkovtacz.offhand_gun", off.getHoverName());
                return;
            }
        }
        int leftover = insertIntoLoadoutGrids(player, moving);
        ItemStack rest = moving.copy(); rest.setCount(leftover);
        if (rest.isEmpty()) {
            player.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, ItemStack.EMPTY);
            player.getInventory().setChanged();
            msg(player, "msg.tarkovtacz.offhand_gun", off.getHoverName());
            return;
        }
        if (rest.getCount() < off.getCount()) {
            off.setCount(rest.getCount()); // part filed; remainder stays for now
            player.getInventory().setChanged();
        }
        if (StashMail.stashEnabled() || StashMail.mailEnabled()) {
            ItemStack out = rest.copy();
            player.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, ItemStack.EMPTY);
            player.getInventory().setChanged();
            returnOverflow(player, out, "msg.tarkovtacz.offhand_gun");
        }
    }

    @SubscribeEvent
    public static void onDeath(LivingDeathEvent e) {
        // Cursor-carried items are not in LivingDropsEvent; the menu drops them
        // on close. Stash a carried secure pouch here so it is kept like the rest.
        if (!(e.getEntity() instanceof ServerPlayer player) || !Config.SECURE_POUCH_KEEP.get()) return;
        ItemStack carried = player.containerMenu.getCarried();
        if (carried.getItem() instanceof ContainerItem ci && ci.secure) {
            stashPouch(player, carried);
            player.containerMenu.setCarried(ItemStack.EMPTY);
        }
    }
    private static void addDropSplit(ServerPlayer player, java.util.Collection<ItemEntity> drops, ItemStack stack) {
        // Item entity NBT count is a byte: count>127 drops would wrap and vanish.
        while (!stack.isEmpty()) {
            int chunk = Math.min(stack.getCount(), Math.max(1, stack.getMaxStackSize()));
            ItemStack part = stack.copy(); part.setCount(chunk);
            stack.shrink(chunk);
            drops.add(new ItemEntity(player.level(), player.getX(), player.getY(), player.getZ(), part));
        }
    }
    /** Pull secure pouches out of a container's grid (legacy/corrupt
     *  nesting) so death-keep still applies; mutates the container. */
    private static List<ItemStack> extractNestedPouches(ItemStack container) {
        List<ItemStack> out = new ArrayList<>();
        if (!(container.getItem() instanceof ContainerItem)) return out;
        var placements = GridStore.load(container);
        boolean changed = false;
        for (int i = placements.size() - 1; i >= 0; i--) {
            ItemStack s = placements.get(i).stack;
            if (s.getItem() instanceof ContainerItem ci && ci.secure) {
                out.add(s);
                placements.remove(i);
                changed = true;
            }
        }
        if (changed) GridStore.save(container, placements);
        return out;
    }
    @SubscribeEvent
    public static void onDrops(LivingDropsEvent e) {
        if (!(e.getEntity() instanceof ServerPlayer player)) return;
        List<ItemStack> nestedPouches = new ArrayList<>();
        // Worn rig/backpack drop with the rest of the inventory.
        for (ItemStack worn : PlayerData.extractAllForDeath(player)) {
            nestedPouches.addAll(extractNestedPouches(worn));
            addDropSplit(player, e.getDrops(), worn);
        }
        // Pocket contents drop like inventory (this event does not fire
        // under keepInventory, which is exactly the desired behavior).
        // Raw unknown-item entries stay stored and move to the clone.
        for (ItemStack s : Loadout.extractPockets(player)) {
            nestedPouches.addAll(extractNestedPouches(s));
            addDropSplit(player, e.getDrops(), s);
        }
        // Split any over-max vanilla drops too, and rescue pouches nested
        // inside dropped containers.
        List<ItemEntity> extra = new ArrayList<>();
        for (ItemEntity drop : e.getDrops()) {
            nestedPouches.addAll(extractNestedPouches(drop.getItem()));
            ItemStack s = drop.getItem();
            if (s.getCount() > Math.max(1, s.getMaxStackSize())) {
                ItemStack excess = s.copy();
                excess.setCount(s.getCount() - Math.max(1, s.getMaxStackSize()));
                s.setCount(Math.max(1, s.getMaxStackSize()));
                addDropSplit(player, extra, excess);
            }
        }
        e.getDrops().addAll(extra);
        if (!Config.SECURE_POUCH_KEEP.get()) {
            for (ItemStack pouch : nestedPouches) addDropSplit(player, e.getDrops(), pouch);
            return;
        }
        List<ItemStack> pouches = new ArrayList<>(nestedPouches);
        e.getDrops().removeIf(drop -> {
            if (drop.getItem().getItem() instanceof ContainerItem ci && ci.secure) {
                pouches.add(drop.getItem());
                return true;
            }
            return false;
        });
        for (ItemStack pouch : pouches) stashPouch(player, pouch);
    }
    private static void clearPlayerState(UUID uuid) {
        SNAPSHOTS.remove(uuid); MAG_TASKS.remove(uuid); CLEAR_TASKS.remove(uuid); INTERNAL_TASKS.remove(uuid);
        LAST_FIRED.remove(uuid); CHECK_TASKS.remove(uuid); PENDING_STARTER.remove(uuid);
        SHOT_COUNTER.remove(uuid);
        LAST_MAG_PACKET.remove(uuid);
        PENDING_ENFORCE.remove(uuid); LAST_OVERFLOW_MSG.remove(uuid); LAST_MAIL_WARN.remove(uuid);
        LAST_WEIGHT.remove(uuid); LAST_HEALTH.remove(uuid); LAST_MAX_HEALTH.remove(uuid);
        LAST_STATUS_FLAGS.remove(uuid); PENDING_LETHAL.remove(uuid); LAST_EQUIP_SNAPSHOT.remove(uuid);
        com.nekoyukke.tarkovtacz.net.Net.clearPlayer(uuid);
    }
    @SubscribeEvent
    public static void onClone(PlayerEvent.Clone e) {
        // transient per-player state must not leak across death/respawn
        clearPlayerState(e.getOriginal().getUUID());
        // Stash + mail are storage, not raid loot: they move to the
        // clone on death and End return alike, exactly once.
        StashMail.moveToClone(e.getOriginal(), e.getEntity());
        boolean keepInv = e.getEntity().level().getGameRules()
            .getBoolean(net.minecraft.world.level.GameRules.RULE_KEEPINVENTORY);
        // Clone leftovers keep giveOrDrop: on death these are missed
        // drops, and routing them to stash/mail would death-keep them.
        for (ItemStack leftover : PlayerData.handleClone(e.getOriginal(), e.getEntity(), e.isWasDeath(), keepInv))
            TarkovTacz.giveOrDrop(e.getEntity(), leftover);
        for (ItemStack leftover : Loadout.handleClonePockets(e.getOriginal(), e.getEntity(), e.isWasDeath(), keepInv))
            TarkovTacz.giveOrDrop(e.getEntity(), leftover);
        if (e.isWasDeath()) BodyHealth.clear(e.getEntity()); // fresh body on respawn
        else { // dimension return: carry body state over explicitly
            BodyHealth body = BodyHealth.load(e.getOriginal());
            BodyHealth.save(e.getEntity(), body);
        }
        if (e.getEntity() instanceof ServerPlayer cloneSp) syncStatus(cloneSp);
        if (!e.isWasDeath()) {
            // End return: move any pouch stash to the clone (no dup) and
            // restore it when there is room instead of waiting for relog.
            var origData = persistentData(e.getOriginal());
            var cloneData = persistentData(e.getEntity());
            if (origData.contains(POUCH_STASH_KEY)) {
                cloneData.put(POUCH_STASH_KEY, origData.get(POUCH_STASH_KEY).copy());
                origData.remove(POUCH_STASH_KEY);
            }
            if (e.getEntity() instanceof ServerPlayer cloneSp2)
                restorePouchStashIfRoom(cloneSp2);
            return;
        }
        var data = persistentData(e.getOriginal());
        if (!data.contains(POUCH_STASH_KEY)) return;
        net.minecraft.nbt.ListTag stash = data.getList(POUCH_STASH_KEY, net.minecraft.nbt.Tag.TAG_COMPOUND);
        data.remove(POUCH_STASH_KEY);
        persistentData(e.getEntity()).remove(POUCH_STASH_KEY); // in case Forge copied it: no duplication
        for (int i = 0; i < stash.size(); i++) {
            ItemStack s = ItemStack.of(stash.getCompound(i));
            // Death-kept pouch: stash/mail is a fine home when the
            // respawn inventory is full (it must not drop and despawn).
            if (!s.isEmpty()) giveOrOverflow(e.getEntity(), s);
        }
    }
    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent e) {
        if (e.getEntity() instanceof ServerPlayer sp) {
            // Dead on login (death screen disconnect): stash/pockets wait
            // for respawn clone; giving to the corpse would lose them.
            if (sp.isAlive()) {
                restorePouchStash(sp); // pouch stashed on disconnect/menu close
                // Forced sorting also migrates pre-limit pouch counts,
                // offhand guns and illegal nesting from old saves.
                processLoadout(sp, now(), true);
                if (StashMail.mailEnabled()) {
                    if (Config.MAIL_EXPIRY_DELETE.get()) {
                        int purged = StashMail.purgeExpiredMail(sp,
                            System.currentTimeMillis(), Config.MAIL_EXPIRY_DAYS.get());
                        if (purged > 0) msg(sp, "msg.tarkovtacz.mail_expired_deleted", purged);
                    }
                    int mail = StashMail.mailCount(sp);
                    if (mail > 0) msg(sp, "msg.tarkovtacz.mail_waiting", mail);
                }
            }
            if (AmmoTypes.sourceJson() != null)
                com.nekoyukke.tarkovtacz.net.Net.sendTypes(sp, AmmoTypes.sourceJson());
            // Broken server table = EMPTY table: sync "{}" so the client
            // matches the server instead of keeping its local table.
            com.nekoyukke.tarkovtacz.net.Net.sendMagazineNames(sp,
                MagazineNames.sourceJson() != null ? MagazineNames.sourceJson() : "{}");
            com.nekoyukke.tarkovtacz.net.Net.sendItemSizes(sp,
                com.nekoyukke.tarkovtacz.grid.ItemSizeConfig.sourceJson() != null
                    ? com.nekoyukke.tarkovtacz.grid.ItemSizeConfig.sourceJson() : "{}");
            if (sp.isAlive())
                for (int i = 0; i < sp.getInventory().getContainerSize(); i++)
                    trimOverCapacity(sp, sp.getInventory().getItem(i));
            applyMedicalConfig();
            syncStatus(sp);
        }
    }
    /** Internal-feed gun above base capacity (extended-mag attachment, or a
     *  reload that never reached finish): trim and return excess rounds. */
    private static void trimOverCapacity(ServerPlayer player, ItemStack gun) {
        if (IGun.getIGunOrNull(gun) == null) return;
        Profile prof = TarkovTacz.profileOf(gun);
        if (prof == null || !prof.enabled || "magazine".equals(prof.feed)) return;
        if (explosive(gun, prof)) return;
        int total = TarkovTacz.totalRounds(gun);
        int capTotal = internalCapTotal(gun, total);
        if (total <= capTotal) return;
        List<GunState.Round> full = GunState.resync(GunState.queue(gun), total, caliberOf(gun));
        Map<String, Integer> grouped = new LinkedHashMap<>();
        for (GunState.Round r : full.subList(capTotal, full.size())) grouped.merge(r.encode(), 1, Integer::sum);
        for (GunState.Round r : GunState.drainOverflow(gun)) grouped.merge(r.encode(), 1, Integer::sum);
        grouped.forEach((k, n) -> { GunState.Round r = GunState.Round.decode(k);
            giveOrOverflow(player, TarkovTacz.makeAmmoDef(r.ammoId(), r.def(), n)); });
        GunState.setQueue(gun, new ArrayList<>(full.subList(0, capTotal)));
        TarkovTacz.syncCounts(gun, capTotal);
    }
    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent e) {
        if (e.getEntity() instanceof ServerPlayer sp) {
            // Player data saves before menu removed() on disconnect:
            // persist menu-held state now or it is lost.
            if (sp.containerMenu instanceof LoadoutMenu loadout)
                loadout.returnCraftingForLogout();
            if (sp.containerMenu instanceof ChestGridMenu chest)
                saveSearchState(sp, chest);
            ItemStack carried = sp.containerMenu.getCarried();
            if (Config.SECURE_POUCH_KEEP.get()
                    && carried.getItem() instanceof ContainerItem ci && ci.secure) {
                stashPouch(sp, carried);
                sp.containerMenu.setCarried(ItemStack.EMPTY);
            } else if (!carried.isEmpty() && sp.isAlive()
                    && (sp.containerMenu instanceof LoadoutMenu
                        || sp.containerMenu instanceof GridMenu
                        || sp.containerMenu instanceof ChestGridMenu)) {
                // Return the cursor stack before the save (inventory,
                // then stash/mail) instead of dropping it in removed()
                // after the save, where persistent writes would be lost.
                returnMenuStack(sp, carried);
                sp.containerMenu.setCarried(ItemStack.EMPTY);
            } else {
                stashCarriedPouchIfNoRoom(sp);
            }
        }
        clearPlayerState(e.getEntity().getUUID());
    }

    private static void msg(ServerPlayer p, String key, Object... args) {
        p.displayClientMessage(Component.translatable(key, args), true);
    }

    // ---------- commands ----------
    @SubscribeEvent
    public static void onCommands(RegisterCommandsEvent e) {
        var root = Commands.literal(TarkovTacz.MODID);
        root.then(Commands.literal("inspect").requires(s -> s.hasPermission(2)).executes(ctx -> inspect(ctx.getSource(), null))
            .then(Commands.argument("namespace", StringArgumentType.word())
                .executes(ctx -> inspect(ctx.getSource(), StringArgumentType.getString(ctx, "namespace")))));
        root.then(Commands.literal("dump").requires(s -> s.hasPermission(2))
            .executes(ctx -> dump(ctx.getSource())));
        var ammoCmd = Commands.literal("ammo");
        ammoCmd.then(Commands.literal("list").requires(s -> s.hasPermission(2))
            .executes(ctx -> ammoList(ctx.getSource(), null))
            .then(Commands.argument("caliber", StringArgumentType.string())
                .executes(ctx -> ammoList(ctx.getSource(),
                    StringArgumentType.getString(ctx, "caliber")))));
        ammoCmd.then(Commands.literal("reload").requires(s -> s.hasPermission(2))
            .executes(ctx -> {
                CommandSourceStack src = ctx.getSource(); // console-usable
                java.nio.file.Path file = AmmoTypes.configFile();
                if (file == null) { src.sendSystemMessage(Component.literal("[tarkovtacz] no config file")); return 0; }
                // Each table reloads independently: a broken ammo file
                // must not block fixing names/sizes (and vice versa).
                String err = AmmoTypes.loadFromFile(file);
                if (err != null)
                    src.sendSystemMessage(Component.literal("[tarkovtacz] ammo_types.json error (old definitions kept): " + err));
                else
                    com.nekoyukke.tarkovtacz.net.Net.broadcastTypes(AmmoTypes.sourceJson());
                String nameErr = MagazineNames.configFile() == null ? null
                    : MagazineNames.loadFromFile(MagazineNames.configFile());
                if (nameErr != null)
                    src.sendSystemMessage(Component.literal("[tarkovtacz] magazine_names.json error: " + nameErr));
                // Broken table = EMPTY on the server: broadcast "{}" so
                // clients match instead of keeping their local table.
                com.nekoyukke.tarkovtacz.net.Net.broadcastMagazineNames(
                    MagazineNames.sourceJson() != null ? MagazineNames.sourceJson() : "{}");
                var sizeFile = com.nekoyukke.tarkovtacz.grid.ItemSizeConfig.configFile();
                String sizeErr = sizeFile == null ? null
                    : com.nekoyukke.tarkovtacz.grid.ItemSizeConfig.loadFromFile(sizeFile);
                if (sizeErr != null)
                    src.sendSystemMessage(Component.literal("[tarkovtacz] item_sizes.json error: " + sizeErr));
                com.nekoyukke.tarkovtacz.net.Net.broadcastItemSizes(
                    com.nekoyukke.tarkovtacz.grid.ItemSizeConfig.sourceJson() != null
                        ? com.nekoyukke.tarkovtacz.grid.ItemSizeConfig.sourceJson() : "{}");
                // Sizes/dims may have changed under open menus: close them.
                var server = src.getServer();
                if (server != null)
                    for (var sp : server.getPlayerList().getPlayers())
                        if (sp.containerMenu instanceof LoadoutMenu
                                || sp.containerMenu instanceof GridMenu
                                || sp.containerMenu instanceof ChestGridMenu)
                            sp.closeContainer();
                src.sendSystemMessage(Component.literal("[tarkovtacz] reloaded " + AmmoTypes.all().size()
                    + " ammo types, " + MagazineNames.familyCount() + " magazine name families, item sizes"));
                return 1;
            }));
        ammoCmd.then(Commands.literal("give").requires(s -> s.hasPermission(2))
            .then(Commands.argument("caliber", StringArgumentType.string())
            .then(Commands.argument("name", StringArgumentType.word())
            .then(Commands.argument("count", IntegerArgumentType.integer(1, 640))
                .executes(ctx -> {
                    ServerPlayer p = ctx.getSource().getPlayerOrException();
                    String caliber = StringArgumentType.getString(ctx, "caliber");
                    String ammoId = caliber.contains(":") ? caliber : "tacz:" + caliber;
                    if (net.minecraft.resources.ResourceLocation.tryParse(ammoId) == null) {
                        p.sendSystemMessage(Component.literal("[tarkovtacz] invalid caliber '" + caliber + "'"));
                        return 0;
                    }
                    String name = StringArgumentType.getString(ctx, "name");
                    var def = AmmoTypes.resolve(ammoId, name, AmmoType.FMJ);
                    if (!def.id().equalsIgnoreCase(name)) {
                        p.sendSystemMessage(Component.literal("[tarkovtacz] unknown def '" + name + "' for " + caliber
                            + " (see /tarkovtacz ammo list " + caliber + ")"));
                        return 0;
                    }
                    String giveId = ammoId;
                    if (TimelessAPI.getCommonAmmoIndex(new ResourceLocation(giveId)).isEmpty()) {
                        // caliber-key form for gunpack-only calibers: eft:<token>_<type>
                        String token = switch (AmmoTypes.canonicalCaliber(ammoId)) {
                            case "12ga" -> "12g"; case "20ga" -> "2070";
                            case "366tkm" -> "366_tkm"; case "762x54" -> "762x54r";
                            case "50bmg" -> "127x99"; case "127x55" -> "127x55";
                            default -> AmmoTypes.canonicalCaliber(ammoId);
                        };
                        String cand = AmmoTypes.siblingAmmoId("eft:" + token + "_fmj", def.id());
                        if (cand != null && TimelessAPI.getCommonAmmoIndex(new ResourceLocation(cand)).isPresent())
                            giveId = cand;
                    }
                    int count = IntegerArgumentType.getInteger(ctx, "count");
                    while (count > 0) {
                        int n = Math.min(64, count); count -= n;
                        TarkovTacz.giveOrDrop(p, TarkovTacz.makeAmmoDef(giveId, def, n));
                    }
                    return 1;
                })))));
        ammoCmd.then(Commands.argument("type", StringArgumentType.word()).requires(s -> s.hasPermission(2))
            .executes(ctx -> {
                ServerPlayer p = ctx.getSource().getPlayerOrException();
                ItemStack hand = p.getMainHandItem();
                IAmmo iAmmo = IAmmo.getIAmmoOrNull(hand);
                if (iAmmo == null || GunState.isExplosiveCaliber(String.valueOf(iAmmo.getAmmoId(hand)))) {
                    msg(p, "msg.tarkovtacz.hold_ammo"); return 0;
                }
                if (!Config.ENABLE_AMMO_TYPES.get()) {
                    p.sendSystemMessage(Component.literal("[tarkovtacz] ammo types disabled in config"));
                    return 0;
                }
                String caliber = String.valueOf(iAmmo.getAmmoId(hand));
                String arg = StringArgumentType.getString(ctx, "type");
                // accept either a generic type (ap/hp/...) or a def id (m855a1); unknown = error, not FMJ
                boolean generic = java.util.Arrays.stream(AmmoType.values()).anyMatch(t -> t.id.equalsIgnoreCase(arg));
                var def = generic ? AmmoTypes.representativeOrNull(caliber, AmmoType.byId(arg))
                                      : AmmoTypes.resolve(caliber, arg, AmmoType.FMJ);
                if (def == null || (!generic && !def.id().equalsIgnoreCase(arg))) {
                    p.sendSystemMessage(Component.literal("[tarkovtacz] unknown ammo type/def '" + arg
                        + "' for " + caliber));
                    return 0;
                }
                String sibling = AmmoTypes.siblingAmmoId(caliber, def.id());
                if (sibling != null && !sibling.equals(caliber)) {
                    if (TimelessAPI.getCommonAmmoIndex(new ResourceLocation(sibling)).isEmpty()) {
                        p.sendSystemMessage(Component.literal("[tarkovtacz] named ammo '" + sibling
                            + "' does not exist in the loaded packs"));
                        return 0;
                    }
                    iAmmo.setAmmoId(hand, new ResourceLocation(sibling));
                }
                GunState.setAmmoDef(hand, def);
                msg(p, "msg.tarkovtacz.ammo_converted", def.displayName(), hand.getCount());
                return 1;
            }));
        root.then(ammoCmd);
        root.then(Commands.literal("mag").requires(s -> s.hasPermission(2)).then(Commands.argument("family", StringArgumentType.word())
            .executes(ctx -> giveMag(ctx.getSource().getPlayerOrException(), StringArgumentType.getString(ctx, "family"), 30))
            .then(Commands.argument("capacity", IntegerArgumentType.integer(1, 200))
                .executes(ctx -> giveMag(ctx.getSource().getPlayerOrException(),
                    StringArgumentType.getString(ctx, "family"), IntegerArgumentType.getInteger(ctx, "capacity"))))));
        root.then(Commands.literal("condition").requires(s -> s.hasPermission(2)).then(Commands.argument("value", DoubleArgumentType.doubleArg(0, 100))
            .executes(ctx -> {
                ServerPlayer p = ctx.getSource().getPlayerOrException();
                GunState.setCondition(p.getMainHandItem(), DoubleArgumentType.getDouble(ctx, "value"));
                return 1;
            })));
        e.getDispatcher().register(root);
    }
    // ---------- command report helpers (inspect / dump / ammo list) ----------
    private static String systemsLine() {
        return "systems grid=" + Config.ENABLE_GRID.get()
            + " ammoTypes=" + Config.ENABLE_AMMO_TYPES.get()
            + " jam=" + Config.ENABLE_JAM.get()
            + " magazines=" + Config.ENABLE_MAGAZINES.get();
    }
    private static Map<String, List<AmmoTypes.AmmoDef>> ammoByCaliber() {
        Map<String, List<AmmoTypes.AmmoDef>> byCaliber = new TreeMap<>();
        for (AmmoTypes.AmmoDef v : AmmoTypes.all())
            byCaliber.computeIfAbsent(v.caliber(), k -> new ArrayList<>()).add(v);
        return byCaliber;
    }
    private static String ammoLine(String caliber, List<AmmoTypes.AmmoDef> list,
                                   boolean flags) {
        StringBuilder sb = new StringBuilder(caliber).append(": ");
        for (AmmoTypes.AmmoDef v : list) {
            sb.append(v.id()).append("(pen").append(String.format("%.0f", v.penetration()))
              .append("/dmg").append(String.format("%.2f", v.damage()));
            if (flags)
                sb.append(v.tracer() ? "/tracer" : "").append(v.subsonic() ? "/sub" : "");
            sb.append(") ");
        }
        return sb.toString();
    }
    private static Profile profileOfGun(Map.Entry<ResourceLocation, CommonGunIndex> en) {
        String caliber = String.valueOf(en.getValue().getGunData().getAmmoId());
        String feed = en.getValue().getGunData().getReloadData().getType() == FeedType.MAGAZINE
            ? "magazine" : "internal";
        if (!Config.ENABLE_MAGAZINES.get()) feed = "internal"; // reflect system OFF
        return Profile.resolve(en.getKey().toString(), en.getKey().getPath(),
            caliber, feed, en.getValue().getType());
    }
    private static int ammoList(CommandSourceStack p, String caliberFilter) {
        for (var en : ammoByCaliber().entrySet()) {
            if (caliberFilter != null && !en.getKey().equals(AmmoTypes.canonicalCaliber(caliberFilter))) continue;
            p.sendSystemMessage(Component.literal(
                "[tarkovtacz] " + ammoLine(en.getKey(), en.getValue(), true)));
        }
        return 1;
    }
    private static int giveMag(ServerPlayer p, String family, int capacity) {
        TarkovTacz.giveOrDrop(p, TarkovTacz.makeMagazine(family, capacity));
        return 1;
    }
    private static List<Map.Entry<ResourceLocation, CommonGunIndex>> allGuns() {
        List<Map.Entry<ResourceLocation, CommonGunIndex>> guns = new ArrayList<>(TimelessAPI.getAllCommonGunIndex());
        guns.sort(Comparator.comparing(en -> en.getKey().toString()));
        return guns;
    }
    private static String describeGun(ResourceLocation gunId, CommonGunIndex idx) {
        String caliber = String.valueOf(idx.getGunData().getAmmoId());
        Profile prof = profileOfGun(Map.entry(gunId, idx));
        var parsed = AmmoTypes.parseAmmoId(caliber);
        var def = AmmoTypes.resolve(caliber, null, AmmoType.FMJ);
        int[] ext = idx.getGunData().getExtendedMagAmmoAmount();
        return gunId + " type=" + idx.getType()
            + " caliber=" + parsed.caliber() + " baseAmmo=" + caliber
            + " currentType=" + (parsed.named() ? def.id() + "(pen" + String.format("%.0f", def.penetration()) + ")" : "-")
            + " feed=" + prof.feed + (prof.explosive ? "(explosive)" : "")
            + " family=" + ("magazine".equals(prof.feed) ? prof.family : "-") + " rule=" + prof.familyRule
            + " cap=" + idx.getGunData().getAmmoAmount()
            + (ext != null && ext.length > 0 ? "/" + java.util.Arrays.toString(ext) : "")
            + " script=" + (idx.getGunData().getScript() == null ? "-" : idx.getGunData().getScript());
    }
    private static int inspect(CommandSourceStack p, String namespace) {
        var guns = allGuns();
        Map<String, Integer> byNs = new TreeMap<>();
        Set<String> calibers = new TreeSet<>();
        for (var en : guns) {
            byNs.merge(en.getKey().getNamespace(), 1, Integer::sum);
            calibers.add(String.valueOf(en.getValue().getGunData().getAmmoId()));
        }
        boolean arcana = net.minecraftforge.fml.ModList.get().getMods().stream()
            .anyMatch(m -> ArcanaCompat.isArcanaModId(m.getModId()));
        p.sendSystemMessage(Component.literal("[tarkovtacz] " + systemsLine()));
        p.sendSystemMessage(Component.literal("[tarkovtacz] guns=" + guns.size() + " namespaces=" + byNs
            + " calibers=" + calibers.size() + " arcana=" + arcana));
        Map<String, Integer> typeCounts = new TreeMap<>();
        for (AmmoTypes.AmmoDef v : AmmoTypes.all()) typeCounts.merge(v.caliber(), 1, Integer::sum);
        p.sendSystemMessage(Component.literal("[tarkovtacz] ammo types by caliber: " + typeCounts
            + " (config: " + AmmoTypes.configFile() + ")"));
        int shown = 0;
        for (var en : guns) {
            if (namespace != null && !en.getKey().getNamespace().equals(namespace)) continue;
            if (++shown > 200) { p.sendSystemMessage(Component.literal("... (truncated, use dump)")); break; }
            p.sendSystemMessage(Component.literal(describeGun(en.getKey(), en.getValue())));
        }
        return 1;
    }
    private static int dump(CommandSourceStack p) {
        try {
            Path dir = net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get();
            Path file = dir.resolve("tarkovtacz-dump.txt");
            StringBuilder sb = new StringBuilder();
            sb.append("# ").append(systemsLine()).append('\n');
            sb.append("# tarkovtacz control dump. Copy lines into config profiles to override.\n");
            sb.append("# format: <gunId>;family=<family>;feed=magazine|internal;jamMul=1.0;damageMul=1.0\n");
            for (var en : allGuns()) {
                Profile prof = profileOfGun(en);
                sb.append("# ").append(describeGun(en.getKey(), en.getValue())).append('\n');
                // config copy-paste template line (dump's unique value)
                sb.append(en.getKey()).append(";family=").append(prof.family).append(";feed=").append(prof.feed).append('\n');
            }
            sb.append("# ammo types (edit config/tarkovtacz/ammo_types.json, then /tarkovtacz ammo reload)\n");
            ammoByCaliber().forEach((cal, list) ->
                sb.append("# ").append(ammoLine(cal, list, false)).append('\n'));
            Files.writeString(file, sb.toString());
            p.sendSystemMessage(Component.literal("[tarkovtacz] wrote " + file));
            return 1;
        } catch (IOException ex) {
            p.sendSystemMessage(Component.literal("[tarkovtacz] dump failed: " + ex.getMessage()));
            return 0;
        }
    }

    /** Cleaning kit in the offhand + gun in the main hand: with guns
     *  banned from the offhand (offhandAllowGuns=false) the kit-main /
     *  gun-offhand gesture no longer works, so Shift+right-click cleans
     *  from this side too. Server-side only: cancelling on the client
     *  would stop the use packet from ever reaching the server. */
    @SubscribeEvent
    public static void onRightClickItem(PlayerInteractEvent.RightClickItem e) {
        if (e.getLevel().isClientSide || !(e.getEntity() instanceof ServerPlayer player)) return;
        if (e.getHand() != net.minecraft.world.InteractionHand.MAIN_HAND) return;
        if (!player.isShiftKeyDown() || player.isSpectator()) return;
        ItemStack gun = player.getMainHandItem();
        ItemStack kit = player.getOffhandItem();
        if (IGun.getIGunOrNull(gun) == null
                || !(kit.getItem() instanceof SimpleItems.CleaningKit)) return;
        e.setCanceled(true);
        e.setCancellationResult(net.minecraft.world.InteractionResult.SUCCESS);
        if (SimpleItems.CleaningKit.needsCleaning(gun))
            SimpleItems.CleaningKit.clean(player, gun, kit);
    }
    @SubscribeEvent
    public static void onPickup(EntityItemPickupEvent e) {
        if (!(e.getEntity() instanceof ServerPlayer player)) return;
        // Sort on the next tick (pickup is not final yet): pouch limit,
        // offhand gun and shulker-hidden pouches apply to pickups too.
        PENDING_ENFORCE.add(player.getUUID());
        trimOverCapacity(player, e.getItem().getItem());
        if (!Config.STARTER_MAGAZINE.get() || !Config.ENABLE_MAGAZINES.get()) return;
        ItemStack gun = e.getItem().getItem();
        if (IGun.getIGunOrNull(gun) == null) return;
        Profile prof = TarkovTacz.profileOf(gun);
        if (prof == null || !prof.enabled || !"magazine".equals(prof.feed)) return;
        // only if player carries no fitting magazine at all (loaded or empty),
        // and only once per gun stack (drop/pickup must not farm magazines)
        if (GunState.peek(gun).getBoolean("starterMagGiven")) return;
        // Delay to next tick: pickup is not final yet, and giving the magazine now
        // could fill the last free slot so the gun itself cannot be picked up.
        PENDING_STARTER.put(player.getUUID(), gun);
    }
    private static final Map<UUID, ItemStack> PENDING_STARTER = new ConcurrentHashMap<>();
    private static void processStarter(ServerPlayer player) {
        ItemStack gun = PENDING_STARTER.remove(player.getUUID());
        if (gun == null || !player.getInventory().contains(gun)) return;
        if (GunState.peek(gun).getBoolean("starterMagGiven")) return;
        Profile prof = TarkovTacz.profileOf(gun);
        if (prof == null || !prof.enabled || !"magazine".equals(prof.feed) || explosive(gun, prof)) return;
        // Fitting magazine anywhere (not just search scope) counts.
        if (MagSearch.findBest(player, gun, prof, true, MagSearch.Scope.ALL).isPresent()) return;
        int cap = TarkovTacz.standardCapacity(gun);
        ItemStack starter = TarkovTacz.makeMagazine(prof.family, Math.min(cap, prof.capFor(prof.family)));
        if (!MagSearch.hasReturnSpace(player, starter, MagSearch.Scope.ALL, null))
            return; // no room anywhere: retry on next pickup, flag untouched
        GunState.tag(gun).putBoolean("starterMagGiven", true);
        MagSearch.returnMagazine(player, starter, MagSearch.Scope.ALL);
        msg(player, "msg.tarkovtacz.starter_magazine", prof.family);
    }

    // ================= v1.4.0: weight / body / equip / chest grid =================
    private static final java.util.UUID WEIGHT_MODIFIER_ID =
        java.util.UUID.fromString("7a3c1e20-1400-4000-8000-000000000001");
    private static final Map<UUID, Float> LAST_WEIGHT = new ConcurrentHashMap<>();
    private static final Map<UUID, Float> LAST_HEALTH = new ConcurrentHashMap<>();
    private static final Map<UUID, Float> LAST_MAX_HEALTH = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> LAST_STATUS_FLAGS = new ConcurrentHashMap<>();
    private record PendingLethal(net.minecraft.world.damagesource.DamageSource source, long dueTick) {}
    private static final Map<UUID, PendingLethal> PENDING_LETHAL = new ConcurrentHashMap<>();
    private static final Map<UUID, int[]> LAST_EQUIP_SNAPSHOT = new ConcurrentHashMap<>();
    private static int stackHash(ItemStack s) {
        if (s == null || s.isEmpty()) return 0;
        int h = s.getItem().hashCode() * 31 + s.getCount();
        if (s.hasTag()) h = h * 31 + s.getTag().hashCode();
        return h;
    }
    private static boolean syncable(ItemStack s) {
        return s == null || s.isEmpty() || !s.hasTag()
            || s.getTag().toString().length() <= 180_000;
    }
    private static boolean bleedGuard = false;
    private static boolean limbKillGuard = false;

    static void applyMedicalConfig() {
        MedicalItems.painkillerDurationTicks = Config.PAINKILLER_TICKS.get();
        MedicalItems.medkitMaxCharges = Config.MEDKIT_CHARGES.get();
        MedicalItems.medkitHealPerCharge = Config.MEDKIT_HEAL.get().floatValue();
        MedicalItems.cmsUseTicks = Config.CMS_USE_TICKS.get();
        MedicalItems.cmsMaxUses = Config.CMS_USES.get();
        MedicalItems.cmsCapMin = Config.CMS_CAP_MIN.get();
        MedicalItems.cmsCapMax = Config.CMS_CAP_MAX.get();
        Weights.setOverrides(new ArrayList<>(Config.WEIGHT_OVERRIDES.get()));
        Weights.containerWeightBaseKg = Config.CONTAINER_WEIGHT_BASE.get();
        Weights.containerWeightPerCellKg = Config.CONTAINER_WEIGHT_PER_CELL.get();
    }
    private static Weights.PenaltyParams penaltyParams() {
        return new Weights.PenaltyParams(Config.WEIGHT_SOFT_LIMIT.get(), Config.WEIGHT_HARD_LIMIT.get(),
            Config.WEIGHT_SPEED_PENALTY.get(), Config.WEIGHT_JUMP_PENALTY.get(),
            1.0 + Config.WEIGHT_HUNGER_FACTOR.get());
    }
    public static double totalWeightKg(ServerPlayer player) {
        double kg = Weights.totalWeightKg(player);
        kg += Weights.weightOf(player.containerMenu.getCarried());
        if (player.containerMenu instanceof LoadoutMenu lm)
            for (ItemStack s : lm.craftStacks()) kg += Weights.weightOf(s);
        for (ItemStack worn : PlayerData.equippedStacks(player)) kg += Weights.weightOf(worn);
        for (ItemStack s : Loadout.pocketContents(player)) kg += Weights.weightOf(s);
        return kg;
    }
    private static double armReloadFactor(ServerPlayer player) {
        if (!Config.ENABLE_LIMB_DAMAGE.get()) return 1.0;
        return BodyHealth.load(player).aimSwayMultiplier();
    }
    public static void syncStatus(ServerPlayer player) { syncStatus(player, null); }
    /** @param knownKg precomputed total weight (avoids a second full scan). */
    public static void syncStatus(ServerPlayer player, Double knownKg) {
        boolean limbEnabled = Config.ENABLE_LIMB_DAMAGE.get();
        BodyHealth body = BodyHealth.load(player);
        float[] hp = new float[BodyHealth.Part.values().length];
        int bleed = 0, fracture = 0, heavyBleed = 0;
        for (BodyHealth.Part part : BodyHealth.Part.values()) {
            hp[part.ordinal()] = limbEnabled ? (float) body.hp(part) : -1f; // -1: HUD hidden
            if (limbEnabled && body.isBleeding(part)) bleed |= 1 << part.ordinal();
            if (limbEnabled && body.bleedLevel(part) == BodyHealth.BleedLevel.HEAVY) heavyBleed |= 1 << part.ordinal();
            if (limbEnabled && body.isFractured(part)) fracture |= 1 << part.ordinal();
        }
        float kg = Config.ENABLE_WEIGHT.get() && !player.getAbilities().instabuild && !player.isSpectator()
            ? (float) (knownKg != null ? knownKg : totalWeightKg(player)) : -1f;
        Weights.PenaltyParams params = penaltyParams();
        // Worn containers sync only when their contents actually changed
        // (status syncs can fire every 10 ticks while bleeding/on PK).
        ItemStack rig = PlayerData.get(player, PlayerData.EquipSlot.RIG);
        ItemStack backpack = PlayerData.get(player, PlayerData.EquipSlot.BACKPACK);
        ItemStack pockets = Loadout.pocketsStack(player);
        // Hash-based change detection: stringifying three containers
        // every sync was the tick cost with huge-NBT contents.
        int[] snapshot = {stackHash(rig), stackHash(backpack), stackHash(pockets)};
        int[] last = LAST_EQUIP_SNAPSHOT.put(player.getUUID(), snapshot);
        boolean rigChanged = last == null || last[0] != snapshot[0];
        boolean backpackChanged = last == null || last[1] != snapshot[1];
        boolean pocketsChanged = last == null || last.length < 3 || last[2] != snapshot[2];
        // Payload guard: a giant-NBT container must not disconnect the
        // client; send empty mirror instead (reload detection degrades).
        if (rigChanged && !syncable(rig)) rig = ItemStack.EMPTY;
        if (backpackChanged && !syncable(backpack)) backpack = ItemStack.EMPTY;
        if (pocketsChanged && !syncable(pockets)) pockets = ItemStack.EMPTY;
        com.nekoyukke.tarkovtacz.net.Net.sendStatus(player,
            new com.nekoyukke.tarkovtacz.net.Net.StatusSync(kg, hp, bleed, fracture, heavyBleed,
                limbEnabled && body.inPain(),
                limbEnabled ? body.painkillerTicks() : 0,
                (float) params.softKg(), (float) params.hardKg(),
                Config.MEDKIT_HEAL.get().floatValue(), Config.MEDKIT_CHARGES.get(),
                Config.PAINKILLER_TICKS.get(),
                rigChanged, rigChanged ? rig : ItemStack.EMPTY,
                backpackChanged, backpackChanged ? backpack : ItemStack.EMPTY,
                Loadout.overhaulEnabled(), Loadout.weaponSlotsEnabled(),
                pocketsChanged, pocketsChanged ? pockets : ItemStack.EMPTY,
                String.join(",", Config.PRIMARY_WEAPON_TYPES.get()),
                String.join(",", Config.SIDEARM_WEAPON_TYPES.get()),
                Config.QUICK_SLOT_ALLOW_GUNS.get(),
                Config.MAG_SEARCH_SCOPE.get(),
                (Config.ENABLE_MAGAZINES.get() ? 1 : 0)
                    | (Config.ENABLE_JAM.get() ? 2 : 0)
                    | (Config.ENABLE_AMMO_TYPES.get() ? 4 : 0)
                    | (Config.ENABLE_EQUIP.get() ? 8 : 0)
                    | (Config.ENABLE_GRID.get() ? 16 : 0)
                    | (Config.ENABLE_CHEST_GRID.get() ? 32 : 0)
                    | (Config.ENABLE_MEDICAL_CANCEL.get() ? 64 : 0)
                    | (StashMail.stashEnabled() ? 128 : 0)
                    | (StashMail.mailEnabled() ? 256 : 0)
                    | (Config.OFFHAND_ALLOW_GUNS.get() ? 512 : 0)
                    | (Config.ENABLE_SICC_CASE.get() ? 1024 : 0)));
    }
    private static void processWeightAndBody(ServerPlayer player, long now) {
        if ((now + player.getId()) % 10 != 0) return;
        boolean creative = player.getAbilities().instabuild;
        boolean spectator = player.isSpectator();
        BodyHealth body = BodyHealth.load(player);
        boolean bodyDirty = false;
        boolean limbEnabled = Config.ENABLE_LIMB_DAMAGE.get();
        boolean bleedChanged = false;
        if (!limbEnabled) {
            // Disabled mid-game: penalties/bleeding stop, HUD hides, and a
            // blacked vital part is restored to 1 so re-enabling (or the
            // stored state) cannot soft-lock the player. State is kept.
            if (body.restoreVitalFloor()) bodyDirty = true;
            // Track vanilla HP while disabled too, or healing done with
            // limb damage off lands on limbs all at once when re-enabled.
            LAST_HEALTH.put(player.getUUID(), player.getHealth());
            LAST_MAX_HEALTH.put(player.getUUID(), player.getMaxHealth());
        } else if (!creative && !spectator && player.isAlive()) {
            // Re-arm lethal state (disconnect/mode flip before the
            // pending kill tick must not leave head/thorax 0 alive).
            if (body.isLethal()) scheduleLethal(player, player.damageSources().magic(), now);
            if (body.painkillerTicks() > 0) { body.tickPainkiller(10); bodyDirty = true; }
            body.tickFreshWounds(10);
            // Blacked stomach: energy/hydration drain much faster (EFT x5).
            if (body.isBlackedOut(BodyHealth.Part.STOMACH))
                player.causeFoodExhaustion(0.02f);
            // Pain (fracture/blacked/heavy bleed, no painkiller): no sprint (EFT).
            if (body.inPain() && player.isSprinting())
                player.setSprinting(false);
            // Bleeding every 40 ticks (2s). Cadence must use the same offset
            // as the 10-tick gate: (now+id)%40==0 is reachable for every id.
            // EFT: light ~1.36 HP/6s, heavy ~1.53 HP/4s from every
            // non-blacked part; head/thorax bleeding to 0 does not kill
            // until total HP is exhausted or more damage lands.
            if ((now + player.getId()) % 40 == 0 && body.anyBleeding()) {
                float light = Config.LIGHT_BLEED_RATE.get().floatValue();
                float heavy = Config.HEAVY_BLEED_RATE.get().floatValue();
                if (body.bleedDrain(light, heavy) > 0) {
                    boolean lethal = body.applyBleedTick(light, heavy);
                    bleedChanged = true; // HUD sync below (bodyDirty is cleared by save)
                    BodyHealth.save(player, body);
                    if (lethal) {
                        scheduleLethal(player, player.damageSources().magic(), now);
                    } else {
                        bleedGuard = true;
                        try { player.hurt(player.damageSources().magic(), 0.5f); }
                        finally { bleedGuard = false; }
                        player.causeFoodExhaustion(body.anyHeavyBleeding() ? 0.1f : 0.05f);
                    }
                }
            }
            // Vanilla healing (food regen, potions) restores limbs too,
            // distributed over damaged parts. A max-health increase
            // (health boost) is not healing and does not count.
            float health = player.getHealth();
            float maxHealth = player.getMaxHealth();
            Float lastHealth = LAST_HEALTH.put(player.getUUID(), health);
            Float lastMax = LAST_MAX_HEALTH.put(player.getUUID(), maxHealth);
            if (lastHealth != null && health > lastHealth && body.hasHealableDamage()) {
                float boostGain = lastMax == null ? 0 : Math.max(0, maxHealth - lastMax);
                float healed = health - lastHealth - boostGain;
                if (healed > 0) {
                    body.healMostDamaged((float) (healed * Config.LIMB_DAMAGE_SCALE.get()));
                    bodyDirty = true;
                }
            }
        } else {
            LAST_HEALTH.put(player.getUUID(), player.getHealth());
            LAST_MAX_HEALTH.put(player.getUUID(), player.getMaxHealth());
        }
        if (bodyDirty) BodyHealth.save(player, body);
        // Movement penalty: weight x limb state, one transient modifier.
        double mul = 1.0;
        double kg = 0;
        if (!creative && !spectator && player.isAlive()) {
            if (Config.ENABLE_WEIGHT.get()) {
                kg = totalWeightKg(player);
                mul *= Weights.speedMultiplier(kg, penaltyParams());
                if (kg >= penaltyParams().hardKg() && player.isSprinting()) {
                    player.setSprinting(false);
                    if (now % 100 == 0) msg(player, "msg.tarkovtacz.overweight");
                }
                // Hunger drain only for actual ground movement: not in a
                // vehicle, not flying, not spectating.
                boolean moving = player.isSprinting()
                    || player.getDeltaMovement().horizontalDistanceSqr() > 0.01;
                if (moving && player.getVehicle() == null && !player.getAbilities().flying)
                    player.causeFoodExhaustion((float) (0.01 * (Weights.hungerMultiplier(kg, penaltyParams()) - 1.0)));
            }
            if (limbEnabled) mul *= body.limbSpeedMultiplier();
        }
        var attr = player.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
        if (attr != null) {
            attr.removeModifier(WEIGHT_MODIFIER_ID);
            if (Math.abs(mul - 1.0) > 0.001)
                attr.addTransientModifier(new net.minecraft.world.entity.ai.attributes.AttributeModifier(
                    WEIGHT_MODIFIER_ID, "tarkovtacz weight/limb", mul - 1.0,
                    net.minecraft.world.entity.ai.attributes.AttributeModifier.Operation.MULTIPLY_TOTAL));
        }
        int flags = (Config.ENABLE_WEIGHT.get() ? 1 : 0) | (limbEnabled ? 2 : 0)
            | (creative ? 4 : 0) | (spectator ? 8 : 0);
        Integer lastFlags = LAST_STATUS_FLAGS.put(player.getUUID(), flags);
        Float lastKg = LAST_WEIGHT.get(player.getUUID());
        if (bodyDirty || bleedChanged || lastKg == null || Math.abs(lastKg - kg) > 0.1
                || lastFlags == null || lastFlags != flags) {
            LAST_WEIGHT.put(player.getUUID(), (float) kg);
            syncStatus(player, kg);
        }
    }

    /** Limb-lethal: die next tick through the original damage source so
     *  totem of undying, kill credit and death messages all apply, and a
     *  vanilla death from the same hit does not double-fire. */
    private static void scheduleLethal(ServerPlayer player,
                                       net.minecraft.world.damagesource.DamageSource source, long now) {
        PENDING_LETHAL.putIfAbsent(player.getUUID(), new PendingLethal(source, now + 1));
    }
    private static void processPendingLethal(ServerPlayer player, long now) {
        PendingLethal pending = PENDING_LETHAL.get(player.getUUID());
        if (pending == null || now < pending.dueTick()) return;
        PENDING_LETHAL.remove(player.getUUID());
        if (!player.isAlive() || player.isSpectator() || player.getAbilities().instabuild) return;
        if (!Config.ENABLE_LIMB_DAMAGE.get()) return;
        BodyHealth body = BodyHealth.load(player);
        if (!body.isLethal()) return; // healed / restored meanwhile
        limbKillGuard = true;
        try { player.hurt(pending.source(), Float.MAX_VALUE / 4); }
        finally { limbKillGuard = false; }
        if (player.isAlive()) {
            // Totem (or another mod) saved them. The totem event handler
            // already applied the partial heal; only if the body is still
            // lethal (another mod's save, no totem event) apply it here so
            // the lethal state does not immediately re-trigger.
            BodyHealth after = BodyHealth.load(player);
            if (after.isLethal()) {
                after.totemPartialHeal(Config.TOTEM_VITAL_HEAL_FRACTION.get(),
                    Config.TOTEM_OTHER_HEAL_FRACTION.get());
                BodyHealth.save(player, after);
            }
            syncStatus(player);
        }
    }
    /** Totem of undying fired (vanilla lethal hit or limb-lethal kill):
     *  partial limb heal only (v1.4.2) — vital parts to
     *  totemVitalHealFraction of max, others to totemOtherHealFraction,
     *  bleeding/fractures remain. Vanilla totem effects (1 HP, regen,
     *  fire resistance, absorption) are untouched; the regen then heals
     *  limbs gradually through the usual vanilla-healing sync. */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onUseTotem(LivingUseTotemEvent e) {
        if (!Config.ENABLE_LIMB_DAMAGE.get()) return;
        if (!(e.getEntity() instanceof ServerPlayer player)) return;
        BodyHealth body = BodyHealth.load(player);
        if (body.totemPartialHeal(Config.TOTEM_VITAL_HEAL_FRACTION.get(),
                Config.TOTEM_OTHER_HEAL_FRACTION.get())) {
            BodyHealth.save(player, body);
            syncStatus(player);
        }
    }
    @SubscribeEvent
    public static void onJump(net.minecraftforge.event.entity.living.LivingEvent.LivingJumpEvent e) {
        if (!(e.getEntity() instanceof ServerPlayer player)) return;
        if (player.isSpectator()) return;
        if (!Config.ENABLE_WEIGHT.get() && !Config.ENABLE_LIMB_DAMAGE.get()) return;
        if (player.getAbilities().instabuild) return;
        double mul = Config.ENABLE_WEIGHT.get()
            ? Weights.jumpMultiplier(totalWeightKg(player), penaltyParams()) : 1.0;
        if (Config.ENABLE_LIMB_DAMAGE.get())
            mul *= Math.max(0.4, BodyHealth.load(player).limbSpeedMultiplier());
        if (mul < 0.999) {
            var v = player.getDeltaMovement();
            player.setDeltaMovement(v.x, v.y * mul, v.z);
        }
    }
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onLimbHurt(LivingHurtEvent e) {
        if (bleedGuard || limbKillGuard || !Config.ENABLE_LIMB_DAMAGE.get()) return;
        if (!(e.getEntity() instanceof ServerPlayer player)) return;
        if (player.getAbilities().instabuild || player.isSpectator() || !player.isAlive()
                || e.getAmount() <= 0) return;
        // Absorption hearts soak damage before it reaches the body.
        float effective = BodyHealth.effectiveAfterAbsorption(e.getAmount(), player.getAbsorptionAmount());
        if (effective <= 0) return;
        var source = e.getSource();
        String msgId = source.getMsgId();
        // Poison / starvation are exactly vanilla (v1.4.2): poison stops
        // at 1 HP, starvation at the difficulty floor. No limb effect at
        // all, so parts can never black out or turn lethal from them.
        if (BodyHealth.isVanillaOnlyDamage(msgId)) return;
        BodyHealth.DamageKind kind;
        if (source.is(net.minecraft.tags.DamageTypeTags.IS_FALL)) kind = BodyHealth.DamageKind.FALL;
        else if (source.is(net.minecraft.tags.DamageTypeTags.IS_EXPLOSION)) kind = BodyHealth.DamageKind.EXPLOSION;
        else if (msgId.contains("tacz") || msgId.contains("gun") || msgId.contains("bullet")
                || source.getDirectEntity() instanceof net.minecraft.world.entity.projectile.Projectile)
            kind = BodyHealth.DamageKind.GUNSHOT;
        else if (source.getEntity() instanceof LivingEntity) kind = BodyHealth.DamageKind.MELEE;
        else kind = BodyHealth.DamageKind.OTHER;
        BodyHealth body = BodyHealth.load(player);
        float limbAmount = (float) (effective * Config.LIMB_DAMAGE_SCALE.get());
        BodyHealth.DamageResult r;
        if (kind == BodyHealth.DamageKind.OTHER) {
            // Environment damage (fire, drown, suffocate, wither; poison
            // and starvation returned above) spreads over the whole body.
            // Hits the player's vanilla HP survives keep vital parts
            // at >= 1 HP.
            boolean vanillaSurvives = player.getHealth() - effective > 0;
            r = body.applyDamageSpread(limbAmount, vanillaSurvives ? 1f : 0f);
        } else if (kind == BodyHealth.DamageKind.FALL) {
            // EFT fall: both legs take the damage; fracture chance per leg
            // rises with fall height (vanilla fall damage HP). Small drops
            // never fracture. Light bleeding is possible on hard falls.
            double fracChance = BodyHealth.fallFractureChance(effective,
                Config.FALL_FRACTURE_THRESHOLD.get(), Config.FALL_FRACTURE_SLOPE.get());
            r = null;
            for (BodyHealth.Part leg : new BodyHealth.Part[]{BodyHealth.Part.LEG_L, BodyHealth.Part.LEG_R}) {
                BodyHealth.DamageResult lr = body.applyDamage(leg, limbAmount / 2f, kind, RNG,
                    Config.BLEED_CHANCE.get() * 0.3, fracChance, 0.0,
                    Config.SPREAD_LEG.get(),
                    Config.BLEED_MIN_DAMAGE.get(), 0.0); // fall fracture has its own threshold
                if (r == null || lr.lethal()) r = lr;
            }
        } else {
            double relHeight = 0.65;
            var direct = source.getDirectEntity();
            if (direct != null && direct != source.getEntity())
                relHeight = (direct.getY() - player.getY()) / Math.max(0.1, player.getBbHeight());
            else if (kind == BodyHealth.DamageKind.GUNSHOT
                    && source.getEntity() instanceof LivingEntity attacker)
                relHeight = (attacker.getEyeY() - player.getY()) / Math.max(0.1, player.getBbHeight());
            BodyHealth.Part part = BodyHealth.estimatePart(relHeight, kind, RNG);
            double heavyChance = kind == BodyHealth.DamageKind.GUNSHOT
                ? Config.HEAVY_BLEED_CHANCE.get()
                : kind == BodyHealth.DamageKind.EXPLOSION ? 0.15 : 0.0;
            double spreadMul = part.isArm() ? Config.SPREAD_ARM.get()
                : part.isLeg() ? Config.SPREAD_LEG.get()
                : part == BodyHealth.Part.STOMACH ? Config.SPREAD_STOMACH.get() : 1.0;
            r = body.applyDamage(part, limbAmount, kind, RNG,
                Config.BLEED_CHANCE.get(), Config.FRACTURE_CHANCE.get(),
                heavyChance, spreadMul,
                Config.BLEED_MIN_DAMAGE.get(), Config.FRACTURE_MIN_DAMAGE.get());
        }
        BodyHealth.save(player, body);
        syncStatus(player);
        if (r.lethal()) scheduleLethal(player, source, now());
    }

    // ---------- equip keys ----------
    public static void handleEquipAction(ServerPlayer player, int action) {
        if (action < 0 || action > 3) return; // invalid values never become valid actions
        if (!Config.ENABLE_EQUIP.get() && action < 2) return;
        PlayerData.EquipSlot slot = (action % 2 == 0)
            ? PlayerData.EquipSlot.RIG : PlayerData.EquipSlot.BACKPACK;
        if (action >= 2) { // unequip into inventory, then stash/mail (never vanish)
            ItemStack worn = PlayerData.clear(player, slot);
            if (!worn.isEmpty()) {
                if (worn.getCount() > 1) { // corrupt count: split, return every copy
                    ItemStack excess = worn.copy(); excess.setCount(worn.getCount() - 1);
                    worn.setCount(1);
                    giveOrOverflow(player, excess);
                }
                giveOrOverflow(player, worn);
                msg(player, "msg.tarkovtacz.unequipped", worn.getHoverName());
                syncStatus(player);
            }
            return;
        }
        if (!Config.ENABLE_GRID.get()) return;
        // v1.7.1: the loadout screen's gear tab is the canonical worn-
        // container view (in-screen equip/unequip lives there too), so
        // N/B open it instead of the single-container grid. The single
        // grid remains only as the fallback for configurations with no
        // loadout UI (overhaul + stash + mail all off), where it is the
        // only way to reach worn contents. Shift+N/B unequip is kept.
        if (Loadout.loadoutUiEnabled()) { openLoadout(player, LoadoutMenu.TAB_GEAR); return; }
        ItemStack worn = PlayerData.get(player, slot);
        if (worn.isEmpty()) { msg(player, "msg.tarkovtacz.nothing_equipped"); return; }
        if (!(worn.getItem() instanceof ContainerItem ci)) return;
        UUID uuid = PlayerData.prepareOpen(player, slot);
        if (uuid == null) return;
        int ordinal = slot.ordinal();
        net.minecraftforge.network.NetworkHooks.openScreen(player, new net.minecraft.world.SimpleMenuProvider(
            (id, inv, p) -> new GridMenu(id, inv, net.minecraft.world.InteractionHand.MAIN_HAND, uuid, ci.cols(), ci.rows(), ordinal),
            worn.getHoverName()),
            buf -> { buf.writeEnum(net.minecraft.world.InteractionHand.MAIN_HAND); buf.writeUUID(uuid);
                     buf.writeVarInt(ci.cols()); buf.writeVarInt(ci.rows()); buf.writeByte(ordinal); });
    }


    // ---------- v1.6.0 loadout (inventory overhaul / weapon slots) ----------
    public static void openLoadout(ServerPlayer player) {
        openLoadout(player, LoadoutMenu.TAB_GEAR);
    }
    public static void openLoadout(ServerPlayer player, int tab) {
        // Stash/mail alone also open the loadout screen (their UI lives
        // there); pockets/sorting still require the overhaul itself.
        if (!Loadout.loadoutUiEnabled()) return;
        int[][] dims = LoadoutMenu.dimsFor(player);
        boolean mail = StashMail.mailEnabled();
        net.minecraftforge.network.NetworkHooks.openScreen(player,
            new net.minecraft.world.SimpleMenuProvider(
                (id, inv, p) -> {
                    LoadoutMenu menu = new LoadoutMenu(id, inv, dims, mail);
                    menu.setActiveTab(tab); // refused when unavailable
                    return menu;
                },
                Component.translatable("screen.tarkovtacz.loadout")),
            buf -> LoadoutMenu.writeDims(buf, dims, mail));
    }
    /** Overhaul turned off: pocket contents return to the vanilla
     *  inventory, then stash/mail, so nothing is stranded invisible. */
    public static void evacuatePockets(ServerPlayer player) {
        for (ItemStack s : Loadout.extractPockets(player))
            giveOrOverflow(player, s);
    }
    /** Insert into pockets -> worn rig -> worn backpack (the grid head
     *  of Loadout.sortingDestinationOrder). Returns leftover count.
     *  Container items never nest. Worn containers are skipped when
     *  equip is disabled (inert storage). */
    private static int insertIntoLoadoutGrids(ServerPlayer player, ItemStack stack) {
        if (stack.isEmpty() || stack.getItem() instanceof ContainerItem) return stack.getCount();
        ItemStack moving = stack.copy();
        for (Loadout.ShiftDest dest : Loadout.sortingDestinationOrder()) {
            if (moving.isEmpty()) return 0;
            if (dest == Loadout.ShiftDest.POCKETS || dest == Loadout.ShiftDest.RIG
                    || dest == Loadout.ShiftDest.BACKPACK)
                insertIntoGridDest(player, moving, dest);
        }
        return moving.getCount();
    }
    /** One grid destination of the sorting order; mutates moving down. */
    private static void insertIntoGridDest(ServerPlayer player, ItemStack moving,
                                           Loadout.ShiftDest dest) {
        if (moving.isEmpty() || moving.getItem() instanceof ContainerItem) return;
        if (dest == Loadout.ShiftDest.POCKETS) {
            // Pockets only while the overhaul is on: with it off there is
            // no loadout screen, so filing items there made them invisible.
            if (!Loadout.overhaulEnabled()) return;
            Loadout.sanitizePockets(player, s -> giveOrOverflow(player, s));
            int[] dims = Loadout.pocketDims();
            ItemStack pockets = Loadout.pocketsStack(player);
            int leftover = GridStore.insert(pockets, dims[0], dims[1], moving,
                Nesting.GridKind.POCKETS, Nesting.siccEnabled());
            if (leftover < moving.getCount()) {
                Loadout.setPocketsStack(player, pockets);
                moving.setCount(leftover);
            }
            return;
        }
        if (!Config.ENABLE_EQUIP.get() || !Config.ENABLE_GRID.get()) return;
        PlayerData.EquipSlot slot = dest == Loadout.ShiftDest.RIG
            ? PlayerData.EquipSlot.RIG : PlayerData.EquipSlot.BACKPACK;
        ItemStack worn = PlayerData.get(player, slot);
        if (PlayerData.slotOf(worn) != slot) return;
        ContainerItem ci = (ContainerItem) worn.getItem();
        // Persist sanitize ejections before inserting: discarding
        // the copy after ejecting duplicated them every 10 ticks.
        if (GridStore.sanitize(worn, ci.cols(), ci.rows(),
                s -> giveOrOverflow(player, s))
                && !PlayerData.set(player, slot, worn)) return;
        int leftover = GridStore.insert(worn, ci.cols(), ci.rows(), moving,
            Nesting.kindOfContainer(worn), Nesting.siccEnabled());
        if (leftover < moving.getCount()) {
            if (!PlayerData.set(player, slot, worn)) return;
            moving.setCount(leftover);
        }
    }
    /** File a stack through the full sorting order (grids -> fitting
     *  hotbar slot -> stash -> mail). Mutates stack down by whatever
     *  landed; a leftover stays with the caller (never dropped).
     *  Containers skip the grids and the hotbar. */
    private static void fileBySortingOrder(ServerPlayer player, ItemStack stack,
                                           int excludeSlot) {
        boolean container = stack.getItem() instanceof ContainerItem;
        for (Loadout.ShiftDest dest : Loadout.sortingDestinationOrder()) {
            if (stack.isEmpty()) return;
            switch (dest) {
                case POCKETS, RIG, BACKPACK -> {
                    if (!container) insertIntoGridDest(player, stack, dest);
                }
                case HOTBAR -> { if (!container) tryHotbarDestination(player, stack, excludeSlot); }
                case STASH -> fileToStashMail(player, stack, false);
                case MAIL -> fileToStashMail(player, stack, true);
                case POUCH -> { /* sorting never uses the pouch */ }
            }
        }
    }
    /** Try the fitting hotbar destination (weapon slot for a gun,
     *  quick slot for the rest), excluding excludeSlot (the source).
     *  Mutates stack's count down; returns leftover count. */
    private static int tryHotbarDestination(ServerPlayer player, ItemStack stack, int excludeSlot) {
        if (stack.isEmpty()) return 0;
        var inv = player.getInventory();
        if (Loadout.isGun(stack)) {
            if (!Loadout.weaponSlotsEnabled()) return stack.getCount();
            for (int slot : new int[]{Loadout.PRIMARY_1, Loadout.PRIMARY_2, Loadout.SIDEARM}) {
                if (slot != excludeSlot && inv.getItem(slot).isEmpty()
                        && Loadout.fitsWeaponSlot(slot, stack)) {
                    inv.setItem(slot, stack.copy());
                    stack.setCount(0);
                    inv.setChanged();
                    return 0;
                }
            }
            return stack.getCount();
        }
        if (!Loadout.fitsQuickSlot(stack)) return stack.getCount();
        for (int slot = Loadout.QUICK_FIRST; slot <= Loadout.QUICK_LAST && !stack.isEmpty(); slot++) {
            if (slot == excludeSlot) continue;
            ItemStack cur = inv.getItem(slot);
            if (cur.isEmpty()) {
                int put = Math.min(stack.getCount(), Math.max(1, stack.getMaxStackSize()));
                ItemStack copy = stack.copy(); copy.setCount(put);
                inv.setItem(slot, copy);
                stack.shrink(put);
            } else if (ItemStack.isSameItemSameTags(cur, stack)) {
                int add = GunState.mergeAmount(stack.getCount(), cur.getCount(), cur.getMaxStackSize());
                cur.grow(add); stack.shrink(add);
            }
        }
        if (stack.isEmpty()) inv.setChanged();
        return stack.getCount();
    }
    /** Re-file a stack that does not belong in its hotbar slot, in the
     *  shift-click order (Loadout.sortingDestinationOrder): grids
     *  (pockets -> rig -> backpack), then the fitting hotbar slot
     *  (a non-gun in a primary slot goes to a quick slot, a rifle in a
     *  quick slot to a primary slot), then stash/mail. Returns the
     *  stack to leave in the slot (EMPTY when fully moved). Automatic
     *  filing never uses the pouch; stash/mail are only the homeless
     *  last resort (no overflow section any more). */
    private static ItemStack relocateFromHotbar(ServerPlayer player, ItemStack stack, int sourceSlot) {
        ItemStack rest = stack.copy();
        fileBySortingOrder(player, rest, sourceSlot);
        return rest.isEmpty() ? ItemStack.EMPTY : rest;
    }
    private static void processLoadout(ServerPlayer player, long now) {
        processLoadout(player, now, false);
    }
    /**
     * Enforcement + migration, every 10 ticks. Main-inventory sorting
     * only runs with no menu open (never fights a GUI). Weapon-slot
     * enforcement also runs under foreign menus (otherwise opening any
     * chest made violations permanent), but not under our own
     * loadout/grid/chest menus, whose mayPlace rules already guard and
     * whose section dummies would diverge. Creative/spectator exempt
     * from enforcement; pocket evacuation (overhaul off) still applies
     * so items never strand invisible. Nothing is ever deleted: items
     * that fit nowhere stay exactly where they are.
     */
    private static void processLoadout(ServerPlayer player, long now, boolean force) {
        if (!force && (now + player.getId()) % 10 != 0) return;
        if (!player.isAlive() || player.isSpectator()) return;
        restorePouchStashIfRoom(player);
        boolean overhaul = Loadout.overhaulEnabled();
        boolean weapons = Loadout.weaponSlotsEnabled();
        if (!overhaul && Loadout.hasPockets(player)) evacuatePockets(player);
        // Pouch limit / offhand gun / nesting rules apply regardless of
        // the overhaul and weapon-slot toggles.
        enforceCarriedRules(player);
        if (!overhaul && !weapons) return;
        if (player.getAbilities().instabuild) return;
        boolean menuOpen = player.containerMenu != player.inventoryMenu;
        boolean ownMenu = player.containerMenu instanceof LoadoutMenu
            || player.containerMenu instanceof GridMenu
            || player.containerMenu instanceof ChestGridMenu;
        boolean changed = false;
        var inv = player.getInventory();
        if (weapons && !ownMenu) {
            for (int slot = 0; slot <= Loadout.QUICK_LAST; slot++) {
                ItemStack s = inv.getItem(slot);
                if (s.isEmpty()) continue;
                // Never move the held gun out from under an active
                // reload/jam-clear/mag-check task (identity check would
                // cancel it); enforcement retries after the task ends.
                if (slot == inv.selected && (MAG_TASKS.containsKey(player.getUUID())
                        || INTERNAL_TASKS.containsKey(player.getUUID())
                        || CLEAR_TASKS.containsKey(player.getUUID())
                        || CHECK_TASKS.containsKey(player.getUUID())
                        // Eating/drinking/charging: relocating the held
                        // stack copies it while vanilla still consumes
                        // the original (effect without consumption).
                        || player.isUsingItem())) continue;
                boolean ok = Loadout.isWeaponSlot(slot)
                    ? Loadout.fitsWeaponSlot(slot, s)
                    : Loadout.fitsQuickSlot(s) && (!Loadout.isGun(s) || s.getCount() == 1);
                if (!ok) {
                    ItemStack rest = relocateFromHotbar(player, s, slot);
                    if (rest.getCount() != s.getCount() || rest.isEmpty() != s.isEmpty()) {
                        inv.setItem(slot, rest);
                        changed = true;
                    }
                }
            }
        }
        if (overhaul && !menuOpen) {
            for (int i = Loadout.MAIN_FIRST; i <= Loadout.MAIN_LAST; i++) {
                ItemStack s = inv.getItem(i);
                if (s.isEmpty()) continue;
                // Mirror of shift-click: grids first, then the fitting
                // hotbar slot (a leftover rifle goes to a primary slot,
                // medicals to quick slots), then stash, then mail.
                // The main inventory is only internal staging now (no
                // overflow section), so sorting empties it; containers
                // skip the grids and file straight to stash/mail. A
                // leftover (stash+mail disabled/full) stays put.
                int before = s.getCount();
                ItemStack rest = s.copy();
                fileBySortingOrder(player, rest, -1);
                int leftover = rest.getCount();
                if (leftover < before) {
                    if (leftover == 0) inv.setItem(i, ItemStack.EMPTY);
                    else s.setCount(leftover);
                    changed = true;
                }
            }
            var data = persistentData(player);
            if (!data.getBoolean("tarkovtacz_loadout_seen")) {
                data.putBoolean("tarkovtacz_loadout_seen", true);
                msg(player, "msg.tarkovtacz.loadout_migrated");
            }
        }
        if (changed) {
            inv.setChanged();
            syncStatus(player);
        }
    }

    // ---------- chest grid ----------
    private static final String SEARCH_KEY = "tarkovtacz_search";
    private static String searchId(ServerPlayer player, BlockPos pos) {
        return player.level().dimension().location() + "@" + pos.asLong();
    }
    /** Persist revealed flags + item fingerprints, LRU-capped at 64
     *  containers (least recently saved evicted first). */
    public static void saveSearchState(ServerPlayer player, ChestGridMenu menu) {
        var data = persistentData(player);
        net.minecraft.nbt.CompoundTag all = data.contains(SEARCH_KEY, net.minecraft.nbt.Tag.TAG_COMPOUND)
            ? data.getCompound(SEARCH_KEY) : new net.minecraft.nbt.CompoundTag();
        String id = searchId(player, menu.pos);
        boolean[] revealed = menu.getRevealedSlots();
        String[] prints = menu.getFingerprints();
        byte[] bytes = new byte[revealed.length];
        net.minecraft.nbt.ListTag printList = new net.minecraft.nbt.ListTag();
        for (int i = 0; i < revealed.length; i++) {
            bytes[i] = (byte) (revealed[i] ? 1 : 0);
            printList.add(net.minecraft.nbt.StringTag.valueOf(prints[i] == null ? "" : prints[i]));
        }
        net.minecraft.nbt.CompoundTag entry = new net.minecraft.nbt.CompoundTag();
        entry.putByteArray("revealed", bytes);
        entry.put("prints", printList);
        all.put(id, entry);
        // LRU order list
        net.minecraft.nbt.ListTag order = all.contains("_order", net.minecraft.nbt.Tag.TAG_LIST)
            ? all.getList("_order", net.minecraft.nbt.Tag.TAG_STRING) : new net.minecraft.nbt.ListTag();
        for (int i = order.size() - 1; i >= 0; i--)
            if (order.getString(i).equals(id)) order.remove(i);
        order.add(net.minecraft.nbt.StringTag.valueOf(id));
        while (order.size() > 64) {
            String evict = order.getString(0);
            order.remove(0);
            all.remove(evict);
        }
        all.put("_order", order);
        data.put(SEARCH_KEY, all);
    }
    private record SavedSearch(boolean[] revealed, String[] prints) {}
    private static SavedSearch loadSearchState(ServerPlayer player, BlockPos pos, int size) {
        var data = persistentData(player);
        if (!data.contains(SEARCH_KEY, net.minecraft.nbt.Tag.TAG_COMPOUND)) return null;
        var all = data.getCompound(SEARCH_KEY);
        String id = searchId(player, pos);
        // Legacy format (bare byte array, no fingerprints): search restarts
        // rather than trusting flags that may point at different items.
        if (!all.contains(id, net.minecraft.nbt.Tag.TAG_COMPOUND)) return null;
        var entry = all.getCompound(id);
        byte[] bytes = entry.getByteArray("revealed");
        var printList = entry.getList("prints", net.minecraft.nbt.Tag.TAG_STRING);
        if (bytes.length == 0) return null;
        boolean[] revealed = new boolean[size];
        String[] prints = new String[size];
        for (int i = 0; i < Math.min(size, bytes.length); i++) {
            revealed[i] = bytes[i] != 0;
            String fp = i < printList.size() ? printList.getString(i) : "";
            prints[i] = fp.isEmpty() ? null : fp;
            if (prints[i] == null) revealed[i] = false;
        }
        return new SavedSearch(revealed, prints);
    }
    @SubscribeEvent
    public static void onRightClickBlock(PlayerInteractEvent.RightClickBlock e) {
        if (e.getLevel().isClientSide || !(e.getEntity() instanceof ServerPlayer player)) return;
        if (!Config.ENABLE_CHEST_GRID.get() || !Config.ENABLE_GRID.get()) return;
        if (player.isSpectator()) return;
        // Sneak + empty hands opens the grid (vanilla would open the GUI
        // and bypass search); sneak holding an item keeps vanilla
        // place/use behavior.
        if (player.isShiftKeyDown()
                && !(player.getMainHandItem().isEmpty() && player.getOffhandItem().isEmpty())) return;
        if (e.getHand() != net.minecraft.world.InteractionHand.MAIN_HAND) return; // event fires per hand
        BlockPos pos = e.getPos();
        var state = e.getLevel().getBlockState(pos);
        net.minecraft.world.Container container = null;
        BlockPos canonical = pos;
        boolean isChest = state.getBlock() instanceof net.minecraft.world.level.block.ChestBlock;
        boolean isBarrel = state.getBlock() instanceof net.minecraft.world.level.block.BarrelBlock;
        boolean isShulker = state.getBlock() instanceof net.minecraft.world.level.block.ShulkerBoxBlock;
        if (isChest) {
            var chest = (net.minecraft.world.level.block.ChestBlock) state.getBlock();
            container = net.minecraft.world.level.block.ChestBlock.getContainer(chest, state, e.getLevel(), pos, false);
            // Double chest: canonical (min) half position keys search state
            // and both halves unpack loot / check lid blockage.
            if (state.getValue(net.minecraft.world.level.block.ChestBlock.TYPE)
                    != net.minecraft.world.level.block.state.properties.ChestType.SINGLE) {
                BlockPos other = pos.relative(
                    net.minecraft.world.level.block.ChestBlock.getConnectedDirection(state));
                if (!canUnlockAt(player, e.getLevel(), pos)
                        || !canUnlockAt(player, e.getLevel(), other)) return;
                canonical = pos.compareTo(other) <= 0 ? pos : other;
                if (net.minecraft.world.level.block.ChestBlock.isChestBlockedAt(e.getLevel(), pos)
                        || net.minecraft.world.level.block.ChestBlock.isChestBlockedAt(e.getLevel(), other))
                    return; // lid blocked: vanilla refuses too
                unpackLoot(player, e.getLevel(), pos);
                unpackLoot(player, e.getLevel(), other);
            } else {
                if (!canUnlockAt(player, e.getLevel(), pos)) return;
                if (net.minecraft.world.level.block.ChestBlock.isChestBlockedAt(e.getLevel(), pos)) return;
                unpackLoot(player, e.getLevel(), pos);
            }
        } else if ((isBarrel || isShulker)
                && e.getLevel().getBlockEntity(pos) instanceof net.minecraft.world.Container c) {
            if (isShulker) {
                // Vanilla refuses when the lid cannot open (solid block in
                // the facing direction).
                var facing = state.getValue(net.minecraft.world.level.block.ShulkerBoxBlock.FACING);
                BlockPos front = pos.relative(facing);
                if (e.getLevel().getBlockState(front).isSolidRender(e.getLevel(), front)) return;
            }
            if (!canUnlockAt(player, e.getLevel(), pos)) return;
            container = c;
            unpackLoot(player, e.getLevel(), pos);
        }
        if (container == null) return;
        // Vanilla side effects: open statistic + piglin anger.
        player.awardStat(isChest ? net.minecraft.stats.Stats.OPEN_CHEST
            : isBarrel ? net.minecraft.stats.Stats.OPEN_BARREL
            : net.minecraft.stats.Stats.OPEN_SHULKER_BOX);
        net.minecraft.world.entity.monster.piglin.PiglinAi.angerNearbyPiglins(player, false);
        e.setCanceled(true);
        e.setCancellationResult(net.minecraft.world.InteractionResult.SUCCESS);
        int cols = Config.CHEST_GRID_COLS.get();
        int rows = ChestGridMenu.computeRows(container, cols);
        net.minecraft.world.Container cont = container;
        BlockPos menuPos = canonical;
        SavedSearch saved = loadSearchState(player, menuPos, cont.getContainerSize());
        // Custom container name wins over the block name.
        net.minecraft.network.chat.Component title = state.getBlock().getName();
        if (e.getLevel().getBlockEntity(pos) instanceof net.minecraft.world.Nameable nameable
                && nameable.hasCustomName())
            title = nameable.getDisplayName();
        net.minecraftforge.network.NetworkHooks.openScreen(player, new net.minecraft.world.SimpleMenuProvider(
            (id, inv, p) -> {
                ChestGridMenu menu = new ChestGridMenu(id, inv, cont, menuPos, cols, rows);
                if (saved != null) menu.setRevealedSlots(saved.revealed(), saved.prints());
                return menu;
            }, title),
            buf -> ChestGridMenu.writeOpenData(buf, menuPos, cols, rows, cont.getContainerSize()));
    }
    /** Vanilla Lock NBT: locked containers need the key item. */
    private static boolean canUnlockAt(ServerPlayer player,
                                       net.minecraft.world.level.Level level, BlockPos pos) {
        return !(level.getBlockEntity(pos)
                instanceof net.minecraft.world.level.block.entity.BaseContainerBlockEntity be)
            || be.canOpen(player);
    }
    private static void unpackLoot(ServerPlayer player, net.minecraft.world.level.Level level, BlockPos pos) {
        if (level.getBlockEntity(pos)
                instanceof net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity rc)
            rc.unpackLootTable(player);
    }
}
