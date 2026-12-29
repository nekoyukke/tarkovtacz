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

    // ---------- v1.1.0 ammo variants ----------
    private static void loadDefaults() {
        String json;
        try { json = java.nio.file.Files.readString(
            java.nio.file.Path.of("src/main/resources/assets/tarkovtacz/ammo_variants_default.json")); }
        catch (Exception e) { throw new RuntimeException(e); }
        assertNull(AmmoVariants.replaceFromJson(json));
    }
    @Test void variantResolutionAndAliases() {
        loadDefaults();
        assertEquals("M855A1", AmmoVariants.resolve("tacz:556x45", "m855a1", AmmoType.AP).name());
        assertEquals("M856", AmmoVariants.resolve("pack:5_56x45", "m856", AmmoType.TRACER).name());
        assertTrue(AmmoVariants.resolve("tacz:556x45", "m856", AmmoType.TRACER).tracer());
        // caliber aliases: 9mm == 9x19, 308 == 762x51
        assertEquals("PBP gzh", AmmoVariants.resolve("tacz:9mm", "pbp", AmmoType.AP).name());
        assertEquals("M61", AmmoVariants.resolve("tacz:308", "m61", AmmoType.AP).name());
        // unknown caliber -> generic five
        assertEquals(5, AmmoVariants.variantsFor("pack:weirdcal").size());
        assertEquals("AP", AmmoVariants.resolve("pack:weirdcal", "ap", AmmoType.AP).name());
    }
    @Test void variantLegacyMigration() {
        loadDefaults();
        // old generic-only ammo / queue entries map to the representative variant
        assertEquals("m855a1", AmmoVariants.representative("tacz:556x45", AmmoType.AP).id());
        assertEquals("m855", AmmoVariants.representative("tacz:556x45", AmmoType.FMJ).id());
        var legacy = GunState.Round.decode("tacz:556x45|ap");
        assertEquals("m855a1", legacy.variant().id());
        var modern = GunState.Round.decode("tacz:556x45|ap|m995");
        assertEquals("m995", modern.variant().id());
        assertEquals("tacz:556x45|ap|m995", modern.encode());
    }
    @Test void variantPenetrationOrdering556() {
        loadDefaults();
        double m856 = AmmoVariants.resolve("tacz:556x45", "m856", AmmoType.TRACER).penetration();
        double m855 = AmmoVariants.resolve("tacz:556x45", "m855", AmmoType.FMJ).penetration();
        double m856a1 = AmmoVariants.resolve("tacz:556x45", "m856a1", AmmoType.TRACER).penetration();
        double m855a1 = AmmoVariants.resolve("tacz:556x45", "m855a1", AmmoType.AP).penetration();
        double m995 = AmmoVariants.resolve("tacz:556x45", "m995", AmmoType.AP).penetration();
        assertTrue(m856 < m855 && m855 < m856a1 && m856a1 < m855a1 && m855a1 < m995);
    }
    @Test void variantConfigParseAndBadJsonKeepsOld() {
        loadDefaults();
        int before = AmmoVariants.all().size();
        assertNotNull(AmmoVariants.replaceFromJson("{not json"));
        assertEquals(before, AmmoVariants.all().size());
        assertNotNull(AmmoVariants.replaceFromJson("{\"variants\":[]}"));
        assertEquals(before, AmmoVariants.all().size());
        // custom definition replaces the table
        String custom = "{\"variants\":[{\"caliber\":\"556x45\",\"id\":\"test\",\"name\":\"Test\","
            + "\"penetration\":99,\"damage\":2.0,\"type\":\"ap\"}]}";
        assertNull(AmmoVariants.replaceFromJson(custom));
        assertEquals(99, AmmoVariants.resolve("tacz:556x45", "test", AmmoType.AP).penetration());
        loadDefaults();
    }
    @Test void penetrationCurveMonotonic() {
        // more penetration -> more damage through; more armor -> less
        double prev = -1;
        for (double pen = 0; pen <= 80; pen += 10) {
            double f = AmmoVariants.penFactor(pen, 40, 8, 0.05);
            assertTrue(f > prev, "pen " + pen);
            prev = f;
        }
        prev = 2;
        for (double armor = 0; armor <= 60; armor += 10) {
            double f = AmmoVariants.penFactor(40, armor, 8, 0.05);
            assertTrue(f < prev, "armor " + armor);
            prev = f;
        }
        assertEquals(1.0, AmmoVariants.penFactor(10, 0, 8, 0.05)); // no armor
        double atThreshold = AmmoVariants.penFactor(40, 40, 8, 0.05);
        assertTrue(atThreshold > 0.4 && atThreshold < 0.65); // ~half at pen == rating
        assertTrue(AmmoVariants.penFactor(5, 60, 8, 0.05) >= 0.05);
        assertTrue(AmmoVariants.penFactor(80, 20, 8, 0.05) > 0.95);
    }
    @Test void productionCountByTier() {
        assertEquals(45, AmmoVariants.productionCount(45, 1));
        assertTrue(AmmoVariants.productionCount(45, 5) < AmmoVariants.productionCount(45, 3));
        assertTrue(AmmoVariants.productionCount(45, 3) < AmmoVariants.productionCount(45, 1));
        assertEquals(1, AmmoVariants.productionCount(3, 5));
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
    @Test void variantNaNClamped() {
        String custom = "{\"variants\":[{\"caliber\":\"556x45\",\"id\":\"nan\",\"name\":\"NaN\","
            + "\"penetration\":\"NaN\",\"damage\":\"NaN\",\"type\":\"ap\"}]}";
        assertNull(AmmoVariants.replaceFromJson(custom));
        var v = AmmoVariants.resolve("tacz:556x45", "nan", AmmoType.AP);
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
        assertNull(AmmoVariants.representativeOrNull("tacz:556x45", AmmoType.SUBSONIC));
        assertNull(AmmoVariants.representativeOrNull("tacz:9mm", AmmoType.TRACER));
        assertEquals("m855a1", AmmoVariants.representativeOrNull("tacz:556x45", AmmoType.AP).id());
        // safe fallback for display/migration is FMJ representative, never list head (Warmageddon)
        assertEquals("m855", AmmoVariants.representative("tacz:556x45", AmmoType.SUBSONIC).id());
        assertEquals("pst", AmmoVariants.representative("tacz:9mm", AmmoType.TRACER).id());
    }
    @Test void variantDefinitionLimits() {
        loadDefaults();
        int before = AmmoVariants.all().size();
        StringBuilder big = new StringBuilder("{\"variants\":[");
        for (int i = 0; i < AmmoVariants.MAX_VARIANTS + 1; i++) {
            if (i > 0) big.append(',');
            big.append("{\"caliber\":\"556x45\",\"id\":\"v").append(i).append("\"}");
        }
        big.append("]}");
        assertNotNull(AmmoVariants.replaceFromJson(big.toString()));
        assertEquals(before, AmmoVariants.all().size());
        String huge = "{\"variants\":[{\"caliber\":\"556x45\",\"id\":\"x\",\"name\":\""
            + "a".repeat(AmmoVariants.MAX_JSON_BYTES) + "\"}]}";
        assertNotNull(AmmoVariants.replaceFromJson(huge));
        assertEquals(before, AmmoVariants.all().size());
        loadDefaults();
    }
    @Test void serverVariantsRestoreLocal() {
        loadDefaults();
        int local = AmmoVariants.all().size();
        String custom = "{\"variants\":[{\"caliber\":\"556x45\",\"id\":\"srv\",\"name\":\"Srv\"}]}";
        assertNull(AmmoVariants.applyServerJson(custom));
        assertEquals(1, AmmoVariants.all().size());
        AmmoVariants.restoreLocal();
        assertEquals(local, AmmoVariants.all().size());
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
}
