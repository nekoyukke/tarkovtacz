package com.nekoyukke.tarkovtacz.gun;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Ammo types defined directly under each caliber (no variant layer):
 * config/tarkovtacz/ammo_types.json, written with defaults on first run.
 * The old ammo_variants.json format is read and migrated automatically.
 * Each caliber also carries a baseCost (the TaCZ existing ammo recipe
 * values); production cost scales that base by the type's cost tier.
 * The server definition is synced to clients on login / reload so
 * tooltips match. Damage is a multiplier on the gun's base damage;
 * penetration uses the Tarkov scale (~10 per armor class);
 * velocity is muzzle velocity in m/s and drives distance falloff.
 */
public final class AmmoTypes {
    private AmmoTypes() {}

    public record AmmoDef(String caliber, String caliberLabel, String id, String name,
                          double penetration, double damage, AmmoType type,
                          boolean tracer, boolean subsonic, double jamMultiplier,
                          int costTier, boolean representative,
                          double velocity, int glowColor, double glowIntensity,
                          int glowEvery, boolean hitGlow) {
        public String displayName() {
            return (caliberLabel == null || caliberLabel.isEmpty() ? caliber : caliberLabel) + " " + name;
        }
        public String shortName() { return name; }
        /** Glow color as "#RRGGBB". */
        public String glowColorHex() { return String.format("#%06X", glowColor & 0xFFFFFF); }
        public float glowR() { return ((glowColor >> 16) & 0xFF) / 255f; }
        public float glowG() { return ((glowColor >> 8) & 0xFF) / 255f; }
        public float glowB() { return (glowColor & 0xFF) / 255f; }
    }

    /** One material line of a production cost: an item id or an item tag. */
    public record Material(String id, boolean tag, int count) {}
    /** Caliber base production cost (TaCZ existing ammo recipe values). */
    public record BaseCost(int count, List<Material> materials) {}
    /** Scaled production cost for one ammo type. */
    public record Cost(int count, List<Material> materials) {}

    private record Table(List<AmmoDef> defs, Map<String, BaseCost> baseCosts,
                         Map<String, String> labels, Set<String> disabled) {}

    private static volatile Table table = new Table(List.of(), Map.of(), Map.of(), Set.of());
    private static volatile String sourceJson = null;
    private static volatile Path configFile = null;
    // Local (own config) definitions, kept so a server-synced table does not
    // leak into singleplayer after disconnecting from a multiplayer server.
    private static volatile Table localTable = null;
    private static volatile String localJson = null;
    private static volatile boolean serverApplied = false;
    /** Sync payload cap: writeUtf limit is 262144 bytes; keep margin. */
    public static final int MAX_JSON_BYTES = 240_000;
    public static final int MAX_TYPES = 512;
    /** Fallback base cost for calibers with no table entry / no existing recipe. */
    public static final BaseCost DEFAULT_BASE_COST = new BaseCost(30, List.of(
        new Material("forge:ingots/copper", true, 10),
        new Material("forge:gunpowder", true, 2)));

    // ---------- caliber canonicalization / named-ammo parsing ----------
    /**
     * A parsed AmmoId. Gunpacks like Tacz from Tarkov give every named type
     * its own AmmoId (eft:556x45_m855); caliber-only packs use one AmmoId per
     * caliber (tacz:556x45). parseAmmoId splits both forms into the table
     * caliber key plus the named type id (null for caliber-only ids), so the
     * same definitions drive both. prefix is the raw caliber token of the id
     * ("556x45", "12g", "366_tkm"), used to build sibling named ids.
     */
    public record ParsedAmmo(String caliber, String typeId, String prefix) {
        public boolean named() { return typeId != null && !typeId.isEmpty(); }
    }
    // caliber token (as written in AmmoIds) -> table caliber key, longest first
    private static final String[][] CALIBER_TOKENS = {
        {"762x54r", "762x54"}, {"127x55", "127x55"}, {"127x54", "127x55"},
        {"127x99", "50bmg"}, {"556x45", "556x45"}, {"545x39", "545x39"},
        {"762x39", "762x39"}, {"762x51", "762x51"}, {"762x25", "762x25"},
        {"300blk", "300blk"}, {"366_tkm", "366tkm"}, {"45acp", "45acp"},
        {"57x28", "57x28"}, {"46x30", "46x30"}, {"58x42", "58x42"},
        {"68x51", "68x51"}, {"50bmg", "50bmg"}, {"50ae", "50ae"},
        {"40x46", "40x46"}, {"9x19", "9x19"}, {"9x21", "9x21"}, {"9x39", "9x39"},
        {"12g", "12ga"}, {"12ga", "12ga"}, {"2070", "20ga"}, {"20ga", "20ga"},
        {"366", "366tkm"}, {"22lr", "22lr"},
    };
    // gunpack type token -> definition id (only where they differ)
    private static final Map<String, String> TYPE_ALIASES = Map.ofEntries(
        Map.entry("warmage", "warmageddon"), Map.entry("t45m", "t45m1"),
        Map.entry("un", "ultra_nosler"), Map.entry("qm", "quakemaker"),
        Map.entry("asx", "action_sx"), Map.entry("fmjsx", "fmj"),
        Map.entry("apsx", "ap_sx"), Map.entry("jhp", "hp"));
    public static ParsedAmmo parseAmmoId(String ammoId) {
        if (ammoId == null) return new ParsedAmmo("", null, "");
        String path = ammoId;
        int colon = path.lastIndexOf(':');
        if (colon >= 0) path = path.substring(colon + 1);
        path = path.toLowerCase(Locale.ROOT);
        // grenade-launcher rounds in the Tarkov gunpack carry no caliber token
        if (path.equals("eft_m382") || path.equals("eft_m406")
                || path.equals("eft_m433") || path.equals("eft_m576"))
            return new ParsedAmmo("40x46", path.substring(4), "40x46");
        for (String[] tok : CALIBER_TOKENS) {
            if (path.equals(tok[0])) return new ParsedAmmo(tok[1], null, tok[0]);
            if (path.startsWith(tok[0] + "_")) {
                String type = path.substring(tok[0].length() + 1);
                if (tok[1].equals("12ga") && type.equals("7")) type = "buckshot";
                return new ParsedAmmo(tok[1], TYPE_ALIASES.getOrDefault(type, type), tok[0]);
            }
        }
        return new ParsedAmmo(canonicalCaliberKey(path), null, path);
    }
    /** Normalize a gunpack AmmoId ("tacz:556x45", "eft:556x45_m855", "pack:5_56x45", "x:9mm") to a table caliber key. */
    public static String canonicalCaliber(String ammoId) {
        return parseAmmoId(ammoId).caliber();
    }
    private static String canonicalCaliberKey(String path) {
        String n = path.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        return switch (n) {
            case "9mm", "9x19", "9x19mm", "919" -> "9x19";
            case "308", "308win", "762x51", "76251", "762nato" -> "762x51";
            case "12g", "12ga", "12gauge", "12x70" -> "12ga";
            case "2070", "20ga", "20gauge", "20x70" -> "20ga";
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
            case "366tkm" -> "366tkm";
            default -> n;
        };
    }
    /** Sibling named AmmoId for another type of the same caliber, or null when
     *  the source id is caliber-only. Existence must be checked by the caller. */
    public static String siblingAmmoId(String ammoId, String defId) {
        ParsedAmmo parsed = parseAmmoId(ammoId);
        if (!parsed.named() || defId == null || defId.isEmpty()) return null;
        String ns = ammoId.contains(":") ? ammoId.substring(0, ammoId.lastIndexOf(':')) : "tacz";
        // reverse the type aliases so the sibling uses the gunpack's token
        String token = defId.toLowerCase(Locale.ROOT);
        token = switch (parsed.caliber() + "/" + token) {
            case "556x45/warmageddon" -> "warmage";
            case "762x39/t45m1" -> "t45m";
            case "762x51/ultra_nosler" -> "un";
            case "9x19/quakemaker" -> "qm";
            case "46x30/action_sx" -> "asx";
            case "46x30/fmj" -> "fmjsx";
            case "46x30/ap_sx" -> "apsx";
            case "50ae/hp" -> "jhp";
            default -> token;
        };
        if (parsed.caliber().equals("12ga") && token.equals("buckshot")) token = "7";
        return ns + ":" + parsed.prefix() + "_" + token;
    }

    // ---------- registry ----------
    public static List<AmmoDef> all() { return table.defs(); }
    public static String sourceJson() { return sourceJson; }
    public static Path configFile() { return configFile; }

    /** Caliber explicitly disabled in config ("types": []): no ammo
     *  types at all for it, and the generic five do NOT revive (v1.7.0).
     *  Damage adjustment is skipped for such calibers (Events.onHurt),
     *  conversion/give commands fail, and resolve() returns a neutral
     *  placeholder so display/queue code never crashes. Unknown
     *  calibers (no table entry at all) still get the generic five. */
    public static boolean isDisabled(String ammoId) {
        return table.disabled().contains(canonicalCaliber(ammoId));
    }
    public static Set<String> disabledCalibers() { return table.disabled(); }
    /** Neutral placeholder for a disabled caliber: no type identity,
     *  damage 1.0, no glow, jam multiplier 1. Never listed anywhere. */
    public static AmmoDef neutralDef(String ammoId) {
        String cal = canonicalCaliber(ammoId);
        String label = table.labels().getOrDefault(cal, cal);
        return new AmmoDef(cal, label, "", label, 0, 1.0, AmmoType.FMJ,
            false, false, 1.0, 2, false, 800, defaultGlowColor(cal), 0, 0, false);
    }
    public static List<AmmoDef> typesFor(String ammoId) {
        String cal = canonicalCaliber(ammoId);
        if (table.disabled().contains(cal)) return List.of();
        List<AmmoDef> out = new ArrayList<>();
        for (AmmoDef v : table.defs()) if (v.caliber().equals(cal)) out.add(v);
        return out.isEmpty() ? genericTypes(cal) : out;
    }
    public static boolean hasTable(String ammoId) {
        String cal = canonicalCaliber(ammoId);
        if (table.disabled().contains(cal)) return true; // entry exists, disabled
        for (AmmoDef v : table.defs()) if (v.caliber().equals(cal)) return true;
        return false;
    }
    /** Base production cost for a caliber (config override or default fallback). */
    public static BaseCost baseCostFor(String ammoId) {
        BaseCost b = table.baseCosts().get(canonicalCaliber(ammoId));
        return b != null ? b : DEFAULT_BASE_COST;
    }
    /** Resolve a stored ammo type id; falls back to the representative of the generic type. */
    public static AmmoDef resolve(String ammoId, String typeId, AmmoType type) {
        List<AmmoDef> list = typesFor(ammoId);
        // Named ammo (eft:556x45_m855): the AmmoId itself is the type.
        // A stale stored ammoTypeId must not upgrade it (pack/unload
        // transmutation), so the parsed type wins when present.
        String parsed = parseAmmoId(ammoId).typeId();
        String wanted = parsed != null ? parsed
            : (typeId != null && !typeId.isEmpty()) ? typeId : null;
        if (wanted != null && !wanted.isEmpty())
            for (AmmoDef v : list) if (v.id().equalsIgnoreCase(wanted)) return v;
        if (list.isEmpty()) return neutralDef(ammoId); // disabled caliber
        return representative(ammoId, type);
    }
    /** Representative of a generic type, or null when this caliber has no such type
     *  (conversion must fail then, not silently become another type). */
    public static AmmoDef representativeOrNull(String ammoId, AmmoType type) {
        List<AmmoDef> list = typesFor(ammoId);
        for (AmmoDef v : list) if (v.type() == type && v.representative()) return v;
        for (AmmoDef v : list) if (v.type() == type) return v;
        return null;
    }
    public static AmmoDef representative(String ammoId, AmmoType type) {
        AmmoDef v = representativeOrNull(ammoId, type);
        if (v != null) return v;
        // Safe fallback for display/resync/legacy migration: FMJ, never an HP/AP head entry.
        v = representativeOrNull(ammoId, AmmoType.FMJ);
        if (v != null) return v;
        List<AmmoDef> list = typesFor(ammoId);
        return list.isEmpty() ? neutralDef(ammoId) : list.get(0);
    }
    /** Default tracer glow color by caliber origin: Russian/Chinese green, shotgun orange, else red. */
    public static int defaultGlowColor(String caliberKey) {
        return switch (caliberKey == null ? "" : caliberKey) {
            case "545x39", "762x39", "762x54", "9x39", "762x25", "58x42", "127x55", "366tkm", "9x21" -> 0x3DFF57;
            case "12ga", "20ga" -> 0xFF9500;
            default -> 0xFF3B30;
        };
    }
    /** Unknown calibers keep the legacy generic five. */
    public static List<AmmoDef> genericTypes(String caliberKey) {
        String label = caliberKey == null || caliberKey.isEmpty() ? "Ammo" : caliberKey;
        int glow = defaultGlowColor(caliberKey);
        return List.of(
            new AmmoDef(caliberKey, label, "fmj", "FMJ", 25, 1.00, AmmoType.FMJ, false, false, 1.0, 2, true, 800, glow, 0, 0, false),
            new AmmoDef(caliberKey, label, "ap", "AP", 40, 0.92, AmmoType.AP, false, false, 1.1, 3, true, 850, glow, 0, 0, false),
            new AmmoDef(caliberKey, label, "hp", "HP", 12, 1.40, AmmoType.HP, false, false, 1.3, 1, true, 750, glow, 0, 0, false),
            new AmmoDef(caliberKey, label, "tracer", "Tracer", 25, 1.00, AmmoType.TRACER, true, false, 1.0, 2, true, 800, glow, 1.0, 1, true),
            new AmmoDef(caliberKey, label, "subsonic", "Subsonic", 20, 0.85, AmmoType.SUBSONIC, false, true, 0.6, 2, true, 300, glow, 0, 0, false));
    }

    // ---------- ballistics / cost ----------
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
    /**
     * Distance falloff from muzzle velocity: faster rounds keep damage
     * farther. strength 0 disables. Approximation layered on TaCZ's own
     * falloff (its bullet speed is not changed).
     */
    public static double velocityFactor(double distance, double velocity, double strength) {
        if (strength <= 0 || distance <= 0) return 1.0;
        double range = Math.max(50.0, clamp(velocity, 50, 2000) * 0.45);
        return 1.0 / (1.0 + strength * distance / range * 0.35);
    }
    /**
     * Damage multiplier for one hit. Named ammo (eft:556x45_m995): the
     * gunpack bullet data already carries per-type damage/speed/distance
     * adjust, so only the penetration curve is layered on (no double count).
     * Caliber-only ammo with our NBT type: full formula.
     */
    public static double damageMultiplier(boolean named, AmmoDef def, double globalMul,
                                          double penFactor, double distance, double velocityStrength) {
        if (named) return globalMul * penFactor;
        return def.damage() * globalMul * penFactor
            * velocityFactor(distance, def.velocity(), velocityStrength);
    }
    /** Production count for a cost tier relative to the caliber's base recipe count. */
    public static int productionCount(int baseCount, int costTier) {
        double f = switch (Math.max(1, Math.min(5, costTier))) {
            case 1 -> 1.0; case 2 -> 0.8; case 3 -> 0.6; case 4 -> 0.45; default -> 0.3;
        };
        return Math.max(1, (int) Math.round(baseCount * f));
    }
    /**
     * Production cost of one batch: the caliber's base cost (existing TaCZ
     * ammo recipe values) scaled by cost tier. Higher tiers produce fewer
     * rounds and add penetrator materials. Mirrored by
     * tools/generate_ammo_recipes.py for the bundled workbench recipes.
     */
    public static Cost costFor(BaseCost base, int costTier) {
        int t = Math.max(1, Math.min(5, costTier));
        List<Material> mats = new ArrayList<>(base.materials());
        if (t >= 3) mats.add(new Material("forge:nuggets/iron", true, t * 2));
        if (t >= 4) mats.add(new Material("forge:ingots/iron", true, t - 2));
        if (t >= 5) mats.add(new Material("forge:gems/lapis", true, 2));
        return new Cost(productionCount(base.count(), t), List.copyOf(mats));
    }
    public static Cost costFor(AmmoDef def) {
        return costFor(baseCostFor(def.caliber()), def.costTier());
    }
    // ---------- glow color parsing ----------
    /**
     * Parse a glow color: "#FF3B30" / "FF3B30" hex string, or [r,g,b] array
     * (0-255). Anything invalid falls back to the default color; never throws.
     */
    public static int parseGlowColor(JsonElement el, int fallback) {
        try {
            if (el == null) return fallback;
            if (el.isJsonArray()) {
                JsonArray a = el.getAsJsonArray();
                if (a.size() != 3) return fallback;
                int r = clamp255(a.get(0).getAsDouble());
                int g = clamp255(a.get(1).getAsDouble());
                int b = clamp255(a.get(2).getAsDouble());
                return (r << 16) | (g << 8) | b;
            }
            if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                String s = el.getAsString().trim();
                if (s.startsWith("#")) s = s.substring(1);
                if (s.length() == 6) return Integer.parseInt(s, 16) & 0xFFFFFF;
                if (s.length() == 3) { // #RGB shorthand
                    int r = Integer.parseInt(s.substring(0, 1), 16) * 17;
                    int g = Integer.parseInt(s.substring(1, 2), 16) * 17;
                    int b = Integer.parseInt(s.substring(2, 3), 16) * 17;
                    return (r << 16) | (g << 8) | b;
                }
            }
        } catch (Exception ignored) {}
        return fallback;
    }
    private static int clamp255(double v) {
        return Double.isNaN(v) || Double.isInfinite(v) ? 0 : (int) Math.max(0, Math.min(255, Math.round(v)));
    }

    // ---------- loading ----------
    public static String defaultJson() {
        try (InputStream in = AmmoTypes.class.getResourceAsStream("/assets/tarkovtacz/ammo_types_default.json")) {
            if (in != null) return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {}
        return "{\"version\":2,\"calibers\":{}}";
    }
    /** Parse + validate. Accepts the new calibers format and the legacy
     *  ammo_variants.json "variants" array (migrated in memory).
     *  Throws IllegalArgumentException with a readable message on bad input. */
    static Table parseTable(String json) {
        JsonElement root;
        try { root = JsonParser.parseString(json); }
        catch (Exception e) { throw new IllegalArgumentException("invalid JSON: " + e.getMessage()); }
        if (!root.isJsonObject()) throw new IllegalArgumentException("expected a JSON object");
        JsonObject obj = root.getAsJsonObject();
        if (obj.has("calibers") && obj.get("calibers").isJsonObject()) return parseCalibers(obj.getAsJsonObject("calibers"));
        if (obj.has("variants") && obj.get("variants").isJsonArray()) return parseLegacy(obj.getAsJsonArray("variants"));
        throw new IllegalArgumentException("expected an object with a \"calibers\" object (or legacy \"variants\" array)");
    }
    public static List<AmmoDef> parse(String json) { return parseTable(json).defs(); }

    private static Table parseCalibers(JsonObject calibers) {
        List<AmmoDef> out = new ArrayList<>();
        Map<String, BaseCost> baseCosts = new LinkedHashMap<>();
        Map<String, String> labels = new LinkedHashMap<>();
        Set<String> disabled = new HashSet<>();
        Set<String> seen = new HashSet<>();
        for (Map.Entry<String, JsonElement> en : calibers.entrySet()) {
            String caliber = canonicalCaliber(en.getKey());
            if (caliber.isEmpty() || !en.getValue().isJsonObject())
                throw new IllegalArgumentException("bad caliber entry: " + en.getKey());
            JsonObject c = en.getValue().getAsJsonObject();
            String label = str(c, "label", caliber);
            labels.put(caliber, label);
            if (c.has("baseCost") && c.get("baseCost").isJsonObject())
                baseCosts.put(caliber, parseBaseCost(c.getAsJsonObject("baseCost")));
            if (!c.has("types") || !c.get("types").isJsonArray())
                throw new IllegalArgumentException("caliber " + caliber + " missing \"types\" array");
            // "types": [] disables the caliber outright (v1.7.0): the
            // generic five must not revive for it.
            if (c.getAsJsonArray("types").isEmpty()) disabled.add(caliber);
            for (JsonElement el : c.getAsJsonArray("types")) {
                if (!el.isJsonObject()) throw new IllegalArgumentException("type entry is not an object: " + el);
                out.add(parseDef(caliber, label, el.getAsJsonObject(), seen));
                if (out.size() > MAX_TYPES)
                    throw new IllegalArgumentException("too many ammo types (max " + MAX_TYPES + ")");
            }
        }
        if (out.isEmpty() && disabled.isEmpty())
            throw new IllegalArgumentException("no ammo types defined");
        // A caliber cannot be both defined and disabled (duplicate keys
        // canonicalizing to the same caliber): definitions win.
        for (AmmoDef d : out) disabled.remove(d.caliber());
        return new Table(List.copyOf(out), Map.copyOf(baseCosts), Map.copyOf(labels),
            Set.copyOf(disabled));
    }
    private static Table parseLegacy(JsonArray variants) {
        if (variants.size() > MAX_TYPES)
            throw new IllegalArgumentException("too many ammo types (max " + MAX_TYPES + ")");
        List<AmmoDef> out = new ArrayList<>();
        Map<String, String> labels = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        for (JsonElement el : variants) {
            if (!el.isJsonObject()) throw new IllegalArgumentException("variant entry is not an object: " + el);
            JsonObject o = el.getAsJsonObject();
            String caliber = canonicalCaliber(str(o, "caliber", ""));
            String label = str(o, "caliberLabel", caliber);
            labels.putIfAbsent(caliber, label);
            out.add(parseDef(caliber, label, o, seen));
        }
        if (out.isEmpty()) throw new IllegalArgumentException("variants array is empty");
        return new Table(List.copyOf(out), Map.of(), Map.copyOf(labels), Set.of());
    }
    private static AmmoDef parseDef(String caliber, String label, JsonObject o, Set<String> seen) {
        String id = str(o, "id", "").trim().toLowerCase(Locale.ROOT);
        if (caliber.isEmpty() || id.isEmpty())
            throw new IllegalArgumentException("ammo type missing caliber/id: " + o);
        if (!id.matches("[a-z0-9_.-]+") || !caliber.matches("[a-z0-9_.-]+"))
            throw new IllegalArgumentException("ammo type id/caliber has illegal characters: " + caliber + "/" + id);
        if (id.length() > 64 || caliber.length() > 64
                || str(o, "name", "").length() > 128 || label.length() > 128)
            throw new IllegalArgumentException("ammo type id/name too long: " + caliber + "/" + id);
        if (!seen.add(caliber + "/" + id))
            throw new IllegalArgumentException("duplicate ammo type " + caliber + "/" + id);
        AmmoType type = AmmoType.byId(str(o, "type", "fmj"));
        boolean tracer = bool(o, "tracer", type == AmmoType.TRACER);
        boolean subsonic = bool(o, "subsonic", type == AmmoType.SUBSONIC);
        return new AmmoDef(caliber, label, id,
            str(o, "name", id.toUpperCase(Locale.ROOT)),
            clamp(num(o, "penetration", 25), 0, 200),
            clamp(num(o, "damage", 1.0), 0, 10),
            type, tracer, subsonic,
            clamp(num(o, "jamMultiplier", 1.0), 0, 10),
            (int) clamp(num(o, "costTier", 2), 1, 5),
            bool(o, "representative", false),
            clamp(num(o, "velocity", subsonic ? 300 : 800), 50, 2000),
            parseGlowColor(o.get("glowColor"), defaultGlowColor(caliber)),
            clamp(num(o, "glowIntensity", tracer ? 1.0 : 0.0), 0, 2),
            (int) clamp(num(o, "glowEvery", tracer ? 1 : 0), 0, 100),
            bool(o, "hitGlow", tracer));
    }
    private static BaseCost parseBaseCost(JsonObject o) {
        int count = (int) clamp(num(o, "count", DEFAULT_BASE_COST.count()), 1, 640);
        List<Material> mats = new ArrayList<>();
        if (o.has("materials") && o.get("materials").isJsonArray()) {
            for (JsonElement el : o.getAsJsonArray("materials")) {
                if (!el.isJsonObject()) continue;
                JsonObject m = el.getAsJsonObject();
                String tag = str(m, "tag", "");
                String item = str(m, "item", "");
                int n = (int) clamp(num(m, "count", 1), 1, 640);
                if (!tag.isEmpty()) mats.add(new Material(tag, true, n));
                else if (!item.isEmpty()) mats.add(new Material(item, false, n));
                if (mats.size() >= 16) break;
            }
        }
        return mats.isEmpty() ? new BaseCost(count, DEFAULT_BASE_COST.materials())
                              : new BaseCost(count, List.copyOf(mats));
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
        if (Double.isNaN(v)) return lo;
        if (v == Double.POSITIVE_INFINITY) return hi;
        if (v == Double.NEGATIVE_INFINITY) return lo;
        return Math.max(lo, Math.min(hi, v));
    }

    /** Serialize the current table in the new calibers format (glowColor as RGB hex). */
    public static String toJson() { return toJson(table); }
    private static String toJson(Table table) {
        JsonObject calibers = new JsonObject();
        Map<String, List<AmmoDef>> byCaliber = new LinkedHashMap<>();
        for (AmmoDef d : table.defs()) byCaliber.computeIfAbsent(d.caliber(), k -> new ArrayList<>()).add(d);
        for (String cal : table.disabled()) byCaliber.putIfAbsent(cal, List.of());
        for (Map.Entry<String, List<AmmoDef>> en : byCaliber.entrySet()) {
            JsonObject c = new JsonObject();
            c.addProperty("label", table.labels().getOrDefault(en.getKey(), en.getKey()));
            BaseCost base = table.baseCosts().get(en.getKey());
            if (base != null) {
                JsonObject bc = new JsonObject();
                bc.addProperty("count", base.count());
                JsonArray mats = new JsonArray();
                for (Material m : base.materials()) {
                    JsonObject mo = new JsonObject();
                    mo.addProperty(m.tag() ? "tag" : "item", m.id());
                    mo.addProperty("count", m.count());
                    mats.add(mo);
                }
                bc.add("materials", mats);
                c.add("baseCost", bc);
            }
            JsonArray types = new JsonArray();
            for (AmmoDef d : en.getValue()) {
                JsonObject o = new JsonObject();
                o.addProperty("id", d.id());
                o.addProperty("name", d.name());
                o.addProperty("penetration", d.penetration());
                o.addProperty("damage", d.damage());
                o.addProperty("type", d.type().id);
                o.addProperty("tracer", d.tracer());
                o.addProperty("subsonic", d.subsonic());
                o.addProperty("jamMultiplier", d.jamMultiplier());
                o.addProperty("costTier", d.costTier());
                o.addProperty("representative", d.representative());
                o.addProperty("velocity", d.velocity());
                o.addProperty("glowColor", d.glowColorHex());
                o.addProperty("glowIntensity", d.glowIntensity());
                o.addProperty("glowEvery", d.glowEvery());
                o.addProperty("hitGlow", d.hitGlow());
                types.add(o);
            }
            c.add("types", types);
            calibers.add(en.getKey(), c);
        }
        JsonObject root = new JsonObject();
        root.addProperty("version", 3);
        root.add("calibers", calibers);
        return new GsonBuilder().setPrettyPrinting().create().toJson(root) + "\n";
    }

    /** Replace the registry from JSON text. On error the old registry is kept. Returns error or null. */
    public static synchronized String replaceFromJson(String json) {
        if (json != null && json.getBytes(StandardCharsets.UTF_8).length > MAX_JSON_BYTES)
            return "ammo_types.json too large to sync (max " + MAX_JSON_BYTES + " bytes); old definitions kept";
        try {
            Table parsed = parseTable(json);
            String canonical = toJson(parsed); // canonical new format for sync
            if (canonical.getBytes(StandardCharsets.UTF_8).length > MAX_JSON_BYTES)
                return "ammo_types.json too large to sync (max " + MAX_JSON_BYTES + " bytes); old definitions kept";
            table = parsed;
            sourceJson = canonical;
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        } catch (StackOverflowError e) {
            return "ammo_types.json nested too deeply; old definitions kept";
        }
    }
    /** Load (writing defaults first if absent) from the config file. If the new
     *  file is absent but a legacy ammo_variants.json sits next to it, migrate
     *  it: parse the old format and write the converted ammo_types.json.
     *  Returns error or null. */
    public static synchronized String loadFromFile(Path file) {
        configFile = file;
        try {
            if (!Files.exists(file)) {
                Files.createDirectories(file.getParent());
                Path legacy = file.resolveSibling("ammo_variants.json");
                if (Files.exists(legacy)) {
                    if (Files.size(legacy) > MAX_JSON_BYTES)
                        return "legacy ammo_variants.json too large; old definitions kept";
                    String err = replaceFromJson(Files.readString(legacy));
                    if (err != null) return "legacy ammo_variants.json: " + err;
                    Files.writeString(file, sourceJson);
                    localTable = table; localJson = sourceJson; serverApplied = false;
                    return null;
                }
                Files.writeString(file, defaultJson());
            }
            if (Files.size(file) > MAX_JSON_BYTES)
                return "ammo_types.json too large to sync (max " + MAX_JSON_BYTES + " bytes); old definitions kept";
            String text = Files.readString(file);
            String err = replaceFromJson(text);
            if (err == null) {
                // Older config (pre-v1.3.0): merge in default calibers/types the
                // file predates (e.g. Tarkov gunpack calibers), keeping every
                // user edit. Written back as version 3, so later deletions stick.
                if (configVersion(text) < 3 && mergeMissingDefaults())
                    Files.writeString(file, sourceJson);
                localTable = table; localJson = sourceJson; serverApplied = false;
            }
            return err;
        } catch (IOException e) {
            return "cannot read " + file + ": " + e.getMessage();
        }
    }
    private static int configVersion(String json) {
        try {
            JsonElement root = JsonParser.parseString(json);
            if (root.isJsonObject() && root.getAsJsonObject().has("version"))
                return root.getAsJsonObject().get("version").getAsInt();
        } catch (Exception | StackOverflowError ignored) {}
        return 0;
    }
    /** Add default definitions missing from the current table. Returns true if changed. */
    static synchronized boolean mergeMissingDefaults() {
        Table defaults;
        try { defaults = parseTable(defaultJson()); } catch (Exception e) { return false; }
        Set<String> have = new HashSet<>();
        for (AmmoDef d : table.defs()) have.add(d.caliber() + "/" + d.id());
        List<AmmoDef> defs = new ArrayList<>(table.defs());
        boolean changed = false;
        for (AmmoDef d : defaults.defs()) {
            if (table.disabled().contains(d.caliber())) continue; // disabled stays disabled
            if (have.add(d.caliber() + "/" + d.id()) && defs.size() < MAX_TYPES) { defs.add(d); changed = true; }
        }
        Map<String, BaseCost> costs = new LinkedHashMap<>(table.baseCosts());
        defaults.baseCosts().forEach((k, v) -> { if (costs.putIfAbsent(k, v) == null) {} });
        Map<String, String> labels = new LinkedHashMap<>(table.labels());
        defaults.labels().forEach(labels::putIfAbsent);
        if (!changed && costs.size() == table.baseCosts().size()) return false;
        table = new Table(List.copyOf(defs), Map.copyOf(costs), Map.copyOf(labels),
            table.disabled());
        sourceJson = toJson(table);
        return true;
    }
    /** Apply a server-synced table on the client, remembering the local one. */
    public static synchronized String applyServerJson(String json) {
        if (!serverApplied) { localTable = table; localJson = sourceJson; }
        String err = replaceFromJson(json);
        if (err == null) serverApplied = true;
        return err;
    }
    /** Restore local definitions after disconnecting from a server. */
    public static synchronized void restoreLocal() {
        if (!serverApplied) return;
        serverApplied = false;
        if (localTable != null
                && (!localTable.defs().isEmpty() || !localTable.disabled().isEmpty())) {
            table = localTable; sourceJson = localJson;
        } else if (configFile == null || loadFromFile(configFile) != null) {
            // Local file broken/absent: defaults, never the server table.
            replaceFromJson(defaultJson());
        }
    }
    /** Ensure a registry exists even if the config file was broken at first load. */
    public static synchronized void ensureLoaded(Path file) {
        String err = loadFromFile(file);
        if (err != null && table.defs().isEmpty()) replaceFromJson(defaultJson());
    }
}
