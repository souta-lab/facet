package org.soutalab.facet.core.mcpatcher;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for MCPatcher Random Entities (issue #429 §7 / D3(d)):
 * seed mixing, rule parsing, pure resolution, variant enumeration,
 * auxiliary properties fallback, and {@link MobPackScanner}.
 */
class RandomEntitiesContractTest {

    @Test
    void seedMatchesKnownLcgValuesAndIsDeterministic() {
        assertEquals(-1808931078, RandomEntitySeed.fromEntityId(0L));
        assertEquals(1391889161, RandomEntitySeed.fromEntityId(1L));
        assertEquals(-365546681, RandomEntitySeed.fromEntityId(-1L));
        assertEquals(-517366931, RandomEntitySeed.fromEntityId(42L));
        assertEquals(-1058795254, RandomEntitySeed.fromEntityId(12345L));
        assertEquals(-1095480356, RandomEntitySeed.fromEntityId(-99999L));

        assertEquals(RandomEntitySeed.fromEntityId(42L), RandomEntitySeed.fromEntityId(42L),
                "seed must be a pure deterministic function of entityId");
    }

    @Test
    void plainSelectionUsesFloorModIncludingNegativeSeeds() {
        List<String> variants = List.of("mob/z.png", "mob/z_2.png", "mob/z_3.png", "mob/z_4.png");
        assertEquals("mob/z.png",
                RandomEntityResolver.resolveWithSeed(0, "mob/z.png", variants, MobRuleList.EMPTY, 0, 64, 0, "plains"));
        assertEquals("mob/z_2.png",
                RandomEntityResolver.resolveWithSeed(1, "mob/z.png", variants, MobRuleList.EMPTY, 0, 64, 0, "plains"));
        assertEquals("mob/z_4.png",
                RandomEntityResolver.resolveWithSeed(-1, "mob/z.png", variants, MobRuleList.EMPTY, 0, 64, 0, "plains"),
                "floorMod(-1, 4) == 3");
        assertEquals("mob/z_3.png",
                RandomEntityResolver.resolveWithSeed(-6, "mob/z.png", variants, MobRuleList.EMPTY, 0, 64, 0, "plains"),
                "floorMod(-6, 4) == 2");
        assertEquals("mob/z.png",
                RandomEntityResolver.resolveWithSeed(Integer.MIN_VALUE, "mob/z.png", variants, MobRuleList.EMPTY, 0, 64, 0, "plains"),
                "Integer.MIN_VALUE must not produce a negative index");
    }

    @Test
    void firstMatchingRuleEntryWinsInNumericOrder() {
        MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(
                "skins.10=4\nbiomes.10=plains\n"
                        + "skins.2=3\nbiomes.2=plains\n"
                        + "skins.1=2\nbiomes.1=desert\n"));
        List<String> variants = List.of("z.png", "z_2.png", "z_3.png", "z_4.png");

        assertEquals(List.of(1, 2, 10), rules.entries().stream().map(MobRuleList.Entry::index).toList(),
                "entries must be sorted numerically, not lexicographically");
        assertEquals("z_3.png",
                RandomEntityResolver.resolveWithSeed(0, "z.png", variants, rules, 0, 64, 0, "minecraft:plains"),
                "entry 2 comes before entry 10 and wins for plains");
        assertEquals("z_2.png",
                RandomEntityResolver.resolveWithSeed(0, "z.png", variants, rules, 0, 64, 0, "desert"),
                "entry 1 matches desert");
    }

    @Test
    void unparseableSkinOrWeightTokenRefusesTheEntryInsteadOfShiftingWeights() {
        // "x" used to be dropped, leaving skins [1, 3] against weights [10, 20, 30]: skin 3 got 20.
        MobRuleList badSkin = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=1 x 3\nweights.1=10 20 30\n"));
        assertTrue(badSkin.entries().get(0).neverMatches(), "a dropped skin token refuses the entry");
        MobRuleList badRange = MobRuleList.parse(McPatcherProperties.parse("skins.1=1 a-b 3\n"));
        assertTrue(badRange.entries().get(0).neverMatches(), "an unparseable range refuses the entry");
        MobRuleList halfRange = MobRuleList.parse(McPatcherProperties.parse("skins.1=1 3-\n"));
        assertTrue(halfRange.entries().get(0).neverMatches(), "an open-ended range refuses the entry");
        // A dropped weight token has the same effect on the later weights.
        MobRuleList badWeight = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=1 2 3\nweights.1=10 x 30\n"));
        assertTrue(badWeight.entries().get(0).neverMatches(), "a dropped weight token refuses the entry");
        // Well-formed entries, the SKIP sentinel for oversized spans, and a zero weight are unchanged.
        MobRuleList fine = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=1 2 3\nweights.1=10 20 30\nskins.2=1-200000\nweights.2=0\n"));
        assertFalse(fine.entries().get(0).neverMatches());
        assertEquals(List.of(1, 2, 3), fine.entries().get(0).skins());
        assertFalse(fine.entries().get(1).neverMatches());
    }

    @Test
    void wildcardBesideOtherSkinTokensRefusesTheEntry() {
        for (String skins : List.of("* garbage", "garbage *", "2 * 3", "all 2")) {
            MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse("skins.1=" + skins + "\n"));
            assertTrue(rules.entries().get(0).neverMatches(), skins);
            assertFalse(rules.diagnostics().isEmpty(), skins);
        }
        MobRuleList sole = MobRuleList.parse(McPatcherProperties.parse("skins.1=*\n"));
        assertFalse(sole.entries().get(0).neverMatches());
        assertTrue(sole.entries().get(0).allSkins());
    }

    @Test
    void weightedSelectionRespectsCumulativeBoundariesAndDefaults() {
        MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=1 2 3\nweights.1=1 3 2\n"));
        List<String> variants = List.of("v1.png", "v2.png", "v3.png");

        // Total weight = 6: [0] -> v1, [1,2,3] -> v2, [4,5] -> v3.
        assertEquals("v1.png", RandomEntityResolver.resolveWithSeed(0, "v1.png", variants, rules, 0, 64, 0, null));
        assertEquals("v2.png", RandomEntityResolver.resolveWithSeed(1, "v1.png", variants, rules, 0, 64, 0, null));
        assertEquals("v2.png", RandomEntityResolver.resolveWithSeed(3, "v1.png", variants, rules, 0, 64, 0, null));
        assertEquals("v3.png", RandomEntityResolver.resolveWithSeed(4, "v1.png", variants, rules, 0, 64, 0, null));
        assertEquals("v3.png", RandomEntityResolver.resolveWithSeed(5, "v1.png", variants, rules, 0, 64, 0, null));
        assertEquals("v3.png", RandomEntityResolver.resolveWithSeed(-1, "v1.png", variants, rules, 0, 64, 0, null),
                "floorMod(-1, 6) == 5 -> v3");

        // Missing trailing weights default to 1; zero-weight slots are never picked.
        MobRuleList paddedAndZero = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=1 2 3\nweights.1=0 2\n"));
        // Effective weights = [0, 2, 1], total = 3: [0,1] -> v2, [2] -> v3.
        assertEquals("v2.png", RandomEntityResolver.resolveWithSeed(0, "v1.png", variants, paddedAndZero, 0, 64, 0, null));
        assertEquals("v2.png", RandomEntityResolver.resolveWithSeed(1, "v1.png", variants, paddedAndZero, 0, 64, 0, null));
        assertEquals("v3.png", RandomEntityResolver.resolveWithSeed(2, "v1.png", variants, paddedAndZero, 0, 64, 0, null));
    }

    @Test
    void allZeroWeightsSelectNothingAndFallThroughToLaterEntries() {
        List<String> variants = List.of("v1.png", "v2.png", "v3.png", "v4.png");
        // Entry 1's skins have no chance; entry 2 must decide instead of
        // entry 1 inventing skin 1 for every seed.
        MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2 3\nweights.1=0 0\nskins.2=4\n"));
        for (int seed = -8; seed < 8; seed++) {
            assertEquals("v4.png",
                    RandomEntityResolver.resolveWithSeed(seed, "v1.png", variants, rules, 0, 64, 0, null),
                    "seed " + seed);
        }
        // Negative weights refuse the entry (see aNegativeWeightRefusesTheEntry), which feeds the
        // same fall-through path.
        MobRuleList negative = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2 3\nweights.1=-1 -2\nskins.2=4\n"));
        assertEquals("v4.png",
                RandomEntityResolver.resolveWithSeed(0, "v1.png", variants, negative, 0, 64, 0, null));
        // No later entry: base texture, not skin 1 by invention. (Base is
        // v2 here so the assertion cannot pass via variant 1.)
        MobRuleList only = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=3 4\nweights.1=0 0\n"));
        assertEquals("v2.png",
                RandomEntityResolver.resolveWithSeed(0, "v2.png", variants, only, 0, 64, 0, null));
        // skins.N=* with weights covering every variant at zero.
        MobRuleList all = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=*\nweights.1=0 0 0 0\nskins.2=4\n"));
        assertEquals("v4.png",
                RandomEntityResolver.resolveWithSeed(1, "v1.png", variants, all, 0, 64, 0, null));
        // A trailing variant past the weights list still defaults to 1.
        MobRuleList trailing = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=*\nweights.1=0 0 0\n"));
        assertEquals("v4.png",
                RandomEntityResolver.resolveWithSeed(0, "v1.png", variants, trailing, 0, 64, 0, null));
    }

    @Test
    void hugeSkinRangeCollapsesToOneSkipSlotLikeTileRange() {
        // A typo'd range must not expand unboundedly during pack scan:
        // TileRange caps span at 65536 with one SKIP slot, and skins.N
        // mirrors it so weights.N stays aligned for later tokens.
        MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2 1-200000 3\nweights.1=0 0 1\n"
                        + "skins.2=200000-1\n"
                        + "skins.3=1-65538\n"));
        assertEquals(3, rules.entries().get(0).skins().size(),
                "huge range collapses to one slot instead of expanding");
        assertEquals(List.of(2, TileRange.SKIP, 3), rules.entries().get(0).skins());
        assertEquals(List.of(TileRange.SKIP), rules.entries().get(1).skins(),
                "reverse huge range collapses the same way, entry kept");
        assertEquals(List.of(TileRange.SKIP), rules.entries().get(2).skins(),
                "span 65537 is over the cap");

        // Weight alignment preserved: only slot 2 (skin 3) has weight.
        List<String> variants = List.of("v1.png", "v2.png", "v3.png");
        assertEquals("v3.png",
                RandomEntityResolver.resolveWithSeed(0, "v1.png", variants, rules, 0, 64, 0, null));
        // Picking the sentinel slot falls back to the base texture, like
        // an out-of-range skin number.
        MobRuleList sentinelPicked = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2 1-200000 3\nweights.1=0 1 0\n"));
        assertEquals("v1.png",
                RandomEntityResolver.resolveWithSeed(0, "v1.png", variants, sentinelPicked, 0, 64, 0, null));

        // Boundary: span exactly 65536 still expands in full.
        MobRuleList boundary = MobRuleList.parse(McPatcherProperties.parse("skins.1=1-65537\n"));
        assertEquals(65537, boundary.entries().get(0).skins().size());
    }

    @Test
    void repeatedSkinRangesFailClosedAtTheTotalExpansionBudget() {
        // #2773 budget, Random seat: each token is individually legal, so
        // only a count-first total bound stops the repeated expansion.
        String atBudget = "1-65537 ".repeat(15) + "1-65521";
        MobRuleList exact = MobRuleList.parse(McPatcherProperties.parse("skins.1=" + atBudget + "\n"));
        assertFalse(exact.entries().get(0).neverMatches(), exact.diagnostics().toString());
        assertEquals(TileRange.MAX_EXPANDED_SLOTS, exact.entries().get(0).skins().size());

        MobRuleList over = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=" + atBudget + " 1\nskins.2=2\n"));
        assertTrue(over.entries().get(0).neverMatches());
        assertTrue(over.entries().get(0).skins().isEmpty(),
                "over-budget entry must not retain the expansion");
        assertFalse(over.entries().get(1).neverMatches(), "later entries still apply");
        assertTrue(over.diagnostics().stream().anyMatch(d -> d.contains("skins.1=")
                        && d.contains("1048577") && d.contains("1048576")),
                over.diagnostics().toString());

        // The textures.N spelling is the same seat, named as written.
        MobRuleList textures = MobRuleList.parse(McPatcherProperties.parse(
                "textures.1=" + "1-65537 ".repeat(16) + "\n"));
        assertTrue(textures.entries().get(0).neverMatches());
        assertTrue(textures.diagnostics().stream().anyMatch(d -> d.contains("textures.1=")),
                textures.diagnostics().toString());

        // A range past the per-token cap still collapses to one SKIP slot,
        // so repeating it does not trip the total budget.
        MobRuleList skips = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=" + "1-200000 ".repeat(16) + "\n"));
        assertFalse(skips.entries().get(0).neverMatches(), skips.diagnostics().toString());
        assertEquals(16, skips.entries().get(0).skins().size());
    }

    @Test
    void biomeAndHeightMismatchFallsBackToBaseTexture() {
        MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nbiomes.1=ExtremeHills Desert\nheights.1=10 60-70\n"));
        List<String> variants = List.of("base.png", "alt.png");

        // Exact single height; legacy pack spelling ExtremeHills must match
        // the registry id the runtime actually passes.
        assertEquals("alt.png",
                RandomEntityResolver.resolveWithSeed(0, "base.png", variants, rules, 0, 10, 0, "minecraft:extreme_hills"));
        // Range bounds inclusive.
        assertEquals("alt.png",
                RandomEntityResolver.resolveWithSeed(0, "base.png", variants, rules, 0, 60, 0, "minecraft:desert"));
        assertEquals("alt.png",
                RandomEntityResolver.resolveWithSeed(0, "base.png", variants, rules, 0, 70, 0, "DESERT"));
        // Height outside range -> base.
        assertEquals("base.png",
                RandomEntityResolver.resolveWithSeed(0, "base.png", variants, rules, 0, 59, 0, "desert"));
        assertEquals("base.png",
                RandomEntityResolver.resolveWithSeed(0, "base.png", variants, rules, 0, 71, 0, "desert"));
        // Biome mismatch -> base.
        assertEquals("base.png",
                RandomEntityResolver.resolveWithSeed(0, "base.png", variants, rules, 0, 64, 0, "minecraft:plains"));
        assertEquals("base.png",
                RandomEntityResolver.resolveWithSeed(0, "base.png", variants, rules, 0, 64, 0, null));
    }

    @Test
    void variantEnumerationStopsAtFirstGap() {
        Set<String> present = Set.of(
                "mob/cow_2.png",
                "mob/cow_3.png",
                // cow_4.png intentionally absent
                "mob/cow_5.png"
        );
        List<String> variants = RandomEntityVariants.enumerate("mob/cow.png", present::contains);
        assertEquals(List.of("mob/cow.png", "mob/cow_2.png", "mob/cow_3.png"), variants,
                "legacy _N enumeration must stop at the first missing number and ignore _5.png");
    }

    @Test
    void variantEnumerationUsesOptiFineSpecNamingFirst() {
        Set<String> present = Set.of(
                "mob/cow2.png",
                "mob/cow3.png",
                // cow4.png intentionally absent; the legacy twin must not fill the gap
                "mob/cow_4.png",
                "mob/cow5.png"
        );
        assertEquals(List.of("mob/cow.png", "mob/cow2.png", "mob/cow3.png"),
                RandomEntityVariants.enumerate("mob/cow.png", present::contains),
                "spec naming wins and schemes never mix within one sequence");

        Set<String> bothSchemes = Set.of("mob/cow2.png", "mob/cow_2.png", "mob/cow_3.png");
        assertEquals(List.of("mob/cow.png", "mob/cow2.png"),
                RandomEntityVariants.enumerate("mob/cow.png", bothSchemes::contains),
                "spec skin 2 chooses the scheme; legacy _3 must not extend it");
    }

    @Test
    void variantEnumerationUsesDotSeparatorWhenStemEndsInDigit() {
        Set<String> present = Set.of(
                "mob/slime16.2.png",
                "mob/slime16.3.png",
                "mob/slime162.png"
        );
        assertEquals(List.of("mob/slime16.png", "mob/slime16.2.png", "mob/slime16.3.png"),
                RandomEntityVariants.enumerate("mob/slime16.png", present::contains),
                "digit-ending stems use the .N separator, not bare concatenation");

        Set<String> legacyOnly = Set.of("mob/slime16_2.png");
        assertEquals(List.of("mob/slime16.png", "mob/slime16_2.png"),
                RandomEntityVariants.enumerate("mob/slime16.png", legacyOnly::contains),
                "legacy _N fallback still applies to digit-ending stems");
    }

    @Test
    void variantEnumerationFindsUppercasePngSheets() {
        // The scanner indexes cow.PNG/cow2.PNG (endsWithPng is
        // case-insensitive) but lookup constructs the lowercase variant
        // path, so enumeration must probe the uppercase spelling too.
        Set<String> upper = Set.of("mob/cow.PNG", "mob/cow2.PNG", "mob/cow3.PNG");
        assertEquals(List.of("mob/cow.PNG", "mob/cow2.PNG", "mob/cow3.PNG"),
                RandomEntityVariants.enumerate(
                        "textures/entity/cow.png", "mob/cow.png", upper::contains),
                "uppercase-extension sheets must not be dead");

        Set<String> upperLegacy = Set.of("mob/cow_2.PNG", "mob/cow_3.PNG");
        assertEquals(List.of("textures/entity/cow.png", "mob/cow_2.PNG", "mob/cow_3.PNG"),
                RandomEntityVariants.enumerate(
                        "textures/entity/cow.png", "mob/cow.png", upperLegacy::contains),
                "legacy scheme also probes the uppercase spelling");

        Set<String> both = Set.of("mob/cow.png", "mob/cow.PNG", "mob/cow2.png", "mob/cow2.PNG");
        assertEquals(List.of("mob/cow.png", "mob/cow2.png"),
                RandomEntityVariants.enumerate(
                        "textures/entity/cow.png", "mob/cow.png", both::contains),
                "the constructed spelling wins when both exist");

        Set<String> gap = Set.of("mob/cow2.PNG", "mob/cow4.PNG");
        assertEquals(List.of("textures/entity/cow.png", "mob/cow2.PNG"),
                RandomEntityVariants.enumerate(
                        "textures/entity/cow.png", "mob/cow.png", gap::contains),
                "enumeration still stops at the first gap");
    }

    @Test
    void fallbackPropertiesStripsAllEightAuxiliarySuffixes() {
        List<String> suffixes = List.of(
                "_eyes", "_overlay", "_tame", "_angry",
                "_collar", "_fur", "_invulnerable", "_shooting");
        for (String suffix : suffixes) {
            assertEquals("assets/minecraft/mcpatcher/mob/wolf.properties",
                    RandomEntityVariants.fallbackPropertiesPath(
                            "assets/minecraft/mcpatcher/mob/wolf" + suffix + ".properties"),
                    "should strip " + suffix);
        }
        assertNull(RandomEntityVariants.fallbackPropertiesPath("assets/minecraft/mcpatcher/mob/wolf.properties"));
        assertNull(RandomEntityVariants.fallbackPropertiesPath("assets/minecraft/mcpatcher/mob/_eyes.properties"),
                "must not strip the entire stem");

        Set<String> onlyParent = Set.of("mob/spider.properties");
        assertEquals("mob/spider.properties",
                RandomEntityVariants.resolvePropertiesPath("mob/spider_eyes.properties", onlyParent::contains));

        Set<String> both = Set.of("mob/spider.properties", "mob/spider_eyes.properties");
        assertEquals("mob/spider_eyes.properties",
                RandomEntityVariants.resolvePropertiesPath("mob/spider_eyes.properties", both::contains),
                "direct properties wins over fallback");
    }

    @Test
    void parsesBothSkinsAndTexturesWithSkinsPrecedenceAndWildcards() {
        MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\ntextures.1=3\n"
                        + "textures.2=3 4\n"
                        + "skins.3=*\n"
                        + "textures.4=all\n"
                        + "skins.5=any\n"));
        assertEquals(5, rules.entries().size());
        assertEquals(List.of(2), rules.entries().get(0).skins(), "skins.1 wins over textures.1");
        assertFalse(rules.entries().get(0).allSkins());
        assertEquals(List.of(3, 4), rules.entries().get(1).skins(), "textures.2 read when skins.2 absent");
        assertTrue(rules.entries().get(2).allSkins());
        assertTrue(rules.entries().get(3).allSkins());
        assertTrue(rules.entries().get(4).allSkins());

        List<String> variants = List.of("v1.png", "v2.png", "v3.png");
        MobRuleList wildcardOnly = MobRuleList.parse(McPatcherProperties.parse("textures.1=*\n"));
        assertEquals("v3.png",
                RandomEntityResolver.resolveWithSeed(2, "v1.png", variants, wildcardOnly, 0, 64, 0, null));
    }

    @Test
    void mobPackScannerRootPrecedenceRandomOverOptifineMobOverMcpatcher() throws IOException {
        byte[] dummyPng = new byte[]{1, 2, 3};
        PackResourceSource source = PackResourceSource.ofMap(Map.ofEntries(
                Map.entry("assets/minecraft/optifine/random/entity/zombie/zombie2.png", dummyPng),
                Map.entry("assets/minecraft/optifine/random/entity/zombie/zombie3.png", dummyPng),
                Map.entry("assets/minecraft/optifine/random/entity/zombie/zombie.properties",
                        "skins.1=2\nbiomes.1=plains\n".getBytes(StandardCharsets.UTF_8)),
                Map.entry("assets/minecraft/optifine/mob/zombie/zombie_2.png", dummyPng),
                Map.entry("assets/minecraft/mcpatcher/mob/zombie/zombie_2.png", dummyPng),
                Map.entry("assets/minecraft/mcpatcher/mob/zombie/zombie.properties",
                        "skins.1=2\n".getBytes(StandardCharsets.UTF_8)),
                Map.entry("assets/minecraft/optifine/mob/creeper/creeper2.png", dummyPng),
                Map.entry("assets/minecraft/optifine/mob/creeper/creeper3.png", dummyPng),
                Map.entry("assets/minecraft/mcpatcher/mob/creeper/creeper_2.png", dummyPng),
                Map.entry("assets/minecraft/mcpatcher/mob/pig/pig_2.png", dummyPng),
                Map.entry("assets/minecraft/mcpatcher/mob/spider_eyes_2.png", dummyPng),
                Map.entry("assets/minecraft/mcpatcher/mob/spider.properties",
                        "skins.1=2\n".getBytes(StandardCharsets.UTF_8))
        ));

        MobPackScanner.Result scanned = MobPackScanner.scan(source);
        assertTrue(scanned.skipped().isEmpty());
        assertFalse(scanned.index().isEmpty());

        MobPackScanner.MobAsset zombie = scanned.index().lookup("assets/minecraft/textures/entity/zombie/zombie.png");
        assertNotNull(zombie);
        assertEquals(List.of(
                "assets/minecraft/textures/entity/zombie/zombie.png",
                "assets/minecraft/optifine/random/entity/zombie/zombie2.png",
                "assets/minecraft/optifine/random/entity/zombie/zombie3.png"), zombie.variants(),
                "optifine/random takes precedence over both mob roots, spec naming enumerated");
        assertEquals("assets/minecraft/optifine/random/entity/zombie/zombie.properties", zombie.propertiesPath());

        MobPackScanner.MobAsset creeper = scanned.index().lookup("assets/minecraft/textures/entity/creeper/creeper.png");
        assertNotNull(creeper);
        assertEquals(List.of(
                "assets/minecraft/textures/entity/creeper/creeper.png",
                "assets/minecraft/optifine/mob/creeper/creeper2.png",
                "assets/minecraft/optifine/mob/creeper/creeper3.png"), creeper.variants(),
                "optifine/mob takes precedence over mcpatcher/mob");
        assertTrue(creeper.rules().isEmpty());

        MobPackScanner.MobAsset pig = scanned.index().lookup("assets/minecraft/textures/entity/pig/pig.png");
        assertNotNull(pig);
        assertEquals(List.of(
                "assets/minecraft/textures/entity/pig/pig.png",
                "assets/minecraft/mcpatcher/mob/pig/pig_2.png"), pig.variants(),
                "mcpatcher/mob legacy root and _N naming still load");

        MobPackScanner.MobAsset spiderEyes = scanned.index().lookup("assets/minecraft/textures/entity/spider_eyes.png");
        assertNotNull(spiderEyes);
        assertEquals("assets/minecraft/mcpatcher/mob/spider.properties", spiderEyes.propertiesPath(),
                "spider_eyes falls back to parent spider.properties");

        assertNull(scanned.index().lookup("assets/minecraft/textures/entity/cow/cow.png"));
        assertNull(scanned.index().lookup("assets/minecraft/textures/blocks/stone.png"));
        assertNull(MobPackScanner.toMobPath("assets/minecraft/textures/blocks/stone.png", "mcpatcher"));
        assertEquals("assets/minecraft/optifine/mob/zombie/zombie.png",
                MobPackScanner.toMobPath("assets/minecraft/textures/entity/zombie/zombie.png", "optifine"));
    }

    @Test
    void cacheTrimsFromOver250DownTo200OldestFirstAndSupportsEvictAndClear() {
        RandomEntityCache<String, String> cache = new RandomEntityCache<>();
        for (int i = 0; i < 250; i++) {
            cache.put("mob/z.png", i, "v" + i);
        }
        assertEquals(250, cache.size());
        // Accessing entry 0 must NOT refresh its insertion order (FIFO, not LRU).
        assertEquals("v0", cache.get("mob/z.png", 0));

        // Adding the 251st entry trims oldest 51 entries [0..50], keeping [51..250] (200 entries).
        cache.put("mob/z.png", 250, "v250");
        assertEquals(200, cache.size());
        assertNull(cache.get("mob/z.png", 0));
        assertNull(cache.get("mob/z.png", 50));
        assertEquals("v51", cache.get("mob/z.png", 51));
        assertEquals("v250", cache.get("mob/z.png", 250));

        // Entity-ID recycling eviction removes all textures for that entity only.
        cache.put("mob/z_eyes.png", 51, "eyes51");
        cache.evictEntity(51);
        assertNull(cache.get("mob/z.png", 51));
        assertNull(cache.get("mob/z_eyes.png", 51));
        assertEquals("v52", cache.get("mob/z.png", 52));

        cache.clear();
        assertEquals(0, cache.size());
    }

    @Test
    void resolvesEndToEndFromEntityIdWithRangesNegativeHeightsAndSkin1Override() throws IOException {
        byte[] dummyPng = new byte[]{1, 2, 3};
        PackResourceSource source = PackResourceSource.ofMap(Map.of(
                "assets/minecraft/mcpatcher/mob/zombie/zombie.png", dummyPng,
                "assets/minecraft/mcpatcher/mob/zombie/zombie_2.png", dummyPng,
                "assets/minecraft/mcpatcher/mob/zombie/zombie_3.png", dummyPng,
                "assets/minecraft/mcpatcher/mob/zombie/zombie.properties",
                "skins.1=1-3\nheights.1=-10-20\n".getBytes(StandardCharsets.UTF_8)
        ));

        MobPackScanner.MobAsset asset = MobPackScanner.scan(source).index()
                .lookup("assets/minecraft/textures/entity/zombie/zombie.png");
        assertNotNull(asset);
        assertEquals(List.of(
                "assets/minecraft/mcpatcher/mob/zombie/zombie.png",
                "assets/minecraft/mcpatcher/mob/zombie/zombie_2.png",
                "assets/minecraft/mcpatcher/mob/zombie/zombie_3.png"), asset.variants(),
                "skin 1 uses mcpatcher/mob override when present");

        // Entity 42 -> seed -517366931 -> floorMod(-517366931, 3) == 1 -> slot 1 -> zombie_2.png.
        String chosen = RandomEntityResolver.resolve(
                42L, asset.baseTexturePath(), asset.variants(), asset.rules(), 0, -5, 0, "plains");
        assertEquals("assets/minecraft/mcpatcher/mob/zombie/zombie_2.png", chosen);

        // Outside height range -> falls back to base texture.
        String outside = RandomEntityResolver.resolve(
                42L, asset.baseTexturePath(), asset.variants(), asset.rules(), 0, 21, 0, "plains");
        assertEquals("assets/minecraft/textures/entity/zombie/zombie.png", outside);

        // Out-of-range skin index in rule falls back to base texture.
        MobRuleList outOfRange = MobRuleList.parse(McPatcherProperties.parse("skins.1=99\n"));
        assertEquals(asset.baseTexturePath(),
                RandomEntityResolver.resolveWithSeed(0, asset.baseTexturePath(), asset.variants(), outOfRange, 0, 0, 0, null));
    }

    private static String resolve(MobRuleList rules, int seed, int y, String biome) {
        return RandomEntityResolver.resolveWithSeed(
                seed, "base.png", List.of("base.png", "v2.png", "v3.png"), rules, 0, y, 0, biome);
    }

    @Test
    void unsupportedConditionsFailClosedInsteadOfBroadening() {
        // Conditions Facet cannot evaluate yet and an unknown key:
        // none may be dropped, or the gated skin would match every mob
        // and shadow the later plain entry. (A case variant of a
        // supported key such as Baby.1 is not here: since #3261 it
        // parses as the canonical baby.1 condition.)
        List<String> conditions = List.of(
                "colors.1=red",
                "health.1=50", "moonPhase.1=0", "sizes.1=2", "frobnicate.1=x",
                // Documented nbt.N.TAG ends in the tag name, not the
                // entry index; it must fail closed like the rest.
                "nbt.1.Potion=minecraft:strength", "nbt.1.display.Name=Bob");
        for (String condition : conditions) {
            MobRuleList gatedThenPlain = MobRuleList.parse(McPatcherProperties.parse(
                    "skins.1=2\n" + condition + "\nskins.2=3\n"));
            assertEquals(2, gatedThenPlain.entries().size(), condition + ": entry retained, not dropped");
            assertTrue(gatedThenPlain.entries().get(0).neverMatches(), condition);
            assertEquals("v3.png", resolve(gatedThenPlain, 0, 64, "minecraft:plains"),
                    condition + ": gated entry must not shadow the later plain entry");

            MobRuleList soleGated = MobRuleList.parse(McPatcherProperties.parse(
                    "skins.1=2\n" + condition + "\n"));
            // Seed 1 would pick v2 under uniform fallback; base proves the
            // retained entry suppresses it.
            assertEquals("base.png", resolve(soleGated, 1, 64, "minecraft:plains"),
                    condition + ": sole gated entry returns base, not a uniform variant");
        }
    }

    private static String resolveProfession(MobRuleList rules, Integer profession) {
        return RandomEntityResolver.resolveWithSeed(
                0, "base.png", List.of("base.png", "v2.png", "v3.png"), rules,
                0, 64, 0, "minecraft:plains", profession);
    }

    @Test
    void professionsConditionMatchesVillagerProfession() {
        // Numeric ids (the era spelling) and the six 1.12.2 names name
        // the same professions; a list matches any of them.
        MobRuleList numeric = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nprofessions.1=0 1\nskins.2=3\n"));
        assertFalse(numeric.entries().get(0).neverMatches());
        assertTrue(numeric.diagnostics().isEmpty());
        assertEquals(Set.of(0, 1), numeric.entries().get(0).professions());
        assertEquals("v2.png", resolveProfession(numeric, 0), "farmer matches");
        assertEquals("v2.png", resolveProfession(numeric, 1), "librarian matches");
        assertEquals("v3.png", resolveProfession(numeric, 2), "priest falls through");
        assertEquals("v3.png", resolveProfession(numeric, null),
                "an entity with no profession never matches a professions.N entry");
        assertEquals("v3.png", resolve(numeric, 0, 64, "minecraft:plains"),
                "the no-profession shorthand never matches it either");

        MobRuleList named = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nprofessions.1=Farmer NITWIT\nskins.2=3\n"));
        assertEquals(Set.of(0, 5), named.entries().get(0).professions());
        assertEquals("v2.png", resolveProfession(named, 5));
        assertEquals("v3.png", resolveProfession(named, 4));

        // AND with a sibling condition: both must hold.
        MobRuleList andBiome = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nprofessions.1=blacksmith\nbiomes.1=desert\nskins.2=3\n"));
        assertEquals("v3.png", resolveProfession(andBiome, 3),
                "profession matches but biome (plains) does not");
        assertEquals("v2.png", RandomEntityResolver.resolveWithSeed(
                0, "base.png", List.of("base.png", "v2.png", "v3.png"), andBiome,
                0, 64, 0, "minecraft:desert", 3));

        // Anything that is not a 1.12.2 profession (or cleric, the
        // exact 1.14 rename of priest) fails closed with a diagnostic
        // instead of broadening or narrowing the entry: out-of-range
        // ids, modern career names, name:level, blank, garbage beside
        // a valid token.
        for (String props : List.of(
                "skins.1=2\nprofessions.1=6\nskins.2=3\n",
                "skins.1=2\nprofessions.1=-1\nskins.2=3\n",
                "skins.1=2\nprofessions.1=toolsmith\nskins.2=3\n",
                "skins.1=2\nprofessions.1=farmer:1\nskins.2=3\n",
                "skins.1=2\nprofessions.1=\nskins.2=3\n",
                "skins.1=2\nprofessions.1=farmer bogus\nskins.2=3\n")) {
            MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(props));
            assertTrue(rules.entries().get(0).neverMatches(), props);
            assertEquals(1, rules.diagnostics().size(), props);
            assertEquals("v3.png", resolveProfession(rules, 0),
                    props + ": refused entry falls through even for a farmer");
        }
        MobRuleList invalid = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nprofessions.1=toolsmith\n"));
        assertEquals(List.of("entry .1 never matches: 'professions.1' has an unparseable profession"),
                invalid.diagnostics());
    }

    @Test
    void aPresentButBlankWeightsKeyFailsClosedInsteadOfGoingUniform() {
        for (String blank : List.of("weights.1=", "weights.1=   ")) {
            MobRuleList sole = MobRuleList.parse(McPatcherProperties.parse("skins.1=2 3\n" + blank + "\n"));
            assertTrue(sole.entries().get(0).neverMatches(), blank);
            assertEquals(List.of("entry .1 never matches: 'weights.1' has no weight"),
                    sole.diagnostics(), blank);
            // Seed 1 would pick v2 under uniform selection; base proves the entry no longer applies.
            assertEquals("base.png", resolve(sole, 1, 64, "minecraft:plains"), blank);
        }
        // Absent weights stay uniform, a real weights key is unchanged, and a later good entry
        // beside a blank one still applies.
        MobRuleList absent = MobRuleList.parse(McPatcherProperties.parse("skins.1=2 3\n"));
        assertFalse(absent.entries().get(0).neverMatches());
        assertTrue(absent.diagnostics().isEmpty());
        MobRuleList weighted = MobRuleList.parse(McPatcherProperties.parse("skins.1=2 3\nweights.1=1 2\n"));
        assertFalse(weighted.entries().get(0).neverMatches());
        MobRuleList mixed = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nweights.1=\nbiomes.1=plains\nskins.2=3\nbiomes.2=plains\n"));
        assertEquals("v3.png", resolve(mixed, 0, 64, "minecraft:plains"));
    }

    @Test
    void aNegativeWeightRefusesTheEntryInsteadOfClampingToZero() {
        List<String> variants = List.of("v1.png", "v2.png", "v3.png", "v4.png");
        for (String weights : List.of("-5 -1", "-5 1", "1 -5", "-1")) {
            MobRuleList list = MobRuleList.parse(McPatcherProperties.parse(
                    "skins.1=2 3\nweights.1=" + weights + "\nskins.2=4\n"));
            assertTrue(list.entries().get(0).neverMatches(), weights);
            assertEquals(List.of("entry .1 never matches: 'weights.1' has a weight that is not a"
                    + " non-negative whole number"), list.diagnostics(), weights);
            // entry 1 no longer shadows entry 2
            for (int seed = -4; seed < 4; seed++) {
                assertEquals("v4.png",
                        RandomEntityResolver.resolveWithSeed(seed, "v1.png", variants, list, 0, 64, 0, null),
                        weights + " seed " + seed);
            }
        }
        // zero is still a valid weight (that skin is never picked), and positive weights are unchanged
        MobRuleList zero = MobRuleList.parse(McPatcherProperties.parse("skins.1=2 3\nweights.1=0 4\n"));
        assertFalse(zero.entries().get(0).neverMatches());
        assertTrue(zero.diagnostics().isEmpty());
        MobRuleList positive = MobRuleList.parse(McPatcherProperties.parse("skins.1=2 3\nweights.1=1 3\n"));
        assertFalse(positive.entries().get(0).neverMatches());
    }

    @Test
    void anEntryIndexPastIntMaxIsARefusedEntryNotADroppedKey() {
        List<String> variants = List.of("v1.png", "v2.png", "v3.png");
        // The sole entry has an index that does not fit an int. Dropping it left no entries, so
        // the resolver chose uniformly among every variant everywhere.
        MobRuleList sole = MobRuleList.parse(McPatcherProperties.parse(
                "skins.2147483648=2\nbiomes.2147483648=desert\n"));
        assertEquals(1, sole.entries().size());
        assertTrue(sole.entries().get(0).neverMatches());
        assertEquals(List.of("entry .2147483648 never matches: the index is larger than 2147483647"),
                sole.diagnostics());
        for (int seed = 0; seed < 8; seed++) {
            assertEquals("v1.png",
                    RandomEntityResolver.resolveWithSeed(seed, "v1.png", variants, sole, 0, 64, 0, null),
                    "the base texture, not a uniform pick: seed " + seed);
        }
        // the nbt.N.TAG form, a long digit run, and a numbered entry beside it
        MobRuleList mixed = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=3\nnbt.99999999999999999999.Foo=bar\nskins.99999999999=2\n"));
        assertEquals(2, mixed.entries().size());
        assertFalse(mixed.entries().get(0).neverMatches());
        assertEquals(1, mixed.entries().get(0).index());
        assertTrue(mixed.entries().get(1).neverMatches());
        assertEquals(2, mixed.diagnostics().size());
        // the largest int is still an ordinary entry; a non-digit suffix beside
        // it is a refused garbled key (see below), not a dropped one
        MobRuleList ok = MobRuleList.parse(McPatcherProperties.parse("skins.2147483647=2\nskins.abc=2\n"));
        assertEquals(2, ok.entries().size());
        assertFalse(ok.entries().get(0).neverMatches());
        assertTrue(ok.entries().get(1).neverMatches());
        assertEquals(List.of("garbled key 'skins.abc' never matches: it has no parseable entry index"),
                ok.diagnostics());
    }

    @Test
    void garbledIndexKeysFailClosedInsteadOfWideningOrGoingUniform() {
        // A supported key whose entry index is garbled (skins.1a, skins.-1,
        // biomes.1a, bare skins=) used to hit continue with no entry and no
        // diagnostic: a sole garbled entry read as EMPTY and fell back to
        // uniform selection, and a garbled condition beside skins.1 widened
        // that entry to every mob. Every supported prefix, sole:
        for (String key : List.of(
                "skins.1a=2", "textures.1a=2", "weights.1a=1", "biomes.1a=desert",
                "heights.1a=64", "minHeight.1a=0", "maxHeight.1a=64", "baby.1a=true",
                "professions.1a=farmer", "skins.-1=2", "skins.abc=2", "skins.=2", "skins=2")) {
            MobRuleList sole = MobRuleList.parse(McPatcherProperties.parse(key + "\n"));
            assertEquals(1, sole.entries().size(), key + ": entry retained, not dropped");
            assertTrue(sole.entries().get(0).neverMatches(), key);
            assertEquals(1, sole.diagnostics().size(), key);
            assertTrue(sole.diagnostics().get(0).contains("'" + key.substring(0, key.indexOf('=')) + "'"),
                    key + ": diagnostic names the key, got " + sole.diagnostics());
            // Seed 1 would pick v2 under uniform fallback; base proves the
            // retained entry suppresses it.
            assertEquals("base.png", resolve(sole, 1, 64, "minecraft:plains"), key);
        }
        MobRuleList named = MobRuleList.parse(McPatcherProperties.parse("skins.1a=2\n"));
        assertEquals(List.of("entry .1 never matches: garbled key 'skins.1a'"
                + " has no parseable entry index"), named.diagnostics());

        // The widening shape: the garbled condition names entry 1, so entry 1
        // refuses instead of matching in the plains, and the later plain
        // entry still applies everywhere.
        MobRuleList widened = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nbiomes.1a=desert\nskins.2=3\n"));
        assertEquals(2, widened.entries().size());
        assertTrue(widened.entries().get(0).neverMatches());
        assertFalse(widened.entries().get(1).neverMatches());
        assertEquals(List.of("entry .1 never matches: garbled key 'biomes.1a'"
                + " has no parseable entry index"), widened.diagnostics());
        assertEquals("v3.png", resolve(widened, 0, 64, "minecraft:plains"));
        assertEquals("v3.png", resolve(widened, 0, 64, "minecraft:desert"));

        // A garbled skins key beside its garbled condition is one refused
        // entry with both keys named; the later entry still applies.
        MobRuleList pair = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1a=2\nbiomes.1a=desert\nskins.2=3\n"));
        assertEquals(2, pair.entries().size());
        assertTrue(pair.entries().get(0).neverMatches());
        assertEquals(2, pair.diagnostics().size());
        assertEquals("v3.png", resolve(pair, 0, 64, "minecraft:desert"));

        // A bare supported key names no entry at all: it retains one
        // never-matching entry with a diagnostic (like the overflow index)
        // instead of vanishing, and numbered entries are unchanged.
        MobRuleList bare = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nskins=3\nskins.2=3\n"));
        assertEquals(3, bare.entries().size());
        assertFalse(bare.entries().get(0).neverMatches());
        assertTrue(bare.entries().get(2).neverMatches());
        assertEquals(List.of("garbled key 'skins' never matches: it has no parseable entry index"),
                bare.diagnostics());
        assertEquals("v2.png", resolve(bare, 0, 64, "minecraft:plains"));
    }

    @Test
    void failClosedEntriesCarryDiagnostics() {
        // Every seat that retains an entry as never-matching names the
        // reason, so the runtime WARN log can tell the pack author why.
        MobRuleList unsupported = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\ncolors.1=red\nskins.2=3\n"));
        assertEquals(List.of("entry .1 never matches: unsupported condition key 'colors.1'"),
                unsupported.diagnostics());

        MobRuleList nbt = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nnbt.1.Potion=minecraft:strength\nskins.2=3\n"));
        assertEquals(List.of("entry .1 never matches: unsupported condition key 'nbt.1.Potion'"),
                nbt.diagnostics());

        MobRuleList clean = MobRuleList.parse(McPatcherProperties.parse("skins.1=2\nbiomes.1=plains\n"));
        assertTrue(clean.diagnostics().isEmpty(), "a fully supported rule list stays silent");

        for (String props : List.of(
                "skins.1=x\n",
                "skins.1=2\nbiomes.1=\n",
                "skins.1=2\nheights.1=abc\n",
                "skins.1=2\nminHeight.1=abc\n",
                "skins.1=2\nheights.1=10-20\nminHeight.1=60\n")) {
            MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(props));
            assertTrue(rules.entries().get(0).neverMatches(), props);
            assertEquals(1, rules.diagnostics().size(), props);
            assertTrue(rules.diagnostics().get(0).startsWith("entry .1 never matches: "), props);
        }
    }

    @Test
    void scannerSurfacesFailClosedWarningsWithPath() throws Exception {
        PackResourceSource source = PackResourceSource.ofMap(Map.ofEntries(
                Map.entry("assets/minecraft/optifine/random/entity/zombie/zombie2.png", new byte[]{1}),
                Map.entry("assets/minecraft/optifine/random/entity/zombie/zombie.properties",
                        "skins.1=2\ncolors.1=red\n".getBytes(StandardCharsets.UTF_8))));
        MobPackScanner.Result scanned = MobPackScanner.scan(source);
        assertEquals(1, scanned.warnings().size());
        assertEquals("assets/minecraft/optifine/random/entity/zombie/zombie.properties",
                scanned.warnings().get(0).path());
        assertTrue(scanned.warnings().get(0).warning().contains("'colors.1'"));
    }

    @Test
    void minAndMaxHeightBoundAndIntersectHeights() {
        MobRuleList bounded = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nminHeight.1=60\nmaxHeight.1=70\nskins.2=3\n"));
        assertEquals("v3.png", resolve(bounded, 0, 59, null));
        assertEquals("v2.png", resolve(bounded, 0, 60, null), "min bound inclusive");
        assertEquals("v2.png", resolve(bounded, 0, 70, null), "max bound inclusive");
        assertEquals("v3.png", resolve(bounded, 0, 71, null));

        MobRuleList minOnly = MobRuleList.parse(McPatcherProperties.parse("skins.1=2\nminHeight.1=60\n"));
        assertEquals("base.png", resolve(minOnly, 0, 59, null));
        assertEquals("v2.png", resolve(minOnly, 0, 200, null));
        MobRuleList maxOnly = MobRuleList.parse(McPatcherProperties.parse("skins.1=2\nmaxHeight.1=70\n"));
        assertEquals("v2.png", resolve(maxOnly, 0, -10, null));
        assertEquals("base.png", resolve(maxOnly, 0, 71, null));

        // heights.N and the bounds intersect (AND), they do not union.
        MobRuleList intersected = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nheights.1=50-65\nminHeight.1=60\nmaxHeight.1=70\nskins.2=3\n"));
        assertEquals("v3.png", resolve(intersected, 0, 59, null));
        assertEquals("v2.png", resolve(intersected, 0, 60, null));
        assertEquals("v2.png", resolve(intersected, 0, 65, null));
        assertEquals("v3.png", resolve(intersected, 0, 66, null));

        // Disjoint heights/bounds, bad values, and min > max never match.
        for (String props : List.of(
                "skins.1=2\nheights.1=10-20\nminHeight.1=60\n",
                "skins.1=2\nminHeight.1=abc\n",
                "skins.1=2\nmaxHeight.1=\n",
                "skins.1=2\nminHeight.1=70\nmaxHeight.1=60\n")) {
            MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(props));
            assertTrue(rules.entries().get(0).neverMatches(), props);
            assertEquals("base.png", resolve(rules, 1, 64, null), props);
        }
    }

    @Test
    void parenthesisedNegativeHeightsParseLikeCtm() {
        // The documented form: a parenthesised end is one signed number.
        MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nheights.1=(-3)-64\nskins.2=3\n"));
        assertEquals(List.of(new MobRuleList.HeightRange(-3, 64)), rules.entries().get(0).heights());
        assertEquals("v2.png", resolve(rules, 0, -3, null));
        assertEquals("v2.png", resolve(rules, 0, 64, null));
        assertEquals("v3.png", resolve(rules, 0, -4, null), "below the range falls through");
        assertEquals("v3.png", resolve(rules, 0, 65, null), "above the range falls through");
        // Both ends parenthesised, a parenthesised single, and a parenthesised trailing end.
        MobRuleList forms = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nheights.1=(-64)-(-1) (-3) 0-(-3)\n"));
        assertEquals(List.of(new MobRuleList.HeightRange(-64, -1), new MobRuleList.HeightRange(-3, -3),
                new MobRuleList.HeightRange(-3, 0)), forms.entries().get(0).heights());
        assertEquals("v2.png", resolve(forms, 0, -64, null));
        assertEquals("base.png", resolve(forms, 0, 1, null));
        // Malformed parenthesis forms stay unparseable: alone, they refuse the entry.
        for (String bad : List.of("(-3", "(-3)x64", "()-64", "(-3)-")) {
            MobRuleList refused = MobRuleList.parse(McPatcherProperties.parse(
                    "skins.1=2\nheights.1=" + bad + "\n"));
            assertTrue(refused.entries().get(0).neverMatches(), bad);
            assertEquals(1, refused.diagnostics().size(), bad);
        }
    }

    @Test
    void mixedGarbageHeightsTokenRefusesEntryInsteadOfNarrowing() {
        // One valid token beside garbage used to install narrowed to the
        // valid remainder, silently; sibling conditions refuse on any
        // bad token, and heights must too.
        for (String heights : List.of("64 abc", "abc 64", "64 100-", "64 (70", "60-70 xyz")) {
            MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(
                    "skins.1=2\nheights.1=" + heights + "\nskins.2=3\n"));
            assertTrue(rules.entries().get(0).neverMatches(), heights);
            assertEquals(1, rules.diagnostics().size(), heights);
            assertTrue(rules.diagnostics().get(0).contains("'heights.1'"),
                    heights + ": diagnostic names the key, got " + rules.diagnostics());
            assertEquals("v3.png", resolve(rules, 0, 64, null),
                    heights + ": refused entry falls through even at the valid height");
        }
        // All-valid multi-range lists still match, with no diagnostic.
        MobRuleList valid = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nheights.1=64 60-70 (-3)-0\nskins.2=3\n"));
        assertFalse(valid.entries().get(0).neverMatches());
        assertTrue(valid.diagnostics().isEmpty());
        assertEquals("v2.png", resolve(valid, 0, 64, null));
        assertEquals("v2.png", resolve(valid, 0, -3, null));
        assertEquals("v3.png", resolve(valid, 0, 71, null));
    }

    @Test
    void negatedBiomesExcludeAndNullBiomeStillFails() {
        MobRuleList negated = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nbiomes.1=!desert\nskins.2=3\n"));
        assertEquals("v2.png", resolve(negated, 0, 64, "minecraft:plains"));
        assertEquals("v3.png", resolve(negated, 0, 64, "minecraft:desert"), "excluded biome falls through");
        assertEquals("v3.png", resolve(negated, 0, 64, null), "unknown biome fails any biome condition");

        MobRuleList allNegated = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nbiomes.1=!desert !savanna\n"));
        assertEquals("v2.png", resolve(allNegated, 0, 64, "plains"));
        assertEquals("base.png", resolve(allNegated, 0, 64, "desert"));
        assertEquals("base.png", resolve(allNegated, 0, 64, "minecraft:savanna"));

        // A '!' token in a non-inverted list is not the documented
        // grammar (only a leading '!' inverts the whole list), so the
        // entry fails closed instead of guessing positive+exclusion.
        MobRuleList mixed = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nbiomes.1=desert !savanna\nskins.2=3\n"));
        assertTrue(mixed.entries().get(0).neverMatches(), "misplaced '!' refuses the entry");
        assertEquals(List.of("entry .1 never matches: 'biomes.1' has a misplaced '!'"
                        + " (only the first token may start with '!')"),
                mixed.diagnostics());
        assertEquals("v3.png", resolve(mixed, 0, 64, "desert"),
                "refused entry must not shadow the later plain entry");

        // Exclusions canonicalize like positives.
        MobRuleList excludedLegacy = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nbiomes.1=!ExtremeHills\n"));
        assertEquals("base.png", resolve(excludedLegacy, 0, 64, "minecraft:extreme_hills"));
        assertEquals("v2.png", resolve(excludedLegacy, 0, 64, "minecraft:plains"));
    }

    @Test
    void leadingBangInvertsTheWholeBiomeList() {
        // Documented form: biomes.1=!jungle deep_ocean birch_forest
        // matches any biome NOT in the list. Per-token reading made it
        // match only deep_ocean/birch_forest - the inverse.
        MobRuleList inverted = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nbiomes.1=!jungle deep_ocean birch_forest\n"));
        assertFalse(inverted.entries().get(0).neverMatches());
        assertTrue(inverted.entries().get(0).biomes().isEmpty(),
                "inverted list has no positive biomes");
        assertEquals(Set.of("jungle", "deepocean", "birchforest"),
                inverted.entries().get(0).excludedBiomes());
        assertEquals("v2.png", resolve(inverted, 0, 64, "minecraft:plains"));
        assertEquals("base.png", resolve(inverted, 0, 64, "minecraft:jungle"));
        assertEquals("base.png", resolve(inverted, 0, 64, "deep_ocean"));
        assertEquals("base.png", resolve(inverted, 0, 64, "minecraft:birch_forest"));
        assertEquals("base.png", resolve(inverted, 0, 64, null),
                "unknown biome fails any biome condition");

        // Empty or doubled '!' names refuse the entry, not broaden it.
        for (String value : List.of("!", "!jungle !", "!jungle !!desert")) {
            MobRuleList bad = MobRuleList.parse(McPatcherProperties.parse(
                    "skins.1=2\nbiomes.1=" + value + "\n"));
            assertTrue(bad.entries().get(0).neverMatches(), value);
            assertEquals(1, bad.diagnostics().size(), value);
            assertEquals("base.png", resolve(bad, 1, 64, "minecraft:plains"), value);
        }
    }

    @Test
    void biomeSpellingsCanonicalizeAcrossNamespaceAndSeparators() {
        for (String packSpelling : List.of(
                "ExtremeHills", "extreme_hills", "minecraft:extreme_hills",
                "minecraft:ExtremeHills", "Extreme-Hills")) {
            MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(
                    "skins.1=2\nbiomes.1=" + packSpelling + "\n"));
            assertEquals("v2.png", resolve(rules, 0, 64, "minecraft:extreme_hills"), packSpelling);
            assertEquals("v2.png", resolve(rules, 0, 64, "extreme_hills"), packSpelling);
            assertEquals("base.png", resolve(rules, 0, 64, "minecraft:plains"), packSpelling);
        }
    }

    @Test
    void presentButUnparseableConditionsFailClosed() {
        // Each of these used to parse to an empty condition (match-all) or
        // drop the entry (uniform fallback for a sole entry).
        for (String props : List.of(
                "skins.1=2\nheights.1=abc\n",
                "skins.1=2\nheights.1=\n",
                "skins.1=2\nbiomes.1=_\n",
                "skins.1=2\nbiomes.1=!\n",
                "skins.1=2\nbiomes.1=\n",
                "skins.1=abc\n",
                "skins.1=\n")) {
            MobRuleList sole = MobRuleList.parse(McPatcherProperties.parse(props));
            assertEquals(1, sole.entries().size(), props + ": entry retained");
            assertTrue(sole.entries().get(0).neverMatches(), props);
            assertEquals("base.png", resolve(sole, 1, 64, "minecraft:plains"), props);

            MobRuleList thenPlain = MobRuleList.parse(McPatcherProperties.parse(props + "skins.2=3\n"));
            assertEquals("v3.png", resolve(thenPlain, 0, 64, "minecraft:plains"),
                    props + ": later plain entry still applies");
        }
    }

    private static String resolveBaby(MobRuleList rules, boolean baby) {
        return RandomEntityResolver.resolveWithSeed(
                0, "base.png", List.of("base.png", "v2.png", "v3.png"), rules, 0, 64, 0, "minecraft:plains", baby);
    }

    @Test
    void babyConditionMatchesLiveChildState() {
        MobRuleList babyOnly = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nbaby.1=true\nskins.2=3\n"));
        assertFalse(babyOnly.entries().get(0).neverMatches());
        assertTrue(babyOnly.diagnostics().isEmpty());
        assertEquals(Boolean.TRUE, babyOnly.entries().get(0).baby());
        assertNull(babyOnly.entries().get(1).baby(), "no baby.N means any age");
        assertEquals("v2.png", resolveBaby(babyOnly, true));
        assertEquals("v3.png", resolveBaby(babyOnly, false),
                "adult falls through to the plain entry, baby entry does not shadow it");
        // The adult-state shorthand never matches baby.1=true.
        assertEquals("v3.png", resolve(babyOnly, 0, 64, "minecraft:plains"));

        MobRuleList adultOnly = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nbaby.1=false\nskins.2=3\n"));
        assertEquals("v3.png", resolveBaby(adultOnly, true));
        assertEquals("v2.png", resolveBaby(adultOnly, false));

        // baby.N ANDs with the other conditions, it does not replace them.
        MobRuleList babyInDesert = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nbaby.1=true\nbiomes.1=desert\nskins.2=3\n"));
        assertEquals("v3.png", resolveBaby(babyInDesert, true), "baby in plains: biome still gates");
        assertEquals("v2.png", RandomEntityResolver.resolveWithSeed(
                0, "base.png", List.of("base.png", "v2.png", "v3.png"), babyInDesert,
                0, 64, 0, "minecraft:desert", true));

        // Case/whitespace in the value is tolerated; the key stays case-sensitive.
        MobRuleList padded = MobRuleList.parse(McPatcherProperties.parse("skins.1=2\nbaby.1= True \n"));
        assertEquals("v2.png", resolveBaby(padded, true));

        // Anything that is not true/false fails closed with a diagnostic.
        for (String props : List.of(
                "skins.1=2\nbaby.1=yes\nskins.2=3\n",
                "skins.1=2\nbaby.1=1\nskins.2=3\n",
                "skins.1=2\nbaby.1=\nskins.2=3\n")) {
            MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(props));
            assertTrue(rules.entries().get(0).neverMatches(), props);
            assertEquals(1, rules.diagnostics().size(), props);
            assertEquals("v3.png", resolveBaby(rules, true), props);
            assertEquals("v3.png", resolveBaby(rules, false), props);
        }
        MobRuleList invalid = MobRuleList.parse(McPatcherProperties.parse("skins.1=2\nbaby.1=yes\n"));
        assertEquals(List.of("entry .1 never matches: 'baby.1' is not true or false"),
                invalid.diagnostics());
    }

    @Test
    void conditionOnlyEntriesFailClosedInsteadOfUniform() {
        // Conditions with no skins.N/textures.N used to create no entry at
        // all, so a sole such entry returned EMPTY and selection broadened
        // to uniform across all variants, with no diagnostic.
        for (String props : List.of(
                "biomes.1=desert\n",
                "baby.1=true\n",
                "heights.1=60-70\n",
                "minHeight.1=60\n",
                "weights.1=5\n")) {
            MobRuleList sole = MobRuleList.parse(McPatcherProperties.parse(props));
            assertEquals(1, sole.entries().size(), props + ": entry retained, not dropped");
            assertFalse(sole.isEmpty(), props + ": must not collapse to EMPTY/uniform");
            assertTrue(sole.entries().get(0).neverMatches(), props);
            assertTrue(sole.diagnostics().stream()
                            .anyMatch(d -> d.contains("no 'skins.1'/'textures.1'")),
                    props + ": diagnostic names the missing skins, got " + sole.diagnostics());
            // Seed 1 would pick v2 under uniform fallback, in any biome.
            assertEquals("base.png", resolve(sole, 1, 64, "minecraft:desert"), props);
            assertEquals("base.png", resolve(sole, 1, 64, "minecraft:plains"), props);

            MobRuleList thenPlain = MobRuleList.parse(McPatcherProperties.parse(props + "skins.2=3\n"));
            assertEquals(2, thenPlain.entries().size(), props);
            assertEquals("v3.png", resolve(thenPlain, 0, 64, "minecraft:desert"),
                    props + ": later plain entry still applies");
        }

        // baby.N is a supported condition now, so a baby-only entry
        // reports only the missing skins.
        MobRuleList baby = MobRuleList.parse(McPatcherProperties.parse("baby.1=true\n"));
        assertEquals(List.of(
                "entry .1 never matches: no 'skins.1'/'textures.1' for its conditions"),
                baby.diagnostics());

        // A condition-only entry before a matching entry does not shadow it,
        // and a skins entry is unaffected by the wider index collection.
        MobRuleList mixed = MobRuleList.parse(McPatcherProperties.parse(
                "biomes.1=desert\nskins.2=2\nbiomes.2=desert\n"));
        assertEquals(2, mixed.entries().size());
        assertTrue(mixed.entries().get(0).neverMatches());
        assertFalse(mixed.entries().get(1).neverMatches());
        assertEquals("v2.png", resolve(mixed, 0, 64, "minecraft:desert"));
        assertEquals("base.png", resolve(mixed, 0, 64, "minecraft:plains"));
    }
}
