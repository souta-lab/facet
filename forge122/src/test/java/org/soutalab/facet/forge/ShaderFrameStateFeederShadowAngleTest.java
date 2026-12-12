package org.soutalab.facet.forge;

import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.shader.uniforms.ShaderFrameState;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BH22-1: the environment's shadow camera - the culling volume the executor
 * gathers casters against - is built from the frame's RAW celestial angle,
 * the angle {@code fillCelestialAndShadow} built the shader-side shadow
 * matrices from. The feeder used to hand the builders the state's
 * {@code sunAngle}, which is the pack scalar: a quarter cycle ahead of the
 * raw angle, so the culled volume sat a quarter day-cycle away from the
 * volume the shaders use and the day/night caster flip boundary shifted
 * with it. The pack-side store is untouched by the fix: {@code sunAngle}
 * still carries the pack scalar the packs' time derivations read.
 * <p>
 * Structural-pin label (AGENTS.md, issue #451): the last two tests read the feeder source
 * because {@code fill(...)} itself is game-bound (a live {@code Minecraft}/{@code World});
 * which angle the feed stores and which angle the shadow seat reads is wiring only that
 * seat can show. Every pure seat behind it - the angle conversions, the light direction,
 * the frustum, the pose, the cache - is executed directly above and below.
 */
class ShaderFrameStateFeederShadowAngleTest {

    private static final String FEEDER =
            "forge122/src/main/java/org/soutalab/facet/forge/ShaderFrameStateFeeder.java";

    /** The feed's angle stores for one frame at the given raw celestial angle. */
    private static ShaderFrameState fedState(float celestial, float sunPathRotation) {
        ShaderFrameState state = new ShaderFrameState();
        state.sunPathRotation = sunPathRotation;
        state.celestialAngle = celestial;
        float packAngle = ShaderFrameStateFeeder.packScalarAngle(celestial);
        state.sunAngle = packAngle;
        state.shadowAngle = packAngle;
        state.skyAngle = packAngle;
        ShaderFrameStateFeeder.fillCelestialAndShadow(state, celestial);
        return state;
    }

    private static void assertVec(Vector3f actual, Vector3f expected, float eps, String context) {
        assertEquals(expected.x, actual.x, eps, "x of " + context);
        assertEquals(expected.y, actual.y, eps, "y of " + context);
        assertEquals(expected.z, actual.z, eps, "z of " + context);
    }

    @Test
    void shadowLightDirectionComesFromTheRawCelestialAngle() {
        float[] celestials = {0.0f, 0.15f, 0.24f, 0.26f, 0.5f, 0.6f, 0.9f};
        float[] rotations = {0.0f, -40.0f, 30.0f};
        for (float celestial : celestials) {
            for (float rotation : rotations) {
                ShaderFrameState state = fedState(celestial, rotation);
                Vector3f actual = ShaderFrameStateFeeder.shadowCameraOf(state).lightDirection();
                Vector3f raw = ShaderFrameStateFeeder.shadowLightDirectionWorld(celestial, rotation);
                assertVec(actual, raw, 1e-6f,
                        "light direction at celestial " + celestial + ", rotation " + rotation);
                // The pack scalar's direction is a quarter cycle on: the two
                // bodies' directions are perpendicular, never the same vector.
                Vector3f pack = ShaderFrameStateFeeder.shadowLightDirectionWorld(
                        state.sunAngle, rotation);
                assertTrue(actual.distance(pack) > 0.5f,
                        "environment light direction follows the pack angle at celestial "
                                + celestial + ", rotation " + rotation);
            }
        }
    }

    @Test
    void shadowFrustumComesFromTheRawCelestialAngle() {
        float[] celestials = {0.0f, 0.15f, 0.3f, 0.6f, 0.9f};
        for (float celestial : celestials) {
            ShaderFrameState state = fedState(celestial, -40.0f);
            FrustumPlanes actual = ShaderFrameStateFeeder.shadowCameraOf(state).frustum();
            FrustumPlanes raw = ShaderFrameStateFeeder.frustumFromMatrix(
                    new Matrix4f(state.shadowProjection)
                            .mul(ShaderFrameStateFeeder.shadowViewRotation(celestial, -40.0f)));
            assertEquals(raw, actual, "shadow frustum at celestial " + celestial);
            FrustumPlanes pack = ShaderFrameStateFeeder.frustumFromMatrix(
                    new Matrix4f(state.shadowProjection)
                            .mul(ShaderFrameStateFeeder.shadowViewRotation(state.sunAngle, -40.0f)));
            assertNotEquals(pack, actual,
                    "shadow frustum follows the pack angle at celestial " + celestial);
        }
    }

    @Test
    void shadowPoseFollowsTheCastingBodyAcrossTheDayNightFlip() {
        // Just before sunset (celestial 0.24) the sun still casts; just after
        // (0.26) the moon does. The pose is the camera displaced along the
        // casting body's direction: under the pack angle both reads would
        // have displaced along the body a quarter cycle on instead.
        for (float celestial : new float[] {0.24f, 0.26f}) {
            ShaderFrameState state = fedState(celestial, 0.0f);
            state.cameraPosition.set(100.0, 64.0, -50.0);
            ShaderFrameStateFeeder.ShadowCamera camera = ShaderFrameStateFeeder.shadowCameraOf(state);
            Vector3f light = ShaderFrameStateFeeder.shadowLightDirectionWorld(celestial, 0.0f);
            Vector3d snap = ShaderFrameStateFeeder.shadowSnapDeltaWorld(
                    ShaderFrameStateFeeder.shadowViewRotation(celestial, 0.0f).get3x3(new Matrix3f()),
                    state.cameraPosition, state.shadowIntervalSize);
            CameraPose expected = ShaderFrameStateFeeder.shadowCameraPose(
                    new Vector3d(state.cameraPosition).add(snap), light,
                    ShaderFrameStateFeeder.SHADOW_CAMERA_DISTANCE);
            assertEquals(expected, camera.pose(), "shadow pose at celestial " + celestial);
            Vector3f packLight = ShaderFrameStateFeeder.shadowLightDirectionWorld(state.sunAngle, 0.0f);
            assertTrue(camera.lightDirection().distance(packLight) > 0.5f,
                    "shadow pose follows the pack angle at celestial " + celestial);
        }
    }

    @Test
    void shadowCameraOfCachesUnderItsFullInputKey() {
        // D-1: identical inputs return the cached build (the supply sweeps' second
        // ask in a frame pays no trig and no allocation), and any key change -
        // here the camera position, then the celestial angle - rebuilds a camera
        // equal to a from-scratch build over the same inputs.
        ShaderFrameState state = fedState(0.15f, 0.0f);
        state.cameraPosition.set(100.0, 64.0, -50.0);
        ShaderFrameStateFeeder.ShadowCamera first = ShaderFrameStateFeeder.shadowCameraOf(state);
        assertTrue(first == ShaderFrameStateFeeder.shadowCameraOf(state),
                "same inputs must hit the D-1 cache");

        state.cameraPosition.set(200.0, 64.0, -50.0);
        ShaderFrameStateFeeder.ShadowCamera moved = ShaderFrameStateFeeder.shadowCameraOf(state);
        assertTrue(moved != first, "a camera move must miss the D-1 cache");
        ShaderFrameState fresh = fedState(0.15f, 0.0f);
        fresh.cameraPosition.set(200.0, 64.0, -50.0);
        // A different state instance always misses, so this is a from-scratch build.
        ShaderFrameStateFeeder.ShadowCamera rebuilt = ShaderFrameStateFeeder.shadowCameraOf(fresh);
        assertEquals(rebuilt.pose(), moved.pose());
        assertEquals(rebuilt.frustum(), moved.frustum());
        assertVec(moved.lightDirection(), rebuilt.lightDirection(), 0.0f, "moved light direction");

        state.celestialAngle = 0.6f;
        assertTrue(ShaderFrameStateFeeder.shadowCameraOf(state) != moved,
                "a celestial angle change must miss the D-1 cache");
    }

    @Test
    void shadowPoseLooksAlongTheIncomingRays() {
        Vector3d origin = new Vector3d(1000.25, 64.5, -2000.75);
        float distance = 128.0f;
        for (Vector3f light : new Vector3f[] {
                new Vector3f(0.0f, 1.0f, 0.0f),
                new Vector3f(-2.0f, 3.0f, 4.0f).normalize(),
                new Vector3f(4.0f, 0.0f, -3.0f).normalize()
        }) {
            CameraPose pose = ShaderFrameStateFeeder.shadowCameraPose(origin, light, distance);
            assertEquals(origin.x + light.x * distance, pose.x(), 1e-6);
            assertEquals(origin.y + light.y * distance, pose.y(), 1e-6);
            assertEquals(origin.z + light.z * distance, pose.z(), 1e-6);
            double yaw = Math.toRadians(pose.yawDegrees());
            double pitch = Math.toRadians(pose.pitchDegrees());
            Vector3f forward = new Vector3f(
                    (float) (-Math.sin(yaw) * Math.cos(pitch)),
                    (float) -Math.sin(pitch),
                    (float) (Math.cos(yaw) * Math.cos(pitch)));
            assertVec(forward, new Vector3f(light).negate(), 1e-6f, "shadow pose forward");
        }
    }

    @Test
    void stateDefaultsPairTheRawAngleWithThePackAngle() {
        // No frame fed yet: the raw angle's noon (0) pairs with the pack
        // scalar's noon (0.25), the same pairing the feed maintains.
        ShaderFrameState state = new ShaderFrameState();
        assertEquals(0.0f, state.celestialAngle, 0.0f);
        assertEquals(ShaderFrameStateFeeder.packScalarAngle(state.celestialAngle),
                state.sunAngle, 0.0f);
    }

    @Test
    void theFeedStoresTheRawAngleAndKeepsThePackStore() throws Exception {
        String fill = bodyBetween(source(FEEDER),
                "public static void fill(", "fillCelestialAndShadow(state, celestial);");
        assertTrue(fill.contains("state.celestialAngle = celestial;"),
                "the feed does not carry the raw celestial angle onto the state");
        assertTrue(fill.contains("state.sunAngle = packAngle;"),
                "the feed no longer stores the pack scalar as sunAngle");
        assertTrue(fill.contains("packScalarAngle(celestial)"),
                "the feed no longer derives the pack scalar from the raw angle");
    }

    @Test
    void theShadowCameraSeatReadsTheRawAngleOnly() throws Exception {
        String feeder = source(FEEDER);
        assertFalse(feeder.contains("shadowLightDirectionWorld(state.sunAngle"),
                "a shadow light direction is still built from the pack angle");
        assertFalse(feeder.contains("shadowViewRotation(state.sunAngle"),
                "a shadow view rotation is still built from the pack angle");
        String seat = bodyBetween(feeder,
                "static ShadowCamera shadowCameraOf(", "record ShadowCamera");
        assertTrue(seat.contains("shadowLightDirectionWorld(state.celestialAngle"),
                "the environment's light direction is not built from the raw angle");
        assertTrue(seat.contains("shadowViewRotation(state.celestialAngle"),
                "the environment's view rotation is not built from the raw angle");
    }

    private static String source(String repoRelative) throws Exception {
        return Files.readString(findRepoFile(repoRelative, "../" + repoRelative))
                .replace("\r\n", "\n");
    }

    /** The body of one method: from its declaration marker to the next marker. */
    private static String bodyBetween(String text, String startMarker, String endMarker) {
        int start = text.indexOf(startMarker);
        assertTrue(start >= 0, "marker not found: " + startMarker);
        int end = text.indexOf(endMarker, start + startMarker.length());
        assertTrue(end > start, "end marker not found after: " + startMarker);
        return text.substring(start, end);
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path findRepoFile(String repoRelative, String moduleRelative) {
        for (String candidate : new String[] {repoRelative, moduleRelative, "../" + repoRelative}) {
            Path path = Paths.get(candidate);
            if (Files.exists(path)) {
                return path;
            }
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    // ---- Execution tests (issue #451): the pure angle seats behind the feed ----

    @Test
    void packScalarAngleIsAQuarterCycleAheadAndWraps() {
        assertEquals(0.25f, ShaderFrameStateFeeder.packScalarAngle(0.0f), 0.0f,
                "raw noon is the pack scalar's noon");
        assertEquals(0.5f, ShaderFrameStateFeeder.packScalarAngle(0.25f), 0.0f);
        assertEquals(0.0f, ShaderFrameStateFeeder.packScalarAngle(0.75f), 0.0f,
                "the scalar wraps inside [0, 1)");
        assertEquals(0.15f, ShaderFrameStateFeeder.packScalarAngle(0.9f), 1e-6f);
        for (float celestial = -1.0f; celestial <= 2.0f; celestial += 0.05f) {
            float pack = ShaderFrameStateFeeder.packScalarAngle(celestial);
            assertTrue(pack >= 0.0f && pack < 1.0f,
                    "pack scalar out of [0, 1) at celestial " + celestial);
        }
        // The shadow fold: night scalars fold back onto the casting body's half cycle.
        assertEquals(0.25f, ShaderFrameStateFeeder.packShadowAngle(0.25f), 0.0f);
        assertEquals(0.25f, ShaderFrameStateFeeder.packShadowAngle(0.75f), 0.0f);
        assertEquals(0.0f, ShaderFrameStateFeeder.packShadowAngle(0.5f), 0.0f);
    }

    @Test
    void shadowLightDirectionFlipsToTheMoonAtNight() {
        // Noon: the casting body is overhead. Midnight: the moon is, so the shadow
        // direction is again up - never the sun's below-horizon vector.
        Vector3f noon = ShaderFrameStateFeeder.shadowLightDirectionWorld(0.0f, 0.0f);
        assertEquals(1.0f, noon.y, 1e-6f);
        Vector3f midnight = ShaderFrameStateFeeder.shadowLightDirectionWorld(0.5f, 0.0f);
        assertEquals(1.0f, midnight.y, 1e-6f,
                "at midnight the moon casts from overhead");
        for (float celestial = 0.0f; celestial < 1.0f; celestial += 0.01f) {
            Vector3f light = ShaderFrameStateFeeder.shadowLightDirectionWorld(celestial, -40.0f);
            assertTrue(light.y >= 0.0f,
                    "the casting body is never below the horizon at celestial " + celestial);
            assertEquals(1.0f, light.length(), 1e-5f,
                    "the light direction stays unit at celestial " + celestial);
            Vector3f sun = ShaderFrameStateFeeder.sunDirectionWorld(celestial, -40.0f);
            assertTrue(light.distance(sun) < 1e-6f
                            || light.distance(new Vector3f(sun).negate()) < 1e-6f,
                    "the caster is the sun or its antipode, nothing else, at " + celestial);
        }
    }
}
