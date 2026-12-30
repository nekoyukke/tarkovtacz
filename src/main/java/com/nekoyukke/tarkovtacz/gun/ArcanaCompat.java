package com.nekoyukke.tarkovtacz.gun;

import net.minecraft.nbt.*;
import net.minecraft.world.item.ItemStack;
import java.util.*;

/**
 * Reading Arcana's currently selected ammo type without depending on Arcana.
 * Arcana stores the selection on the gun stack (its classes are obfuscated
 * and there is no public API), so this scans the gun's NBT for string values
 * that parse as a named ammo id of the gun's caliber, excluding our own
 * compound and the gun/display id keys. If exactly one distinct candidate
 * exists it is the current type; ambiguity or absence returns null and the
 * caller falls back to the gun data's base ammo. Writing (after a magazine
 * swap, so Arcana's bullet data matches the magazine head) replaces that
 * same unique entry in place; if it cannot be identified uniquely, nothing
 * is written.
 */
public final class ArcanaCompat {
    private ArcanaCompat() {}
    private static final Set<String> SKIP_KEYS = Set.of("GunId", "GunDisplayId", GunState.ROOT);

    /** Current Arcana ammo id for this gun, or null when not identifiable. */
    public static String currentAmmoId(ItemStack gun, String baseAmmoId) {
        return currentAmmoId(gun.getTag(), baseAmmoId);
    }
    public static String currentAmmoId(CompoundTag tag, String baseAmmoId) {
        if (tag == null || baseAmmoId == null) return null;
        String caliber = AmmoTypes.canonicalCaliber(baseAmmoId);
        Set<String> candidates = new LinkedHashSet<>();
        collect(tag, caliber, candidates);
        candidates.remove(baseAmmoId);
        if (candidates.size() == 1) return candidates.iterator().next();
        if (candidates.isEmpty()) return baseAmmoId; // never switched: base type
        return null; // ambiguous: do not guess
    }
    private static void collect(CompoundTag tag, String caliber, Set<String> out) {
        for (String key : tag.getAllKeys()) {
            if (SKIP_KEYS.contains(key)) continue;
            Tag t = tag.get(key);
            if (t instanceof CompoundTag c) collect(c, caliber, out);
            else if (t instanceof ListTag list) {
                for (Tag e : list) if (e instanceof CompoundTag c) collect(c, caliber, out);
            } else if (t instanceof StringTag st) {
                String v = st.getAsString();
                AmmoTypes.ParsedAmmo parsed = AmmoTypes.parseAmmoId(v);
                if (v.contains(":") && parsed.named() && parsed.caliber().equals(caliber))
                    out.add(v);
            }
        }
    }
    /** Point Arcana's stored selection at newAmmoId by rewriting the unique
     *  NBT entry that held oldAmmoId. Returns false when not identifiable. */
    public static boolean writeCurrentAmmoId(ItemStack gun, String oldAmmoId, String newAmmoId) {
        return writeCurrentAmmoId(gun.getTag(), oldAmmoId, newAmmoId);
    }
    public static boolean writeCurrentAmmoId(CompoundTag tag, String oldAmmoId, String newAmmoId) {
        if (tag == null || oldAmmoId == null || newAmmoId == null || oldAmmoId.equals(newAmmoId))
            return false;
        List<CompoundTag> holders = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        findHolders(tag, oldAmmoId, holders, keys);
        if (holders.size() != 1) return false;
        holders.get(0).putString(keys.get(0), newAmmoId);
        return true;
    }
    private static void findHolders(CompoundTag tag, String value,
                                    List<CompoundTag> holders, List<String> keys) {
        for (String key : tag.getAllKeys()) {
            if (SKIP_KEYS.contains(key)) continue;
            Tag t = tag.get(key);
            if (t instanceof CompoundTag c) findHolders(c, value, holders, keys);
            else if (t instanceof ListTag list) {
                for (Tag e : list) if (e instanceof CompoundTag c) findHolders(c, value, holders, keys);
            } else if (t instanceof StringTag st && st.getAsString().equals(value)) {
                holders.add(tag); keys.add(key);
            }
        }
    }
    /** Last Arcana selection we observed for this gun (switch detection). */
    public static String lastSeen(ItemStack gun) {
        String v = GunState.peek(gun).getString("arcanaAmmoId");
        return v.isEmpty() ? null : v;
    }
    public static void remember(ItemStack gun, String ammoId) {
        if (ammoId == null) GunState.tag(gun).remove("arcanaAmmoId");
        else GunState.tag(gun).putString("arcanaAmmoId", ammoId);
    }
}
