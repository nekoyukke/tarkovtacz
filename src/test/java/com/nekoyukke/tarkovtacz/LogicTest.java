package com.nekoyukke.tarkovtacz;

import com.nekoyukke.tarkovtacz.grid.GridMath;
import com.nekoyukke.tarkovtacz.gun.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class LogicTest {
    @Test void gridCollisionAndBounds() {
        var occ = List.of(new GridMath.Rect(0, 0, 5, 2));
        assertFalse(GridMath.canPlace(10, 7, occ, new GridMath.Rect(3, 1, 2, 2), -1)); // overlap
        assertTrue(GridMath.canPlace(10, 7, occ, new GridMath.Rect(5, 0, 2, 2), -1));
        assertFalse(GridMath.canPlace(10, 7, occ, new GridMath.Rect(9, 0, 2, 1), -1)); // out of bounds
        assertFalse(GridMath.canPlace(10, 7, occ, new GridMath.Rect(-1, 0, 1, 1), -1));
    }
    @Test void gridRotationAndAutoPlace() {
        var occ = List.of(new GridMath.Rect(0, 0, 9, 6));
        int[] spot = GridMath.findSpot(10, 7, occ, 1, 3); // only fits rotated in bottom row / right column
        assertNotNull(spot);
        assertTrue(GridMath.canPlace(10, 7, occ, GridMath.rect(spot[0], spot[1], 1, 3, spot[2] == 1), -1));
        assertNull(GridMath.findSpot(2, 2, List.of(new GridMath.Rect(0, 0, 2, 2)), 1, 1));
        int[] s2 = GridMath.findSpot(8, 4, List.of(), 5, 2);
        assertArrayEquals(new int[]{0, 0, 0}, s2);
    }
    @Test void familyStanagShared() {
        assertEquals("stanag", FamilyTable.estimate("hk416a5", "tacz:556x45").family());
        assertEquals("stanag", FamilyTable.estimate("m4a1", "tacz:556x45").family());
        assertEquals("stanag", FamilyTable.estimate("scar_l", "tacz:556x45").family());
        // M4-loaded STANAG mag fits HK416, AK762 mag does not fit 5.56 gun
        assertTrue(FamilyTable.fits("stanag", "tacz:556x45", false, "stanag", "tacz:556x45"));
        assertFalse(FamilyTable.fits("ak762", "tacz:762x39", false, "stanag", "tacz:556x45"));
        // same family, different caliber loaded: cannot insert
        assertFalse(FamilyTable.fits("stanag", "tacz:300blk", false, "stanag", "tacz:556x45"));
        assertTrue(FamilyTable.fits("stanag", null, true, "stanag", "tacz:556x45"));
    }
    @Test void familyAkCaliberCrossCheck() {
        assertEquals("ak545", FamilyTable.estimate("ak74m", "tacz:545x39").family());
        assertEquals("ak762", FamilyTable.estimate("ak47", "tacz:762x39").family());
        assertEquals("ak762", FamilyTable.estimate("akm", "tacz:762x39").family());
        // ak74 pattern but 7.62 caliber: rule rejected, falls back to generic caliber family
        var r = FamilyTable.estimate("ak74m", "tacz:762x39");
        assertNotEquals("ak545", r.family());
        // token matching: xm4 is not m4
        assertNotEquals("stanag", FamilyTable.estimate("xm4_custom", "tacz:556x45").family());
    }
    @Test void familyUnknownCaliberSharing() {
        String a = FamilyTable.estimate("weirdgun_a", "pack:9x39").family();
        String b = FamilyTable.estimate("othergun_b", "pack:9x39").family();
        assertEquals(a, b);
        assertTrue(FamilyTable.fits(a, "pack:9x39", false, b, "pack:9x39"));
    }
    @Test void queueResync() {
        var q = List.of(new GunState.Round("tacz:556x45", AmmoType.AP));
        var padded = GunState.resync(q, 3, "tacz:556x45");
        assertEquals(3, padded.size());
        assertEquals(AmmoType.AP, padded.get(0).type());
        assertEquals(AmmoType.FMJ, padded.get(2).type());
        assertEquals(1, GunState.resync(padded, 1, "x").size());
        assertEquals(AmmoType.HP, GunState.Round.decode("pack:762x39|hp").type());
        assertEquals("pack:762x39", GunState.Round.decode("pack:762x39|hp").ammoId());
    }
    @Test void jamChanceOrdering() {
        double good = JamMath.chance(0.0002, 0.02, 0.01, 100, 0, 100, AmmoType.FMJ, 30, 1);
        double worn = JamMath.chance(0.0002, 0.02, 0.01, 20, 80, 30, AmmoType.HP, 60, 1);
        double sub = JamMath.chance(0.0002, 0.02, 0.01, 50, 0, 100, AmmoType.SUBSONIC, 30, 1);
        double fmj = JamMath.chance(0.0002, 0.02, 0.01, 50, 0, 100, AmmoType.FMJ, 30, 1);
        assertTrue(good < 0.001);
        assertTrue(worn > good * 10);
        assertTrue(sub < fmj);
        assertTrue(worn <= 0.5);
    }
    @Test void jamTypeWeights() {
        Random rnd = new Random(42);
        int feed = 0;
        for (int i = 0; i < 2000; i++) if (JamMath.pickType(rnd, 0, 0) == JamMath.JamType.FEED) feed++;
        assertTrue(feed > 600); // worn magazine -> feed failures dominate
    }

    @Test void familyTokenFalsePositives() {
        // letter-run prefixes must not match dedicated families
        assertNotEquals("fal", FamilyTable.estimate("falcon", "tacz:762x51").family());
        assertNotEquals("aug", FamilyTable.estimate("august", "tacz:556x45").family());
        assertNotEquals("vss", FamilyTable.estimate("valkyrie", "pack:9x39").family());
        // digit->letter boundary prefixes still work
        assertEquals("ak545", FamilyTable.estimate("ak74m", "tacz:545x39").family());
        assertEquals("stanag", FamilyTable.estimate("hk416a5", "tacz:556x45").family());
        assertEquals("stanag", FamilyTable.estimate("m4a1", "tacz:556x45").family());
    }
    @Test void profilePatternRegexSafeAndClamped() {
        assertEquals(-1, Profile.matchScore("tacz:ak(47", "tacz:ak47")); // must not throw
        assertTrue(Profile.matchScore("tacz:*", "tacz:ak47") > 0);
        assertArrayEquals(new int[]{1, 16}, Profile.parseGrid("-3x99"));
        assertEquals(0.0, Profile.clampMul(-2.0));
        assertEquals(1.5, Profile.clampMul(1.5));
    }
    @Test void gridRepairRelocatesInvalid() {
        var rects = List.of(new GridMath.Rect(0, 0, 5, 2), new GridMath.Rect(20, 20, 2, 2), new GridMath.Rect(1, 0, 2, 2));
        var fixed = GridMath.repair(10, 7, rects);
        assertEquals(3, fixed.size());
        for (int i = 0; i < fixed.size(); i++) {
            var r = fixed.get(i);
            assertNotNull(r);
            assertTrue(GridMath.canPlace(10, 7, fixed, r, i), "placement " + i + " invalid after repair: " + r);
        }
        // no room at all -> null entry (caller ejects to inventory)
        var full = GridMath.repair(2, 2, List.of(new GridMath.Rect(0, 0, 2, 2), new GridMath.Rect(0, 0, 1, 1)));
        assertNull(full.get(1));
    }
    @Test void explosiveCaliberGuard() {
        assertTrue(GunState.isExplosiveCaliber("tacz:40mm"));
        assertTrue(GunState.isExplosiveCaliber("pack:rocket_heat"));
        assertFalse(GunState.isExplosiveCaliber("tacz:556x45"));
        assertFalse(GunState.isExplosiveCaliber(null));
    }
    @Test void magUpgradeFamilyCap() {
        assertTrue(MagUpgradeRecipe.canUpgrade("stanag", 30, 60, 100));
        assertFalse(MagUpgradeRecipe.canUpgrade("glock", 17, 40, 33));
        assertFalse(MagUpgradeRecipe.canUpgrade("stanag", 60, 40, 100));
    }
    @Test void recipesUnambiguous() throws Exception {
        // family magazine recipes must not share identical ingredients (crafting would pick one arbitrarily)
        var dir = java.nio.file.Path.of("src/main/resources/data/tarkovtacz/recipes");
        java.util.Map<String, String> seen = new java.util.HashMap<>();
        try (var stream = java.nio.file.Files.list(dir.resolve("workbench"))) {
            for (var f : stream.filter(f -> f.getFileName().toString().startsWith("magazine_")).toList()) {
                String json = java.nio.file.Files.readString(f);
                String ingredients = json.substring(json.indexOf("\"materials\""), json.indexOf("\"result\""));
                String prev = seen.put(ingredients, f.getFileName().toString());
                assertNull(prev, "duplicate ingredients: " + prev + " vs " + f.getFileName());
            }
        }
        // backpack recipe must not consume a chest rig (its grid contents would be lost)
        String backpack = java.nio.file.Files.readString(dir.resolve("backpack.json"));
        assertFalse(backpack.contains("chest_rig"));
        String rig = java.nio.file.Files.readString(dir.resolve("chest_rig.json"));
        assertNotEquals(rig.substring(rig.indexOf("\"pattern\""), rig.indexOf("\"key\"")),
                        backpack.substring(backpack.indexOf("\"pattern\""), backpack.indexOf("\"key\"")));
    }

    // ---------- ammo types (v1.2.0: defined directly under caliber) ----------
    private static void loadDefaults() {
        String json;
        try { json = java.nio.file.Files.readString(
            java.nio.file.Path.of("src/main/resources/assets/tarkovtacz/ammo_types_default.json")); }
        catch (Exception e) { throw new RuntimeException(e); }
        assertNull(AmmoTypes.replaceFromJson(json));
    }
    @Test void ammoTypeResolutionAndAliases() {
        loadDefaults();
        assertEquals("M855A1", AmmoTypes.resolve("tacz:556x45", "m855a1", AmmoType.AP).name());
        assertEquals("M856", AmmoTypes.resolve("pack:5_56x45", "m856", AmmoType.TRACER).name());
        assertTrue(AmmoTypes.resolve("tacz:556x45", "m856", AmmoType.TRACER).tracer());
        // caliber aliases: 9mm == 9x19, 308 == 762x51
        assertEquals("PBP gzh", AmmoTypes.resolve("tacz:9mm", "pbp", AmmoType.AP).name());
        assertEquals("M61", AmmoTypes.resolve("tacz:308", "m61", AmmoType.AP).name());
        // unknown caliber -> generic five
        assertEquals(5, AmmoTypes.typesFor("pack:weirdcal").size());
        assertEquals("AP", AmmoTypes.resolve("pack:weirdcal", "ap", AmmoType.AP).name());
    }
    @Test void ammoTypeLegacyMigration() {
        loadDefaults();
        // old generic-only ammo / queue entries map to the representative variant
        assertEquals("m855a1", AmmoTypes.representative("tacz:556x45", AmmoType.AP).id());
        assertEquals("m855", AmmoTypes.representative("tacz:556x45", AmmoType.FMJ).id());
        var legacy = GunState.Round.decode("tacz:556x45|ap");
        assertEquals("m855a1", legacy.def().id());
        var modern = GunState.Round.decode("tacz:556x45|ap|m995");
        assertEquals("m995", modern.def().id());
        assertEquals("tacz:556x45|ap|m995", modern.encode());
    }
    @Test void ammoTypePenetrationOrdering556() {
        loadDefaults();
        double m856 = AmmoTypes.resolve("tacz:556x45", "m856", AmmoType.TRACER).penetration();
        double m855 = AmmoTypes.resolve("tacz:556x45", "m855", AmmoType.FMJ).penetration();
        double m856a1 = AmmoTypes.resolve("tacz:556x45", "m856a1", AmmoType.TRACER).penetration();
        double m855a1 = AmmoTypes.resolve("tacz:556x45", "m855a1", AmmoType.AP).penetration();
        double m995 = AmmoTypes.resolve("tacz:556x45", "m995", AmmoType.AP).penetration();
        assertTrue(m856 < m855 && m855 < m856a1 && m856a1 < m855a1 && m855a1 < m995);
    }
    @Test void ammoTypeConfigParseAndBadJsonKeepsOld() {
        loadDefaults();
        int before = AmmoTypes.all().size();
        assertNotNull(AmmoTypes.replaceFromJson("{not json"));
        assertEquals(before, AmmoTypes.all().size());
        assertNotNull(AmmoTypes.replaceFromJson("{\"variants\":[]}"));
        assertEquals(before, AmmoTypes.all().size());
        // custom definition replaces the table
        String custom = "{\"variants\":[{\"caliber\":\"556x45\",\"id\":\"test\",\"name\":\"Test\","
            + "\"penetration\":99,\"damage\":2.0,\"type\":\"ap\"}]}";
        assertNull(AmmoTypes.replaceFromJson(custom));
        assertEquals(99, AmmoTypes.resolve("tacz:556x45", "test", AmmoType.AP).penetration());
        loadDefaults();
    }
    @Test void penetrationCurveMonotonic() {
        // more penetration -> more damage through; more armor -> less
        double prev = -1;
        for (double pen = 0; pen <= 80; pen += 10) {
            double f = AmmoTypes.penFactor(pen, 40, 8, 0.05);
            assertTrue(f > prev, "pen " + pen);
            prev = f;
        }
        prev = 2;
        for (double armor = 0; armor <= 60; armor += 10) {
            double f = AmmoTypes.penFactor(40, armor, 8, 0.05);
            assertTrue(f < prev, "armor " + armor);
            prev = f;
        }
        assertEquals(1.0, AmmoTypes.penFactor(10, 0, 8, 0.05)); // no armor
        double atThreshold = AmmoTypes.penFactor(40, 40, 8, 0.05);
        assertTrue(atThreshold > 0.4 && atThreshold < 0.65); // ~half at pen == rating
        assertTrue(AmmoTypes.penFactor(5, 60, 8, 0.05) >= 0.05);
        assertTrue(AmmoTypes.penFactor(80, 20, 8, 0.05) > 0.95);
    }
    @Test void productionCountByTier() {
        assertEquals(45, AmmoTypes.productionCount(45, 1));
        assertTrue(AmmoTypes.productionCount(45, 5) < AmmoTypes.productionCount(45, 3));
        assertTrue(AmmoTypes.productionCount(45, 3) < AmmoTypes.productionCount(45, 1));
        assertEquals(1, AmmoTypes.productionCount(3, 5));
    }

    @Test void familyRegressions110() {
        assertEquals("sr25", FamilyTable.estimate("mdr", "tacz:308").family());
        assertEquals("stanag", FamilyTable.estimate("mdr", "tacz:556x45").family());
        assertEquals("stanag", FamilyTable.estimate("mcx", "tacz:300blk").family());
        assertEquals("ak545", FamilyTable.estimate("rpk74", "tacz:545x39").family());
        assertEquals("ak545", FamilyTable.estimate("rpk", "tacz:545x39").family());
        assertEquals("ak762", FamilyTable.estimate("rpk", "tacz:762x39").family());
        assertEquals(30, FamilyTable.defaultCap("generic_tacz_9mm"));
    }
    @Test void ammoTypeNaNClamped() {
        String custom = "{\"variants\":[{\"caliber\":\"556x45\",\"id\":\"nan\",\"name\":\"NaN\","
            + "\"penetration\":\"NaN\",\"damage\":\"NaN\",\"type\":\"ap\"}]}";
        assertNull(AmmoTypes.replaceFromJson(custom));
        var v = AmmoTypes.resolve("tacz:556x45", "nan", AmmoType.AP);
        assertFalse(Double.isNaN(v.damage()));
        assertFalse(Double.isNaN(v.penetration()));
        loadDefaults();
    }

    // ---------- v1.1.1 regressions ----------
    @Test void mergeAmountNeverNegative() {
        assertEquals(0, GunState.mergeAmount(10, 70, 64)); // over-max target: no merge, no duplication
        assertEquals(0, GunState.mergeAmount(10, 64, 64));
        assertEquals(4, GunState.mergeAmount(10, 60, 64));
        assertEquals(10, GunState.mergeAmount(10, 0, 64));
    }
    @Test void queueAndTotalClamped() {
        assertEquals(GunState.MAX_QUEUE, GunState.clampTotal(Integer.MAX_VALUE));
        assertEquals(0, GunState.clampTotal(-5));
        var padded = GunState.resync(List.of(), Integer.MAX_VALUE, "tacz:556x45");
        assertEquals(GunState.MAX_QUEUE, padded.size());
    }
    @Test void missingGenericTypeIsNullNotAnotherType() {
        loadDefaults();
        // 5.56 has no subsonic, 9x19 has no tracer: conversion must fail, not become HP/RIP
        assertNull(AmmoTypes.representativeOrNull("tacz:556x45", AmmoType.SUBSONIC));
        assertNull(AmmoTypes.representativeOrNull("tacz:9mm", AmmoType.TRACER));
        assertEquals("m855a1", AmmoTypes.representativeOrNull("tacz:556x45", AmmoType.AP).id());
        // safe fallback for display/migration is FMJ representative, never list head (Warmageddon)
        assertEquals("m855", AmmoTypes.representative("tacz:556x45", AmmoType.SUBSONIC).id());
        assertEquals("pst", AmmoTypes.representative("tacz:9mm", AmmoType.TRACER).id());
    }
    @Test void ammoTypeDefinitionLimits() {
        loadDefaults();
        int before = AmmoTypes.all().size();
        StringBuilder big = new StringBuilder("{\"variants\":[");
        for (int i = 0; i < AmmoTypes.MAX_TYPES + 1; i++) {
            if (i > 0) big.append(',');
            big.append("{\"caliber\":\"556x45\",\"id\":\"v").append(i).append("\"}");
        }
        big.append("]}");
        assertNotNull(AmmoTypes.replaceFromJson(big.toString()));
        assertEquals(before, AmmoTypes.all().size());
        String huge = "{\"variants\":[{\"caliber\":\"556x45\",\"id\":\"x\",\"name\":\""
            + "a".repeat(AmmoTypes.MAX_JSON_BYTES) + "\"}]}";
        assertNotNull(AmmoTypes.replaceFromJson(huge));
        assertEquals(before, AmmoTypes.all().size());
        loadDefaults();
    }
    @Test void serverTypesRestoreLocal() {
        loadDefaults();
        int local = AmmoTypes.all().size();
        String custom = "{\"variants\":[{\"caliber\":\"556x45\",\"id\":\"srv\",\"name\":\"Srv\"}]}";
        assertNull(AmmoTypes.applyServerJson(custom));
        assertEquals(1, AmmoTypes.all().size());
        AmmoTypes.restoreLocal();
        assertEquals(local, AmmoTypes.all().size());
    }
    @Test void familyCaliberNeedle762() {
        // 7.62x51 AK-pattern guns must not be ak762; bare 762 still counts as x39
        assertNotEquals("ak762", FamilyTable.estimate("akm", "tacz:762x51").family());
        assertNotEquals("ak762", FamilyTable.estimate("rpk", "tacz:762x51").family());
        assertEquals("ak762", FamilyTable.estimate("akm", "tacz:762x39").family());
        assertEquals("ak762", FamilyTable.estimate("akm", "pack:762").family());
        assertEquals("sr25", FamilyTable.estimate("mdr", "tacz:762x51").family());
        // custom/unknown families do not get drum capacity
        assertEquals(30, FamilyTable.defaultCap("my_custom_family"));
        assertEquals(100, FamilyTable.defaultCap("stanag"));
        assertEquals(50, FamilyTable.defaultCap("p90"));
        assertEquals(33, FamilyTable.defaultCap("glock"));
    }
    @Test void jamMathNaNSafe() {
        double c = JamMath.chance(0.0002, 0.02, 0.01, Double.NaN, Double.NaN, Double.NaN, Double.NaN, 30, Double.NaN);
        assertFalse(Double.isNaN(c));
        assertTrue(c >= 0 && c <= 0.5);
        assertNotNull(JamMath.pickType(new Random(1), Double.NaN, Double.NaN));
        assertNotNull(JamMath.pickType(new Random(1), 1e9, -1e9));
    }
    @Test void gridRepairManyPlacements() {
        List<GridMath.Rect> rects = new ArrayList<>();
        for (int i = 0; i < 200; i++) rects.add(new GridMath.Rect(0, 0, 1, 1));
        var fixed = GridMath.repair(10, 7, rects);
        long placed = fixed.stream().filter(Objects::nonNull).count();
        assertEquals(70, placed); // exactly the cells, rest null (ejected by caller)
        for (int i = 0; i < fixed.size(); i++) {
            var r = fixed.get(i);
            if (r != null) assertTrue(GridMath.canPlace(10, 7, fixed, r, i));
        }
    }

    // ---------- v1.2.0: cost from base recipe, velocity, glow, migration ----------
    @Test void costFromBaseRecipeScaledByTier() {
        loadDefaults();
        // 5.56 base = TaCZ existing recipe: 15 copper + 3 gunpowder -> 45
        var base = AmmoTypes.baseCostFor("tacz:556x45");
        assertEquals(45, base.count());
        assertEquals(15, base.materials().get(0).count());
        var m855 = AmmoTypes.resolve("tacz:556x45", "m855", AmmoType.FMJ);
        var m995 = AmmoTypes.resolve("tacz:556x45", "m995", AmmoType.AP);
        var cost855 = AmmoTypes.costFor(m855);
        var cost995 = AmmoTypes.costFor(m995);
        assertEquals(AmmoTypes.productionCount(45, m855.costTier()), cost855.count());
        assertTrue(cost995.count() < cost855.count()); // higher tier: fewer rounds
        assertTrue(cost995.materials().size() > cost855.materials().size()); // + penetrator materials
        assertTrue(cost995.materials().stream().anyMatch(m -> m.id().equals("forge:ingots/iron")));
        // kit converts at most one batch: no 64-round M995 from one cheap kit
        assertEquals(cost995.count(), AmmoTypes.kitConvertLimit(m995));
        assertTrue(AmmoTypes.kitConvertLimit(m995) < 64);
        // unknown caliber: default base cost fallback
        assertEquals(AmmoTypes.DEFAULT_BASE_COST, AmmoTypes.baseCostFor("pack:weirdcal"));
        // config baseCost override is honored
        String custom = "{\"calibers\":{\"556x45\":{\"label\":\"5.56\","
            + "\"baseCost\":{\"count\":10,\"materials\":[{\"item\":\"minecraft:iron_ingot\",\"count\":1}]},"
            + "\"types\":[{\"id\":\"x\",\"name\":\"X\",\"penetration\":30,\"damage\":1,\"type\":\"fmj\",\"costTier\":1}]}}}";
        assertNull(AmmoTypes.replaceFromJson(custom));
        assertEquals(10, AmmoTypes.baseCostFor("tacz:556x45").count());
        assertEquals("minecraft:iron_ingot", AmmoTypes.baseCostFor("tacz:556x45").materials().get(0).id());
        assertFalse(AmmoTypes.baseCostFor("tacz:556x45").materials().get(0).tag());
        loadDefaults();
    }
    @Test void legacyVariantsJsonMigrates() {
        // old ammo_variants.json format parses and re-serializes to calibers format
        String legacy = "{\"version\":1,\"variants\":[{\"caliber\":\"556x45\",\"caliberLabel\":\"5.56x45mm\","
            + "\"id\":\"m855a1\",\"name\":\"M855A1\",\"penetration\":44,\"damage\":0.95,\"type\":\"ap\","
            + "\"tracer\":false,\"subsonic\":false,\"jamMultiplier\":1.1,\"costTier\":3,\"representative\":true}]}";
        assertNull(AmmoTypes.replaceFromJson(legacy));
        var def = AmmoTypes.resolve("tacz:556x45", "m855a1", AmmoType.AP);
        assertEquals(44, def.penetration());
        assertTrue(def.velocity() > 0); // velocity default filled
        String migrated = AmmoTypes.sourceJson();
        assertTrue(migrated.contains("\"calibers\""));
        assertTrue(migrated.contains("\"m855a1\""));
        assertTrue(migrated.contains("\"glowColor\""));
        // migrated JSON round-trips
        assertNull(AmmoTypes.replaceFromJson(migrated));
        assertEquals("M855A1", AmmoTypes.resolve("tacz:556x45", "m855a1", AmmoType.AP).name());
        loadDefaults();
    }
    @Test void velocityDefaultsAndFalloffMonotonic() {
        loadDefaults();
        assertEquals(920, AmmoTypes.resolve("tacz:556x45", "m855", AmmoType.FMJ).velocity(), 0.01);
        assertTrue(AmmoTypes.resolve("tacz:556x45", "m995", AmmoType.AP).velocity()
                 > AmmoTypes.resolve("tacz:556x45", "m855", AmmoType.FMJ).velocity());
        assertTrue(AmmoTypes.resolve("tacz:545x39", "us", AmmoType.SUBSONIC).velocity() < 340);
        // faster round keeps more damage at distance; farther = less; strength 0 disables
        double prev = 2;
        for (double d = 0; d <= 200; d += 25) {
            double f = AmmoTypes.velocityFactor(d, 920, 1.0);
            assertTrue(f < prev || d == 0, "distance " + d);
            prev = f;
        }
        assertTrue(AmmoTypes.velocityFactor(100, 920, 1.0) > AmmoTypes.velocityFactor(100, 300, 1.0));
        assertEquals(1.0, AmmoTypes.velocityFactor(100, 300, 0));
        assertEquals(1.0, AmmoTypes.velocityFactor(0, 300, 1.0));
        assertFalse(Double.isNaN(AmmoTypes.velocityFactor(100, Double.NaN, 1.0)));
    }
    @Test void glowColorRgbFormsAndFallback() {
        loadDefaults();
        var m856 = AmmoTypes.resolve("tacz:556x45", "m856", AmmoType.TRACER);
        assertEquals("#FF3B30", m856.glowColorHex()); // NATO red, written as RGB hex
        assertEquals(1, m856.glowEvery());
        assertTrue(m856.hitGlow());
        var bt = AmmoTypes.resolve("tacz:545x39", "bt", AmmoType.TRACER);
        assertEquals("#3DFF57", bt.glowColorHex()); // Russian green
        var m855 = AmmoTypes.resolve("tacz:556x45", "m855", AmmoType.FMJ);
        assertEquals(0, m855.glowEvery()); // non-tracer does not glow by default
        // hex string, bare hex, [r,g,b] array, invalid -> fallback, never throws
        String custom = "{\"calibers\":{\"556x45\":{\"types\":["
            + "{\"id\":\"a\",\"name\":\"A\",\"type\":\"tracer\",\"glowColor\":\"#00FF00\",\"glowEvery\":3,\"glowIntensity\":1.5},"
            + "{\"id\":\"b\",\"name\":\"B\",\"type\":\"tracer\",\"glowColor\":[10,20,30]},"
            + "{\"id\":\"c\",\"name\":\"C\",\"type\":\"tracer\",\"glowColor\":\"not-a-color\"},"
            + "{\"id\":\"d\",\"name\":\"D\",\"type\":\"tracer\",\"glowColor\":[999,-5,0]}"
            + "]}}}";
        assertNull(AmmoTypes.replaceFromJson(custom));
        assertEquals(0x00FF00, AmmoTypes.resolve("tacz:556x45", "a", AmmoType.TRACER).glowColor());
        assertEquals(3, AmmoTypes.resolve("tacz:556x45", "a", AmmoType.TRACER).glowEvery());
        assertEquals(1.5, AmmoTypes.resolve("tacz:556x45", "a", AmmoType.TRACER).glowIntensity(), 0.01);
        assertEquals((10 << 16) | (20 << 8) | 30, AmmoTypes.resolve("tacz:556x45", "b", AmmoType.TRACER).glowColor());
        assertEquals(0xFF3B30, AmmoTypes.resolve("tacz:556x45", "c", AmmoType.TRACER).glowColor()); // fallback
        assertEquals(0xFF0000, AmmoTypes.resolve("tacz:556x45", "d", AmmoType.TRACER).glowColor()); // clamped
        // serialized back as RGB hex
        assertTrue(AmmoTypes.sourceJson().contains("#00FF00"));
        loadDefaults();
    }
    @Test void magFrameFamilyAlignment() {
        assertEquals("stanag", MagCraftRecipe.familyForCaliber("tacz:300blk"));
        assertEquals("stanag", MagCraftRecipe.familyForCaliber("tacz:556x45"));
        assertEquals("mp7", MagCraftRecipe.familyForCaliber("tacz:46x30"));
        assertEquals("deagle", MagCraftRecipe.familyForCaliber("tacz:50ae"));
        assertEquals("sr25", MagCraftRecipe.familyForCaliber("tacz:68x51fury"));
        assertEquals("mp5", MagCraftRecipe.familyForCaliber("tacz:9mm"));
        assertEquals("glock", MagCraftRecipe.familyForCaliber("tacz:9mm", 2));
        assertEquals("m1911", MagCraftRecipe.familyForCaliber("tacz:45acp"));
        assertEquals("ump", MagCraftRecipe.familyForCaliber("tacz:45acp", 2));
        // unknown caliber: same generic family the gun-side estimator assigns
        assertEquals(FamilyTable.estimate("weirdgun", "pack:58x42").family(),
                     MagCraftRecipe.familyForCaliber("pack:58x42"));
        assertEquals(FamilyTable.estimate("weirdgun", "tacz:338").family(),
                     MagCraftRecipe.familyForCaliber("tacz:338"));
    }

    @Test void legacyConfigFileMigratesOnDisk() throws Exception {
        var dir = java.nio.file.Files.createTempDirectory("tarkovtacz-migrate");
        java.nio.file.Files.writeString(dir.resolve("ammo_variants.json"),
            "{\"version\":1,\"variants\":[{\"caliber\":\"556x45\",\"id\":\"m855\",\"name\":\"M855\","
            + "\"penetration\":31,\"damage\":1.0,\"type\":\"fmj\",\"representative\":true}]}");
        assertNull(AmmoTypes.loadFromFile(dir.resolve("ammo_types.json")));
        assertTrue(java.nio.file.Files.exists(dir.resolve("ammo_types.json")));
        String written = java.nio.file.Files.readString(dir.resolve("ammo_types.json"));
        assertTrue(written.contains("\"calibers\""));
        assertTrue(written.contains("\"m855\""));
        assertEquals("M855", AmmoTypes.resolve("tacz:556x45", "m855", AmmoType.FMJ).name());
        loadDefaults();
    }
}
