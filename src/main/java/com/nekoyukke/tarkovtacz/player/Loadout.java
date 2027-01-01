package com.nekoyukke.tarkovtacz.player;

import com.nekoyukke.tarkovtacz.Config;
import com.nekoyukke.tarkovtacz.TarkovTacz;
import com.nekoyukke.tarkovtacz.grid.GridStore;
import com.tacz.guns.api.item.IGun;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import java.util.*;

/**
 * v1.6.0 loadout rules: weapon slots, quick slots and pockets.
 *
 * Storage design (loss prevention first):
 * - Weapon slots ARE hotbar slots 0/1 (primary) and 2 (sidearm); quick
 *   slots are hotbar 3-8. Vanilla number keys therefore already switch
 *   weapons (1/2/3) and quick items (4-9), the selected slot is the hand,
 *   and disabling the system needs no item migration at all.
 * - Pockets are a small grid stored as placements on a dummy stack in the
 *   player's persistent data (same GridStore format as containers).
 * - The vanilla main inventory (slots 9-35) stays as a migration overflow:
 *   enforcement gradually moves its contents into pockets / worn rig /
 *   worn backpack, but anything that does not fit stays visible in the
 *   loadout screen's overflow section instead of vanishing. Other mods
 *   writing to the vanilla inventory therefore cannot lose items; their
 *   items are simply re-filed on the next enforcement tick.
 *
 * Only the basic rules live here (slot indices, lookup order, safety
 * clamps); which gun types count as primary/sidearm and the pocket
 * dimensions come from config.
 */
public final class Loadout {
    private Loadout() {}

    public static final int PRIMARY_1 = 0, PRIMARY_2 = 1, SIDEARM = 2;
    public static final int QUICK_FIRST = 3, QUICK_LAST = 8;
    public static final int MAIN_FIRST = 9, MAIN_LAST = 35;

    public static boolean overhaulEnabled() {
        try { return Config.ENABLE_INVENTORY_OVERHAUL.get() && Config.ENABLE_GRID.get(); }
        catch (RuntimeException e) { return false; } // config not loaded yet
    }
    public static boolean weaponSlotsEnabled() {
        try { return Config.ENABLE_WEAPON_SLOTS.get(); }
        catch (RuntimeException e) { return false; }
    }

    // ---------- weapon / quick slot rules (pure, config-fed) ----------

    /** Gun type string (TaCZ index type), or null when not a gun / unknown. */
    public static String gunTypeOf(ItemStack stack) {
        if (stack == null || stack.isEmpty() || IGun.getIGunOrNull(stack) == null) return null;
        return TarkovTacz.indexOf(stack).map(i -> i.getType()).orElse(null);
    }
    public static boolean isGun(ItemStack stack) {
        return stack != null && !stack.isEmpty() && IGun.getIGunOrNull(stack) != null;
    }
    private static Set<String> normTypes(Collection<? extends String> types) {
        Set<String> out = new HashSet<>();
        if (types != null) for (String t : types)
            if (t != null && !t.isBlank()) out.add(t.trim().toLowerCase(Locale.ROOT));
        return out;
    }
    /**
     * May a gun of this type sit in the given weapon slot? Unknown type
     * (gunpack without an index entry) is allowed in primary slots only:
     * never guess that an unknown gun is a sidearm.
     */
    public static boolean fitsWeaponSlot(int slot, String gunType,
                                         Collection<? extends String> primaryTypes,
                                         Collection<? extends String> sidearmTypes) {
        if (slot == SIDEARM) {
            return gunType != null && normTypes(sidearmTypes).contains(gunType.toLowerCase(Locale.ROOT));
        }
        if (slot == PRIMARY_1 || slot == PRIMARY_2) {
            if (gunType == null) return true;
            Set<String> primary = normTypes(primaryTypes);
            return primary.isEmpty() || primary.contains(gunType.toLowerCase(Locale.ROOT))
                || normTypes(sidearmTypes).contains(gunType.toLowerCase(Locale.ROOT));
        }
        return false;
    }
    public static boolean fitsWeaponSlot(int slot, ItemStack stack) {
        if (!isGun(stack)) return false;
        try {
            return fitsWeaponSlot(slot, gunTypeOf(stack),
                Config.PRIMARY_WEAPON_TYPES.get(), Config.SIDEARM_WEAPON_TYPES.get());
        } catch (RuntimeException e) { return true; }
    }
    /** Quick slots hold medical / grenades / tools, not guns (spare guns
     *  belong in a grid). Config can allow guns there. */
    public static boolean fitsQuickSlot(boolean stackIsGun, boolean allowGuns) {
        return allowGuns || !stackIsGun;
    }
    public static boolean fitsQuickSlot(ItemStack stack) {
        try { return fitsQuickSlot(isGun(stack), Config.QUICK_SLOT_ALLOW_GUNS.get()); }
        catch (RuntimeException e) { return true; }
    }
    public static boolean isWeaponSlot(int invSlot) { return invSlot >= 0 && invSlot <= SIDEARM; }
    public static boolean isQuickSlot(int invSlot) { return invSlot >= QUICK_FIRST && invSlot <= QUICK_LAST; }

    // ---------- pockets storage ----------

    private static final String POCKETS_KEY = "tarkovtacz_pockets";
    public static final int POCKETS_DEFAULT_COLS = 4, POCKETS_DEFAULT_ROWS = 2;

    public static int[] pocketDims() {
        int[] s = com.nekoyukke.tarkovtacz.grid.ItemSizeConfig.container("pockets");
        if (s == null) return new int[]{POCKETS_DEFAULT_COLS, POCKETS_DEFAULT_ROWS};
        return new int[]{Math.max(1, Math.min(16, s[0])), Math.max(1, Math.min(8, s[1]))};
    }

    /** Fresh dummy stack carrying the pocket placements (copy-out). */
    public static ItemStack pocketsStack(Player player) {
        CompoundTag data = PlayerData.persistentData(player);
        if (data.contains(POCKETS_KEY, CompoundTag.TAG_COMPOUND)) {
            ItemStack s = ItemStack.of(data.getCompound(POCKETS_KEY).copy());
            if (!s.isEmpty()) return s;
        }
        return new ItemStack(Items.PAPER);
    }
    public static boolean hasPockets(Player player) {
        return !GridStore.load(pocketsStack(player)).isEmpty();
    }
    /** Persist a pockets dummy stack (copy-in). */
    public static void setPocketsStack(Player player, ItemStack dummy) {
        CompoundTag data = PlayerData.persistentData(player);
        if (dummy == null || GridStore.load(dummy).isEmpty()) {
            data.remove(POCKETS_KEY);
            return;
        }
        ItemStack one = dummy.copy(); one.setCount(1);
        data.put(POCKETS_KEY, one.save(new CompoundTag()));
    }
    public static List<ItemStack> pocketContents(Player player) {
        List<ItemStack> out = new ArrayList<>();
        for (GridStore.Placement p : GridStore.load(pocketsStack(player)))
            if (!p.isRaw() && !p.stack.isEmpty()) out.add(p.stack);
        return out;
    }
    /** Remove and return every pocket placement stack (death / evacuation).
     *  Raw (unknown-item) placements are returned as their raw compounds
     *  re-wrapped so nothing is silently deleted: callers that cannot hand
     *  raw entries back must keep them via {@link #extractRawPockets}. */
    public static List<ItemStack> extractPockets(Player player) {
        ItemStack dummy = pocketsStack(player);
        List<GridStore.Placement> placements = GridStore.load(dummy);
        List<ItemStack> out = new ArrayList<>();
        List<GridStore.Placement> keep = new ArrayList<>();
        for (GridStore.Placement p : placements) {
            if (p.isRaw()) keep.add(p);
            else if (!p.stack.isEmpty()) out.add(p.stack);
        }
        if (keep.isEmpty()) setPocketsStack(player, null);
        else {
            GridStore.save(dummy, keep);
            PlayerData.persistentData(player).put(POCKETS_KEY,
                dummy.copy().save(new CompoundTag()));
        }
        return out;
    }
    /** Move raw pocket entries (unknown items) verbatim between players. */
    public static void moveRawPockets(Player from, Player to) {
        ItemStack dummy = pocketsStack(from);
        List<GridStore.Placement> raw = new ArrayList<>();
        for (GridStore.Placement p : GridStore.load(dummy)) if (p.isRaw()) raw.add(p);
        if (raw.isEmpty()) return;
        ItemStack target = pocketsStack(to);
        List<GridStore.Placement> existing = GridStore.load(target);
        existing.addAll(raw);
        GridStore.save(target, existing);
        setPocketsStack(to, target);
        // remove raw from source
        List<GridStore.Placement> rest = new ArrayList<>();
        for (GridStore.Placement p : GridStore.load(dummy)) if (!p.isRaw()) rest.add(p);
        GridStore.save(dummy, rest);
        setPocketsStack(from, dummy);
    }
    /**
     * Clone migration for pockets, mirroring PlayerData.handleClone:
     * returns stacks the caller must give/drop (normally empty).
     */
    public static List<ItemStack> handleClonePockets(Player original, Player clone,
                                                     boolean wasDeath, boolean keepInventory) {
        List<ItemStack> contents = extractPockets(original);
        extractPockets(clone); // discard any Forge-copied pockets: original is authoritative
        PlayerData.persistentData(clone).remove(POCKETS_KEY);
        if (!wasDeath || keepInventory) {
            // Re-file into the clone's pockets; overflow is handed back.
            ItemStack dummy = new ItemStack(Items.PAPER);
            int[] dims = pocketDims();
            List<ItemStack> leftover = new ArrayList<>();
            for (ItemStack s : contents) {
                int left = GridStore.insert(dummy, dims[0], dims[1], s);
                if (left > 0) { ItemStack rest = s.copy(); rest.setCount(left); leftover.add(rest); }
            }
            setPocketsStack(clone, dummy);
            moveRawPockets(original, clone);
            return leftover;
        }
        // Death without keepInventory: drops-event extraction normally took
        // these already; anything still here is handed back for dropping.
        // Raw entries stay with the original (they cannot drop as items);
        // move them to the clone so a returning mod can materialize them.
        moveRawPockets(original, clone);
        return contents;
    }
}
