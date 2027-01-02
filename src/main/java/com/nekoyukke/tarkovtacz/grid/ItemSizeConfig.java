package com.nekoyukke.tarkovtacz.grid;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Grid footprint table, entirely config-driven.
 *
 * Design rule (user, 2026-12-31): code fixes only the basic rules; every
 * value, table and mapping lives in config. Gun-type sizes, attachment
 * sizes, magazine capacity thresholds, armor/tool sizes, name keywords
 * and container dimensions all come from
 * config/tarkovtacz/item_sizes.json (written from the bundled default on
 * first run). Already config-driven before this: per-item sizeOverrides,
 * per-gun profile grid, and the attachment width-bonus table.
 *
 * The only rules fixed here: lookup order (in ItemSizes), [w,h] parsing,
 * safety clamps, and a broken config degrading to 1x1 footprints (never
 * overflowing a grid) with container dimensions falling back to their
 * registration defaults so stored contents are not squeezed out.
 * The server table is synced to clients on login / reload.
 */
public final class ItemSizeConfig {
    private ItemSizeConfig() {}

    public record Threshold(int minCapacity, int[] size) {}
    private record Table(int[] fallback, Map<String, int[]> gunTypes, int[] ammo,
                         Map<String, int[]> attachmentTypes,
                         List<Threshold> magazineThresholds, Set<String> magazineSmallFamilies,
                         int[] magazineSmallSize, int[] magazineDefault,
                         Map<String, int[]> armorSlots, Map<String, int[]> itemClasses,
                         Map<String, int[]> nameKeywords, Map<String, int[]> containers) {}

    private static final int[] ONE = {1, 1};
    private static final Table EMPTY = new Table(ONE, Map.of(), ONE, Map.of(),
        List.of(), Set.of(), ONE, ONE, Map.of(), Map.of(), Map.of(), Map.of());
    private static volatile Table table = EMPTY;
    private static volatile String sourceJson = null;
    private static volatile Path configFile = null;
    private static volatile Table localTable = null;
    private static volatile String localJson = null;
    private static volatile boolean serverApplied = false;
    private static volatile int generation = 0;

    /** Safety caps only (basic rules), not content. */
    public static final int MAX_JSON_BYTES = 240_000;
    private static final int MAX_ENTRIES = 512;
    private static final int MAX_DIM = 16;
    /** Container grid caps (v1.7.0): config dimensions clamp to
     *  16x12 so a typo cannot push the loadout/grid screens off-screen
     *  (same bound the stash already had). Contents beyond the clamp
     *  are sanitize-ejected to inventory/stash/mail, never deleted. */
    public static final int MAX_CONTAINER_COLS = 16;
    public static final int MAX_CONTAINER_ROWS = 12;

    public static String sourceJson() { return sourceJson; }
    public static Path configFile() { return configFile; }
    /** Bumped on every table change; ItemSizes mixes it into its cache key. */
    public static int generation() { return generation; }

    // ---------- lookups (values all from config) ----------
    public static int[] fallback() { return table.fallback().clone(); }
    public static int[] gunType(String type) {
        int[] s = table.gunTypes().get(norm(type));
        if (s == null) s = table.gunTypes().get("default");
        return (s == null ? table.fallback() : s).clone();
    }
    public static int[] ammo() { return table.ammo().clone(); }
    public static int[] attachmentType(String type) {
        int[] s = table.attachmentTypes().get(norm(type));
        if (s == null) s = table.attachmentTypes().get("default");
        return (s == null ? table.fallback() : s).clone();
    }
    public static int[] magazine(String family, int capacity) {
        for (Threshold t : table.magazineThresholds())
            if (capacity >= t.minCapacity()) return t.size().clone();
        if (table.magazineSmallFamilies().contains(norm(family)))
            return table.magazineSmallSize().clone();
        return table.magazineDefault().clone();
    }
    public static int[] armorSlot(String slot) {
        int[] s = table.armorSlots().get(norm(slot));
        if (s == null) s = table.armorSlots().get("default");
        return (s == null ? table.fallback() : s).clone();
    }
    /** Size for a vanilla item-class key (sword/bow/block/...), or null. */
    public static int[] itemClass(String key) {
        int[] s = table.itemClasses().get(norm(key));
        return s == null ? null : s.clone();
    }
    /** Name-keyword size: longest matching keyword wins (specificity),
     *  ties keep config order. Deterministic on client and server
     *  (Map.copyOf iteration order was neither). */
    public static int[] nameKeyword(String itemPath) {
        if (itemPath == null) return null;
        String path = itemPath.toLowerCase(Locale.ROOT);
        Map.Entry<String, int[]> best = null;
        for (Map.Entry<String, int[]> en : table.nameKeywords().entrySet())
            if (!en.getKey().isEmpty() && path.contains(en.getKey())
                    && (best == null || en.getKey().length() > best.getKey().length()))
                best = en;
        return best == null ? null : best.getValue().clone();
    }
    /** Container grid dimensions from config; null when absent/broken so the
     *  caller keeps its registration default (contents are never squeezed). */
    public static int[] container(String kind) {
        int[] s = table.containers().get(norm(kind));
        return s == null ? null : s.clone();
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }

    // ---------- loading ----------
    public static String defaultJson() {
        try (InputStream in = ItemSizeConfig.class.getResourceAsStream(
                "/assets/tarkovtacz/item_sizes_default.json")) {
            if (in != null) return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {}
        return "{\"version\":1}";
    }

    static Table parseTable(String json) {
        JsonElement root;
        try { root = JsonParser.parseString(json); }
        catch (Exception e) { throw new IllegalArgumentException("invalid JSON: " + e.getMessage()); }
        if (!root.isJsonObject()) throw new IllegalArgumentException("expected a JSON object");
        JsonObject obj = root.getAsJsonObject();
        int[] fallback = size(obj.get("fallback"), MAX_DIM);
        if (fallback == null) fallback = ONE;
        int[] ammo = size(obj.get("ammo"), MAX_DIM);
        // magazine section
        List<Threshold> thresholds = new ArrayList<>();
        Set<String> smallFamilies = new HashSet<>();
        int[] magSmall = ONE, magDefault = ONE;
        if (obj.has("magazine") && obj.get("magazine").isJsonObject()) {
            JsonObject mag = obj.getAsJsonObject("magazine");
            if (mag.has("thresholds") && mag.get("thresholds").isJsonArray()) {
                for (JsonElement el : mag.getAsJsonArray("thresholds")) {
                    if (!el.isJsonObject() || thresholds.size() >= MAX_ENTRIES) continue;
                    JsonObject t = el.getAsJsonObject();
                    int[] s = size(t.get("size"), MAX_DIM);
                    if (s == null || !t.has("minCapacity")) continue;
                    try {
                        int min = t.get("minCapacity").getAsInt();
                        if (min >= 0 && min <= 100_000) thresholds.add(new Threshold(min, s));
                    } catch (Exception ignored) {}
                }
                thresholds.sort(Comparator.comparingInt(Threshold::minCapacity).reversed());
            }
            if (mag.has("smallFamilies") && mag.get("smallFamilies").isJsonArray())
                for (JsonElement el : mag.getAsJsonArray("smallFamilies"))
                    if (el.isJsonPrimitive() && smallFamilies.size() < MAX_ENTRIES)
                        smallFamilies.add(norm(el.getAsString()));
            int[] s = size(mag.get("smallFamilySize"), MAX_DIM);
            if (s != null) magSmall = s;
            s = size(mag.get("default"), MAX_DIM);
            if (s != null) magDefault = s;
        }
        return new Table(fallback, sizeMap(obj, "gunTypes", MAX_DIM),
            ammo == null ? fallback : ammo,
            sizeMap(obj, "attachmentTypes", MAX_DIM),
            List.copyOf(thresholds), Set.copyOf(smallFamilies), magSmall, magDefault,
            sizeMap(obj, "armorSlots", MAX_DIM), sizeMap(obj, "itemClasses", MAX_DIM),
            sizeMap(obj, "nameKeywords", MAX_DIM),
            containerMap(obj, "containers"));
    }

    private static Map<String, int[]> sizeMap(JsonObject obj, String key, int maxDim) {
        Map<String, int[]> out = new LinkedHashMap<>();
        if (!obj.has(key) || !obj.get(key).isJsonObject()) return Map.of();
        for (Map.Entry<String, JsonElement> en : obj.getAsJsonObject(key).entrySet()) {
            if (out.size() >= MAX_ENTRIES) break;
            int[] s = size(en.getValue(), maxDim);
            if (s != null) out.put(norm(en.getKey()), s);
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(out));
    }

    private static Map<String, int[]> containerMap(JsonObject obj, String key) {
        Map<String, int[]> out = new LinkedHashMap<>();
        if (!obj.has(key) || !obj.get(key).isJsonObject()) return Map.of();
        for (Map.Entry<String, JsonElement> en : obj.getAsJsonObject(key).entrySet()) {
            if (out.size() >= MAX_ENTRIES) break;
            int[] s = size(en.getValue(), MAX_CONTAINER_COLS, MAX_CONTAINER_ROWS);
            if (s != null) out.put(norm(en.getKey()), s);
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(out));
    }

    /** [w,h] or "WxH"; clamped to [1,maxDim]; null when unparseable. */
    private static int[] size(JsonElement el, int maxDim) {
        return size(el, maxDim, maxDim);
    }
    private static int[] size(JsonElement el, int maxW, int maxH) {
        try {
            int w, h;
            if (el != null && el.isJsonArray() && el.getAsJsonArray().size() == 2) {
                w = el.getAsJsonArray().get(0).getAsInt();
                h = el.getAsJsonArray().get(1).getAsInt();
            } else if (el != null && el.isJsonPrimitive()) {
                String[] a = el.getAsString().trim().toLowerCase(Locale.ROOT).split("x");
                if (a.length != 2) return null;
                w = Integer.parseInt(a[0].trim()); h = Integer.parseInt(a[1].trim());
            } else return null;
            return new int[]{Math.max(1, Math.min(maxW, w)), Math.max(1, Math.min(maxH, h))};
        } catch (Exception e) { return null; }
    }

    /** Replace the active table. On error: 1x1 fallback everywhere and the
     *  error message is returned (never a stale or half-parsed table). */
    public static synchronized String replaceFromJson(String json) {
        generation++;
        if (json == null || json.getBytes(StandardCharsets.UTF_8).length > MAX_JSON_BYTES) {
            table = EMPTY; sourceJson = null;
            return "item_sizes.json too large (max " + MAX_JSON_BYTES + " bytes); 1x1 fallback sizes used";
        }
        try {
            table = parseTable(json);
            sourceJson = json;
            return null;
        } catch (IllegalArgumentException | StackOverflowError e) {
            table = EMPTY; sourceJson = null;
            return "invalid item_sizes.json; 1x1 fallback sizes used";
        }
    }

    /** Load (writing the bundled default first if absent). Returns error or null. */
    public static synchronized String loadFromFile(Path file) {
        configFile = file;
        try {
            if (!Files.exists(file)) {
                Files.createDirectories(file.getParent());
                Files.writeString(file, defaultJson());
            }
            if (Files.size(file) > MAX_JSON_BYTES) {
                String err = replaceFromJson(null);
                localTable = table; localJson = sourceJson; serverApplied = false;
                return err;
            }
            String err = replaceFromJson(Files.readString(file));
            localTable = table; localJson = sourceJson; serverApplied = false;
            return err;
        } catch (IOException e) {
            generation++;
            table = EMPTY; sourceJson = null;
            localTable = table; localJson = null; serverApplied = false;
            return "cannot read " + file + ": " + e.getMessage() + "; 1x1 fallback sizes used";
        }
    }

    public static synchronized String applyServerJson(String json) {
        if (!serverApplied) { localTable = table; localJson = sourceJson; }
        String err = replaceFromJson(json);
        serverApplied = true;
        return err;
    }

    public static synchronized void restoreLocal() {
        if (!serverApplied) return;
        serverApplied = false;
        generation++;
        if (localTable != null) {
            table = localTable; sourceJson = localJson;
        } else if (configFile != null) {
            loadFromFile(configFile);
        }
    }

    public static synchronized void ensureLoaded(Path file) {
        loadFromFile(file);
    }
}
