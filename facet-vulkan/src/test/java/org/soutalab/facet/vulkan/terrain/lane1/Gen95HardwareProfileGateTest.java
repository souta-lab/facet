package org.soutalab.facet.vulkan.terrain.lane1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK10;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

/**
 * PC-5 and the hardware gate of the two-stage GPU cull (final-form Step 6): the cull arms
 * only when its whole probe chain is on AND the device is not an integrated GPU. On
 * Gen9.5-class integrated parts the two-tier CPU region walk is the primary design and no
 * compute cull path - this one included - is ever armed there; the gate is a resolver of
 * its own and never rewrites the K3 gpuCull / hiZ resolution. The two new shaders must
 * also stay out of the flat and PR-4 programs and compile through the production shaderc
 * route. The indirect-dispatch seat in the frontend needs a live frame and is
 * structural, documented here per AGENTS.md; the probe flags, gate and CPU
 * two-tier walk are executed below.
 */
final class Gen95HardwareProfileGateTest {

    @Test
    void twoStageArmsOnlyForDiscreteClassDevicesWithTheWholeChainOn() {
        int discrete = VK10.VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU;
        int integrated = VK10.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU;
        assertTrue(Lane1TerrainFrontend.facet$twoStageCullArmed(true, true, true, discrete));
        assertFalse(Lane1TerrainFrontend.facet$twoStageCullArmed(true, true, true, integrated),
                "PC-5: an integrated GPU never arms the two-stage compute cull");
        assertFalse(Lane1TerrainFrontend.facet$twoStageCullArmed(false, true, true, discrete),
                "the region hierarchy is required");
        assertFalse(Lane1TerrainFrontend.facet$twoStageCullArmed(true, false, true, discrete),
                "the two-stage probe is required");
        assertFalse(Lane1TerrainFrontend.facet$twoStageCullArmed(true, true, false, discrete),
                "the logical-region layout is required");
        assertFalse(Lane1TerrainFrontend.facet$twoStageCullArmed(false, false, false, integrated));
    }

    @Test
    void twoStagePiecesStayOutOfTheFlatAndPr4Programs() {
        assertFalse(Lane1Shaders.CULL_COMPUTE.contains("survivorData"));
        assertFalse(Lane1Shaders.CULL_COMPUTE.contains("dispatchArgs"));
        assertFalse(Lane1Shaders.CULL_COMPUTE_REGIONS.contains("survivorData"),
                "the PR-4 variant keeps the pre-test form; the remap is two-stage only");
        assertFalse(Lane1Shaders.SHADOW_CULL_COMPUTE_REGIONS.contains("survivorData"),
                "the shadow cull keeps the PR-4 form under Step 6");
        assertTrue(Lane1Shaders.CULL_COMPUTE_TWO_STAGE.contains(
                "layout(std430, set = 0, binding = 10) readonly buffer SurvivorData { uint survivorData[]; };"));
        assertTrue(Lane1Shaders.CULL_COMPUTE_TWO_STAGE.contains(
                "slot = (survivorData[blockOrdinal + 1u] << 8u) | (slot & 255u);"));
        assertTrue(Lane1Shaders.REGION_CULL_COMPUTE.contains(
                "layout(std430, set = 0, binding = 2) buffer DispatchArgs { uint dispatchArgs[3]; };"));
        assertTrue(Lane1Shaders.REGION_CULL_COMPUTE.contains("atomicAdd(dispatchArgs[0], 4u)"));
        assertTrue(Lane1Shaders.REGION_CULL_COMPUTE.contains(
                "if (!frustumVisible(rMn - 1.0, rMn + vec3(129.0, 65.0, 129.0))) return;"),
                "stage 1 tests the region AABB with the PR-4 pre-test's exact formula");
    }

    @Test
    void twoStageShadersCompileThroughTheProductionShadercRoute() {
        assertTrue(ModShaderCompiler.available(),
                "shaderc must be available in test runtime: " + ModShaderCompiler.unavailableReason());
        assertSpirvMagic(ModShaderCompiler.compileCompute(Lane1Shaders.REGION_CULL_COMPUTE),
                "REGION_CULL_COMPUTE");
        assertSpirvMagic(ModShaderCompiler.compileCompute(Lane1Shaders.CULL_COMPUTE_TWO_STAGE),
                "CULL_COMPUTE_TWO_STAGE");
    }

    private static void assertSpirvMagic(byte[] spirv, String program) {
        ByteBuffer code = ByteBuffer.wrap(spirv).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(0x07230203, code.getInt(0), program + " carries the SPIR-V magic word");
    }

    @Test
    void probeSeatsAndGateWiringStayInPlace() {
        // The redesign probes are settled constants, not runtime probe reads.
        assertTrue(TerrainSectionStore.REGION_HIERARCHY,
                "the store picks the arena ledger behind the hierarchy flag");
        assertTrue(TerrainSectionStore.LOGICAL_REGIONS);
        int discrete = VK10.VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU;
        int integrated = VK10.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU;
        assertTrue(Lane1TerrainFrontend.facet$twoStageCullArmed(
                TerrainSectionStore.REGION_HIERARCHY, true,
                TerrainSectionStore.LOGICAL_REGIONS, discrete));
        assertFalse(Lane1TerrainFrontend.facet$twoStageCullArmed(
                TerrainSectionStore.REGION_HIERARCHY, true,
                TerrainSectionStore.LOGICAL_REGIONS, integrated),
                "Gen9.5-class integrated parts never arm the two-stage cull");

        // The Gen9.5 primary path: the CPU two-tier walk keeps the camera's region.
        CameraPose pose = new CameraPose(100.0, 64.0, -50.0, 0.0f, 0.0f);
        float[] c = new float[FrustumPlanes.FLOAT_COUNT];
        c[0] = 1.0f;
        c[3] = 96.0f;
        c[4] = -1.0f;
        c[7] = 96.0f;
        c[9] = 1.0f;
        c[11] = 96.0f;
        c[12] = -1.0f;
        c[15] = 96.0f;
        c[18] = 1.0f;
        c[19] = 96.0f;
        c[20] = -1.0f;
        c[23] = 96.0f;
        FrustumPlanes frustum = FrustumPlanes.of(c);
        int camSX = (int) Math.floor(pose.x() / 16.0);
        int camSY = (int) Math.floor(pose.y() / 16.0);
        int camSZ = (int) Math.floor(pose.z() / 16.0);
        assertTrue(TerrainCullStage.regionVisible(frustum, pose,
                        RegionSlotAllocator.regionOriginX(camSX),
                        RegionSlotAllocator.regionOriginY(camSY),
                        RegionSlotAllocator.regionOriginZ(camSZ)),
                "the CPU two-tier walk in the draw stage keeps the camera's region");
    }
}
