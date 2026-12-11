package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.frame.VulkanCommandStream;
import org.soutalab.facet.core.geometry.PackedAxisQuad;
import org.soutalab.facet.core.shader.AttachmentFormatKey;
import org.soutalab.facet.core.shader.BlendStateSpec;
import org.soutalab.facet.core.shader.DescriptorBindingPlan;
import org.soutalab.facet.core.shader.SpirvModuleBundle;
import org.soutalab.facet.core.shader.TerrainPassKind;
import org.soutalab.facet.core.shader.TerrainStageProgram;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract & unit tests for the cross-subsystem performance upgrades:
 * Hi-Z SPD multi-mip compute shader, DEVICE_LOCAL terrain slab selection,
 * 6-face SOLID coarse backface culling, Shader Pack Everything Culling,
 * Pack Lane 2 vertex-buffer bind diff, and narrowed barriers.
 * <p>
 * The shader compile and the face-bucket culling are executed directly. The
 * remaining wiring (slab selection, Hi-Z entry points, vertex-buffer diff,
 * narrowed barriers) lives inside device-bound methods, so those seats stay
 * source-shape pins: the code's shape is the contract there, per AGENTS.md.
 */
class PerformanceUpgradesContractTest {

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative);
    }

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
    }

    @Test
    void hiZSpdShaderCompilesToSpirV() {
        byte[] spirv = ModShaderCompiler.compileCompute(Lane1Shaders.HIZ_SPD_COMPUTE);
        assertTrue(spirv.length > 0 && (spirv.length % 4) == 0,
                "HIZ_SPD_COMPUTE must compile to valid SPIR-V");
    }

    @Test
    void sixFaceBucketCullsBackFacingSolidAndCutout() {
        TerrainSectionStore store = new TerrainSectionStore(
                new HostSlabSpace(1 << 16), new HostSlabSpace(1 << 16), new HostSlabSpace(1 << 16));
        TerrainWorld world = new TerrainWorld(store);

        // Section at sx = 5 (x in [80, 96]); camera at (0, 8, 8) sees -X (neg=true) but NOT +X (neg=false).
        PackedAxisQuad plusX = PackedAxisQuad.of(0, 0, 0, 0, false, 1, 1, 0, 0, 0, 15, 15, 255, 0, 0, 0, 0);
        PackedAxisQuad minusX = PackedAxisQuad.of(0, 0, 0, 0, true, 1, 1, 0, 0, 0, 15, 15, 255, 0, 0, 0, 0);
        SectionGeometry geo = new SectionGeometry(
                List.of(plusX, minusX), List.of(plusX, minusX), List.of(),
                List.of(), List.of(), List.of(), new short[0]);
        store.upload(5, 0, 0, geo, 1L);

        int[] emittedQuads = new int[1];
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world),
                (cmd, kind, packed, offset, count) -> {
                    int sum = 0;
                    for (int i = 0; i < count; i++) {
                        sum += packed[(offset + i) * 4] / 6;
                    }
                    emittedQuads[0] = sum;
                });
        stage.setFaceBucketCulling(true);
        stage.prepareMainView(new CameraPose(0.0, 8.0, 8.0, 0.0f, 0.0f), FrustumPlanes.permissive(), 1L);

        TerrainStageProgram prog = new TerrainStageProgram(TerrainPassKind.MAIN_SOLID,
                SpirvModuleBundle.of(new int[]{0x07230203}, new int[]{0x07230203}),
                AttachmentFormatKey.of(new int[]{44}, 0, 0),
                BlendStateSpec.opaque(1), 0.0f, true, true, DescriptorBindingPlan.empty());
        ActiveRenderTargets targets = new ActiveRenderTargets(List.of(), null, 1280, 720);
        VulkanCommandStream stream = new NoopStream();

        stage.recordTerrainPass(stream, TerrainPassKind.MAIN_SOLID, prog, targets);
        assertEquals(1, emittedQuads[0], "SOLID pass must cull back-facing +X quad and keep -X quad");

        stage.recordTerrainPass(stream, TerrainPassKind.MAIN_CUTOUT, prog, targets);
        // q-facet-v040-0193: CUTOUT axis is face-culled exactly like SOLID. The
        // old pin ("CUTOUT is double-sided") contradicted the program records:
        // the built-in axis programs declare faceCullEnabled for every kind and
        // the pack compiler sets faceCull on every non-shadow terrain kind, so
        // the rasterizer already discards these back faces; emission-side
        // bucketing only skips the vertex work.
        assertEquals(1, emittedQuads[0], "CUTOUT pass must cull back-facing +X quad and keep -X quad");
    }

    @Test
    void hiZSpdShaderCompilesDeterministicallyWithSpirVMagic() {
        byte[] first = ModShaderCompiler.compileCompute(Lane1Shaders.HIZ_SPD_COMPUTE);
        byte[] second = ModShaderCompiler.compileCompute(Lane1Shaders.HIZ_SPD_COMPUTE);
        assertEquals(first.length, second.length, "the same source must compile to the same size");
        int magic = (first[0] & 0xFF) | ((first[1] & 0xFF) << 8)
                | ((first[2] & 0xFF) << 16) | ((first[3] & 0xFF) << 24);
        assertEquals(0x07230203, magic, "the module must start with the SPIR-V magic number");
    }

    @Test
    void faceBucketCullingOffEmitsBothFacesAndTheFarSideKeepsTheOtherFace() {
        TerrainSectionStore store = new TerrainSectionStore(
                new HostSlabSpace(1 << 16), new HostSlabSpace(1 << 16), new HostSlabSpace(1 << 16));
        TerrainWorld world = new TerrainWorld(store);
        PackedAxisQuad plusX = PackedAxisQuad.of(0, 0, 0, 0, false, 1, 1, 0, 0, 0, 15, 15, 255, 0, 0, 0, 0);
        PackedAxisQuad minusX = PackedAxisQuad.of(0, 0, 0, 0, true, 1, 1, 0, 0, 0, 15, 15, 255, 0, 0, 0, 0);
        store.upload(5, 0, 0, new SectionGeometry(
                List.of(plusX, minusX), List.of(), List.of(),
                List.of(), List.of(), List.of(), new short[0]), 1L);
        int[] emittedQuads = new int[1];
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world),
                (cmd, kind, packed, offset, count) -> {
                    int sum = 0;
                    for (int i = 0; i < count; i++) {
                        sum += packed[(offset + i) * 4] / 6;
                    }
                    emittedQuads[0] = sum;
                });
        TerrainStageProgram prog = new TerrainStageProgram(TerrainPassKind.MAIN_SOLID,
                SpirvModuleBundle.of(new int[]{0x07230203}, new int[]{0x07230203}),
                AttachmentFormatKey.of(new int[]{44}, 0, 0),
                BlendStateSpec.opaque(1), 0.0f, true, true, DescriptorBindingPlan.empty());
        ActiveRenderTargets targets = new ActiveRenderTargets(List.of(), null, 1280, 720);
        VulkanCommandStream stream = new NoopStream();

        stage.setFaceBucketCulling(false);
        stage.prepareMainView(new CameraPose(0.0, 8.0, 8.0, 0.0f, 0.0f), FrustumPlanes.permissive(), 1L);
        stage.recordTerrainPass(stream, TerrainPassKind.MAIN_SOLID, prog, targets);
        assertEquals(2, emittedQuads[0], "with bucket culling off both faces are emitted");

        stage.setFaceBucketCulling(true);
        stage.prepareMainView(new CameraPose(200.0, 8.0, 8.0, 0.0f, 0.0f), FrustumPlanes.permissive(), 2L);
        stage.recordTerrainPass(stream, TerrainPassKind.MAIN_SOLID, prog, targets);
        assertEquals(1, emittedQuads[0],
                "from the far side the +X face is kept and the -X face is culled");
    }

    @Test
    void deviceLocalSlabPackHiZPackVbDiffAndNarrowBarriersAreWired() throws IOException {
        String frontend = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java");
        assertTrue(frontend.contains("DeviceLocalSlabSpace"),
                "Lane1TerrainFrontend must select DeviceLocalSlabSpace for DGPU_STAGED");
        assertTrue(frontend.contains("hiZSpdProgram") && frontend.contains("HIZ_SPD_COMPUTE"),
                "Lane1TerrainFrontend must wire Hi-Z SPD fast path");
        assertTrue(frontend.contains("preparePackMainViewProj") && frontend.contains("recordPackHiZBuild"),
                "Lane1TerrainFrontend must expose Pack Everything Culling entry points");
        int setReqStart = frontend.indexOf("public synchronized void setVertexRequirements(");
        assertTrue(setReqStart >= 0);
        String setReqBody = frontend.substring(setReqStart, Math.min(frontend.length(), setReqStart + 700));
        assertTrue(setReqBody.contains("this.descStore = null;"),
                "setVertexRequirements must invalidate descStore so updated descriptors and DeviceLocalSlabSpace aux uploads flush");

        String packExec = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertTrue(packExec.contains("prepareMainViewProj") && packExec.contains("recordPackHiZFromDepth"),
                "PackFrameExecutor must feed viewProj and depthtex0 into Everything Culling");

        String packWindows = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackLane2Windows.java");
        assertTrue(packWindows.contains("diffVertexBuffer") && packWindows.contains("diffVertexOffset"),
                "PackLane2Windows must diff vertex buffer binds and use firstVertex");

        String opaqueCopy = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanOpaqueCopy.java");
        assertFalse(opaqueCopy.contains("VK_PIPELINE_STAGE_ALL_COMMANDS_BIT"),
                "VulkanOpaqueCopy must not use ALL_COMMANDS barrier");

        String tcs = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java");
        assertFalse(tcs.contains("VK_PIPELINE_STAGE_ALL_COMMANDS_BIT"),
                "TextureCopyService must not use ALL_COMMANDS barrier");
    }

    private static final class NoopStream implements VulkanCommandStream {
        @Override public void beginRendering(ActiveRenderTargets targets) {}
        @Override public void endRendering() {}
        @Override public void bindTerrainProgram(TerrainStageProgram program) {}
        @Override public long nativeCommandBuffer() { return 0L; }
        @Override public int frameSlot() { return 0; }
        @Override public long frameId() { return 0L; }
    }
}
