package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.Lane2CaptureLedger;
import org.soutalab.facet.core.shader.PackSkyWeatherDirectives;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for the Lane 2 windows' sky/weather directive gates (issue #441):
 * each of the pack's display directives disables exactly the captured inputs
 * of its own feature - the sky window's sub-stage parts for sun / moon /
 * stars / the sky disc, the tail window's WEATHER inputs for weather - and
 * the undeclared defaults disable nothing, so a pack that declares none of
 * them draws the vanilla sky and weather unchanged. The window-side
 * consumption (a disabled input is consumed as skipped under
 * {@code DISABLED_BY_DIRECTIVE}, never drawn, never left unconsumed) is
 * pinned by source reading in the house style, beside the behavioural
 * predicate matrix. Structural pin (AGENTS.md): the window/compiler/executor
 * wiring seats below are device- and frame-bound, so their call-site shape
 * is the contract; every gate decision and ledger consumption they drive is
 * executed directly in this class.
 */
class PackSkyWeatherWindowContractTest {

    private static Lane2CaptureLedger.Input sky(Lane2CaptureLedger.SkySubStage subStage) {
        return new Lane2CaptureLedger.Input(1L, Lane2CaptureLedger.InputKind.SKY,
                false, true, 0, 0, 0, 0, true, subStage, false);
    }

    private static Lane2CaptureLedger.Input tail(Lane2CaptureLedger.InputKind kind) {
        return new Lane2CaptureLedger.Input(1L, kind, true, true,
                0, 0, 0, 0, true, Lane2CaptureLedger.SkySubStage.NONE, false);
    }

    private static String read(String repoRelative) throws IOException {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Paths.get("..").resolve(repoRelative));
    }

    private static final PackSkyWeatherDirectives NO_SUN =
            new PackSkyWeatherDirectives(false, true, true, true, true);

    @Test
    void sunDirectiveDisablesOnlyTheSunQuad() {
        assertTrue(PackLane2Windows.skyInputDisabled(NO_SUN,
                sky(Lane2CaptureLedger.SkySubStage.SUN)));
        assertFalse(PackLane2Windows.skyInputDisabled(NO_SUN,
                sky(Lane2CaptureLedger.SkySubStage.MOON)));
        assertFalse(PackLane2Windows.skyInputDisabled(NO_SUN,
                sky(Lane2CaptureLedger.SkySubStage.STARS)));
        assertFalse(PackLane2Windows.skyInputDisabled(NO_SUN,
                sky(Lane2CaptureLedger.SkySubStage.NONE)));
    }

    private static final PackSkyWeatherDirectives NO_MOON =
            new PackSkyWeatherDirectives(true, false, true, true, true);

    @Test
    void moonDirectiveDisablesOnlyTheMoonQuad() {
        assertTrue(PackLane2Windows.skyInputDisabled(NO_MOON,
                sky(Lane2CaptureLedger.SkySubStage.MOON)));
        assertFalse(PackLane2Windows.skyInputDisabled(NO_MOON,
                sky(Lane2CaptureLedger.SkySubStage.SUN)));
        assertFalse(PackLane2Windows.skyInputDisabled(NO_MOON,
                sky(Lane2CaptureLedger.SkySubStage.STARS)));
        assertFalse(PackLane2Windows.skyInputDisabled(NO_MOON,
                sky(Lane2CaptureLedger.SkySubStage.NONE)));
    }

    private static final PackSkyWeatherDirectives NO_STARS =
            new PackSkyWeatherDirectives(true, true, false, true, true);

    @Test
    void starsDirectiveDisablesOnlyTheStarField() {
        assertTrue(PackLane2Windows.skyInputDisabled(NO_STARS,
                sky(Lane2CaptureLedger.SkySubStage.STARS)));
        assertFalse(PackLane2Windows.skyInputDisabled(NO_STARS,
                sky(Lane2CaptureLedger.SkySubStage.SUN)));
        assertFalse(PackLane2Windows.skyInputDisabled(NO_STARS,
                sky(Lane2CaptureLedger.SkySubStage.MOON)));
        assertFalse(PackLane2Windows.skyInputDisabled(NO_STARS,
                sky(Lane2CaptureLedger.SkySubStage.NONE)));
    }

    private static final PackSkyWeatherDirectives NO_SKY_DISC =
            new PackSkyWeatherDirectives(true, true, true, false, true);

    @Test
    void skyDiscDirectiveDisablesTheDiscPartsOnly() {
        // The disc itself: the dome and horizon plane (NONE), the sunset
        // glow fan and the below-horizon void.
        assertTrue(PackLane2Windows.skyInputDisabled(NO_SKY_DISC,
                sky(Lane2CaptureLedger.SkySubStage.NONE)));
        assertTrue(PackLane2Windows.skyInputDisabled(NO_SKY_DISC,
                sky(Lane2CaptureLedger.SkySubStage.SUNSET)));
        assertTrue(PackLane2Windows.skyInputDisabled(NO_SKY_DISC,
                sky(Lane2CaptureLedger.SkySubStage.VOID)));
        // The bodies on the disc keep their own toggles.
        assertFalse(PackLane2Windows.skyInputDisabled(NO_SKY_DISC,
                sky(Lane2CaptureLedger.SkySubStage.SUN)));
        assertFalse(PackLane2Windows.skyInputDisabled(NO_SKY_DISC,
                sky(Lane2CaptureLedger.SkySubStage.MOON)));
        assertFalse(PackLane2Windows.skyInputDisabled(NO_SKY_DISC,
                sky(Lane2CaptureLedger.SkySubStage.STARS)));
    }

    @Test
    void defaultsDisableNoSkyPart() {
        for (Lane2CaptureLedger.SkySubStage subStage
                : Lane2CaptureLedger.SkySubStage.values()) {
            assertFalse(PackLane2Windows.skyInputDisabled(
                    PackSkyWeatherDirectives.DEFAULTS, sky(subStage)),
                    "defaults must keep " + subStage);
        }
    }

    private static final PackSkyWeatherDirectives NO_WEATHER =
            new PackSkyWeatherDirectives(true, true, true, true, false);

    @Test
    void weatherDirectiveDisablesOnlyTheWeatherInputs() {
        assertTrue(PackLane2Windows.tailInputDisabled(NO_WEATHER,
                tail(Lane2CaptureLedger.InputKind.WEATHER)));
        // The rest of the tail is not the weather toggle's seat - the
        // particles least of all (the weather particles have no provenance
        // inside the shared particle draws; see the remainder test below).
        assertFalse(PackLane2Windows.tailInputDisabled(NO_WEATHER,
                tail(Lane2CaptureLedger.InputKind.PARTICLE)));
        assertFalse(PackLane2Windows.tailInputDisabled(NO_WEATHER,
                tail(Lane2CaptureLedger.InputKind.CLOUD)));
        assertFalse(PackLane2Windows.tailInputDisabled(NO_WEATHER,
                tail(Lane2CaptureLedger.InputKind.WATER)));
        assertFalse(PackLane2Windows.tailInputDisabled(NO_WEATHER,
                tail(Lane2CaptureLedger.InputKind.WORLD_BORDER)));
    }

    @Test
    void defaultsDisableNoTailKind() {
        for (Lane2CaptureLedger.InputKind kind : Lane2CaptureLedger.InputKind.values()) {
            assertFalse(PackLane2Windows.tailInputDisabled(
                    PackSkyWeatherDirectives.DEFAULTS, tail(kind)),
                    "defaults must keep " + kind);
        }
    }

    @Test
    void tailWindowConsumesDisabledWeatherUnderTheDirectiveReason() throws IOException {
        String windows = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/"
                + "PackLane2Windows.java");
        String tailWindow = windows.substring(
                windows.indexOf("public void drawMainTranslucentTail"),
                windows.indexOf("public void drawMainHand"));
        assertTrue(tailWindow.contains("tailInputDisabled(skyWeatherDirectives, input)"),
                "the tail window must consult the directive gate");
        assertTrue(tailWindow.contains("consumeSkippedMain"),
                "a disabled weather input must be consumed, not dropped");
        assertTrue(tailWindow.contains("DISABLED_BY_DIRECTIVE"),
                "a disabled weather input is skipped under the directive reason");
    }

    @Test
    void compilerConsumesAllSixSkyWeatherDirectivesIncludingWeatherParticles()
            throws IOException {
        String compiler = read("facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/"
                + "FacetPackCompiler.java");
        for (String getter : new String[]{"shouldRenderSun()", "shouldRenderMoon()",
                "shouldRenderStars()", "shouldRenderSkyDisc()", "shouldRenderWeather()",
                "shouldRenderWeatherParticles()"}) {
            assertTrue(compiler.contains(getter),
                    "the compiler must consume PackDirectives." + getter);
        }
        String mixin = read("forge122/src/main/java/org/soutalab/facet/forge/mixin/features/"
                + "weather/MixinEntityRendererWeatherParticles.java");
        assertTrue(mixin.contains("shouldSuppressWeatherParticles()"),
                "weatherParticles directive must gate addRainParticles via ShaderPackRuntime");
    }

    @Test
    void skyWindowConsumesDisabledInputsUnderTheDirectiveReason() throws IOException {
        String windows = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/"
                + "PackLane2Windows.java");
        String skyWindow = windows.substring(
                windows.indexOf("public void drawMainSky"),
                windows.indexOf("public void drawMainEntities"));
        assertTrue(skyWindow.contains("skyInputDisabled(skyWeatherDirectives, input)"),
                "the sky window must consult the directive gate");
        assertTrue(skyWindow.contains("consumeSkippedMain"),
                "a disabled sky input must be consumed, not dropped");
        assertTrue(skyWindow.contains("DISABLED_BY_DIRECTIVE"),
                "a disabled sky input is skipped under the directive reason");
    }

    @Test
    void executorBindsThePlanDirectivesIntoTheWindows() throws IOException {
        String executor = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/"
                + "PackFrameExecutor.java");
        assertTrue(executor.contains("pack.executionPlan().skyWeatherDirectives()"),
                "the executor must bind the plan's sky/weather directives");
    }

    // Item 6-kei (q-facet-v040-1113): the pack's sunPathRotation must reach
    // the captured celestial quads' replay transform, not only the
    // sun-direction uniforms, or the vanilla sun quad and the pack's glare
    // split into two suns.

    /** Column-major RotY(-90°) * RotX(celestial * 2π): the captured bracket, view = identity. */
    private static float[] capturedBracket(float celestialAngle) {
        double cel = celestialAngle * Math.PI * 2.0;
        float c = (float) Math.cos(cel);
        float s = (float) Math.sin(cel);
        // RotY(-90) rows: [0,0,-1; 0,1,0; 1,0,0]; times RotX(cel) rows
        // [1,0,0; 0,c,-s; 0,s,c] gives rows [0,-s,-c; 0,c,-s; 1,0,0].
        return new float[]{
                0, 0, 1, 0,
                -s, c, 0, 0,
                -c, -s, 0, 0,
                0, 0, 0, 1};
    }

    private static float[] directionOf(float[] m, float x, float y, float z) {
        return new float[]{
                m[0] * x + m[4] * y + m[8] * z,
                m[1] * x + m[5] * y + m[9] * z,
                m[2] * x + m[6] * y + m[10] * z};
    }

    /** The feeder's sunDirectionWorld: RotY(-90°) * RotZ(spr) * RotX(cel * 2π) * (0,1,0). */
    private static float[] expectedSunDirection(float celestialAngle, float sprDegrees) {
        double cel = celestialAngle * Math.PI * 2.0;
        double spr = Math.toRadians(sprDegrees);
        // RotX(cel)*(0,1,0) = (0,c,s); RotZ(spr) -> (-v*c, u*c, s);
        // RotY(-90): (x,y,z) -> (-z, y, x).
        return new float[]{
                (float) -Math.sin(cel),
                (float) (Math.cos(spr) * Math.cos(cel)),
                (float) (-Math.sin(spr) * Math.cos(cel))};
    }

    /** Column-major multiply for the tilt composition checks. */
    private static float[] multiply(float[] a, float[] b) {
        float[] out = new float[16];
        org.soutalab.facet.core.shader.PackMatrixMath.multiply(a, b, out);
        return out;
    }

    @Test
    void celestialQuadCentreLandsOnThePackSunDirection() {
        // q-facet-v040-1136: the tilt is a world-space pre-multiply, so the
        // centre lands on the feeder direction whether the captured model
        // view carries the vanilla bracket or not (the acceptance leg
        // refuted the bracket premise of the right-multiply form: the quad
        // took an east tilt instead of landing on the glare).
        for (float celestial : new float[]{0.0f, 0.1f, 0.25f, 0.5f, 0.75f, 0.93f}) {
            for (float spr : new float[]{-40.0f, 25.0f, 90.0f}) {
                float[] tilt = new float[16];
                PackLane2Windows.celestialTilt(spr, tilt, new float[16], new float[16]);
                float[] composed = multiply(tilt, capturedBracket(celestial));
                float[] sun = directionOf(composed, 0, 1, 0);
                float[] expected = expectedSunDirection(celestial, spr);
                for (int i = 0; i < 3; i++) {
                    assertEquals(expected[i], sun[i], 1e-5f,
                            "sun centre direction at celestial=" + celestial
                                    + " sunPathRotation=" + spr);
                }
                // The moon quad sits opposite the sun in the same bracket.
                float[] moon = directionOf(composed, 0, -1, 0);
                for (int i = 0; i < 3; i++) {
                    assertEquals(-expected[i], moon[i], 1e-5f,
                            "moon centre direction at celestial=" + celestial
                                    + " sunPathRotation=" + spr);
                }
            }
        }
        // Bracket-less capture at noon: the centre presents as the zenith
        // (0,1,0) and the tilt alone must carry it onto the feeder
        // direction - the exact seat the acceptance leg measured.
        float[] tilt = new float[16];
        PackLane2Windows.celestialTilt(-40.0f, tilt, new float[16], new float[16]);
        float[] sun = directionOf(tilt, 0, 1, 0);
        float[] expected = expectedSunDirection(0.0f, -40.0f);
        for (int i = 0; i < 3; i++) {
            assertEquals(expected[i], sun[i], 1e-5f,
                    "bracket-less noon centre must land on the pack sun direction");
        }
    }

    @Test
    void celestialRebaseConjugatesThroughTheFrameViewOnce() {
        // A camera view (RotX(70 degrees), looking up) and its inverse: the
        // rebase is frameView * tilt * inverse(frameView), composed once.
        double rad = Math.toRadians(70.0);
        float c = (float) Math.cos(rad);
        float sn = (float) Math.sin(rad);
        float[] view = new float[]{1, 0, 0, 0, 0, c, sn, 0, 0, -sn, c, 0, 0, 0, 0, 1};
        float[] inverse = new float[]{1, 0, 0, 0, 0, c, -sn, 0, 0, sn, c, 0, 0, 0, 0, 1};
        PackLane2Windows windows = new PackLane2Windows(new Lane2CaptureSession(1L));
        float[] rebase = windows.composeCelestialRebase(view, inverse, -40.0f);
        assertTrue(rebase != null, "the rebase must compose from the frame view pair");
        // Captured noon centre in view space, tilted, back in world space
        // must read the feeder direction.
        float[] capturedCentreView = directionOf(view, 0, 1, 0);
        float[] tiltedView = directionOf(rebase,
                capturedCentreView[0], capturedCentreView[1], capturedCentreView[2]);
        float[] world = directionOf(inverse, tiltedView[0], tiltedView[1], tiltedView[2]);
        float[] expected = expectedSunDirection(0.0f, -40.0f);
        for (int i = 0; i < 3; i++) {
            assertEquals(expected[i], world[i], 1e-5f,
                    "the conjugated tilt must land the centre on the pack sun direction");
        }
        assertSame(rebase, windows.composeCelestialRebase(view, inverse, -40.0f),
                "the composition is once per frame");
        assertEquals(1, windows.celestialRebaseComputations());
    }

    @Test
    void zeroSunPathRotationLeavesTheCapturedTransformUntouched() {
        PackLane2Windows windows = new PackLane2Windows(new Lane2CaptureSession(1L));
        float[] identity = new float[]{1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
        assertTrue(windows.composeCelestialRebase(identity, identity, 0.0f) == null,
                "an undeclared sunPathRotation must not compose a tilt");
        assertEquals(0.0f, PackSkyWeatherDirectives.DEFAULTS.sunPathRotationDegrees(),
                "the undeclared directives carry no sun path rotation");
        PackLane2Windows noView = new PackLane2Windows(new Lane2CaptureSession(1L));
        assertTrue(noView.composeCelestialRebase(null, null, -40.0f) == null,
                "without the frame view the frame settles un-tilted, never guessed");
    }

    @Test
    void onlyBracketInputsTakeTheSunPathRotation() {
        assertTrue(PackLane2Windows.celestialBracketInput(
                sky(Lane2CaptureLedger.SkySubStage.SUN)));
        assertTrue(PackLane2Windows.celestialBracketInput(
                sky(Lane2CaptureLedger.SkySubStage.MOON)));
        assertTrue(PackLane2Windows.celestialBracketInput(
                sky(Lane2CaptureLedger.SkySubStage.STARS)));
        assertFalse(PackLane2Windows.celestialBracketInput(
                sky(Lane2CaptureLedger.SkySubStage.NONE)));
        assertFalse(PackLane2Windows.celestialBracketInput(
                sky(Lane2CaptureLedger.SkySubStage.SUNSET)));
        assertFalse(PackLane2Windows.celestialBracketInput(
                sky(Lane2CaptureLedger.SkySubStage.VOID)));
        assertFalse(PackLane2Windows.celestialBracketInput(
                tail(Lane2CaptureLedger.InputKind.CLOUD)));
    }

    @Test
    void compilerAndExecutorCarrySunPathRotationToTheWindows() throws IOException {
        String compiler = read("facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/"
                + "FacetPackCompiler.java");
        assertTrue(compiler.contains("directives.getSunPathRotation()"),
                "the compiler must carry sunPathRotation into the plan directives");
        String executor = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/"
                + "PackFrameExecutor.java");
        assertTrue(executor.contains("pack.executionPlan().skyWeatherDirectives()"),
                "the executor must bind the plan directives carrying sunPathRotation");
        String windows = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/"
                + "PackLane2Windows.java");
        assertTrue(windows.contains("celestialBracketInput(input)"),
                "the patch must gate the rotation on the celestial bracket inputs");
        assertTrue(windows.contains("skyWeatherDirectives.sunPathRotationDegrees()"),
                "the patch must read the pack's sunPathRotation");
    }

    @Test
    void allDirectivesOffDisableEverySkyPartAndOnlyWeatherInTheTail() {
        PackSkyWeatherDirectives allOff =
                new PackSkyWeatherDirectives(false, false, false, false, false, false, 0.0f);
        for (Lane2CaptureLedger.SkySubStage subStage
                : Lane2CaptureLedger.SkySubStage.values()) {
            assertTrue(PackLane2Windows.skyInputDisabled(allOff, sky(subStage)),
                    "all-off must disable " + subStage);
        }
        for (Lane2CaptureLedger.InputKind kind : Lane2CaptureLedger.InputKind.values()) {
            assertEquals(kind == Lane2CaptureLedger.InputKind.WEATHER,
                    PackLane2Windows.tailInputDisabled(allOff, tail(kind)),
                    "all-off tail gate for " + kind);
        }
    }

    @Test
    void disabledInputsConsumeExactlyOnceUnderTheDirectiveReason() {
        Lane2CaptureLedger ledger = new Lane2CaptureLedger(8);
        long sun = ledger.capture(Lane2CaptureLedger.InputKind.SKY, false, true,
                0, 0, 0, 0, true, Lane2CaptureLedger.SkySubStage.SUN);
        long weather = ledger.capture(Lane2CaptureLedger.InputKind.WEATHER, true, true,
                0, 0, 0, 0, true, Lane2CaptureLedger.SkySubStage.NONE);
        long particle = ledger.capture(Lane2CaptureLedger.InputKind.PARTICLE, true, true,
                0, 0, 0, 0, true, Lane2CaptureLedger.SkySubStage.NONE);
        ledger.seal();
        PackSkyWeatherDirectives noSunNoWeather =
                new PackSkyWeatherDirectives(false, true, true, true, false);
        for (Lane2CaptureLedger.Input input : ledger.inputs()) {
            boolean disabled = input.kind() == Lane2CaptureLedger.InputKind.SKY
                    ? PackLane2Windows.skyInputDisabled(noSunNoWeather, input)
                    : PackLane2Windows.tailInputDisabled(noSunNoWeather, input);
            if (disabled) {
                assertTrue(ledger.consumeSkippedMain(input.id(),
                        Lane2CaptureLedger.SkipReason.DISABLED_BY_DIRECTIVE));
            }
        }
        assertTrue(ledger.consumedMain(sun));
        assertTrue(ledger.consumedMain(weather));
        assertFalse(ledger.consumedMain(particle),
                "the particle input is not the weather toggle's seat");
        Lane2CaptureLedger.Counters counters = ledger.counters();
        assertEquals(2L, counters.skippedMain().getOrDefault(
                Lane2CaptureLedger.SkipReason.DISABLED_BY_DIRECTIVE, 0L));
        assertEquals(1L, counters.unconsumedMain());
        assertFalse(ledger.consumeSkippedMain(sun,
                        Lane2CaptureLedger.SkipReason.DISABLED_BY_DIRECTIVE),
                "a disabled input is consumed exactly once, never twice");
        assertEquals(1L, ledger.counters().duplicateConsume());
    }

    @Test
    void weatherParticlesToggleDoesNotGateTheTailWeatherInputs() {
        // weatherParticles=false suppresses the host particle spawn (the
        // mixin seat pinned below); it must not also kill the captured
        // rain/snow streaks, which answer to the weather toggle alone.
        PackSkyWeatherDirectives noWeatherParticles =
                new PackSkyWeatherDirectives(true, true, true, true, true, false);
        assertFalse(PackLane2Windows.tailInputDisabled(noWeatherParticles,
                tail(Lane2CaptureLedger.InputKind.WEATHER)));
        // The compatibility constructors default the later seats on/zero.
        PackSkyWeatherDirectives fiveArg =
                new PackSkyWeatherDirectives(true, true, true, true, true);
        assertTrue(fiveArg.renderWeatherParticles());
        assertEquals(0.0f, fiveArg.sunPathRotationDegrees());
        PackSkyWeatherDirectives sixArg =
                new PackSkyWeatherDirectives(true, true, true, true, true, false);
        assertFalse(sixArg.renderWeatherParticles());
        assertEquals(0.0f, sixArg.sunPathRotationDegrees());
    }

    @Test
    void celestialBracketGateRequiresTheSkyKind() {
        // A non-sky input carrying a celestial sub-stage value (stale or
        // misclassified) must not take the sun-path rotation.
        Lane2CaptureLedger.Input entitySun = new Lane2CaptureLedger.Input(1L,
                Lane2CaptureLedger.InputKind.ENTITY, false, true, 0, 0, 0, 0, true,
                Lane2CaptureLedger.SkySubStage.SUN, false);
        assertFalse(PackLane2Windows.celestialBracketInput(entitySun));
        Lane2CaptureLedger.Input weatherMoon = new Lane2CaptureLedger.Input(2L,
                Lane2CaptureLedger.InputKind.WEATHER, true, true, 0, 0, 0, 0, true,
                Lane2CaptureLedger.SkySubStage.MOON, false);
        assertFalse(PackLane2Windows.celestialBracketInput(weatherMoon));
    }
}
