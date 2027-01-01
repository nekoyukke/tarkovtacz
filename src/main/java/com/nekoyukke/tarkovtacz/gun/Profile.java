package com.nekoyukke.tarkovtacz.gun;

import com.nekoyukke.tarkovtacz.Config;
import java.util.*;

/** Resolved control profile for one gun. Priority: exact gun id > namespace glob > glob > default. */
public final class Profile {
    public String family; public String familyRule = "default";
    public String feed; // magazine | internal | null(auto)
    public int[] grid;
    public double jamMul = 1, wearMul = 1, reloadMul = 1, damageMul = 1;
    public int magCap = -1;
    public boolean ammoTypes = true, jam = true, magazine = true, enabled = true, explosive = false;

    // resolve() runs on tooltip/render paths; cache per gun until config changes.
    // Callers must not mutate the returned profile.
    private static final Map<String, Profile> CACHE = new HashMap<>();
    private static List<String> cacheConfig = null;

    public static Profile resolve(String gunId, String gunPath, String ammoId, String autoFeed) {
        return resolve(gunId, gunPath, ammoId, autoFeed, null);
    }
    public static Profile resolve(String gunId, String gunPath, String ammoId, String autoFeed, String gunType) {
        List<String> config = List.copyOf(Config.PROFILES.get());
        synchronized (CACHE) {
            if (!config.equals(cacheConfig)) { CACHE.clear(); cacheConfig = config; }
            Profile hit = CACHE.get(gunId + "|" + ammoId + "|" + autoFeed + "|" + gunType);
            if (hit != null) return hit;
        }
        Profile p = resolveUncached(gunId, gunPath, ammoId, autoFeed, gunType);
        synchronized (CACHE) { CACHE.put(gunId + "|" + ammoId + "|" + autoFeed + "|" + gunType, p); }
        return p;
    }
    // Guns whose gunpack data says magazine feed but which are really internal
    // (bolt / tube / revolver / single-shot launcher; script-driven reloads in
    // the Tarkov gunpack). Config profiles still override these defaults.
    private static final Set<String> BUILTIN_INTERNAL = Set.of(
        "m9130", "m9130s", "mosin", "mp133", "mp153", "toz106", "rsh12", "gl40");
    public static boolean builtinInternal(String gunPath) {
        return gunPath != null && BUILTIN_INTERNAL.contains(gunPath.toLowerCase(Locale.ROOT));
    }
    public static boolean builtinExplosive(String gunPath, String gunType, String ammoId) {
        return (gunPath != null && gunPath.equalsIgnoreCase("gl40"))
            || "rpg".equals(gunType) || GunState.isExplosiveCaliber(ammoId);
    }
    private static Profile resolveUncached(String gunId, String gunPath, String ammoId, String autoFeed, String gunType) {
        Profile p = new Profile();
        FamilyTable.Result fr = FamilyTable.estimate(gunPath, ammoId);
        p.family = fr.family(); p.familyRule = fr.rule();
        p.feed = autoFeed;
        if (builtinInternal(gunPath)) p.feed = "internal";
        if (builtinExplosive(gunPath, gunType, ammoId)) {
            p.explosive = true;
            p.feed = "internal";
        }
        // collect matching entries with specificity score, apply low->high
        record Entry(int score, Map<String, String> kv) {}
        List<Entry> entries = new ArrayList<>();
        for (String line : Config.PROFILES.get()) {
            String[] parts = line.split(";");
            if (parts.length < 2) continue;
            String pat = parts[0].trim();
            int score = matchScore(pat, gunId);
            if (score < 0) continue;
            Map<String, String> kv = new HashMap<>();
            for (int i = 1; i < parts.length; i++) {
                int eq = parts[i].indexOf('=');
                if (eq > 0) kv.put(parts[i].substring(0, eq).trim(), parts[i].substring(eq + 1).trim());
            }
            entries.add(new Entry(score, kv));
        }
        entries.sort(Comparator.comparingInt(Entry::score));
        for (Entry e : entries) {
            Map<String, String> kv = e.kv();
            if (kv.containsKey("family") && !kv.get("family").isBlank()) {
                p.family = kv.get("family").trim();
                p.familyRule = "config:" + (e.score() >= 1000 ? "exact" : "pattern");
            }
            if (kv.containsKey("feed") && ("magazine".equals(kv.get("feed")) || "internal".equals(kv.get("feed")))) p.feed = kv.get("feed");
            if (kv.containsKey("grid")) p.grid = parseGrid(kv.get("grid"));
            p.jamMul = clampMul(dbl(kv, "jamMul", p.jamMul)); p.wearMul = clampMul(dbl(kv, "wearMul", p.wearMul));
            p.reloadMul = clampMul(dbl(kv, "reloadMul", p.reloadMul)); p.damageMul = clampMul(dbl(kv, "damageMul", p.damageMul));
            if (kv.containsKey("magCap")) try { p.magCap = Math.max(1, Math.min(200, Integer.parseInt(kv.get("magCap")))); } catch (NumberFormatException ignored) {}
            p.ammoTypes = bool(kv, "ammoTypes", p.ammoTypes); p.jam = bool(kv, "jam", p.jam);
            p.magazine = bool(kv, "magazine", p.magazine); p.enabled = bool(kv, "enabled", p.enabled);
            p.explosive = bool(kv, "explosive", p.explosive);
        }
        if ("internal".equals(p.feed)) { /* family kept for display but unused */ }
        return p;
    }
    public static int matchScore(String pat, String gunId) {
        if (pat.equals(gunId)) return 1000;
        if (!pat.contains("*")) return -1;
        StringBuilder regex = new StringBuilder("^");
        for (String part : pat.split("\\*", -1)) {
            if (regex.length() > 1) regex.append(".*");
            regex.append(java.util.regex.Pattern.quote(part));
        }
        regex.append("$");
        if (!gunId.matches(regex.toString())) return -1;
        // namespace-only pattern (ns:*) is less specific than longer globs
        return pat.length();
    }
    public static int[] parseGrid(String s) {
        try { String[] a = s.toLowerCase().split("x");
            return new int[]{clampGrid(Integer.parseInt(a[0])), clampGrid(Integer.parseInt(a[1]))}; }
        catch (Exception e) { return null; }
    }
    static int clampGrid(int v) { return Math.max(1, Math.min(16, v)); }
    public static double clampMul(double v) { return Double.isNaN(v) ? 1.0 : Math.max(0, Math.min(100, v)); }
    static double dbl(Map<String, String> kv, String k, double def) {
        try { return kv.containsKey(k) ? Double.parseDouble(kv.get(k)) : def; } catch (NumberFormatException e) { return def; }
    }
    static boolean bool(Map<String, String> kv, String k, boolean def) {
        return kv.containsKey(k) ? Boolean.parseBoolean(kv.get(k)) : def;
    }
    public int capFor(String fam) {
        if (magCap > 0) return magCap;
        return familyCap(fam);
    }
    public static int familyCap(String fam) {
        for (String line : Config.FAMILY_CAPS.get()) {
            String[] a = line.split("=");
            if (a.length == 2 && a[0].trim().equals(fam)) try { return Math.max(1, Math.min(200, Integer.parseInt(a[1].trim()))); } catch (NumberFormatException ignored) {}
        }
        return FamilyTable.defaultCap(fam);
    }
}
