package com.nekoyukke.tarkovtacz.client;

import java.util.Locale;
import java.util.Set;

/**
 * Pure shape parameters for the 3D magazine renderer. Kept free of
 * Minecraft types so the sizing/indicator rules are unit-testable and the
 * per-frame renderer only turns these numbers into boxes.
 *
 * Dimensions are in item-model units (the item cube is 0..1 on each axis):
 * width is the magazine's front-to-back chord in the model plane, depth is
 * its thickness, length is top-to-bottom before the whole shape is fitted
 * into the item cube, and curve is how far the base sweeps sideways.
 */
public final class MagazineRenderMath {
    private MagazineRenderMath() {}

    /**
     * @param straightFraction fraction of the length (from the feed end)
     *        that stays straight before the spine starts sweeping sideways:
     *        STANAG magazines are straight on top and curve below, AK
     *        magazines curve almost from the top, pistol/MP5 sticks barely
     *        curve at all.
     * @param baseStripeColor capacity band painted on the baseplate, so
     *        standard / 40 / 60 / drum read apart at a glance.
     * @param window translucent polymer body (G36/AUG/P90): the witness
     *        strip becomes a wide see-through window instead of a line.
     */
    public record Shape(double width, double depth, double length, double curve,
                        boolean drum, boolean pistol, int bodyColor, int accentColor,
                        double straightFraction, int baseStripeColor,
                        int caseColor, int tipColor, int followerColor,
                        boolean window) {}

    private static final Set<String> PISTOL = Set.of(
        "glock", "m1911", "usp", "deagle", "qsz92", "mp443", "fn57", "ucp");
    private static final Set<String> SMG = Set.of(
        "mp5", "ump", "vector", "mp7", "mp9", "pp2000", "sr2");
    private static final Set<String> SNIPER = Set.of(
        "svd", "vks", "sv99", "vpo101", "ak50", "sr25", "scarh", "fal", "g3");
    private static final Set<String> AK = Set.of(
        "ak762", "ak545", "ak556", "rpk", "rpk74", "vss", "ash12", "rsh12");
    private static final Set<String> STRAIGHT = Set.of(
        "g36", "aug", "famas", "tavor", "qbz95");

    public static Shape shape(String family, int capacity, boolean blank) {
        String fam = family == null ? "" : family.toLowerCase(Locale.ROOT);
        int cap = Math.max(1, Math.min(1000, capacity));
        boolean pistol = PISTOL.contains(fam);
        boolean drum = cap >= 75;

        double width, depth, length, curve, straight;
        if (fam.equals("p90")) {
            // P90 magazines lie flat on top of the gun: wide, shallow, boxy.
            width = 0.72; depth = 0.30; length = 0.46; curve = 0.03; straight = 0.80;
        } else if (pistol) {
            width = 0.34; depth = 0.19; length = 0.60; curve = 0.07; straight = 0.55;
        } else if (fam.equals("mp5") || fam.equals("mp9") || fam.equals("pp2000")) {
            // 9mm stick magazines: slim and nearly straight.
            width = 0.36; depth = 0.20; length = 0.74; curve = 0.08; straight = 0.60;
        } else if (SMG.contains(fam)) {
            width = 0.39; depth = 0.21; length = 0.74; curve = 0.16; straight = 0.35;
        } else if (SNIPER.contains(fam)) {
            width = 0.43; depth = 0.24; length = 0.64; curve = 0.13; straight = 0.30;
        } else if (AK.contains(fam)) {
            // AK magazines sweep in one strong banana curve from the top.
            width = 0.46; depth = 0.24; length = 0.80; curve = 0.36; straight = 0.05;
        } else if (STRAIGHT.contains(fam)) {
            width = 0.45; depth = 0.24; length = 0.78; curve = 0.14; straight = 0.50;
        } else {
            // STANAG and unknown/generic rifle magazines: straight upper
            // half (the part inside the magwell), curved lower half.
            width = 0.46; depth = 0.24; length = 0.78; curve = 0.23; straight = 0.45;
        }

        // Capacity mostly reads as length; drums read as bulk instead.
        length *= lengthScale(cap);
        if (drum) {
            width *= 1.45;
            depth *= 1.55;
            curve *= 0.45;
        } else if (cap >= 50) {
            depth *= 1.12;
        }

        int body, accent;
        if (blank) {
            body = 0xB8BCC0; accent = 0x7E858C; // unpainted frame
        } else if (fam.equals("g36") || fam.equals("aug")) {
            body = 0x5A6248; accent = 0x39402E; // olive polymer
        } else if (fam.equals("p90") || fam.equals("fn57") || fam.equals("mp7") || fam.equals("ucp")) {
            body = 0x4A4F55; accent = 0x2E3237; // smoked polymer
        } else if (fam.equals("ak545")) {
            body = 0x9A5A30; accent = 0x6E3E20; // orange bakelite
        } else if (AK.contains(fam)) {
            body = 0x3E3833; accent = 0x272320; // worn dark steel
        } else if (fam.equals("mp5") || fam.equals("mp9") || fam.equals("pp2000") || fam.equals("glock")) {
            body = 0x39424A; accent = 0x232A30; // blue-grey 9mm polymer/steel
        } else if (fam.equals("stanag")) {
            body = 0x4A4F45; accent = 0x30342C; // grey-green STANAG
        } else if (pistol) {
            body = 0x3C4046; accent = 0x24272C;
        } else {
            body = 0x454A50; accent = 0x2B2F34; // dark grey metal/polymer
        }

        // Capacity band on the baseplate: standard stays body-toned, the
        // extended sizes get progressively warmer bands.
        int stripe;
        if (blank) stripe = 0x7E858C;
        else if (cap >= 75) stripe = 0xA03A28;      // drum: rust red
        else if (cap >= 50) stripe = 0xC47A26;      // 50/60: amber
        else if (cap >= 35) stripe = 0x9A8A4E;      // 40: tan
        else stripe = accent;

        // Cartridge in the feed lips: NATO brass vs lacquered steel cases
        // (AK/9x39/12.7 families), copper-jacketed tips throughout.
        int caseColor, tipColor;
        if (AK.contains(fam) || fam.equals("vss") || fam.equals("ash12")) {
            caseColor = 0x66704E; tipColor = 0xB87333; // green-lacquer steel
        } else if (fam.equals("svd") || fam.equals("vpo101") || fam.equals("ak50")) {
            caseColor = 0x8A7A3E; tipColor = 0xC08A3E; // dull brass, rimmed
        } else {
            caseColor = 0xC9973F; tipColor = 0xB87333; // bright brass
        }

        // Follower: orange polymer on most modern magazines, plain steel
        // on AK/sniper steel bodies, light grey on the unpainted frame.
        int follower;
        if (blank) follower = 0x9AA0A6;
        else if (AK.contains(fam) || SNIPER.contains(fam)) follower = 0x6E7276;
        else follower = 0xC46A28;

        boolean window = fam.equals("g36") || fam.equals("aug") || fam.equals("p90");
        return new Shape(width, depth, length, curve, drum, pistol, body, accent,
                         straight, stripe, caseColor, tipColor, follower, window);
    }

    /**
     * Sideways spine offset at fraction {@code t} along the magazine
     * (0 = feed end, 1 = base). Straight until {@code straightFraction},
     * then sweeping to the full {@code curve} at the base.
     */
    public static double spineOffset(double curve, double straightFraction, double t) {
        double s = Math.max(0.0, Math.min(0.95, straightFraction));
        double u = Math.max(0.0, Math.min(1.0, (t - s) / (1.0 - s)));
        return curve * Math.pow(u, 1.45);
    }

    /** Spine tilt in degrees at {@code t}, for orienting each segment box. */
    public static double spineAngleDeg(double curve, double straightFraction,
                                       double length, double t) {
        double e = 0.01;
        double dx = spineOffset(curve, straightFraction, Math.min(1.0, t + e))
                  - spineOffset(curve, straightFraction, Math.max(0.0, t - e));
        double dy = length * (Math.min(1.0, t + e) - Math.max(0.0, t - e));
        return Math.toDegrees(Math.atan2(dx, Math.max(1e-6, dy)));
    }

    /** Length multiplier for a capacity (30-round = 1.0). */
    public static double lengthScale(int capacity) {
        int cap = Math.max(1, Math.min(1000, capacity));
        if (cap <= 7) return 0.68;
        if (cap <= 10) return 0.76;
        if (cap <= 17) return 0.86;
        if (cap <= 20) return 0.90;
        if (cap <= 30) return 1.00;
        if (cap <= 40) return 1.13;
        if (cap <= 50) return 1.22;
        if (cap <= 60) return 1.32;
        return 1.18;
    }

    /**
     * Fraction shown by the side witness strip. Checked magazines show the
     * exact fill; unchecked ones only show the same coarse buckets as the
     * tooltip/HUD, so the 3D model does not bypass the magazine check.
     * Empty is always exact (the tooltip shows 0 too).
     */
    public static double indicatorFraction(int count, int capacity, boolean checked) {
        int cap = Math.max(1, capacity);
        int n = Math.max(0, Math.min(cap, count));
        if (n == 0) return 0.0;
        double f = (double) n / cap;
        if (checked) return f;
        if (f < 0.34) return 1.0 / 3.0;
        if (f < 0.67) return 0.5;
        if (f < 0.99) return 2.0 / 3.0;
        return 1.0;
    }
}
