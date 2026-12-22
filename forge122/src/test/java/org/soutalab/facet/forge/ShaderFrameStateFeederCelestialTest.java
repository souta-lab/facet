package org.soutalab.facet.forge;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.shader.uniforms.ShaderFrameState;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The celestial and shadow seats of diagnosis T0-4c/4d, pinned on the feeder's pure
 * math: the sun/moon vectors are view-space directions on the Iris phase (celestial 0
 * is the noon zenith, not the +X horizon), tilted by the pack's sun path rotation;
 * the shadow view never degenerates at the zenith; and the shadow frustum the
 * environment builds (projection * view rotation, planes relative to the shadow
 * pose) actually contains the player the pose was displaced from - the pair the old
 * composition (projection * the full, translated model view, still evaluated
 * pose-relative) displaced by the light offset a second time, which at world
 * coordinates far from the origin put the whole frustum in the wrong place.
 */
class ShaderFrameStateFeederCelestialTest {

    private static final float EPS = 1e-4f;

    private static void assertVec(Vector3f actual, float x, float y, float z, float eps) {
        assertEquals(x, actual.x, eps, "x of " + actual);
        assertEquals(y, actual.y, eps, "y of " + actual);
        assertEquals(z, actual.z, eps, "z of " + actual);
    }

    @Test
    void sunDirectionFollowsTheIrisPhase() {
        // Celestial 0 is noon: the sun stands at the zenith. The old feeder formula
        // (cos a, sin a, 0) put it on the +X horizon at noon - a 90 degree phase error.
        assertVec(ShaderFrameStateFeeder.sunDirectionWorld(0.0f, 0.0f), 0f, 1f, 0f, EPS);
        assertVec(ShaderFrameStateFeeder.sunDirectionWorld(0.25f, 0.0f), -1f, 0f, 0f, EPS);
        assertVec(ShaderFrameStateFeeder.sunDirectionWorld(0.5f, 0.0f), 0f, -1f, 0f, EPS);
        assertVec(ShaderFrameStateFeeder.sunDirectionWorld(0.75f, 0.0f), 1f, 0f, 0f, EPS);
    }

    @Test
    void scalarAnglesRunAQuarterCycleAheadOfTheGameAngle() {
        // The pack scalar seat (diagnosis PACK-WAVE4-BSL seat B): at noon -
        // worldTime 6000, where the game's celestial angle is 0 - the supplied
        // angle is 0.25, the value the packs' time derivations (day brightness,
        // shadow fade) read as midday; at midnight - worldTime 18000, game
        // angle 0.5 - it is 0.75. The raw game angle read as midnight at noon.
        assertEquals(0.25f, ShaderFrameStateFeeder.packScalarAngle(0.0f), EPS);
        assertEquals(0.75f, ShaderFrameStateFeeder.packScalarAngle(0.5f), EPS);
        // The cycle wraps into [0, 1): the game's 0.75 reads 0.0, its 0.9 reads 0.15.
        assertEquals(0.0f, ShaderFrameStateFeeder.packScalarAngle(0.75f), EPS);
        assertEquals(0.15f, ShaderFrameStateFeeder.packScalarAngle(0.9f), EPS);
    }

    @Test
    void sunPathRotationTiltsTheNoonSun() {
        float rho = -40.0f;
        double rad = Math.toRadians(rho);
        Vector3f dir = ShaderFrameStateFeeder.sunDirectionWorld(0.0f, rho);
        assertVec(dir, 0f, (float) Math.cos(rad), (float) -Math.sin(rad), EPS);
    }

    @Test
    void noonSunStandsAtTheViewSpaceZenith() {
        ShaderFrameState state = new ShaderFrameState();
        ShaderFrameStateFeeder.fillCelestialAndShadow(state, 0.0f);
        // Identity model view: view space is world space, the sun at the zenith.
        assertVec(state.sunPosition, 0f, 100f, 0f, 1e-3f);
        assertVec(state.moonPosition, 0f, -100f, 0f, 1e-3f);
        assertVec(state.shadowLightPosition, 0f, 100f, 0f, 1e-3f);
        assertVec(state.upPosition, 0f, 100f, 0f, 1e-3f);
    }

    @Test
    void sunPositionsArePhaseTrueInViewSpace() {
        ShaderFrameState state = new ShaderFrameState();
        ShaderFrameStateFeeder.fillCelestialAndShadow(state, 0.25f);
        assertVec(state.sunPosition, -100f, 0f, 0f, 1e-3f);
        ShaderFrameStateFeeder.fillCelestialAndShadow(state, 0.75f);
        assertVec(state.sunPosition, 100f, 0f, 0f, 1e-3f);
    }

    @Test
    void celestialVectorsAreCarriedByTheModelView() {
        ShaderFrameState state = new ShaderFrameState();
        state.gbufferModelView.set(new Matrix4f().rotateZ((float) Math.toRadians(90.0)));
        ShaderFrameStateFeeder.fillCelestialAndShadow(state, 0.0f);
        // The noon zenith (0, 100, 0) under a +90 degree Z rotation reads (-100, 0, 0):
        // the vector lives in view space, not in an unrotated world frame.
        assertVec(state.sunPosition, -100f, 0f, 0f, 1e-3f);

        ShaderFrameState tilted = new ShaderFrameState();
        tilted.gbufferModelView.set(new Matrix4f().rotateX((float) Math.toRadians(90.0)));
        ShaderFrameStateFeeder.fillCelestialAndShadow(tilted, 0.3f);
        assertVec(tilted.upPosition, 0f, 0f, 100f, 1e-3f);
    }

    @Test
    void shadowLightFollowsTheMoonAtNight() {
        ShaderFrameState state = new ShaderFrameState();
        ShaderFrameStateFeeder.fillCelestialAndShadow(state, 0.6f);
        assertTrue(state.moonPosition.y > 0.0f,
                "the moon is up at celestial 0.6, moonPosition=" + state.moonPosition);
        assertVec(state.shadowLightPosition,
                state.moonPosition.x, state.moonPosition.y, state.moonPosition.z, 0.0f);
    }

    @Test
    void shadowMatricesStayFiniteAcrossTheDay() {
        float[] celestials = {0.0f, 0.125f, 0.25f, 0.375f, 0.5f, 0.625f, 0.75f, 0.875f};
        float[] rotations = {0.0f, -40.0f, 30.0f};
        float[] flat = new float[16];
        for (float celestial : celestials) {
            for (float rotation : rotations) {
                ShaderFrameState state = new ShaderFrameState();
                state.sunPathRotation = rotation;
                ShaderFrameStateFeeder.fillCelestialAndShadow(state, celestial);
                state.shadowModelView.get(flat);
                for (float v : flat) {
                    assertTrue(Float.isFinite(v), "shadowModelView not finite at celestial "
                            + celestial + ", rotation " + rotation);
                }
                state.shadowModelViewInverse.get(flat);
                for (float v : flat) {
                    assertTrue(Float.isFinite(v), "shadowModelViewInverse not finite at celestial "
                            + celestial + ", rotation " + rotation);
                }
            }
        }
    }

    @Test
    void shadowFrustumContainsThePlayerUnderThePoseConvention() {
        // Far from the world origin, where the old double displacement was gross.
        ShaderFrameState state = new ShaderFrameState();
        state.cameraPosition.set(1000.0, 64.0, -2000.0);
        state.sunPathRotation = -40.0f;
        ShaderFrameStateFeeder.fillCelestialAndShadow(state, 0.15f);

        Vector3f lightDir = ShaderFrameStateFeeder.shadowLightDirectionWorld(0.15f, -40.0f);
        float distance = state.shadowDistance;
        CameraPose pose = ShaderFrameStateFeeder.shadowCameraPose(
                state.cameraPosition, lightDir, ShaderFrameStateFeeder.SHADOW_CAMERA_DISTANCE);
        FrustumPlanes frustum = environmentShadowFrustum(state, 0.15f, -40.0f);

        // The player, relative to the pose (the culling stage's convention): inside.
        double relX = state.cameraPosition.x - pose.x();
        double relY = state.cameraPosition.y - pose.y();
        double relZ = state.cameraPosition.z - pose.z();
        for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
            assertTrue(frustum.signedDistance(plane, relX, relY, relZ) >= 0.0f,
                    "player outside plane " + plane + " of the shadow frustum");
        }
        // A point behind the shadow camera (past the pose, along the light): outside.
        assertTrue(frustum.signedDistance(FrustumPlanes.NEAR,
                lightDir.x * 10.0, lightDir.y * 10.0, lightDir.z * 10.0) < 0.0f,
                "a point behind the shadow camera reads inside the near plane");
        // A point far to the side of the shadow box: outside some side plane.
        Vector3f side = new Vector3f(lightDir).cross(new Vector3f(0f, 1f, 0f));
        if (side.length() < 0.1f) {
            side = new Vector3f(lightDir).cross(new Vector3f(1f, 0f, 0f));
        }
        side.normalize();
        double sideX = relX + side.x * distance * 3.0;
        double sideY = relY + side.y * distance * 3.0;
        double sideZ = relZ + side.z * distance * 3.0;
        boolean anyOutside = false;
        for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
            anyOutside |= frustum.signedDistance(plane, sideX, sideY, sideZ) < 0.0f;
        }
        assertTrue(anyOutside, "a point three extents to the side reads inside the frustum");
    }

    @Test
    void shadowFrustumDepthFollowsThePackFarPlane() {
        // The far plane is the pack's own directive value on the state (the
        // pre-directive form derived it as twice the shadow distance).
        ShaderFrameState state = new ShaderFrameState();
        state.shadowDistance = 256.0f;
        state.shadowFarPlane = 512.0f;
        ShaderFrameStateFeeder.fillCelestialAndShadow(state, 0.15f);
        Vector3f lightDir = ShaderFrameStateFeeder.shadowLightDirectionWorld(0.15f, 0.0f);
        FrustumPlanes frustum = environmentShadowFrustum(state, 0.15f, 0.0f);

        // Depth 1.9 * 256 along the view axis from the pose: inside the far plane.
        float inside = -1.9f * 256.0f;
        assertTrue(frustum.signedDistance(FrustumPlanes.FAR,
                lightDir.x * inside, lightDir.y * inside, lightDir.z * inside) >= 0.0f,
                "depth 486 of a 256-extent shadow reads beyond the far plane");
        // Depth 2.1 * 256: beyond it.
        float beyond = -2.1f * 256.0f;
        assertFalse(frustum.signedDistance(FrustumPlanes.FAR,
                lightDir.x * beyond, lightDir.y * beyond, lightDir.z * beyond) >= 0.0f,
                "depth 538 of a 256-extent shadow reads inside the far plane");
    }

    @Test
    void shadowAngleFoldsTheNightHalfCycleBack() {
        // The Iris fold (hunt H1-02): shadowAngle is the casting body's angle
        // within its own half cycle, always in [0, 0.5). Day scalars pass
        // through; night scalars - the moon's half - fold back by 0.5, so a
        // pack reading shadowAngle at midnight sees 0.25, not 0.75.
        assertEquals(0.0f, ShaderFrameStateFeeder.packShadowAngle(0.0f), EPS);
        assertEquals(0.25f, ShaderFrameStateFeeder.packShadowAngle(0.25f), EPS);
        assertEquals(0.4999f, ShaderFrameStateFeeder.packShadowAngle(0.4999f), EPS);
        assertEquals(0.0f, ShaderFrameStateFeeder.packShadowAngle(0.5f), EPS);
        assertEquals(0.25f, ShaderFrameStateFeeder.packShadowAngle(0.75f), EPS);
        assertEquals(0.499f, ShaderFrameStateFeeder.packShadowAngle(0.999f), EPS);
    }

    @Test
    void environmentShadowDirectionRunsOnTheRawCelestialAngle() {
        // Hunt H1-01: the environment's shadow pose must derive from the raw
        // game angle, the input fillCelestialAndShadow builds the shadow
        // matrices from. At noon the state carries sunAngle 0.25 (the pack
        // scalar) beside celestialAngle 0.0; the direction built from the
        // scalar - the old seat - pointed at the western horizon (-1, 0, 0)
        // while the matrices looked straight down.
        ShaderFrameState state = new ShaderFrameState();
        state.celestialAngle = 0.0f;
        state.sunAngle = ShaderFrameStateFeeder.packScalarAngle(0.0f);
        assertVec(ShaderFrameStateFeeder.shadowCameraOf(state).lightDirection(),
                0f, 1f, 0f, EPS);

        state.celestialAngle = 0.25f;
        state.sunAngle = ShaderFrameStateFeeder.packScalarAngle(0.25f);
        assertVec(ShaderFrameStateFeeder.shadowCameraOf(state).lightDirection(),
                -1f, 0f, 0f, EPS);

        // By night the casting body is the moon: the direction is the negated
        // sun of the raw angle, not the (risen) sun of the shifted scalar.
        state.celestialAngle = 0.6f;
        state.sunAngle = ShaderFrameStateFeeder.packScalarAngle(0.6f);
        Vector3f expected = ShaderFrameStateFeeder.shadowLightDirectionWorld(0.6f, 0.0f);
        Vector3f actual = ShaderFrameStateFeeder.shadowCameraOf(state).lightDirection();
        assertVec(actual, expected.x, expected.y, expected.z, EPS);
        assertTrue(actual.y > 0.0f, "the moon is up at celestial 0.6: " + actual);
    }

    @Test
    void shadowSnapDeltaRoundsTheViewAxesToTheIntervalGrid() {
        // EXE-07: the texel snap carries the camera into the shadow view frame,
        // rounds x/y to the interval grid and carries the difference back; the
        // depth axis is never snapped.
        org.joml.Matrix3f identity = new org.joml.Matrix3f();
        org.joml.Vector3d delta = ShaderFrameStateFeeder.shadowSnapDeltaWorld(
                identity, new org.joml.Vector3d(10.3, 64.7, -5.2), 2.0f);
        assertEquals(-0.3, delta.x, 1e-9);
        assertEquals(-0.7, delta.y, 1e-9);
        assertEquals(0.0, delta.z, 1e-9);
        // A camera already on the grid does not move.
        org.joml.Vector3d still = ShaderFrameStateFeeder.shadowSnapDeltaWorld(
                identity, new org.joml.Vector3d(10.0, 64.0, -5.2), 2.0f);
        assertEquals(0.0, still.length(), 1e-12);
    }

    @Test
    void shadowSnapDeltaIsZeroWhenTheIntervalDisablesSnapping() {
        org.joml.Matrix3f identity = new org.joml.Matrix3f();
        org.joml.Vector3d camera = new org.joml.Vector3d(10.3, 64.7, -5.2);
        assertEquals(0.0, ShaderFrameStateFeeder.shadowSnapDeltaWorld(
                identity, camera, 0.0f).length(), 0.0);
        assertEquals(0.0, ShaderFrameStateFeeder.shadowSnapDeltaWorld(
                identity, camera, -2.0f).length(), 0.0);
        assertEquals(0.0, ShaderFrameStateFeeder.shadowSnapDeltaWorld(
                identity, camera, Float.NaN).length(), 0.0);
    }

    @Test
    void shadowSnapDeltaStaysWithinHalfIntervalForTinyIntervals() {
        // A tiny positive interval is accepted by the directive layer, but
        // Math.round(v / interval) saturates the long for v ~ 10 and
        // interval ~ 1e-30, so the old form shifted the centre by ~-v
        // (toward the origin) instead of at most half an interval.
        org.joml.Matrix3f identity = new org.joml.Matrix3f();
        org.joml.Vector3d delta = ShaderFrameStateFeeder.shadowSnapDeltaWorld(
                identity, new org.joml.Vector3d(10.3, 64.7, -5.2), 1.0e-30f);
        assertTrue(Math.abs(delta.x) <= 1.0e-30, "snap x within half interval: " + delta.x);
        assertTrue(Math.abs(delta.y) <= 1.0e-30, "snap y within half interval: " + delta.y);
        assertEquals(0.0, delta.z, 0.0);
    }

    @Test
    void shadowProjectionUsesThePacksFovAndPlanes() {
        // EXE-07: a declared shadow fov switches the orthographic box to a
        // perspective frustum of square aspect on the pack's own planes.
        ShaderFrameState state = new ShaderFrameState();
        state.shadowFov = 90.0f;
        state.shadowNearPlane = 1.0f;
        state.shadowFarPlane = 300.0f;
        ShaderFrameStateFeeder.fillCelestialAndShadow(state, 0.15f);
        // 1 / tan(45 degrees) = 1 on both axes of the square frustum.
        assertEquals(1.0f, state.shadowProjection.m00(), 1e-3f);
        assertEquals(state.shadowProjection.m00(), state.shadowProjection.m11(), 1e-6f);
        // The perspective depth row: -(far + near) / (far - near).
        assertEquals(-(301.0f / 299.0f), state.shadowProjection.m22(), 1e-4f);
    }

    @Test
    void shadowProjectionStaysOrthographicWithoutAFov() {
        // EXE-07: without an fov the projection stays the orthographic box,
        // now bounded by the pack's near/far planes instead of the derived far.
        ShaderFrameState state = new ShaderFrameState();
        state.shadowDistance = 160.0f;
        state.shadowNearPlane = 0.05f;
        state.shadowFarPlane = 256.0f;
        ShaderFrameStateFeeder.fillCelestialAndShadow(state, 0.15f);
        assertEquals(1.0f / 160.0f, state.shadowProjection.m00(), 1e-6f);
        assertEquals(1.0f / 160.0f, state.shadowProjection.m11(), 1e-6f);
        assertEquals(-2.0f / (256.0f - 0.05f), state.shadowProjection.m22(), 1e-5f);
    }

    @Test
    void shadowViewRotationLooksDownTheLightDirection() {
        // H1-10: the Iris rotation sequence's third row is the light direction
        // itself - the view looks straight down -lightDir at every hour, by
        // day and by night, under any sun path tilt. (JOML accessors are
        // m<column><row>: the third row reads (m02, m12, m22).)
        float[] celestials = {0.0f, 0.1f, 0.25f, 0.4f, 0.5f, 0.6f, 0.75f, 0.9f};
        float[] rotations = {0.0f, -40.0f, 30.0f};
        for (float celestial : celestials) {
            for (float rotation : rotations) {
                Matrix4f view = ShaderFrameStateFeeder.shadowViewRotation(celestial, rotation);
                Vector3f light = ShaderFrameStateFeeder.shadowLightDirectionWorld(celestial, rotation);
                assertVec(new Vector3f(view.m02(), view.m12(), view.m22()),
                        light.x, light.y, light.z, 1e-5f);
            }
        }
    }

    @Test
    void shadowViewRotationMatchesTheIrisDawnVector() {
        // Iris's own ShadowMatrices test vector (its Tests class, tolerance
        // 5e-4): at the dawn input - folded shadow angle 0.03451777, sun path
        // rotation 0 - the baseline rotation's rows are the ones below. The
        // feeder input whose folded angle equals that input is celestial
        // 0.78451777 (pack scalar 0.03451777, the sun just up).
        Matrix4f view = ShaderFrameStateFeeder.shadowViewRotation(0.78451777f, 0.0f);
        float tol = 5e-4f;
        assertVec(new Vector3f(view.m00(), view.m10(), view.m20()),
                0.2154504f, -0.9765147f, 0.0f, tol);
        assertVec(new Vector3f(view.m01(), view.m11(), view.m21()),
                0.0f, 0.0f, -1.0f, tol);
        assertVec(new Vector3f(view.m02(), view.m12(), view.m22()),
                0.9765147f, 0.2154504f, 0.0f, tol);
    }

    @Test
    void shadowViewRotationIsContinuousThroughTheZenith() {
        // H1-10: stepping the celestial angle finely across noon and across
        // midnight moves every rotation element by a sampling step only. The
        // lookAt form snapped an element by ~2 at the |lightDir.y| >= 0.999 up
        // flip just before noon.
        assertContinuousAcross(0.0f, 0.0f);
        assertContinuousAcross(0.0f, -40.0f);
        assertContinuousAcross(0.5f, 0.0f);
        assertContinuousAcross(0.5f, -40.0f);
    }

    private static void assertContinuousAcross(float centre, float sunPathRotation) {
        float[] flat = new float[16];
        float[] prevFlat = new float[16];
        boolean havePrev = false;
        for (int i = 0; i <= 200; i++) {
            float celestial = centre - 0.01f + 0.02f * i / 200.0f;
            ShaderFrameStateFeeder.shadowViewRotation(celestial, sunPathRotation).get(flat);
            if (havePrev) {
                for (int e = 0; e < 16; e++) {
                    assertTrue(Math.abs(flat[e] - prevFlat[e]) < 0.01f,
                            "rotation element " + e + " snaps near celestial " + celestial
                                    + " at sunPathRotation " + sunPathRotation);
                }
            }
            System.arraycopy(flat, 0, prevFlat, 0, 16);
            havePrev = true;
        }
    }

    @Test
    void shadowViewCarriesTheEyeToTheOrigin() {
        // The composed view is rotation * translation by -eye: the shadow
        // camera position (lightDir * SHADOW_CAMERA_DISTANCE) lands on the
        // origin, and the world origin lands at (0, 0, -SHADOW_CAMERA_DISTANCE)
        // on the view axis regardless of shadowDistance.
        ShaderFrameState state = new ShaderFrameState();
        state.shadowDistance = 256.0f;
        state.shadowIntervalSize = 0.0f;
        state.sunPathRotation = -40.0f;
        ShaderFrameStateFeeder.fillCelestialAndShadow(state, 0.15f);
        Vector3f light = ShaderFrameStateFeeder.shadowLightDirectionWorld(0.15f, -40.0f);
        Vector3f eye = new Vector3f(light).mul(ShaderFrameStateFeeder.SHADOW_CAMERA_DISTANCE);
        assertVec(state.shadowModelView.transformPosition(new Vector3f(eye)), 0f, 0f, 0f, 1e-3f);
        assertVec(state.shadowModelView.transformPosition(new Vector3f()),
                0f, 0f, -ShaderFrameStateFeeder.SHADOW_CAMERA_DISTANCE, 1e-3f);
    }

    @Test
    void shadowViewRetreatMatchesIrisConventionForBslLightShafts() {
        // BSL v10.1.8 (High shadowDistance=256, Ultra shadowDistance=512, default
        // shadowNearPlane=0.05, shadowFarPlane=256) tests IsSampleInShadowmap:
        //   shadowPos.z = (ndc.z * 0.2) * 0.5 + 0.5 < 0.5  (i.e. ndc.z < 0).
        // With Iris's fixed -100 shadow camera retreat, the player and sunward
        // raymarch samples stay inside shadowPos.z < 0.5 and inside the shadow
        // culling frustum, so cave ceilings/walls occlude light shafts instead of
        // falling back to unoccluded sunlight (vec3(1.0)).
        for (float shadowDistance : new float[] {128.0f, 192.0f, 256.0f, 512.0f}) {
            ShaderFrameState state = new ShaderFrameState();
            state.shadowDistance = shadowDistance;
            state.shadowNearPlane = 0.05f;
            state.shadowFarPlane = 256.0f;
            state.shadowIntervalSize = 0.0f;
            state.sunPathRotation = -40.0f;
            state.celestialAngle = 0.15f;
            state.cameraPosition.set(100.0, 40.0, -200.0);
            ShaderFrameStateFeeder.fillCelestialAndShadow(state, 0.15f);

            Vector3f light = ShaderFrameStateFeeder.shadowLightDirectionWorld(0.15f, -40.0f);
            Matrix4f shadowMvp = new Matrix4f(state.shadowProjection).mul(state.shadowModelView);

            // Player origin and sunward cave raymarch samples (0..90 blocks toward sun)
            // must all yield distorted shadowPos.z < 0.5 so IsSampleInShadowmap passes.
            for (float d : new float[] {0.0f, 5.0f, 20.0f, 60.0f, 90.0f}) {
                Vector3f sampleWorld = new Vector3f(light).mul(d);
                Vector3f ndc = shadowMvp.transformPosition(sampleWorld);
                float distortedZ = (ndc.z * 0.2f) * 0.5f + 0.5f;
                assertTrue(distortedZ < 0.5f,
                        "distortedZ=" + distortedZ + " >= 0.5 at shadowDistance=" + shadowDistance
                                + ", d=" + d + " (would fail BSL IsSampleInShadowmap)");
            }

            // The culling frustum around shadowCameraOf(state) must contain the player
            // even at shadowDistance = 256 and 512 (never clipped by farPlane = 256).
            ShaderFrameStateFeeder.ShadowCamera cam = ShaderFrameStateFeeder.shadowCameraOf(state);
            double relX = state.cameraPosition.x - cam.pose().x();
            double relY = state.cameraPosition.y - cam.pose().y();
            double relZ = state.cameraPosition.z - cam.pose().z();
            for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
                assertTrue(cam.frustum().signedDistance(plane, relX, relY, relZ) >= 0.0f,
                        "player outside shadow frustum plane " + plane
                                + " at shadowDistance=" + shadowDistance);
            }
        }
    }

    @Test
    void shadowFrustumPlanesSurviveATinyShadowDistance() {
        // A tiny accepted shadowDistance makes the ortho scale huge (1e25);
        // normalising the extracted planes must not square that scale in
        // float, overflow to Infinity and collapse the side planes to zero
        // planes that cull nothing.
        Matrix4f ortho = new Matrix4f().ortho(-1.0e-25f, 1.0e-25f,
                -1.0e-25f, 1.0e-25f, 0.05f, 256.0f);
        FrustumPlanes frustum = ShaderFrameStateFeeder.frustumFromMatrix(ortho);
        assertEquals(1.0f, frustum.coefficient(FrustumPlanes.LEFT, 0), 1.0e-6f);
        assertEquals(-1.0f, frustum.coefficient(FrustumPlanes.RIGHT, 0), 1.0e-6f);
        assertTrue(frustum.signedDistance(FrustumPlanes.RIGHT, 1.0, 0.0, -100.0) < 0.0f,
                "a point far outside the tiny shadow box reads inside its right plane");
        assertTrue(frustum.signedDistance(FrustumPlanes.TOP, 0.0, 1.0, -100.0) < 0.0f,
                "a point far outside the tiny shadow box reads inside its top plane");
    }

    /** The environment's composition: projection * the view rotation only (T0-4c). */
    private static FrustumPlanes environmentShadowFrustum(ShaderFrameState state, float celestialAngle,
                                                          float sunPathRotation) {
        Matrix4f combined = new Matrix4f(state.shadowProjection)
                .mul(ShaderFrameStateFeeder.shadowViewRotation(celestialAngle, sunPathRotation));
        return ShaderFrameStateFeeder.frustumFromMatrix(combined);
    }

    @Test
    void worldDayDecomposesNegativeWorldTimeByFloor() {
        // The feeder's worldDay beside the pack's worldTime day tick: the
        // pair must reconstruct the total (worldDay * 24000 + day tick ==
        // worldTime) for negative totals too, so the division floors
        // instead of truncating toward zero.
        assertEquals(0, ShaderFrameStateFeeder.worldDayOf(0L));
        assertEquals(0, ShaderFrameStateFeeder.worldDayOf(23999L));
        assertEquals(1, ShaderFrameStateFeeder.worldDayOf(24000L));
        assertEquals(-1, ShaderFrameStateFeeder.worldDayOf(-1L));
        assertEquals(-1, ShaderFrameStateFeeder.worldDayOf(-24000L));
        assertEquals(-2, ShaderFrameStateFeeder.worldDayOf(-24001L));
    }

}
