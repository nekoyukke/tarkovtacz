package com.nekoyukke.tarkovtacz.gun;

import net.minecraft.nbt.*;
import net.minecraft.world.item.ItemStack;
import java.util.*;

/**
 * All state this mod adds lives under one NBT compound "tarkovtacz" on the
 * gun / magazine / ammo stack. TaCZ and gunpack NBT keys are never touched.
 * Loaded-round queue entries are "ammoId|ammoType" pairs: Arcana-style
 * AmmoId switching stays orthogonal to our bullet-head type.
 */
public final class GunState {
    public static final String ROOT = "tarkovtacz";
    private GunState() {}
    public static CompoundTag tag(ItemStack s) { return s.getOrCreateTagElement(ROOT); }
    public static CompoundTag peek(ItemStack s) {
        CompoundTag t = s.getTag();
        return t != null && t.contains(ROOT, Tag.TAG_COMPOUND) ? t.getCompound(ROOT) : new CompoundTag();
    }
    // --- ammo type / variant on loose ammo ---
    public static AmmoType ammoTypeOf(ItemStack ammo) { return AmmoType.byId(peek(ammo).getString("ammoType")); }
    public static void setAmmoType(ItemStack ammo, AmmoType t) {
        tag(ammo).putString("ammoType", t.id);
        tag(ammo).remove("variant");
    }
    public static String variantIdOf(ItemStack ammo) { return peek(ammo).getString("variant"); }
    public static void setVariant(ItemStack ammo, AmmoVariants.Variant v) {
        tag(ammo).putString("ammoType", v.type().id);
        tag(ammo).putString("variant", v.id());
    }
    /** Resolve the stack's variant; legacy generic-only stacks map to the representative. */
    public static AmmoVariants.Variant variantOf(ItemStack ammo, String ammoId) {
        return AmmoVariants.resolve(ammoId, variantIdOf(ammo), ammoTypeOf(ammo));
    }
    // --- loaded queue ---
    public record Round(String ammoId, AmmoType type, String variantId) {
        public Round(String ammoId, AmmoType type) { this(ammoId, type, ""); }
        public String encode() { return ammoId + "|" + type.id + "|" + (variantId == null ? "" : variantId); }
        public static Round decode(String s) {
            String[] parts = s.split("\\|", -1);
            if (parts.length >= 3) return new Round(parts[0], AmmoType.byId(parts[1]), parts[2]);
            if (parts.length == 2) return new Round(parts[0], AmmoType.byId(parts[1])); // legacy queue
            return new Round(s, AmmoType.FMJ);
        }
        public AmmoVariants.Variant variant() { return AmmoVariants.resolve(ammoId, variantId, type); }
    }
    public static List<Round> queue(ItemStack gun) {
        List<Round> out = new ArrayList<>();
        ListTag list = peek(gun).getList("queue", Tag.TAG_STRING);
        for (int i = 0; i < list.size(); i++) out.add(Round.decode(list.getString(i)));
        return out;
    }
    public static void setQueue(ItemStack gun, List<Round> q) {
        ListTag list = new ListTag();
        for (Round r : q) list.add(StringTag.valueOf(r.encode()));
        tag(gun).put("queue", list);
    }
    /** Pad with FMJ / trim tail so queue length == total loaded rounds. Head is next to fire. */
    public static List<Round> resync(List<Round> q, int total, String ammoId) {
        List<Round> out = new ArrayList<>(q);
        while (out.size() > total) out.remove(out.size() - 1);
        while (out.size() < total) out.add(new Round(ammoId, AmmoType.FMJ, AmmoVariants.representative(ammoId, AmmoType.FMJ).id()));
        return out;
    }
    // --- condition / heat / jam ---
    public static double condition(ItemStack gun) { CompoundTag c = peek(gun); return c.contains("condition") ? c.getDouble("condition") : 100.0; }
    public static void setCondition(ItemStack gun, double v) { tag(gun).putDouble("condition", Math.max(0, Math.min(100, v))); }
    public static double heat(ItemStack gun) { return peek(gun).getDouble("heat"); }
    public static void setHeat(ItemStack gun, double v) { tag(gun).putDouble("heat", Math.max(0, Math.min(100, v))); }
    public static String jam(ItemStack gun) { String j = peek(gun).getString("jam"); return j.isEmpty() ? null : j; }
    public static void setJam(ItemStack gun, String j) { if (j == null) tag(gun).remove("jam"); else tag(gun).putString("jam", j); }
    public static String magFamilyInGun(ItemStack gun) { return peek(gun).getString("magFamily"); }
    public static double magConditionInGun(ItemStack gun) { CompoundTag c = peek(gun); return c.contains("magCondition") ? c.getDouble("magCondition") : 100; }
    public static int magCapacityInGun(ItemStack gun) { return peek(gun).getInt("magCapacity"); }
    // --- magazine item state ---
    public static String magFamily(ItemStack mag) { return peek(mag).getString("family"); }
    public static int magCapacity(ItemStack mag) { int c = peek(mag).getInt("capacity"); return c > 0 ? c : 30; }
    public static String magAmmoId(ItemStack mag) {
        String a = peek(mag).getString("ammoId");
        if (!a.isEmpty()) return a;
        List<Round> q = queue(mag); // loaded mag whose ammoId tag was lost still fits its gun
        return q.isEmpty() ? null : q.get(0).ammoId();
    }
    /** Grenade/rocket calibers never get bullet-head types or jams. */
    public static boolean isExplosiveCaliber(String ammoId) {
        if (ammoId == null) return false;
        String cal = ammoId.toLowerCase(java.util.Locale.ROOT);
        return cal.contains("40mm") || cal.contains("grenade") || cal.contains("rocket");
    }
    public static void initMagazine(ItemStack mag, String family, int capacity) {
        CompoundTag c = tag(mag); c.putString("family", family); c.putInt("capacity", capacity);
        if (!c.contains("condition")) c.putDouble("condition", 100);
    }
}
