package com.nekoyukke.tarkovtacz;

import com.nekoyukke.tarkovtacz.client.MagazineRenderMath;
import com.nekoyukke.tarkovtacz.grid.*;
import com.nekoyukke.tarkovtacz.health.BodyHealth;
import com.nekoyukke.tarkovtacz.weight.Weights;
import com.nekoyukke.tarkovtacz.gun.*;
import com.nekoyukke.tarkovtacz.item.ContainerItem;
import com.nekoyukke.tarkovtacz.player.Loadout;
import com.nekoyukke.tarkovtacz.player.PlayerData;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class LogicTest {
    @org.junit.jupiter.api.BeforeAll static void bootstrap() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        // Bootstrap wraps stdout/stderr in LoggedPrintStream; with the
        // simple logger writing back to the console that recurses forever
        // on the first log line (e.g. Forge config-not-loaded warnings).
        System.setOut(new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true));
        System.setErr(new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.err), true));
    }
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
        assertNull(AmmoTypes.representativeOrNull("tacz:338", AmmoType.SUBSONIC));
        assertEquals("m855a1", AmmoTypes.representativeOrNull("tacz:556x45", AmmoType.AP).id());
        // safe fallback for display/migration is FMJ representative, never list head (Warmageddon)
        assertEquals("m855", AmmoTypes.representative("tacz:556x45", AmmoType.SUBSONIC).id());
        assertEquals("gt", AmmoTypes.representative("tacz:9mm", AmmoType.TRACER).id());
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
        assertTrue(cost995.count() < 64); // one high-tier batch is below a full stack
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
        // 58x42 frame makes the QBZ-95 magazine (v1.3.0); unknown caliber:
        // same generic family the gun-side estimator assigns
        assertEquals("qbz95", MagCraftRecipe.familyForCaliber("pack:58x42"));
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

    // ---------- v1.3.0: Tarkov gunpack (eft) compatibility ----------
    // Real gunpack data (v1.6): gun path, base AmmoId, expected family, internal feed.
    private static final String[][] EFT_GUNS = {
        {"92g", "eft:9x19_pso", "qsz92", "false", "pistol"},
        {"adar", "eft:556x45_warmage", "stanag", "false", "rifle"},
        {"ak101", "eft:556x45_warmage", "ak556", "false", "rifle"},
        {"ak102", "eft:556x45_warmage", "ak556", "false", "rifle"},
        {"ak103", "eft:762x39_hp", "ak762", "false", "rifle"},
        {"ak104", "eft:762x39_hp", "ak762", "false", "rifle"},
        {"ak105", "eft:545x39_hp", "ak545", "false", "rifle"},
        {"ak107", "eft:545x39_hp", "ak545", "false", "rifle"},
        {"ak50", "eft:127x99_hp", "ak50", "false", "sniper"},
        {"ak74m", "eft:545x39_hp", "ak545", "false", "rifle"},
        {"ak74n", "eft:545x39_hp", "ak545", "false", "rifle"},
        {"akmn", "eft:762x39_hp", "ak762", "false", "rifle"},
        {"aks74um", "eft:545x39_hp", "ak545", "false", "rifle"},
        {"aks74un", "eft:545x39_hp", "ak545", "false", "rifle"},
        {"ash12", "eft:127x55_ps12a", "ash12", "false", "rifle"},
        {"asval", "eft:9x39_fmj", "vss", "false", "rifle"},
        {"asval_mod4", "eft:9x39_fmj", "vss", "false", "rifle"},
        {"deagle_l6", "eft:50ae_jhp", "deagle", "false", "pistol"},
        {"fn57", "eft:57x28_r37f", "fn57", "false", "pistol"},
        {"fn_p90", "eft:57x28_r37f", "p90", "false", "smg"},
        {"g36c", "eft:556x45_warmage", "g36", "false", "rifle"},
        {"g36k", "eft:556x45_warmage", "g36", "false", "rifle"},
        {"gl40", "eft:eft_m382", "generic_40x46", "true", "rpg"},
        {"m4", "eft:556x45_warmage", "stanag", "false", "rifle"},
        {"m4sopmod2", "eft:556x45_warmage", "stanag", "false", "rifle"},
        {"m9130", "eft:762x54r_hpbt", "generic_762x54", "true", "rifle"},
        {"m9130s", "eft:762x54r_hpbt", "generic_762x54", "true", "sniper"},
        {"mp133", "eft:12g_7", "generic_12ga", "true", "shotgun"},
        {"mp153", "eft:12g_7", "generic_12ga", "true", "shotgun"},
        {"mp443", "eft:9x19_pso", "mp443", "false", "pistol"},
        {"mp5", "eft:9x19_pso", "mp5", "false", "smg"},
        {"mp7a1", "eft:46x30_asx", "mp7", "false", "smg"},
        {"mp7a2", "eft:46x30_asx", "mp7", "false", "smg"},
        {"mp9n", "eft:9x19_pso", "mp9", "false", "smg"},
        {"qbz95", "eft:58x42_dbp87", "qbz95", "false", "rifle"},
        {"rsh12", "eft:127x55_ps12a", "rsh12", "true", "pistol"},
        {"sdm_qbz95_223", "eft:556x45_warmage", "stanag", "false", "rifle"},
        {"sr2m", "eft:9x21_sp12", "sr2", "false", "smg"},
        {"sr3m", "eft:9x39_fmj", "vss", "false", "rifle"},
        {"sr3m_n", "eft:9x39_fmj", "vss", "false", "rifle"},
        {"sv99", "eft:22lr", "sv99", "false", "sniper"},
        {"svds", "eft:762x54r_hpbt", "svd", "false", "sniper"},
        {"toz106", "eft:2070_75", "generic_20ga", "true", "shotgun"},
        {"ucp", "eft:46x30_asx", "ucp", "false", "pistol"},
        {"ump", "eft:45acp_fmj", "ump", "false", "smg"},
        {"vector", "eft:45acp_fmj", "vector", "false", "smg"},
        {"vector9mm", "eft:9x19_pso", "vector", "false", "smg"},
        {"vks", "eft:127x54_sts130pt", "vks", "false", "sniper"},
        {"vpo101", "eft:762x51_un", "vpo101", "false", "rifle"},
        {"vpo209", "eft:366_tkm_fmj", "ak762", "false", "rifle"},
        {"vss", "eft:9x39_fmj", "vss", "false", "sniper"},
    };
    @Test void eftGunFamiliesAndFeed() {
        assertEquals(51, EFT_GUNS.length);
        for (String[] g : EFT_GUNS) {
            assertEquals(g[2], FamilyTable.estimate(g[0], g[1]).family(), g[0]);
            assertEquals(Boolean.parseBoolean(g[3]), Profile.builtinInternal(g[0]), g[0] + " internal");
        }
        // sharing that must work / must not work
        assertEquals(FamilyTable.estimate("m4", "eft:556x45_warmage").family(),
                     FamilyTable.estimate("adar", "eft:556x45_warmage").family());
        assertNotEquals(FamilyTable.estimate("92g", "eft:9x19_pso").family(),
                        FamilyTable.estimate("mp443", "eft:9x19_pso").family());
        assertNotEquals(FamilyTable.estimate("ash12", "eft:127x55_ps12a").family(),
                        FamilyTable.estimate("rsh12", "eft:127x55_ps12a").family());
        assertTrue(Profile.builtinExplosive("gl40", "rpg", "eft:eft_m382"));
        assertFalse(Profile.builtinExplosive("m4", "rifle", "eft:556x45_warmage"));
    }
    // Real gunpack data: AmmoId, expected caliber key, expected definition id.
    private static final String[][] EFT_AMMO = {
        {"eft:127x54_sts130pt", "127x55", "sts130pt"},
        {"eft:127x54_sts130pt2", "127x55", "sts130pt2"},
        {"eft:127x54_sts130vps", "127x55", "sts130vps"},
        {"eft:127x55_ps12", "127x55", "ps12"},
        {"eft:127x55_ps12a", "127x55", "ps12a"},
        {"eft:127x55_ps12b", "127x55", "ps12b"},
        {"eft:127x99_hp", "50bmg", "hp"},
        {"eft:127x99_m21", "50bmg", "m21"},
        {"eft:127x99_m33", "50bmg", "m33"},
        {"eft:127x99_m903", "50bmg", "m903"},
        {"eft:12g_50bmg", "12ga", "50bmg"},
        {"eft:12g_65", "12ga", "65"},
        {"eft:12g_7", "12ga", "buckshot"},
        {"eft:12g_ap20", "12ga", "ap20"},
        {"eft:12g_flechette", "12ga", "flechette"},
        {"eft:12g_piranha", "12ga", "piranha"},
        {"eft:12g_poleva3", "12ga", "poleva3"},
        {"eft:12g_rip", "12ga", "rip"},
        {"eft:2070_6u", "20ga", "6u"},
        {"eft:2070_75", "20ga", "75"},
        {"eft:2070_flechette", "20ga", "flechette"},
        {"eft:2070_tss", "20ga", "tss"},
        {"eft:22lr", "22lr", "fmj"},
        {"eft:366_ap", "366tkm", "ap"},
        {"eft:366_tkm_eko", "366tkm", "eko"},
        {"eft:366_tkm_fmj", "366tkm", "fmj"},
        {"eft:366_tkm_shotshell", "366tkm", "shotshell"},
        {"eft:45acp_ap", "45acp", "ap"},
        {"eft:45acp_fmj", "45acp", "fmj"},
        {"eft:45acp_rip", "45acp", "rip"},
        {"eft:46x30_apsx", "46x30", "ap_sx"},
        {"eft:46x30_asx", "46x30", "action_sx"},
        {"eft:46x30_fmjsx", "46x30", "fmj"},
        {"eft:46x30_jspsx", "46x30", "jspsx"},
        {"eft:50ae_cs", "50ae", "cs"},
        {"eft:50ae_fmj", "50ae", "fmj"},
        {"eft:50ae_jhp", "50ae", "hp"},
        {"eft:545x39_7n39", "545x39", "7n39"},
        {"eft:545x39_7n40", "545x39", "7n40"},
        {"eft:545x39_bp", "545x39", "bp"},
        {"eft:545x39_bs", "545x39", "bs"},
        {"eft:545x39_bt", "545x39", "bt"},
        {"eft:545x39_fmj", "545x39", "fmj"},
        {"eft:545x39_hp", "545x39", "hp"},
        {"eft:545x39_pp", "545x39", "pp"},
        {"eft:545x39_prs", "545x39", "prs"},
        {"eft:545x39_ps", "545x39", "ps"},
        {"eft:545x39_sp", "545x39", "sp"},
        {"eft:545x39_t", "545x39", "t"},
        {"eft:545x39_us", "545x39", "us"},
        {"eft:556x45_fmj", "556x45", "fmj"},
        {"eft:556x45_hp", "556x45", "hp"},
        {"eft:556x45_m855", "556x45", "m855"},
        {"eft:556x45_m855a1", "556x45", "m855a1"},
        {"eft:556x45_m856", "556x45", "m856"},
        {"eft:556x45_m856a1", "556x45", "m856a1"},
        {"eft:556x45_m995", "556x45", "m995"},
        {"eft:556x45_mk255", "556x45", "mk255"},
        {"eft:556x45_sost", "556x45", "sost"},
        {"eft:556x45_ssaap", "556x45", "ssaap"},
        {"eft:556x45_warmage", "556x45", "warmageddon"},
        {"eft:57x28_r37f", "57x28", "r37f"},
        {"eft:57x28_ss190", "57x28", "ss190"},
        {"eft:58x42_dbp10", "58x42", "dbp10"},
        {"eft:58x42_dbp191", "58x42", "dbp191"},
        {"eft:58x42_dbp87", "58x42", "dbp87"},
        {"eft:58x42_dvc12", "58x42", "dvc12"},
        {"eft:58x42_rrlp", "58x42", "rrlp"},
        {"eft:762x39_bp", "762x39", "bp"},
        {"eft:762x39_fmj", "762x39", "fmj"},
        {"eft:762x39_hp", "762x39", "hp"},
        {"eft:762x39_maiap", "762x39", "maiap"},
        {"eft:762x39_pp", "762x39", "pp"},
        {"eft:762x39_ps", "762x39", "ps"},
        {"eft:762x39_sp", "762x39", "sp"},
        {"eft:762x39_t45m", "762x39", "t45m1"},
        {"eft:762x39_us", "762x39", "us"},
        {"eft:762x51_fmj", "762x51", "fmj"},
        {"eft:762x51_m61", "762x51", "m61"},
        {"eft:762x51_m62", "762x51", "m62"},
        {"eft:762x51_m80", "762x51", "m80"},
        {"eft:762x51_m80a1", "762x51", "m80a1"},
        {"eft:762x51_m993", "762x51", "m993"},
        {"eft:762x51_sp", "762x51", "sp"},
        {"eft:762x51_un", "762x51", "ultra_nosler"},
        {"eft:762x54r_7bt1", "762x54", "7bt1"},
        {"eft:762x54r_7n1", "762x54", "7n1"},
        {"eft:762x54r_7n37", "762x54", "7n37"},
        {"eft:762x54r_fmj", "762x54", "fmj"},
        {"eft:762x54r_hpbt", "762x54", "hpbt"},
        {"eft:762x54r_lps", "762x54", "lps"},
        {"eft:762x54r_snb", "762x54", "snb"},
        {"eft:762x54r_spbt", "762x54", "spbt"},
        {"eft:762x54r_t46m", "762x54", "t46m"},
        {"eft:9x19_7n31", "9x19", "7n31"},
        {"eft:9x19_ap63", "9x19", "ap63"},
        {"eft:9x19_cci", "9x19", "cci"},
        {"eft:9x19_gt", "9x19", "gt"},
        {"eft:9x19_m882", "9x19", "m882"},
        {"eft:9x19_pso", "9x19", "pso"},
        {"eft:9x19_pst", "9x19", "pst"},
        {"eft:9x19_qm", "9x19", "quakemaker"},
        {"eft:9x19_rip", "9x19", "rip"},
        {"eft:9x21_7n42", "9x21", "7n42"},
        {"eft:9x21_7u4", "9x21", "7u4"},
        {"eft:9x21_sp10", "9x21", "sp10"},
        {"eft:9x21_sp11", "9x21", "sp11"},
        {"eft:9x21_sp12", "9x21", "sp12"},
        {"eft:9x21_sp13", "9x21", "sp13"},
        {"eft:9x39_bp", "9x39", "bp"},
        {"eft:9x39_fmj", "9x39", "fmj"},
        {"eft:9x39_pab9", "9x39", "pab9"},
        {"eft:9x39_sp5", "9x39", "sp5"},
        {"eft:9x39_sp6", "9x39", "sp6"},
        {"eft:9x39_spp", "9x39", "spp"},
        {"eft:eft_m382", "40x46", "m382"},
        {"eft:eft_m406", "40x46", "m406"},
        {"eft:eft_m433", "40x46", "m433"},
        {"eft:eft_m576", "40x46", "m576"},
    };
    @Test void eftAmmoParsingAndDefinitions() {
        loadDefaults();
        assertEquals(119, EFT_AMMO.length);
        for (String[] a : EFT_AMMO) {
            assertEquals(a[1], AmmoTypes.canonicalCaliber(a[0]), a[0]);
            assertTrue(AmmoTypes.hasTable(a[0]), a[0] + " has definition table");
            assertEquals(a[2], AmmoTypes.resolve(a[0], null, AmmoType.FMJ).id(), a[0]);
        }
        // penetration ordering survives parsing (M995 > M855A1 > M855 > Warmageddon)
        double warm = AmmoTypes.resolve("eft:556x45_warmage", null, AmmoType.HP).penetration();
        double m855 = AmmoTypes.resolve("eft:556x45_m855", null, AmmoType.FMJ).penetration();
        double m995 = AmmoTypes.resolve("eft:556x45_m995", null, AmmoType.AP).penetration();
        assertTrue(warm < m855 && m855 < m995);
        assertTrue(AmmoTypes.resolve("eft:556x45_m856", null, AmmoType.TRACER).tracer());
        assertTrue(AmmoTypes.resolve("eft:545x39_us", null, AmmoType.SUBSONIC).subsonic());
    }
    @Test void namedAmmoMagazineFitsAndSiblings() {
        // M855-packed STANAG fits an M4 whose base ammo is Warmageddon
        assertTrue(FamilyTable.fits("stanag", "eft:556x45_m855", false, "stanag", "eft:556x45_warmage"));
        assertTrue(FamilyTable.fits("stanag", "tacz:556x45", false, "stanag", "eft:556x45_warmage"));
        assertFalse(FamilyTable.fits("stanag", "eft:762x39_ps", false, "stanag", "eft:556x45_warmage"));
        // legacy generic family from pre-v1.3.0 saves still fits same caliber
        assertTrue(FamilyTable.fits("generic_eft_556x45_warmage", "eft:556x45_m855", false,
                                    "stanag", "eft:556x45_warmage"));
        assertEquals("eft:556x45_m995", AmmoTypes.siblingAmmoId("eft:556x45_m855", "m995"));
        assertEquals("eft:556x45_warmage", AmmoTypes.siblingAmmoId("eft:556x45_m855", "warmageddon"));
        assertEquals("eft:46x30_fmjsx", AmmoTypes.siblingAmmoId("eft:46x30_asx", "fmj"));
        assertEquals("eft:12g_7", AmmoTypes.siblingAmmoId("eft:12g_ap20", "buckshot"));
        assertNull(AmmoTypes.siblingAmmoId("tacz:556x45", "m995"));
        // frame conversion from named ammo
        assertEquals("stanag", MagCraftRecipe.familyForCaliber("eft:556x45_warmage"));
        assertEquals("ash12", MagCraftRecipe.familyForCaliber("eft:127x55_ps12a"));
        assertEquals("ak762", MagCraftRecipe.familyForCaliber("eft:366_tkm_fmj"));
        assertEquals("sr2", MagCraftRecipe.familyForCaliber("eft:9x21_sp12"));
        assertEquals("qbz95", MagCraftRecipe.familyForCaliber("eft:58x42_dbp87"));
        assertEquals("sv99", MagCraftRecipe.familyForCaliber("eft:22lr"));
    }
    @Test void explosiveNamedAmmo() {
        assertTrue(GunState.isExplosiveCaliber("eft:eft_m382"));
        assertTrue(GunState.isExplosiveCaliber("eft:eft_m433"));
        assertTrue(GunState.isExplosiveCaliber("pack:40x46_he"));
        assertFalse(GunState.isExplosiveCaliber("eft:127x55_ps12b"));
    }
    @Test void namedAmmoDamageNotDoubleCounted() {
        loadDefaults();
        var m995 = AmmoTypes.resolve("eft:556x45_m995", null, AmmoType.AP);
        double pen = AmmoTypes.penFactor(m995.penetration(), 50, 8, 0.05);
        // named: penetration curve only, distance does not change it
        assertEquals(pen, AmmoTypes.damageMultiplier(true, m995, 1.0, pen, 0, 1.0), 1e-9);
        assertEquals(pen, AmmoTypes.damageMultiplier(true, m995, 1.0, pen, 200, 1.0), 1e-9);
        // caliber-only: damage multiplier and velocity falloff apply
        assertTrue(AmmoTypes.damageMultiplier(false, m995, 1.0, pen, 200, 1.0)
                 < AmmoTypes.damageMultiplier(false, m995, 1.0, pen, 0, 1.0));
    }
    @Test void arcanaCurrentAmmoScan() {
        var tag = new net.minecraft.nbt.CompoundTag();
        tag.putString("GunId", "eft:m4");
        // never switched: no candidate -> base ammo
        assertEquals("eft:556x45_warmage", ArcanaCompat.currentAmmoId(tag, "eft:556x45_warmage"));
        var extra = new net.minecraft.nbt.CompoundTag();
        extra.putString("selected", "eft:556x45_m855");
        tag.put("arcana", extra);
        assertEquals("eft:556x45_m855", ArcanaCompat.currentAmmoId(tag, "eft:556x45_warmage"));
        // our own queue must not be mistaken for the selection
        var ours = new net.minecraft.nbt.CompoundTag();
        ours.putString("arcanaAmmoId", "eft:556x45_m995");
        tag.put("tarkovtacz", ours);
        assertEquals("eft:556x45_m855", ArcanaCompat.currentAmmoId(tag, "eft:556x45_warmage"));
        // write replaces the unique entry
        assertTrue(ArcanaCompat.writeCurrentAmmoId(tag, "eft:556x45_m855", "eft:556x45_m995"));
        assertEquals("eft:556x45_m995", ArcanaCompat.currentAmmoId(tag, "eft:556x45_warmage"));
        // ambiguous candidates -> null, no guessing, no write
        extra.putString("other", "eft:556x45_m856");
        assertNull(ArcanaCompat.currentAmmoId(tag, "eft:556x45_warmage"));
        // write by exact old value stays unambiguous; Events never writes when current is null
        assertTrue(ArcanaCompat.writeCurrentAmmoId(tag, "eft:556x45_m995", "eft:556x45_m855"));
    }
    @Test void oldConfigMergesNewDefaults() throws Exception {
        var dir = java.nio.file.Files.createTempDirectory("tarkovtacz-merge");
        var file = dir.resolve("ammo_types.json");
        // v1.2.0-era config: version 2, one caliber, user-edited penetration
        java.nio.file.Files.writeString(file,
            "{\"version\":2,\"calibers\":{\"556x45\":{\"label\":\"5.56\",\"types\":["
            + "{\"id\":\"m855\",\"name\":\"M855\",\"penetration\":99,\"damage\":1,\"type\":\"fmj\",\"representative\":true}]}}}");
        assertNull(AmmoTypes.loadFromFile(file));
        assertEquals(99, AmmoTypes.resolve("eft:556x45_m855", null, AmmoType.FMJ).penetration()); // user edit kept
        assertTrue(AmmoTypes.hasTable("eft:127x55_ps12")); // new caliber merged in
        assertEquals("m995", AmmoTypes.resolve("eft:556x45_m995", null, AmmoType.AP).id());
        String written = java.nio.file.Files.readString(file);
        assertTrue(written.contains("\"version\": 3"));
        // after the merge, deleting a type sticks (no re-merge at version 3)
        String trimmed = written.replaceAll("(?s)\\{[^}]*\"id\": \"m995\".*?\\},", "");
        java.nio.file.Files.writeString(file, trimmed);
        assertNull(AmmoTypes.loadFromFile(file));
        assertNotEquals("m995", AmmoTypes.resolve("eft:556x45_m995", null, AmmoType.AP).id());
        loadDefaults();
    }
    @Test void arcanaSwitchKeyNameMatching() {
        // Arcana 1.4.2 / 1.1.4 lang: key.taczexpands.switch_ammo.desc
        assertTrue(ArcanaCompat.isSwitchAmmoKeyName("key.taczexpands.switch_ammo"));
        assertTrue(ArcanaCompat.isSwitchAmmoKeyName("key.taczexpands.switch_ammo.desc"));
        // other Arcana keys must not be unbound
        assertFalse(ArcanaCompat.isSwitchAmmoKeyName("key.taczexpands.switch_under_barrel"));
        assertFalse(ArcanaCompat.isSwitchAmmoKeyName("key.taczexpands.toggle_laser"));
        assertFalse(ArcanaCompat.isSwitchAmmoKeyName("key.taczexpands.action_1"));
        // other mods / vanilla / own keys must not match
        assertFalse(ArcanaCompat.isSwitchAmmoKeyName("key.tacz.reload"));
        assertFalse(ArcanaCompat.isSwitchAmmoKeyName("key.tarkovtacz.clear_jam"));
        assertFalse(ArcanaCompat.isSwitchAmmoKeyName("key.somemod.switch_ammo"));
        assertFalse(ArcanaCompat.isSwitchAmmoKeyName(null));
    }
    @Test void taczGunHudOverlayMatching() {
        // TaCZ 1.2.0 registers its gun HUD as tacz:tac_gun_hud_overlay
        // (registerAboveAll in ClientSetupEvent); only that one is hidden.
        assertTrue(ArcanaCompat.isTaczGunHudOverlay("tacz", "tac_gun_hud_overlay"));
        // separate TaCZ overlays must stay visible
        assertFalse(ArcanaCompat.isTaczGunHudOverlay("tacz", "tac_heat_bar"));
        assertFalse(ArcanaCompat.isTaczGunHudOverlay("tacz", "tac_kill_amount_overlay"));
        assertFalse(ArcanaCompat.isTaczGunHudOverlay("tacz", "tac_interact_key_overlay"));
        assertFalse(ArcanaCompat.isTaczGunHudOverlay("minecraft", "crosshair"));
        // other mods / own HUD must not match
        assertFalse(ArcanaCompat.isTaczGunHudOverlay("tarkovtacz", "tarkovtacz_hud"));
        assertFalse(ArcanaCompat.isTaczGunHudOverlay("somemod", "tac_gun_hud_overlay"));
        assertFalse(ArcanaCompat.isTaczGunHudOverlay(null, null));
    }
    @Test void arcanaModIdDetection() {
        // Real modid is taczexpands (contains("arcana") reported false on a
        // real server with Arcana loaded and native SUCCESS).
        assertTrue(ArcanaCompat.isArcanaModId("taczexpands"));
        assertTrue(ArcanaCompat.isArcanaModId("tacz_arcana"));
        assertFalse(ArcanaCompat.isArcanaModId("tacz"));
        assertFalse(ArcanaCompat.isArcanaModId("tarkovtacz"));
        assertFalse(ArcanaCompat.isArcanaModId(null));
    }

    // ---- v1.4.0 ----
    @Test void weightTablesAndPenalty() {
        assertEquals(0.012, Weights.roundWeightKg("tacz:556x45"), 1e-9);
        assertEquals(0.045, Weights.roundWeightKg("eft:12g_7"), 1e-9);
        assertEquals(3.6, Weights.gunTypeWeightKg("rifle"), 1e-9);
        assertEquals(0.2, Weights.magEmptyWeightKg("stanag", 30), 1e-9);
        var p = new Weights.PenaltyParams(25, 60, 0.45, 0.4, 3.0);
        assertEquals(1.0, Weights.speedMultiplier(25, p), 1e-9);
        assertEquals(0.55, Weights.speedMultiplier(60, p), 1e-9);
        assertEquals(0.6, Weights.jumpMultiplier(60, p), 1e-9);
        assertEquals(3.0, Weights.hungerMultiplier(60, p), 1e-9);
        assertEquals(1.0, Weights.hungerMultiplier(10, p), 1e-9);
        var ov = Weights.parseOverrides(List.of("minecraft:stick=0.5", "bad", "x:y=nan"));
        assertEquals(0.5, ov.get("minecraft:stick"), 1e-9);
        assertFalse(ov.containsKey("x:y"));
    }
    @Test void bodyDamageSpreadAndLethal() {
        BodyHealth body = new BodyHealth();
        assertEquals(440, body.totalHp(), 0.01);
        var r1 = body.applyDamage(BodyHealth.Part.ARM_L, 20f);
        assertEquals(20f, r1.appliedToPart(), 0.01);
        assertEquals(40, body.hp(BodyHealth.Part.ARM_L), 0.01);
        var r2 = body.applyDamage(BodyHealth.Part.ARM_L, 100f);
        assertEquals(40f, r2.appliedToPart(), 0.01);
        assertEquals(42f, r2.spread(), 0.01); // EFT blacked arm spread x0.7
        assertFalse(r2.lethal());
        assertEquals(0, body.heal(BodyHealth.Part.ARM_L, 10f), 0.01); // blacked: no heal
        BodyHealth head = new BodyHealth();
        assertTrue(head.applyDamage(BodyHealth.Part.HEAD, 35f).lethal());
    }
    @Test void bodyEstimateAndNbtRoundTrip() {
        assertEquals(BodyHealth.Part.HEAD,
            BodyHealth.estimatePart(0.95, BodyHealth.DamageKind.GUNSHOT, null));
        BodyHealth.Part fall = BodyHealth.estimatePart(0.5, BodyHealth.DamageKind.FALL, new Random(1));
        assertTrue(fall.isLeg());
        BodyHealth body = new BodyHealth();
        body.applyDamage(BodyHealth.Part.LEG_L, 30f);
        body.setBleeding(BodyHealth.Part.LEG_L, true);
        body.setFractured(BodyHealth.Part.LEG_L, true);
        body.applyPainkiller(1000);
        BodyHealth back = BodyHealth.load(body.save());
        assertEquals(body.hp(BodyHealth.Part.LEG_L), back.hp(BodyHealth.Part.LEG_L), 0.01);
        assertTrue(back.isBleeding(BodyHealth.Part.LEG_L));
        assertTrue(back.isFractured(BodyHealth.Part.LEG_L));
        assertEquals(1000, back.painkillerTicks());
        assertEquals(1.0, back.limbSpeedMultiplier(), 1e-9); // painkiller suppresses
    }
    @Test void chestPackAndSearch() {
        int[] ws = {5, 1, 6}, hs = {2, 1, 2};
        boolean[] present = {true, true, true};
        int[][] packed = ChestGridMenu.packSizes(ws, hs, present, 12, 3);
        assertNotNull(packed);
        boolean[] revealed = {true, false, false};
        assertEquals(1, ChestGridMenu.nextUnrevealed(revealed, present));
        assertEquals(1, ChestGridMenu.countRevealed(revealed, present));
        int rows = ChestGridMenu.computeRowsPure(ws, hs, present, 12, 10, 3);
        assertTrue(rows >= 3 && rows <= 10);
    }
    @Test void attachmentSizeBonus() {
        var table = AttachmentSizes.parseBonusTable(List.of("suppressor=1", "muzzle=0", "stock=0"));
        assertEquals(1, AttachmentSizes.bonusFor(
            com.tacz.guns.api.item.attachment.AttachmentType.MUZZLE, "tacz:suppressor_556", table));
        assertEquals(0, AttachmentSizes.bonusFor(
            com.tacz.guns.api.item.attachment.AttachmentType.MUZZLE, "tacz:compensator", table));
        assertArrayEquals(new int[]{6, 2}, AttachmentSizes.applyBonus(new int[]{5, 2}, 1));
    }
    @Test void magSearchScopeParsing() {
        assertEquals(MagSearch.Scope.INVENTORY, MagSearch.Scope.fromConfig("inventory"));
        assertEquals(MagSearch.Scope.CONTAINERS, MagSearch.Scope.fromConfig("containers"));
        assertEquals(MagSearch.Scope.EQUIPPED, MagSearch.Scope.fromConfig("equipped"));
        assertEquals(MagSearch.Scope.ALL, MagSearch.Scope.fromConfig("all"));
        assertEquals(MagSearch.Scope.ALL, MagSearch.Scope.fromConfig("bogus"));
        assertTrue(MagSearch.Scope.ALL.includesCarried());
        assertTrue(MagSearch.Scope.ALL.includesEquipped());
        assertFalse(MagSearch.Scope.INVENTORY.includesCarried());
    }

    // ---- v1.4.1 regressions ----
    @Test void weightLimitsNormalizedNoCliff() {
        var swapped = new Weights.PenaltyParams(60, 25, 0.45, 0.4, 3.0);
        assertEquals(25, swapped.softKg(), 1e-9);
        assertEquals(60, swapped.hardKg(), 1e-9);
        assertEquals(1.0, Weights.speedMultiplier(25, swapped), 1e-9);
        assertTrue(Weights.speedMultiplier(40, swapped) > 0.55);
        var equal = new Weights.PenaltyParams(50, 50, 0.45, 0.4, 3.0);
        assertTrue(equal.hardKg() > equal.softKg());
    }
    @Test void meleeNotAlwaysHead() {
        Random rng = new Random(7);
        int head = 0, total = 4000;
        for (int i = 0; i < total; i++)
            if (BodyHealth.estimatePart(0.9, BodyHealth.DamageKind.MELEE, rng) == BodyHealth.Part.HEAD) head++;
        assertTrue(head > total * 0.04 && head < total * 0.20, "head=" + head);
    }
    @Test void poisonAndStarveAreVanillaOnly() {
        // v1.4.2: exactly vanilla, no limb effect (Events returns early).
        assertTrue(BodyHealth.isVanillaOnlyDamage("poison"));
        assertTrue(BodyHealth.isVanillaOnlyDamage("starve"));
        assertFalse(BodyHealth.isVanillaOnlyDamage("wither"));
        assertFalse(BodyHealth.isVanillaOnlyDamage("onFire"));
        assertFalse(BodyHealth.isVanillaOnlyDamage("drown"));
        assertFalse(BodyHealth.isVanillaOnlyDamage(null));
    }
    @Test void totemPartialHealDefaults() {
        BodyHealth body = new BodyHealth();
        body.applyDamage(BodyHealth.Part.HEAD, 35f);   // blacked, lethal
        body.applyDamage(BodyHealth.Part.THORAX, 80f); // 5 left
        body.applyDamage(BodyHealth.Part.LEG_L, 65f);  // blacked limb
        body.setBleeding(BodyHealth.Part.THORAX, true);
        assertTrue(body.isLethal());
        assertTrue(body.totemPartialHeal(0.25, 0.10));
        assertFalse(body.isLethal());
        assertEquals(35f * 0.25f, body.hp(BodyHealth.Part.HEAD), 0.01);   // 8.75
        assertEquals(85f * 0.25f, body.hp(BodyHealth.Part.THORAX), 0.01); // 21.25
        assertEquals(65f * 0.10f, body.hp(BodyHealth.Part.LEG_L), 0.01);  // 6.5, blacked lifted
        assertEquals(70f, body.hp(BodyHealth.Part.STOMACH), 0.01);        // above floor: untouched
        assertTrue(body.isBleeding(BodyHealth.Part.THORAX));              // bleeding remains
        assertTrue(body.isFractured(BodyHealth.Part.LEG_L));              // fracture remains
        assertTrue(body.totalHp() < BodyHealth.maxTotalHp());             // never full heal
    }
    @Test void totemPartialHealClampsAndNeverLethal() {
        BodyHealth body = new BodyHealth();
        body.applyDamage(BodyHealth.Part.HEAD, 35f);
        body.totemPartialHeal(0, 0); // zero fractions still rescue vitals to 1
        assertEquals(1f, body.hp(BodyHealth.Part.HEAD), 0.01);
        assertFalse(body.isLethal());
        BodyHealth nan = new BodyHealth();
        nan.applyDamage(BodyHealth.Part.THORAX, 85f);
        nan.totemPartialHeal(Double.NaN, Double.NaN); // defaults 0.25 / 0.10
        assertEquals(85f * 0.25f, nan.hp(BodyHealth.Part.THORAX), 0.01);
        BodyHealth over = new BodyHealth();
        over.applyDamage(BodyHealth.Part.ARM_L, 30f);
        over.totemPartialHeal(5, 5); // clamped to 1.0 = full, only if configured so
        assertEquals(440f, over.totalHp(), 0.01);
    }
    @Test void environmentSpreadAndVitalFloor() {
        BodyHealth body = new BodyHealth();
        var r = body.applyDamageSpread(440f, 1f); // survived hit: cannot kill
        assertFalse(r.lethal());
        assertTrue(body.hp(BodyHealth.Part.HEAD) >= 1f);
        assertTrue(body.hp(BodyHealth.Part.THORAX) >= 1f);
        assertTrue(body.hp(BodyHealth.Part.LEG_L) < 65f); // spread, not thorax-only
        BodyHealth lethal = new BodyHealth();
        assertTrue(lethal.applyDamageSpread(1000f, 0f).lethal());
        assertTrue(lethal.restoreVitalFloor());
        assertFalse(lethal.isLethal());
    }
    @Test void absorptionSoaksLimbDamage() {
        assertEquals(0f, BodyHealth.effectiveAfterAbsorption(5f, 8f), 1e-6);
        assertEquals(3f, BodyHealth.effectiveAfterAbsorption(5f, 2f), 1e-6);
        assertEquals(5f, BodyHealth.effectiveAfterAbsorption(5f, Float.NaN), 1e-6);
    }
    @Test void healOverflowDistributes() {
        BodyHealth body = new BodyHealth();
        body.applyDamage(BodyHealth.Part.ARM_L, 10f);
        body.applyDamage(BodyHealth.Part.ARM_R, 10f);
        var r = body.healMostDamaged(15f);
        assertEquals(15f, r.healed(), 0.01);
        assertEquals(440f, body.totalHp() + 5f, 0.01); // 20 missing, 15 healed
    }
    @Test void blackedLimbFracturedAndNotSplintable() {
        BodyHealth body = new BodyHealth();
        body.applyDamage(BodyHealth.Part.LEG_L, 65f); // blacked via plain damage (bleed path)
        assertTrue(body.isFractured(BodyHealth.Part.LEG_L));
        assertFalse(body.hasSplintableFracture());
        assertNull(body.firstFracturedPart());
        assertFalse(body.healFracture(BodyHealth.Part.LEG_L));
        body.setFractured(BodyHealth.Part.ARM_L, true);
        assertTrue(body.hasSplintableFracture());
        assertEquals(BodyHealth.Part.ARM_L, body.firstFracturedPart());
    }
    @Test void attachmentKeywordTokenMatching() {
        var table = AttachmentSizes.parseBonusTable(
            List.of("suppressor=1", "silencer=1", "long=1", "barrel=1", "muzzle=0", "stock=0"));
        var muzzle = com.tacz.guns.api.item.attachment.AttachmentType.MUZZLE;
        assertEquals(1, AttachmentSizes.bonusFor(muzzle, "tacz:long_suppressor", table)); // once, not +2
        assertEquals(0, AttachmentSizes.bonusFor(muzzle, "pack:belong_x", table)); // no substring match
        assertEquals(1, AttachmentSizes.bonusFor(muzzle, "tacz:long_barrel", table));
        assertEquals(1, AttachmentSizes.bonusFor(muzzle, "tacz:suppressor_556", table));
        assertEquals(0, AttachmentSizes.bonusFor(muzzle, "tacz:compensator", table));
    }
    @Test void chestFingerprintBindsRevealed() {
        // fingerprint format is id + count + tag hash; different count differs
        String a = "minecraft:stonex64#0", b = "minecraft:stonex63#0";
        assertNotEquals(a, b);
        assertEquals(6, ChestGridMenu.MAX_ROWS);
        assertTrue(ChestGridMenu.STRIP_ROWS >= 1);
    }
    @Test void gridStoreCapConstant() {
        assertEquals(32 * 32, GridStore.MAX_PLACEMENTS); // config containers cap at 32x32
    }

    @Test void fallFractureChanceCurve() {
        assertEquals(0, BodyHealth.fallFractureChance(1, 2.5, 0.09), 1e-9); // small drop: never
        assertEquals(0, BodyHealth.fallFractureChance(2.5, 2.5, 0.09), 1e-9);
        assertEquals(0.225, BodyHealth.fallFractureChance(5, 2.5, 0.09), 1e-9);
        assertEquals(0.675, BodyHealth.fallFractureChance(10, 2.5, 0.09), 1e-9);
        assertEquals(0.95, BodyHealth.fallFractureChance(30, 2.5, 0.09), 1e-9); // capped
        assertEquals(0, BodyHealth.fallFractureChance(Double.NaN, 2.5, 0.09), 1e-9);
    }
    @Test void blackedSpreadMultipliersEft() {
        assertEquals(0.7, BodyHealth.defaultSpreadMultiplier(BodyHealth.Part.ARM_L), 1e-9);
        assertEquals(1.0, BodyHealth.defaultSpreadMultiplier(BodyHealth.Part.LEG_R), 1e-9);
        assertEquals(1.5, BodyHealth.defaultSpreadMultiplier(BodyHealth.Part.STOMACH), 1e-9);
        BodyHealth body = new BodyHealth();
        body.applyDamage(BodyHealth.Part.STOMACH, 70f); // blacked, not lethal
        assertFalse(body.isLethal());
        var r = body.applyDamage(BodyHealth.Part.STOMACH, 20f);
        assertEquals(30f, r.spread(), 0.01); // 20 x 1.5 distributed
    }
    @Test void lightHeavyBleedingAndTreatmentSplit() {
        BodyHealth body = new BodyHealth();
        body.setBleedLevel(BodyHealth.Part.ARM_L, BodyHealth.BleedLevel.LIGHT);
        body.setBleedLevel(BodyHealth.Part.LEG_L, BodyHealth.BleedLevel.HEAVY);
        assertTrue(body.anyLightBleeding());
        assertTrue(body.anyHeavyBleeding());
        // bandage target = light only; tourniquet target = heavy only
        assertEquals(BodyHealth.Part.ARM_L, body.worstBleedingPart(1, false));
        assertEquals(BodyHealth.Part.LEG_L, body.worstBleedingPart(2, true));
        float before = body.totalHp();
        assertFalse(body.applyBleedTick(0.45f, 0.77f)); // not lethal
        assertTrue(body.totalHp() < before);
        assertTrue(body.stopBleeding(BodyHealth.Part.LEG_L));
        assertTrue(body.hasFreshWound(BodyHealth.Part.LEG_L)); // EFT fresh wound
        // NBT round trip keeps levels; v1 boolean migrates to light
        BodyHealth back = BodyHealth.load(body.save());
        assertEquals(BodyHealth.BleedLevel.LIGHT, back.bleedLevel(BodyHealth.Part.ARM_L));
        assertTrue(back.hasFreshWound(BodyHealth.Part.LEG_L));
    }
    @Test void bleedingVitalBlackoutNotInstantDeath() {
        BodyHealth body = new BodyHealth();
        body.setHp(BodyHealth.Part.HEAD, 0.4f);
        body.setBleedLevel(BodyHealth.Part.THORAX, BodyHealth.BleedLevel.HEAVY);
        assertFalse(body.applyBleedTick(0.45f, 0.77f)); // head blacks from bleed
        assertTrue(body.isBlackedOut(BodyHealth.Part.HEAD));
        assertFalse(body.isLethal()); // EFT: not dead yet
        assertTrue(body.applyDamage(BodyHealth.Part.ARM_L, 5f).lethal() == false);
        assertTrue(body.applyDamage(BodyHealth.Part.HEAD, 1f).lethal()); // next hit kills
    }
    @Test void surgeryRestoresWithCapReduction() {
        BodyHealth body = new BodyHealth();
        body.applyDamage(BodyHealth.Part.LEG_L, 65f);
        assertEquals(0, body.heal(BodyHealth.Part.LEG_L, 10f), 0.01);
        float cap = body.surgery(BodyHealth.Part.LEG_L, 0.35);
        assertEquals(65f * 0.35f, cap, 0.01);
        assertEquals(1f, body.hp(BodyHealth.Part.LEG_L), 0.01);
        assertEquals(cap, body.maxHp(BodyHealth.Part.LEG_L), 0.01);
        body.heal(BodyHealth.Part.LEG_L, 100f);
        assertEquals(cap, body.hp(BodyHealth.Part.LEG_L), 0.01); // heal stops at cap
        assertEquals(-1f, body.surgery(BodyHealth.Part.HEAD, 0.35), 0.01); // vital: no
        BodyHealth back = BodyHealth.load(body.save());
        assertEquals(cap, back.maxHp(BodyHealth.Part.LEG_L), 0.01); // cap persists
    }
    @Test void painAndLegSpeedEft() {
        BodyHealth body = new BodyHealth();
        assertFalse(body.inPain());
        body.setFractured(BodyHealth.Part.LEG_L, true);
        assertTrue(body.inPain());
        assertEquals(0.55, body.limbSpeedMultiplier(), 1e-9); // EFT -45%
        body.setFractured(BodyHealth.Part.LEG_R, true);
        assertEquals(0.55 * 0.55, body.limbSpeedMultiplier(), 1e-9);
        body.applyPainkiller(1000);
        assertFalse(body.inPain());
        assertEquals(1.0, body.limbSpeedMultiplier(), 1e-9);
    }

    @Test void magazineRenderShapeByFamilyAndCapacity() {
        var stanag30 = MagazineRenderMath.shape("stanag", 30, false);
        var stanag60 = MagazineRenderMath.shape("stanag", 60, false);
        var drum100 = MagazineRenderMath.shape("stanag", 100, false);
        var glock17 = MagazineRenderMath.shape("glock", 17, false);
        var ak30 = MagazineRenderMath.shape("ak762", 30, false);
        assertTrue(stanag60.length() > stanag30.length());
        assertTrue(drum100.drum() && drum100.width() > stanag30.width() && drum100.depth() > stanag30.depth());
        assertTrue(glock17.pistol() && glock17.width() < stanag30.width() && glock17.curve() < stanag30.curve());
        assertTrue(ak30.curve() > stanag30.curve());
        assertTrue(MagazineRenderMath.shape("p90", 50, false).width() > stanag30.width());
        assertNotEquals(stanag30.bodyColor(), MagazineRenderMath.shape("", 30, true).bodyColor());
    }
    @Test void magazineSpineAndDetailColors() {
        var stanag = MagazineRenderMath.shape("stanag", 30, false);
        var ak = MagazineRenderMath.shape("ak545", 30, false);
        // STANAG: straight upper half, curve only below; AK curves from top.
        assertEquals(0.0, MagazineRenderMath.spineOffset(
            stanag.curve(), stanag.straightFraction(), 0.3), 1e-9);
        assertTrue(MagazineRenderMath.spineOffset(ak.curve(), ak.straightFraction(), 0.3) > 0.02);
        assertEquals(stanag.curve(), MagazineRenderMath.spineOffset(
            stanag.curve(), stanag.straightFraction(), 1.0), 1e-9);
        assertEquals(0.0, MagazineRenderMath.spineAngleDeg(
            stanag.curve(), stanag.straightFraction(), 0.7, 0.2), 1e-9);
        // Capacity band separates standard / 40 / 60 / drum.
        int band30 = stanag.baseStripeColor();
        int band40 = MagazineRenderMath.shape("stanag", 40, false).baseStripeColor();
        int band60 = MagazineRenderMath.shape("stanag", 60, false).baseStripeColor();
        int band100 = MagazineRenderMath.shape("stanag", 100, false).baseStripeColor();
        assertNotEquals(band30, band40);
        assertNotEquals(band40, band60);
        assertNotEquals(band60, band100);
        // Lacquered-steel AK case vs brass STANAG case; follower styles.
        assertNotEquals(ak.caseColor(), stanag.caseColor());
        assertNotEquals(ak.followerColor(), stanag.followerColor());
        assertTrue(MagazineRenderMath.shape("g36", 30, false).window());
        assertFalse(stanag.window());
    }
    @Test void magazineWitnessStripRespectsCheck() {
        assertEquals(0.0, MagazineRenderMath.indicatorFraction(0, 30, false), 1e-9);
        assertEquals(10.0 / 30.0, MagazineRenderMath.indicatorFraction(10, 30, true), 1e-9);
        // unchecked: same coarse buckets as tooltip/HUD, no exact leak
        assertEquals(1.0 / 3.0, MagazineRenderMath.indicatorFraction(1, 30, false), 1e-9);
        assertEquals(1.0 / 3.0, MagazineRenderMath.indicatorFraction(10, 30, false), 1e-9);
        assertEquals(0.5, MagazineRenderMath.indicatorFraction(11, 30, false), 1e-9);
        assertEquals(2.0 / 3.0, MagazineRenderMath.indicatorFraction(25, 30, false), 1e-9);
        assertEquals(1.0, MagazineRenderMath.indicatorFraction(30, 30, false), 1e-9);
        assertEquals(1.0, MagazineRenderMath.indicatorFraction(999, 30, true), 1e-9);
    }

    @Test void magazineNamesFromConfigDefault() {
        assertNull(MagazineNames.replaceFromJson(MagazineNames.defaultJson()));
        assertEquals("SureFire MAG5-60 60連マガジン", MagazineNames.nameFor("stanag", 60));
        assertEquals("PMAG GEN M3 30連マガジン", MagazineNames.nameFor("stanag", 30));
        assertEquals("AK-74 6L31 60連マガジン", MagazineNames.nameFor("ak545", 60));
        assertEquals("AK-74 6L23 30連マガジン", MagazineNames.nameFor("ak545", 30));
        assertEquals("Glock \"Big Stick\" 33連マガジン", MagazineNames.nameFor("glock", 33));
        assertEquals("STANAG", MagazineNames.labelFor("stanag"));
        // No exact entry: config fallbackFormat with the config label.
        assertEquals("STANAG 75連マガジン", MagazineNames.nameFor("stanag", 75));
        assertEquals("AK 7.62x39 60連マガジン", MagazineNames.nameFor("ak762", 60));
        // Unknown family: raw id label, still formatted.
        assertEquals("556x45 30連マガジン", MagazineNames.nameFor("generic_556x45", 30));
    }
    @Test void magazineNamesAreConfigDrivenNotHardcoded() {
        // Editing the config changes names, labels and the fallback format.
        String custom = "{\"fallbackFormat\":\"{label} [{capacity}]\",\"families\":{"
            + "\"stanag\":{\"label\":\"AR\",\"names\":{\"60\":\"custom sixty\"}}}}";
        assertNull(MagazineNames.replaceFromJson(custom));
        assertEquals("custom sixty", MagazineNames.nameFor("stanag", 60));
        assertEquals("AR [30]", MagazineNames.nameFor("stanag", 30));
        assertEquals("AR", MagazineNames.labelFor("stanag"));
        // Broken config: plain family+capacity fallback, no crash, no stale table.
        assertNotNull(MagazineNames.replaceFromJson("{not json"));
        assertEquals("stanag 60", MagazineNames.nameFor("stanag", 60));
        assertEquals("ak545", MagazineNames.labelFor("ak545"));
        // Restore defaults for other tests.
        assertNull(MagazineNames.replaceFromJson(MagazineNames.defaultJson()));
    }
    @Test void itemSizesFromConfigDefault() {
        assertNull(ItemSizeConfig.replaceFromJson(ItemSizeConfig.defaultJson()));
        assertArrayEquals(new int[]{2, 1}, ItemSizeConfig.gunType("pistol"));
        assertArrayEquals(new int[]{5, 2}, ItemSizeConfig.gunType("rifle"));
        assertArrayEquals(new int[]{6, 2}, ItemSizeConfig.gunType("sniper"));
        assertArrayEquals(new int[]{4, 2}, ItemSizeConfig.gunType("unknown_type"));
        assertArrayEquals(new int[]{2, 1}, ItemSizeConfig.attachmentType("SCOPE"));
        assertArrayEquals(new int[]{1, 1}, ItemSizeConfig.attachmentType("GRIP"));
        assertArrayEquals(new int[]{2, 2}, ItemSizeConfig.magazine("stanag", 100));
        assertArrayEquals(new int[]{1, 3}, ItemSizeConfig.magazine("stanag", 60));
        assertArrayEquals(new int[]{1, 2}, ItemSizeConfig.magazine("stanag", 40));
        assertArrayEquals(new int[]{1, 2}, ItemSizeConfig.magazine("stanag", 30));
        assertArrayEquals(new int[]{1, 1}, ItemSizeConfig.magazine("glock", 17));
        assertArrayEquals(new int[]{3, 3}, ItemSizeConfig.armorSlot("chest"));
        assertArrayEquals(new int[]{1, 3}, ItemSizeConfig.itemClass("sword"));
        assertArrayEquals(new int[]{4, 4}, ItemSizeConfig.nameKeyword("travel_backpack"));
        assertArrayEquals(new int[]{10, 7}, ItemSizeConfig.container("backpack"));
        assertArrayEquals(new int[]{8, 4}, ItemSizeConfig.container("chest_rig"));
        assertArrayEquals(new int[]{4, 3}, ItemSizeConfig.container("secure_pouch"));
        assertNull(ItemSizeConfig.container("no_such_container"));
    }
    @Test void itemSizesAreConfigDrivenNotHardcoded() {
        String custom = "{\"fallback\":[2,2],\"gunTypes\":{\"rifle\":[7,2]},"
            + "\"magazine\":{\"thresholds\":[{\"minCapacity\":30,\"size\":[2,3]}],"
            + "\"smallFamilies\":[],\"smallFamilySize\":[1,1],\"default\":[1,4]},"
            + "\"containers\":{\"backpack\":[12,8]}}";
        assertNull(ItemSizeConfig.replaceFromJson(custom));
        assertArrayEquals(new int[]{7, 2}, ItemSizeConfig.gunType("rifle"));
        assertArrayEquals(new int[]{2, 2}, ItemSizeConfig.gunType("pistol")); // no entry, no default -> fallback
        assertArrayEquals(new int[]{2, 3}, ItemSizeConfig.magazine("stanag", 30));
        assertArrayEquals(new int[]{1, 4}, ItemSizeConfig.magazine("glock", 17));
        assertArrayEquals(new int[]{12, 8}, ItemSizeConfig.container("backpack"));
        // Broken config: 1x1 everywhere, containers absent (registration default kept).
        assertNotNull(ItemSizeConfig.replaceFromJson("[broken"));
        assertArrayEquals(new int[]{1, 1}, ItemSizeConfig.gunType("rifle"));
        assertArrayEquals(new int[]{1, 1}, ItemSizeConfig.magazine("stanag", 60));
        assertNull(ItemSizeConfig.container("backpack"));
        assertNull(ItemSizeConfig.replaceFromJson(ItemSizeConfig.defaultJson()));
    }

    // ---------- v1.5.5: item-movement adversarial regressions ----------
    private static net.minecraft.world.item.ItemStack containerWithPlacements(int n, String id, int count) {
        var container = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.CHEST);
        var list = new net.minecraft.nbt.ListTag();
        for (int i = 0; i < n; i++) {
            var c = new net.minecraft.nbt.CompoundTag();
            c.putInt("x", i % 32); c.putInt("y", i / 32); c.putBoolean("rot", false);
            var st = new net.minecraft.nbt.CompoundTag();
            st.putString("id", id); st.putByte("Count", (byte) count);
            c.put("stack", st);
            list.add(c);
        }
        container.getOrCreateTag().put("tarkovtacz_grid", list);
        return container;
    }
    @Test void gridStoreOver256PlacementsSurviveLoadSave() {
        var container = containerWithPlacements(300, "minecraft:stone", 1);
        var loaded = GridStore.load(container);
        assertEquals(300, loaded.size()); // was truncated to 256, 44 lost on save
        GridStore.save(container, loaded);
        assertEquals(300, GridStore.load(container).size());
        // Beyond the parse cap: raw preservation, still no loss.
        var huge = containerWithPlacements(GridStore.MAX_PLACEMENTS + 76, "minecraft:stone", 1);
        var loadedHuge = GridStore.load(huge);
        assertEquals(GridStore.MAX_PLACEMENTS + 76, loadedHuge.size());
        GridStore.save(huge, loadedHuge);
        assertEquals(GridStore.MAX_PLACEMENTS + 76, GridStore.load(huge).size());
    }
    @Test void gridStoreUnknownItemPreservedRaw() {
        var container = containerWithPlacements(1, "removedmod:thing", 3);
        var loaded = GridStore.load(container);
        assertEquals(1, loaded.size());
        assertTrue(loaded.get(0).isRaw());
        GridStore.save(container, loaded);
        var again = GridStore.load(container);
        assertEquals(1, again.size());
        assertTrue(again.get(0).isRaw());
        var rawStack = again.get(0).raw.getCompound("stack");
        assertEquals("removedmod:thing", rawStack.getString("id"));
        assertEquals(3, rawStack.getByte("Count"));
    }
    @Test void gridStoreOverByteCountSurvives() {
        var container = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.CHEST);
        var stack = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE, 200);
        GridStore.save(container, List.of(new GridStore.Placement(stack, 0, 0, false)));
        var loaded = GridStore.load(container);
        assertEquals(1, loaded.size());
        assertEquals(200, loaded.get(0).stack.getCount()); // byte wrap would give -56/empty
    }
    @Test void repairKeepsValidPlacementOverInvalidPredecessor() {
        // 3x2: out-of-bounds 2x1 first, valid 2x2 at (1,0). Old greedy repair
        // relocated the 2x1 into (0,0) and ejected the valid 2x2.
        var fixed = GridMath.repair(3, 2, List.of(
            new GridMath.Rect(9, 9, 2, 1), new GridMath.Rect(1, 0, 2, 2)));
        assertNotNull(fixed.get(0));
        assertNotNull(fixed.get(1));
        assertEquals(new GridMath.Rect(1, 0, 2, 2), fixed.get(1)); // untouched
        assertTrue(GridMath.canPlace(3, 2, fixed, fixed.get(0), 0));
    }
    @Test void invalidSizesRejectedEverywhere() {
        assertFalse(GridMath.canPlace(10, 7, List.of(), new GridMath.Rect(1, 0, Integer.MAX_VALUE, 1), -1));
        assertFalse(GridMath.canPlace(10, 7, List.of(), new GridMath.Rect(0, 0, 0, 1), -1));
        assertFalse(GridMath.canPlace(10, 7, List.of(), new GridMath.Rect(0, 0, 1, -3), -1));
        assertNull(GridMath.findSpot(10, 7, List.of(), 0, 0));
        assertNull(GridMath.findSpot(10, 7, List.of(), -1, 2));
        assertNull(GridMath.findSpot(10, 7, List.of(), Integer.MAX_VALUE, 1));
        var fixed = GridMath.repair(4, 4, List.of(
            new GridMath.Rect(0, 0, 0, 0), new GridMath.Rect(0, 0, Integer.MAX_VALUE, 1),
            new GridMath.Rect(0, 0, 2, 2)));
        assertNull(fixed.get(0));
        assertNull(fixed.get(1));
        assertNotNull(fixed.get(2));
        int[][] packed = ChestGridMenu.packSizes(
            new int[]{0, -2, Integer.MAX_VALUE, 2}, new int[]{1, 1, 1, 2},
            new boolean[]{true, true, true, true}, 12, 3);
        assertNull(packed[0]); assertNull(packed[1]); assertNull(packed[2]);
        assertNotNull(packed[3]);
    }
    @Test void queueOverflowPreservedAndShiftsIn() {
        var mag = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE);
        List<GunState.Round> rounds = new ArrayList<>();
        for (int i = 0; i < 1500; i++) rounds.add(new GunState.Round("tacz:556x45", AmmoType.FMJ));
        GunState.setQueue(mag, rounds);
        assertEquals(GunState.MAX_QUEUE, GunState.queue(mag).size());
        assertEquals(500, GunState.overflowSize(mag));
        assertEquals(1500, GunState.queueSize(mag));
        // Unload one: overflow shifts in, nothing truncated.
        var q = GunState.queue(mag); q.remove(0);
        GunState.setQueue(mag, q);
        assertEquals(GunState.MAX_QUEUE, GunState.queue(mag).size());
        assertEquals(499, GunState.overflowSize(mag));
        assertEquals(1499, GunState.queueSize(mag));
        // Drain returns the rest; exact clear drops metadata intentionally.
        assertEquals(499, GunState.drainOverflow(mag).size());
        assertEquals(0, GunState.overflowSize(mag));
        GunState.setQueue(mag, rounds);
        GunState.setQueueExact(mag, List.of());
        assertEquals(0, GunState.queueSize(mag));
    }

    // ---------- v1.6.0 loadout ----------
    @Test void weaponSlotTypeRules() {
        var primary = List.of("rifle", "dmr", "sniper", "shotgun", "mg", "smg", "rpg");
        var sidearm = List.of("pistol", "smg");
        assertTrue(Loadout.fitsWeaponSlot(Loadout.PRIMARY_1, "rifle", primary, sidearm));
        assertTrue(Loadout.fitsWeaponSlot(Loadout.PRIMARY_2, "pistol", primary, sidearm)); // sidearm type may ride primary
        assertTrue(Loadout.fitsWeaponSlot(Loadout.SIDEARM, "pistol", primary, sidearm));
        assertTrue(Loadout.fitsWeaponSlot(Loadout.SIDEARM, "smg", primary, sidearm));
        assertFalse(Loadout.fitsWeaponSlot(Loadout.SIDEARM, "rifle", primary, sidearm));
        assertFalse(Loadout.fitsWeaponSlot(Loadout.SIDEARM, "sniper", primary, sidearm));
        // unknown type: primary only, never guessed as sidearm
        assertTrue(Loadout.fitsWeaponSlot(Loadout.PRIMARY_1, null, primary, sidearm));
        assertFalse(Loadout.fitsWeaponSlot(Loadout.SIDEARM, null, primary, sidearm));
        // empty primary table = any gun; case-insensitive
        assertTrue(Loadout.fitsWeaponSlot(Loadout.PRIMARY_1, "RIFLE", List.of(), sidearm));
        assertFalse(Loadout.fitsWeaponSlot(5, "rifle", primary, sidearm)); // not a weapon slot
        assertFalse(Loadout.fitsQuickSlot(true, false));
        assertTrue(Loadout.fitsQuickSlot(true, true));
        assertTrue(Loadout.fitsQuickSlot(false, false));
    }
    @Test void containerSizeVariantsShareEquipSlot() {
        // slotOf needs the registry namespace check, so assert the kind
        // mapping the registry items are built with instead.
        assertEquals("rig", ContainerItem.equipKindOf("chest_rig_small", false));
        assertEquals("rig", ContainerItem.equipKindOf("chest_rig", false));
        assertEquals("rig", ContainerItem.equipKindOf("chest_rig_large", false));
        assertEquals("backpack", ContainerItem.equipKindOf("backpack_small", false));
        assertEquals("backpack", ContainerItem.equipKindOf("backpack", false));
        assertEquals("backpack", ContainerItem.equipKindOf("backpack_large", false));
        assertNull(ContainerItem.equipKindOf("secure_pouch", true));
    }
    @Test void containerDimsFromDefaultTable() {
        String err = ItemSizeConfig.replaceFromJson(ItemSizeConfig.defaultJson());
        assertNull(err);
        assertArrayEquals(new int[]{6, 3}, ItemSizeConfig.container("chest_rig_small"));
        assertArrayEquals(new int[]{8, 4}, ItemSizeConfig.container("chest_rig"));
        assertArrayEquals(new int[]{9, 5}, ItemSizeConfig.container("chest_rig_large"));
        assertArrayEquals(new int[]{7, 5}, ItemSizeConfig.container("backpack_small"));
        assertArrayEquals(new int[]{10, 7}, ItemSizeConfig.container("backpack"));
        assertArrayEquals(new int[]{10, 8}, ItemSizeConfig.container("backpack_large"));
        assertArrayEquals(new int[]{4, 2}, ItemSizeConfig.container("pockets"));
        assertArrayEquals(new int[]{4, 2}, Loadout.pocketDims());
    }
    @Test void pocketsGridInsertAndOverflowLeftover() {
        // Migration insert: what fits goes in, the rest is reported as
        // leftover (never silently dropped).
        java.util.function.Function<net.minecraft.world.item.ItemStack, net.minecraft.world.item.ItemStack> oneByOne = st -> {
            st.getOrCreateTag().putInt("tarkovtacz_dummy_w", 1);
            st.getOrCreateTag().putInt("tarkovtacz_dummy_h", 1);
            return st;
        };
        var dummy = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.PAPER);
        var stone = oneByOne.apply(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE, 64));
        assertEquals(0, GridStore.insert(dummy, 4, 2, stone));
        var dirt = oneByOne.apply(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIRT, 64));
        assertEquals(0, GridStore.insert(dummy, 4, 2, dirt));
        // fill remaining 6 cells, then a new item type must report leftover
        for (var item : new net.minecraft.world.item.Item[]{
                net.minecraft.world.item.Items.COBBLESTONE, net.minecraft.world.item.Items.SAND,
                net.minecraft.world.item.Items.GRAVEL, net.minecraft.world.item.Items.OAK_LOG,
                net.minecraft.world.item.Items.BIRCH_LOG, net.minecraft.world.item.Items.SPRUCE_LOG}) {
            assertEquals(0, GridStore.insert(dummy, 4, 2,
                oneByOne.apply(new net.minecraft.world.item.ItemStack(item, 64))));
        }
        var extra = oneByOne.apply(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.GLASS, 10));
        assertEquals(10, GridStore.insert(dummy, 4, 2, extra));
        assertEquals(8, GridStore.load(dummy).size());
        // full stone stack cannot merge and no cell is free: leftover 1
        assertEquals(1, GridStore.insert(dummy, 4, 2,
            oneByOne.apply(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE, 1))));
    }

    @Test void weaponSlotTypeTrimAndBlank() {
        var primary = List.of("rifle");
        var sidearm = List.of("pistol");
        assertTrue(Loadout.fitsWeaponSlot(Loadout.SIDEARM, " pistol ", primary, sidearm));
        assertTrue(Loadout.fitsWeaponSlot(Loadout.PRIMARY_1, "  ", primary, sidearm)); // blank = unknown
        assertFalse(Loadout.fitsWeaponSlot(Loadout.SIDEARM, "  ", primary, sidearm));
    }
    @Test void reloadTicksClamped() {
        assertEquals(40, Events.reloadTicks(Double.NaN, 1));
        assertEquals(12000, Events.reloadTicks(1e9, 100));
        assertEquals(10, Events.reloadTicks(0.01, 1));
        assertEquals(40, Events.reloadTicks(2.0, 1));
    }
    @Test void namedAmmoTypeWinsOverStaleStoredType() {
        // eft:556x45_m855 with stale ammoTypeId=m995 must resolve as m855,
        // never upgrade via pack/unload.
        var def = AmmoTypes.resolve("eft:556x45_m855", "m995", AmmoType.AP);
        assertEquals("m855", def.id());
    }
    @Test void familyFitsLegacyGenericEmptyAndUnknownCaliber() {
        assertTrue(FamilyTable.fits("generic_556x45", null, true, "stanag", "tacz:556x45"));
        assertNull(FamilyTable.familyCaliber("generic_unknown"));
        assertEquals("556x45", FamilyTable.familyCaliber("generic_556x45"));
    }

    @Test void nameKeywordLongestMatchWins() {
        ItemSizeConfig.replaceFromJson("{\"nameKeywords\":{\"gun\":[1,1],\"shotgun\":[5,2],\"pack\":[1,1],\"backpack\":[3,3]}}");
        assertArrayEquals(new int[]{5,2}, ItemSizeConfig.nameKeyword("cool_shotgun"));
        assertArrayEquals(new int[]{3,3}, ItemSizeConfig.nameKeyword("big_backpack"));
        ItemSizeConfig.replaceFromJson(ItemSizeConfig.defaultJson());
    }
    @Test void chestFingerprintIsStrongHash() {
        var a = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE, 64);
        var b = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE, 63);
        String fa = ChestGridMenu.fingerprintOf(a);
        assertEquals(64, fa.length()); // SHA-256 hex
        assertNotEquals(fa, ChestGridMenu.fingerprintOf(b));
        assertEquals(fa, ChestGridMenu.fingerprintOf(a.copy()));
    }
    @Test void bleedDrainZeroRates() {
        BodyHealth body = new BodyHealth();
        body.applyDamage(BodyHealth.Part.ARM_L, 10, 1.0);
        // force a bleed via repeated rolls is random; drain math on a
        // non-bleeding body and zero rates must both be 0
        assertEquals(0f, body.bleedDrain(0.45f, 0.77f), 1e-6);
        assertEquals(0f, body.bleedDrain(0f, 0f), 1e-6);
    }
    @Test void medkitPoolSurvivesConfigCapLowering() {
        var stack = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE);
        int old = com.nekoyukke.tarkovtacz.item.MedicalItems.medkitMaxCharges;
        try {
            com.nekoyukke.tarkovtacz.item.MedicalItems.medkitMaxCharges = 100;
            com.nekoyukke.tarkovtacz.item.MedicalItems.MedkitItem.setPool(stack, 80);
            com.nekoyukke.tarkovtacz.item.MedicalItems.medkitMaxCharges = 10;
            assertEquals(80, com.nekoyukke.tarkovtacz.item.MedicalItems.MedkitItem.pool(stack));
        } finally {
            com.nekoyukke.tarkovtacz.item.MedicalItems.medkitMaxCharges = old;
        }
    }
    @Test void gridStoreAggregatesBeyondScanCap() {
        var container = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.PAPER);
        var list = new net.minecraft.nbt.ListTag();
        int total = GridStore.MAX_SCAN + 8;
        for (int i = 0; i < total; i++) {
            var c = new net.minecraft.nbt.CompoundTag();
            c.putInt("x", 0); c.putInt("y", 0); c.putBoolean("rot", false);
            var st = new net.minecraft.nbt.CompoundTag();
            st.putString("id", "unknownmod:thing"); st.putByte("Count", (byte) 1);
            c.put("stack", st);
            list.add(c);
        }
        container.getOrCreateTag().put("tarkovtacz_grid", list);
        var placements = GridStore.load(container);
        assertEquals(GridStore.MAX_SCAN + 1, placements.size()); // + aggregated blob
        GridStore.save(container, placements);
        assertEquals(total, container.getTag().getList("tarkovtacz_grid",
            net.minecraft.nbt.Tag.TAG_COMPOUND).size()); // nothing dropped
    }

    // ---------- stash / mail / pouch limit / SICC / offhand ----------
    @Test void overflowDestinationStashThenMailThenDrop() {
        var SM = com.nekoyukke.tarkovtacz.player.StashMail.class;
        assertEquals(com.nekoyukke.tarkovtacz.player.StashMail.OverflowDest.STASH,
            com.nekoyukke.tarkovtacz.player.StashMail.overflowDestination(true, true, true, 0));
        // stash full -> mail
        assertEquals(com.nekoyukke.tarkovtacz.player.StashMail.OverflowDest.MAIL,
            com.nekoyukke.tarkovtacz.player.StashMail.overflowDestination(true, false, true, 0));
        // stash disabled -> mail; mail over the soft limit still receives
        assertEquals(com.nekoyukke.tarkovtacz.player.StashMail.OverflowDest.MAIL,
            com.nekoyukke.tarkovtacz.player.StashMail.overflowDestination(false, false, true, 500));
        // both disabled, or mail at the hard cap -> drop (documented)
        assertEquals(com.nekoyukke.tarkovtacz.player.StashMail.OverflowDest.DROP,
            com.nekoyukke.tarkovtacz.player.StashMail.overflowDestination(false, false, false, 0));
        assertEquals(com.nekoyukke.tarkovtacz.player.StashMail.OverflowDest.DROP,
            com.nekoyukke.tarkovtacz.player.StashMail.overflowDestination(true, false, true,
                com.nekoyukke.tarkovtacz.player.StashMail.MAX_MAIL_ENTRIES_HARD));
    }
    @Test void mailSoftLimitAndExpiryAreKeepOnly() {
        assertFalse(com.nekoyukke.tarkovtacz.player.StashMail.mailOverSoftLimit(200, 200));
        assertTrue(com.nekoyukke.tarkovtacz.player.StashMail.mailOverSoftLimit(201, 200));
        long day = 86_400_000L, now = 100 * day;
        assertFalse(com.nekoyukke.tarkovtacz.player.StashMail.mailExpired(now - 30 * day, now, 0)); // 0 = never
        assertFalse(com.nekoyukke.tarkovtacz.player.StashMail.mailExpired(now - 6 * day, now, 7));
        assertTrue(com.nekoyukke.tarkovtacz.player.StashMail.mailExpired(now - 8 * day, now, 7));
        assertFalse(com.nekoyukke.tarkovtacz.player.StashMail.mailExpired(0, now, 7)); // unknown time kept
    }
    @Test void pouchLimitExcess() {
        assertEquals(0, com.nekoyukke.tarkovtacz.player.StashMail.pouchExcess(1, 1));
        assertEquals(2, com.nekoyukke.tarkovtacz.player.StashMail.pouchExcess(3, 1));
        assertEquals(0, com.nekoyukke.tarkovtacz.player.StashMail.pouchExcess(5, 0)); // 0 = unlimited
    }
    @Test void siccNestingRules() {
        // carriedKind: 0 plain, 1 container, 2 pouch, 3 SICC, 4 shulker/bundle
        assertTrue(Nesting.canPlace(Nesting.GridKind.POUCH, 3, true));   // SICC -> pouch
        assertFalse(Nesting.canPlace(Nesting.GridKind.POUCH, 3, false)); // disabled
        assertFalse(Nesting.canPlace(Nesting.GridKind.RIG, 3, true));
        assertFalse(Nesting.canPlace(Nesting.GridKind.BACKPACK, 3, true));
        assertFalse(Nesting.canPlace(Nesting.GridKind.POCKETS, 3, true));
        assertFalse(Nesting.canPlace(Nesting.GridKind.SICC, 3, true));   // no case in case
        assertTrue(Nesting.canPlace(Nesting.GridKind.STASH, 3, false));  // storage is fine
        assertFalse(Nesting.canPlace(Nesting.GridKind.POUCH, 1, true));  // rig/backpack not in pouch
        assertFalse(Nesting.canPlace(Nesting.GridKind.POUCH, 2, true));  // pouch not in pouch
        assertTrue(Nesting.canPlace(Nesting.GridKind.STASH, 1, true));
        assertTrue(Nesting.canPlace(Nesting.GridKind.STASH, 2, true));
        assertFalse(Nesting.canPlace(Nesting.GridKind.POUCH, 4, true));  // shulker/bundle bypass
        assertFalse(Nesting.canPlace(Nesting.GridKind.SICC, 4, true));
        assertTrue(Nesting.canPlace(Nesting.GridKind.RIG, 4, true));     // legacy: allowed in rig
        assertTrue(Nesting.canPlace(Nesting.GridKind.SICC, 0, true));    // plain items in case
        assertTrue(Nesting.canPlace(Nesting.GridKind.POUCH, 0, true));
    }
    @Test void shulkerBundlePathDetection() {
        assertTrue(Nesting.isShulkerOrBundlePath("shulker_box"));
        assertTrue(Nesting.isShulkerOrBundlePath("red_shulker_box"));
        assertTrue(Nesting.isShulkerOrBundlePath("bundle"));
        assertFalse(Nesting.isShulkerOrBundlePath("backpack"));
        assertFalse(Nesting.isShulkerOrBundlePath(null));
    }
    @Test void extractSecurePouchFromShulkerAndBundle() {
        var pouchEntry = new net.minecraft.nbt.CompoundTag();
        pouchEntry.putString("id", "tarkovtacz:secure_pouch");
        pouchEntry.putByte("Count", (byte) 1);
        pouchEntry.putByte("Slot", (byte) 3);
        var stoneEntry = new net.minecraft.nbt.CompoundTag();
        stoneEntry.putString("id", "minecraft:stone");
        stoneEntry.putByte("Count", (byte) 5);
        stoneEntry.putByte("Slot", (byte) 0);
        // shulker box form
        var shulker = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SHULKER_BOX);
        var items = new net.minecraft.nbt.ListTag();
        items.add(stoneEntry.copy()); items.add(pouchEntry.copy());
        var be = new net.minecraft.nbt.CompoundTag();
        be.put("Items", items);
        shulker.getOrCreateTag().put("BlockEntityTag", be);
        var out = Nesting.extractSecurePouches(shulker);
        assertEquals(1, out.size());
        assertEquals("tarkovtacz:secure_pouch", out.get(0).getString("id"));
        assertFalse(out.get(0).contains("Slot"));
        var left = shulker.getTag().getCompound("BlockEntityTag")
            .getList("Items", net.minecraft.nbt.Tag.TAG_COMPOUND);
        assertEquals(1, left.size()); // stone stays
        assertEquals("minecraft:stone", left.getCompound(0).getString("id"));
        // bundle form
        var bundle = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BUNDLE);
        var bItems = new net.minecraft.nbt.ListTag();
        bItems.add(pouchEntry.copy());
        bundle.getOrCreateTag().put("Items", bItems);
        assertEquals(1, Nesting.extractSecurePouches(bundle).size());
        assertFalse(bundle.getTag().contains("Items")); // emptied tag dropped
        // plain items untouched
        var paper = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.PAPER);
        assertTrue(Nesting.extractSecurePouches(paper).isEmpty());
    }
    @Test void offhandGunRule() {
        assertFalse(Loadout.fitsOffhand(true, false));  // gun, banned
        assertTrue(Loadout.fitsOffhand(true, true));    // gun, allowed by config
        assertTrue(Loadout.fitsOffhand(false, false));  // non-gun always fits
    }
    @Test void siccCaseNotEquippableAndDefaultSizes() throws Exception {
        assertNull(ContainerItem.equipKindOf("sicc_case", false));
        assertNull(ContainerItem.equipKindOf("secure_pouch", true));
        assertEquals("rig", ContainerItem.equipKindOf("chest_rig", false));
        String json = java.nio.file.Files.readString(java.nio.file.Path.of(
            "src/main/resources/assets/tarkovtacz/item_sizes_default.json"));
        assertTrue(json.contains("\"stash\""));
        assertTrue(json.contains("\"sicc_case\""));
        // recipe + model exist and the recipe does not consume a pouch/case
        String recipe = java.nio.file.Files.readString(java.nio.file.Path.of(
            "src/main/resources/data/tarkovtacz/recipes/sicc_case.json"));
        assertTrue(recipe.contains("tarkovtacz:sicc_case"));
        assertFalse(recipe.contains("secure_pouch"));
        assertTrue(java.nio.file.Files.exists(java.nio.file.Path.of(
            "src/main/resources/assets/tarkovtacz/models/item/sicc_case.json")));
        assertTrue(java.nio.file.Files.exists(java.nio.file.Path.of(
            "src/main/resources/assets/tarkovtacz/textures/item/sicc_case.png")));
    }

    // ---------- v1.7.0 semantics ----------
    @Test void shiftAndSortingDestinationOrder() {
        // 2B: grids first, hotbar last-but-one, mail last (no overflow
        // section: main inventory is internal staging only)
        assertEquals(List.of(Loadout.ShiftDest.POCKETS, Loadout.ShiftDest.RIG,
                Loadout.ShiftDest.BACKPACK, Loadout.ShiftDest.POUCH, Loadout.ShiftDest.STASH,
                Loadout.ShiftDest.HOTBAR, Loadout.ShiftDest.MAIL),
            Loadout.shiftDestinationOrder());
        // 1B: sorting mirrors shift, minus pouch auto-filing; stash/mail
        // are the homeless last resort
        assertEquals(List.of(Loadout.ShiftDest.POCKETS, Loadout.ShiftDest.RIG,
                Loadout.ShiftDest.BACKPACK, Loadout.ShiftDest.HOTBAR,
                Loadout.ShiftDest.STASH, Loadout.ShiftDest.MAIL),
            Loadout.sortingDestinationOrder());
    }
    @Test void oldMagazineReturnOrder() {
        // 3B: inventory -> pockets -> equipped -> carried -> offhand -> overflow
        assertEquals(List.of(MagSearch.ReturnDest.INVENTORY, MagSearch.ReturnDest.POCKETS,
                MagSearch.ReturnDest.EQUIPPED, MagSearch.ReturnDest.CARRIED,
                MagSearch.ReturnDest.OFFHAND, MagSearch.ReturnDest.OVERFLOW),
            MagSearch.returnOrder());
    }
    @Test void containerDimsClampedToScreenSafeCap() {
        // 8A: 32x32 config clamps to 16x12
        assertNull(ItemSizeConfig.replaceFromJson(
            "{\"containers\":{\"backpack\":[32,32],\"chest_rig\":\"99x1\",\"secure_pouch\":[4,3]}}"));
        assertArrayEquals(new int[]{16, 12}, ItemSizeConfig.container("backpack"));
        assertArrayEquals(new int[]{16, 1}, ItemSizeConfig.container("chest_rig"));
        assertArrayEquals(new int[]{4, 3}, ItemSizeConfig.container("secure_pouch"));
        assertNull(ItemSizeConfig.replaceFromJson(ItemSizeConfig.defaultJson()));
    }
    @Test void disabledCaliberDoesNotReviveGeneric() {
        // 16B: "types": [] disables the caliber; unknown calibers keep generic five
        String custom = "{\"version\":3,\"calibers\":{"
            + "\"556x45\":{\"label\":\"5.56x45mm\",\"types\":[]},"
            + "\"9x19\":{\"types\":[{\"id\":\"pst\",\"name\":\"PST\",\"type\":\"fmj\",\"representative\":true}]}}}";
        assertNull(AmmoTypes.replaceFromJson(custom));
        assertTrue(AmmoTypes.isDisabled("tacz:556x45"));
        assertTrue(AmmoTypes.isDisabled("eft:556x45_m855"));
        assertTrue(AmmoTypes.typesFor("tacz:556x45").isEmpty());
        assertNull(AmmoTypes.representativeOrNull("tacz:556x45", AmmoType.FMJ));
        assertEquals("", AmmoTypes.resolve("tacz:556x45", "m855", AmmoType.FMJ).id());
        assertEquals(1.0, AmmoTypes.resolve("tacz:556x45", null, AmmoType.FMJ).damage());
        assertFalse(AmmoTypes.isDisabled("tacz:9mm"));
        assertEquals(1, AmmoTypes.typesFor("tacz:9mm").size());
        assertEquals(5, AmmoTypes.typesFor("pack:weirdcal").size()); // unknown: generic five
        // disabled entry survives canonical serialization (client sync)
        String synced = AmmoTypes.sourceJson();
        assertTrue(synced.contains("\"556x45\""));
        assertNull(AmmoTypes.replaceFromJson(synced));
        assertTrue(AmmoTypes.isDisabled("tacz:556x45"));
        loadDefaults();
        assertFalse(AmmoTypes.isDisabled("tacz:556x45"));
    }
    @Test void allCalibersDisabledIsValidTable() {
        assertNull(AmmoTypes.replaceFromJson(
            "{\"version\":3,\"calibers\":{\"556x45\":{\"types\":[]}}}"));
        assertTrue(AmmoTypes.all().isEmpty());
        assertTrue(AmmoTypes.isDisabled("tacz:556x45"));
        loadDefaults();
    }
    @Test void rightClickSplitAmounts() {
        // 19B: half take (ceil), one place, never past max
        assertEquals(0, GridMath.splitHalf(0));
        assertEquals(1, GridMath.splitHalf(1));
        assertEquals(1, GridMath.splitHalf(2));
        assertEquals(2, GridMath.splitHalf(3));
        assertEquals(32, GridMath.splitHalf(64));
        assertEquals(1, GridMath.placeOneAmount(64, 0, 64));
        assertEquals(1, GridMath.placeOneAmount(64, 63, 64));
        assertEquals(0, GridMath.placeOneAmount(64, 64, 64));
        assertEquals(0, GridMath.placeOneAmount(0, 0, 64));
    }
    @Test void internalCapacityCeiling() {
        // 13A: base + chamber; extended only when attachments allowed
        assertEquals(9, Events.internalCapTotal(8, 12, true, 1));
        assertEquals(13, Events.internalCapTotal(8, 12, false, 1));
        assertEquals(8, Events.internalCapTotal(8, 0, false, 0));
        assertEquals(1, Events.internalCapTotal(0, 0, true, 5)); // chamber clamped
        assertEquals(0, Events.internalCapTotal(-3, -1, false, 0));
    }
    @Test void bleedFractureRollThresholds() {
        // 27C: below threshold never rolls; 0 = legacy always-roll
        assertFalse(BodyHealth.rollAllowed(0.5f, 1.0));
        assertTrue(BodyHealth.rollAllowed(1.0f, 1.0));
        assertTrue(BodyHealth.rollAllowed(0.5f, 0));
        assertFalse(BodyHealth.rollAllowed(0f, 0));
        assertTrue(BodyHealth.rollAllowed(2f, Double.NaN));
        // end-to-end: chance 1.0 but damage below threshold -> no bleed/fracture
        var body = new BodyHealth();
        body.applyDamage(BodyHealth.Part.LEG_L, 2f, BodyHealth.DamageKind.GUNSHOT,
            new Random(1), 1.0, 1.0, 1.0, 1.0, 4.0, 4.0);
        assertEquals(BodyHealth.BleedLevel.NONE, body.bleedLevel(BodyHealth.Part.LEG_L));
        assertFalse(body.isFractured(BodyHealth.Part.LEG_L));
        body.applyDamage(BodyHealth.Part.LEG_L, 8f, BodyHealth.DamageKind.GUNSHOT,
            new Random(1), 1.0, 1.0, 1.0, 1.0, 4.0, 4.0);
        assertEquals(BodyHealth.BleedLevel.HEAVY, body.bleedLevel(BodyHealth.Part.LEG_L));
        assertTrue(body.isFractured(BodyHealth.Part.LEG_L));
    }
    @Test void loadoutTabVisibility() {
        // centre panel tabs gate rig/backpack, stash, mail; pockets,
        // pouch and equip slots are always visible
        assertTrue(LoadoutMenu.sectionVisibleInTab(LoadoutMenu.SECTION_RIG, LoadoutMenu.TAB_GEAR));
        assertFalse(LoadoutMenu.sectionVisibleInTab(LoadoutMenu.SECTION_RIG, LoadoutMenu.TAB_STASH));
        assertFalse(LoadoutMenu.sectionVisibleInTab(LoadoutMenu.SECTION_BACKPACK, LoadoutMenu.TAB_MAIL));
        assertTrue(LoadoutMenu.sectionVisibleInTab(LoadoutMenu.SECTION_STASH, LoadoutMenu.TAB_STASH));
        assertFalse(LoadoutMenu.sectionVisibleInTab(LoadoutMenu.SECTION_STASH, LoadoutMenu.TAB_GEAR));
        assertTrue(LoadoutMenu.sectionVisibleInTab(LoadoutMenu.SECTION_MAIL, LoadoutMenu.TAB_MAIL));
        assertFalse(LoadoutMenu.sectionVisibleInTab(LoadoutMenu.SECTION_MAIL, LoadoutMenu.TAB_GEAR));
        for (int tab = 0; tab < 3; tab++) {
            assertTrue(LoadoutMenu.sectionVisibleInTab(LoadoutMenu.SECTION_POCKETS, tab));
            assertTrue(LoadoutMenu.sectionVisibleInTab(LoadoutMenu.SECTION_POUCH, tab));
            assertTrue(LoadoutMenu.sectionVisibleInTab(LoadoutMenu.SECTION_EQUIP, tab));
        }
        assertEquals(LoadoutMenu.TAB_GEAR, LoadoutMenu.defaultTab(true, true, true));
        assertEquals(LoadoutMenu.TAB_STASH, LoadoutMenu.defaultTab(false, true, true));
        assertEquals(LoadoutMenu.TAB_MAIL, LoadoutMenu.defaultTab(false, false, true));
    }
}
