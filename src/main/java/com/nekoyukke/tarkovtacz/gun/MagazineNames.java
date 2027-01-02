package com.nekoyukke.tarkovtacz.gun;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Magazine display names, entirely config-driven.
 *
 * Design rule (user, 2026-12-31): code fixes only the basic rules; every
 * value, table and mapping lives in config. So the family labels, the
 * family x capacity -> real magazine name table and even the fallback
 * format string all come from config/tarkovtacz/magazine_names.json
 * (written from the bundled default on first run). Editing that file
 * changes names and family labels; deleting an entry falls back.
 *
 * The only rules fixed here: exact family+capacity name wins, otherwise
 * fallbackFormat with {label}/{family}/{capacity} substituted, and a
 * broken config degrades to the plain "family capacity" fallback instead
 * of crashing. Loaded count is never part of the name (mag-check spec).
 * The server table is synced to clients on login / reload.
 */
public final class MagazineNames {
    private MagazineNames() {}

    public record FamilyNames(String label, Map<Integer, String> names) {}
    private record Table(String fallbackFormat, Map<String, FamilyNames> families) {}

    private static final Table EMPTY = new Table(null, Map.of());

    /** Safety caps only (basic rules), not content: sync payload and abuse. */
    public static final int MAX_JSON_BYTES = 240_000;
    // Load / server-sync / restore lifecycle shared with item_sizes.json
    // (JsonTableLoader); a broken config degrades to fallback names.
    private static final com.nekoyukke.tarkovtacz.JsonTableLoader<Table> LOADER =
        new com.nekoyukke.tarkovtacz.JsonTableLoader<>("magazine_names.json",
            "fallback names used", MAX_JSON_BYTES, EMPTY,
            MagazineNames::parseTable, MagazineNames::defaultJson, null);
    private static Table table() { return LOADER.table(); }
    private static final int MAX_FAMILIES = 512;
    private static final int MAX_NAMES_PER_FAMILY = 128;
    private static final int MAX_TEXT_LENGTH = 128;

    public static String sourceJson() { return LOADER.sourceJson(); }
    public static Path configFile() { return LOADER.configFile(); }
    public static int familyCount() { return table().families().size(); }
    /** Family ids in the active table, sorted (creative tab source:
     *  the tab lists exactly the families/capacities the config names,
     *  so editing magazine_names.json edits the tab too). */
    public static List<String> families() {
        List<String> out = new ArrayList<>(table().families().keySet());
        Collections.sort(out);
        return out;
    }
    /** Named capacities for a family, ascending. */
    public static List<Integer> capacities(String family) {
        FamilyNames entry = table().families().get(
            family == null ? "" : family.trim().toLowerCase(Locale.ROOT));
        if (entry == null) return List.of();
        List<Integer> out = new ArrayList<>(entry.names().keySet());
        Collections.sort(out);
        return out;
    }

    /** Display name for a magazine. Never includes the loaded count. */
    public static String nameFor(String family, int capacity) {
        String fam = family == null ? "" : family.trim().toLowerCase(Locale.ROOT);
        int cap = Math.max(0, capacity);
        FamilyNames entry = table().families().get(fam);
        if (entry != null) {
            String exact = entry.names().get(cap);
            if (exact != null && !exact.isBlank()) return exact;
        }
        String label = labelFor(fam);
        String format = table().fallbackFormat();
        if (format == null || format.isBlank())
            return label + " " + cap; // broken/absent config: plain safe fallback
        return format.replace("{label}", label)
                     .replace("{family}", fam)
                     .replace("{capacity}", Integer.toString(cap));
    }

    /** Family (magwell) display label from config; unknown families show
     *  their raw id (generic_556x45 -> 556x45) rather than a made-up name. */
    public static String labelFor(String family) {
        String fam = family == null ? "" : family.trim().toLowerCase(Locale.ROOT);
        FamilyNames entry = table().families().get(fam);
        if (entry != null && entry.label() != null && !entry.label().isBlank())
            return entry.label();
        if (fam.startsWith("generic_")) return fam.substring("generic_".length());
        return fam.isEmpty() ? "?" : fam;
    }

    // ---------- loading ----------
    public static String defaultJson() {
        return com.nekoyukke.tarkovtacz.JsonTableLoader.bundledDefault(
            MagazineNames.class, "/assets/tarkovtacz/magazine_names_default.json",
            "{\"version\":1,\"families\":{}}");
    }

    /** Parse + validate. Throws IllegalArgumentException on bad input.
     *  Unknown keys are ignored so users can keep comments-as-keys. */
    static Table parseTable(String json) {
        JsonElement root;
        try { root = JsonParser.parseString(json); }
        catch (Exception e) { throw new IllegalArgumentException("invalid JSON: " + e.getMessage()); }
        if (!root.isJsonObject()) throw new IllegalArgumentException("expected a JSON object");
        JsonObject obj = root.getAsJsonObject();
        String format = text(obj, "fallbackFormat");
        Map<String, FamilyNames> families = new LinkedHashMap<>();
        if (obj.has("families")) {
            if (!obj.get("families").isJsonObject())
                throw new IllegalArgumentException("\"families\" must be an object");
            for (Map.Entry<String, JsonElement> en : obj.getAsJsonObject("families").entrySet()) {
                if (families.size() >= MAX_FAMILIES) break;
                String fam = en.getKey().trim().toLowerCase(Locale.ROOT);
                if (fam.isEmpty() || !en.getValue().isJsonObject()) continue;
                JsonObject f = en.getValue().getAsJsonObject();
                Map<Integer, String> names = new LinkedHashMap<>();
                if (f.has("names") && f.get("names").isJsonObject()) {
                    for (Map.Entry<String, JsonElement> n : f.getAsJsonObject("names").entrySet()) {
                        if (names.size() >= MAX_NAMES_PER_FAMILY) break;
                        int cap;
                        try { cap = Integer.parseInt(n.getKey().trim()); }
                        catch (NumberFormatException e) { continue; }
                        if (cap < 0 || cap > 100_000) continue;
                        if (!n.getValue().isJsonPrimitive()) continue;
                        String name = n.getValue().getAsString().trim();
                        if (!name.isEmpty()) names.put(cap, clip(name));
                    }
                }
                families.put(fam, new FamilyNames(clip(text(f, "label")), Map.copyOf(names)));
            }
        }
        return new Table(format == null ? null : clip(format), Map.copyOf(families));
    }

    private static String text(JsonObject obj, String key) {
        return obj.has(key) && obj.get(key).isJsonPrimitive()
            ? obj.get(key).getAsString().trim() : null;
    }
    private static String clip(String s) {
        if (s == null) return null;
        return s.length() > MAX_TEXT_LENGTH ? s.substring(0, MAX_TEXT_LENGTH) : s;
    }

    public static String replaceFromJson(String json) { return LOADER.replaceFromJson(json); }
    public static String loadFromFile(Path file) { return LOADER.loadFromFile(file); }
    public static String applyServerJson(String json) { return LOADER.applyServerJson(json); }
    public static void restoreLocal() { LOADER.restoreLocal(); }
    /** Ensure a table exists even if the config file was broken at first
     *  load. A broken user config stays broken (fallback names) by
     *  design: silently restoring defaults would hide the edit error. */
    public static void ensureLoaded(Path file) { LOADER.ensureLoaded(file); }
}
