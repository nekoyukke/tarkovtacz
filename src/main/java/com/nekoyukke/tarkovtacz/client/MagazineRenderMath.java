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

    public record Shape(double width, double depth, double length, double curve,
                        boolean drum, boolean pistol, int bodyColor, int accentColor) {}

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

        double width, depth, length, curve;
        if (fam.equals("p90")) {
            // P90 magazines lie flat on top of the gun: wide, shallow, boxy.
            width = 0.72; depth = 0.30; length = 0.46; curve = 0.03;
        } else if (pistol) {
            width = 0.34; depth = 0.19; length = 0.60; curve = 0.07;
        } else if (fam.equals("mp5") || fam.equals("mp9") || fam.equals("pp2000")) {
            // 9mm stick magazines: slim and nearly straight.
            width = 0.36; depth = 0.20; length = 0.74; curve = 0.08;
        } else if (SMG.contains(fam)) {
            width = 0.39; depth = 0.21; length = 0.74; curve = 0.16;
        } else if (SNIPER.contains(fam)) {
            width = 0.43; depth = 0.24; length = 0.64; curve = 0.13;
        } else if (AK.contains(fam)) {
            width = 0.46; depth = 0.24; length = 0.80; curve = 0.34;
        } else if (STRAIGHT.contains(fam)) {
            width = 0.45; depth = 0.24; length = 0.78; curve = 0.14;
        } else {
            // STANAG and unknown/generic rifle magazines.
            width = 0.46; depth = 0.24; length = 0.78; curve = 0.25;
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
        return new Shape(width, depth, length, curve, drum, pistol, body, accent);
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
