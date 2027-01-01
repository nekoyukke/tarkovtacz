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
    private static volatile Table table = EMPTY;
    private static volatile String sourceJson = null;
    private static volatile Path configFile = null;
    // Local (own config) table, kept so a server-synced table does not
    // leak into singleplayer after disconnecting (same pattern as AmmoTypes).
    private static volatile Table localTable = null;
    private static volatile String localJson = null;
    private static volatile boolean serverApplied = false;

    /** Safety caps only (basic rules), not content: sync payload and abuse. */
    public static final int MAX_JSON_BYTES = 240_000;
    private static final int MAX_FAMILIES = 512;
    private static final int MAX_NAMES_PER_FAMILY = 128;
    private static final int MAX_TEXT_LENGTH = 128;

    public static String sourceJson() { return sourceJson; }
    public static Path configFile() { return configFile; }
    public static int familyCount() { return table.families().size(); }

    /** Display name for a magazine. Never includes the loaded count. */
    public static String nameFor(String family, int capacity) {
        String fam = family == null ? "" : family.trim().toLowerCase(Locale.ROOT);
        int cap = Math.max(0, capacity);
        FamilyNames entry = table.families().get(fam);
        if (entry != null) {
            String exact = entry.names().get(cap);
            if (exact != null && !exact.isBlank()) return exact;
        }
        String label = labelFor(fam);
        String format = table.fallbackFormat();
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
        FamilyNames entry = table.families().get(fam);
        if (entry != null && entry.label() != null && !entry.label().isBlank())
            return entry.label();
        if (fam.startsWith("generic_")) return fam.substring("generic_".length());
        return fam.isEmpty() ? "?" : fam;
    }

    // ---------- loading ----------
    public static String defaultJson() {
        try (InputStream in = MagazineNames.class.getResourceAsStream(
                "/assets/tarkovtacz/magazine_names_default.json")) {
            if (in != null) return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {}
        return "{\"version\":1,\"families\":{}}";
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

    /** Replace the active table from JSON. On error the table degrades to
     *  the plain fallback (never a stale or half-parsed table) and the
     *  error message is returned. */
    public static synchronized String replaceFromJson(String json) {
        if (json == null || json.getBytes(StandardCharsets.UTF_8).length > MAX_JSON_BYTES) {
            table = EMPTY; sourceJson = null;
            return "magazine_names.json too large (max " + MAX_JSON_BYTES + " bytes); fallback names used";
        }
        try {
            table = parseTable(json);
            sourceJson = json;
            return null;
        } catch (IllegalArgumentException | StackOverflowError e) {
            table = EMPTY; sourceJson = null;
            return "invalid magazine_names.json; fallback names used";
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
            table = EMPTY; sourceJson = null;
            localTable = table; localJson = null; serverApplied = false;
            return "cannot read " + file + ": " + e.getMessage() + "; fallback names used";
        }
    }

    /** Apply a server-synced table on the client, remembering the local one. */
    public static synchronized String applyServerJson(String json) {
        if (!serverApplied) { localTable = table; localJson = sourceJson; }
        String err = replaceFromJson(json);
        serverApplied = true;
        return err;
    }

    /** Restore local names after disconnecting from a server. */
    public static synchronized void restoreLocal() {
        if (!serverApplied) return;
        serverApplied = false;
        if (localTable != null) {
            table = localTable; sourceJson = localJson;
        } else if (configFile != null) {
            loadFromFile(configFile);
        }
    }

    /** Ensure a table exists even if the config file was broken at first load.
     *  A broken user config stays broken (fallback names) by design: silently
     *  restoring defaults would hide the user's edit error. */
    public static synchronized void ensureLoaded(Path file) {
        loadFromFile(file);
    }
}
