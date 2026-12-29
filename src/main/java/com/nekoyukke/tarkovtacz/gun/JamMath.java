package com.nekoyukke.tarkovtacz.gun;

import java.util.Random;

/** Pure jam probability / type logic for unit tests. */
public final class JamMath {
    private JamMath() {}
    public enum JamType { MISFIRE(20), FEED(40), EJECT(30), STUCK(80);
        public final int clearTicks; JamType(int t) { clearTicks = t; } }
    public static double chance(double base, double condFactor, double heatFactor,
                                double condition, double heat, double magCondition,
                                AmmoType type, int magCapacity, double profileMul) {
        double jamMul = switch (type) { case SUBSONIC -> 0.6; case HP -> 1.3; case AP -> 1.1; default -> 1.0; };
        return chance(base, condFactor, heatFactor, condition, heat, magCondition, jamMul, magCapacity, profileMul);
    }
    public static double chance(double base, double condFactor, double heatFactor,
                                double condition, double heat, double magCondition,
                                double ammoJamMul, int magCapacity, double profileMul) {
        double cond = sanitize(condition, 100);
        double worn = (100 - cond) / 100.0;
        double p = base + condFactor * worn * worn + heatFactor * (sanitize(heat, 0) / 100.0);
        double magWorn = (100 - sanitize(magCondition, 100)) / 100.0;
        p += 0.01 * magWorn * magWorn;
        p *= Double.isNaN(ammoJamMul) ? 1.0 : Math.max(0, ammoJamMul);
        if (magCapacity >= 60) p *= 1.5; else if (magCapacity >= 40) p *= 1.2;
        double mul = Double.isNaN(profileMul) ? 1.0 : profileMul;
        double out = p * mul;
        return Double.isNaN(out) ? 0 : Math.max(0, Math.min(0.5, out));
    }
    static double sanitize(double v, double fallback) {
        return Double.isNaN(v) || Double.isInfinite(v) ? fallback : Math.max(0, Math.min(100, v));
    }
    public static JamType pickType(Random rnd, double heat, double magCondition) {
        heat = sanitize(heat, 0); magCondition = sanitize(magCondition, 100);
        double feedW = 1 + (100 - magCondition) / 25.0;
        double ejectW = 1 + heat / 40.0;
        double stuckW = heat > 70 ? 1.5 : 0.3;
        double total = 2 + feedW + ejectW + stuckW;
        double roll = rnd.nextDouble() * total;
        if (roll < 2) return JamType.MISFIRE;
        if (roll < 2 + feedW) return JamType.FEED;
        if (roll < 2 + feedW + ejectW) return JamType.EJECT;
        return JamType.STUCK;
    }
}
