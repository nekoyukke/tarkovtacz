package com.nekoyukke.tarkovtacz;

import com.mojang.brigadier.arguments.*;
import com.nekoyukke.tarkovtacz.grid.*;
import com.nekoyukke.tarkovtacz.gun.*;
import com.nekoyukke.tarkovtacz.item.*;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.event.common.*;
import com.tacz.guns.api.item.*;
import com.tacz.guns.resource.index.CommonGunIndex;
import com.tacz.guns.resource.pojo.data.gun.FeedType;
import net.minecraft.commands.CommandSourceStack;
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
    private record SlotAmmo(String ammoId, AmmoType type, String variantId, int count, boolean box) {}
    private record Snapshot(ItemStack gun, String gunId, int totalBefore, List<GunState.Round> queueBefore, Map<Integer, SlotAmmo> slots) {}
    private record MagTask(ItemStack gun, String gunId, long finishTick, long startTick, boolean fast) {}
    private record ClearTask(ItemStack gun, String jam, long finishTick) {}
    private record Fired(AmmoType type, String variantId, String ammoId, String gunId, long tick) {}
    private static final Map<UUID, Snapshot> SNAPSHOTS = new ConcurrentHashMap<>();
    private static final Map<UUID, MagTask> MAG_TASKS = new ConcurrentHashMap<>();
    private static final Map<UUID, ClearTask> CLEAR_TASKS = new ConcurrentHashMap<>();
    private static final Map<UUID, Fired> LAST_FIRED = new ConcurrentHashMap<>();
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
            GunState.setJam(en.getValue().gun(), null); // mobs cannot clear jams: auto-clear
            return true;
        });
        if (now % 200 == 0) LAST_FIRED.entrySet().removeIf(en -> now - en.getValue().tick() > 200);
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
                idx.getGunData().getAmmoId() == null ? null : idx.getGunData().getAmmoId().toString(), feed);
        }).orElseGet(() -> Profile.resolve(gunId, id.getPath(), null, "internal"));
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
        onReload(new GunReloadEvent(player, player.getMainHandItem(), net.minecraftforge.fml.LogicalSide.SERVER));
    }
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onReload(GunReloadEvent e) {
        if (e.getLogicalSide().isClient() || !(e.getEntity() instanceof ServerPlayer player)) return;
        ItemStack gun = e.getGunItemStack();
        Profile prof = TarkovTacz.profileOf(gun);
        if (prof == null || !prof.enabled) return;
        if (jamEnabled(prof) && GunState.jam(gun) != null) { e.setCanceled(true); msg(player, "msg.tarkovtacz.jammed"); return; }
        MagTask existing = MAG_TASKS.get(player.getUUID());
        if (existing != null) {
            e.setCanceled(true);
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
            && !player.getAbilities().instabuild && !GunState.isExplosiveCaliber(caliberOf(gun));
        if (magazineFeed) {
            ItemStack candidate = findMagazine(player, gun, prof, false);
            if (candidate.isEmpty() && !Config.MAG_FALLBACK_LOOSE.get()) {
                e.setCanceled(true);
                msg(player, "msg.tarkovtacz.no_magazine", prof.family);
                return;
            }
            if (!candidate.isEmpty()) {
                // swapping to a magazine with no more rounds than the current one is pointless
                int currentMagRounds = Math.max(0, TarkovTacz.totalRounds(gun)
                    - (IGun.getIGunOrNull(gun) != null && IGun.getIGunOrNull(gun).hasBulletInBarrel(gun) ? 1 : 0));
                if (GunState.queue(candidate).size() <= currentMagRounds) {
                    e.setCanceled(true);
                    msg(player, "msg.tarkovtacz.no_better_magazine");
                    return;
                }
                e.setCanceled(true);
                double seconds = TarkovTacz.indexOf(gun).map(i -> {
                    var feed = i.getGunData().getReloadData().getFeed();
                    return (double) (TarkovTacz.totalRounds(gun) == 0 ? feed.getEmptyTime() : feed.getTacticalTime());
                }).orElse(2.0);
                int cap = GunState.magCapacity(candidate);
                double capFactor = cap >= 100 ? 1.6 : cap >= 60 ? 1.3 : cap >= 40 ? 1.1 : 1.0;
                long ticks = Math.max(10, Math.round(seconds * 20 * prof.reloadMul * capFactor));
                long now = now();
                MAG_TASKS.put(player.getUUID(), new MagTask(gun, gunIdOf(gun), now + ticks, now, false));
                player.level().playSound(null, player.blockPosition(), SoundEvents.CROSSBOW_LOADING_START, SoundSource.PLAYERS, 0.6f, 0.8f);
                return;
            }
        }
        // internal feed: snapshot inventory ammo for queue reconstruction at finish.
        // Slot -1 is the offhand (TaCZ may consume from there); the gun stack
        // identity is kept so the queue cannot land on a second gun of same type.
        if (GunState.isExplosiveCaliber(caliberOf(gun))) { SNAPSHOTS.remove(player.getUUID()); return; }
        SNAPSHOTS.put(player.getUUID(), new Snapshot(gun, gunIdOf(gun), TarkovTacz.totalRounds(gun),
            GunState.resync(GunState.queue(gun), TarkovTacz.totalRounds(gun), caliberOf(gun)),
            snapshotSlots(player, gun)));
    }

    private static Map<Integer, SlotAmmo> snapshotSlots(ServerPlayer player, ItemStack gun) {
        Map<Integer, SlotAmmo> slots = new HashMap<>();
        List<ItemStack> items = player.getInventory().items;
        for (int i = -1; i < items.size(); i++) {
            ItemStack s = i < 0 ? player.getOffhandItem() : items.get(i);
            IAmmo a = IAmmo.getIAmmoOrNull(s);
            if (a != null && a.isAmmoOfGun(gun, s)) slots.put(i, new SlotAmmo(String.valueOf(a.getAmmoId(s)), GunState.ammoTypeOf(s), GunState.variantOf(s, String.valueOf(a.getAmmoId(s))).id(), s.getCount(), false));
            IAmmoBox box = s.getItem() instanceof IAmmoBox b ? b : null;
            if (box != null && box.isAmmoBoxOfGun(gun, s)) slots.put(i, new SlotAmmo(String.valueOf(box.getAmmoId(s)), AmmoType.FMJ, AmmoVariants.representative(String.valueOf(box.getAmmoId(s)), AmmoType.FMJ).id(), box.getAmmoCount(s), true));
        }
        return slots;
    }
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onFinishReload(GunFinishReloadEvent e) {
        if (e.getLogicalSide().isClient() || !(e.getEntity() instanceof ServerPlayer player)) return;
        ItemStack gun = e.getGunItemStack();
        Profile prof = TarkovTacz.profileOf(gun);
        if (prof == null || !prof.enabled) { SNAPSHOTS.remove(player.getUUID()); return; }
        if (GunState.isExplosiveCaliber(caliberOf(gun))) {
            SNAPSHOTS.remove(player.getUUID());
            GunState.setQueue(gun, List.of()); // grenade/rocket: no variant queue at all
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
            List<ItemStack> items = player.getInventory().items;
            List<Map.Entry<Integer, SlotAmmo>> ordered = new ArrayList<>(snap.slots().entrySet());
            ordered.sort(Comparator.comparingInt(en -> en.getKey() < 0 ? Integer.MAX_VALUE : en.getKey()));
            for (Map.Entry<Integer, SlotAmmo> en : ordered) {
                int idx = en.getKey(); SlotAmmo before = en.getValue();
                int nowCount = 0;
                if (idx < items.size()) {
                    ItemStack s = idx < 0 ? player.getOffhandItem() : items.get(idx);
                    if (before.box()) {
                        IAmmoBox box = s.getItem() instanceof IAmmoBox b ? b : null;
                        if (box != null && before.ammoId().equals(String.valueOf(box.getAmmoId(s)))) nowCount = box.getAmmoCount(s);
                    } else {
                        IAmmo a = IAmmo.getIAmmoOrNull(s);
                        if (a != null && before.ammoId().equals(String.valueOf(a.getAmmoId(s))) && before.type() == GunState.ammoTypeOf(s)
                                && before.variantId().equals(GunState.variantOf(s, before.ammoId()).id())) nowCount = s.getCount();
                    }
                }
                for (int i = 0; i < Math.max(0, before.count() - nowCount); i++)
                    consumed.add(new GunState.Round(before.ammoId(), before.type(), before.variantId()));
            }
            queue = new ArrayList<>(snap.queueBefore());
            queue.addAll(consumed);
        }
        int total = TarkovTacz.totalRounds(gun);
        // Extended-mag attachment neutralization applies even when ammo types are
        // disabled: cap at base capacity and return the excess rounds.
        if (Config.DISABLE_EXTENDED_MAG_ATTACHMENT.get()) {
            int baseCap = TarkovTacz.indexOf(gun).map(i -> i.getGunData().getAmmoAmount()).orElse(total);
            IGun iGun = IGun.getIGunOrNull(gun);
            int barrel = (iGun != null && iGun.hasBulletInBarrel(gun)) ? 1 : 0;
            int capTotal = baseCap + barrel;
            if (total > capTotal) {
                List<GunState.Round> full = GunState.resync(queue, total, caliberOf(gun));
                List<GunState.Round> excess = full.subList(capTotal, full.size());
                Map<String, Integer> grouped = new LinkedHashMap<>();
                for (GunState.Round r : excess) grouped.merge(r.encode(), 1, Integer::sum);
                grouped.forEach((k, n) -> { GunState.Round r = GunState.Round.decode(k); TarkovTacz.giveOrDrop(player, TarkovTacz.makeAmmoVariant(r.ammoId(), r.variant(), n)); });
                queue = new ArrayList<>(full.subList(0, capTotal));
                TarkovTacz.syncCounts(gun, capTotal);
                total = capTotal;
            }
        }
        List<GunState.Round> finalQueue = GunState.resync(queue, total, caliberOf(gun));
        GunState.setQueue(gun, finalQueue);
        // Shell-by-shell reloads may fire finish per shell: keep the snapshot
        // (refreshed) while the gun is below capacity and matching ammo remains,
        // so later shells keep their variant instead of padding FMJ. The next
        // GunReloadEvent overwrites it; death/logout cleanup removes it.
        if (typesEnabled && snap != null && snap.gun() == gun) {
            int capTotal = TarkovTacz.indexOf(gun).map(i -> i.getGunData().getAmmoAmount()).orElse(total)
                + ((IGun.getIGunOrNull(gun) != null && IGun.getIGunOrNull(gun).hasBulletInBarrel(gun)) ? 1 : 0);
            Map<Integer, SlotAmmo> remaining = snapshotSlots(player, gun);
            if (total < capTotal && !remaining.isEmpty())
                SNAPSHOTS.put(player.getUUID(), new Snapshot(gun, snap.gunId(), total, finalQueue, remaining));
            else SNAPSHOTS.remove(player.getUUID());
        }
    }

    /** Find best fitting magazine (fullest). peekOnly=false still does not remove it. */
    static ItemStack findMagazine(ServerPlayer player, ItemStack gun, Profile prof, boolean allowEmpty) {
        String caliber = caliberOf(gun);
        ItemStack best = ItemStack.EMPTY; int bestCount = -1;
        for (ItemStack s : player.getInventory().items) {
            int n = magScore(s, prof, caliber, allowEmpty);
            if (n > bestCount) { bestCount = n; best = s; }
        }
        int offScore = magScore(player.getOffhandItem(), prof, caliber, allowEmpty);
        if (offScore > bestCount) { bestCount = offScore; best = player.getOffhandItem(); }
        return bestCount < 0 ? ItemStack.EMPTY : best;
    }
    private static int magScore(ItemStack s, Profile prof, String caliber, boolean allowEmpty) {
        if (!(s.getItem() instanceof MagazineItem)) return -1;
        List<GunState.Round> q = GunState.queue(s);
        if (q.isEmpty() && !allowEmpty) return -1;
        return FamilyTable.fits(GunState.magFamily(s), GunState.magAmmoId(s), q.isEmpty(), prof.family, caliber) ? q.size() : -1;
    }
    /** Remove one specific magazine stack (by identity) from player inventory only. */
    private static boolean extractMagazine(ServerPlayer player, ItemStack target) {
        List<ItemStack> items = player.getInventory().items;
        for (int i = 0; i < items.size(); i++) if (items.get(i) == target) { items.set(i, ItemStack.EMPTY); return true; }
        if (player.getOffhandItem() == target) {
            player.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, ItemStack.EMPTY);
            return true;
        }
        return false;
    }
    private static void returnMagazine(ServerPlayer player, ItemStack mag) {
        if (player.getInventory().add(mag)) return;
        if (player.getOffhandItem().isEmpty()) {
            player.setItemSlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND, mag);
            return;
        }
        // completeMagSwap pre-checks space when dropping is disabled, so
        // reaching here with the config off should not happen; never vanish.
        player.drop(mag, false);
    }
    private static int currentMagRounds(ItemStack gun) {
        IGun g = IGun.getIGunOrNull(gun);
        return Math.max(0, TarkovTacz.totalRounds(gun) - (g != null && g.hasBulletInBarrel(gun) ? 1 : 0));
    }
    private static void completeMagSwap(ServerPlayer player, MagTask task) {
        ItemStack gun = task.gun();
        Profile prof = TarkovTacz.profileOf(gun);
        if (prof == null) return;
        ItemStack candidate = findMagazine(player, gun, prof, false);
        if (candidate.isEmpty()) { msg(player, "msg.tarkovtacz.no_magazine", prof.family); return; }
        // Re-validate at completion: state may have changed during the swap timer.
        if (GunState.queue(candidate).size() <= currentMagRounds(gun)) {
            msg(player, "msg.tarkovtacz.no_better_magazine"); return;
        }
        if (GunState.magCapacity(candidate) > prof.capFor(prof.family)) {
            msg(player, "msg.tarkovtacz.mag_over_capacity", prof.capFor(prof.family)); return;
        }
        boolean willReturnOld = !GunState.magFamilyInGun(gun).isEmpty() || currentMagRounds(gun) > 0;
        boolean spaceAfterExtract = player.getInventory().getFreeSlot() >= 0
            || player.getOffhandItem().isEmpty() || player.getOffhandItem() == candidate
            || player.getInventory().items.contains(candidate);
        if (willReturnOld && !task.fast() && !Config.DROP_OLD_MAG_IF_FULL.get() && !spaceAfterExtract) {
            msg(player, "msg.tarkovtacz.no_space_old_mag"); return; // abort: nothing moved
        }
        ItemStack newMag = candidate.copy();
        if (!extractMagazine(player, candidate)) return; // vanished: abort, nothing lost
        int total = TarkovTacz.totalRounds(gun);
        List<GunState.Round> oldQueue = GunState.resync(GunState.queue(gun), total, caliberOf(gun));
        IGun iGun = IGun.getIGunOrNull(gun);
        boolean barrel = iGun != null && iGun.hasBulletInBarrel(gun) && total > 0;
        List<GunState.Round> oldMagQueue = barrel && !oldQueue.isEmpty() ? oldQueue.subList(1, oldQueue.size()) : oldQueue;
        String oldFamily = GunState.magFamilyInGun(gun);
        if (!oldFamily.isEmpty() || !oldMagQueue.isEmpty()) {
            String oldFam = oldFamily.isEmpty() ? prof.family : oldFamily;
            // Clamp regenerated capacity to the family/profile cap (NBT must not
            // resurrect an over-cap magazine), but never below the rounds inside.
            int oldCap = Math.max(oldMagQueue.size(),
                Math.min(GunState.magCapacityInGun(gun), prof.capFor(oldFam)));
            ItemStack oldMag = TarkovTacz.makeMagazine(oldFam, Math.max(1, oldCap));
            GunState.setQueue(oldMag, new ArrayList<>(oldMagQueue));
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
        if (newMagQueue.size() > GunState.magCapacity(newMag)) {
            // Overfilled magazine (NBT): excess rounds return as loose ammo, not lost.
            List<GunState.Round> excess = newMagQueue.subList(GunState.magCapacity(newMag), newMagQueue.size());
            Map<String, Integer> grouped = new LinkedHashMap<>();
            for (GunState.Round r : excess) grouped.merge(r.encode(), 1, Integer::sum);
            grouped.forEach((k, n) -> { GunState.Round r = GunState.Round.decode(k);
                TarkovTacz.giveOrDrop(player, TarkovTacz.makeAmmoVariant(r.ammoId(), r.variant(), n)); });
            newMagQueue = new ArrayList<>(newMagQueue.subList(0, GunState.magCapacity(newMag)));
        }
        List<GunState.Round> newQueue = new ArrayList<>();
        if (barrel && !oldQueue.isEmpty()) newQueue.add(oldQueue.get(0));
        newQueue.addAll(newMagQueue);
        GunState.setQueue(gun, newQueue);
        GunState.tag(gun).putString("magFamily", GunState.magFamily(newMag));
        GunState.tag(gun).putInt("magCapacity", GunState.magCapacity(newMag));
        GunState.tag(gun).putDouble("magCondition", GunState.condition(newMag));
        GunState.tag(gun).putBoolean("checked", false);
        TarkovTacz.syncCounts(gun, newQueue.size());
        player.level().playSound(null, player.blockPosition(), SoundEvents.CROSSBOW_LOADING_END, SoundSource.PLAYERS, 0.7f, 0.9f);
        msg(player, "msg.tarkovtacz.mag_swapped", newMagQueue.size());
        player.getInventory().setChanged();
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
        }
        if (jamEnabled(prof) && GunState.jam(gun) != null) {
            e.setCanceled(true);
            if (shooter instanceof ServerPlayer p) { msg(p, "msg.tarkovtacz.jammed"); click(p); }
            else if (shooter != null) MOB_JAM_CLEAR.putIfAbsent(shooter.getUUID(),
                new MobJam(gun, now() + 60)); // pre-existing mob jam: auto-clear
            return;
        }
        if (!jamEnabled(prof)) return;
        if (!(shooter instanceof Player) && !Config.APPLY_TO_MOBS.get()) return;
        if (GunState.isExplosiveCaliber(caliberOf(gun))) return;
        if (TarkovTacz.totalRounds(gun) <= 0) return; // dry click cannot jam
        if (shooter instanceof Player p && p.getAbilities().instabuild) return;
        List<GunState.Round> q = GunState.queue(gun);
        boolean headMatchesCaliber = !q.isEmpty() && q.get(0).ammoId().equals(caliberOf(gun));
        double nextJamMul = (!headMatchesCaliber || !typesEnabled(prof)) ? 1.0 : q.get(0).variant().jamMultiplier();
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
        if (GunState.isExplosiveCaliber(caliberOf(gun))) return; // no variant queue/wear/heat for grenades/rockets
        LivingEntity shooter = e.getShooter();
        if (shooter != null && !(shooter instanceof Player) && !Config.APPLY_TO_MOBS.get()) return;
        if (shooter instanceof Player p && p.getAbilities().instabuild) {
            LAST_FIRED.remove(p.getUUID()); // creative: queue/wear/heat untouched, no variant damage
            return;
        }
        List<GunState.Round> q = GunState.queue(gun);
        AmmoVariants.Variant fired = AmmoVariants.representative(caliberOf(gun), AmmoType.FMJ);
        String firedAmmoId = caliberOf(gun);
        IGun iGun = IGun.getIGunOrNull(gun);
        if (!q.isEmpty()) {
            GunState.Round r = q.remove(0);
            if (r.ammoId().equals(caliberOf(gun))) { fired = r.variant(); firedAmmoId = r.ammoId(); }
            // else: caliber was switched while loaded (e.g. Arcana): old variant
            // performance must not apply; fall back to FMJ of the current caliber.
        }
        else if (iGun != null && iGun.useInventoryAmmo(gun) && e.getShooter() instanceof Player p) {
            // inventory-fed gun with no queue: the round came from loose ammo
            ItemStack loose = TarkovTacz.findLooseAmmo(p, caliberOf(gun));
            if (loose != null) fired = GunState.variantOf(loose, caliberOf(gun));
        }
        GunState.setQueue(gun, GunState.resync(q, TarkovTacz.totalRounds(gun), caliberOf(gun)));
        GunState.setCondition(gun, GunState.condition(gun) - Config.CONDITION_WEAR.get() * prof.wearMul);
        GunState.setHeat(gun, GunState.heat(gun) + Config.HEAT_PER_SHOT.get());
        GunState.tag(gun).putDouble("magCondition", Math.max(0, GunState.magConditionInGun(gun) - 0.005));
        if (shooter != null)
            LAST_FIRED.put(shooter.getUUID(), new Fired(fired.type(), fired.id(), firedAmmoId, gunIdOf(gun), now()));
        GunState.tag(gun).putBoolean("checked", false); // count changed: re-check to know exactly
    }
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onHurt(EntityHurtByGunEvent.Pre e) {
        if (e.getLogicalSide().isClient() || e.isCanceled()) return;
        LivingEntity attacker = e.getAttacker();
        if (attacker == null || !Config.ENABLE_AMMO_TYPES.get()) return;
        if (!(attacker instanceof Player) && !Config.APPLY_TO_MOBS.get()) return;
        Fired fired = LAST_FIRED.get(attacker.getUUID());
        if (fired == null || now() - fired.tick() > 100) return;
        if (GunState.isExplosiveCaliber(fired.ammoId())) return; // grenade/rocket damage untouched
        if (!fired.gunId().equals(String.valueOf(e.getGunId()))) return;
        Profile prof = profileByGunId(fired.gunId());
        if (prof != null && (!prof.enabled || !prof.ammoTypes)) return;
        AmmoVariants.Variant variant = AmmoVariants.resolve(fired.ammoId(), fired.variantId(), fired.type());
        // Variant damage (multiplier on gun base damage) x penetration-vs-armor curve.
        // Both TaCZ damage parts are routed through the armor-piercing source so the
        // curve below is the single armor model (vanilla armor reduction would
        // otherwise double-count). Approximation, see README.
        double armorRating = 0;
        if (e.getHurtEntity() instanceof LivingEntity target) {
            double toughness = target.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR_TOUGHNESS);
            armorRating = (target.getArmorValue() + toughness * 0.5) * Config.ARMOR_RATING_PER_POINT.get();
        }
        double penFactor = AmmoVariants.penFactor(variant.penetration(), armorRating,
            Config.PEN_CURVE_STEEPNESS.get(), Config.MIN_PEN_FACTOR.get());
        double mul = variant.damage() * Config.VARIANT_DAMAGE_MUL.get() * penFactor;
        if (prof != null) mul *= prof.damageMul;
        mul = Math.max(0, Math.min(mul, Config.DMG_CAP.get()));
        try {
            e.setDamageSource(GunDamageSourcePart.NON_ARMOR_PIERCING, e.getDamageSource(GunDamageSourcePart.ARMOR_PIERCING));
        } catch (Exception ignored) {}
        e.setBaseAmount((float) (e.getBaseAmount() * mul));
        if (variant.tracer() && e.getHurtEntity() instanceof LivingEntity target)
            target.addEffect(new MobEffectInstance(MobEffects.GLOWING, 60, 0));
    }

    // ---------- magazine check (takes time) ----------
    private record CheckTask(ItemStack stack, long finishTick) {}
    private static final Map<UUID, CheckTask> CHECK_TASKS = new ConcurrentHashMap<>();
    public static void startMagCheck(ServerPlayer player) {
        if (!player.isAlive() || player.isSpectator() || player.containerMenu != player.inventoryMenu) return;
        ItemStack hand = player.getMainHandItem();
        if (IGun.getIGunOrNull(hand) == null && !(hand.getItem() instanceof MagazineItem)) return;
        if (hand.getItem() instanceof MagazineItem && !Config.ENABLE_MAGAZINES.get()) return;
        if (CHECK_TASKS.containsKey(player.getUUID())) return;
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
                TarkovTacz.totalRounds(hand), q.isEmpty() ? "-" : q.get(0).variant().displayName(),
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
        if (CLEAR_TASKS.containsKey(player.getUUID())) return;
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
        processStarter(player);
        processMagCheck(player, now);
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
        ClearTask clear = CLEAR_TASKS.get(player.getUUID());
        if (clear != null) {
            if (player.getMainHandItem() != clear.gun() || player.isDeadOrDying()) CLEAR_TASKS.remove(player.getUUID());
            else if (now >= clear.finishTick()) { CLEAR_TASKS.remove(player.getUUID()); completeClearJam(player, clear); }
        }
        if ((now + player.getId()) % 20 == 0) { // cooling (all slots, incl. offhand)
            var inv = player.getInventory();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                ItemStack s = inv.getItem(i);
                if (IGun.getIGunOrNull(s) != null && GunState.heat(s) > 0) GunState.setHeat(s, GunState.heat(s) - 2);
            }
        }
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
                    head == null ? "-" : head.variant().displayName()));
            }
            e.getToolTip().add(Component.translatable("tooltip.tarkovtacz.condition", String.format("%.0f", GunState.condition(stack))));
            if (prof != null) e.getToolTip().add(Component.translatable("tooltip.tarkovtacz.feed_family",
                prof.feed, "magazine".equals(prof.feed) ? prof.family : "-"));
            String jam = GunState.jam(stack);
            if (jam != null && jamEnabled(prof)) e.getToolTip().add(Component.translatable("tooltip.tarkovtacz.jammed", jam));
        } else if (IAmmo.getIAmmoOrNull(stack) != null && Config.ENABLE_AMMO_TYPES.get()
                && !GunState.isExplosiveCaliber(String.valueOf(IAmmo.getIAmmoOrNull(stack).getAmmoId(stack)))) {
            String caliber = String.valueOf(IAmmo.getIAmmoOrNull(stack).getAmmoId(stack));
            AmmoVariants.Variant v = GunState.variantOf(stack, caliber);
            e.getToolTip().add(Component.translatable("tooltip.tarkovtacz.ammo_variant", v.displayName()));
            e.getToolTip().add(Component.translatable("tooltip.tarkovtacz.ammo_stats",
                String.format("%.0f", v.penetration()), String.format("%.2f", v.damage()),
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
    private static void stashPouch(ServerPlayer player, ItemStack pouch) {
        var data = persistentData(player);
        net.minecraft.nbt.ListTag stash = data.contains(POUCH_STASH_KEY)
            ? data.getList(POUCH_STASH_KEY, net.minecraft.nbt.Tag.TAG_COMPOUND) : new net.minecraft.nbt.ListTag();
        stash.add(pouch.save(new net.minecraft.nbt.CompoundTag()));
        data.put(POUCH_STASH_KEY, stash);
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
    @SubscribeEvent
    public static void onDrops(LivingDropsEvent e) {
        if (!(e.getEntity() instanceof ServerPlayer player) || !Config.SECURE_POUCH_KEEP.get()) return;
        List<ItemStack> pouches = new ArrayList<>();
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
        SNAPSHOTS.remove(uuid); MAG_TASKS.remove(uuid); CLEAR_TASKS.remove(uuid);
        LAST_FIRED.remove(uuid); CHECK_TASKS.remove(uuid); PENDING_STARTER.remove(uuid);
        LAST_MAG_PACKET.remove(uuid);
    }
    @SubscribeEvent
    public static void onClone(PlayerEvent.Clone e) {
        // transient per-player state must not leak across death/respawn
        clearPlayerState(e.getOriginal().getUUID());
        if (!e.isWasDeath()) return;
        var data = persistentData(e.getOriginal());
        if (!data.contains(POUCH_STASH_KEY)) return;
        net.minecraft.nbt.ListTag stash = data.getList(POUCH_STASH_KEY, net.minecraft.nbt.Tag.TAG_COMPOUND);
        data.remove(POUCH_STASH_KEY);
        persistentData(e.getEntity()).remove(POUCH_STASH_KEY); // in case Forge copied it: no duplication
        for (int i = 0; i < stash.size(); i++) {
            ItemStack s = ItemStack.of(stash.getCompound(i));
            if (!s.isEmpty()) TarkovTacz.giveOrDrop(e.getEntity(), s);
        }
    }
    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent e) {
        if (e.getEntity() instanceof ServerPlayer sp) {
            if (AmmoVariants.sourceJson() != null)
                com.nekoyukke.tarkovtacz.net.Net.sendVariants(sp, AmmoVariants.sourceJson());
            for (int i = 0; i < sp.getInventory().getContainerSize(); i++)
                trimOverCapacity(sp, sp.getInventory().getItem(i));
        }
    }
    /** Internal-feed gun above base capacity (extended-mag attachment, or a
     *  reload that never reached finish): trim and return excess rounds. */
    private static void trimOverCapacity(ServerPlayer player, ItemStack gun) {
        if (!Config.DISABLE_EXTENDED_MAG_ATTACHMENT.get() || IGun.getIGunOrNull(gun) == null) return;
        Profile prof = TarkovTacz.profileOf(gun);
        if (prof == null || !prof.enabled || "magazine".equals(prof.feed)) return;
        if (GunState.isExplosiveCaliber(caliberOf(gun))) return;
        int total = TarkovTacz.totalRounds(gun);
        int baseCap = TarkovTacz.indexOf(gun).map(i -> i.getGunData().getAmmoAmount()).orElse(total);
        IGun iGun = IGun.getIGunOrNull(gun);
        int capTotal = baseCap + ((iGun != null && iGun.hasBulletInBarrel(gun)) ? 1 : 0);
        if (total <= capTotal) return;
        List<GunState.Round> full = GunState.resync(GunState.queue(gun), total, caliberOf(gun));
        Map<String, Integer> grouped = new LinkedHashMap<>();
        for (GunState.Round r : full.subList(capTotal, full.size())) grouped.merge(r.encode(), 1, Integer::sum);
        grouped.forEach((k, n) -> { GunState.Round r = GunState.Round.decode(k);
            TarkovTacz.giveOrDrop(player, TarkovTacz.makeAmmoVariant(r.ammoId(), r.variant(), n)); });
        GunState.setQueue(gun, new ArrayList<>(full.subList(0, capTotal)));
        TarkovTacz.syncCounts(gun, capTotal);
    }
    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent e) {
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
                java.nio.file.Path file = AmmoVariants.configFile();
                if (file == null) { src.sendSystemMessage(Component.literal("[tarkovtacz] no config file")); return 0; }
                String err = AmmoVariants.loadFromFile(file);
                if (err != null) {
                    src.sendSystemMessage(Component.literal("[tarkovtacz] ammo_variants.json error (old definitions kept): " + err));
                    return 0;
                }
                com.nekoyukke.tarkovtacz.net.Net.broadcastVariants(AmmoVariants.sourceJson());
                src.sendSystemMessage(Component.literal("[tarkovtacz] reloaded " + AmmoVariants.all().size() + " ammo variants"));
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
                    var variant = AmmoVariants.resolve(ammoId, name, AmmoType.FMJ);
                    if (!variant.id().equalsIgnoreCase(name)) {
                        p.sendSystemMessage(Component.literal("[tarkovtacz] unknown variant '" + name + "' for " + caliber
                            + " (see /tarkovtacz ammo list " + caliber + ")"));
                        return 0;
                    }
                    int count = IntegerArgumentType.getInteger(ctx, "count");
                    while (count > 0) {
                        int n = Math.min(64, count); count -= n;
                        TarkovTacz.giveOrDrop(p, TarkovTacz.makeAmmoVariant(ammoId, variant, n));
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
                // accept either a generic type (ap/hp/...) or a variant id (m855a1); unknown = error, not FMJ
                boolean generic = java.util.Arrays.stream(AmmoType.values()).anyMatch(t -> t.id.equalsIgnoreCase(arg));
                var variant = generic ? AmmoVariants.representativeOrNull(caliber, AmmoType.byId(arg))
                                      : AmmoVariants.resolve(caliber, arg, AmmoType.FMJ);
                if (variant == null || (!generic && !variant.id().equalsIgnoreCase(arg))) {
                    p.sendSystemMessage(Component.literal("[tarkovtacz] unknown ammo type/variant '" + arg
                        + "' for " + caliber));
                    return 0;
                }
                GunState.setVariant(hand, variant);
                msg(p, "msg.tarkovtacz.ammo_converted", variant.displayName(), hand.getCount());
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
    private static int ammoList(CommandSourceStack p, String caliberFilter) {
        Map<String, List<AmmoVariants.Variant>> byCaliber = new TreeMap<>();
        for (AmmoVariants.Variant v : AmmoVariants.all())
            byCaliber.computeIfAbsent(v.caliber(), k -> new ArrayList<>()).add(v);
        for (var en : byCaliber.entrySet()) {
            if (caliberFilter != null && !en.getKey().equals(AmmoVariants.canonicalCaliber(caliberFilter))) continue;
            StringBuilder sb = new StringBuilder("[tarkovtacz] ").append(en.getKey()).append(": ");
            for (AmmoVariants.Variant v : en.getValue())
                sb.append(v.id()).append("(pen").append(String.format("%.0f", v.penetration()))
                  .append("/dmg").append(String.format("%.2f", v.damage()))
                  .append(v.tracer() ? "/tracer" : "").append(v.subsonic() ? "/sub" : "").append(") ");
            p.sendSystemMessage(Component.literal(sb.toString()));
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
        String feed = idx.getGunData().getReloadData().getType() == FeedType.MAGAZINE ? "magazine" : "internal";
        if (!Config.ENABLE_MAGAZINES.get()) feed = "internal"; // reflect system OFF
        Profile prof = Profile.resolve(gunId.toString(), gunId.getPath(), caliber, feed);
        return gunId + " type=" + idx.getType() + " caliber=" + caliber + " feed=" + prof.feed
            + " family=" + ("magazine".equals(prof.feed) ? prof.family : "-") + " rule=" + prof.familyRule;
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
            .anyMatch(m -> m.getModId().toLowerCase().contains("arcana"));
        p.sendSystemMessage(Component.literal("[tarkovtacz] systems grid=" + Config.ENABLE_GRID.get()
            + " ammoTypes=" + Config.ENABLE_AMMO_TYPES.get() + " jam=" + Config.ENABLE_JAM.get()
            + " magazines=" + Config.ENABLE_MAGAZINES.get()));
        p.sendSystemMessage(Component.literal("[tarkovtacz] guns=" + guns.size() + " namespaces=" + byNs
            + " calibers=" + calibers.size() + " arcana=" + arcana));
        Map<String, Integer> variantCounts = new TreeMap<>();
        for (AmmoVariants.Variant v : AmmoVariants.all()) variantCounts.merge(v.caliber(), 1, Integer::sum);
        p.sendSystemMessage(Component.literal("[tarkovtacz] ammo variants by caliber: " + variantCounts
            + " (config: " + AmmoVariants.configFile() + ")"));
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
            sb.append("# systems grid=").append(Config.ENABLE_GRID.get())
              .append(" ammoTypes=").append(Config.ENABLE_AMMO_TYPES.get())
              .append(" jam=").append(Config.ENABLE_JAM.get())
              .append(" magazines=").append(Config.ENABLE_MAGAZINES.get()).append('\n');
            sb.append("# tarkovtacz control dump. Copy lines into config profiles to override.\n");
            sb.append("# format: <gunId>;family=<family>;feed=magazine|internal;jamMul=1.0;damageMul=1.0\n");
            for (var en : allGuns()) {
                String caliber = String.valueOf(en.getValue().getGunData().getAmmoId());
                String feed = en.getValue().getGunData().getReloadData().getType() == FeedType.MAGAZINE ? "magazine" : "internal";
                if (!Config.ENABLE_MAGAZINES.get()) feed = "internal";
                Profile prof = Profile.resolve(en.getKey().toString(), en.getKey().getPath(), caliber, feed);
                sb.append("# ").append(describeGun(en.getKey(), en.getValue())).append('\n');
                sb.append(en.getKey()).append(";family=").append(prof.family).append(";feed=").append(prof.feed).append('\n');
            }
            sb.append("# ammo variants (edit config/tarkovtacz/ammo_variants.json, then /tarkovtacz ammo reload)\n");
            Map<String, List<AmmoVariants.Variant>> byCaliber = new TreeMap<>();
            for (AmmoVariants.Variant v : AmmoVariants.all())
                byCaliber.computeIfAbsent(v.caliber(), k -> new ArrayList<>()).add(v);
            byCaliber.forEach((cal, list) -> {
                sb.append("# ").append(cal).append(": ");
                for (AmmoVariants.Variant v : list)
                    sb.append(v.id()).append("(pen").append(String.format("%.0f", v.penetration()))
                      .append("/dmg").append(String.format("%.2f", v.damage())).append(") ");
                sb.append('\n');
            });
            Files.writeString(file, sb.toString());
            p.sendSystemMessage(Component.literal("[tarkovtacz] wrote " + file));
            return 1;
        } catch (IOException ex) {
            p.sendSystemMessage(Component.literal("[tarkovtacz] dump failed: " + ex.getMessage()));
            return 0;
        }
    }

    @SubscribeEvent
    public static void onPickup(EntityItemPickupEvent e) {
        if (!(e.getEntity() instanceof ServerPlayer player)) return;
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
        if (prof == null || !prof.enabled || !"magazine".equals(prof.feed)) return;
        if (!findMagazine(player, gun, prof, true).isEmpty()) return;
        if (player.getInventory().getFreeSlot() < 0) return; // no room: retry on next pickup, flag untouched
        GunState.tag(gun).putBoolean("starterMagGiven", true);
        int cap = TarkovTacz.indexOf(gun).map(i -> i.getGunData().getAmmoAmount()).orElse(30);
        TarkovTacz.giveOrDrop(player, TarkovTacz.makeMagazine(prof.family, Math.min(cap, prof.capFor(prof.family))));
        msg(player, "msg.tarkovtacz.starter_magazine", prof.family);
    }
}
