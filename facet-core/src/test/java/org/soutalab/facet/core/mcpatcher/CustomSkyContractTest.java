package org.soutalab.facet.core.mcpatcher;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for Custom Sky (issue #429 §7 / D5):
 * {@link SkyLayer}, {@link SkyFrameInputs}, {@link SkySmoothState},
 * {@link SkyEvaluator}, and {@link SkyPackScanner}.
 */
class CustomSkyContractTest {

    private static final String G5_PATH = "assets/minecraft/optifine/sky/world0/sky1.properties";
    private static final String MC_PATH = "assets/minecraft/mcpatcher/sky/world0/sky1.properties";

    private static SkyLayer parseValid(String text, String path, SkyLayer.Profile profile) {
        SkyLayer.ParseResult result = SkyLayer.parse(McPatcherProperties.parse(text), path, profile);
        assertTrue(result.isValid(), "expected valid layer, rejected with: " + result.rejectionReason());
        return result.layer();
    }

    private static SkyFrameInputs frame(int dayTicks, double worldTime, float celestial,
                                        float rain, float thunder, String biome, Integer y) {
        return new SkyFrameInputs(0, dayTicks, worldTime, celestial, rain, thunder, biome, y);
    }

    @Test
    void g5LinearFadeMatchesQuarterHalfThreeQuarterMidpoints() {
        // 6:00 (0) -> 7:00 (1000) fade-in, 17:00 (11000) -> 18:00 (12000) fade-out
        SkyLayer layer = parseValid(
                "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\n",
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5);

        assertEquals(0, layer.startFadeInTicks());
        assertEquals(1000, layer.endFadeInTicks());
        assertEquals(11000, layer.startFadeOutTicks());
        assertEquals(12000, layer.endFadeOutTicks());

        assertEquals(0.25f, SkyEvaluator.timeFade(layer, frame(250, 250.9, 0f, 0f, 0f, null, 64)), 1e-4f);
        assertEquals(0.50f, SkyEvaluator.timeFade(layer, frame(500, 500.5, 0f, 0f, 0f, null, 64)), 1e-4f);
        assertEquals(0.75f, SkyEvaluator.timeFade(layer, frame(750, 750.2, 0f, 0f, 0f, null, 64)), 1e-4f);
        assertEquals(1.00f, SkyEvaluator.timeFade(layer, frame(6000, 6000.0, 0f, 0f, 0f, null, 64)), 1e-4f);
        assertEquals(0.75f, SkyEvaluator.timeFade(layer, frame(11250, 11250.0, 0f, 0f, 0f, null, 64)), 1e-4f);
        assertEquals(0.50f, SkyEvaluator.timeFade(layer, frame(11500, 11500.0, 0f, 0f, 0f, null, 64)), 1e-4f);
        assertEquals(0.25f, SkyEvaluator.timeFade(layer, frame(11750, 11750.0, 0f, 0f, 0f, null, 64)), 1e-4f);
        assertEquals(0.00f, SkyEvaluator.timeFade(layer, frame(18000, 18000.0, 0f, 0f, 0f, null, 64)), 1e-4f);
    }

    @Test
    void mcpatcherCosineFadeHitsEndpointsAndDiffersFromLinearAtMidpoint() {
        // 6:00 (x=0) -> 12:00 (x=pi/2) -> 18:00 (x=pi) => f(x) = sin(x)
        SkyLayer layer = parseValid(
                "startFadeIn=6:00:00\nendFadeIn=12:00:00\nendFadeOut=18:00:00\n",
                MC_PATH, SkyLayer.Profile.MCPATCHER);

        assertEquals(0.0f, SkyEvaluator.timeFade(layer, frame(0, 0.0, 0f, 0f, 0f, null, 64)), 1e-4f);
        assertEquals(1.0f, SkyEvaluator.timeFade(layer, frame(6000, 6000.0, 0f, 0f, 0f, null, 64)), 1e-4f);
        assertEquals(0.0f, SkyEvaluator.timeFade(layer, frame(12000, 12000.0, 0f, 0f, 0f, null, 64)), 1e-4f);
        // Midpoint 9:00 (tick 3000, x=pi/4): sin(pi/4) = sqrt(2)/2 ~= 0.7071 (not linear 0.5)
        assertEquals((float) (Math.sqrt(2.0) / 2.0),
                SkyEvaluator.timeFade(layer, frame(3000, 3000.0, 0f, 0f, 0f, null, 64)), 1e-4f);
        // Night (0:00, tick 18000, x=3pi/2): sin(3pi/2) = -1 -> clamped to 0
        assertEquals(0.0f, SkyEvaluator.timeFade(layer, frame(18000, 18000.0, 0f, 0f, 0f, null, 64)), 1e-4f);
    }

    @Test
    void mcpatcherFadeFalseAndWrapAroundOrderingWork() {
        SkyLayer alwaysOn = parseValid("fade=false\n", MC_PATH, SkyLayer.Profile.MCPATCHER);
        assertFalse(alwaysOn.fade());
        assertEquals(1.0f, SkyEvaluator.timeFade(alwaysOn, frame(18000, 18000.5, 0f, 0f, 0f, null, 64)), 1e-4f);

        // Night sky wrapping past midnight: 20:00 -> 00:00 -> 04:00 (seconds supported)
        SkyLayer night = parseValid(
                "startFadeIn=20:00:00\nendFadeIn=00:00:00\nendFadeOut=04:00:00\n",
                MC_PATH, SkyLayer.Profile.MCPATCHER);
        // 00:00 is tick 18000 -> peak 1.0
        assertEquals(1.0f, SkyEvaluator.timeFade(night, frame(18000, 18000.0, 0f, 0f, 0f, null, 64)), 1e-4f);
        // 20:00 is tick 14000 -> 0.0
        assertEquals(0.0f, SkyEvaluator.timeFade(night, frame(14000, 14000.0, 0f, 0f, 0f, null, 64)), 1e-4f);
        // 04:00 is tick 22000 -> 0.0
        assertEquals(0.0f, SkyEvaluator.timeFade(night, frame(22000, 22000.0, 0f, 0f, 0f, null, 64)), 1e-4f);
    }

    @Test
    void weatherWeightsNormalizeThunderByRainAndHandleUnknowns() {
        String base = "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\n";
        SkyLayer clearOnly = parseValid(base, G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        SkyLayer rainOnly = parseValid(base + "weather=rain\n", G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        SkyLayer thunderOnly = parseValid(base + "weather=thunder\n", G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        SkyLayer clearAndRain = parseValid(base + "weather=clear rain\n", G5_PATH, SkyLayer.Profile.OPTIFINE_G5);

        // rain=0.8, thunder=0.4 => thunderNorm = 0.5, clear=0.2, rain=0.3, thunder=0.5
        assertEquals(0.2f, SkyEvaluator.weatherWeight(clearOnly, 0.8f, 0.4f), 1e-4f);
        assertEquals(0.3f, SkyEvaluator.weatherWeight(rainOnly, 0.8f, 0.4f), 1e-4f);
        assertEquals(0.5f, SkyEvaluator.weatherWeight(thunderOnly, 0.8f, 0.4f), 1e-4f);
        assertEquals(0.5f, SkyEvaluator.weatherWeight(clearAndRain, 0.8f, 0.4f), 1e-4f);

        // Unknown weather token produces a warning and is ignored
        SkyLayer.ParseResult withUnknown = SkyLayer.parse(
                McPatcherProperties.parse(base + "weather=clear hail\n"),
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        assertTrue(withUnknown.isValid());
        assertFalse(withUnknown.warnings().isEmpty());
        assertEquals(1.0f, SkyEvaluator.weatherWeight(withUnknown.layer(), 0.0f, 0.0f), 1e-4f);

        // MCPatcher uses 1 - rainStrength regardless of thunder
        SkyLayer mc = parseValid("fade=false\n", MC_PATH, SkyLayer.Profile.MCPATCHER);
        assertEquals(0.25f, SkyEvaluator.weatherWeight(mc, 0.75f, 0.75f), 1e-4f);
    }

    @Test
    void presentButUnparseableHeightsOrDaysRejectTheLayer() {
        String base = "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\n";
        // Present-but-blank widens exactly like all-garbled, mirroring weather=/biomes=.
        for (String bad : new String[]{"heights=high low\n", "days=a-b x\n", "heights=-\n",
                "heights=\n", "days=\n", "heights=   \n", "days= \n"}) {
            SkyLayer.ParseResult r = SkyLayer.parse(McPatcherProperties.parse(base + bad),
                    G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
            assertFalse(r.isValid(), bad + " must not widen the layer to every height or day");
            assertTrue(r.rejectionReason().contains(bad.substring(0, bad.indexOf('='))), r.rejectionReason());
        }
        // One valid token among bad ones still narrows the layer: only an all-invalid list is refused.
        SkyLayer some = parseValid(base + "heights=oops 60-80\n", G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        assertEquals(1.0f, SkyEvaluator.rawPositionWeight(some, frame(8000, 8000.0, 0f, 0f, 0f, null, 70)));
        assertEquals(0.0f, SkyEvaluator.rawPositionWeight(some, frame(8000, 8000.0, 0f, 0f, 0f, null, 10)));
        // A list past the entry cap would silently lose its tail, so it is refused too.
        StringBuilder many = new StringBuilder("days=");
        for (int i = 0; i <= SkyLayer.MAX_LIST_ENTRIES; i++) {
            many.append(i).append(' ');
        }
        assertFalse(SkyLayer.parse(McPatcherProperties.parse(base + many + "\ndaysLoop=1000\n"),
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5).isValid());
        // An absent key stays unconstrained.
        SkyLayer none = parseValid(base, G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        assertEquals(1.0f, SkyEvaluator.rawPositionWeight(none, frame(8000, 8000.0, 0f, 0f, 0f, null, 10)));
    }

    @Test
    void presentButNoValidWeatherOrBiomesRejectTheLayer() {
        String base = "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\n";
        // weather= with no valid token was an empty set: weight 0 in every weather, silently dead.
        for (String bad : new String[]{"weather=banana\n", "weather=\n", "weather=hail snow\n"}) {
            SkyLayer.ParseResult r = SkyLayer.parse(McPatcherProperties.parse(base + bad),
                    G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
            assertFalse(r.isValid(), bad + " must not leave a silently dead layer");
            assertTrue(r.rejectionReason().contains("weather"), r.rejectionReason());
        }
        SkyLayer.ParseResult banana = SkyLayer.parse(McPatcherProperties.parse(base + "weather=banana\n"),
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        assertTrue(banana.warnings().stream().anyMatch(w -> w.contains("banana")), banana.warnings().toString());
        // biomes= with no valid token was an empty set: unconstrained, silently widened to every biome.
        for (String bad : new String[]{"biomes=___\n", "biomes=\n", "biomes=--- ___\n"}) {
            SkyLayer.ParseResult r = SkyLayer.parse(McPatcherProperties.parse(base + bad),
                    G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
            assertFalse(r.isValid(), bad + " must not widen the layer to every biome");
            assertTrue(r.rejectionReason().contains("biomes"), r.rejectionReason());
        }
        // One valid token among bad ones still narrows the layer, and the bad token warns by name.
        SkyLayer.ParseResult some = SkyLayer.parse(
                McPatcherProperties.parse(base + "weather=rain banana\nbiomes=plains ___\n"),
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        assertTrue(some.isValid(), String.valueOf(some.rejectionReason()));
        assertTrue(some.warnings().stream().anyMatch(w -> w.contains("___")), some.warnings().toString());
        assertEquals(java.util.Set.of("plains"), some.layer().biomes());
        assertEquals(1.0f, SkyEvaluator.rawPositionWeight(some.layer(),
                frame(8000, 8000.0, 0f, 0f, 0f, "plains", 64)));
        assertEquals(0.0f, SkyEvaluator.rawPositionWeight(some.layer(),
                frame(8000, 8000.0, 0f, 0f, 0f, "desert", 64)));
        // More distinct biomes than the cap would silently lose the tail, so it is refused too,
        // mirroring heights=/days=; duplicates past the cap lose nothing and stay valid.
        StringBuilder many = new StringBuilder("biomes=");
        for (int i = 0; i <= SkyLayer.MAX_LIST_ENTRIES; i++) {
            many.append("biome").append(i).append(' ');
        }
        assertFalse(SkyLayer.parse(McPatcherProperties.parse(base + many + "\n"),
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5).isValid());
        StringBuilder capped = new StringBuilder("biomes=");
        for (int i = 0; i < SkyLayer.MAX_LIST_ENTRIES; i++) {
            capped.append("biome").append(i).append(' ');
        }
        SkyLayer atCap = parseValid(base + capped + "biome0 ___\n", G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        assertEquals(SkyLayer.MAX_LIST_ENTRIES, atCap.biomes().size());
        // Absent keys keep their defaults: clear-only weather, unconstrained biomes.
        SkyLayer none = parseValid(base, G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        assertEquals(java.util.Set.of(SkyLayer.Weather.CLEAR), none.weather());
        assertTrue(none.biomes().isEmpty());
    }

    @Test
    void parenthesisedNegativeHeightsParseLikeCtm() {
        String base = "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\n";
        // The documented form: a parenthesised end is one signed number.
        SkyLayer layer = parseValid(base + "heights=(-3)-64\n", G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        assertEquals(List.of(new SkyLayer.IntRange(-3, 64)), layer.heights());
        assertEquals(1.0f, SkyEvaluator.rawPositionWeight(layer, frame(8000, 8000.0, 0f, 0f, 0f, null, 0)));
        assertEquals(0.0f, SkyEvaluator.rawPositionWeight(layer, frame(8000, 8000.0, 0f, 0f, 0f, null, -10)));
        assertEquals(0.0f, SkyEvaluator.rawPositionWeight(layer, frame(8000, 8000.0, 0f, 0f, 0f, null, 70)));
        // Both ends parenthesised, a parenthesised single, and a parenthesised trailing end.
        SkyLayer forms = parseValid(base + "heights=(-64)-(-1) (-3) 0-(-3)\n",
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        assertEquals(List.of(new SkyLayer.IntRange(-64, -1), new SkyLayer.IntRange(-3, -3),
                new SkyLayer.IntRange(-3, 0)), forms.heights());
        // The unparenthesised negative form is unchanged.
        SkyLayer plain = parseValid(base + "heights=-10-20\n", G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        assertEquals(List.of(new SkyLayer.IntRange(-10, 20)), plain.heights());
        // Malformed parenthesis forms stay invalid tokens: alone, they reject the layer.
        for (String bad : new String[]{"heights=(-3\n", "heights=(-3)x64\n", "heights=()-64\n",
                "heights=(-3)-\n"}) {
            assertFalse(SkyLayer.parse(McPatcherProperties.parse(base + bad),
                    G5_PATH, SkyLayer.Profile.OPTIFINE_G5).isValid(), bad);
        }
        // days= shares the list parser but not the documented heights form.
        assertFalse(SkyLayer.parse(McPatcherProperties.parse(base + "days=(-1)-2\n"),
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5).isValid());
    }

    @Test
    void daysGateUsesStartFadeInPhase() {
        // startFadeIn = 12:00 (tick 6000), endFadeIn = 13:00 (7000), endFadeOut = 18:00 (12000)
        SkyLayer layer = parseValid(
                "startFadeIn=12:00\nendFadeIn=13:00\nendFadeOut=18:00\ndays=0\ndaysLoop=8\n",
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5);

        // worldTime = 8000 (day 0 after 6000): (8000 - 6000) / 24000 = 0 -> active
        assertTrue(SkyEvaluator.isActive(layer, frame(8000, 8000.0, 0f, 0f, 0f, null, 64)));
        // worldTime = 24000 + 8000 = 32000 (day 1): (32000 - 6000) / 24000 = 1 -> inactive
        assertFalse(SkyEvaluator.isActive(layer, frame(8000, 32000.0, 0f, 0f, 0f, null, 64)));
        // worldTime = 8 * 24000 + 8000 = 200000 (wraps back to day 0) -> active
        assertTrue(SkyEvaluator.isActive(layer, frame(8000, 200000.0, 0f, 0f, 0f, null, 64)));
        // Phase check: worldTime = 2000 (before startFadeIn=6000) => shifted = -4000 => floorMod wraps to day 7
        assertEquals(7, SkyEvaluator.g5DayIndex(2000.0, 6000, 8));
    }

    @Test
    void nightGateSkipsInactiveWindowInclusiveOfBoundaries() {
        SkyLayer layer = parseValid(
                "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\n",
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5);

        // endFadeOut=12000, startFadeIn=0 => night is [12000..23999] U {0}
        assertFalse(SkyEvaluator.isActive(layer, frame(12000, 12000.0, 0f, 0f, 0f, null, 64)));
        assertFalse(SkyEvaluator.isActive(layer, frame(18000, 18000.0, 0f, 0f, 0f, null, 64)));
        assertFalse(SkyEvaluator.isActive(layer, frame(0, 0.0, 0f, 0f, 0f, null, 64)));
        assertTrue(SkyEvaluator.isActive(layer, frame(1, 1.0, 0f, 0f, 0f, null, 64)));
        assertTrue(SkyEvaluator.isActive(layer, frame(6000, 6000.0, 0f, 0f, 0f, null, 64)));
        assertTrue(SkyEvaluator.isActive(layer, frame(11999, 11999.0, 0f, 0f, 0f, null, 64)));
    }

    @Test
    void validationRejectsInvalidG5LayersAndDerivesStartFadeOutWithClamp() {
        // Missing required times
        assertFalse(SkyLayer.parse(McPatcherProperties.parse("blend=add\n"), G5_PATH, SkyLayer.Profile.OPTIFINE_G5)
                .isValid());
        // Segments do not sum to 24000 (explicit startFadeOut inside fade-in interval)
        SkyLayer.ParseResult badSum = SkyLayer.parse(
                McPatcherProperties.parse("startFadeIn=6:00\nendFadeIn=10:00\nstartFadeOut=8:00\nendFadeOut=18:00\n"),
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        assertFalse(badSum.isValid());
        assertNotNull(badSum.rejectionReason());

        // Negative speed and non-positive daysLoop rejected
        assertFalse(SkyLayer.parse(
                McPatcherProperties.parse("startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\nspeed=-0.5\n"),
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5).isValid());
        assertFalse(SkyLayer.parse(
                McPatcherProperties.parse("startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\ndaysLoop=0\n"),
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5).isValid());

        // Path traversal rejected
        assertFalse(SkyLayer.parse(
                McPatcherProperties.parse("source=../../outside.png\nstartFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\n"),
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5).isValid());

        // Derived startFadeOut overlaps [s0, s1] -> clamped to s1!
        // s0=6:00 (0), s1=10:00 (4000), e1=12:00 (6000) => derived e0 = 6000 - 4000 = 2000 in [0, 4000] => clamped to 4000
        SkyLayer clamped = parseValid(
                "startFadeIn=6:00\nendFadeIn=10:00\nendFadeOut=12:00\n",
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        assertEquals(4000, clamped.startFadeOutTicks());
    }

    @Test
    void anAxisWithComponentsOutsideTheUnitCubeIsNormalisedNotReplaced() {
        String g5Base = "source=./sky.png\nstartFadeIn=18:00\nendFadeIn=19:00\nendFadeOut=5:00\nrotate=true\n";
        // "2 0 0" is the x axis; the effective axis is (z, y, -x) = (0, 0, -1)
        SkyLayer.Axis x2 = parseValid(g5Base + "axis=2 0 0\n", G5_PATH, SkyLayer.Profile.OPTIFINE_G5).axis();
        assertEquals(0.0f, x2.x(), 1e-6f);
        assertEquals(0.0f, x2.y(), 1e-6f);
        assertEquals(-1.0f, x2.z(), 1e-6f);
        // "3 4 0": length 5, so (0.6, 0.8, 0) before reordering -> (0, 0.8, -0.6)
        SkyLayer.Axis diagonal = parseValid(g5Base + "axis=3 4 0\n", G5_PATH, SkyLayer.Profile.OPTIFINE_G5).axis();
        assertEquals(0.0f, diagonal.x(), 1e-6f);
        assertEquals(0.8f, diagonal.y(), 1e-6f);
        assertEquals(-0.6f, diagonal.z(), 1e-6f);
        // negative large component, and the default when the vector is zero or not finite
        SkyLayer.Axis negative = parseValid(g5Base + "axis=0 -10 0\n", G5_PATH, SkyLayer.Profile.OPTIFINE_G5).axis();
        assertEquals(-1.0f, negative.y(), 1e-6f);
        for (String bad : new String[] {"0 0 0", "NaN 0 0", "Infinity 0 0", "1 2"}) {
            SkyLayer.Axis axis = parseValid(g5Base + "axis=" + bad + "\n", G5_PATH, SkyLayer.Profile.OPTIFINE_G5).axis();
            assertEquals(SkyLayer.DEFAULT_AXIS, axis, bad);
        }
        // a huge component cannot overflow the magnitude
        SkyLayer.Axis huge = parseValid(g5Base + "axis=1e30 0 0\n", G5_PATH, SkyLayer.Profile.OPTIFINE_G5).axis();
        assertEquals(-1.0f, huge.z(), 1e-6f);
    }

    @Test
    void aTinyNonZeroAxisStillNamesItsDirection() {
        String g5Base = "source=./sky.png\nstartFadeIn=18:00\nendFadeIn=19:00\nendFadeOut=5:00\nrotate=true\n";
        // "0.001 0 0" is the x axis: inside the unit cube it is kept as written (the rotate call
        // normalises it), with the (z, y, -x) reorder giving effective (0, 0, -0.001)
        SkyLayer.Axis tiny = parseValid(g5Base + "axis=0.001 0 0\n", G5_PATH, SkyLayer.Profile.OPTIFINE_G5).axis();
        assertEquals(0.0f, tiny.x(), 1e-9f);
        assertEquals(0.0f, tiny.y(), 1e-9f);
        assertEquals(-0.001f, tiny.z(), 1e-9f);
        // components that parse to denormal floats still name a direction
        SkyLayer.Axis denormal = parseValid(g5Base + "axis=0 0 1e-40\n", G5_PATH, SkyLayer.Profile.OPTIFINE_G5).axis();
        assertEquals(1e-40f, denormal.x());
        // only the exactly-zero vector falls back to the default
        SkyLayer.Axis zero = parseValid(g5Base + "axis=0 0 -0.0\n", G5_PATH, SkyLayer.Profile.OPTIFINE_G5).axis();
        assertEquals(SkyLayer.DEFAULT_AXIS, zero);
    }

    @Test
    void blendProfileSeparationAndAxisReordering() {
        String g5Base = "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\n";

        // MCPatcher accepts color, none, and numeric custom pairs
        SkyLayer mcColor = parseValid("fade=false\nblend=color\n", MC_PATH, SkyLayer.Profile.MCPATCHER);
        assertEquals(SkyLayer.BlendMode.COLOR, mcColor.blend().mode());
        assertFalse(mcColor.blend().mode().isMcpatcherOnly());

        SkyLayer mcCustom = parseValid("fade=false\nblend=770 1\n", MC_PATH, SkyLayer.Profile.MCPATCHER);
        assertEquals(SkyLayer.BlendMode.CUSTOM, mcCustom.blend().mode());
        assertEquals(770, mcCustom.blend().srcFactor());
        assertEquals(1, mcCustom.blend().dstFactor());
        assertTrue(mcCustom.blend().mode().isMcpatcherOnly());
        SkyLayer mcSaturate = parseValid("fade=false\nblend=776 769\n", MC_PATH, SkyLayer.Profile.MCPATCHER);
        assertEquals(776, mcSaturate.blend().srcFactor());
        assertEquals(769, mcSaturate.blend().dstFactor());

        // Unknown or role-invalid blend factors in MCPatcher reject the layer at scan time: the
        // destination side cannot use DST_COLOR, ONE_MINUS_DST_COLOR or SRC_ALPHA_SATURATE.
        for (String badBlend : new String[] {
                "bogus", "777 1", "-1 1", "770 774", "770 775", "770 776", "770 32773"}) {
            SkyLayer.ParseResult bad = SkyLayer.parse(
                    McPatcherProperties.parse("fade=false\nblend=" + badBlend + "\n"),
                    MC_PATH, SkyLayer.Profile.MCPATCHER);
            assertFalse(bad.isValid(), badBlend);
        }

        // In G5, color/none are honoured with no warning (#2746 ruling);
        // custom stays gated.
        SkyLayer.ParseResult g5Color = SkyLayer.parse(McPatcherProperties.parse(g5Base + "blend=color\n"),
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        assertTrue(g5Color.isValid());
        assertEquals(SkyLayer.BlendMode.COLOR, g5Color.layer().blend().mode());
        assertTrue(g5Color.warnings().isEmpty(), g5Color.warnings().toString());
        SkyLayer g5None = parseValid(g5Base + "blend=none\n", G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        assertEquals(SkyLayer.BlendMode.NONE, g5None.blend().mode());
        assertFalse(g5None.blend().mode().isMcpatcherOnly());

        // Numeric forms follow the named mode they duplicate in G5;
        // a non-duplicate custom pair stays gated and is named.
        assertEquals(SkyLayer.BlendMode.ADD, parseValid(g5Base + "blend=770 1\n",
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5).blend().mode());
        assertEquals(SkyLayer.BlendMode.ALPHA, parseValid(g5Base + "blend=770 771\n",
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5).blend().mode());
        assertEquals(SkyLayer.BlendMode.REPLACE, parseValid(g5Base + "blend=1 0\n",
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5).blend().mode());
        SkyLayer.ParseResult g5Custom = SkyLayer.parse(
                McPatcherProperties.parse(g5Base + "blend=772 773\n"),
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        assertTrue(g5Custom.isValid());
        assertEquals(SkyLayer.BlendMode.ADD, g5Custom.layer().blend().mode());
        assertTrue(g5Custom.warnings().stream().anyMatch(w -> w.contains("772 773")),
                g5Custom.warnings().toString());

        // Axis reordering: (x, y, z) -> (z, y, -x)
        SkyLayer axisLayer = parseValid(g5Base + "axis=0.5 0.25 1.0\n", G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        assertEquals(1.0f, axisLayer.axis().x(), 1e-6f);
        assertEquals(0.25f, axisLayer.axis().y(), 1e-6f);
        assertEquals(-0.5f, axisLayer.axis().z(), 1e-6f);
    }

    @Test
    void rotationNonIntegerSpeedCorrectionInG5VsMcpatcher() {
        SkyLayer g5 = parseValid(
                "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\nspeed=1.5\n",
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        SkyLayer mc = parseValid(
                "fade=false\nspeed=1.5\n",
                MC_PATH, SkyLayer.Profile.MCPATCHER);

        // Day 0 noon (worldTime=6000, (6000+18000)/24000 = 1 => f4 = frac(1 * 0.5) = 0.5)
        float g5Day0 = SkyEvaluator.rotationDegrees(g5, frame(6000, 6000.0, 0.25f, 0f, 0f, null, 64));
        // Day 1 noon (worldTime=30000, (30000+18000)/24000 = 2 => f4 = frac(2 * 0.5) = 0.0)
        float g5Day1 = SkyEvaluator.rotationDegrees(g5, frame(6000, 30000.0, 0.25f, 0f, 0f, null, 64));

        assertEquals(360.0f * (0.5f + 0.25f * 1.5f), g5Day0, 1e-3f);
        assertEquals(360.0f * (0.0f + 0.25f * 1.5f), g5Day1, 1e-3f);
        assertEquals(180.0f, Math.abs(g5Day0 - g5Day1), 1e-3f);

        // MCPatcher has no day-continuity offset
        float mcDay0 = SkyEvaluator.rotationDegrees(mc, frame(6000, 6000.0, 0.25f, 0f, 0f, null, 64));
        float mcDay1 = SkyEvaluator.rotationDegrees(mc, frame(6000, 30000.0, 0.25f, 0f, 0f, null, 64));
        assertEquals(mcDay0, mcDay1, 1e-4f);
        assertEquals(0.25f * 360.0f * 1.5f, mcDay0, 1e-4f);
    }

    @Test
    void smoothFloatProgressesWithInjectedClockAndPositionWeightUsesAnd() {
        SkyLayer layer = parseValid(
                "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\nbiomes=Plains Desert\nheights=60-80\ntransition=2.0\n",
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5);

        // Missing entity (cameraY == null) => 0
        assertEquals(0.0f, SkyEvaluator.rawPositionWeight(layer, frame(6000, 6000.0, 0f, 0f, 0f, "Plains", null)));
        // Biome matches, height outside => 0 (AND)
        assertEquals(0.0f, SkyEvaluator.rawPositionWeight(layer, frame(6000, 6000.0, 0f, 0f, 0f, "Plains", 59)));
        // Biome mismatch, height inside => 0 (AND)
        assertEquals(0.0f, SkyEvaluator.rawPositionWeight(layer, frame(6000, 6000.0, 0f, 0f, 0f, "Forest", 70)));
        // Both match (case & whitespace normalized) => 1
        assertEquals(1.0f, SkyEvaluator.rawPositionWeight(layer, frame(6000, 6000.0, 0f, 0f, 0f, "  PLAINS ", 80)));

        SkySmoothState smooth = new SkySmoothState();
        // t = 10.0s: starts outside -> initializes immediately to 0.0
        SkyEvaluator.Evaluation e0 = SkyEvaluator.evaluate(
                layer, frame(6000, 6000.0, 0f, 0f, 0f, "Forest", 70), smooth, 10.0);
        assertFalse(e0.visible());
        assertEquals(0.0f, smooth.currentValue(), 1e-5f);

        // t = 11.0s (dt=1.0s, transition=2.0s): moves halfway toward 1.0 -> 0.5
        SkyEvaluator.Evaluation e1 = SkyEvaluator.evaluate(
                layer, frame(6000, 6000.0, 0f, 0f, 0f, "Plains", 70), smooth, 11.0);
        assertTrue(e1.visible());
        assertEquals(0.5f, e1.brightness(), 1e-4f);

        // t = 13.0s (dt=2.0s >= transition): snaps to 1.0
        SkyEvaluator.Evaluation e2 = SkyEvaluator.evaluate(
                layer, frame(6000, 6000.0, 0f, 0f, 0f, "Plains", 70), smooth, 13.0);
        assertTrue(e2.visible());
        assertEquals(1.0f, e2.brightness(), 1e-4f);
    }

    @Test
    void smoothingDoesNotDependOnTheFrameRate() {
        // transition = 1 s: one 1 s step and sixty 1/60 s steps must land on the same value, at
        // the end and halfway, going up and coming back down.
        for (float target : new float[] {1.0f, 0.0f}) {
            for (double span : new double[] {1.0, 0.5, 0.25}) {
                float start = 1.0f - target;
                SkySmoothState coarse = new SkySmoothState();
                coarse.update(start, 1.0f, 100.0);
                coarse.update(target, 1.0f, 100.0 + span);

                SkySmoothState fine = new SkySmoothState();
                fine.update(start, 1.0f, 100.0);
                int steps = (int) Math.round(span * 60);
                for (int i = 1; i <= steps; i++) {
                    fine.update(target, 1.0f, 100.0 + i / 60.0);
                }
                float expected = start + (target - start) * (float) span;
                assertEquals(expected, coarse.currentValue(), 1e-4f, "one step, span " + span);
                assertEquals(expected, fine.currentValue(), 1e-3f, "sixty-hz steps, span " + span);
            }
        }
        // a longer transition and a partial distance: reaches the target and stops there
        SkySmoothState s = new SkySmoothState();
        s.update(0.25f, 2.0f, 0.0);
        for (int i = 1; i <= 600; i++) {
            s.update(1.0f, 2.0f, i / 60.0);
        }
        assertEquals(1.0f, s.currentValue(), 1e-6f);
    }

    @Test
    void registryIdBiomeSpellingMatchesCameraDisplayName() {
        // OptiDocs lists biomes by id; extreme_hills / minecraft:plains must
        // match the camera biome display names "Extreme Hills" / "Plains".
        SkyLayer layer = parseValid(
                "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\n"
                        + "biomes=extreme_hills minecraft:plains the_nether\n",
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5);

        assertEquals(1.0f, SkyEvaluator.rawPositionWeight(layer, frame(6000, 6000.0, 0f, 0f, 0f, "Extreme Hills", 64)));
        assertEquals(1.0f, SkyEvaluator.rawPositionWeight(layer, frame(6000, 6000.0, 0f, 0f, 0f, "Plains", 64)));
        assertEquals(1.0f, SkyEvaluator.rawPositionWeight(layer, frame(6000, 6000.0, 0f, 0f, 0f, "Hell", 64)));
        assertEquals(0.0f, SkyEvaluator.rawPositionWeight(layer, frame(6000, 6000.0, 0f, 0f, 0f, "Desert", 64)));

        // Legacy spaceless display spelling keeps matching.
        SkyLayer legacy = parseValid(
                "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\nbiomes=ExtremeHills\n",
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        assertEquals(1.0f, SkyEvaluator.rawPositionWeight(legacy, frame(6000, 6000.0, 0f, 0f, 0f, "Extreme Hills", 64)));
    }

    @Test
    void scannerEnforcesGapTerminationAndProfileRules() throws IOException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        String validG5 = "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\n";
        String validMc = "fade=false\n";
        byte[] png = new byte[] {1, 2, 3};

        // G5 world0: sky0 (ignored), sky1, sky2, gap at sky3 -> sky4 NOT loaded
        files.put("assets/minecraft/optifine/sky/world0/sky0.properties", validG5.getBytes(StandardCharsets.UTF_8));
        files.put("assets/minecraft/optifine/sky/world0/sky1.properties", validG5.getBytes(StandardCharsets.UTF_8));
        files.put("assets/minecraft/optifine/sky/world0/sky2.properties", validG5.getBytes(StandardCharsets.UTF_8));
        files.put("assets/minecraft/optifine/sky/world0/sky4.properties", validG5.getBytes(StandardCharsets.UTF_8));
        files.put("assets/minecraft/optifine/sky/world0/sky1.png", png);
        files.put("assets/minecraft/optifine/sky/world0/sky2.png", png);
        // G5 world10: out of -1..9 -> recorded in rejected
        files.put("assets/minecraft/optifine/sky/world10/sky1.properties", validG5.getBytes(StandardCharsets.UTF_8));
        // G5 world-1 (the nether): in range, loads alongside MCPatcher layers below
        files.put("assets/minecraft/optifine/sky/world-1/sky1.properties", validG5.getBytes(StandardCharsets.UTF_8));
        files.put("assets/minecraft/optifine/sky/world-1/sky1.png", png);

        // MCPatcher world-1: sky.properties (absent), sky0, sky1, gap at sky2 -> sky3 NOT loaded
        // plus sun.properties & moon_phases.properties
        files.put("assets/minecraft/mcpatcher/sky/world-1/sky0.properties", validMc.getBytes(StandardCharsets.UTF_8));
        files.put("assets/minecraft/mcpatcher/sky/world-1/sky1.properties", validMc.getBytes(StandardCharsets.UTF_8));
        files.put("assets/minecraft/mcpatcher/sky/world-1/sky3.properties", validMc.getBytes(StandardCharsets.UTF_8));
        files.put("assets/minecraft/mcpatcher/sky/world-1/sky0.png", png);
        files.put("assets/minecraft/mcpatcher/sky/world-1/sky1.png", png);
        files.put("assets/minecraft/mcpatcher/sky/world-1/sun.properties",
                "source=./custom_sun.png\n".getBytes(StandardCharsets.UTF_8));
        files.put("assets/minecraft/mcpatcher/sky/world-1/moon_phases.properties",
                "source=./custom_moon.png\n".getBytes(StandardCharsets.UTF_8));
        files.put("assets/minecraft/mcpatcher/sky/world-1/custom_sun.png", png);
        files.put("assets/minecraft/mcpatcher/sky/world-1/custom_moon.png", png);

        SkyPackScanner.Result result = SkyPackScanner.scan(PackResourceSource.ofMap(files));

        List<SkyLayer> dim0 = result.layersFor(0);
        assertEquals(2, dim0.size());
        assertEquals("assets/minecraft/optifine/sky/world0/sky1.properties", dim0.get(0).propertiesPath());
        assertEquals("assets/minecraft/optifine/sky/world0/sky2.properties", dim0.get(1).propertiesPath());

        assertTrue(result.layersFor(10).isEmpty());
        assertTrue(result.rejected().stream().anyMatch(r -> r.path().contains("world10")));

        List<SkyLayer> dimNether = result.layersFor(-1);
        assertEquals(3, dimNether.size());
        assertEquals("assets/minecraft/mcpatcher/sky/world-1/sky0.properties", dimNether.get(0).propertiesPath());
        assertEquals("assets/minecraft/mcpatcher/sky/world-1/sky1.properties", dimNether.get(1).propertiesPath());
        assertEquals("assets/minecraft/optifine/sky/world-1/sky1.properties", dimNether.get(2).propertiesPath());
        assertTrue(result.rejected().stream().noneMatch(r -> r.path().contains("optifine/sky/world-1")));

        assertNotNull(result.sunByDimension().get(-1));
        assertEquals("assets/minecraft/mcpatcher/sky/world-1/custom_sun.png",
                result.sunByDimension().get(-1).sourceTexture());
        assertNotNull(result.moonByDimension().get(-1));
        assertEquals("assets/minecraft/mcpatcher/sky/world-1/custom_moon.png",
                result.moonByDimension().get(-1).sourceTexture());
        assertNull(result.sunByDimension().get(0));
    }

    @Test
    void scannerRecordsParseWarningsForValidAndRejectedLayers() throws IOException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        String validG5 = "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\n";
        // Valid layer: unknown blend falls back to add in OPTIFINE_G5 with a warning.
        files.put("assets/minecraft/optifine/sky/world0/sky1.properties",
                (validG5 + "blend=bogus\n").getBytes(StandardCharsets.UTF_8));
        files.put("assets/minecraft/optifine/sky/world0/sky1.png", new byte[] {1});
        // Rejected layer: blend warning recorded before the missing-fade-times rejection.
        files.put("assets/minecraft/optifine/sky/world0/sky2.properties",
                "blend=bogus\n".getBytes(StandardCharsets.UTF_8));

        SkyPackScanner.Result result = SkyPackScanner.scan(PackResourceSource.ofMap(files));

        assertEquals(1, result.layersFor(0).size());
        assertEquals(SkyLayer.BlendMode.ADD, result.layersFor(0).get(0).blend().mode());
        assertTrue(result.warnings().stream().anyMatch(w ->
                w.path().equals("assets/minecraft/optifine/sky/world0/sky1.properties")
                        && w.warning().contains("bogus")));
        assertTrue(result.rejected().stream().anyMatch(r ->
                r.path().equals("assets/minecraft/optifine/sky/world0/sky2.properties")));
        assertTrue(result.warnings().stream().anyMatch(w ->
                w.path().equals("assets/minecraft/optifine/sky/world0/sky2.properties")
                        && w.warning().contains("bogus")));
    }

    @Test
    void unknownSkyKeysWarnByNameInsteadOfSilentlyWideningOrNarrowing() {
        String base = "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\n";
        // Typo'd condition keys: the layer still loads, but each unknown key
        // is named in the warnings instead of being silently dropped.
        SkyLayer.ParseResult typo = SkyLayer.parse(
                McPatcherProperties.parse(base + "biome=plains\nweathers=rain\n"),
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        assertTrue(typo.isValid());
        assertEquals(List.of("unknown key 'biome' ignored", "unknown key 'weathers' ignored"),
                typo.warnings());
        // The dropped conditions keep their current (unconstrained /
        // clear-only) effect; only the silence is removed.
        assertTrue(typo.layer().biomes().isEmpty());
        assertEquals(java.util.Set.of(SkyLayer.Weather.CLEAR), typo.layer().weather());

        // A fully-known G5 layer gains no warnings except the known-but-
        // profile-inapplicable key (fade= in G5), which warns by name (#2784).
        SkyLayer.ParseResult known = SkyLayer.parse(
                McPatcherProperties.parse(base
                        + "source=./sky1.png\nblend=add\nrotate=true\nspeed=1\naxis=0 0 1\n"
                        + "startFadeOut=17:00\nweather=clear\nbiomes=plains\nheights=0-255\n"
                        + "days=0-7\ndaysLoop=8\ntransition=1\nfade=false\n"),
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
        assertTrue(known.isValid(), String.valueOf(known.rejectionReason()));
        assertEquals(List.of("key 'fade' is inapplicable under OPTIFINE_G5; ignored"),
                known.warnings());

        // MCPatcher profile: unknown keys warn, and the known-but-inapplicable
        // biomes= warns by name too instead of silently widening (#2784).
        SkyLayer.ParseResult mc = SkyLayer.parse(
                McPatcherProperties.parse("fade=false\nbiomes=plains\nbiome=plains\n"),
                MC_PATH, SkyLayer.Profile.MCPATCHER);
        assertTrue(mc.isValid());
        assertEquals(List.of("key 'biomes' is inapplicable under MCPATCHER; ignored",
                "unknown key 'biome' ignored"), mc.warnings());
    }

    @Test
    void aLayerWhoseSourceTextureIsMissingIsRejectedNotDrawn() throws IOException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        String validG5 = "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\n";
        // sky1: no source=, so the default sky1.png - which is absent. sky2: explicit missing source.
        files.put("assets/minecraft/optifine/sky/world0/sky1.properties", validG5.getBytes(StandardCharsets.UTF_8));
        files.put("assets/minecraft/optifine/sky/world0/sky2.properties",
                (validG5 + "source=./gone.png\n").getBytes(StandardCharsets.UTF_8));
        // sky3 loads: its texture exists. (A gap would stop enumeration before it, so this doubles
        // as proof that rejected layers do not break the sequence.)
        files.put("assets/minecraft/optifine/sky/world0/sky3.properties", validG5.getBytes(StandardCharsets.UTF_8));
        files.put("assets/minecraft/optifine/sky/world0/sky3.png", new byte[] {1});

        SkyPackScanner.Result result = SkyPackScanner.scan(PackResourceSource.ofMap(files));

        assertEquals(1, result.layersFor(0).size());
        assertEquals("assets/minecraft/optifine/sky/world0/sky3.properties",
                result.layersFor(0).get(0).propertiesPath());
        assertTrue(result.rejected().stream().anyMatch(r ->
                r.path().equals("assets/minecraft/optifine/sky/world0/sky1.properties")
                        && r.reason().contains("sky1.png")));
        assertTrue(result.rejected().stream().anyMatch(r ->
                r.path().equals("assets/minecraft/optifine/sky/world0/sky2.properties")
                        && r.reason().contains("gone.png")));
    }

    @Test
    void aCelestialOverrideWhoseTextureIsMissingIsRejected() throws IOException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        // A properties file must exist for the world dir to be discovered.
        files.put("assets/minecraft/mcpatcher/sky/world0/sky1.properties",
                "fade=false\n".getBytes(StandardCharsets.UTF_8));
        files.put("assets/minecraft/mcpatcher/sky/world0/sky1.png", new byte[] {1});
        files.put("assets/minecraft/mcpatcher/sky/world0/sun.properties",
                "source=./missing_sun.png\n".getBytes(StandardCharsets.UTF_8));
        files.put("assets/minecraft/mcpatcher/sky/world0/moon_phases.properties",
                "source=./moon.png\n".getBytes(StandardCharsets.UTF_8));
        files.put("assets/minecraft/mcpatcher/sky/world0/moon.png", new byte[] {1});

        SkyPackScanner.Result result = SkyPackScanner.scan(PackResourceSource.ofMap(files));

        assertTrue(result.sunByDimension().isEmpty());
        assertNotNull(result.moonByDimension().get(0));
        assertTrue(result.rejected().stream().anyMatch(r ->
                r.path().equals("assets/minecraft/mcpatcher/sky/world0/sun.properties")
                        && r.reason().contains("missing_sun.png")));
    }
}
