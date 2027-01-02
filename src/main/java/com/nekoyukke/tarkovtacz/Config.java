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
    public static final ForgeConfigSpec.IntValue PACK_TICKS_PER_ROUND, DROPPED_MAG_PICKUP_DELAY;
    public static final ForgeConfigSpec.DoubleValue FAST_RELOAD_FACTOR, DROPPED_MAG_CONDITION_DAMAGE;
    public static final ForgeConfigSpec.ConfigValue<List<? extends String>> PROFILES, SIZE_OVERRIDES, FAMILY_CAPS;
    // v1.4.0 systems
    public static final ForgeConfigSpec.BooleanValue ENABLE_WEIGHT, ENABLE_CHEST_GRID, ENABLE_LIMB_DAMAGE, ENABLE_EQUIP;
    public static final ForgeConfigSpec.ConfigValue<String> MAG_SEARCH_SCOPE;
    public static final ForgeConfigSpec.DoubleValue WEIGHT_SOFT_LIMIT, WEIGHT_HARD_LIMIT, WEIGHT_SPEED_PENALTY, WEIGHT_JUMP_PENALTY, WEIGHT_HUNGER_FACTOR;
    public static final ForgeConfigSpec.ConfigValue<List<? extends String>> WEIGHT_OVERRIDES, ATTACHMENT_SIZE_BONUS;
    public static final ForgeConfigSpec.IntValue CHEST_SEARCH_TICKS, CHEST_GRID_COLS;
    public static final ForgeConfigSpec.DoubleValue LIMB_DAMAGE_SCALE, BLEED_CHANCE, FRACTURE_CHANCE;
    public static final ForgeConfigSpec.DoubleValue BLEED_MIN_DAMAGE, FRACTURE_MIN_DAMAGE;
    public static final ForgeConfigSpec.DoubleValue TOTEM_VITAL_HEAL_FRACTION, TOTEM_OTHER_HEAL_FRACTION;
    public static final ForgeConfigSpec.IntValue PAINKILLER_TICKS, MEDKIT_CHARGES;
    public static final ForgeConfigSpec.DoubleValue MEDKIT_HEAL;
    // v1.5.0 EFT-fidelity limb options
    public static final ForgeConfigSpec.DoubleValue HEAVY_BLEED_CHANCE, LIGHT_BLEED_RATE, HEAVY_BLEED_RATE;
    public static final ForgeConfigSpec.DoubleValue FALL_FRACTURE_THRESHOLD, FALL_FRACTURE_SLOPE;
    public static final ForgeConfigSpec.DoubleValue SPREAD_ARM, SPREAD_LEG, SPREAD_STOMACH;
    public static final ForgeConfigSpec.DoubleValue CMS_CAP_MIN, CMS_CAP_MAX;
    public static final ForgeConfigSpec.IntValue CMS_USES, CMS_USE_TICKS;
    // v1.6.0 loadout (containers S/M/L, inventory overhaul, weapon slots)
    public static final ForgeConfigSpec.BooleanValue ENABLE_INVENTORY_OVERHAUL, ENABLE_WEAPON_SLOTS, QUICK_SLOT_ALLOW_GUNS;
    public static final ForgeConfigSpec.ConfigValue<List<? extends String>> PRIMARY_WEAPON_TYPES, SIDEARM_WEAPON_TYPES;
    public static final ForgeConfigSpec.DoubleValue CONTAINER_WEIGHT_BASE, CONTAINER_WEIGHT_PER_CELL;
    // stash / mail / pouch limit / SICC / offhand / medical cancel
    public static final ForgeConfigSpec.BooleanValue ENABLE_STASH, ENABLE_MAIL, MAIL_EXPIRY_DELETE;
    public static final ForgeConfigSpec.IntValue MAIL_MAX_ENTRIES, MAIL_EXPIRY_DAYS;
    public static final ForgeConfigSpec.IntValue SECURE_POUCH_LIMIT;
    public static final ForgeConfigSpec.BooleanValue ENABLE_SICC_CASE, OFFHAND_ALLOW_GUNS, ENABLE_MEDICAL_CANCEL;
    /** Client-only spec (tarkovtacz-client.toml). */
    public static final ForgeConfigSpec CLIENT_SPEC;
    public static final ForgeConfigSpec.BooleanValue DISABLE_ARCANA_AMMO_SWITCH_UI;
    public static final ForgeConfigSpec.BooleanValue HIDE_TACZ_GUN_HUD;
    public static final ForgeConfigSpec.BooleanValue RENDER_MAGAZINE_3D;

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
        cb.push("rendering");
        RENDER_MAGAZINE_3D = cb.comment(
            "Magazine items use the flat 2D pixel-art texture by default.",
            "Set to true to opt in to the experimental 3D curved box magazine renderer",
            "(shape follows family/capacity, loaded magazines show a cartridge in the",
            "feed lips and a witness strip quantized to the magazine-check buckets).",
            "Note: the old renderMagazine3d key (default true in v1.5.1-v1.5.2) is",
            "ignored; this renamed key defaults to false so existing installs return",
            "to the 2D texture.")
            .define("renderMagazine3dOptIn", false);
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
        b.pop(); b.push("weight");
        ENABLE_WEIGHT = b.comment("Carried weight slows movement/jump and drains hunger faster. Creative is exempt.").define("enableWeight", true);
        WEIGHT_SOFT_LIMIT = b.comment("kg: no penalty at or below this.").defineInRange("softLimitKg", 25.0, 0, 500);
        WEIGHT_HARD_LIMIT = b.comment("kg: full penalty at or above this.").defineInRange("hardLimitKg", 60.0, 1, 1000);
        WEIGHT_SPEED_PENALTY = b.comment("Movement speed multiplier loss at hard limit (0.45 = 55% speed).").defineInRange("speedPenalty", 0.45, 0, 0.95);
        WEIGHT_JUMP_PENALTY = b.defineInRange("jumpPenalty", 0.4, 0, 0.95);
        WEIGHT_HUNGER_FACTOR = b.comment("Extra hunger exhaustion factor at hard limit while moving.").defineInRange("hungerFactor", 2.0, 0, 20);
        WEIGHT_OVERRIDES = b.comment("Item weight overrides, kg per item. Format: <itemId>=<kg>. Example: minecraft:anvil=25")
            .defineListAllowEmpty("weightOverrides", List.of(), o -> o instanceof String);
        b.pop(); b.push("chestGrid");
        ENABLE_CHEST_GRID = b.comment("Vanilla chests/barrels/shulker boxes open as a searched grid instead of the vanilla GUI.").define("enableChestGrid", true);
        CHEST_SEARCH_TICKS = b.comment("Ticks to reveal each item while searching a container.").defineInRange("searchTicksPerItem", 14, 1, 200);
        CHEST_GRID_COLS = b.defineInRange("gridColumns", 12, 6, 16);
        b.pop(); b.push("limbDamage");
        ENABLE_LIMB_DAMAGE = b.comment("Per-limb HP, bleeding, fractures and medical items.").define("enableLimbDamage", true);
        LIMB_DAMAGE_SCALE = b.comment("Vanilla damage -> limb HP damage multiplier (limb pool is 440 total).").defineInRange("damageScale", 4.0, 0, 50);
        BLEED_CHANCE = b.defineInRange("bleedChance", 0.35, 0, 1);
        FRACTURE_CHANCE = b.defineInRange("fractureChance", 0.25, 0, 1);
        BLEED_MIN_DAMAGE = b.comment(
            "Minimum limb damage (limb HP, after damageScale) for a bleed roll;",
            "hits below this never start bleeding. 0 = every hit rolls.")
            .defineInRange("bleedMinLimbDamage", 1.0, 0, 440);
        FRACTURE_MIN_DAMAGE = b.comment(
            "Minimum limb damage (limb HP, after damageScale) for a fracture roll;",
            "hits below this never fracture (a blacked-out limb still counts as",
            "fractured; fall fractures keep their own fallFractureThreshold).",
            "0 = every hit rolls.")
            .defineInRange("fractureMinLimbDamage", 4.0, 0, 440);
        PAINKILLER_TICKS = b.defineInRange("painkillerTicks", 6000, 20, 72000);
        MEDKIT_CHARGES = b.comment("AI-2 HP pool (EFT 100). Config key name kept from v1.4.").defineInRange("medkitCharges", 100, 1, 10000);
        MEDKIT_HEAL = b.comment("AI-2 max limb HP restored per use, drawn from the pool (EFT 50/use, pool 100).").defineInRange("medkitHeal", 50.0, 1, 440);
        TOTEM_VITAL_HEAL_FRACTION = b.comment("Totem of undying: head/thorax are raised to at least this fraction of their max HP (partial heal, not full).")
            .defineInRange("totemVitalHealFraction", 0.25, 0.01, 1.0);
        TOTEM_OTHER_HEAL_FRACTION = b.comment("Totem of undying: other parts are raised to at least this fraction of their max HP. Bleeding/fractures remain.")
            .defineInRange("totemOtherHealFraction", 0.10, 0, 1.0);
        HEAVY_BLEED_CHANCE = b.comment("Share of gunshot bleeds that are heavy (bandage cannot stop heavy; tourniquet can).")
            .defineInRange("heavyBleedChance", 0.4, 0, 1);
        LIGHT_BLEED_RATE = b.comment("Light bleeding: limb HP drained from every non-blacked part per 2s tick (EFT ~1.36/6s).")
            .defineInRange("lightBleedRate", 0.45, 0, 20);
        HEAVY_BLEED_RATE = b.comment("Heavy bleeding: limb HP drained from every non-blacked part per 2s tick (EFT ~1.53/4s).")
            .defineInRange("heavyBleedRate", 0.77, 0, 20);
        FALL_FRACTURE_THRESHOLD = b.comment("Vanilla fall damage (HP) below which legs never fracture.")
            .defineInRange("fallFractureThreshold", 2.5, 0, 20);
        FALL_FRACTURE_SLOPE = b.comment("Fall fracture chance per leg = (fallDamageHp - threshold) * slope, capped 0.95.")
            .defineInRange("fallFractureSlope", 0.09, 0, 1);
        SPREAD_ARM = b.comment("Blacked arm damage distribution multiplier (EFT 0.7).").defineInRange("spreadArm", 0.7, 0, 5);
        SPREAD_LEG = b.comment("Blacked leg damage distribution multiplier (EFT 1.0).").defineInRange("spreadLeg", 1.0, 0, 5);
        SPREAD_STOMACH = b.comment("Blacked stomach damage distribution multiplier (EFT 1.5).").defineInRange("spreadStomach", 1.5, 0, 5);
        CMS_USES = b.comment("CMS surgical kit uses (EFT 3).").defineInRange("cmsUses", 3, 1, 100);
        CMS_USE_TICKS = b.comment("CMS surgery use time in ticks (EFT 16s = 320).").defineInRange("cmsUseTicks", 320, 20, 7200);
        CMS_CAP_MIN = b.comment("CMS restored part max-HP cap fraction, min roll (EFT 0.25).").defineInRange("cmsCapMin", 0.25, 0.01, 1);
        CMS_CAP_MAX = b.comment("CMS restored part max-HP cap fraction, max roll (EFT 0.45).").defineInRange("cmsCapMax", 0.45, 0.01, 1);
        ENABLE_MEDICAL_CANCEL = b.comment(
            "Medical items can be cancelled mid-use with the cancel key",
            "(default X, rebindable; HUD shows the key while treating).",
            "Cancelling consumes nothing: effects and pool/uses are only",
            "spent when the use completes. Movement never cancels.")
            .define("enableMedicalCancel", true);
        b.pop(); b.push("equipAndSearch");
        ENABLE_EQUIP = b.comment("Chest rig / backpack can be worn (shift+right-click to equip, keys to open).").define("enableEquip", true);
        MAG_SEARCH_SCOPE = b.comment("Magazine reload search scope: inventory | containers | equipped | all")
            .define("magazineSearchScope", "all");
        ATTACHMENT_SIZE_BONUS = b.comment("Extra grid width from attachments. Format: <typeOrKeyword>=<cells>.",
            "Types: muzzle, stock, scope, grip, laser. Keywords match attachment id substrings and win over type.",
            "Example: suppressor=1, stock=0")
            .defineListAllowEmpty("attachmentSizeBonus", List.of("suppressor=1", "silencer=1", "long=1", "barrel=1", "muzzle=0", "stock=0"), o -> o instanceof String);
        b.pop(); b.push("loadout");
        ENABLE_INVENTORY_OVERHAUL = b.comment(
            "Tarkov-style player inventory: E opens the loadout screen (weapon slots,",
            "pockets grid, worn rig/backpack grids, secure pouch, quick slots).",
            "The vanilla main inventory becomes a migration overflow: contents are",
            "gradually re-filed into pockets/rig/backpack and anything that does not",
            "fit stays visible there instead of vanishing. Turning this off restores",
            "the vanilla inventory screen and evacuates pockets back to the inventory.")
            .define("enableInventoryOverhaul", true);
        ENABLE_WEAPON_SLOTS = b.comment(
            "Hotbar slots 1/2 are primary weapon slots and slot 3 is the sidearm slot;",
            "slots 4-9 are quick slots (medical/grenades/tools). Number keys switch",
            "weapons as in Tarkov. Wrong items are re-filed to pockets/containers,",
            "never deleted. Independent of enableInventoryOverhaul.")
            .define("enableWeaponSlots", true);
        PRIMARY_WEAPON_TYPES = b.comment(
            "TaCZ gun types allowed in primary weapon slots (sidearm types are also",
            "allowed there). Empty list = any gun. Unknown gun types are allowed in",
            "primary slots only.")
            .defineListAllowEmpty("primaryWeaponTypes",
                List.of("rifle", "dmr", "sniper", "shotgun", "mg", "smg", "rpg"), o -> o instanceof String);
        SIDEARM_WEAPON_TYPES = b.comment("TaCZ gun types allowed in the sidearm slot.")
            .defineListAllowEmpty("sidearmWeaponTypes", List.of("pistol", "smg"), o -> o instanceof String);
        QUICK_SLOT_ALLOW_GUNS = b.comment("Allow guns in quick slots 4-9 (default: spare guns belong in a grid).")
            .define("quickSlotAllowGuns", false);
        CONTAINER_WEIGHT_BASE = b.comment("Empty rig/backpack shell weight, kg (plus per-cell below).")
            .defineInRange("containerWeightBaseKg", 0.6, 0, 50);
        CONTAINER_WEIGHT_PER_CELL = b.comment("Rig/backpack shell weight per grid cell, kg; larger containers weigh more.")
            .defineInRange("containerWeightPerCellKg", 0.02, 0, 5);
        SECURE_POUCH_LIMIT = b.comment(
            "How many secure pouches a player may carry at once (inventory +",
            "offhand + pockets + worn/carried containers + cursor). Excess",
            "pouches are evacuated to the stash, then mail; never deleted.",
            "Pouches in the stash/mail/chests do not count. 0 = unlimited.")
            .defineInRange("securePouchLimit", 1, 0, 64);
        ENABLE_SICC_CASE = b.comment(
            "SICC case: a small grid case that may be nested inside the",
            "secure pouch (the only allowed container nesting). Turning this",
            "off evacuates cases from pouches to stash/mail; the item itself",
            "can still be opened so contents are never stranded. Shulker",
            "boxes and bundles never fit in the pouch or the case, and a",
            "pouch hidden inside a shulker box/bundle is extracted to",
            "stash/mail (it does not gain death-keep through the box).")
            .define("enableSiccCase", true);
        OFFHAND_ALLOW_GUNS = b.comment(
            "Allow guns in the offhand slot. Default false: guns found there",
            "(F-key swap, other menus, pickup) are re-filed to a weapon slot,",
            "grids, overflow, then stash/mail; never deleted.")
            .define("offhandAllowGuns", false);
        b.pop(); b.push("stashMail");
        ENABLE_STASH = b.comment(
            "Player stash: a persistent storage grid shown in the loadout",
            "screen (dimensions from item_sizes.json containers.stash,",
            "default 10x8). Overflow items with nowhere else to go",
            "(sanitize ejections, pocket evacuation, old-magazine return",
            "failure, rule violations, menu returns) land here first,",
            "then in mail, and only drop when both are disabled/full.",
            "Turning this off hides the section and stops new deposits;",
            "stored contents stay stored and reappear when re-enabled.")
            .define("enableStash", true);
        ENABLE_MAIL = b.comment(
            "Mail inbox: overflow that does not fit the stash is mailed to",
            "the player and can be claimed from the loadout screen",
            "(click an entry to file it into inventory/grids; what does",
            "not fit stays in the mail). Turning this off hides the inbox",
            "and stops new mail; existing mail stays stored.")
            .define("enableMail", true);
        MAIL_MAX_ENTRIES = b.comment(
            "Soft mail capacity. Mail beyond this is still kept (nothing",
            "is deleted for being over the limit) and the player is warned;",
            "the value only drives the warning and the inbox display.",
            "A hard safety cap of 10000 entries applies: beyond that,",
            "overflow drops on the ground instead of mailing.")
            .defineInRange("mailMaxEntries", 200, 1, 10000);
        MAIL_EXPIRY_DAYS = b.comment(
            "Days after which mail counts as expired (shown as expired in",
            "the inbox). 0 = mail never expires. Expired mail is kept",
            "unless mailExpiryDelete is true.")
            .defineInRange("mailExpiryDays", 0, 0, 3650);
        MAIL_EXPIRY_DELETE = b.comment(
            "Delete expired mail on login. Default false: expired mail is",
            "kept indefinitely and stays claimable (loss prevention first).",
            "Only takes effect when mailExpiryDays > 0.")
            .define("mailExpiryDelete", false);
        b.pop();
        SPEC = b.build();
    }
    private Config() {}
}
