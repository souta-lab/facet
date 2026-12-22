package org.soutalab.facet.vulkan.terrain.lane1;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.geometry.SectionDesc;
import org.soutalab.facet.core.shader.ShadowCulling;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the GPU compute absorption of the one unified shadow-culling
 * predicate (design ruling q-facet-v040-0119):
 * <ol>
 *   <li>{@link Lane1Shaders#SHADOW_CULL_COMPUTE} carries no mode/flag bits
 *       (I-1) and compiles cleanly to SPIR-V via shaderc.</li>
 *   <li>{@link ShadowCullGpuParams#pack} + {@link ShadowCullGpuParams#evaluatePacked}
 *       matches {@link TerrainCullStage#shadowSectionVisible} +
 *       {@link TerrainCullStage#sectionWithinDistance} across the full
 *       safe-zone / gate / shadow-distance grid and extreme world coords (I-2),
 *       including the safe-zone OR override behind the camera (I-3) and the
 *       no-main-view degradation (I-6).</li>
 *   <li>{@link TerrainDrawStage#recordShadowCullDispatch} dispatches GPU culling
 *       for every culling shape without falling back to CPU section iteration.</li>
 * </ol>
 */
class ShadowCullGpuParamsContractTest {

    private static MemorySegment newUbo() {
        return MemorySegment.ofBuffer(
                ByteBuffer.allocateDirect(ShadowCullGpuParams.UBO_BYTES).order(ByteOrder.LITTLE_ENDIAN));
    }

    private static FrustumPlanes box(float e) {
        return FrustumPlanes.of(new float[]{
                1, 0, 0, e, -1, 0, 0, e,
                0, 1, 0, e, 0, -1, 0, e,
                0, 0, 1, e, 0, 0, -1, e});
    }

    private static SectionDesc section(int x, int y, int z) {
        return new SectionDesc(x, y, z, 0, 0, 0, 0, 0, 0,
                SectionDesc.NO_AUXILIARY, SectionDesc.NO_MID_TEXCOORD);
    }

    private static boolean cpuReference(ShadowCulling culling,
                                        FrustumPlanes shadowFrustum, CameraPose shadowPose,
                                        FrustumPlanes mainFrustum, CameraPose mainPose,
                                        float shadowDistance, float gateDistance, SectionDesc desc) {
        ShadowCulling effective = culling != null ? culling : ShadowCulling.DEFAULTS;
        if (!TerrainCullStage.shadowSectionVisible(effective, shadowFrustum, shadowPose,
                mainFrustum, mainPose, shadowDistance, desc)) {
            return false;
        }
        return gateDistance < 0.0f || TerrainCullStage.sectionWithinDistance(mainPose != null ? mainPose : shadowPose, desc, gateDistance);
    }

    @Test
    void shadowCullComputeCompilesCleanlyToSpirv() {
        byte[] spirv = ModShaderCompiler.compileCompute(Lane1Shaders.SHADOW_CULL_COMPUTE);
        assertTrue(spirv.length >= 20 && (spirv.length % 4) == 0,
                "SHADOW_CULL_COMPUTE must compile to a valid SPIR-V word stream");
        int magic = ByteBuffer.wrap(spirv, 0, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
        assertEquals(0x07230203, magic, "SPIR-V magic number");
    }

    @Test
    void shadowCullComputeCarriesNoModeFlags() {
        // I-1: the unified shader has no mode/feature flag bits left.
        String shader = Lane1Shaders.SHADOW_CULL_COMPUTE;
        for (String flag : List.of("FLAG_FRUSTUM_ACTIVE", "FLAG_SAFE_ZONE", "FLAG_ADVANCED_SWEEP",
                "FLAG_DISTANCE_GATE", "FLAG_FACE_BUCKETS", "pc.flags")) {
            assertFalse(shader.contains(flag), "unified shader must not contain " + flag);
        }
        assertTrue(shader.contains("u.shadowCamFrac.w >= 0.0"), "distance gate is unconditional");
        assertTrue(shader.contains("u.mainCamFrac.w > 0.0"), "safe-zone bypass is unconditional");
        assertTrue(shader.contains("planesVisible(mn, mx, u.shadowPlanes)"));
        assertTrue(shader.contains("u.sweptMainPlanes"));
    }

    @Test
    void faceKeepMaskUsesLightTravelDirectionAndExcludesEdgeOnFaces() {
        assertEquals(0b000100, ShadowCullGpuParams.faceKeepMask(new CameraPose(0, 0, 0, 37, 90)));
        assertEquals(0b100101, ShadowCullGpuParams.faceKeepMask(new CameraPose(0, 0, 0, 45, 30)));
        assertEquals(0b010010, ShadowCullGpuParams.faceKeepMask(new CameraPose(0, 0, 0, -135, 0)));
        assertEquals(0b000001, ShadowCullGpuParams.faceKeepMask(new CameraPose(0, 0, 0, 90, 0)));
        assertEquals(0b010000, ShadowCullGpuParams.faceKeepMask(new CameraPose(0, 0, 0, 180, 0)));
    }

    @Test
    void faceRunsKeepSlabOffsetsAndCoalesceAdjacentGeometry() {
        int[] counts = {2, 3, 5, 7, 11, 13};
        assertEquals(List.of(new ShadowCullGpuParams.AxisRun(100, 41)),
                ShadowCullGpuParams.evaluateFaceRuns(0b111111, counts, 100));
        assertEquals(List.of(new ShadowCullGpuParams.AxisRun(100, 2),
                        new ShadowCullGpuParams.AxisRun(105, 5),
                        new ShadowCullGpuParams.AxisRun(117, 11)),
                ShadowCullGpuParams.evaluateFaceRuns(0b010101, counts, 100));
        assertEquals(List.of(), ShadowCullGpuParams.evaluateFaceRuns(0, counts, 100));
        assertEquals(List.of(new ShadowCullGpuParams.AxisRun(100, 7)),
                ShadowCullGpuParams.evaluateFaceRuns(0b010101, new int[]{2, 0, 5, 0, 0, 0}, 100));
    }

    @Test
    void packedPushConstantsCarryTheSharedMaskAndNoFlags() {
        CameraPose pose = new CameraPose(0, 0, 0, 45, 30);
        ShadowCullGpuParams.Packed packed =
                ShadowCullGpuParams.pack(newUbo(), null, box(64), pose, null, null, 160, -1);
        assertEquals(ShadowCullGpuParams.faceKeepMask(pose), packed.faceKeepMask());

        ByteBuffer push = packed.writePushConstants(ByteBuffer.allocate(ShadowCullGpuParams.PUSH_BYTES),
                29, 32768);
        assertEquals(ShadowCullGpuParams.PUSH_BYTES, push.remaining());
        assertEquals(29, push.getInt());
        assertEquals(32768, push.getInt());
        assertEquals(packed.faceKeepMask(), push.getInt());
        assertEquals(0, push.getInt(), "the fourth push word is reserved, not flags");
    }

    @Test
    void computeUsesThePackedMaskForBothAxisLayers() {
        String shader = Lane1Shaders.SHADOW_CULL_COMPUTE;
        assertTrue(shader.contains("binding = 5) readonly buffer FaceCounts"));
        assertTrue(shader.contains("emitAxisRuns(layer * 2u, slot, axisBase, layer * 6u,"));
        assertTrue(shader.contains("faceCounts[slot * 12u + faceBase + face]"));
        assertTrue(shader.contains("(pc.faceKeepMask & (1u << face)) != 0u"));
    }

    @Test
    void allShapesAndGatesMatchCpuReferenceAcrossGridAndExtremeWorldCoords() {
        CameraPose[] posePairs = {
                new CameraPose(0.0, 64.0, 0.0, -90.0f, 0.0f),
                new CameraPose(12.375, 70.25, -45.625, 35.0f, -22.5f),
                // Near world border: tests CameraSection integer/fraction split precision.
                new CameraPose(1_000_005.25, 80.5, -2_000_011.75, 132.0f, 5.0f),
                // Nearly horizontal (low sun) & straight-down sun.
                new CameraPose(-128.1, 64.0, 256.9, 180.0f, -1.0f),
                new CameraPose(0.0, 128.0, 0.0, 0.0f, -89.5f)
        };
        ShadowCulling[] cullings = {
                null,
                ShadowCulling.DEFAULTS,
                new ShadowCulling(0.0f),
                new ShadowCulling(32.0f),
                new ShadowCulling(64.0f),
                new ShadowCulling(120.0f)
        };
        float[] gates = {-1.0f, 0.0f, 40.0f, 110.0f};
        float[] shadowDistances = {0.0f, 160.0f};

        MemorySegment ubo = newUbo();
        FrustumPlanes shadowFrustum = box(64.0f);
        FrustumPlanes mainFrustum = box(32.0f);

        for (CameraPose shadowPose : posePairs) {
            CameraPose mainPose = new CameraPose(
                    shadowPose.x() + 7.5, shadowPose.y() - 3.25, shadowPose.z() + 4.125,
                    shadowPose.yawDegrees(), shadowPose.pitchDegrees());
            int baseSx = (int) Math.floor(shadowPose.x() / 16.0);
            int baseSy = (int) Math.floor(shadowPose.y() / 16.0);
            int baseSz = (int) Math.floor(shadowPose.z() / 16.0);

            List<SectionDesc> sections = new ArrayList<>();
            for (int dx = -6; dx <= 6; dx += 2) {
                for (int dy = -2; dy <= 2; dy += 2) {
                    for (int dz = -6; dz <= 6; dz += 2) {
                        sections.add(section(baseSx + dx, baseSy + dy, baseSz + dz));
                    }
                }
            }

            for (ShadowCulling culling : cullings) {
                for (float gate : gates) {
                    for (float shadowDist : shadowDistances) {
                        ShadowCullGpuParams.pack(ubo, culling, shadowFrustum, shadowPose,
                                mainFrustum, mainPose, shadowDist, gate);
                        for (SectionDesc desc : sections) {
                            boolean cpu = cpuReference(culling, shadowFrustum, shadowPose,
                                    mainFrustum, mainPose, shadowDist, gate, desc);
                            boolean gpu = ShadowCullGpuParams.evaluatePacked(ubo, desc);
                            assertEquals(cpu, gpu, () -> "mismatch for culling=" + culling
                                    + " gate=" + gate + " shadowDist=" + shadowDist
                                    + " pose=" + shadowPose + " desc=" + desc);
                        }
                    }
                }
            }
        }
    }

    @Test
    void distanceGateMeasuresFromTheMainCameraNotTheShadowCamera() {
        // shadowDistanceRenderMul culls geometry outside
        // shadowDistance * mul blocks from the camera (the main pose), not
        // from the shadow camera, which the feeder retreats 100 blocks
        // along the light direction. Complementary Unbound declares
        // shadowDistanceRenderMul = 1.0, so the retreat must not eat the
        // far half of its shadow range (or, at a short shadow distance,
        // the terrain around the player).
        MemorySegment ubo = newUbo();
        CameraPose mainPose = new CameraPose(0, 64, 0, 0.0f, 0.0f);
        // Shadow camera retreated 100 blocks in -x from the player.
        CameraPose shadowPose = new CameraPose(-100, 64, 0, -90.0f, 0.0f);
        float gate = 192.0f;
        // Centre x=184: inside the gate from the main camera, 284 from the
        // shadow camera. Centre x=-200: inside the gate from the shadow
        // camera (100), outside it from the main camera.
        SectionDesc farSide = section(11, 4, 0);
        SectionDesc nearSide = section(-13, 4, 0);

        ShadowCullGpuParams.pack(ubo, ShadowCulling.DEFAULTS, box(1000), shadowPose,
                box(1000), mainPose, 192.0f, gate);
        assertTrue(ShadowCullGpuParams.evaluatePacked(ubo, farSide),
                "GPU: a caster inside the gate from the camera is kept");
        assertFalse(ShadowCullGpuParams.evaluatePacked(ubo, nearSide),
                "GPU: a caster outside the gate from the camera is culled");
        assertTrue(cpuReference(ShadowCulling.DEFAULTS, box(1000), shadowPose,
                box(1000), mainPose, 192.0f, gate, farSide));
        assertFalse(cpuReference(ShadowCulling.DEFAULTS, box(1000), shadowPose,
                box(1000), mainPose, 192.0f, gate, nearSide));
    }

    @Test
    void safeZoneOverridesTheSweepBehindTheCameraOnGpuAndCpu() {
        // I-3 regression: the section is inside the shadow frustum but
        // down-light of the main view (the sweep culls it); a safe zone
        // covering it keeps it on both seats, a smaller radius does not.
        MemorySegment ubo = newUbo();
        CameraPose shadowPose = new CameraPose(0, 0, 0, -90.0f, 0.0f);
        CameraPose mainPose = new CameraPose(0, 0, 0, 0.0f, 0.0f);
        SectionDesc behind = section(5, 0, 0);

        ShadowCullGpuParams.pack(ubo, new ShadowCulling(100.0f), box(1000), shadowPose,
                box(10), mainPose, 200.0f, -1.0f);
        assertTrue(ShadowCullGpuParams.evaluatePacked(ubo, behind),
                "GPU: inside the safe zone the section is kept behind the camera");
        assertTrue(cpuReference(new ShadowCulling(100.0f), box(1000), shadowPose,
                box(10), mainPose, 200.0f, -1.0f, behind));

        ShadowCullGpuParams.pack(ubo, new ShadowCulling(10.0f), box(1000), shadowPose,
                box(10), mainPose, 200.0f, -1.0f);
        assertFalse(ShadowCullGpuParams.evaluatePacked(ubo, behind),
                "GPU: outside the safe zone radius the sweep culls it");
        assertFalse(cpuReference(new ShadowCulling(10.0f), box(1000), shadowPose,
                box(10), mainPose, 200.0f, -1.0f, behind));
    }

    @Test
    void tinySafeZoneRadiusStillBypassesOnGpuAndCpu() {
        // voxelDistance accepts any non-negative finite radius; squaring a
        // tiny one (1e-25) underflows to 0.0f, which the packed form reads
        // as bypass-off, while the CPU predicate still keeps the section
        // containing the player. The packed square must stay positive for
        // every armed radius.
        MemorySegment ubo = newUbo();
        CameraPose shadowPose = new CameraPose(0, 0, 0, -90.0f, 0.0f);
        CameraPose mainPose = new CameraPose(0, 0, 0, 0.0f, 0.0f);
        SectionDesc containing = section(0, 0, 0);
        ShadowCulling tiny = new ShadowCulling(1.0e-25f);

        ShadowCullGpuParams.pack(ubo, tiny, box(-100.0f), shadowPose,
                box(1000), mainPose, 200.0f, -1.0f);
        assertTrue(cpuReference(tiny, box(-100.0f), shadowPose,
                box(1000), mainPose, 200.0f, -1.0f, containing),
                "CPU: the safe zone keeps the section containing the player");
        assertTrue(ShadowCullGpuParams.evaluatePacked(ubo, containing),
                "GPU: a tiny safe-zone radius must not underflow to bypass-off");
    }

    @Test
    void nullMainViewDegradesToShadowFrustumAlone() {
        // I-6: no main view -> permissive swept planes are packed, the safe
        // zone stays disarmed without a main pose, and nothing throws.
        MemorySegment ubo = newUbo();
        CameraPose shadowPose = new CameraPose(0, 64, 0, -90.0f, 0.0f);
        FrustumPlanes shadowFrustum = box(20.0f);
        SectionDesc inside = section(0, 4, 0);
        SectionDesc outside = section(10, 4, 0);

        assertDoesNotThrow(() -> ShadowCullGpuParams.pack(ubo, ShadowCulling.DEFAULTS,
                shadowFrustum, shadowPose, null, null, 160.0f, -1.0f));
        for (int p = 0; p < FrustumPlanes.PLANE_COUNT; p++) {
            long base = 96L + p * 16L;
            assertEquals(0.0f, ubo.get(ValueLayout.JAVA_FLOAT, base));
            assertEquals(0.0f, ubo.get(ValueLayout.JAVA_FLOAT, base + 4L));
            assertEquals(0.0f, ubo.get(ValueLayout.JAVA_FLOAT, base + 8L));
            assertEquals(1.0f, ubo.get(ValueLayout.JAVA_FLOAT, base + 12L),
                    "swept plane " + p + " must be permissive without a main view");
        }
        assertTrue(ShadowCullGpuParams.evaluatePacked(ubo, inside));
        assertFalse(ShadowCullGpuParams.evaluatePacked(ubo, outside));

        ShadowCullGpuParams.pack(ubo, new ShadowCulling(200.0f), shadowFrustum, shadowPose,
                null, null, 160.0f, -1.0f);
        assertEquals(0.0f, ubo.get(ValueLayout.JAVA_FLOAT, 240L + 12L),
                "without a main pose no safe zone is invented");
        assertTrue(ShadowCullGpuParams.evaluatePacked(ubo, inside));
        assertFalse(ShadowCullGpuParams.evaluatePacked(ubo, outside));
    }

    @Test
    void randomizedPerspectiveFrustumSweepMatchesCpu() {
        Random rng = new Random(42L);
        MemorySegment ubo = newUbo();
        Matrix4f proj = new Matrix4f().perspective((float) Math.toRadians(70.0), 16.0f / 9.0f, 0.05f, 256.0f);
        Matrix4f view = new Matrix4f().rotateX((float) Math.toRadians(15.0)).rotateY((float) Math.toRadians(40.0));
        CameraPose mainPose = new CameraPose(1024.3, 72.6, -512.8, 40.0f, 15.0f);
        FrustumPlanes mainFrustum = FrustumExtractor.extract(
                mainPose, proj.get(new float[16]), view.get(new float[16]),
                FrustumExtractor.DepthConvention.OPENGL_NEG_ONE_TO_ONE).planes();
        FrustumPlanes shadowFrustum = box(256.0f);
        CameraPose shadowPose = new CameraPose(1024.3, 72.6, -512.8, -65.0f, -38.0f);

        ShadowCullGpuParams.pack(ubo, ShadowCulling.DEFAULTS, shadowFrustum, shadowPose,
                mainFrustum, mainPose, 192.0f, 140.0f);
        int kept = 0;
        int culled = 0;
        for (int i = 0; i < 400; i++) {
            int sx = 64 + rng.nextInt(33) - 16;
            int sy = 4 + rng.nextInt(13) - 6;
            int sz = -32 + rng.nextInt(33) - 16;
            SectionDesc desc = section(sx, sy, sz);
            boolean cpu = cpuReference(ShadowCulling.DEFAULTS, shadowFrustum, shadowPose,
                    mainFrustum, mainPose, 192.0f, 140.0f, desc);
            boolean gpu = ShadowCullGpuParams.evaluatePacked(ubo, desc);
            assertEquals(cpu, gpu, "mismatch at section (" + sx + "," + sy + "," + sz + ")");
            if (gpu) kept++; else culled++;
        }
        assertTrue(kept > 0 && culled > 0, "test must exercise both kept (" + kept + ") and culled (" + culled + ")");
    }

    @Test
    void terrainDrawStageDispatchesGpuShadowCullForAllShapesAndGates() {
        TerrainSectionStore store = new TerrainSectionStore(
                new HostSlabSpace(1 << 20),
                new HostSlabSpace(1 << 20),
                new HostSlabSpace(1 << 20));
        TerrainWorld world = new TerrainWorld(store);
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world),
                (stream, kind, packed, offset, count) -> {});
        AtomicInteger dispatches = new AtomicInteger();
        stage.setShadowCullDispatcher((cmd, slot) -> {
            dispatches.incrementAndGet();
            stage.armShadowIndirect(world.shadowFrameId());
        });

        CameraPose pose = new CameraPose(0, 64, 0, -90, 0);
        FrustumPlanes frustum = box(64.0f);
        ShadowCulling[] cullings = {
                ShadowCulling.DEFAULTS,
                new ShadowCulling(0.0f),
                new ShadowCulling(96.0f),
                new ShadowCulling(32.0f)
        };
        long frameId = 1L;
        for (ShadowCulling culling : cullings) {
            for (float gate : new float[]{-1.0f, 80.0f}) {
                stage.prepareMainView(pose, frustum, frameId);
                stage.prepareShadowView(pose, frustum, 160.0f, frameId);
                stage.prepareShadowDistanceGate(gate);
                stage.prepareShadowCulling(culling);
                int before = dispatches.get();
                stage.recordShadowCullDispatch(1234L, 0);
                assertEquals(before + 1, dispatches.get(),
                        "GPU shadow cull must dispatch for culling=" + culling + " gate=" + gate);
                assertTrue(stage.shadowIndirectArmed(frameId),
                        "shadow indirect must stay armed for culling=" + culling + " gate=" + gate);
                assertEquals(gate, stage.shadowGateDistance());
                frameId++;
            }
        }
    }

    @Test
    void silhouettePlanesCullLateralWedgeOutsideExtrudedMainFrustum() {
        // Main frustum is the [-16, 16]^3 box; light travels diagonally along (+1, -1, 0) / sqrt(2)
        // (yaw = -90, pitch = 45 -> dir = (+0.707, -0.707, 0)).
        // The 6 naive swept planes shift -x by +141 and +y by +141, expanding the swept box to
        // [-157, 16] x [-16, 157] x [-16, 16] — which includes the corner (-140, 0, 0).
        // However, a ray from (-140, 0, 0) along (+0.707, -0.707, 0) goes to (-140 + s, -s, 0):
        // by the time x reaches -16 (s = 124), y is -124 (far below -16!), so it can NEVER cast
        // a shadow into [-16, 16]^3. The silhouette plane x + y + 32 >= 0 slices off this wedge.
        CameraPose mainPose = new CameraPose(0, 0, 0, 0.0f, 0.0f);
        CameraPose shadowPose = new CameraPose(0, 0, 0, -90.0f, 45.0f);
        FrustumPlanes mainFrustum = box(16.0f);
        FrustumPlanes shadowFrustum = box(512.0f);
        float shadowDist = 200.0f;

        SectionDesc lateralWedge = section(-9, 0, 0); // [-144, -128] x [0, 16] x [0, 16]
        SectionDesc validCaster = section(-6, 5, 0);  // [-96, -80] x [80, 96] x [0, 16] -> hits origin

        MemorySegment ubo = newUbo();
        ShadowCullGpuParams.pack(ubo, ShadowCulling.DEFAULTS, shadowFrustum, shadowPose,
                mainFrustum, mainPose, shadowDist, -1.0f);

        assertFalse(TerrainCullStage.shadowSectionVisible(ShadowCulling.DEFAULTS,
                        shadowFrustum, shadowPose, mainFrustum, mainPose, shadowDist, lateralWedge),
                "CPU must cull lateral-wedge section outside the exact extruded shadow hull");
        assertFalse(ShadowCullGpuParams.evaluatePacked(ubo, lateralWedge),
                "GPU must cull lateral-wedge section outside the exact extruded shadow hull");

        double yaw = Math.toRadians(shadowPose.yawDegrees());
        double pitch = Math.toRadians(shadowPose.pitchDegrees());
        double[] sweepTable = TerrainCullStage.shadowPlaneSweep(mainFrustum,
                -Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch),
                shadowDist, null);
        assertFalse(TerrainCullStage.shadowSectionVisible(ShadowCulling.DEFAULTS,
                        shadowFrustum, shadowPose, sweepTable, mainPose, lateralWedge),
                "Hoisted CPU sweep table must cull lateral-wedge section identically");

        assertTrue(TerrainCullStage.shadowSectionVisible(ShadowCulling.DEFAULTS,
                        shadowFrustum, shadowPose, mainFrustum, mainPose, shadowDist, validCaster),
                "CPU must keep valid diagonal shadow caster");
        assertTrue(ShadowCullGpuParams.evaluatePacked(ubo, validCaster),
                "GPU must keep valid diagonal shadow caster");
        assertTrue(TerrainCullStage.shadowSectionVisible(ShadowCulling.DEFAULTS,
                        shadowFrustum, shadowPose, sweepTable, mainPose, validCaster),
                "Hoisted CPU sweep table must keep valid diagonal shadow caster");
    }

    @Test
    void silhouettePlanesNeverCullAnyValidShadowCaster() {
        Random rng = new Random(1337L);
        MemorySegment ubo = newUbo();
        Matrix4f proj = new Matrix4f().perspective((float) Math.toRadians(70.0), 16.0f / 9.0f, 0.05f, 256.0f);
        Matrix4f view = new Matrix4f().rotateX((float) Math.toRadians(12.0)).rotateY((float) Math.toRadians(35.0));
        Matrix4f invVp = new Matrix4f(proj).mul(view).invert();
        CameraPose mainPose = new CameraPose(512.4, 70.2, -256.8, 35.0f, 12.0f);
        FrustumPlanes mainFrustum = FrustumExtractor.extract(
                mainPose, proj.get(new float[16]), view.get(new float[16]),
                FrustumExtractor.DepthConvention.OPENGL_NEG_ONE_TO_ONE).planes();
        FrustumPlanes shadowFrustum = box(512.0f);
        float shadowDist = 192.0f;

        float[][] sunAngles = {
                {-65.0f, 38.0f},
                {115.0f, 22.0f},
                {-15.0f, 65.0f},
                {180.0f, 10.0f}
        };
        org.joml.Vector4f ndc = new org.joml.Vector4f();
        for (float[] sun : sunAngles) {
            CameraPose shadowPose = new CameraPose(mainPose.x(), mainPose.y(), mainPose.z(), sun[0], sun[1]);
            double yaw = Math.toRadians(sun[0]);
            double pitch = Math.toRadians(sun[1]);
            double dirX = -Math.sin(yaw) * Math.cos(pitch);
            double dirY = -Math.sin(pitch);
            double dirZ = Math.cos(yaw) * Math.cos(pitch);
            ShadowCullGpuParams.pack(ubo, ShadowCulling.DEFAULTS, shadowFrustum, shadowPose,
                    mainFrustum, mainPose, shadowDist, -1.0f);
            double[] sweepTable = TerrainCullStage.shadowPlaneSweep(
                    mainFrustum, dirX, dirY, dirZ, shadowDist, null);

            for (int i = 0; i < 500; i++) {
                // Sample a random point strictly inside the main camera frustum in NDC [-0.99, 0.99]^3
                float nx = (rng.nextFloat() * 2.0f - 1.0f) * 0.99f;
                float ny = (rng.nextFloat() * 2.0f - 1.0f) * 0.99f;
                float nz = (rng.nextFloat() * 2.0f - 1.0f) * 0.99f;
                ndc.set(nx, ny, nz, 1.0f).mul(invVp);
                double px = ndc.x / ndc.w;
                double py = ndc.y / ndc.w;
                double pz = ndc.z / ndc.w;
                // Step backward along -lightDir by a random distance t in [0, shadowDist]
                double t = rng.nextDouble() * shadowDist;
                double qx = px - t * dirX;
                double qy = py - t * dirY;
                double qz = pz - t * dirZ;
                if (Math.abs(qx) > 480.0 || Math.abs(qy) > 480.0 || Math.abs(qz) > 480.0) {
                    continue;
                }
                int sx = (int) Math.floor((mainPose.x() + qx) / 16.0);
                int sy = (int) Math.floor((mainPose.y() + qy) / 16.0);
                int sz = (int) Math.floor((mainPose.z() + qz) / 16.0);
                SectionDesc desc = section(sx, sy, sz);
                assertTrue(TerrainCullStage.shadowSectionVisible(ShadowCulling.DEFAULTS,
                                shadowFrustum, shadowPose, mainFrustum, mainPose, shadowDist, desc),
                        "CPU must never cull a valid shadow caster");
                assertTrue(TerrainCullStage.shadowSectionVisible(ShadowCulling.DEFAULTS,
                                shadowFrustum, shadowPose, sweepTable, mainPose, desc),
                        "Hoisted CPU must never cull a valid shadow caster");
                assertTrue(ShadowCullGpuParams.evaluatePacked(ubo, desc),
                        "GPU must never cull a valid shadow caster");
            }
        }
    }
}
