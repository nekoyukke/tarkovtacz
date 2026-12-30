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
    /** Hard cap on loaded-round queue length: corrupt/huge NBT must not hang or OOM. */
    public static final int MAX_QUEUE = 1000;
    public static int clampTotal(int total) { return Math.max(0, Math.min(MAX_QUEUE, total)); }
    /** Merge amount that can never go negative (over-max target stack = no merge, no duplication). */
    public static int mergeAmount(int carried, int target, int maxStack) {
        return Math.max(0, Math.min(carried, maxStack - target));
    }
    static double sanitize(double v, double lo, double hi, double fallback) {
        return Double.isNaN(v) || Double.isInfinite(v) ? fallback : Math.max(lo, Math.min(hi, v));
    }
    private GunState() {}
    public static CompoundTag tag(ItemStack s) { return s.getOrCreateTagElement(ROOT); }
    public static CompoundTag peek(ItemStack s) {
        CompoundTag t = s.getTag();
        return t != null && t.contains(ROOT, Tag.TAG_COMPOUND) ? t.getCompound(ROOT) : new CompoundTag();
    }
    // --- ammo type on loose ammo ---
    public static AmmoType ammoTypeOf(ItemStack ammo) { return AmmoType.byId(peek(ammo).getString("ammoType")); }
    public static void setAmmoType(ItemStack ammo, AmmoType t) {
        tag(ammo).putString("ammoType", t.id);
        tag(ammo).remove("ammoTypeId");
        tag(ammo).remove("variant"); // legacy key
    }
    /** Stored ammo type id; falls back to the legacy "variant" key (pre-1.2 saves). */
    public static String ammoTypeIdOf(ItemStack ammo) {
        String id = peek(ammo).getString("ammoTypeId");
        return id.isEmpty() ? peek(ammo).getString("variant") : id;
    }
    public static void setAmmoDef(ItemStack ammo, AmmoTypes.AmmoDef v) {
        tag(ammo).putString("ammoType", v.type().id);
        tag(ammo).putString("ammoTypeId", v.id());
        tag(ammo).remove("variant"); // migrated on touch
    }
    /** Resolve the stack's ammo type; legacy generic-only stacks map to the representative. */
    public static AmmoTypes.AmmoDef ammoDefOf(ItemStack ammo, String ammoId) {
        return AmmoTypes.resolve(ammoId, ammoTypeIdOf(ammo), ammoTypeOf(ammo));
    }
    // --- loaded queue ---
    public record Round(String ammoId, AmmoType type, String ammoTypeId) {
        public Round(String ammoId, AmmoType type) { this(ammoId, type, ""); }
        public String encode() { return ammoId + "|" + type.id + "|" + (ammoTypeId == null ? "" : ammoTypeId); }
        public static Round decode(String s) {
            String[] parts = s.split("\\|", -1);
            if (parts.length >= 3) return new Round(parts[0], AmmoType.byId(parts[1]), parts[2]);
            if (parts.length == 2) return new Round(parts[0], AmmoType.byId(parts[1])); // legacy queue
            return new Round(s, AmmoType.FMJ);
        }
        public AmmoTypes.AmmoDef def() { return AmmoTypes.resolve(ammoId, ammoTypeId, type); }
    }
    public static List<Round> queue(ItemStack gun) {
        List<Round> out = new ArrayList<>();
        ListTag list = peek(gun).getList("queue", Tag.TAG_STRING);
        for (int i = 0; i < Math.min(list.size(), MAX_QUEUE); i++) out.add(Round.decode(list.getString(i)));
        return out;
    }
    /** Loaded-round count without decoding the queue (renderer path). */
    public static int queueSize(ItemStack gun) {
        return Math.min(peek(gun).getList("queue", Tag.TAG_STRING).size(), MAX_QUEUE);
    }
    /** Decode only the head round (HUD path: no full queue decode per frame). */
    public static Round headRound(ItemStack gun) {
        ListTag list = peek(gun).getList("queue", Tag.TAG_STRING);
        return list.isEmpty() ? null : Round.decode(list.getString(0));
    }
    public static void setQueue(ItemStack gun, List<Round> q) {
        ListTag list = new ListTag();
        for (int i = 0; i < Math.min(q.size(), MAX_QUEUE); i++) list.add(StringTag.valueOf(q.get(i).encode()));
        tag(gun).put("queue", list);
    }
    /** Pad with FMJ / trim tail so queue length == total loaded rounds. Head is next to fire. */
    public static List<Round> resync(List<Round> q, int total, String ammoId) {
        total = clampTotal(total);
        List<Round> out = new ArrayList<>(q.subList(0, Math.min(q.size(), MAX_QUEUE)));
        while (out.size() > total) out.remove(out.size() - 1);
        if (out.size() < total) {
            // pad with the ammoId's own named type when it has one
            // (eft:556x45_warmage pads Warmageddon, not the FMJ representative)
            AmmoTypes.AmmoDef pad = AmmoTypes.resolve(ammoId, null, AmmoType.FMJ);
            while (out.size() < total) out.add(new Round(ammoId, pad.type(), pad.id()));
        }
        return out;
    }
    // --- condition / heat / jam ---
    public static double condition(ItemStack gun) { CompoundTag c = peek(gun); return c.contains("condition") ? sanitize(c.getDouble("condition"), 0, 100, 100.0) : 100.0; }
    public static void setCondition(ItemStack gun, double v) { tag(gun).putDouble("condition", sanitize(v, 0, 100, 100.0)); }
    public static double heat(ItemStack gun) { return sanitize(peek(gun).getDouble("heat"), 0, 100, 0); }
    public static void setHeat(ItemStack gun, double v) { tag(gun).putDouble("heat", sanitize(v, 0, 100, 0)); }
    public static String jam(ItemStack gun) { String j = peek(gun).getString("jam"); return j.isEmpty() ? null : j; }
    public static void setJam(ItemStack gun, String j) { if (j == null) tag(gun).remove("jam"); else tag(gun).putString("jam", j); }
    public static String magFamilyInGun(ItemStack gun) { return peek(gun).getString("magFamily"); }
    public static double magConditionInGun(ItemStack gun) { CompoundTag c = peek(gun); return c.contains("magCondition") ? sanitize(c.getDouble("magCondition"), 0, 100, 100) : 100; }
    public static int magCapacityInGun(ItemStack gun) { return Math.max(0, Math.min(MAX_QUEUE, peek(gun).getInt("magCapacity"))); }
    // --- magazine item state ---
    public static String magFamily(ItemStack mag) { return peek(mag).getString("family"); }
    public static int magCapacity(ItemStack mag) { int c = peek(mag).getInt("capacity"); return c > 0 ? Math.min(c, MAX_QUEUE) : 30; }
    public static String magAmmoId(ItemStack mag) {
        String a = peek(mag).getString("ammoId");
        if (!a.isEmpty()) return a;
        List<Round> q = queue(mag); // loaded mag whose ammoId tag was lost still fits its gun
        return q.isEmpty() ? null : q.get(0).ammoId();
    }
    /** Grenade/rocket calibers never get bullet-head types or jams. */
    public static boolean isExplosiveCaliber(String ammoId) {
        if (ammoId == null) return false;
        if (AmmoTypes.canonicalCaliber(ammoId).equals("40x46")) return true;
        String cal = ammoId.toLowerCase(java.util.Locale.ROOT);
        return cal.contains("40mm") || cal.contains("grenade") || cal.contains("rocket")
            || cal.contains("40x46") || cal.contains("eft_m382") || cal.contains("eft_m406")
            || cal.contains("eft_m433") || cal.contains("eft_m576")
            || cal.contains("mortar") || cal.contains("_rpg") || cal.contains("rpg_");
    }
    public static void initMagazine(ItemStack mag, String family, int capacity) {
        CompoundTag c = tag(mag); c.putString("family", family); c.putInt("capacity", Math.max(1, Math.min(MAX_QUEUE, capacity)));
        if (!c.contains("condition")) c.putDouble("condition", 100);
    }
}
