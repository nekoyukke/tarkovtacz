package com.nekoyukke.tarkovtacz.gun;

import com.nekoyukke.tarkovtacz.Config;
import com.nekoyukke.tarkovtacz.TarkovTacz;
import com.nekoyukke.tarkovtacz.grid.GridMath;
import com.nekoyukke.tarkovtacz.grid.GridStore;
import com.nekoyukke.tarkovtacz.grid.ItemSizes;
import com.nekoyukke.tarkovtacz.item.ContainerItem;
import com.nekoyukke.tarkovtacz.item.MagazineItem;
import com.nekoyukke.tarkovtacz.player.PlayerData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Magazine search / extraction / return across pockets, carried containers
 * and worn rig/backpack. Replaces Events.findMagazine / extractMagazine /
 * returnMagazine (same scoring: fullest fitting magazine wins, FamilyTable
 * decides fit) with location-carrying candidates so a magazine found inside
 * a container can be removed from exactly there.
 *
 * The secure pouch is never searched and never a return target: it is a
 * kept-on-death stash, not raid-accessible storage. Nested containers are
 * not recursed into (GridStore.insert already forbids nesting).
 *
 * Typical swap flow (Events.completeMagSwap replacement):
 *   Candidate c = MagSearch.findBest(player, gun, prof, false).orElse(null);
 *   ... re-validate c.snapshot() (rounds, capacity cap) ...
 *   ItemStack newMag = MagSearch.extract(player, c);
 *   if (newMag.isEmpty()) abort; // moved since search: nothing was lost
 *   ... build oldMag ...
 *   MagSearch.returnMagazine(player, oldMag);
 * Re-run findBest at completion time (as the old code re-ran findMagazine);
 * extract()'s content verification is the second line of defense.
 */
public final class MagSearch {
    private MagSearch() {}

    /** Search/return scope, mirroring Config.MAG_SEARCH_SCOPE. Pockets
     *  (inventory + offhand) are always included; the scope only adds
     *  container locations on top. */
    public enum Scope {
        INVENTORY, CONTAINERS, EQUIPPED, ALL;
        public boolean includesCarried() { return this == CONTAINERS || this == ALL; }
        public boolean includesEquipped() { return this == EQUIPPED || this == ALL; }
        public static Scope fromConfig(String s) {
            if (s == null) return ALL;
            return switch (s.trim().toLowerCase(java.util.Locale.ROOT)) {
                case "inventory" -> INVENTORY;
                case "containers" -> CONTAINERS;
                case "equipped" -> EQUIPPED;
                default -> ALL; // "all" and anything unrecognized
            };
        }
        public static Scope fromConfig() {
            try {
                boolean synced = com.nekoyukke.tarkovtacz.net.Net.useSyncedConfig();
                Scope scope = fromConfig(synced
                    ? com.nekoyukke.tarkovtacz.net.Net.clientMagScope
                    : Config.MAG_SEARCH_SCOPE.get());
                // enableEquip=false: worn containers are inert storage
                // (unequip with Shift+N/B to reach them), so the equipped
                // scope is dropped from search and return alike.
                boolean equip = synced
                    ? com.nekoyukke.tarkovtacz.net.Net.clientEnableEquip
                    : Config.ENABLE_EQUIP.get();
                if (!equip && scope.includesEquipped())
                    scope = scope == ALL ? CONTAINERS : INVENTORY;
                return scope;
            } catch (RuntimeException e) { return ALL; } // config not loaded yet
        }
    }

    public enum LocationKind { INVENTORY_SLOT, POCKETS, OFFHAND, CARRIED_CONTAINER, EQUIPPED_CONTAINER }

    /**
     * A magazine plus where it lives. snapshot is a copy taken at search
     * time; extract() re-verifies index + content against it before removing
     * anything. slot is the equip slot for EQUIPPED_CONTAINER, the container
     * kind for CARRIED_CONTAINER, null otherwise. containerUuid is the
     * carried container's menu UUID if it has one (identity anchor across
     * inventory rearrangement), else null.
     */
    public record Candidate(LocationKind kind, int inventorySlot, PlayerData.EquipSlot slot,
                            UUID containerUuid, int placementIndex,
                            ItemStack snapshot, int rounds, int priority, int order) {
        public Candidate { snapshot = snapshot.copy(); }
    }

    public enum ReturnResult { INVENTORY, POCKETS, EQUIPPED_RIG, EQUIPPED_BACKPACK, CARRIED_CONTAINER, OFFHAND, OVERFLOW, DROPPED }

    /** Old-magazine return priority (v1.7.0, as documented): inventory
     *  -> pockets -> worn rig/backpack -> carried containers -> offhand
     *  -> stash/mail/drop overflow. Scope still gates the container
     *  steps; pockets only exist while the overhaul is on. */
    public enum ReturnDest { INVENTORY, POCKETS, EQUIPPED, CARRIED, OFFHAND, OVERFLOW }
    public static List<ReturnDest> returnOrder() {
        return List.of(ReturnDest.INVENTORY, ReturnDest.POCKETS, ReturnDest.EQUIPPED,
            ReturnDest.CARRIED, ReturnDest.OFFHAND, ReturnDest.OVERFLOW);
    }

    // ---------- scoring (identical to Events.magScore / caliberOf) ----------

    public static String caliberOf(ItemStack gun) {
        return TarkovTacz.indexOf(gun).map(i -> String.valueOf(i.getGunData().getAmmoId())).orElse(null);
    }
    /** Loaded rounds if the stack is a fitting magazine, else -1. */
    public static int score(ItemStack s, Profile prof, String caliber, boolean allowEmpty) {
        if (!(s.getItem() instanceof MagazineItem)) return -1;
        // Over-cap magazines are not candidates at all: selecting one
        // wasted the whole reload timer and then aborted, never trying
        // the next magazine.
        if (GunState.magCapacity(s) > prof.capFor(prof.family)) return -1;
        int rounds = GunState.queueSize(s); // active + overflow
        if (rounds == 0 && !allowEmpty) return -1;
        // Every loaded round must match the gun caliber, not just head:
        // a mixed-caliber queue would transmute tail rounds on fire.
        String gunCal = AmmoTypes.canonicalCaliber(caliber);
        for (GunState.Round r : GunState.queue(s))
            if (!AmmoTypes.canonicalCaliber(r.ammoId()).equals(gunCal)) return -1;
        if (!FamilyTable.fits(GunState.magFamily(s), GunState.magAmmoId(s), rounds == 0,
            prof.family, caliber)) return -1;
        // Effective rounds: an overfilled cap-10 mag is worth 10, not 100.
        return Math.min(rounds, GunState.magCapacity(s));
    }

    // Tie-break after rounds: pockets first (legacy behavior), then worn rig,
    // carried rig, worn backpack, carried backpack. A future per-location
    // reload-time penalty can key off Candidate.kind()/slot().
    private static int priority(LocationKind kind, PlayerData.EquipSlot slot) {
        return switch (kind) {
            case INVENTORY_SLOT -> 0;
            case POCKETS -> 1;
            case OFFHAND -> 2;
            case EQUIPPED_CONTAINER -> slot == PlayerData.EquipSlot.RIG ? 3 : 5;
            case CARRIED_CONTAINER -> slot == PlayerData.EquipSlot.RIG ? 4 : 6;
        };
    }

    // ---------- search ----------

    public static List<Candidate> findAll(ServerPlayer player, ItemStack gun, Profile prof,
                                          boolean allowEmpty, Scope scope) {
        String caliber = caliberOf(gun);
        List<Candidate> out = new ArrayList<>();
        int[] order = {0};
        List<ItemStack> items = player.getInventory().items;
        for (int i = 0; i < items.size(); i++) {
            int n = score(items.get(i), prof, caliber, allowEmpty);
            if (n >= 0) out.add(new Candidate(LocationKind.INVENTORY_SLOT, i, null, null, -1,
                items.get(i), n, priority(LocationKind.INVENTORY_SLOT, null), order[0]++));
        }
        int offScore = score(player.getOffhandItem(), prof, caliber, allowEmpty);
        if (offScore >= 0) out.add(new Candidate(LocationKind.OFFHAND, -1, null, null, -1,
            player.getOffhandItem(), offScore, priority(LocationKind.OFFHAND, null), order[0]++));
        // Pockets (v1.6.0) are searched like inventory slots, but only
        // while the overhaul is on: with it off pockets are evacuated and
        // must not act as invisible storage.
        if (com.nekoyukke.tarkovtacz.player.Loadout.overhaulEnabled()) {
            com.nekoyukke.tarkovtacz.player.Loadout.sanitizePockets(player,
                stack -> com.nekoyukke.tarkovtacz.Events.giveOrOverflow(player, stack));
            ItemStack pockets = com.nekoyukke.tarkovtacz.player.Loadout.pocketsStack(player);
            List<GridStore.Placement> placements = GridStore.load(pockets);
            for (int i = 0; i < placements.size(); i++) {
                ItemStack s = placements.get(i).stack;
                int n = score(s, prof, caliber, allowEmpty);
                if (n >= 0) out.add(new Candidate(LocationKind.POCKETS, -1, null, null, i,
                    s, n, priority(LocationKind.POCKETS, null), order[0]++));
            }
        }
        if (scope.includesCarried()) {
            for (int i = 0; i < items.size(); i++)
                scanContainer(player, items.get(i), LocationKind.CARRIED_CONTAINER, i, prof, caliber, allowEmpty, out, order);
            scanContainer(player, player.getOffhandItem(), LocationKind.CARRIED_CONTAINER, -1,
                prof, caliber, allowEmpty, out, order);
        }
        if (scope.includesEquipped()) {
            for (PlayerData.EquipSlot slot : PlayerData.EquipSlot.values()) {
                ItemStack worn = PlayerData.get(player, slot);
                // Corrupt kind mismatch: never sanitize a copy we cannot
                // write back (ejections would duplicate).
                if (PlayerData.slotOf(worn) != slot) continue;
                // Re-place grown guns before indexing placements, and write
                // back so extract() sees the same indices.
                if (sanitizeContainer(player, worn)) PlayerData.set(player, slot, worn);
                scanContainer(player, worn, LocationKind.EQUIPPED_CONTAINER, -1,
                    prof, caliber, allowEmpty, out, order, slot);
            }
        }
        out.sort(Comparator.comparingInt(Candidate::rounds).reversed()
            .thenComparingInt(Candidate::priority)
            .thenComparingInt(Candidate::order));
        return out;
    }
    public static List<Candidate> findAll(ServerPlayer player, ItemStack gun, Profile prof, boolean allowEmpty) {
        return findAll(player, gun, prof, allowEmpty, Scope.fromConfig());
    }
    public static Optional<Candidate> findBest(ServerPlayer player, ItemStack gun, Profile prof,
                                               boolean allowEmpty, Scope scope) {
        List<Candidate> all = findAll(player, gun, prof, allowEmpty, scope);
        return all.isEmpty() ? Optional.empty() : Optional.of(all.get(0));
    }
    public static Optional<Candidate> findBest(ServerPlayer player, ItemStack gun, Profile prof, boolean allowEmpty) {
        return findBest(player, gun, prof, allowEmpty, Scope.fromConfig());
    }

    /** GridStore.sanitize with eject-to-player; true when NBT changed. */
    static boolean sanitizeContainer(ServerPlayer player, ItemStack container) {
        if (!(container.getItem() instanceof ContainerItem ci) || ci.secure) return false;
        boolean changed = GridStore.sanitize(container, ci.cols(), ci.rows(),
            stack -> com.nekoyukke.tarkovtacz.Events.giveOrOverflow(player, stack));
        if (changed) player.getInventory().setChanged();
        return changed;
    }
    private static void scanContainer(ServerPlayer player, ItemStack container, LocationKind kind, int inventorySlot,
                                      Profile prof, String caliber, boolean allowEmpty,
                                      List<Candidate> out, int[] order) {
        if (kind == LocationKind.CARRIED_CONTAINER) sanitizeContainer(player, container);
        scanContainer(player, container, kind, inventorySlot, prof, caliber, allowEmpty, out, order, null);
    }
    private static void scanContainer(ServerPlayer player, ItemStack container, LocationKind kind, int inventorySlot,
                                      Profile prof, String caliber, boolean allowEmpty,
                                      List<Candidate> out, int[] order, PlayerData.EquipSlot equippedSlot) {
        if (!(container.getItem() instanceof ContainerItem ci) || ci.secure) return;
        PlayerData.EquipSlot slot = equippedSlot != null ? equippedSlot : PlayerData.slotOf(container);
        if (slot == null) return;
        // Corrupt storage (backpack in the rig slot) could never be written
        // back after extraction, so do not offer its magazines at all.
        if (equippedSlot != null && PlayerData.slotOf(container) != equippedSlot) return;
        UUID uuid = container.hasTag() && container.getTag().hasUUID("tarkovtacz_uuid")
            ? container.getTag().getUUID("tarkovtacz_uuid") : null;
        List<GridStore.Placement> placements = GridStore.load(container);
        for (int i = 0; i < placements.size(); i++) {
            ItemStack s = placements.get(i).stack;
            int n = score(s, prof, caliber, allowEmpty);
            if (n >= 0) out.add(new Candidate(kind, inventorySlot, slot, uuid, i,
                s, n, priority(kind, slot), order[0]++));
        }
    }

    // ---------- extract ----------

    private static boolean matches(ItemStack current, ItemStack snapshot) {
        return !current.isEmpty() && current.getCount() == snapshot.getCount()
            && ItemStack.isSameItemSameTags(current, snapshot);
    }

    /**
     * Remove the candidate magazine from wherever it lives and return it.
     * Returns EMPTY and changes nothing if the magazine has moved or changed
     * since the search (placement index + full content are re-verified after
     * a fresh GridStore.load). Content-identical replacement stacks count as
     * a match: removing them is equivalent and cannot duplicate or lose items.
     */
    public static ItemStack extract(ServerPlayer player, Candidate c) {
        ItemStack removed = extractInner(player, c);
        // Corrupt count>1 magazine stack: the swap consumes one magazine;
        // hand the excess back instead of discarding it with the stack.
        if (removed.getCount() > 1) {
            ItemStack excess = removed.copy(); excess.setCount(removed.getCount() - 1);
            removed.setCount(1);
            com.nekoyukke.tarkovtacz.Events.giveOrOverflow(player, excess);
        }
        return removed;
    }
    private static ItemStack extractInner(ServerPlayer player, Candidate c) {
        if (c == null) return ItemStack.EMPTY;
        switch (c.kind()) {
            case INVENTORY_SLOT -> {
                List<ItemStack> items = player.getInventory().items;
                if (c.inventorySlot() < 0 || c.inventorySlot() >= items.size()) return ItemStack.EMPTY;
                ItemStack current = items.get(c.inventorySlot());
                if (!matches(current, c.snapshot())) return ItemStack.EMPTY;
                items.set(c.inventorySlot(), ItemStack.EMPTY);
                player.getInventory().setChanged();
                return current;
            }
            case POCKETS -> {
                ItemStack pockets = com.nekoyukke.tarkovtacz.player.Loadout.pocketsStack(player);
                List<GridStore.Placement> placements = GridStore.load(pockets);
                int i = c.placementIndex();
                if (i < 0 || i >= placements.size()) return ItemStack.EMPTY;
                if (!matches(placements.get(i).stack, c.snapshot())) return ItemStack.EMPTY;
                ItemStack removed = placements.remove(i).stack;
                GridStore.save(pockets, placements);
                com.nekoyukke.tarkovtacz.player.Loadout.setPocketsStack(player, pockets);
                return removed;
            }
            case OFFHAND -> {
                ItemStack current = player.getOffhandItem();
                if (!matches(current, c.snapshot())) return ItemStack.EMPTY;
                player.setItemSlot(EquipmentSlot.OFFHAND, ItemStack.EMPTY);
                player.getInventory().setChanged();
                return current;
            }
            case EQUIPPED_CONTAINER -> {
                ItemStack container = PlayerData.get(player, c.slot());
                ItemStack removed = extractFromContainer(container, c);
                if (removed.isEmpty()) return ItemStack.EMPTY;
                // Write back before handing the magazine out; if the worn
                // stack no longer validates, discard the copy: nothing lost.
                if (!PlayerData.set(player, c.slot(), container)) return ItemStack.EMPTY;
                return removed;
            }
            case CARRIED_CONTAINER -> {
                for (ItemStack container : carriedContainers(player, c)) {
                    ItemStack removed = extractFromContainer(container, c);
                    if (!removed.isEmpty()) {
                        player.getInventory().setChanged();
                        return removed;
                    }
                }
                return ItemStack.EMPTY;
            }
        }
        return ItemStack.EMPTY;
    }

    /** Verify placement index + content on a fresh load, then remove. The
     *  container stack itself is mutated (GridStore.save); callers holding a
     *  copy (equipped) must write it back. */
    private static ItemStack extractFromContainer(ItemStack container, Candidate c) {
        if (!(container.getItem() instanceof ContainerItem ci) || ci.secure) return ItemStack.EMPTY;
        List<GridStore.Placement> placements = GridStore.load(container);
        int i = c.placementIndex();
        if (i < 0 || i >= placements.size()) return ItemStack.EMPTY;
        if (!matches(placements.get(i).stack, c.snapshot())) return ItemStack.EMPTY;
        ItemStack removed = placements.remove(i).stack;
        GridStore.save(container, placements);
        return removed;
    }

    /** Live carried container stacks that could be the candidate's container:
     *  same kind, and same menu UUID when the candidate has one. Without a
     *  UUID (never opened) every same-kind container is tried and the
     *  index+content check decides. */
    private static List<ItemStack> carriedContainers(ServerPlayer player, Candidate c) {
        List<ItemStack> out = new ArrayList<>();
        List<ItemStack> all = new ArrayList<>(player.getInventory().items);
        all.add(player.getOffhandItem());
        for (ItemStack s : all) {
            if (!(s.getItem() instanceof ContainerItem ci) || ci.secure) continue;
            if (PlayerData.slotOf(s) != c.slot()) continue;
            if (c.containerUuid() != null && !(s.hasTag() && s.getTag().hasUUID("tarkovtacz_uuid")
                    && c.containerUuid().equals(s.getTag().getUUID("tarkovtacz_uuid")))) continue;
            out.add(s);
        }
        return out;
    }

    // ---------- return ----------

    public static ReturnResult returnMagazine(ServerPlayer player, ItemStack mag) {
        return returnMagazine(player, mag, Scope.fromConfig());
    }

    /**
     * Put a magazine back, in returnOrder(): inventory -> pockets ->
     * worn rig/backpack -> carried rig/backpack -> offhand ->
     * stash/mail/drop. Container steps are gated by scope, so
     * Scope.INVENTORY is inventory -> pockets -> offhand -> overflow.
     * Never loses the magazine: the last resort is stash/mail, then a
     * drop. Inventory goes first, so sanitize ejections from the grid
     * steps below can never take the slot the magazine itself needed
     * (the old park-a-copy dance is gone).
     */
    public static ReturnResult returnMagazine(ServerPlayer player, ItemStack mag, Scope scope) {
        if (mag == null || mag.isEmpty()) return ReturnResult.INVENTORY;
        // Destination order is the shared constant (returnOrder), not a
        // hand-copied sequence.
        for (ReturnDest dest : returnOrder()) {
            switch (dest) {
                case INVENTORY -> {
                    // Respecting weapon/quick slot rules: the old magazine
                    // must not land in a weapon slot via vanilla add.
                    com.nekoyukke.tarkovtacz.player.Loadout.addToInventory(player, mag);
                    if (mag.isEmpty()) {
                        player.getInventory().setChanged();
                        return ReturnResult.INVENTORY;
                    }
                }
                case POCKETS -> {
                    // Only while the overhaul is on: with it off pockets
                    // are evacuated and must not act as invisible storage.
                    if (com.nekoyukke.tarkovtacz.player.Loadout.overhaulEnabled()) {
                        com.nekoyukke.tarkovtacz.player.Loadout.sanitizePockets(player,
                            stack -> com.nekoyukke.tarkovtacz.Events.giveOrOverflow(player, stack));
                        int[] dims = com.nekoyukke.tarkovtacz.player.Loadout.pocketDims();
                        ItemStack pockets = com.nekoyukke.tarkovtacz.player.Loadout.pocketsStack(player);
                        int leftover = GridStore.insert(pockets, dims[0], dims[1], mag);
                        if (leftover < mag.getCount()) {
                            com.nekoyukke.tarkovtacz.player.Loadout.setPocketsStack(player, pockets);
                            if (leftover == 0) return ReturnResult.POCKETS;
                            mag.setCount(leftover);
                        }
                    }
                }
                case EQUIPPED -> {
                    if (scope.includesEquipped()) {
                        for (PlayerData.EquipSlot slot : PlayerData.EquipSlot.values()) {
                            ItemStack container = PlayerData.get(player, slot);
                            if (PlayerData.slotOf(container) != slot) continue;
                            ContainerItem ci = (ContainerItem) container.getItem();
                            // Persist sanitize ejections even if the insert
                            // then fails, or they duplicate on the next
                            // return/search.
                            if (sanitizeContainer(player, container)
                                    && !PlayerData.set(player, slot, container)) continue;
                            int leftover = GridStore.insert(container, ci.cols(), ci.rows(), mag);
                            if (leftover >= mag.getCount()) continue; // nothing inserted: discard copy
                            if (!PlayerData.set(player, slot, container)) continue; // cannot persist: try next
                            if (leftover == 0) return slot == PlayerData.EquipSlot.RIG
                                ? ReturnResult.EQUIPPED_RIG : ReturnResult.EQUIPPED_BACKPACK;
                            mag.setCount(leftover);
                        }
                    }
                }
                case CARRIED -> {
                    if (scope.includesCarried()) {
                        for (PlayerData.EquipSlot kind : PlayerData.EquipSlot.values()) {
                            List<ItemStack> all = new ArrayList<>(player.getInventory().items);
                            all.add(player.getOffhandItem());
                            for (ItemStack container : all) {
                                if (PlayerData.slotOf(container) != kind) continue;
                                ContainerItem ci = (ContainerItem) container.getItem();
                                sanitizeContainer(player, container);
                                int leftover = GridStore.insert(container, ci.cols(), ci.rows(), mag);
                                if (leftover >= mag.getCount()) continue;
                                player.getInventory().setChanged();
                                if (leftover == 0) return ReturnResult.CARRIED_CONTAINER;
                                mag.setCount(leftover);
                            }
                        }
                    }
                }
                case OFFHAND -> {
                    if (player.getOffhandItem().isEmpty()) {
                        player.setItemSlot(EquipmentSlot.OFFHAND, mag.copy());
                        mag.setCount(0);
                        player.getInventory().setChanged();
                        return ReturnResult.OFFHAND;
                    }
                }
                case OVERFLOW -> {
                    // Stash -> mail -> drop (fast-reload intentional drops
                    // never come through here).
                    com.nekoyukke.tarkovtacz.Events.returnOverflow(player, mag);
                    return ReturnResult.OVERFLOW;
                }
            }
        }
        return ReturnResult.OVERFLOW;
    }

    /**
     * Would returnMagazine find a non-drop home for mag, assuming the
     * candidate `freeing` (may be null) is extracted first? Replacement for
     * the spaceAfterExtract pre-check in Events.completeMagSwap when
     * DROP_OLD_MAG_IF_FULL is off. Magazines are stacksTo(1), so no merge
     * cases need simulating.
     */
    public static boolean hasReturnSpace(ServerPlayer player, ItemStack mag, Scope scope, Candidate freeing) {
        if (mag == null || mag.isEmpty()) return true;
        if (com.nekoyukke.tarkovtacz.player.Loadout.overhaulEnabled()) {
            com.nekoyukke.tarkovtacz.player.Loadout.sanitizePockets(player,
                stack -> com.nekoyukke.tarkovtacz.Events.giveOrOverflow(player, stack));
            int[] dims = com.nekoyukke.tarkovtacz.player.Loadout.pocketDims();
            ItemStack pockets = com.nekoyukke.tarkovtacz.player.Loadout.pocketsStack(player);
            List<GridStore.Placement> placements = GridStore.load(pockets);
            if (freeing != null && freeing.kind() == LocationKind.POCKETS
                    && freeing.placementIndex() >= 0 && freeing.placementIndex() < placements.size())
                placements.remove(freeing.placementIndex());
            int[] size = ItemSizes.sizeOf(mag);
            List<GridMath.Rect> repaired = new ArrayList<>();
            for (GridMath.Rect r : GridMath.repair(dims[0], dims[1], GridStore.rects(placements)))
                if (r != null) repaired.add(r);
            if (GridMath.findSpot(dims[0], dims[1], repaired, size[0], size[1]) != null)
                return true;
        }
        // A free slot only counts if the magazine may actually sit there
        // (weapon slots reject magazines under the slot rules).
        for (int i = 0; i <= 35; i++)
            if (player.getInventory().getItem(i).isEmpty()
                    && com.nekoyukke.tarkovtacz.player.Loadout.fitsInventorySlot(i, mag))
                return true;
        if (player.getOffhandItem().isEmpty()) return true;
        if (freeing != null && freeing.kind() == LocationKind.OFFHAND) return true;
        if (freeing != null && freeing.kind() == LocationKind.INVENTORY_SLOT
                && com.nekoyukke.tarkovtacz.player.Loadout.fitsInventorySlot(freeing.inventorySlot(), mag))
            return true;
        if (scope.includesEquipped()) {
            for (PlayerData.EquipSlot slot : PlayerData.EquipSlot.values()) {
                int remove = freeing != null && freeing.kind() == LocationKind.EQUIPPED_CONTAINER
                    && freeing.slot() == slot ? freeing.placementIndex() : -1;
                ItemStack container = PlayerData.get(player, slot);
                if (PlayerData.slotOf(container) == slot && containerHasSpot(container, mag, remove)) return true;
            }
        }
        if (scope.includesCarried()) {
            List<ItemStack> all = new ArrayList<>(player.getInventory().items);
            all.add(player.getOffhandItem()); // index items.size() = offhand
            for (int i = 0; i < all.size(); i++) {
                ItemStack container = all.get(i);
                if (PlayerData.slotOf(container) == null) continue;
                boolean isFreeing = freeing != null && freeing.kind() == LocationKind.CARRIED_CONTAINER
                    && PlayerData.slotOf(container) == freeing.slot()
                    && (freeing.containerUuid() != null
                        ? container.hasTag() && container.getTag().hasUUID("tarkovtacz_uuid")
                            && freeing.containerUuid().equals(container.getTag().getUUID("tarkovtacz_uuid"))
                        : i == (freeing.inventorySlot() >= 0 ? freeing.inventorySlot()
                            : player.getInventory().items.size()));
                if (containerHasSpot(container, mag, isFreeing ? freeing.placementIndex() : -1)) return true;
            }
        }
        // Stash/mail are a real return home now: with either available
        // the swap need not abort even when DROP_OLD_MAG_IF_FULL is off.
        if (com.nekoyukke.tarkovtacz.player.StashMail.stashEnabled()
                && com.nekoyukke.tarkovtacz.player.StashMail.stashHasRoom(player, mag)) return true;
        if (com.nekoyukke.tarkovtacz.player.StashMail.mailEnabled()
                && com.nekoyukke.tarkovtacz.player.StashMail.mailCount(player)
                    < com.nekoyukke.tarkovtacz.player.StashMail.MAX_MAIL_ENTRIES_HARD) return true;
        return false;
    }

    private static boolean containerHasSpot(ItemStack container, ItemStack mag, int removeIndex) {
        if (!(container.getItem() instanceof ContainerItem ci) || ci.secure) return false;
        List<GridStore.Placement> placements = GridStore.load(container);
        if (removeIndex >= 0 && removeIndex < placements.size()) placements.remove(removeIndex);
        // Judge against the repaired layout (grown guns re-placed) without
        // mutating anything: this is a read-only pre-check.
        List<GridMath.Rect> repaired = new ArrayList<>();
        for (GridMath.Rect r : GridMath.repair(ci.cols(), ci.rows(), GridStore.rects(placements)))
            if (r != null) repaired.add(r);
        int[] size = ItemSizes.sizeOf(mag);
        if (GridMath.findSpot(ci.cols(), ci.rows(), repaired, size[0], size[1]) != null) return true;
        // GridStore.insert also merges into a same-item placement; count
        // that room too (magazines are stacksTo(1), but stay exact anyway).
        int mergeRoom = 0;
        for (GridStore.Placement p : placements) {
            if (p.isRaw()) continue;
            if (ItemStack.isSameItemSameTags(p.stack, mag))
                mergeRoom += GunState.mergeAmount(mag.getCount(), p.stack.getCount(), p.stack.getMaxStackSize());
        }
        return mergeRoom >= mag.getCount();
    }
}
