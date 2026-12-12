package org.soutalab.facet.forge.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.forge.VanillaOrientCameraFixture;

/**
 * The terrain draw's camera contract. The backend
 * ({@code VulkanBackendAdapter.facet$lane1PrepareFrame}) strips the model-view
 * translation and re-derives every terrain vertex position from the pose the
 * draw call hands it, so the pose must be the model-view's own effective
 * viewpoint - the world point the matrix maps to the view origin. The defect
 * history behind the contract: handing the feet position displaced the whole
 * terrain one eye height (+1.62, measured 2026-11-29) against everything drawn
 * through the matrices themselves (entities, the selection box); reconstructing
 * the viewpoint as eye-plus-nudge then left it exactly 0.05 behind the matrix's
 * viewpoint along the view axis (measured 2026-11-30). The reconstruction still
 * missed a third term it could not see at all: the third-person pullback, up to
 * four blocks and shortened by {@code EntityRenderer.orientCamera}'s internal
 * obstacle raycast, which displaced the terrain against Lane 2 by that amount
 * in third person (R2-6).
 * <p>
 * The pinned form therefore derives the viewpoint from the matrix itself
 * ({@code FacetTerrainDriver.viewpointFromModelView}): the matrix already
 * composes the eye height, the first-person nudge, the hurt/bobbing rotations
 * and the pullback, so the derivation returns all of them and the manual
 * eye-height addition and nudge advance are gone - keeping either would count
 * its term twice. These pins hold the arithmetic over the real
 * {@code orientCamera} stack ({@link VanillaOrientCameraFixture}: feet plus
 * the derived viewpoint is the exact eye, in first and third person, at the
 * world border), the degenerate cases (an unwritten or non-finite matrix
 * yields no viewpoint, so the caller keeps its fallback pose), and the wiring
 * (the mixin hands the driver the plain interpolated feet as that fallback,
 * the driver derives the pose from the matrix it already reads, and the
 * backend still pairs the pose with the translation-free matrix).
 * <p>
 * The synthetic {@code [R | -R * worldPos]} encodings this suite used before
 * T-1 are abolished: vanilla never builds a model view with a world
 * translation, and a derivation certified against that form was certified
 * for an input that never occurs - the exact blind spot the CS-1 family
 * lived in.
 * <p>
 * Structural pins (AGENTS.md: source-string grep only where the code's shape itself
 * is the contract): the mixin's feet-fallback hand-off, the driver's composition
 * text, and the backend's translation-stripping premise - all game/device-bound
 * seats. The execution tests drive the derivation (both forms, degenerate and
 * non-finite inputs), the draw seat's layer/backend gates, and resolve the banned
 * reconstruction helpers by reflection over the driver class.
 */
class TerrainDrawCameraEyeContractTest {

    private static final String MIXIN =
            "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalMixin.java";
    private static final String DRIVER =
            "forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java";
    private static final String ADAPTER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java";

    // The matrix arrives as floats, so expectations carry a float-storage tolerance.
    private static final double TOLERANCE = 1e-3;

    @Test
    void fixtureCasesComposeFeetPlusViewpointToTheExactEye() {
        // Every standard orientCamera case: the derived viewpoint, composed
        // with the feet the draw call carries, is the exact eye the stack
        // encodes - nudge, eye height, boom and all, at any world coordinate.
        for (VanillaOrientCameraFixture.Case camera : VanillaOrientCameraFixture.standardCases()) {
            float[] mv = VanillaOrientCameraFixture.modelView(camera).get(new float[16]);
            double[] viewpoint = FacetTerrainDriver.viewpointFromModelView(mv);
            Vector3d eye = VanillaOrientCameraFixture.expectedEye(camera);
            assertEquals(eye.x, camera.feetX() + viewpoint[0], TOLERANCE, camera.name() + " x");
            assertEquals(eye.y, camera.feetY() + viewpoint[1], TOLERANCE, camera.name() + " y");
            assertEquals(eye.z, camera.feetZ() + viewpoint[2], TOLERANCE, camera.name() + " z");
        }
    }

    @Test
    void zeroedModelViewMapsEyeRelativePointsLikeTheRawStackMapsFeetRelativePoints() {
        // The backend's pairing premise, numerically: with the translation
        // stripped (mvZero) and positions taken relative to the derived eye,
        // the matrix produces exactly what the raw stack produces from
        // feet-relative positions - so pairing the stripped matrix with the
        // eye pose displaces nothing.
        for (VanillaOrientCameraFixture.Case camera : VanillaOrientCameraFixture.standardCases()) {
            Matrix4f raw = VanillaOrientCameraFixture.modelView(camera);
            Matrix4f zeroed = new Matrix4f(raw).m30(0.0f).m31(0.0f).m32(0.0f);
            Vector3d feet = new Vector3d(camera.feetX(), camera.feetY(), camera.feetZ());
            Vector3d eye = VanillaOrientCameraFixture.expectedEye(camera);
            Vector3f forward = new Matrix4f(raw).invert()
                    .transformDirection(new Vector3f(0.0f, 0.0f, -1.0f));
            Vector3d world = new Vector3d(eye)
                    .add(new Vector3d(forward).mul(20.0))
                    .add(3.0, -2.0, 5.0);
            Vector3f viaZeroed = zeroed.transformPosition(new Vector3f(
                    (float) (world.x - eye.x), (float) (world.y - eye.y), (float) (world.z - eye.z)));
            Vector3f viaRaw = raw.transformPosition(new Vector3f(
                    (float) (world.x - feet.x), (float) (world.y - feet.y), (float) (world.z - feet.z)));
            assertEquals(viaRaw.x, viaZeroed.x, TOLERANCE, camera.name() + " x");
            assertEquals(viaRaw.y, viaZeroed.y, TOLERANCE, camera.name() + " y");
            assertEquals(viaRaw.z, viaZeroed.z, TOLERANCE, camera.name() + " z");
        }
    }

    @Test
    void anUnwrittenMatrixYieldsNoViewpoint() {
        assertNull(FacetTerrainDriver.viewpointFromModelView(new float[16]),
                "an all-zero matrix was never written: no viewpoint, the caller falls back");
    }

    @Test
    void aNonFiniteMatrixYieldsNoViewpoint() {
        float[] mv = VanillaOrientCameraFixture
                .modelView(VanillaOrientCameraFixture.standardCases().get(0))
                .get(new float[16]);
        mv[12] = Float.NaN;
        assertNull(FacetTerrainDriver.viewpointFromModelView(mv));
    }

    @Test
    void theMixinHandsTheDriverThePlainFeetFallback() throws Exception {
        String mixin = Files.readString(findRepoFile(MIXIN, "../" + MIXIN));
        assertTrue(mixin.contains("this.renderer.drawChunkLayer(blockLayerIn, d3, d4, d5);"),
                "renderBlockLayer hands the draw the interpolated feet position, which "
                        + "the driver keeps only as the fallback pose");
        assertFalse(mixin.contains("interpolatedEyeY"),
                "the manual eye-height addition is removed: the matrix carries the term");
        assertFalse(mixin.contains("effectiveCameraOrigin"),
                "the manual nudge advance is removed: the matrix carries the term");
    }

    @Test
    void theDriverComposesFeetPlusModelViewOffset() throws Exception {
        String driver = Files.readString(findRepoFile(DRIVER, "../" + DRIVER));
        assertTrue(driver.contains("viewpointFromModelView(modelView"),
                "drawChunkLayer derives the feet-relative offset from the model-view it already reads");
        assertTrue(driver.contains("cameraX + viewpoint[0]")
                        && driver.contains("cameraY + viewpoint[1]")
                        && driver.contains("cameraZ + viewpoint[2]"),
                "vanilla ActiveRenderInfo.MODELVIEW carries no world translation, so drawChunkLayer "
                        + "must compose feet + offset rather than replacing feet with the near-origin offset");
        assertFalse(driver.contains("effectiveCameraOrigin"),
                "the reconstruction helper is gone from the driver");
        assertFalse(driver.contains("interpolatedEyeY"),
                "the eye-height helper is gone from the driver");
    }

    @Test
    void theBackendStillPairsThePoseWithTheTranslationFreeMatrix() throws Exception {
        String adapter = Files.readString(findRepoFile(ADAPTER, "../" + ADAPTER));
        assertTrue(adapter.contains("mvZero.m31(0.0f)"),
                "the premise of the camera contract: the backend zeroes the model-view translation");
        assertTrue(adapter.contains("CameraPose(cameraX, cameraY, cameraZ"),
                "the premise of the camera contract: the frame pose is built from the draw "
                        + "call's camera arguments, so those arguments must carry the "
                        + "effective viewpoint");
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

    // ------------------------------------------------------------------
    // Execution counterparts of the structural pins above (#451 conversion)

    @Test
    void theOutArrayFormLeavesTheFallbackUntouchedOnDegenerateInput() {
        // drawChunkLayer's seat form: a false return must not scribble over
        // the caller's scratch, or the fallback pose would be half-derived.
        double[] out = {1.0, 2.0, 3.0};
        assertFalse(FacetTerrainDriver.viewpointFromModelView(new float[16], out),
                "an unwritten matrix yields no viewpoint");
        assertEquals(1.0, out[0], 0.0);
        assertEquals(2.0, out[1], 0.0);
        assertEquals(3.0, out[2], 0.0);
        float[] scaled = VanillaOrientCameraFixture
                .modelView(VanillaOrientCameraFixture.standardCases().get(0))
                .get(new float[16]);
        scaled[0] *= 4.0f;
        scaled[1] *= 4.0f;
        scaled[2] *= 4.0f;
        assertFalse(FacetTerrainDriver.viewpointFromModelView(scaled, out),
                "a non-rigid first column is rejected, not derived from");
        float[] infinite = VanillaOrientCameraFixture
                .modelView(VanillaOrientCameraFixture.standardCases().get(0))
                .get(new float[16]);
        infinite[13] = Float.POSITIVE_INFINITY;
        assertNull(FacetTerrainDriver.viewpointFromModelView(infinite),
                "a non-finite translation yields no viewpoint");
    }

    @Test
    void theOutArrayFormAgreesWithTheAllocatingForm() {
        for (VanillaOrientCameraFixture.Case camera
                : VanillaOrientCameraFixture.standardCases()) {
            float[] mv = VanillaOrientCameraFixture.modelView(camera).get(new float[16]);
            double[] allocated = FacetTerrainDriver.viewpointFromModelView(mv);
            double[] out = new double[3];
            assertTrue(FacetTerrainDriver.viewpointFromModelView(mv, out), camera.name());
            assertEquals(allocated[0], out[0], 0.0, camera.name() + " x");
            assertEquals(allocated[1], out[1], 0.0, camera.name() + " y");
            assertEquals(allocated[2], out[2], 0.0, camera.name() + " z");
        }
    }

    @Test
    void cutoutAndBackendlessDrawsIssueNothing() {
        // The draw seat's gates, executed: CUTOUT is the duplicate vanilla
        // call and must not draw even with a backend installed, and a mapped
        // layer with no backend is a silent no-op (vanilla keeps drawing).
        java.util.List<Integer> draws = new java.util.ArrayList<>();
        org.soutalab.facet.vulkan.FacetBackend recording =
                new org.soutalab.facet.vulkan.FacetBackend() {
                    @Override
                    public String getName() {
                        return "camera-eye-recording";
                    }

                    @Override
                    public void updateTimings() {
                    }

                    @Override
                    public String getTransferQueueDebugString() {
                        return "";
                    }

                    @Override
                    public void delete() {
                    }

                    @Override
                    public void facet$lane1DrawLayer(int layerOrdinal, float[] projection,
                            float[] modelView, double cameraX, double cameraY,
                            double cameraZ) {
                        draws.add(layerOrdinal);
                    }
                };
        org.soutalab.facet.vulkan.FacetBackend previous =
                org.soutalab.facet.vulkan.FacetBackends.current();
        FacetTerrainDriver driver = new FacetTerrainDriver();
        try {
            org.soutalab.facet.vulkan.FacetBackends.install(recording);
            driver.drawChunkLayer(net.minecraft.util.BlockRenderLayer.CUTOUT,
                    100.5, 64.0, -200.5);
            assertTrue(draws.isEmpty(),
                    "the CUTOUT call maps to no layer: cutout draws on CUTOUT_MIPPED only");
            org.soutalab.facet.vulkan.FacetBackends.install(null);
            driver.drawChunkLayer(net.minecraft.util.BlockRenderLayer.SOLID,
                    100.5, 64.0, -200.5);
            driver.drawChunkLayer(net.minecraft.util.BlockRenderLayer.TRANSLUCENT,
                    100.5, 64.0, -200.5);
            assertTrue(draws.isEmpty(), "no backend: nothing is issued");
        } finally {
            org.soutalab.facet.vulkan.FacetBackends.install(previous);
        }
    }

    @Test
    void theReconstructionHelpersAreGoneFromTheDriverClass() {
        // By class resolution, not source text: keeping either helper would
        // count its term twice against the matrix derivation.
        for (java.lang.reflect.Method method
                : FacetTerrainDriver.class.getDeclaredMethods()) {
            assertFalse(method.getName().equals("effectiveCameraOrigin"),
                    "the manual nudge advance is removed");
            assertFalse(method.getName().equals("interpolatedEyeY"),
                    "the manual eye-height addition is removed");
        }
    }

}
