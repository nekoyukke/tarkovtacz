package com.nekoyukke.tarkovtacz.gun;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Real-name ammo variants (M855, M856, BP, ...), defined in an editable JSON
 * file: config/tarkovtacz/ammo_variants.json (written with defaults on first
 * run). The server definition is synced to clients on login / reload so
 * tooltips match. Damage is a multiplier on the gun's base damage;
 * penetration uses the Tarkov scale (~10 per armor class).
 */
public final class AmmoVariants {
    private AmmoVariants() {}

    public record Variant(String caliber, String caliberLabel, String id, String name,
                          double penetration, double damage, AmmoType type,
                          boolean tracer, boolean subsonic, double jamMultiplier,
                          int costTier, boolean representative) {
        public String displayName() {
            return (caliberLabel == null || caliberLabel.isEmpty() ? caliber : caliberLabel) + " " + name;
        }
        public String shortName() { return name; }
    }

    private static volatile List<Variant> variants = List.of();
    private static volatile String sourceJson = null;
    private static volatile Path configFile = null;
    // Local (own config) definitions, kept so a server-synced table does not
    // leak into singleplayer after disconnecting from a multiplayer server.
    private static volatile List<Variant> localVariants = null;
    private static volatile String localJson = null;
    private static volatile boolean serverApplied = false;
    /** Sync payload cap: writeUtf limit is 262144 bytes; keep margin. */
    public static final int MAX_JSON_BYTES = 240_000;
    public static final int MAX_VARIANTS = 512;

    // ---------- caliber canonicalization ----------
    /** Normalize a gunpack AmmoId ("tacz:556x45", "pack:5_56x45", "x:9mm") to a table key. */
    public static String canonicalCaliber(String ammoId) {
        if (ammoId == null) return "";
        String path = ammoId;
        int colon = path.lastIndexOf(':');
        if (colon >= 0) path = path.substring(colon + 1);
        String n = path.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return switch (n) {
            case "9mm", "9x19", "9x19mm", "919" -> "9x19";
            case "308", "308win", "762x51", "76251", "762nato" -> "762x51";
            case "12g", "12ga", "12gauge", "12x70" -> "12ga";
            case "338lapua", "338lapuamagnum", "338lm" -> "338";
            case "300blackout", "300aac", "762x35" -> "300blk";
            case "762x54r", "76254r" -> "762x54";
            case "68x51fury", "277fury" -> "68x51";
            case "556", "55645", "223", "223rem" -> "556x45";
            case "545", "54539" -> "545x39";
            case "76239" -> "762x39";
            case "45", "45acp", "1143x23" -> "45acp";
            case "57", "57x28", "57x28mm" -> "57x28";
            case "46", "46x30", "46x30mm" -> "46x30";
            case "50bmg", "127x99" -> "50bmg";
            case "9x39", "939" -> "9x39";
            default -> n;
        };
    }

    // ---------- registry ----------
    public static List<Variant> all() { return variants; }
    public static String sourceJson() { return sourceJson; }
    public static Path configFile() { return configFile; }

    public static List<Variant> variantsFor(String ammoId) {
        String cal = canonicalCaliber(ammoId);
        List<Variant> out = new ArrayList<>();
        for (Variant v : variants) if (v.caliber().equals(cal)) out.add(v);
        return out.isEmpty() ? genericVariants(cal) : out;
    }
    public static boolean hasTable(String ammoId) {
        String cal = canonicalCaliber(ammoId);
        for (Variant v : variants) if (v.caliber().equals(cal)) return true;
        return false;
    }
    /** Resolve a stored variant id; falls back to the representative of the generic type. */
    public static Variant resolve(String ammoId, String variantId, AmmoType type) {
        List<Variant> list = variantsFor(ammoId);
        if (variantId != null && !variantId.isEmpty())
            for (Variant v : list) if (v.id().equalsIgnoreCase(variantId)) return v;
        return representative(ammoId, type);
    }
    /** Representative of a generic type, or null when this caliber has no such type
     *  (conversion must fail then, not silently become another type). */
    public static Variant representativeOrNull(String ammoId, AmmoType type) {
        List<Variant> list = variantsFor(ammoId);
        for (Variant v : list) if (v.type() == type && v.representative()) return v;
        for (Variant v : list) if (v.type() == type) return v;
        return null;
    }
    public static Variant representative(String ammoId, AmmoType type) {
        Variant v = representativeOrNull(ammoId, type);
        if (v != null) return v;
        // Safe fallback for display/resync/legacy migration: FMJ, never an HP/AP head entry.
        v = representativeOrNull(ammoId, AmmoType.FMJ);
        return v != null ? v : variantsFor(ammoId).get(0);
    }
    /** Unknown calibers keep the legacy generic five. */
    public static List<Variant> genericVariants(String caliberKey) {
        String label = caliberKey == null || caliberKey.isEmpty() ? "Ammo" : caliberKey;
        return List.of(
            new Variant(caliberKey, label, "fmj", "FMJ", 25, 1.00, AmmoType.FMJ, false, false, 1.0, 2, true),
            new Variant(caliberKey, label, "ap", "AP", 40, 0.92, AmmoType.AP, false, false, 1.1, 3, true),
            new Variant(caliberKey, label, "hp", "HP", 12, 1.40, AmmoType.HP, false, false, 1.3, 1, true),
            new Variant(caliberKey, label, "tracer", "Tracer", 25, 1.00, AmmoType.TRACER, true, false, 1.0, 2, true),
            new Variant(caliberKey, label, "subsonic", "Subsonic", 20, 0.85, AmmoType.SUBSONIC, false, true, 0.6, 2, true));
    }

    // ---------- ballistics ----------
    /**
     * Fraction of damage that gets through armor. armorRating is on the same
     * scale as penetration (Tarkov: class N armor ~= N*10). At penetration ==
     * armorRating about half gets through; well above, nearly all; well below,
     * only minFactor. No armor -> full damage.
     */
    public static double penFactor(double penetration, double armorRating, double steepness, double minFactor) {
        if (armorRating <= 0) return 1.0;
        double k = Math.max(0.5, steepness);
        double min = Math.max(0, Math.min(1, minFactor));
        double logistic = 1.0 / (1.0 + Math.exp(-(penetration - armorRating) / k));
        return min + (1 - min) * logistic;
    }
    /** Production count for a cost tier relative to the caliber's base recipe count. */
    public static int productionCount(int baseCount, int costTier) {
        double f = switch (Math.max(1, Math.min(5, costTier))) {
            case 1 -> 1.0; case 2 -> 0.8; case 3 -> 0.6; case 4 -> 0.45; default -> 0.3;
        };
        return Math.max(1, (int) Math.round(baseCount * f));
    }

    // ---------- loading ----------
    public static String defaultJson() {
        try (InputStream in = AmmoVariants.class.getResourceAsStream("/assets/tarkovtacz/ammo_variants_default.json")) {
            if (in != null) return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {}
        return "{\"version\":1,\"variants\":[]}";
    }
    /** Parse + validate. Throws IllegalArgumentException with a readable message on bad input. */
    public static List<Variant> parse(String json) {
        JsonElement root;
        try { root = JsonParser.parseString(json); }
        catch (Exception e) { throw new IllegalArgumentException("invalid JSON: " + e.getMessage()); }
        if (!root.isJsonObject() || !root.getAsJsonObject().has("variants")
                || !root.getAsJsonObject().get("variants").isJsonArray())
            throw new IllegalArgumentException("expected an object with a \"variants\" array");
        if (root.getAsJsonObject().getAsJsonArray("variants").size() > MAX_VARIANTS)
            throw new IllegalArgumentException("too many variants (max " + MAX_VARIANTS + ")");
        List<Variant> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JsonElement el : root.getAsJsonObject().getAsJsonArray("variants")) {
            if (!el.isJsonObject()) throw new IllegalArgumentException("variant entry is not an object: " + el);
            JsonObject o = el.getAsJsonObject();
            String caliber = canonicalCaliber(str(o, "caliber", ""));
            String id = str(o, "id", "").trim().toLowerCase(Locale.ROOT);
            if (caliber.isEmpty() || id.isEmpty())
                throw new IllegalArgumentException("variant missing caliber/id: " + o);
            if (id.length() > 64 || caliber.length() > 64
                    || str(o, "name", "").length() > 128 || str(o, "caliberLabel", "").length() > 128)
                throw new IllegalArgumentException("variant id/name too long: " + caliber + "/" + id);
            if (!seen.add(caliber + "/" + id))
                throw new IllegalArgumentException("duplicate variant " + caliber + "/" + id);
            AmmoType type = AmmoType.byId(str(o, "type", "fmj"));
            out.add(new Variant(caliber, str(o, "caliberLabel", caliber), id,
                str(o, "name", id.toUpperCase(Locale.ROOT)),
                clamp(num(o, "penetration", 25), 0, 200),
                clamp(num(o, "damage", 1.0), 0, 10),
                type,
                bool(o, "tracer", type == AmmoType.TRACER),
                bool(o, "subsonic", type == AmmoType.SUBSONIC),
                clamp(num(o, "jamMultiplier", 1.0), 0, 10),
                (int) clamp(num(o, "costTier", 2), 1, 5),
                bool(o, "representative", false)));
        }
        if (out.isEmpty()) throw new IllegalArgumentException("variants array is empty");
        return List.copyOf(out);
    }
    private static String str(JsonObject o, String k, String dflt) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : dflt;
    }
    private static double num(JsonObject o, String k, double dflt) {
        try { return o.has(k) ? o.get(k).getAsDouble() : dflt; } catch (Exception e) { return dflt; }
    }
    private static boolean bool(JsonObject o, String k, boolean dflt) {
        try { return o.has(k) ? o.get(k).getAsBoolean() : dflt; } catch (Exception e) { return dflt; }
    }
    private static double clamp(double v, double lo, double hi) {
        return Double.isNaN(v) || Double.isInfinite(v) ? lo : Math.max(lo, Math.min(hi, v));
    }

    /** Replace the registry from JSON text. On error the old registry is kept. Returns error or null. */
    public static synchronized String replaceFromJson(String json) {
        if (json != null && json.getBytes(StandardCharsets.UTF_8).length > MAX_JSON_BYTES)
            return "ammo_variants.json too large to sync (max " + MAX_JSON_BYTES + " bytes); old definitions kept";
        try {
            List<Variant> parsed = parse(json);
            variants = parsed;
            sourceJson = json;
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }
    /** Load (writing defaults first if absent) from the config file. Returns error or null. */
    public static synchronized String loadFromFile(Path file) {
        configFile = file;
        try {
            if (!Files.exists(file)) {
                Files.createDirectories(file.getParent());
                Files.writeString(file, defaultJson());
            }
            String err = replaceFromJson(Files.readString(file));
            if (err == null) { localVariants = variants; localJson = sourceJson; serverApplied = false; }
            return err;
        } catch (IOException e) {
            return "cannot read " + file + ": " + e.getMessage();
        }
    }
    /** Apply a server-synced table on the client, remembering the local one. */
    public static synchronized String applyServerJson(String json) {
        if (!serverApplied) { localVariants = variants; localJson = sourceJson; }
        String err = replaceFromJson(json);
        if (err == null) serverApplied = true;
        return err;
    }
    /** Restore local definitions after disconnecting from a server. */
    public static synchronized void restoreLocal() {
        if (!serverApplied) return;
        serverApplied = false;
        if (localVariants != null && !localVariants.isEmpty()) {
            variants = localVariants; sourceJson = localJson;
        } else if (configFile != null) {
            loadFromFile(configFile);
        }
    }
    /** Ensure a registry exists even if the config file was broken at first load. */
    public static synchronized void ensureLoaded(Path file) {
        String err = loadFromFile(file);
        if (err != null && variants.isEmpty()) replaceFromJson(defaultJson());
    }
}
