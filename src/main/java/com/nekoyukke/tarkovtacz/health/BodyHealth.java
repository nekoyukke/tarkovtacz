package com.nekoyukke.tarkovtacz.health;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.player.Player;

import java.util.Random;

/**
 * Tarkov-style per-part health. Pure state + logic (no events, no config);
 * the parent decides when damage/healing happens and what lethal means
 * (kill the player, etc.). Not thread-safe: server thread only.
 *
 * Persistence: one CompoundTag under player persistentData key
 * {@link #KEY}. {@link #load(Player)} returns a fresh full-health body when
 * nothing is stored yet (and does not write); {@link #save(Player, BodyHealth)}
 * writes it back. Note Forge copies persistentData on respawn clone in some
 * paths — the parent should {@link #clear(Player)} / reset on death clone
 * if a fresh body on respawn is wanted.
 */
public final class BodyHealth {
    public static final String KEY = "tarkovtacz_body";
    private static final int MAX_PAINKILLER_TICKS = 20 * 60 * 60; // 1h sanity cap

    public enum Part {
        HEAD("head", 35),
        THORAX("thorax", 85),
        STOMACH("stomach", 70),
        ARM_L("arm_l", 60),
        ARM_R("arm_r", 60),
        LEG_L("leg_l", 65),
        LEG_R("leg_r", 65);

        public final String id;
        public final float maxHp;
        Part(String id, float maxHp) { this.id = id; this.maxHp = maxHp; }
        public boolean isLimb() { return this != HEAD && this != THORAX && this != STOMACH; }
        public boolean isLeg() { return this == LEG_L || this == LEG_R; }
        public boolean isArm() { return this == ARM_L || this == ARM_R; }
        /** Vital parts: reaching 0 here is lethal. */
        public boolean isVital() { return this == HEAD || this == THORAX; }
        public String langKey() { return "part.tarkovtacz." + id; }
        public static Part byId(String id) {
            if (id != null) for (Part p : values()) if (p.id.equals(id)) return p;
            return null;
        }
    }

    public enum DamageKind { GUNSHOT, MELEE, FALL, EXPLOSION, OTHER }

    /** appliedToPart: HP removed from the named part; spread: overflow HP
     *  distributed to the other parts; lethal: head or thorax is at 0. */
    public record DamageResult(Part part, float appliedToPart, float spread, boolean lethal) {}

    /** part is null when nothing could be healed. */
    public record HealResult(Part part, float healed) {}

    public enum BleedLevel { NONE, LIGHT, HEAVY }

    private final float[] hp = new float[Part.values().length];
    private final float[] maxCap = new float[Part.values().length];
    private final int[] bleedLevel = new int[Part.values().length]; // 0 none, 1 light, 2 heavy
    private final int[] freshWoundTicks = new int[Part.values().length];
    private final boolean[] fractured = new boolean[Part.values().length];
    private int painkillerTicks;
    /** Head/thorax destroyed by direct damage (EFT: bleeding them to 0
     *  does not kill until further damage lands). */
    private boolean lethalState;

    public BodyHealth() { reset(); }

    public void reset() {
        for (Part p : Part.values()) {
            hp[p.ordinal()] = p.maxHp;
            maxCap[p.ordinal()] = p.maxHp;
            bleedLevel[p.ordinal()] = 0;
            freshWoundTicks[p.ordinal()] = 0;
            fractured[p.ordinal()] = false;
        }
        painkillerTicks = 0;
        lethalState = false;
    }

    // ---------- accessors ----------
    public float hp(Part p) { return hp[p.ordinal()]; }
    /** Current max HP cap (surgery lowers it, EFT-style). */
    public float maxHp(Part p) { return maxCap[p.ordinal()]; }
    public void setHp(Part p, float v) { hp[p.ordinal()] = clampHp(p, v); }
    public boolean isBlackedOut(Part p) { return hp[p.ordinal()] <= 0; }
    /** Lethal state: head/thorax destroyed by direct damage, or total HP
     *  exhausted. Bleeding head/thorax to 0 alone is NOT lethal (EFT). */
    public boolean isLethal() { return lethalState; }
    public float totalHp() { float t = 0; for (float v : hp) t += v; return t; }
    public static float maxTotalHp() {
        float t = 0; for (Part p : Part.values()) t += p.maxHp; return t; // 440
    }
    public boolean isBleeding(Part p) { return bleedLevel[p.ordinal()] > 0; }
    public BleedLevel bleedLevel(Part p) {
        return bleedLevel[p.ordinal()] >= 2 ? BleedLevel.HEAVY
            : bleedLevel[p.ordinal()] == 1 ? BleedLevel.LIGHT : BleedLevel.NONE;
    }
    public boolean anyBleeding() { for (int b : bleedLevel) if (b > 0) return true; return false; }
    public boolean anyHeavyBleeding() { for (int b : bleedLevel) if (b >= 2) return true; return false; }
    public int bleedingCount() { int n = 0; for (int b : bleedLevel) if (b > 0) n++; return n; }
    public boolean hasFreshWound(Part p) { return freshWoundTicks[p.ordinal()] > 0; }
    /** Pain state (EFT): fracture / blacked limb or stomach / heavy bleed
     *  without painkillers. Drives sprint lock + HUD. */
    public boolean inPain() {
        if (painkillerActive()) return false;
        if (anyFracture() || anyHeavyBleeding() || isBlackedOut(Part.STOMACH)) return true;
        for (Part p : Part.values()) if (p.isLimb() && isBlackedOut(p)) return true;
        return false;
    }
    public boolean isFractured(Part p) { return p.isLimb() && fractured[p.ordinal()]; }
    public boolean anyFracture() {
        for (Part p : Part.values()) if (isFractured(p)) return true;
        return false;
    }
    public int painkillerTicks() { return painkillerTicks; }
    public boolean painkillerActive() { return painkillerTicks > 0; }

    private float clampHp(Part p, float v) {
        return Float.isNaN(v) ? maxCap[p.ordinal()]
            : Math.max(0, Math.min(maxCap[p.ordinal()], v));
    }
    /** EFT blacked-part damage distribution multiplier (classic values):
     *  arms 0.7, legs 1.0, stomach 1.5. Config can override per kind. */
    public static double defaultSpreadMultiplier(Part p) {
        if (p == null) return 1.0;
        if (p.isArm()) return 0.7;
        if (p.isLeg()) return 1.0;
        if (p == Part.STOMACH) return 1.5;
        return 1.0;
    }
    /** Fall fracture chance from vanilla fall damage (HP): nothing for
     *  small drops, rising with height. dmg 5 -> ~22%, 10 -> ~67%. */
    public static double fallFractureChance(double fallDamageHp, double threshold, double slope) {
        if (Double.isNaN(fallDamageHp) || fallDamageHp <= threshold) return 0;
        return Math.max(0, Math.min(0.95, (fallDamageHp - threshold) * slope));
    }
    private static float sanitizeAmount(float v) {
        return Float.isNaN(v) || v < 0 ? 0 : Math.min(v, 100_000f);
    }

    // ---------- damage ----------
    /**
     * Apply damage to one part. Overflow past 0 (or all of it, when the part
     * is already blacked out) spreads over the other parts in proportion to
     * their max HP, each clamped at 0; excess beyond that is lost.
     * Does not set bleeding/fracture — see the overload with chances.
     */
    public DamageResult applyDamage(Part part, float amount) {
        return applyDamage(part, amount, defaultSpreadMultiplier(part));
    }

    /**
     * Direct damage to one part. Overflow past 0 (or all of it when the
     * part is already blacked) spreads over the other parts scaled by
     * spreadMultiplier (EFT: arm 0.7 / leg 1.0 / stomach 1.5), in
     * proportion to their max HP. Directly destroying head/thorax (or
     * hitting them while blacked, or spread destroying them) is lethal.
     */
    public DamageResult applyDamage(Part part, float amount, double spreadMultiplier) {
        float amt = sanitizeAmount(amount);
        if (part == null || amt <= 0) return new DamageResult(part, 0, 0, isLethal());
        if (part.isVital() && isBlackedOut(part)) lethalState = true;
        float applied = Math.min(hp[part.ordinal()], amt);
        hp[part.ordinal()] -= applied;
        if (part.isVital() && isBlackedOut(part)) lethalState = true;
        float overflow = amt - applied;
        float spread = 0;
        if (overflow > 0) {
            double mul = Double.isNaN(spreadMultiplier) ? 1.0
                : Math.max(0, Math.min(5, spreadMultiplier));
            float pool = (float) (overflow * mul);
            float othersMax = 0;
            for (Part p : Part.values()) if (p != part) othersMax += p.maxHp;
            for (Part p : Part.values()) {
                if (p == part) continue;
                float share = pool * (p.maxHp / othersMax);
                float removed = Math.min(hp[p.ordinal()], share);
                hp[p.ordinal()] -= removed;
                spread += removed;
                if (p.isVital() && isBlackedOut(p)) lethalState = true;
            }
        }
        for (Part limb : Part.values())
            if (limb.isLimb() && isBlackedOut(limb)) fractured[limb.ordinal()] = true;
        if (totalHp() <= 0) lethalState = true;
        return new DamageResult(part, applied, spread, isLethal());
    }

    /**
     * One bleeding tick (EFT): every non-blacked part loses HP per active
     * bleed. Head/thorax reaching 0 from bleeding does NOT kill by itself;
     * death comes when total HP is exhausted (or further direct damage).
     * Rates are HP per tick-call per part. Returns lethal.
     */
    /** HP drained per bleed tick at these rates (0 = no drain). */
    public float bleedDrain(float lightRate, float heavyRate) {
        float drain = 0;
        for (Part p : Part.values()) {
            if (bleedLevel[p.ordinal()] == 1) drain += Math.max(0, lightRate);
            else if (bleedLevel[p.ordinal()] >= 2) drain += Math.max(0, heavyRate);
        }
        return drain;
    }
    public boolean applyBleedTick(float lightRate, float heavyRate) {
        float drain = bleedDrain(lightRate, heavyRate);
        if (drain <= 0) return isLethal();
        for (Part p : Part.values()) {
            if (isBlackedOut(p)) continue;
            hp[p.ordinal()] = Math.max(0, hp[p.ordinal()] - drain);
            if (p.isLimb() && isBlackedOut(p)) fractured[p.ordinal()] = true;
        }
        if (totalHp() <= 0) lethalState = true;
        return isLethal();
    }

    /**
     * Damage sources handled exactly as vanilla, with no limb effect at
     * all (v1.4.2): poison stops at 1 HP and never kills, starvation
     * stops at the difficulty floor (and kills on hard) — all through
     * vanilla HP only, so parts never black out or turn lethal from them.
     */
    public static boolean isVanillaOnlyDamage(String msgId) {
        return "poison".equals(msgId) || "starve".equals(msgId);
    }

    /**
     * Whole-body damage (environment: fire, drowning, suffocation, wither):
     * distributed over all parts by max HP instead of concentrating on the
     * thorax. vitalFloor > 0 keeps head/thorax at or above it, for hits
     * the player's vanilla HP survives. Poison/starvation never reach
     * here — see {@link #isVanillaOnlyDamage(String)}.
     */
    public DamageResult applyDamageSpread(float amount, float vitalFloor) {
        float amt = sanitizeAmount(amount);
        if (amt <= 0) return new DamageResult(null, 0, 0, isLethal());
        float totalMax = maxTotalHp();
        float applied = 0;
        for (Part part : Part.values()) {
            float share = amt * (part.maxHp / totalMax);
            float floor = part.isVital() ? Math.max(0, vitalFloor) : 0;
            float removed = Math.max(0, Math.min(share, hp[part.ordinal()] - floor));
            hp[part.ordinal()] -= removed;
            applied += removed;
            if (part.isLimb() && isBlackedOut(part)) fractured[part.ordinal()] = true;
            if (part.isVital() && isBlackedOut(part) && vitalFloor <= 0) lethalState = true;
        }
        if (totalHp() <= 0) lethalState = true;
        return new DamageResult(null, applied, 0, isLethal());
    }

    /** Damage left after absorption hearts soak their share (C8). Pure. */
    public static float effectiveAfterAbsorption(float amount, float absorption) {
        if (Float.isNaN(amount) || amount <= 0) return 0;
        float soak = Float.isNaN(absorption) ? 0 : Math.max(0, absorption);
        return Math.max(0, amount - soak);
    }

    /** Config-disable rescue: vital parts back to at least 1 HP. */
    public boolean restoreVitalFloor() {
        boolean changed = false;
        for (Part part : Part.values())
            if (part.isVital() && hp[part.ordinal()] < 1f) { hp[part.ordinal()] = 1f; changed = true; }
        if (lethalState && !isBlackedOut(Part.HEAD) && !isBlackedOut(Part.THORAX)) {
            lethalState = false; changed = true;
        }
        return changed;
    }

    /**
     * Totem of undying rescue (v1.4.2): partial heal only, never full.
     * Each part is raised to at least the given fraction of its max HP
     * (vital parts use vitalFraction, the rest otherFraction); parts
     * already above their floor are untouched. Bleeding and fractures
     * remain. Vital parts always end at >= 1 HP so the lethal state
     * cannot immediately re-trigger. Returns true if anything changed.
     */
    public boolean totemPartialHeal(double vitalFraction, double otherFraction) {
        double vf = Double.isNaN(vitalFraction) ? 0.25 : Math.max(0, Math.min(1, vitalFraction));
        double of = Double.isNaN(otherFraction) ? 0.10 : Math.max(0, Math.min(1, otherFraction));
        boolean changed = false;
        for (Part part : Part.values()) {
            float floor = (float) (maxCap[part.ordinal()] * (part.isVital() ? vf : of));
            if (part.isVital()) floor = Math.max(1f, floor);
            if (hp[part.ordinal()] < floor) { hp[part.ordinal()] = floor; changed = true; }
        }
        if (lethalState && hp[Part.HEAD.ordinal()] >= 1f && hp[Part.THORAX.ordinal()] >= 1f) {
            lethalState = false; changed = true;
        }
        return changed;
    }

    /**
     * applyDamage + status rolls. Bleeding can start on any part; fracture
     * only on limbs. Chances are 0..1, supplied by the parent from config.
     * A blacked-out limb always counts as fractured.
     */
    public DamageResult applyDamage(Part part, float amount, DamageKind kind, Random rng,
                                    double bleedChance, double fractureChance) {
        return applyDamage(part, amount, kind, rng, bleedChance, fractureChance, 0.4,
            defaultSpreadMultiplier(part));
    }

    /**
     * applyDamage + status rolls. Bleeding: light, or heavy with
     * heavyChance of bleeds (gunshots mainly; caller scales by kind).
     * Fresh wounds re-bleed more easily (chance x1.5, EFT). Fracture
     * only on limbs; a blacked-out limb always counts as fractured.
     */
    /** Status-roll gate (v1.7.0): hits below the threshold never roll.
     *  Threshold <= 0 means every positive hit rolls (legacy behavior). */
    public static boolean rollAllowed(float amount, double minDamage) {
        if (!(amount > 0)) return false;
        if (Double.isNaN(minDamage) || minDamage <= 0) return true;
        return amount >= minDamage;
    }
    public DamageResult applyDamage(Part part, float amount, DamageKind kind, Random rng,
                                    double bleedChance, double fractureChance,
                                    double heavyChance, double spreadMultiplier) {
        return applyDamage(part, amount, kind, rng, bleedChance, fractureChance,
            heavyChance, spreadMultiplier, 0, 0);
    }
    /** As above, with bleed/fracture minimum-damage thresholds (limb HP). */
    public DamageResult applyDamage(Part part, float amount, DamageKind kind, Random rng,
                                    double bleedChance, double fractureChance,
                                    double heavyChance, double spreadMultiplier,
                                    double bleedMinDamage, double fractureMinDamage) {
        DamageResult r = applyDamage(part, amount, spreadMultiplier);
        if (part != null && amount > 0 && rng != null) {
            if (rollAllowed(amount, bleedMinDamage)) {
                double bc = bleedChance * (hasFreshWound(part) ? 1.5 : 1.0);
                if (rng.nextDouble() < bc) {
                    int level = rng.nextDouble() < heavyChance ? 2 : 1;
                    if (level > bleedLevel[part.ordinal()]) bleedLevel[part.ordinal()] = level;
                }
            }
            if (part.isLimb() && rollAllowed(amount, fractureMinDamage)
                    && rng.nextDouble() < fractureChance) fractured[part.ordinal()] = true;
        }
        if (part != null && part.isLimb() && isBlackedOut(part)) fractured[part.ordinal()] = true;
        return r;
    }

    // ---------- healing / treatment ----------
    /**
     * Heal one part. Blacked-out parts (0 HP) cannot be healed by ordinary
     * meds (Tarkov rule; a future surgery kit can setHp directly).
     * Returns the HP actually restored.
     */
    public float heal(Part part, float amount) {
        if (part == null || isBlackedOut(part)) return 0;
        float amt = sanitizeAmount(amount);
        float healed = Math.min(maxCap[part.ordinal()] - hp[part.ordinal()], amt);
        hp[part.ordinal()] += healed;
        return healed;
    }

    /**
     * Heal the most-damaged healable part first; overflow continues into
     * the next most-damaged parts instead of vanishing (vanilla regen /
     * medkit). HealResult.part is the first part healed.
     */
    public HealResult healMostDamaged(float amount) {
        float remaining = sanitizeAmount(amount);
        Part first = null;
        float total = 0;
        while (remaining > 0) {
            Part best = null;
            float bestMissing = 0;
            for (Part p : Part.values()) {
                if (isBlackedOut(p)) continue;
                float missing = maxCap[p.ordinal()] - hp[p.ordinal()];
                if (missing > bestMissing) { bestMissing = missing; best = p; }
            }
            if (best == null) break;
            float healed = heal(best, remaining);
            if (healed <= 0) break;
            if (first == null) first = best;
            total += healed;
            remaining -= healed;
        }
        return new HealResult(first, total);
    }

    /** True when some part is damaged but still healable (medkit usability). */
    public boolean hasHealableDamage() {
        for (Part p : Part.values())
            if (!isBlackedOut(p) && hp[p.ordinal()] < maxCap[p.ordinal()]) return true;
        return false;
    }

    /** Stop bleeding on a part. Stopping a heavy bleed leaves a fresh
     *  wound (EFT: re-bleeds more easily for a while). */
    public boolean stopBleeding(Part part) {
        if (part == null || bleedLevel[part.ordinal()] <= 0) return false;
        if (bleedLevel[part.ordinal()] >= 2) freshWoundTicks[part.ordinal()] = 9600; // 480s
        bleedLevel[part.ordinal()] = 0;
        return true;
    }

    public int stopAllBleeding() {
        int n = bleedingCount();
        for (Part p : Part.values()) stopBleeding(p);
        return n;
    }

    /** Bleeding part to treat first (heaviest, then thorax-first order).
     *  maxLevel 1 = bandage (light only), 2 = tourniquet (heavy only
     *  when heavyOnly). Returns null when nothing matches. */
    public Part worstBleedingPart(int maxLevel, boolean heavyOnly) {
        Part[] order = {Part.THORAX, Part.STOMACH, Part.HEAD, Part.LEG_L, Part.LEG_R, Part.ARM_L, Part.ARM_R};
        for (int level = 2; level >= 1; level--) {
            if (level > maxLevel) continue;
            if (heavyOnly && level < 2) continue;
            for (Part p : order) if (bleedLevel[p.ordinal()] == level) return p;
        }
        return null;
    }

    public Part worstBleedingPart() { return worstBleedingPart(2, false); }
    public boolean anyLightBleeding() {
        for (int b : bleedLevel) if (b == 1) return true;
        return false;
    }

    public void setBleeding(Part part, boolean v) {
        if (part != null) bleedLevel[part.ordinal()] = v ? Math.max(1, bleedLevel[part.ordinal()]) : 0;
    }
    public void setBleedLevel(Part part, BleedLevel level) {
        if (part != null) bleedLevel[part.ordinal()] = level == null ? 0 : level.ordinal();
    }

    /** Count fresh-wound timers down. */
    public void tickFreshWounds(int ticks) {
        if (ticks <= 0) return;
        for (int i = 0; i < freshWoundTicks.length; i++)
            freshWoundTicks[i] = Math.max(0, freshWoundTicks[i] - ticks);
    }

    /**
     * Surgery (CMS, EFT): restore a blacked limb/stomach to 1 HP with its
     * max HP cap reduced to capFraction of the original max (CMS rolls
     * 25-45%). Re-operating the same part reduces the cap further.
     * Head/thorax cannot be operated. Fracture/bleeding remain.
     * Returns the new cap, or -1 when not operable.
     */
    public float surgery(Part part, double capFraction) {
        if (part == null || part.isVital() || !isBlackedOut(part)) return -1;
        double frac = Double.isNaN(capFraction) ? 0.35 : Math.max(0.05, Math.min(1, capFraction));
        float cap;
        if (maxCap[part.ordinal()] >= part.maxHp * 0.99f) cap = (float) (part.maxHp * frac);
        else cap = maxCap[part.ordinal()] * 0.8f; // repeat surgery stacks (EFT)
        maxCap[part.ordinal()] = Math.max(1f, cap);
        hp[part.ordinal()] = 1f;
        return maxCap[part.ordinal()];
    }

    /** Blacked part a surgery kit should treat first: stomach, legs, arms. */
    public Part firstBlackedOperablePart() {
        Part[] order = {Part.STOMACH, Part.LEG_L, Part.LEG_R, Part.ARM_L, Part.ARM_R};
        for (Part p : order) if (isBlackedOut(p)) return p;
        return null;
    }

    /** A splint can treat this fracture (blacked-out limbs cannot). */
    public boolean hasSplintableFracture() {
        for (Part p : Part.values())
            if (isFractured(p) && !isBlackedOut(p)) return true;
        return false;
    }

    public boolean healFracture(Part part) {
        if (part == null || !isFractured(part) || isBlackedOut(part)) return false;
        fractured[part.ordinal()] = false;
        return true;
    }

    public int healAllFractures() {
        int n = 0;
        for (Part p : Part.values()) if (healFracture(p)) n++;
        return n;
    }

    /** Splintable fractured part first: legs before arms, blacked skipped. */
    public Part firstFracturedPart() {
        Part[] order = {Part.LEG_L, Part.LEG_R, Part.ARM_L, Part.ARM_R};
        for (Part p : order) if (isFractured(p) && !isBlackedOut(p)) return p;
        return null;
    }

    public void setFractured(Part part, boolean v) {
        if (part != null && part.isLimb()) fractured[part.ordinal()] = v;
    }

    /** Refresh painkiller to at least the given duration. Returns remaining ticks. */
    public int applyPainkiller(int ticks) {
        painkillerTicks = Math.max(painkillerTicks, Math.max(0, Math.min(MAX_PAINKILLER_TICKS, ticks)));
        return painkillerTicks;
    }

    public void clearPainkiller() { painkillerTicks = 0; }

    /** Count the painkiller down one tick. Returns true while still active after the tick. */
    public boolean tickPainkiller() { return tickPainkiller(1); }

    /** Count the painkiller down N ticks (for throttled tick handlers). */
    public boolean tickPainkiller(int ticks) {
        if (ticks > 0) painkillerTicks = Math.max(0, painkillerTicks - ticks);
        return painkillerTicks > 0;
    }

    // ---------- derived penalties (pure reads of state) ----------
    /**
     * Movement multiplier from leg/stomach state: fractured/blacked leg
     * -45% each (EFT), blacked stomach -15%; floor 0.2.
     * Painkiller suppresses fracture/blacked penalties entirely.
     */
    public double limbSpeedMultiplier() {
        if (painkillerActive()) return 1.0;
        double mul = 1.0;
        for (Part p : new Part[]{Part.LEG_L, Part.LEG_R})
            if (isBlackedOut(p) || isFractured(p)) mul *= 0.55; // EFT: -45% per leg
        if (isBlackedOut(Part.STOMACH)) mul *= 0.85;
        return Math.max(0.2, mul);
    }

    public boolean isLimping() {
        return !painkillerActive()
            && (isFractured(Part.LEG_L) || isFractured(Part.LEG_R)
                || isBlackedOut(Part.LEG_L) || isBlackedOut(Part.LEG_R));
    }

    /**
     * Aim-sway / handling multiplier (>=1 = worse): fractured arm +50% each,
     * blacked arm +100% each. Painkiller suppresses it.
     */
    public double aimSwayMultiplier() {
        if (painkillerActive()) return 1.0;
        double mul = 1.0;
        for (Part p : new Part[]{Part.ARM_L, Part.ARM_R}) {
            if (isBlackedOut(p)) mul += 1.0;
            else if (isFractured(p)) mul += 0.5;
        }
        return mul;
    }

    // ---------- hit-part estimation (pure) ----------
    /**
     * Estimate which part was hit. relHeight is hit height within the body,
     * 0 = feet, 1 = top of head (clamped; NaN treated as 0.6).
     * FALL always lands on a leg (rng picks the side; null rng = left).
     * EXPLOSION ignores height: weighted roll head .08 / thorax .30 /
     * stomach .22 / arm .10 each / leg .10 each.
     * GUNSHOT/MELEE use height bands (>=.88 head, >=.60 thorax, >=.42
     * stomach, else legs) with an arm roll inside the torso bands
     * (gunshot 25%, melee 40%) since height alone cannot separate arm from
     * torso. OTHER uses the bands with no arm roll. Null rng = deterministic
     * bands, left side.
     */
    public static Part estimatePart(double relHeight, DamageKind kind, Random rng) {
        if (kind == null) kind = DamageKind.OTHER;
        if (kind == DamageKind.FALL)
            return rng != null && rng.nextBoolean() ? Part.LEG_R : Part.LEG_L;
        if (kind == DamageKind.MELEE) {
            // Attacker eye height / victim height is ~0.9 for same-size
            // fighters, which put nearly every melee hit in the head band.
            // Melee uses a weighted roll instead of height.
            double roll = rng == null ? 0.5 : rng.nextDouble();
            if (roll < 0.10) return Part.HEAD;
            if (roll < 0.40) return Part.THORAX;
            if (roll < 0.60) return Part.STOMACH;
            if (roll < 0.75) return Part.ARM_L;
            if (roll < 0.90) return Part.ARM_R;
            if (roll < 0.95) return Part.LEG_L;
            return Part.LEG_R;
        }
        if (kind == DamageKind.EXPLOSION) {
            double roll = rng == null ? 0.5 : rng.nextDouble();
            if (roll < 0.08) return Part.HEAD;
            if (roll < 0.38) return Part.THORAX;
            if (roll < 0.60) return Part.STOMACH;
            if (roll < 0.70) return Part.ARM_L;
            if (roll < 0.80) return Part.ARM_R;
            if (roll < 0.90) return Part.LEG_L;
            return Part.LEG_R;
        }
        double h = Double.isNaN(relHeight) ? 0.6 : Math.max(0, Math.min(1, relHeight));
        if (h >= 0.88) return Part.HEAD;
        if (h >= 0.42) {
            Part torso = h >= 0.60 ? Part.THORAX : Part.STOMACH;
            double armChance = kind == DamageKind.GUNSHOT ? 0.25 : 0;
            if (rng != null && armChance > 0 && rng.nextDouble() < armChance)
                return rng.nextBoolean() ? Part.ARM_R : Part.ARM_L;
            return torso;
        }
        return rng != null && rng.nextBoolean() ? Part.LEG_R : Part.LEG_L;
    }

    // ---------- NBT ----------
    public CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putInt("v", 2);
        CompoundTag hpTag = new CompoundTag();
        CompoundTag capTag = new CompoundTag();
        CompoundTag bleedTag = new CompoundTag();
        CompoundTag fracTag = new CompoundTag();
        CompoundTag freshTag = new CompoundTag();
        for (Part p : Part.values()) {
            hpTag.putFloat(p.id, hp[p.ordinal()]);
            if (maxCap[p.ordinal()] < p.maxHp) capTag.putFloat(p.id, maxCap[p.ordinal()]);
            if (bleedLevel[p.ordinal()] > 0) bleedTag.putInt(p.id, bleedLevel[p.ordinal()]);
            if (fractured[p.ordinal()]) fracTag.putBoolean(p.id, true);
            if (freshWoundTicks[p.ordinal()] > 0) freshTag.putInt(p.id, freshWoundTicks[p.ordinal()]);
        }
        tag.put("hp", hpTag);
        tag.put("cap", capTag);
        tag.put("bleed", bleedTag);
        tag.put("frac", fracTag);
        tag.put("fresh", freshTag);
        tag.putInt("pain", painkillerTicks);
        tag.putBoolean("lethal", lethalState);
        return tag;
    }

    /** Missing/partial data defaults to full health per part. v1 saves
     *  (boolean bleed) migrate to light bleeding. */
    public static BodyHealth load(CompoundTag tag) {
        BodyHealth body = new BodyHealth();
        if (tag == null || tag.isEmpty()) return body;
        CompoundTag hpTag = tag.getCompound("hp");
        CompoundTag capTag = tag.getCompound("cap");
        CompoundTag bleedTag = tag.getCompound("bleed");
        CompoundTag fracTag = tag.getCompound("frac");
        CompoundTag freshTag = tag.getCompound("fresh");
        for (Part p : Part.values()) {
            if (capTag.contains(p.id, Tag.TAG_FLOAT) || capTag.contains(p.id, Tag.TAG_DOUBLE)
                    || capTag.contains(p.id, Tag.TAG_INT)) {
                float cap = capTag.getFloat(p.id);
                if (!Float.isNaN(cap)) body.maxCap[p.ordinal()] =
                    Math.max(1f, Math.min(p.maxHp, cap));
            }
            if (hpTag.contains(p.id, Tag.TAG_FLOAT) || hpTag.contains(p.id, Tag.TAG_DOUBLE)
                    || hpTag.contains(p.id, Tag.TAG_INT))
                body.hp[p.ordinal()] = body.clampHp(p, hpTag.getFloat(p.id));
            if (bleedTag.contains(p.id, Tag.TAG_INT))
                body.bleedLevel[p.ordinal()] = Math.max(0, Math.min(2, bleedTag.getInt(p.id)));
            else if (bleedTag.getBoolean(p.id))
                body.bleedLevel[p.ordinal()] = 1; // v1 migration: light
            body.fractured[p.ordinal()] = p.isLimb() && fracTag.getBoolean(p.id);
            body.freshWoundTicks[p.ordinal()] =
                Math.max(0, Math.min(9600, freshTag.getInt(p.id)));
        }
        body.painkillerTicks = Math.max(0, Math.min(MAX_PAINKILLER_TICKS, tag.getInt("pain")));
        body.lethalState = tag.getBoolean("lethal");
        return body;
    }

    // ---------- player persistentData helpers ----------
    // Entity#getPersistentData is a Forge-added method absent from plain
    // Mojang mappings; reflective access compiles and runs in both
    // environments (same approach as Events.persistentData).
    private static java.lang.reflect.Method persistentDataMethod;
    private static CompoundTag persistentData(Player p) {
        try {
            if (persistentDataMethod == null)
                persistentDataMethod = p.getClass().getMethod("getPersistentData");
            return (CompoundTag) persistentDataMethod.invoke(p);
        } catch (Exception ex) { throw new IllegalStateException("getPersistentData unavailable", ex); }
    }

    /** Stored body, or a fresh full-health body when none is stored. Does not write. */
    public static BodyHealth load(Player player) {
        CompoundTag data = persistentData(player);
        return data.contains(KEY, Tag.TAG_COMPOUND) ? load(data.getCompound(KEY)) : new BodyHealth();
    }

    public static void save(Player player, BodyHealth body) {
        persistentData(player).put(KEY, body.save());
    }

    public static void clear(Player player) {
        persistentData(player).remove(KEY);
    }

    /** True when a body tag is already stored for this player. */
    public static boolean hasStored(Player player) {
        return persistentData(player).contains(KEY, Tag.TAG_COMPOUND);
    }
}
