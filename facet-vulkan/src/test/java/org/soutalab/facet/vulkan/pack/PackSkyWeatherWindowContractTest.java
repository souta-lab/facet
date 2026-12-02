package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.Lane2CaptureLedger;
import org.soutalab.facet.core.shader.PackSkyWeatherDirectives;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertFalse;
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
 * predicate matrix.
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
}
