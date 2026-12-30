package com.nekoyukke.tarkovtacz;

import net.minecraftforge.common.ForgeConfigSpec;
import java.util.List;

public final class Config {
    public static final ForgeConfigSpec SPEC;
    public static final ForgeConfigSpec.BooleanValue ENABLE_GRID, ENABLE_AMMO_TYPES, ENABLE_JAM, ENABLE_MAGAZINES, APPLY_TO_MOBS, STARTER_MAGAZINE;
    public static final ForgeConfigSpec.BooleanValue SECURE_POUCH_KEEP, DROP_OLD_MAG_IF_FULL, DISABLE_EXTENDED_MAG_ATTACHMENT, MAG_FALLBACK_LOOSE;
    public static final ForgeConfigSpec.DoubleValue JAM_BASE, JAM_CONDITION_FACTOR, JAM_HEAT_FACTOR, CONDITION_WEAR, HEAT_PER_SHOT;
    public static final ForgeConfigSpec.DoubleValue DMG_AP, DMG_HP, DMG_TRACER, DMG_SUBSONIC, DMG_CAP;
    public static final ForgeConfigSpec.DoubleValue AMMO_DAMAGE_MUL, PEN_CURVE_STEEPNESS, ARMOR_RATING_PER_POINT, MIN_PEN_FACTOR, VELOCITY_FALLOFF;
    public static final ForgeConfigSpec.BooleanValue LEGACY_CRAFTING_RECIPES;
    public static final ForgeConfigSpec.IntValue PACK_TICKS_PER_ROUND, DROPPED_MAG_PICKUP_DELAY;
    public static final ForgeConfigSpec.DoubleValue FAST_RELOAD_FACTOR, DROPPED_MAG_CONDITION_DAMAGE;
    public static final ForgeConfigSpec.ConfigValue<List<? extends String>> PROFILES, SIZE_OVERRIDES, FAMILY_CAPS;
    /** Client-only spec (tarkovtacz-client.toml). */
    public static final ForgeConfigSpec CLIENT_SPEC;
    public static final ForgeConfigSpec.BooleanValue DISABLE_ARCANA_AMMO_SWITCH_UI;
    public static final ForgeConfigSpec.BooleanValue HIDE_TACZ_GUN_HUD;

    static {
        ForgeConfigSpec.Builder cb = new ForgeConfigSpec.Builder();
        cb.push("arcana");
        DISABLE_ARCANA_AMMO_SWITCH_UI = cb.comment(
            "Unbind TacZ:Arcana's ammo-switch key on this client so its switch wheel cannot open;",
            "ammo type is then managed only by this mod's magazines (selection is written back on magazine swap).",
            "The original key is remembered and restored when this is set to false.",
            "Client-side only: it does not stop switches from scripts or other clients.")
            .define("disableArcanaAmmoSwitchUi", true);
        cb.pop();
        cb.push("hud");
        HIDE_TACZ_GUN_HUD = cb.comment(
            "Hide TaCZ's own gun HUD overlay (tacz:tac_gun_hud_overlay: exact current/inventory ammo count,",
            "gun icon and fire-mode icon) on this client, so the remaining-ammo display is this mod's",
            "magazine-check based one (approximate until checked, exact after). Fire mode is shown in",
            "this mod's HUD instead. Crosshair, heat bar, kill amount and interact text are separate",
            "TaCZ overlays and stay visible. Set to false to bring TaCZ's HUD back.",
            "(TaCZ also has its own client option render.GunHUDEnable; this toggle does not modify it.)")
            .define("hideTaczGunHud", true);
        cb.pop();
        CLIENT_SPEC = cb.build();
    }

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();
        b.push("systems");
        ENABLE_GRID = b.define("enableGrid", true);
        ENABLE_AMMO_TYPES = b.define("enableAmmoTypes", true);
        ENABLE_JAM = b.define("enableJam", true);
        ENABLE_MAGAZINES = b.define("enableMagazines", true);
        APPLY_TO_MOBS = b.define("applyJamAndAmmoTypesToMobs", false);
        STARTER_MAGAZINE = b.comment("Give an empty fitting magazine when a player first picks up a magazine-fed gun and carries none.").define("starterMagazineOnGunPickup", true);
        SECURE_POUCH_KEEP = b.define("securePouchKeepOnDeath", true);
        DROP_OLD_MAG_IF_FULL = b.define("dropOldMagazineIfInventoryFull", true);
        DISABLE_EXTENDED_MAG_ATTACHMENT = b.comment("TaCZ extended-mag attachments do not change capacity; capacity comes from the magazine item only.").define("disableExtendedMagAttachment", true);
        MAG_FALLBACK_LOOSE = b.comment("If true, magazine-fed guns may fall back to loose-ammo reload when no magazine is carried.").define("magazineFallbackToLooseAmmo", false);
        b.pop(); b.push("jam");
        JAM_BASE = b.defineInRange("baseChance", 0.0002, 0, 1);
        JAM_CONDITION_FACTOR = b.defineInRange("conditionFactor", 0.02, 0, 1);
        JAM_HEAT_FACTOR = b.defineInRange("heatFactor", 0.01, 0, 1);
        CONDITION_WEAR = b.defineInRange("conditionWearPerShot", 0.02, 0, 10);
        HEAT_PER_SHOT = b.defineInRange("heatPerShot", 1.5, 0, 100);
        b.pop(); b.push("ammoDamage");
        DMG_AP = b.defineInRange("apMultiplier", 0.9, 0, 10);
        DMG_HP = b.defineInRange("hpMultiplier", 1.35, 0, 10);
        DMG_TRACER = b.defineInRange("tracerMultiplier", 1.0, 0, 10);
        DMG_SUBSONIC = b.defineInRange("subsonicMultiplier", 0.85, 0, 10);
        DMG_CAP = b.defineInRange("finalDamageMultiplierCap", 3.0, 0.1, 100);
        b.comment("Legacy generic multipliers above are kept for config compatibility; ammo type damage in ammo_types.json drives damage now.");
        AMMO_DAMAGE_MUL = b.comment("Global multiplier on ammo type damage values from ammo_types.json.").defineInRange("variantDamageMultiplier", 1.0, 0, 10);
        VELOCITY_FALLOFF = b.comment("Distance falloff strength from muzzle velocity (ammo_types.json velocity). 0 disables; faster rounds keep damage farther.").defineInRange("velocityFalloffStrength", 1.0, 0, 10);
        PEN_CURVE_STEEPNESS = b.comment("Penetration curve steepness: smaller = sharper threshold at penetration == armor rating.").defineInRange("penetrationCurveSteepness", 8.0, 0.5, 50);
        ARMOR_RATING_PER_POINT = b.comment("Vanilla armor points -> Tarkov-scale armor rating (diamond 20 -> 50 at 2.5).").defineInRange("armorRatingPerPoint", 2.5, 0, 10);
        MIN_PEN_FACTOR = b.comment("Minimum fraction of damage through armor even when penetration is far below armor rating.").defineInRange("minPenetrationFactor", 0.05, 0, 1);
        LEGACY_CRAFTING_RECIPES = b.comment("Re-enable crafting-table ammo conversion recipes (default: use the TaCZ Gun Smith Table).").define("legacyCraftingTableAmmoRecipes", false);
        PACK_TICKS_PER_ROUND = b.defineInRange("packTicksPerRound", 12, 1, 200);
        FAST_RELOAD_FACTOR = b.comment("Double-tap reload: remaining time multiplier; old magazine is dropped.").defineInRange("fastReloadTimeFactor", 0.6, 0.1, 1.0);
        DROPPED_MAG_PICKUP_DELAY = b.defineInRange("droppedMagazinePickupDelayTicks", 80, 0, 1200);
        DROPPED_MAG_CONDITION_DAMAGE = b.defineInRange("droppedMagazineConditionDamage", 2.0, 0, 100);
        b.pop(); b.push("control");
        PROFILES = b.comment(
            "Per-gun / per-namespace control profiles. Format: <pattern>;<key>=<value>;...",
            "Pattern is a glob matched against gun id (tacz:ak47) or namespace (tarkovpack:*). Exact gun id beats namespace beats default.",
            "Keys: family, feed=magazine|internal, grid=WxH, jamMul, wearMul, magCap, reloadMul, damageMul, ammoTypes=true|false, jam=true|false, magazine=true|false, enabled=false",
            "Example: tacz:g36;family=stanag   /   tarkovpack:*;jamMul=0.5   /   tacz:m4a1;grid=4x2;magCap=60"
        ).defineListAllowEmpty("profiles", List.of(), o -> o instanceof String);
        SIZE_OVERRIDES = b.comment("Item grid size overrides. Format: <itemId>=<W>x<H> or gun:<gunId>=<W>x<H>. Example: minecraft:stick=1x2")
            .defineListAllowEmpty("sizeOverrides", List.of(), o -> o instanceof String);
        FAMILY_CAPS = b.comment("Magazine capacity cap per family. Format: <family>=<cap>. Example: stanag=60")
            .defineListAllowEmpty("familyCaps", List.of(), o -> o instanceof String);
        b.pop();
        SPEC = b.build();
    }
    private Config() {}
}
