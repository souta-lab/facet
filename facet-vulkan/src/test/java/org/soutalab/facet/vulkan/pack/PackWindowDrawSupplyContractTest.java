package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.PackDrawData;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Lane 2 per-draw supply's native shape (pack conversion audit P0-4),
 * pinned at the source seams the GPU-bound seats force: the per-draw UBO
 * copy and the per-draw descriptor allocation are gone, the draw record
 * SSBO and the material set stand in their place, the repack writes
 * straight into the staging chain, and the SSBO arena's buffers are
 * device-local with their zero fill recorded, not host-written. The
 * record shape itself is pure and executed directly below; the remaining
 * source pins are structural (device-bound seats), documented here per
 * AGENTS.md.
 */
class PackWindowDrawSupplyContractTest {

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        String text = Files.isRegularFile(direct)
                ? Files.readString(direct)
                : Files.readString(Path.of("facet-vulkan").resolve(direct));
        return text.replace("\r\n", "\n");
    }

    @Test
    void theExecutorHasNoPerDrawUboOrPerDrawSetLeft() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertFalse(executor.contains("nextWindowUbo"),
                "the per-draw UBO copy is back");
        assertFalse(executor.contains("windowDrawSet"),
                "the per-draw descriptor allocation is back");
        assertFalse(executor.contains("WindowDrawOverrides"),
                "the per-draw write-override plumbing is back");
        assertTrue(executor.contains("nextWindowDraw(int slot, PackStageSlice stageSlice)"),
                "the draw record seat is missing");
        assertTrue(executor.contains("boolean bindWindowDrawSets("),
                "the window bind seat is missing");
        assertTrue(executor.contains("PackDrawData.BINDING"),
                "the draw binding does not come from the record's single source");
        assertTrue(executor.contains("drainPendingZeroFills"),
                "the arena's zero fills are not recorded by the executor");
    }

    @Test
    void theDescriptorManagerCachesMaterialSetsPerSlot() throws IOException {
        String manager = source("org/soutalab/facet/vulkan/pack/PackDescriptorManager.java");
        assertFalse(manager.contains("allocateWindowSet"),
                "the per-draw window set allocation is back");
        assertTrue(manager.contains("materialSet("),
                "the material set cache is missing");
    }

    @Test
    void theWindowsRepackStraightIntoTheStagingChain() throws IOException {
        String windows = source("org/soutalab/facet/vulkan/pack/PackLane2Windows.java");
        assertTrue(windows.contains("PackVertexRepack.repackExpandedInto("),
                "the windows do not repack into the staging segment");
        assertFalse(windows.contains("PackVertexRepack.repackExpanded("),
                "the windows still repack into an intermediate array");
        assertTrue(windows.contains("PackDrawData.offsetOf("),
                "the window patch does not take its offsets from the record shape");
    }

    @Test
    void theArenaIsDeviceLocalWithRecordedZeroFills() throws IOException {
        String arena = source("org/soutalab/facet/vulkan/pack/PackSsboArena.java");
        assertTrue(arena.contains("deviceLocal("),
                "the arena's buffers are not created device-local (audit row S2)");
        assertTrue(arena.contains("PendingZeroFill"),
                "the arena owes no recorded zero fill for its fresh buffers");
        String gpuBuffer = source("org/soutalab/facet/vulkan/pack/PackGpuBuffer.java");
        assertTrue(gpuBuffer.contains("VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT"),
                "the GPU buffer has no device-local form");
    }

    @Test
    void theCatalogCompileUsesTheWindowSupply() throws IOException {
        String compiler = source("org/soutalab/facet/shader/compiler/FacetPackCompiler.java");
        assertTrue(compiler.contains("compileGraphicsWindowSupply"),
                "the catalog programs do not compile through the window supply");
        String spirv = source("org/soutalab/facet/shader/compiler/PackSpirvCompiler.java");
        assertTrue(spirv.contains("translatePackWindow"),
                "the shaderc compiler does not lower through the window route");
        assertTrue(spirv.contains("PackDrawData.BINDING"),
                "the descriptor plan does not declare the draw binding");
    }

    @Test
    void theTranslatorReservesTheDrawSeatOnTheWindowRoute() throws IOException {
        String translator = source(
                "org/soutalab/facet/vulkan/shader/ModGlslTranslator.java");
        assertTrue(translator.contains("translatePackWindow"),
                "the window lowering entry is missing");
        assertTrue(translator.contains("PackDrawData.headerGlsl("),
                "the window lowering does not emit the draw header");
        assertTrue(translator.contains("PackDrawData.BINDING"),
                "the window lowering does not reserve the draw seat");
    }

    @Test
    void theDrawRecordLayoutIsPackedWithoutOverlap() {
        assertEquals(47, PackDrawData.BINDING);
        assertEquals(8, PackDrawData.PUSH_OFFSET_BYTES);
        assertEquals(9, PackDrawData.FIELDS.size());
        int previousEnd = 0;
        for (PackDrawData.Field field : PackDrawData.FIELDS) {
            assertTrue(field.offsetBytes() >= previousEnd,
                    field.planName() + " overlaps the previous field");
            assertEquals(field.offsetBytes(), PackDrawData.offsetOf(field.planName()));
            assertTrue(PackDrawData.isDrawField(field.planName()));
            previousEnd = field.offsetBytes() + field.sizeBytes();
        }
        assertEquals(PackDrawData.STRIDE_BYTES, previousEnd,
                "the last field ends exactly at the record stride");
        assertEquals(-1, PackDrawData.offsetOf("notADrawField"));
        assertEquals(-1, PackDrawData.offsetOf(null));
        assertFalse(PackDrawData.isDrawField(null));
        assertNull(PackDrawData.field("gbufferModelView"));
    }

    @Test
    void theHeaderDeclaresTheRecordAndOnlyTheRequestedDefines() {
        String whole = PackDrawData.headerGlsl();
        assertTrue(whole.contains("layout(set = 0, binding = 47, std430)"));
        assertTrue(whole.contains("layout(offset = 8) int facetDrawIndex;"));
        for (PackDrawData.Field field : PackDrawData.FIELDS) {
            assertTrue(whole.contains(field.glslType() + " " + field.member() + ";"),
                    "struct member missing for " + field.planName());
            assertTrue(whole.contains("#define " + field.planName()
                    + " facetDrawData[facetDrawIndex]." + field.member()));
        }
        String restricted = PackDrawData.headerGlsl(java.util.Set.of("renderStage"));
        assertTrue(restricted.contains("#define renderStage "));
        assertFalse(restricted.contains("#define entityColor "),
                "a field the program supplies itself must get no define");
        assertTrue(restricted.contains("struct FacetDrawDataRecord"),
                "the declaration part is always whole");
    }
}
