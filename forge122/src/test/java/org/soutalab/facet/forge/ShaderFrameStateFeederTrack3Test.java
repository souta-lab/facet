package org.soutalab.facet.forge;

import org.joml.Vector3d;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.shader.uniforms.ShaderFrameState;
import org.soutalab.facet.vulkan.pack.PackFrameEnvironment;
import org.soutalab.facet.vulkan.pack.PackWeatherFeed;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract and equivalence tests for Track 3 optimizations:
 * <ul>
 *   <li>Shadow-camera math cache shared between {@link ShaderFrameStateFeeder#fillCelestialAndShadow}
 *       and {@link ShaderFrameStateFeeder#buildEnvironment};</li>
 *   <li>Reusable {@link ShaderFrameStateFeeder.MutablePackFrameEnvironment};</li>
 *   <li>Pre-setupFog {@code fillFog} suppression after {@code onFogSetupComplete} is observed;</li>
 *   <li>Shadow reuse sweep-skip gate in {@code ShaderPackAccess.shadowSupplyCameraOrNull}.</li>
 * </ul>
 * Structural pin per AGENTS.md: the shadow-reuse sweep-skip gate inside
 * {@code ShaderPackAccess.shadowSupplyCameraOrNull} needs a live render
 * runtime to execute, so that one assertion stays source-form; everything
 * else here executes the feeder seats directly.
 */
class ShaderFrameStateFeederTrack3Test {

    @Test
    void cachedShadowMathHitsAfterFillCelestialAndInvalidatesOnInputChange() {
        ShaderFrameState state = new ShaderFrameState();
        state.celestialAngle = 0.15f;
        state.sunPathRotation = -40.0f;
        state.shadowDistance = 192.0f;
        state.shadowIntervalSize = 2.0f;
        state.cameraPosition.set(123.45, 70.25, -456.75);

        ShaderFrameStateFeeder.fillCelestialAndShadow(state, state.celestialAngle);
        assertTrue(ShaderFrameStateFeeder.ensureCachedShadowMath(state),
                "cache must hit immediately after fillCelestialAndShadow with identical inputs");

        // Changing celestialAngle must invalidate and recompute
        state.celestialAngle = 0.20f;
        assertFalse(ShaderFrameStateFeeder.ensureCachedShadowMath(state),
                "cache must miss when celestialAngle changes");
        assertTrue(ShaderFrameStateFeeder.ensureCachedShadowMath(state),
                "cache must hit on second call after recompute");

        // Changing cameraPosition must invalidate
        state.cameraPosition.x += 1.0;
        assertFalse(ShaderFrameStateFeeder.ensureCachedShadowMath(state),
                "cache must miss when cameraPosition changes");

        // Changing shadowIntervalSize must invalidate
        state.shadowIntervalSize = 4.0f;
        assertFalse(ShaderFrameStateFeeder.ensureCachedShadowMath(state),
                "cache must miss when shadowIntervalSize changes");
    }

    @Test
    void mutablePackFrameEnvironmentReusesInstanceAndUpdatesAllFields() {
        ShaderFrameStateFeeder.MutablePackFrameEnvironment env =
                new ShaderFrameStateFeeder.MutablePackFrameEnvironment();
        CameraPose cam1 = new CameraPose(1.0, 2.0, 3.0, 10.0f, 20.0f);
        CameraPose shadow1 = new CameraPose(4.0, 5.0, 6.0, 30.0f, 40.0f);
        FrustumPlanes frustum1 = FrustumPlanes.of(new float[FrustumPlanes.FLOAT_COUNT]);
        PackWeatherFeed.WeatherState weather1 = new PackWeatherFeed.WeatherState(
                0f, 0f, 0f, 0.1f, 0f, 0f, 0f, 0f, 0L, 0L, 0f, 0f, 0.1f);
        PackFrameEnvironment.ResolvedTexture atlas1 = new PackFrameEnvironment.ResolvedTexture(11L, 12L);
        PackFrameEnvironment.ResolvedTexture lm1 = new PackFrameEnvironment.ResolvedTexture(21L, 22L);

        PackFrameEnvironment ret1 = env.update(cam1, frustum1, shadow1, frustum1, 160.0f, null,
                weather1, PackFrameEnvironment.Lane2Windows.NONE, atlas1, lm1, null, null);
        assertSame(env, ret1);
        assertSame(cam1, env.mainCamera());
        assertSame(shadow1, env.shadowCamera());
        assertEquals(160.0f, env.shadowDistance());
        assertEquals(atlas1, env.texture("tex").orElseThrow());
        assertEquals(lm1, env.texture("lightmap").orElseThrow());
        assertTrue(env.texture("normals").isEmpty());

        CameraPose cam2 = new CameraPose(9.0, 8.0, 7.0, 50.0f, 60.0f);
        PackFrameEnvironment.ResolvedTexture normals2 = new PackFrameEnvironment.ResolvedTexture(31L, 32L);
        PackFrameEnvironment ret2 = env.update(cam2, frustum1, shadow1, frustum1, 256.0f, null,
                weather1, PackFrameEnvironment.Lane2Windows.NONE, atlas1, lm1, normals2, null);
        assertSame(env, ret2);
        assertSame(cam2, env.mainCamera());
        assertEquals(256.0f, env.shadowDistance());
        assertEquals(normals2, env.texture("normals").orElseThrow());
    }

    @Test
    void fogSetupObservedToggleGatesPreSetupFogReadback() {
        ShaderFrameStateFeeder.resetFogSetupObservedForTest();
        try {
            assertFalse(ShaderFrameStateFeeder.isFogSetupObservedForTest());
            ShaderFrameStateFeeder.noteFogSetupObserved();
            assertTrue(ShaderFrameStateFeeder.isFogSetupObservedForTest());
        } finally {
            ShaderFrameStateFeeder.resetFogSetupObservedForTest();
        }
    }

    @Test
    void everyShadowMathInputInvalidatesTheCache() {
        ShaderFrameState state = new ShaderFrameState();
        state.celestialAngle = 0.15f;
        state.sunPathRotation = -40.0f;
        state.shadowDistance = 192.0f;
        state.shadowIntervalSize = 2.0f;
        state.cameraPosition.set(10.0, 64.0, -20.0);
        ShaderFrameStateFeeder.fillCelestialAndShadow(state, state.celestialAngle);
        assertTrue(ShaderFrameStateFeeder.ensureCachedShadowMath(state));

        state.sunPathRotation = -39.0f;
        assertFalse(ShaderFrameStateFeeder.ensureCachedShadowMath(state),
                "sunPathRotation change must miss");
        assertTrue(ShaderFrameStateFeeder.ensureCachedShadowMath(state));

        state.cameraPosition.y += 0.5;
        assertFalse(ShaderFrameStateFeeder.ensureCachedShadowMath(state),
                "camera Y change must miss");
        state.cameraPosition.z -= 0.5;
        assertFalse(ShaderFrameStateFeeder.ensureCachedShadowMath(state),
                "camera Z change must miss");
        assertTrue(ShaderFrameStateFeeder.ensureCachedShadowMath(state));

        // A different state object with identical values is still a miss:
        // the cache is keyed on the state instance as well as its inputs.
        ShaderFrameState other = new ShaderFrameState();
        other.celestialAngle = state.celestialAngle;
        other.sunPathRotation = state.sunPathRotation;
        other.shadowIntervalSize = state.shadowIntervalSize;
        other.cameraPosition.set(state.cameraPosition);
        assertFalse(ShaderFrameStateFeeder.ensureCachedShadowMath(other),
                "a different state instance must miss");
        assertTrue(ShaderFrameStateFeeder.ensureCachedShadowMath(other));
    }

    @Test
    void mutableEnvironmentClearsStaleTexturesAndAnswersUnknownNamesEmpty() {
        ShaderFrameStateFeeder.MutablePackFrameEnvironment env =
                new ShaderFrameStateFeeder.MutablePackFrameEnvironment();
        CameraPose cam = new CameraPose(1.0, 2.0, 3.0, 0.0f, 0.0f);
        FrustumPlanes frustum = FrustumPlanes.of(new float[FrustumPlanes.FLOAT_COUNT]);
        PackWeatherFeed.WeatherState weather = new PackWeatherFeed.WeatherState(
                0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0L, 0L, 0f, 0f, 0f);
        PackFrameEnvironment.ResolvedTexture specular =
                new PackFrameEnvironment.ResolvedTexture(41L, 42L);
        env.update(cam, frustum, cam, frustum, 128.0f, null, weather,
                PackFrameEnvironment.Lane2Windows.NONE, null, null, null, specular);
        assertEquals(specular, env.texture("specular").orElseThrow());
        assertTrue(env.texture("no-such-texture").isEmpty());
        assertSame(weather, env.weather());
        assertSame(PackFrameEnvironment.Lane2Windows.NONE, env.lane2());
        assertEquals(null, env.swapchainTargets());

        // The next frame's update must not leak the previous frame's textures.
        env.update(cam, frustum, cam, frustum, 64.0f, null, weather,
                PackFrameEnvironment.Lane2Windows.NONE, null, null, null, null);
        assertTrue(env.texture("specular").isEmpty(),
                "a null specular seat clears the previous frame's texture");
        assertEquals(64.0f, env.shadowDistance());
    }

    @Test
    void fogSetupObservedIsIdempotentAndResettable() {
        ShaderFrameStateFeeder.resetFogSetupObservedForTest();
        try {
            ShaderFrameStateFeeder.noteFogSetupObserved();
            ShaderFrameStateFeeder.noteFogSetupObserved();
            assertTrue(ShaderFrameStateFeeder.isFogSetupObservedForTest());
            ShaderFrameStateFeeder.resetFogSetupObservedForTest();
            assertFalse(ShaderFrameStateFeeder.isFogSetupObservedForTest());
        } finally {
            ShaderFrameStateFeeder.resetFogSetupObservedForTest();
        }
    }

    @Test
    void shadowSupplyGateSkipsSweepWhenShadowWillBeReused() throws Exception {
        String access = readRepoFile(
                "forge122/src/main/java/org/soutalab/facet/forge/ui/ShaderPackAccess.java");
        int gate = access.indexOf("private static ShadowFrustumCamera shadowSupplyCameraOrNull(boolean entitiesOnly)");
        assertTrue(gate >= 0, "shadowSupplyCameraOrNull(boolean) not found");
        int reuseCheck = access.indexOf("rt.willReuseShadowThisFrame()", gate);
        int cameraBuild = access.indexOf("ShadowFrustumCamera.of(", gate);
        assertTrue(reuseCheck > gate && cameraBuild > reuseCheck,
                "shadowSupplyCameraOrNull must short-circuit on rt.willReuseShadowThisFrame() before building the camera");
    }

    private static String readRepoFile(String relative) throws Exception {
        for (String candidate : new String[] {relative, "../" + relative}) {
            Path p = Paths.get(candidate);
            if (Files.exists(p)) {
                return Files.readString(p).replace("\r\n", "\n");
            }
        }
        throw new IllegalStateException("Cannot locate " + relative);
    }
}
