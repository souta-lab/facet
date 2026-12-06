/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.FacetDebugFlags;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.frame.BlockEntitySink;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.frame.VulkanCommandStream;
import org.soutalab.facet.core.shader.Lane2CaptureLedger;
import org.soutalab.facet.core.shader.PackExecutionPlan;
import org.soutalab.facet.core.shader.PackTerrainDriver;
import org.soutalab.facet.core.shader.PackVertexRepack;
import org.soutalab.facet.core.shader.TerrainPassKind;
import org.soutalab.facet.core.shader.TerrainStageProgram;
import org.soutalab.facet.shader.uniforms.ShaderFrameState;
import org.soutalab.facet.vulkan.pack.ShadowMapReuseController.Action;
import org.soutalab.facet.vulkan.pack.ShadowMapReuseController.Decision;
import org.soutalab.facet.vulkan.pack.ShadowMapReuseController.InvalidationReason;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for S-4 shadow map reuse ({@link ShadowMapReuseController}):
 * sun angle quantization (<= 0.05 deg), camera move threshold (0.25 blocks),
 * fly-mode maxReuseFrames=2 cadence, complete invalidation condition enumeration,
 * A/B property switch (-Dfacet.vulkan.shadowCache=off), and presentation-identity
 * shadow matrix rebasing.
 */
final class ShadowMapReuseControllerTest {

    private static final class StubTerrainDriver implements PackTerrainDriver {
        long generation = 1L;
        boolean nearChange = false;

        @Override
        public void prepareMainView(CameraPose cam, FrustumPlanes frustum, long frameId) {
        }

        @Override
        public void prepareShadowView(CameraPose shadowCam, FrustumPlanes shadowFrustum,
                                      float shadowDistance, long frameId) {
        }

        @Override
        public void recordTerrainPass(VulkanCommandStream cmd, TerrainPassKind kind,
                                      TerrainStageProgram program, ActiveRenderTargets targets) {
        }

        @Override
        public void recordTerrainDrawsInScope(VulkanCommandStream cmd, TerrainPassKind kind,
                                              TerrainStageProgram program) {
        }

        @Override
        public void gatherShadowBlockEntities(FrustumPlanes shadowFrustum, BlockEntitySink sink) {
        }

        @Override
        public long terrainResidencyGeneration() {
            return generation;
        }

        @Override
        public boolean hasTerrainChangeWithin(long sinceGeneration,
                                              double camX, double camY, double camZ,
                                              double radiusBlocks) {
            return generation != sinceGeneration && nearChange;
        }

        @Override
        public String diagnosticsSummary() {
            return "stub";
        }
    }

    private static ShaderFrameState baseState() {
        ShaderFrameState s = new ShaderFrameState();
        s.dimensionId = 0;
        s.worldDay = 1;
        s.worldTime = 6000L;
        s.celestialAngle = 0.0f; // noon
        s.sunPathRotation = -40.0f;
        s.rainStrength = 0.0f;
        s.thunderStrength = 0.0f;
        s.shadowDistance = 256.0f;
        s.shadowIntervalSize = 2.0f;
        s.shadowNearPlane = 0.05f;
        s.shadowFarPlane = 256.0f;
        s.shadowFov = null;
        s.isFlying = false;
        s.cameraPosition.set(100.0, 72.0, -50.0);
        s.shadowModelView.identity()
                .rotateX((float) Math.toRadians(55.0))
                .rotateY((float) Math.toRadians(-35.0))
                .translate(0.0f, 0.0f, -100.0f);
        s.shadowModelViewInverse.set(s.shadowModelView).invert();
        s.shadowProjection.identity().ortho(-256.0f, 256.0f, -256.0f, 256.0f, 0.05f, 256.0f);
        s.shadowProjectionInverse.set(s.shadowProjection).invert();
        return s;
    }

    private static ShadowMapReuseController primedController(ShaderFrameState state,
                                                             StubTerrainDriver driver) {
        ShadowMapReuseController controller = new ShadowMapReuseController(true);
        Decision cold = controller.evaluate(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, true);
        assertFalse(cold.reuse());
        assertEquals(InvalidationReason.COLD_CACHE, cold.reason());
        controller.recordShadowRendered(state, "BSL_v10.1.8.zip", "overworld", 1L, driver.generation);
        return controller;
    }

    @Test
    void staticSceneReusesWithinThresholdsAndRespectsMaxReuseCap() {
        ShaderFrameState state = baseState();
        StubTerrainDriver driver = new StubTerrainDriver();
        ShadowMapReuseController c = primedController(state, driver);

        // Frames 1..15: slight sun advance (0.04 deg) and camera nudge (0.20 blocks) -> HIT
        state.worldTime += 2L;
        state.celestialAngle += (float) (0.04 / 360.0);
        state.cameraPosition.add(0.20, 0.0, 0.0);
        for (int f = 1; f < ShadowMapReuseController.MAX_REUSE_FRAMES_STATIC; f++) {
            Decision hit = c.evaluate(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, true);
            assertTrue(hit.reuse(), "expected reuse on static frame " + f);
            assertEquals(InvalidationReason.NONE, hit.reason());
        }

        // Frame MAX_REUSE_FRAMES_STATIC (16): reaches cap -> forced redraw
        Decision cap = c.evaluate(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, true);
        assertFalse(cap.reuse());
        assertEquals(InvalidationReason.REUSE_CAP_REACHED, cap.reason());
        assertEquals(ShadowMapReuseController.MAX_REUSE_FRAMES_STATIC - 1L, c.reuseHits());
        assertEquals(2L, c.reuseMisses());
    }

    @Test
    void sunAngleQuantizationAndTimeOfDayInvalidation() {
        StubTerrainDriver driver = new StubTerrainDriver();

        // > 0.05 deg invalidates
        ShaderFrameState s1 = baseState();
        ShadowMapReuseController c1 = primedController(s1, driver);
        s1.worldTime += 3L;
        s1.celestialAngle += (float) (0.055 / 360.0);
        Decision d1 = c1.evaluate(s1, "BSL_v10.1.8.zip", "overworld", 1L, driver, true);
        assertFalse(d1.reuse());
        assertEquals(InvalidationReason.TIME_OF_DAY, d1.reason());

        // /time set jump (large delta) invalidates even if celestialAngle were identical
        ShaderFrameState s2 = baseState();
        ShadowMapReuseController c2 = primedController(s2, driver);
        s2.worldTime += 100L;
        Decision d2 = c2.evaluate(s2, "BSL_v10.1.8.zip", "overworld", 1L, driver, true);
        assertFalse(d2.reuse());
        assertEquals(InvalidationReason.TIME_OF_DAY, d2.reason());

        // worldDay change invalidates
        ShaderFrameState s3 = baseState();
        ShadowMapReuseController c3 = primedController(s3, driver);
        s3.worldDay += 1;
        Decision d3 = c3.evaluate(s3, "BSL_v10.1.8.zip", "overworld", 1L, driver, true);
        assertFalse(d3.reuse());
        assertEquals(InvalidationReason.TIME_OF_DAY, d3.reason());

        // Day/night caster flip across horizon invalidates
        ShaderFrameState s4 = baseState();
        s4.celestialAngle = 0.24999f;
        ShadowMapReuseController c4 = primedController(s4, driver);
        s4.celestialAngle = 0.25001f;
        Decision d4 = c4.evaluate(s4, "BSL_v10.1.8.zip", "overworld", 1L, driver, true);
        assertFalse(d4.reuse());
        assertEquals(InvalidationReason.TIME_OF_DAY, d4.reason());
    }

    @Test
    void cameraMoveThresholdNonFlyAndFlyModeMaxReuseFrames2() {
        StubTerrainDriver driver = new StubTerrainDriver();

        // Non-fly: 0.26 blocks exceeds 0.25-block threshold -> CAMERA_MOVED
        ShaderFrameState walk = baseState();
        walk.isFlying = false;
        ShadowMapReuseController cWalk = primedController(walk, driver);
        walk.cameraPosition.add(0.26, 0.0, 0.0);
        Decision dWalk = cWalk.evaluate(walk, "BSL_v10.1.8.zip", "overworld", 1L, driver, true);
        assertFalse(dWalk.reuse());
        assertEquals(InvalidationReason.CAMERA_MOVED, dWalk.reason());

        // Fly: 0.33 blocks/frame (20 blocks/s @ 60fps) -> HIT on frames 1..3 (<= 1.5 blocks),
        // REUSE_CAP_REACHED on frame 4 (MAX_REUSE_FRAMES_FLY = 4)
        ShaderFrameState fly = baseState();
        fly.isFlying = true;
        ShadowMapReuseController cFly = primedController(fly, driver);
        for (int f = 1; f < ShadowMapReuseController.MAX_REUSE_FRAMES_FLY; f++) {
            fly.cameraPosition.add(0.33, 0.0, 0.0);
            Decision hit = cFly.evaluate(fly, "BSL_v10.1.8.zip", "overworld", 1L, driver, true);
            assertTrue(hit.reuse(), "expected fly reuse on frame " + f);
        }
        fly.cameraPosition.add(0.33, 0.0, 0.0);
        Decision fCap = cFly.evaluate(fly, "BSL_v10.1.8.zip", "overworld", 1L, driver, true);
        assertFalse(fCap.reuse());
        assertEquals(InvalidationReason.REUSE_CAP_REACHED, fCap.reason());

        // Fly physical move budget (> 1.5 blocks within cap) -> CAMERA_MOVED
        cFly.recordShadowRendered(fly, "BSL_v10.1.8.zip", "overworld", 1L, driver.generation);
        fly.cameraPosition.add(1.0, 0.0, 0.0);
        assertTrue(cFly.evaluate(fly, "BSL_v10.1.8.zip", "overworld", 1L, driver, true).reuse());
        fly.cameraPosition.add(0.6, 0.0, 0.0); // cumulative 1.6 > 1.5
        Decision budget = cFly.evaluate(fly, "BSL_v10.1.8.zip", "overworld", 1L, driver, true);
        assertFalse(budget.reuse());
        assertEquals(InvalidationReason.CAMERA_MOVED, budget.reason());

        // Fly teleport (> 4.0 blocks) -> immediate CAMERA_MOVED
        cFly.recordShadowRendered(fly, "BSL_v10.1.8.zip", "overworld", 1L, driver.generation);
        fly.cameraPosition.add(5.0, 0.0, 0.0);
        Decision tp = cFly.evaluate(fly, "BSL_v10.1.8.zip", "overworld", 1L, driver, true);
        assertFalse(tp.reuse());
        assertEquals(InvalidationReason.CAMERA_MOVED, tp.reason());
    }

    @Test
    void blockChangeInvalidationNonFlyVsFlyNearAndFar() {
        // Non-fly: any residency generation bump invalidates immediately
        ShaderFrameState walk = baseState();
        StubTerrainDriver driver = new StubTerrainDriver();
        ShadowMapReuseController cWalk = primedController(walk, driver);
        driver.generation++;
        driver.nearChange = false;
        Decision dWalk = cWalk.evaluate(walk, "BSL_v10.1.8.zip", "overworld", 1L, driver, true);
        assertFalse(dWalk.reuse());
        assertEquals(InvalidationReason.BLOCK_CHANGE, dWalk.reason());

        // Fly: distant horizon chunk arrival (> 64m) does not invalidate frame 1
        ShaderFrameState fly = baseState();
        fly.isFlying = true;
        ShadowMapReuseController cFly = primedController(fly, driver);
        driver.generation++;
        driver.nearChange = false;
        Decision dFar = cFly.evaluate(fly, "BSL_v10.1.8.zip", "overworld", 1L, driver, true);
        assertTrue(dFar.reuse());

        // Fly: near block edit (<= 64m) invalidates immediately
        cFly.recordShadowRendered(fly, "BSL_v10.1.8.zip", "overworld", 1L, driver.generation);
        driver.generation++;
        driver.nearChange = true;
        Decision dNear = cFly.evaluate(fly, "BSL_v10.1.8.zip", "overworld", 1L, driver, true);
        assertFalse(dNear.reuse());
        assertEquals(InvalidationReason.BLOCK_CHANGE, dNear.reason());
    }

    @Test
    void weatherDimensionPackSwitchResizeAndCompatibilityInvalidations() {
        StubTerrainDriver driver = new StubTerrainDriver();

        // Weather: rainStrength
        ShaderFrameState sRain = baseState();
        ShadowMapReuseController cRain = primedController(sRain, driver);
        sRain.rainStrength = 0.05f;
        assertEquals(InvalidationReason.WEATHER_CHANGE,
                cRain.evaluate(sRain, "BSL_v10.1.8.zip", "overworld", 1L, driver, true).reason());

        // Weather: lightning bolt
        ShaderFrameState sBolt = baseState();
        ShadowMapReuseController cBolt = primedController(sBolt, driver);
        sBolt.lightningBoltPosition.set(10.0f, 0.0f, 10.0f, 1.0f);
        assertEquals(InvalidationReason.WEATHER_CHANGE,
                cBolt.evaluate(sBolt, "BSL_v10.1.8.zip", "overworld", 1L, driver, true).reason());

        // Dimension id change (even when shaderpack folder name stays "overworld")
        ShaderFrameState sDim = baseState();
        ShadowMapReuseController cDim = primedController(sDim, driver);
        sDim.dimensionId = -1;
        assertEquals(InvalidationReason.DIMENSION_CHANGE,
                cDim.evaluate(sDim, "BSL_v10.1.8.zip", "overworld", 1L, driver, true).reason());

        // Pack switch
        ShaderFrameState sPack = baseState();
        ShadowMapReuseController cPack = primedController(sPack, driver);
        assertEquals(InvalidationReason.PACK_SWITCH,
                cPack.evaluate(sPack, "ComplementaryReimagined.zip", "overworld", 1L, driver, true).reason());

        // Attachment resize
        ShaderFrameState sResize = baseState();
        ShadowMapReuseController cResize = primedController(sResize, driver);
        assertEquals(InvalidationReason.ATTACHMENT_RESIZE,
                cResize.evaluate(sResize, "BSL_v10.1.8.zip", "overworld", 2L, driver, true).reason());

        // Shadow params change
        ShaderFrameState sParam = baseState();
        ShadowMapReuseController cParam = primedController(sParam, driver);
        sParam.shadowDistance = 192.0f;
        assertEquals(InvalidationReason.SHADOW_PARAMS_CHANGE,
                cParam.evaluate(sParam, "BSL_v10.1.8.zip", "overworld", 1L, driver, true).reason());

        // Pack incompatible (controller built with packCompatible = false)
        ShadowMapReuseController cIncompat = new ShadowMapReuseController(false);
        assertEquals(InvalidationReason.PACK_INCOMPATIBLE,
                cIncompat.evaluate(baseState(), "MCBL.zip", "overworld", 1L, driver, true).reason());

        // Perspective shadowFov != null -> PACK_INCOMPATIBLE
        ShaderFrameState sFov = baseState();
        sFov.shadowFov = 90.0f;
        assertEquals(InvalidationReason.PACK_INCOMPATIBLE,
                new ShadowMapReuseController(true)
                        .evaluate(sFov, "FovPack.zip", "overworld", 1L, driver, true).reason());
    }

    private static PackExecutionPlan planOf(PackExecutionPlan.OrderedPass... passes) {
        return new PackExecutionPlan(
                List.of(),
                new PackExecutionPlan.PackUniformLayout(List.of(), 0),
                List.of(passes));
    }

    private static PackExecutionPlan.OrderedPass.ShadowPass shadowStage() {
        return new PackExecutionPlan.OrderedPass.ShadowPass(
                "shadow", List.of(), List.of(),
                List.of("shadowtex0", "shadowtex1", "shadowcolor0"),
                PackExecutionPlan.BarrierSpec.NONE);
    }

    @Test
    void planCompatibilityReleasesShadowcompThatNeverWritesShadowDepth() {
        // Complementary's shape: a shadowcomp graphics program drawing into
        // shadowcolor, a SHADOW-stage compute companion storing into
        // shadowcolor, and a flood-fill compute whose stores all land on
        // custom images (no plan output targets). None writes shadowtex*.
        PackExecutionPlan complementaryShape = planOf(
                shadowStage(),
                new PackExecutionPlan.OrderedPass.ShadowCompositePass(
                        "shadowcomp", null,
                        List.of("shadowtex0", "shadowcolor0"),
                        List.of("shadowcolor0"),
                        PackExecutionPlan.BarrierSpec.NONE),
                new PackExecutionPlan.OrderedPass.ComputePass(
                        "shadowcomp1.csh", null,
                        List.of("shadowcolor0"),
                        List.of("shadowcolor1"),
                        PackExecutionPlan.BarrierSpec.NONE,
                        PackExecutionPlan.OrderedPass.ComputeStage.SHADOW,
                        new PackExecutionPlan.OrderedPass.ComputeDispatch.Cover()),
                new PackExecutionPlan.OrderedPass.ComputePass(
                        "shadowcomp2.csh", null,
                        List.of("shadowtex0"),
                        List.of(),
                        PackExecutionPlan.BarrierSpec.NONE,
                        PackExecutionPlan.OrderedPass.ComputeStage.SHADOW,
                        new PackExecutionPlan.OrderedPass.ComputeDispatch.Cover()));
        assertTrue(ShadowMapReuseController.isPlanCompatible(complementaryShape));

        // End to end: a controller built from that plan primes and reuses.
        ShaderFrameState state = baseState();
        StubTerrainDriver driver = new StubTerrainDriver();
        ShadowMapReuseController controller = new ShadowMapReuseController(complementaryShape);
        assertEquals(InvalidationReason.COLD_CACHE,
                controller.evaluate(state, "Complementary.zip", "overworld", 1L, driver, true)
                        .reason());
        controller.recordShadowRendered(state, "Complementary.zip", "overworld", 1L,
                driver.generation);
        Decision hit = controller.evaluate(state, "Complementary.zip", "overworld", 1L,
                driver, true);
        assertTrue(hit.reuse());
        assertEquals(InvalidationReason.NONE, hit.reason());

        // A plan with no shadowcomp family at all stays compatible.
        assertTrue(ShadowMapReuseController.isPlanCompatible(planOf(shadowStage())));
    }

    @Test
    void planCompatibilityRejectsAnyShadowDepthWriteOutsideTheShadowStage() {
        // A SHADOW-stage compute pass storing into the shadow depth target.
        PackExecutionPlan computeWritesDepth = planOf(
                shadowStage(),
                new PackExecutionPlan.OrderedPass.ComputePass(
                        "shadowcomp.csh", null,
                        List.of("shadowcolor0"),
                        List.of("shadowtex0"),
                        PackExecutionPlan.BarrierSpec.NONE,
                        PackExecutionPlan.OrderedPass.ComputeStage.SHADOW,
                        new PackExecutionPlan.OrderedPass.ComputeDispatch.Cover()));
        assertFalse(ShadowMapReuseController.isPlanCompatible(computeWritesDepth));

        // A shadowcomp graphics pass naming a depth target (a shape the
        // compiler cannot produce today; the check fails safe regardless).
        PackExecutionPlan graphicsWritesDepth = planOf(
                shadowStage(),
                new PackExecutionPlan.OrderedPass.ShadowCompositePass(
                        "shadowcomp", null,
                        List.of("shadowcolor0"),
                        List.of("shadowtex1"),
                        PackExecutionPlan.BarrierSpec.NONE));
        assertFalse(ShadowMapReuseController.isPlanCompatible(graphicsWritesDepth));

        // A depth write from any other per-frame pass would equally be
        // sampled verbatim on a reuse frame instead of overwritten.
        PackExecutionPlan lateWritesDepth = planOf(
                shadowStage(),
                new PackExecutionPlan.OrderedPass.ComputePass(
                        "composite.csh", null,
                        List.of("colortex0"),
                        List.of("shadowtex0"),
                        PackExecutionPlan.BarrierSpec.NONE,
                        PackExecutionPlan.OrderedPass.ComputeStage.COMPOSITE,
                        new PackExecutionPlan.OrderedPass.ComputeDispatch.Cover()));
        assertFalse(ShadowMapReuseController.isPlanCompatible(lateWritesDepth));

        // Unprovable stays incompatible.
        assertFalse(ShadowMapReuseController.isPlanCompatible(null));
    }

    @Test
    void abSwitchPropertyAndProbeParsing() {
        assertTrue(ShadowMapReuseController.parseSwitch(null, true));
        assertTrue(ShadowMapReuseController.parseSwitch("on", false));
        assertTrue(ShadowMapReuseController.parseSwitch("true", false));
        assertTrue(ShadowMapReuseController.parseSwitch("1", false));
        assertFalse(ShadowMapReuseController.parseSwitch("off", true));
        assertFalse(ShadowMapReuseController.parseSwitch("OFF", true));
        assertFalse(ShadowMapReuseController.parseSwitch("false", true));
        assertFalse(ShadowMapReuseController.parseSwitch("0", true));

        String prevProp = System.getProperty(ShadowMapReuseController.PROPERTY_NAME);
        String prevProbes = System.getProperty(FacetDebugFlags.PROBES_PROPERTY);
        try {
            System.clearProperty(FacetDebugFlags.PROBES_PROPERTY);
            System.setProperty(ShadowMapReuseController.PROPERTY_NAME, "off");
            assertFalse(ShadowMapReuseController.isCacheEnabled());

            ShaderFrameState state = baseState();
            StubTerrainDriver driver = new StubTerrainDriver();
            ShadowMapReuseController c = new ShadowMapReuseController(true);
            Decision d = c.evaluate(state, "BSL_v10.1.8.zip", "overworld", 1L, driver);
            assertFalse(d.reuse());
            assertEquals(InvalidationReason.DISABLED_BY_PROPERTY, d.reason());

            System.clearProperty(ShadowMapReuseController.PROPERTY_NAME);
            System.setProperty(FacetDebugFlags.PROBES_PROPERTY, "facet.vulkan.shadowCache=off");
            assertFalse(ShadowMapReuseController.isCacheEnabled());
        } finally {
            if (prevProp == null) {
                System.clearProperty(ShadowMapReuseController.PROPERTY_NAME);
            } else {
                System.setProperty(ShadowMapReuseController.PROPERTY_NAME, prevProp);
            }
            if (prevProbes == null) {
                System.clearProperty(FacetDebugFlags.PROBES_PROPERTY);
            } else {
                System.setProperty(FacetDebugFlags.PROBES_PROPERTY, prevProbes);
            }
        }
    }

    @Test
    void rebasedShadowModelViewPreservesExactWorldSpacePresentationIdentity() {
        ShaderFrameState state = baseState();
        Vector3d cam0 = new Vector3d(100.25, 72.5, -50.75);
        state.cameraPosition.set(cam0);
        Matrix4f m0 = new Matrix4f(state.shadowModelView);

        // Camera moves in fly mode by (+0.33, -0.12, +0.27)
        Vector3d cam1 = new Vector3d(cam0).add(0.33, -0.12, 0.27);
        Matrix4f mRebased = new Matrix4f();
        Matrix4f mRebasedInv = new Matrix4f();
        ShadowMapReuseController.rebaseShadowModelView(m0, cam0, cam1, mRebased, mRebasedInv);

        // Any world point P reconstructed relative to cam1 must map to the exact same shadow-view
        // coordinates as P reconstructed relative to cam0 under m0.
        Vector3d worldP = new Vector3d(142.8, 65.1, -18.4);
        Vector4f p0 = new Vector4f(
                (float) (worldP.x - cam0.x),
                (float) (worldP.y - cam0.y),
                (float) (worldP.z - cam0.z), 1.0f);
        Vector4f p1 = new Vector4f(
                (float) (worldP.x - cam1.x),
                (float) (worldP.y - cam1.y),
                (float) (worldP.z - cam1.z), 1.0f);

        Vector4f shadowAtT0 = m0.transform(new Vector4f(p0));
        Vector4f shadowAtT1 = mRebased.transform(new Vector4f(p1));

        assertEquals(shadowAtT0.x, shadowAtT1.x, 1.0e-4f);
        assertEquals(shadowAtT0.y, shadowAtT1.y, 1.0e-4f);
        assertEquals(shadowAtT0.z, shadowAtT1.z, 1.0e-4f);
        assertEquals(shadowAtT0.w, shadowAtT1.w, 1.0e-4f);

        // Inverse identity check
        Matrix4f product = new Matrix4f(mRebased).mul(mRebasedInv);
        assertEquals(1.0f, product.m00(), 1.0e-4f);
        assertEquals(1.0f, product.m11(), 1.0e-4f);
        assertEquals(1.0f, product.m22(), 1.0e-4f);
        assertEquals(1.0f, product.m33(), 1.0e-4f);
        assertEquals(0.0f, product.m30(), 1.0e-4f);
        assertEquals(0.0f, product.m31(), 1.0e-4f);
        assertEquals(0.0f, product.m32(), 1.0e-4f);
    }

    @Test
    void cadenceIntervalParsingAndClamping() {
        assertEquals(1, ShadowMapReuseController.parseInterval(null));
        assertEquals(1, ShadowMapReuseController.parseInterval(""));
        assertEquals(1, ShadowMapReuseController.parseInterval("1"));
        assertEquals(2, ShadowMapReuseController.parseInterval("2"));
        assertEquals(5, ShadowMapReuseController.parseInterval("5"));
        // #429 section 9 ceiling: staleness (interval - 1) must never exceed maxStaleFrames = 4.
        assertEquals(5, ShadowMapReuseController.parseInterval("9"));
        assertEquals(1, ShadowMapReuseController.parseInterval("0"));
        assertEquals(1, ShadowMapReuseController.parseInterval("-3"));
        assertEquals(1, ShadowMapReuseController.parseInterval("abc"));

        String prevProp = System.getProperty(ShadowMapReuseController.UPDATE_INTERVAL_PROPERTY);
        String prevProbes = System.getProperty(FacetDebugFlags.PROBES_PROPERTY);
        try {
            System.clearProperty(FacetDebugFlags.PROBES_PROPERTY);
            System.setProperty(ShadowMapReuseController.UPDATE_INTERVAL_PROPERTY, "3");
            assertEquals(3, ShadowMapReuseController.updateInterval());
            System.clearProperty(ShadowMapReuseController.UPDATE_INTERVAL_PROPERTY);
            assertEquals(1, ShadowMapReuseController.updateInterval());
        } finally {
            if (prevProp == null) {
                System.clearProperty(ShadowMapReuseController.UPDATE_INTERVAL_PROPERTY);
            } else {
                System.setProperty(ShadowMapReuseController.UPDATE_INTERVAL_PROPERTY, prevProp);
            }
            if (prevProbes == null) {
                System.clearProperty(FacetDebugFlags.PROBES_PROPERTY);
            } else {
                System.setProperty(FacetDebugFlags.PROBES_PROPERTY, prevProbes);
            }
        }
    }

    @Test
    void cadenceToleratesSoftChangesAndRebuildsOnSchedule() {
        StubTerrainDriver driver = new StubTerrainDriver();
        ShaderFrameState state = baseState();
        ShadowMapReuseController c = primedController(state, driver);

        // A 100-tick time advance plus 0.5 deg of sun drift: the strict form (interval 1)
        // rejects this as TIME_OF_DAY; the cadence form (interval 3) tolerates it.
        state.worldTime += 100L;
        state.celestialAngle += (float) (0.5 / 360.0);
        Decision strict = c.evaluate(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, true);
        assertFalse(strict.reuse());
        assertEquals(InvalidationReason.TIME_OF_DAY, strict.reason());

        Decision f1 = c.evaluate(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 3);
        assertTrue(f1.reuse());
        assertEquals(1L, c.toleratedChanges());
        Decision f2 = c.evaluate(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 3);
        assertTrue(f2.reuse());
        // Schedule fires on the third frame after the render frame.
        Decision f3 = c.evaluate(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 3);
        assertFalse(f3.reuse());
        assertEquals(InvalidationReason.INTERVAL_REACHED, f3.reason());
    }

    @Test
    void cadenceToleratesTerrainGenerationAndNearEditsInFly() {
        StubTerrainDriver driver = new StubTerrainDriver();

        // Static scene: a terrain generation bump is tolerated inside the interval.
        ShaderFrameState walk = baseState();
        ShadowMapReuseController cWalk = primedController(walk, driver);
        driver.generation++;
        Decision dWalk = cWalk.evaluate(walk, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 3);
        assertTrue(dWalk.reuse());
        assertEquals(1L, cWalk.toleratedChanges());

        // Fly streaming: chunk arrivals every frame plus a near edit, which the strict
        // form rejects as BLOCK_CHANGE, are tolerated; the schedule still bounds staleness.
        ShaderFrameState fly = baseState();
        fly.isFlying = true;
        ShadowMapReuseController cFly = primedController(fly, driver);
        driver.generation++;
        driver.nearChange = true;
        fly.cameraPosition.add(0.33, 0.0, 0.0);
        Decision f1 = cFly.evaluate(fly, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 2);
        assertTrue(f1.reuse());
        driver.generation++;
        fly.cameraPosition.add(0.33, 0.0, 0.0);
        Decision f2 = cFly.evaluate(fly, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 2);
        assertFalse(f2.reuse());
        assertEquals(InvalidationReason.INTERVAL_REACHED, f2.reason());
    }

    @Test
    void cadenceHardInvalidationsFireInsideInterval() {
        StubTerrainDriver driver = new StubTerrainDriver();

        // Pack switch
        ShaderFrameState sPack = baseState();
        ShadowMapReuseController cPack = primedController(sPack, driver);
        assertEquals(InvalidationReason.PACK_SWITCH,
                cPack.evaluate(sPack, "ComplementaryReimagined.zip", "overworld", 1L, driver, true, 4).reason());

        // Shadow params change
        ShaderFrameState sParam = baseState();
        ShadowMapReuseController cParam = primedController(sParam, driver);
        sParam.shadowDistance = 192.0f;
        assertEquals(InvalidationReason.SHADOW_PARAMS_CHANGE,
                cParam.evaluate(sParam, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 4).reason());

        // worldDay change (semantic, not drift)
        ShaderFrameState sDay = baseState();
        ShadowMapReuseController cDay = primedController(sDay, driver);
        sDay.worldDay += 1;
        assertEquals(InvalidationReason.TIME_OF_DAY,
                cDay.evaluate(sDay, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 4).reason());

        // Gross sun drift (10 deg, time-set class) exceeds the cadence drift bound
        ShaderFrameState sJump = baseState();
        ShadowMapReuseController cJump = primedController(sJump, driver);
        sJump.celestialAngle += (float) (10.0 / 360.0);
        assertEquals(InvalidationReason.TIME_OF_DAY,
                cJump.evaluate(sJump, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 4).reason());

        // Lightning flip
        ShaderFrameState sBolt = baseState();
        ShadowMapReuseController cBolt = primedController(sBolt, driver);
        sBolt.lightningBoltPosition.set(10.0f, 0.0f, 10.0f, 1.0f);
        assertEquals(InvalidationReason.WEATHER_CHANGE,
                cBolt.evaluate(sBolt, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 4).reason());

        // Camera teleport beyond the 16-block guard
        ShaderFrameState sTp = baseState();
        ShadowMapReuseController cTp = primedController(sTp, driver);
        sTp.cameraPosition.add(20.0, 0.0, 0.0);
        assertEquals(InvalidationReason.CAMERA_MOVED,
                cTp.evaluate(sTp, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 4).reason());
    }

    @Test
    void cameraRotationInvalidatesToProtectSweptMainPlanesCulling() {
        StubTerrainDriver driver = new StubTerrainDriver();
        ShaderFrameState state = baseState();
        state.gbufferModelView.identity();
        ShadowMapReuseController c = primedController(state, driver);

        // Small rotation (1 deg <= 2 deg static limit) -> HIT
        state.gbufferModelView.identity().rotateY((float) Math.toRadians(1.0));
        assertTrue(c.evaluate(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, true).reuse());

        // Larger rotation (5 deg > 2 deg static limit) -> CAMERA_ROTATED
        state.gbufferModelView.identity().rotateY((float) Math.toRadians(5.0));
        Decision rot = c.evaluate(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, true);
        assertFalse(rot.reuse());
        assertEquals(InvalidationReason.CAMERA_ROTATED, rot.reason());
    }

    @Test
    void dynamicEntityChangeTriggersPartialOverlayWhenSnapshotAvailableAndFullRenderOtherwise() {
        StubTerrainDriver driver = new StubTerrainDriver();
        ShaderFrameState state = baseState();
        ShadowMapReuseController c = new ShadowMapReuseController(true);
        c.evaluate(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, 100L, false, true, 1);
        c.recordShadowRendered(state, "BSL_v10.1.8.zip", "overworld", 1L, driver.generation, 100L);

        // Entity moves while terrain snapshot is NOT available -> FULL_RENDER with ENTITY_CHANGE
        Decision fullMiss = c.evaluate(state, "BSL_v10.1.8.zip", "overworld", 1L, driver,
                200L, false, true, 1);
        assertEquals(Action.FULL_RENDER, fullMiss.action());
        assertEquals(InvalidationReason.ENTITY_CHANGE, fullMiss.reason());

        // Re-prime with fingerprint 200L, then entity moves to 300L WITH terrain snapshot -> PARTIAL
        c.recordShadowRendered(state, "BSL_v10.1.8.zip", "overworld", 1L, driver.generation, 200L);
        Decision partial = c.evaluate(state, "BSL_v10.1.8.zip", "overworld", 1L, driver,
                300L, true, true, 1);
        assertEquals(Action.DYNAMIC_OVERLAY_UPDATE, partial.action());
        assertTrue(partial.isPartialEntityUpdate());
        assertTrue(partial.needsRebasedMatrices());
        assertEquals(InvalidationReason.ENTITY_CHANGE, partial.reason());
        assertEquals(1L, c.partialEntityUpdates());

        // Record overlay with 300L; next frame entity stops moving (still 300L) -> FULL_REUSE!
        c.recordDynamicOverlayRendered(300L);
        Decision reused = c.evaluate(state, "BSL_v10.1.8.zip", "overworld", 1L, driver,
                300L, true, true, 1);
        assertEquals(Action.FULL_REUSE, reused.action());
        assertTrue(reused.reuse());
    }

    @Test
    void shadowCasterFingerprintIsWorldSpaceInvariantAndDetectsMotionAndVertexEdits() {
        // In Minecraft/Facet, gbufferModelView is camera-relative (rotation only).
        // Entity at world (15, 64, 25) with camera at (10, 64, 20) has camera-relative offset (5, 0, 5).
        Lane2CaptureSession s1 = new Lane2CaptureSession(1L);
        Matrix4f view1 = new Matrix4f().identity().rotateY((float) Math.toRadians(30.0));
        Matrix4f invView1 = new Matrix4f(view1).invert();
        float[] mv1 = new float[16];
        new Matrix4f(view1).translate(5.0f, 0.0f, 5.0f).get(mv1);
        byte[] verts1 = new byte[]{1, 2, 3, 4, 5, 6, 7, 8};
        s1.capture(Lane2CaptureLedger.InputKind.ENTITY, false, true, 1, true,
                Lane2CaptureLedger.SkySubStage.NONE,
                new Lane2CaptureSession.Payload(verts1, 1, 7, mv1, null, 0L, 0L, 42,
                        PackVertexRepack.DrawConstants.NONE));
        s1.ledger().seal();
        PackLane2Windows w1 = new PackLane2Windows(s1);
        long fp1 = w1.computeShadowCasterFingerprint(invView1, 10.0, 64.0, 20.0);
        assertEquals(1, w1.activeShadowCasterCount());

        // Camera moves to (10.2, 64, 20) and rotates; stationary entity at world (15, 64, 25)
        // now has camera-relative offset (4.8, 0, 5) -> SAME world-space fingerprint!
        Lane2CaptureSession s2 = new Lane2CaptureSession(2L);
        Matrix4f view2 = new Matrix4f().identity().rotateY((float) Math.toRadians(45.0));
        Matrix4f invView2 = new Matrix4f(view2).invert();
        float[] mv2 = new float[16];
        new Matrix4f(view2).translate(4.8f, 0.0f, 5.0f).get(mv2);
        s2.capture(Lane2CaptureLedger.InputKind.ENTITY, false, true, 1, true,
                Lane2CaptureLedger.SkySubStage.NONE,
                new Lane2CaptureSession.Payload(verts1, 1, 7, mv2, null, 0L, 0L, 42,
                        PackVertexRepack.DrawConstants.NONE));
        s2.ledger().seal();
        PackLane2Windows w2 = new PackLane2Windows(s2);
        long fp2 = w2.computeShadowCasterFingerprint(invView2, 10.2, 64.0, 20.0);
        assertEquals(fp1, fp2, "stationary entity under camera motion must keep identical fingerprint");

        // Entity moves by 0.1 blocks in world space (camera-relative offset 4.9, 0, 5) -> DIFFERENT hash
        Lane2CaptureSession s3 = new Lane2CaptureSession(3L);
        float[] mv3 = new float[16];
        new Matrix4f(view2).translate(4.9f, 0.0f, 5.0f).get(mv3);
        s3.capture(Lane2CaptureLedger.InputKind.ENTITY, false, true, 1, true,
                Lane2CaptureLedger.SkySubStage.NONE,
                new Lane2CaptureSession.Payload(verts1, 1, 7, mv3, null, 0L, 0L, 42,
                        PackVertexRepack.DrawConstants.NONE));
        s3.ledger().seal();
        PackLane2Windows w3 = new PackLane2Windows(s3);
        long fp3 = w3.computeShadowCasterFingerprint(invView2, 10.2, 64.0, 20.0);
        assertNotEquals(fp1, fp3, "moving entity must immediately change fingerprint");

        // Entity stays in place but limb vertex data changes -> DIFFERENT hash
        Lane2CaptureSession s4 = new Lane2CaptureSession(4L);
        byte[] vertsAnimated = new byte[]{1, 2, 3, 4, 9, 6, 7, 8};
        s4.capture(Lane2CaptureLedger.InputKind.ENTITY, false, true, 1, true,
                Lane2CaptureLedger.SkySubStage.NONE,
                new Lane2CaptureSession.Payload(vertsAnimated, 1, 7, mv2, null, 0L, 0L, 42,
                        PackVertexRepack.DrawConstants.NONE));
        s4.ledger().seal();
        PackLane2Windows w4 = new PackLane2Windows(s4);
        long fp4 = w4.computeShadowCasterFingerprint(invView2, 10.2, 64.0, 20.0);
        assertNotEquals(fp1, fp4, "animated entity vertices must immediately change fingerprint");
    }

    @Test
    void peekWouldReuseIsReadOnlyIdempotentAndMatchesEvaluate() {
        ShaderFrameState state = baseState();
        StubTerrainDriver driver = new StubTerrainDriver();
        ShadowMapReuseController c = primedController(state, driver);
        long initialHits = c.reuseHits();
        long initialMisses = c.reuseMisses();
        InvalidationReason initialReason = c.lastInvalidationReason();

        // Calling peekWouldReuse multiple times (e.g. entity sweep + block-entity sweep)
        // must remain true and must NOT mutate counters or framesSinceRender.
        assertTrue(c.peekWouldReuse(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 1));
        assertTrue(c.peekWouldReuse(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 1));
        assertTrue(c.peekWouldReuse(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 1));
        assertEquals(initialHits, c.reuseHits(), "peek must not increment reuseHits");
        assertEquals(initialMisses, c.reuseMisses(), "peek must not increment reuseMisses");
        assertEquals(initialReason, c.lastInvalidationReason(), "peek must not alter lastInvalidationReason");

        // Actual evaluate commits the exact same HIT decision
        Decision d1 = c.evaluate(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 1);
        assertTrue(d1.reuse());
        assertEquals(initialHits + 1L, c.reuseHits());

        // Drive the cadence to the generalized controller's frame-count reuse
        // cap: peek must predict the cap miss without mutating misses, and the
        // real evaluate must agree (the pre-generalization interval cap this
        // scenario used before no longer exists in the composed controller).
        Decision d2 = null;
        for (int i = 0; i < 40 && d2 == null; i++) {
            if (c.peekWouldReuse(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 1)) {
                Decision hit = c.evaluate(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 1);
                assertTrue(hit.reuse());
            } else {
                assertEquals(initialMisses, c.reuseMisses(), "peek miss must not increment reuseMisses");
                d2 = c.evaluate(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 1);
            }
        }
        assertTrue(d2 != null, "the reuse cap must be reached within the drive loop");
        assertFalse(d2.reuse());
        assertEquals(InvalidationReason.REUSE_CAP_REACHED, d2.reason());

        // Re-arm and verify terrain change invalidation agrees between peek and evaluate
        c.recordShadowRendered(state, "BSL_v10.1.8.zip", "overworld", 1L, driver.generation);
        assertTrue(c.peekWouldReuse(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 1));
        driver.generation++;
        assertFalse(c.peekWouldReuse(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 1));
        Decision dTerrain = c.evaluate(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 1);
        assertFalse(dTerrain.reuse());
        assertEquals(InvalidationReason.BLOCK_CHANGE, dTerrain.reason());

        // Cadence mode: peek must also avoid mutating toleratedChanges
        c.recordShadowRendered(state, "BSL_v10.1.8.zip", "overworld", 1L, driver.generation);
        long tolBefore = c.toleratedChanges();
        state.cameraPosition.add(1.0, 0.0, 0.0);
        assertTrue(c.peekWouldReuse(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 3));
        assertEquals(tolBefore, c.toleratedChanges(), "peek must not increment toleratedChanges");
        assertTrue(c.evaluate(state, "BSL_v10.1.8.zip", "overworld", 1L, driver, true, 3).reuse());
        assertEquals(tolBefore + 1L, c.toleratedChanges());
    }
}
