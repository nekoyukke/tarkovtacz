package com.nekoyukke.tarkovtacz.gun;

import java.util.*;

/**
 * Magazine family (magwell standard) estimation.
 * Matching is token based (split on _ - and letter/digit boundaries),
 * longest pattern first, and cross-checked against caliber (AmmoId):
 * a rule whose expected caliber does not match is skipped.
 * Unknown guns fall back to a caliber-based generic family so same-caliber
 * guns can share magazines; only known dedicated magwells are separated.
 */
public final class FamilyTable {
    private FamilyTable() {}
    public record Result(String family, String rule) {}
    private record Rule(String family, String pattern, String caliberNeedle) {}

    private static Rule r(String fam, String pat) { return new Rule(fam, pat, null); }
    private static Rule r(String fam, String pat, String cal) { return new Rule(fam, pat, cal); }

    private static final List<Rule> RULES = new ArrayList<>(List.of(
        // AK platform: caliber decides 7.62x39 vs 5.45 vs 5.56
        r("ak762", "ak47", "762x39"), r("ak762", "akm", "762x39"), r("ak762", "ak103", "762x39"), r("ak762", "ak104", "762x39"),
        r("ak762", "rpk", "762x39"), r("ak762", "type81", "762x39"), r("ak762", "galilace762", "762x39"),
        r("ak545", "ak74", "545"), r("ak545", "ak12", "545"), r("ak545", "ak105", "545"), r("ak545", "rpk16", "545"),
        r("ak545", "rpk74", "545"), r("ak545", "rpk", "545"),
        r("ak556", "ak101", "556"), r("ak556", "ak102", "556"), r("ak556", "ak108", "556"), r("ak556", "ak109", "556"),
        // generic AK name: caliber alone decides
        r("ak762", "ak", "762x39"), r("ak545", "ak", "545"), r("ak556", "ak", "556"),
        r("sr25", "sr25"), r("sr25", "m110"), r("sr25", "mk11"), r("sr25", "rsass"), r("sr25", "l129"), r("sr25", "mk14"), r("sr25", "ebr"),
        r("scarh", "scarh"), r("scarh", "mk17"),
        r("fal", "fal"), r("fal", "sa58"),
        r("g3", "g3"), r("g3", "hk91"), r("g3", "ptr91"),
        r("svd", "svd"), r("svd", "dragunov"), r("svd", "tigr"),
        r("vss", "vss"), r("vss", "asval"), r("vss", "val", "9x39"), r("vss", "sr3", "9x39"),
        r("mp5", "mp5"), r("ump", "ump"), r("vector", "vector"), r("vector", "kriss"),
        r("p90", "p90"), r("p90", "ps90"),
        r("glock", "glock"), r("m1911", "1911"), r("usp", "usp"), r("usp", "mk23"),
        r("deagle", "deagle"), r("mp7", "mp7"), r("mp9", "mp9"), r("pp2000", "pp2000"),
        r("g36", "g36"),   // dedicated by default; config can map to stanag (adapter)
        r("aug", "aug"),   // dedicated by default; config can map to stanag (adapter)
        r("famas", "famas"), r("tavor", "tavor"), r("tavor", "x95"),
        // STANAG / AR-15 magwell
        r("stanag", "hk416"), r("stanag", "hk433"), r("stanag", "m4a1"), r("stanag", "m4"), r("stanag", "m16"),
        r("stanag", "ar15"), r("stanag", "scarl"), r("stanag", "mk16"),
        r("stanag", "l85"), r("stanag", "sa80"), r("stanag", "f2000"), r("stanag", "type89"), r("stanag", "howa"),
        r("stanag", "galilace556"), r("stanag", "ace556"), r("stanag", "rdb"), r("stanag", "k2", "556"),
        // multi-caliber platforms: caliber decides the magwell
        r("stanag", "mdr", "556"), r("stanag", "mdr", "300"), r("sr25", "mdr", "762x51"), r("sr25", "mdr", "308"),
        r("stanag", "mcx", "556"), r("stanag", "mcx", "300"), r("ak762", "mcx", "762x39"),
        r("stanag", "acr", "556"), r("stanag", "acr", "300"), r("ak762", "acr", "762x39")
    ));
    static { RULES.sort(Comparator.comparingInt((Rule x) -> x.pattern().length()).reversed()); }

    /** Split "hk_416a5" -> [hk,416,a,5]; "ak74m" -> [ak,74,m]; also joined form. */
    public static Set<String> tokens(String path) {
        Set<String> out = new HashSet<>();
        if (path == null) return out;
        String p = path.toLowerCase(Locale.ROOT);
        out.add(p.replaceAll("[^a-z0-9]", ""));
        for (String part : p.split("[^a-z0-9]+")) {
            if (part.isEmpty()) continue;
            out.add(part);
            // letter/digit segments, plus digit->letter boundary prefixes (ak74 from ak74m,
            // hk416 from hk416a5). Letter-run prefixes are NOT added: falcon must not match fal.
            StringBuilder cur = new StringBuilder();
            StringBuilder seg = new StringBuilder();
            Boolean digit = null;
            for (char c : part.toCharArray()) {
                boolean d = Character.isDigit(c);
                if (digit != null && d != digit) {
                    out.add(seg.toString()); seg.setLength(0);
                    if (!d) out.add(cur.toString()); // prefix ending at digit->letter boundary
                }
                cur.append(c); seg.append(c); digit = d;
            }
            out.add(seg.toString());
            out.add(cur.toString());
        }
        return out;
    }

    public static Result estimate(String gunIdPath, String ammoId) {
        Set<String> tok = tokens(gunIdPath);
        String calPath = ammoId == null ? "" : ammoId.substring(ammoId.lastIndexOf(':') + 1);
        String cal = calPath.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
        for (Rule rule : RULES) {
            if (!tok.contains(rule.pattern())) continue;
            if (rule.caliberNeedle() != null && !caliberMatches(cal, rule.caliberNeedle())) continue;
            return new Result(rule.family(), "builtin:" + rule.pattern() + (rule.caliberNeedle() != null ? "+caliber~" + rule.caliberNeedle() : ""));
        }
        return new Result(genericFamily(ammoId), "fallback:caliber");
    }
    /** Caliber needle match; a bare "762" caliber id still counts as 7.62x39,
     *  but "762x51" must never satisfy the 7.62x39 needle. */
    static boolean caliberMatches(String cal, String needle) {
        if (cal.contains(needle)) return true;
        return needle.equals("762x39") && cal.equals("762");
    }
    public static String genericFamily(String ammoId) {
        if (ammoId == null || ammoId.isBlank()) return "generic_unknown";
        return "generic_" + ammoId.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_");
    }
    /** Magazine fits gun iff family matches and (empty or loaded caliber matches gun caliber). */
    public static boolean fits(String magFamily, String magAmmoId, boolean magEmpty, String gunFamily, String gunAmmoId) {
        if (magFamily == null || gunFamily == null || !magFamily.equals(gunFamily)) return false;
        return magEmpty || (magAmmoId != null && magAmmoId.equals(gunAmmoId));
    }
    /** Default capacity cap per family (config can override). */
    public static int defaultCap(String family) {
        if (family == null) return 30;
        if (family.startsWith("generic_")) return 30; // unknown magwell: no 100rd pistol drums
        return switch (family) {
            case "glock", "m1911", "usp", "deagle" -> 33;
            case "p90" -> 50;
            case "mp5", "ump", "vector", "mp7", "mp9", "pp2000" -> 50;
            case "svd", "sr25", "scarh", "fal", "g3" -> 30;
            case "stanag", "ak762", "ak545", "ak556", "g36", "aug", "famas", "tavor" -> 100; // rifle families: drum allowed
            default -> 30; // unknown/custom family: no 100rd drums by accident
        };
    }
}
