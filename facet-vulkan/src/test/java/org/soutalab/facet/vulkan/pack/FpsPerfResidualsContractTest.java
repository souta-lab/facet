package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.geometry.SectionDesc;
import org.soutalab.facet.core.shader.ShadowCulling;
import org.soutalab.facet.vulkan.terrain.lane1.TerrainCullStage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests pinning the low-risk FPS perf residuals batch:
 * - PackLane2Windows per-frame main projection & modelView inverse caching
 * - PackFrameExecutor terrain/fullscreen pipeline format keys, template copy & Set 1 same-texture skip
 * - TerrainCullStage p-vertex equivalence to brute-force 8-corner AABB test
 * - Lane2ImmediateRecorder zero-alloc nvkCmdPushConstants & viewportRectScratch reuse
 *
 * <p>Execution tests drive the accessible production seats directly
 * (PackLane2Windows inverse caches, PackFrameExecutor format keys,
 * TerrainCullStage predicates). The remaining structural pins in
 * {@code hotPathOptimizationsAreWiredInSource} cover device-bound seats
 * that cannot execute without a live Vulkan device/command buffer
 * (window-draw template copy and Set 1 same-texture skip inside frame
 * recording, terrain/fullscreen pipeline-cache lookups, nvkCmdPushConstants
 * recording, viewportRectScratch reuse in group-viewport issuance, and the
 * TerrainDrawStage gate-before-shadow ordering inside its draw loop);
 * for those, the code's shape itself is the contract, per AGENTS.md.
 */
class FpsPerfResidualsContractTest {

    private static final String PACK_EXECUTOR =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java";
    private static final String LANE2_RECORDER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";
    private static final String TERRAIN_DRAW =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/TerrainDrawStage.java";

    private static String readSource(String repoRelative) throws IOException {
        Path cwd = Paths.get("").toAbsolutePath();
        for (Path base = cwd; base != null; base = base.getParent()) {
            Path candidate = base.resolve(repoRelative);
            if (Files.isRegularFile(candidate)) {
                return Files.readString(candidate);
            }
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + cwd);
    }

    @Test
    void mainProjectionAndModelViewInverseAreCachedAcrossIdenticalDraws() {
        PackLane2Windows windows = new PackLane2Windows(new Lane2CaptureSession(0L));
        float[] projA = {
                1.0f, 0, 0, 0,
                0, 1.5f, 0, 0,
                0, 0, -1.02f, -1.0f,
                0, 0, -0.2f, 0
        };
        float[] projB = {
                2.0f, 0, 0, 0,
                0, 2.0f, 0, 0,
                0, 0, -1.02f, -1.0f,
                0, 0, -0.2f, 0
        };
        assertTrue(windows.resolveMainProjectionInverse(projA));
        assertTrue(windows.resolveMainProjectionInverse(projA.clone()));
        assertTrue(windows.resolveMainProjectionInverse(projA.clone()));
        assertEquals(1, windows.mainProjectionInversions(),
                "consecutive draws with identical projection must invert only once");
        assertTrue(windows.resolveMainProjectionInverse(projB));
        assertEquals(2, windows.mainProjectionInversions());

        float[] mv = {
                1, 0, 0, 0,
                0, 1, 0, 0,
                0, 0, 1, 0,
                3, 4, 5, 1
        };
        assertTrue(windows.resolveModelViewInverse(mv));
        assertTrue(windows.resolveModelViewInverse(mv.clone()));
        assertEquals(1, windows.modelViewInversions(),
                "consecutive draws with identical modelView must invert only once");
    }

    @Test
    void alternatingMatricesStayResidentInTheInverseCache() {
        PackLane2Windows windows = new PackLane2Windows(new Lane2CaptureSession(0L));
        float[] projA = {
                1.0f, 0, 0, 0,
                0, 1.5f, 0, 0,
                0, 0, -1.02f, -1.0f,
                0, 0, -0.2f, 0
        };
        float[] projB = {
                2.0f, 0, 0, 0,
                0, 2.0f, 0, 0,
                0, 0, -1.02f, -1.0f,
                0, 0, -0.2f, 0
        };
        float[] mvA = {
                1, 0, 0, 0,
                0, 1, 0, 0,
                0, 0, 1, 0,
                3, 4, 5, 1
        };
        float[] mvB = {
                1, 0, 0, 0,
                0, 1, 0, 0,
                0, 0, 1, 0,
                -7, 1, 2, 1
        };
        for (int i = 0; i < 4; i++) {
            assertTrue(windows.resolveMainProjectionInverse(projA.clone()));
            assertTrue(windows.resolveMainProjectionInverse(projB.clone()));
            assertTrue(windows.resolveModelViewInverse(mvA.clone()));
            assertTrue(windows.resolveModelViewInverse(mvB.clone()));
        }
        assertEquals(2, windows.mainProjectionInversions(),
                "alternating A/B projections must invert each matrix only once per frame");
        assertEquals(2, windows.modelViewInversions(),
                "alternating A/B modelViews must invert each matrix only once per frame");
    }

    @Test
    void pVertexFrustumCullMatchesEightCornerReference() {
        Random rng = new Random(0xFAC37L);
        CameraPose pose = new CameraPose(12.3, 64.7, -45.2, 35.0f, -20.0f);
        float[] planes = new float[FrustumPlanes.FLOAT_COUNT];
        for (int p = 0; p < FrustumPlanes.PLANE_COUNT; p++) {
            float nx = rng.nextFloat() * 2.0f - 1.0f;
            float ny = rng.nextFloat() * 2.0f - 1.0f;
            float nz = rng.nextFloat() * 2.0f - 1.0f;
            float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            planes[p * 4] = nx / len;
            planes[p * 4 + 1] = ny / len;
            planes[p * 4 + 2] = nz / len;
            planes[p * 4 + 3] = rng.nextFloat() * 120.0f - 20.0f;
        }
        FrustumPlanes frustum = FrustumPlanes.of(planes);
        for (int i = 0; i < 500; i++) {
            int sx = rng.nextInt(32) - 16;
            int sy = rng.nextInt(16) - 4;
            int sz = rng.nextInt(32) - 16;
            SectionDesc desc = new SectionDesc(sx, sy, sz, 0, 0L, 0L, 1, 0, 0, 0, 0, 0);
            boolean expected = bruteForceEightCorners(frustum, pose, desc);
            assertEquals(expected, TerrainCullStage.sectionVisible(frustum, pose, desc));
        }
    }

    private static boolean bruteForceEightCorners(FrustumPlanes frustum, CameraPose pose, SectionDesc desc) {
        double minX = desc.sectionX() * 16.0 - pose.x();
        double minY = desc.sectionY() * 16.0 - pose.y();
        double minZ = desc.sectionZ() * 16.0 - pose.z();
        double maxX = minX + 16.0;
        double maxY = minY + 16.0;
        double maxZ = minZ + 16.0;
        for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
            boolean allOutside = true;
            for (int corner = 0; corner < 8; corner++) {
                double x = (corner & 1) == 0 ? minX : maxX;
                double y = (corner & 2) == 0 ? minY : maxY;
                double z = (corner & 4) == 0 ? minZ : maxZ;
                if (frustum.signedDistance(plane, x, y, z) >= 0.0f) {
                    allOutside = false;
                    break;
                }
            }
            if (allOutside) {
                return false;
            }
        }
        return true;
    }

    @Test
    void pipelineFormatKeysDistinguishFormatsAndFlags() {
        long k1 = PackFrameExecutor.pipelineFormatKeyOf(java.util.List.of(37, 97), 126, true, true, 0);
        long k2 = PackFrameExecutor.pipelineFormatKeyOf(java.util.List.of(37, 97), 126, true, true, 0);
        long k3 = PackFrameExecutor.pipelineFormatKeyOf(java.util.List.of(37, 97), 126, false, true, 0);
        long k4 = PackFrameExecutor.pipelineFormatKeyOf(java.util.List.of(37), 126, true, true, 0);
        assertEquals(k1, k2);
        assertNotEquals(k1, k3);
        assertNotEquals(k1, k4);
    }


    private static float[] scaledProjection(float scale) {
        return new float[]{
                scale, 0, 0, 0,
                0, scale, 0, 0,
                0, 0, -1.02f, -1.0f,
                0, 0, -0.2f, 0
        };
    }

    private static float[] translatedModelView(float x) {
        return new float[]{
                1, 0, 0, 0,
                0, 1, 0, 0,
                0, 0, 1, 0,
                x, 0, 0, 1
        };
    }

    private static SectionDesc section(int x, int y, int z) {
        return new SectionDesc(x, y, z, 0, 0L, 0L, 1, 0, 0, 0, 0, 0);
    }

    /** Frustum whose only restrictive plane is {@code a*x + b*y + c*z + d >= 0}. */
    private static FrustumPlanes singlePlaneFrustum(float a, float b, float c, float d) {
        float[] planes = new float[FrustumPlanes.FLOAT_COUNT];
        planes[0] = a;
        planes[1] = b;
        planes[2] = c;
        planes[3] = d;
        return FrustumPlanes.of(planes);
    }

    @Test
    void singularMatricesReportNoInverseAndStayCached() {
        PackLane2Windows windows = new PackLane2Windows(new Lane2CaptureSession(0L));
        float[] zero = new float[16];
        assertFalse(windows.resolveMainProjectionInverse(zero.clone()),
                "a singular projection has no inverse");
        assertFalse(windows.resolveMainProjectionInverse(zero.clone()));
        assertEquals(1, windows.mainProjectionInversions(),
                "the singular result must be cached, not re-inverted per draw");
        assertTrue(windows.resolveMainProjectionInverse(scaledProjection(1.0f)));
        assertFalse(windows.resolveMainProjectionInverse(zero.clone()),
                "alternating back to the singular matrix must keep its no-inverse result");
        assertEquals(2, windows.mainProjectionInversions());

        assertFalse(windows.resolveModelViewInverse(zero.clone()));
        assertFalse(windows.resolveModelViewInverse(zero.clone()));
        assertEquals(1, windows.modelViewInversions());
        assertTrue(windows.resolveModelViewInverse(translatedModelView(3.0f)));
        assertFalse(windows.resolveModelViewInverse(zero.clone()));
        assertEquals(2, windows.modelViewInversions());
    }

    @Test
    void inverseCacheKeysAreBitExact() {
        PackLane2Windows windows = new PackLane2Windows(new Lane2CaptureSession(0L));
        float[] proj = scaledProjection(1.0f);
        assertTrue(windows.resolveMainProjectionInverse(proj.clone()));
        float[] negativeZero = proj.clone();
        negativeZero[1] = -0.0f;
        assertTrue(windows.resolveMainProjectionInverse(negativeZero),
                "-0.0 inverts the same but is a different cache key");
        assertEquals(2, windows.mainProjectionInversions(),
                "cache hits are bit-exact: -0.0 must not hit the +0.0 entry");
        assertTrue(windows.resolveMainProjectionInverse(proj.clone()));
        assertEquals(2, windows.mainProjectionInversions(),
                "the original entry stays resident alongside the -0.0 entry");
    }

    @Test
    void inverseCacheEvictsOldestBeyondFourEntries() {
        PackLane2Windows windows = new PackLane2Windows(new Lane2CaptureSession(0L));
        for (int i = 1; i <= 4; i++) {
            assertTrue(windows.resolveMainProjectionInverse(scaledProjection(i)));
            assertTrue(windows.resolveModelViewInverse(translatedModelView(i)));
        }
        assertEquals(4, windows.mainProjectionInversions());
        assertEquals(4, windows.modelViewInversions());
        // All four entries resident: re-resolving any of them is a hit.
        for (int i = 1; i <= 4; i++) {
            assertTrue(windows.resolveMainProjectionInverse(scaledProjection(i)));
            assertTrue(windows.resolveModelViewInverse(translatedModelView(i)));
        }
        assertEquals(4, windows.mainProjectionInversions());
        assertEquals(4, windows.modelViewInversions());
        // A fifth distinct matrix evicts the oldest slot (round-robin).
        assertTrue(windows.resolveMainProjectionInverse(scaledProjection(5)));
        assertTrue(windows.resolveModelViewInverse(translatedModelView(5)));
        assertEquals(5, windows.mainProjectionInversions());
        assertEquals(5, windows.modelViewInversions());
        assertTrue(windows.resolveMainProjectionInverse(scaledProjection(5)));
        assertTrue(windows.resolveModelViewInverse(translatedModelView(5)));
        assertEquals(5, windows.mainProjectionInversions(),
                "the newest entry stays resident after eviction");
        assertTrue(windows.resolveMainProjectionInverse(scaledProjection(1)));
        assertTrue(windows.resolveModelViewInverse(translatedModelView(1)));
        assertEquals(6, windows.mainProjectionInversions(),
                "the evicted oldest entry must be re-inverted");
        assertEquals(6, windows.modelViewInversions());
    }

    @Test
    void bindInvalidatesInverseCachesForTheNextFrame() {
        PackLane2Windows windows = new PackLane2Windows(new Lane2CaptureSession(0L));
        assertTrue(windows.resolveMainProjectionInverse(scaledProjection(1.0f)));
        assertTrue(windows.resolveModelViewInverse(translatedModelView(1.0f)));
        windows.bind(null, 0, null, false, false, 0.0f);
        assertTrue(windows.resolveMainProjectionInverse(scaledProjection(1.0f)));
        assertTrue(windows.resolveModelViewInverse(translatedModelView(1.0f)));
        assertEquals(2, windows.mainProjectionInversions(),
                "a new frame binding must not reuse the previous frame's cached inverse");
        assertEquals(2, windows.modelViewInversions());
        assertTrue(windows.resolveMainProjectionInverse(scaledProjection(1.0f)));
        assertEquals(2, windows.mainProjectionInversions(),
                "within the new frame the cache works again");
    }

    @Test
    void pipelineFormatKeyDistinguishesEveryInput() {
        long base = PackFrameExecutor.pipelineFormatKeyOf(
                java.util.List.of(37, 97), 126, true, true, 0);
        assertNotEquals(base, PackFrameExecutor.pipelineFormatKeyOf(
                java.util.List.of(97, 37), 126, true, true, 0), "colour order matters");
        assertNotEquals(base, PackFrameExecutor.pipelineFormatKeyOf(
                java.util.List.of(37, 97), 127, true, true, 0), "depth format matters");
        assertNotEquals(base, PackFrameExecutor.pipelineFormatKeyOf(
                java.util.List.of(37, 97), 0, true, true, 0), "no-depth differs from a depth format");
        assertNotEquals(base, PackFrameExecutor.pipelineFormatKeyOf(
                java.util.List.of(37, 97), 126, true, false, 0), "face cull matters");
        assertNotEquals(base, PackFrameExecutor.pipelineFormatKeyOf(
                java.util.List.of(37, 97, 0), 126, true, true, 0),
                "a trailing UNDEFINED slot still changes the attachment count");
        assertNotEquals(
                PackFrameExecutor.pipelineFormatKeyOf(java.util.List.of(), 126, true, true, 0),
                PackFrameExecutor.pipelineFormatKeyOf(java.util.List.of(0), 126, true, true, 0),
                "empty and single-UNDEFINED colour lists differ");
        java.util.Set<Long> compareKeys = new java.util.HashSet<>();
        for (int ordinal = 0; ordinal < 16; ordinal++) {
            compareKeys.add(PackFrameExecutor.pipelineFormatKeyOf(
                    java.util.List.of(37, 97), 126, true, true, ordinal));
        }
        assertEquals(16, compareKeys.size(), "every depth-compare ordinal keys distinctly");
    }

    @Test
    void fullscreenFormatKeyDistinguishesFormatsOrderCountAndDepth() {
        var view37 = new ActiveRenderTargets.RenderTargetView(
                11L, 37, ActiveRenderTargets.LoadOp.LOAD, ActiveRenderTargets.StoreOp.STORE);
        var view37OtherHandle = new ActiveRenderTargets.RenderTargetView(
                99L, 37, ActiveRenderTargets.LoadOp.CLEAR, ActiveRenderTargets.StoreOp.DONT_CARE);
        var view97 = new ActiveRenderTargets.RenderTargetView(
                12L, 97, ActiveRenderTargets.LoadOp.LOAD, ActiveRenderTargets.StoreOp.STORE);
        long base = PackFrameExecutor.fullscreenFormatKeyOf(java.util.List.of(view37, view97), 126);
        assertEquals(base, PackFrameExecutor.fullscreenFormatKeyOf(
                        java.util.List.of(view37OtherHandle, view97), 126),
                "handle and load/store ops are not part of the format key");
        assertNotEquals(base, PackFrameExecutor.fullscreenFormatKeyOf(
                java.util.List.of(view97, view37), 126), "colour order matters");
        assertNotEquals(base, PackFrameExecutor.fullscreenFormatKeyOf(
                java.util.List.of(view37), 126), "attachment count matters");
        assertNotEquals(base, PackFrameExecutor.fullscreenFormatKeyOf(
                java.util.List.of(view37, view97), 0), "depth format matters");
        assertNotEquals(base, PackFrameExecutor.fullscreenFormatKeyOf(
                java.util.List.of(view37, view37), 126), "each slot's format matters");
    }

    @Test
    void sectionVisibleBoundaryTouchingPlaneIsKept() {
        CameraPose origin = new CameraPose(0.0, 0.0, 0.0, 0.0f, 0.0f);
        // Section (0,0,0) spans x in [0,16]; plane x - 16 touches its far face.
        assertTrue(TerrainCullStage.sectionVisible(
                singlePlaneFrustum(1.0f, 0.0f, 0.0f, -16.0f), origin, section(0, 0, 0)),
                "a section exactly touching the plane is visible");
        assertFalse(TerrainCullStage.sectionVisible(
                singlePlaneFrustum(1.0f, 0.0f, 0.0f, -16.001f), origin, section(0, 0, 0)),
                "a section fully beyond the plane is culled");
        // Negative-normal plane -x + 0 touches the near face at x=0.
        assertTrue(TerrainCullStage.sectionVisible(
                singlePlaneFrustum(-1.0f, 0.0f, 0.0f, 0.0f), origin, section(0, 0, 0)));
        assertFalse(TerrainCullStage.sectionVisible(
                singlePlaneFrustum(-1.0f, 0.0f, 0.0f, -0.001f), origin, section(0, 0, 0)));
        // The origin convenience overload agrees with an explicit origin pose,
        // and a shifted pose shifts the test with it.
        FrustumPlanes frustum = singlePlaneFrustum(1.0f, 0.0f, 0.0f, -16.0f);
        assertEquals(TerrainCullStage.sectionVisible(frustum, origin, section(0, 0, 0)),
                TerrainCullStage.sectionVisible(frustum, section(0, 0, 0)));
        assertFalse(TerrainCullStage.sectionVisible(frustum,
                new CameraPose(1.0, 0.0, 0.0, 0.0f, 0.0f), section(0, 0, 0)),
                "moving the origin +1 in x pulls the section short of the plane");
        assertTrue(TerrainCullStage.sectionVisible(FrustumPlanes.permissive(), origin,
                section(-1000, -1000, -1000)), "the permissive frustum culls nothing");
    }

    @Test
    void sectionWithinDistanceBoundaryIsInclusive() {
        // Section (0,0,0) centre is (8,8,8); pose (5,4,8) is exactly 5 away (3-4-5).
        CameraPose pose = new CameraPose(5.0, 4.0, 8.0, 0.0f, 0.0f);
        assertTrue(TerrainCullStage.sectionWithinDistance(pose, section(0, 0, 0), 5.0),
                "a section centred exactly at the gate distance is kept");
        assertFalse(TerrainCullStage.sectionWithinDistance(pose, section(0, 0, 0), 4.999));
        assertTrue(TerrainCullStage.sectionWithinDistance(pose, section(0, 0, 0), 5.001));
        CameraPose centre = new CameraPose(8.0, 8.0, 8.0, 0.0f, 0.0f);
        assertTrue(TerrainCullStage.sectionWithinDistance(centre, section(0, 0, 0), 0.0),
                "zero gate keeps a section centred on the pose");
        assertFalse(TerrainCullStage.sectionWithinDistance(centre, section(1, 0, 0), 0.0));
        assertFalse(TerrainCullStage.sectionWithinDistance(pose, section(0, 0, 0), 0.0),
                "zero gate drops a section centred away from the pose");
    }

    @Test
    void regionVisibleCoversMemberSectionsWithMargin() {
        CameraPose origin = new CameraPose(0.0, 0.0, 0.0, 0.0f, 0.0f);
        assertTrue(TerrainCullStage.regionVisible(FrustumPlanes.permissive(), origin, 0, 0, 0));
        // Region box is x in [-1,129] (8 sections plus 1.0 margin each side).
        assertTrue(TerrainCullStage.regionVisible(
                singlePlaneFrustum(1.0f, 0.0f, 0.0f, -129.0f), origin, 0, 0, 0),
                "region far face exactly on the plane is kept");
        assertFalse(TerrainCullStage.regionVisible(
                singlePlaneFrustum(1.0f, 0.0f, 0.0f, -129.001f), origin, 0, 0, 0));
        // A plane that culls the region's first section but not the region
        // must keep the region (coarse tier is conservative).
        FrustumPlanes frustum = singlePlaneFrustum(1.0f, 0.0f, 0.0f, -100.0f);
        assertFalse(TerrainCullStage.sectionVisible(frustum, origin, section(0, 0, 0)));
        assertTrue(TerrainCullStage.regionVisible(frustum, origin, 0, 0, 0));
        assertTrue(TerrainCullStage.sectionVisible(frustum, origin, section(7, 0, 0)),
                "the region's far member section is itself visible");
    }

    @Test
    void shadowSectionVisibleSafeZoneBypassesBothFrustums() {
        CameraPose origin = new CameraPose(0.0, 0.0, 0.0, 0.0f, 0.0f);
        FrustumPlanes cullingAll = singlePlaneFrustum(1.0f, 0.0f, 0.0f, -1000.0f);
        assertFalse(TerrainCullStage.shadowSectionVisible(
                        ShadowCulling.DEFAULTS, cullingAll, origin,
                        FrustumPlanes.permissive(), origin, 100.0f, section(0, 0, 0)),
                "without a safe zone a section outside the shadow frustum is dropped");
        assertFalse(TerrainCullStage.shadowSectionVisible(
                        null, cullingAll, origin,
                        FrustumPlanes.permissive(), origin, 100.0f, section(0, 0, 0)),
                "null culling falls back to the defaults (no safe zone)");
        assertTrue(TerrainCullStage.shadowSectionVisible(
                        new ShadowCulling(10.0f), cullingAll, origin,
                        cullingAll, origin, 0.0f, section(0, 0, 0)),
                "inside the safe zone the section is kept unconditionally");
        assertFalse(TerrainCullStage.shadowSectionVisible(
                        new ShadowCulling(10.0f), cullingAll, origin,
                        FrustumPlanes.permissive(), origin, 100.0f, section(10, 0, 0)),
                "outside the safe zone the shadow frustum test applies again");
    }

    @Test
    void shadowSectionVisibleSweepsAlongLightDirection() {
        // Shadow pose yaw/pitch 0 => light direction (0,0,1).
        CameraPose origin = new CameraPose(0.0, 0.0, 0.0, 0.0f, 0.0f);
        // Main frustum plane z - 100: section (0,0,0) reaches z=16, 84 short.
        FrustumPlanes main = singlePlaneFrustum(0.0f, 0.0f, 1.0f, -100.0f);
        assertFalse(TerrainCullStage.shadowSectionVisible(
                        ShadowCulling.DEFAULTS, FrustumPlanes.permissive(), origin,
                        main, origin, 0.0f, section(0, 0, 0)),
                "no sweep: a section that cannot reach the main view is culled");
        assertFalse(TerrainCullStage.shadowSectionVisible(
                        ShadowCulling.DEFAULTS, FrustumPlanes.permissive(), origin,
                        main, origin, 83.0f, section(0, 0, 0)),
                "sweep short of the main plane still culls");
        assertTrue(TerrainCullStage.shadowSectionVisible(
                        ShadowCulling.DEFAULTS, FrustumPlanes.permissive(), origin,
                        main, origin, 84.0f, section(0, 0, 0)),
                "sweep exactly reaching the main plane keeps the section");
        assertTrue(TerrainCullStage.shadowSectionVisible(
                        ShadowCulling.DEFAULTS, FrustumPlanes.permissive(), origin,
                        main, origin, 200.0f, section(0, 0, 0)));
        assertTrue(TerrainCullStage.shadowSectionVisible(
                        ShadowCulling.DEFAULTS, FrustumPlanes.permissive(), origin,
                        null, null, 0.0f, section(0, 0, 0)),
                "with no main view to test against the section is kept");
        assertFalse(TerrainCullStage.shadowSectionVisible(
                        ShadowCulling.DEFAULTS, FrustumPlanes.permissive(), origin,
                        main, origin, -50.0f, section(0, 0, 0)),
                "a negative shadow distance sweeps nowhere");
    }

    @Test
    void hotPathOptimizationsAreWiredInSource() throws IOException {
        String executor = readSource(PACK_EXECUTOR);
        assertTrue(executor.contains("windowDrawTemplate(slot, stageSlice)"),
                "nextWindowDraw must copy from a per-frame slice template instead of per-draw map lookups");
        assertTrue(executor.contains("boolean sameTexture = set0Same && diffWindowTexValid"),
                "bindWindowDrawSets must skip resolveMaterialWrites on consecutive identical textures");
        assertTrue(executor.contains("terrainPipelines.get(key)") && executor.contains("fullscreenPipelines.get(key)"),
                "terrain and fullscreen passes must cache pipelines by primitive format key");

        String recorder = readSource(LANE2_RECORDER);
        assertTrue(recorder.contains("VK10.nvkCmdPushConstants("),
                "BatchDrawSink and direct twin draws must push constants without DirectByteBuffer allocation");
        assertTrue(recorder.contains("facet$viewportScissorRectInto(viewport, clip, clipEnabled, areaWidth, areaHeight,"),
                "facet$setGroupViewport must reuse viewportRectScratch");

        String drawStage = readSource(TERRAIN_DRAW);
        int gateIdx = drawStage.indexOf("TerrainCullStage.sectionWithinDistance(pose, desc, gate)");
        int shadowIdx = drawStage.indexOf("TerrainCullStage.shadowSectionVisible(");
        assertTrue(gateIdx > 0 && shadowIdx > 0 && gateIdx < shadowIdx,
                "cheap distance gate must run before shadowSectionVisible");
    }
}
