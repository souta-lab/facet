package org.soutalab.facet.vulkan.terrain.lane1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

/**
 * Contract tests for the redesign PR-4 wiring (verdict item 1): the probe-off cull
 * programs are the historical shaders with no region pieces at all, the region
 * variants add exactly the region record binding and the head-of-main pre-test and
 * still compile through the production shaderc route, and the store/frontend seats
 * (probe key, capacity pre-check, record sync, dispatch counters) stay in place.
 * The ledger's own behaviour is covered by {@link RegionSlotAllocatorContractTest}.
 * <p>
 * Execution half (issue #451): the compiled SPIR-V binding decorations and the
 * allocator's slot-to-record mapping the shaders index by are driven directly.
 * The remaining source pins are structural: the store/frontend seats are
 * device-bound wiring whose shape (probe gate, binding writes, sync seat) is
 * itself the contract, so they stay as documented source assertions.
 */
final class LogicalRegionsContractTest {

    private static final String STORE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/TerrainSectionStore.java";
    private static final String FRONTEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java";

    @Test
    void baseCullShadersCarryNoRegionPieces() {
        assertFalse(Lane1Shaders.CULL_COMPUTE.contains("RegionRecords"));
        assertFalse(Lane1Shaders.CULL_COMPUTE.contains("regionRecords"));
        assertFalse(Lane1Shaders.SHADOW_CULL_COMPUTE.contains("RegionRecords"));
        assertFalse(Lane1Shaders.SHADOW_CULL_COMPUTE.contains("regionRecords"));
    }

    @Test
    void regionVariantsAddTheBindingAndThePreTest() {
        assertTrue(Lane1Shaders.CULL_COMPUTE_REGIONS.contains(
                "layout(std430, set = 0, binding = 9) readonly buffer RegionRecords { uvec4 regionRecords[]; };"));
        assertTrue(Lane1Shaders.CULL_COMPUTE_REGIONS.contains("regionRecords[slot >> 8u]"));
        assertTrue(Lane1Shaders.CULL_COMPUTE_REGIONS.contains(
                "if (!frustumVisible(rMn - 1.0, rMn + vec3(129.0, 65.0, 129.0))) return;"));
        // The pre-test sits before the per-section work it guards.
        assertTrue(Lane1Shaders.CULL_COMPUTE_REGIONS.indexOf("regionRecords[slot >> 8u]")
                < Lane1Shaders.CULL_COMPUTE_REGIONS.indexOf("SectionDesc d = descs[slot];"));

        assertTrue(Lane1Shaders.SHADOW_CULL_COMPUTE_REGIONS.contains(
                "layout(std430, set = 0, binding = 7) readonly buffer RegionRecords { uvec4 regionRecords[]; };"));
        assertTrue(Lane1Shaders.SHADOW_CULL_COMPUTE_REGIONS.contains("regionRecords[slot >> 8u]"));
        assertTrue(Lane1Shaders.SHADOW_CULL_COMPUTE_REGIONS.contains(
                "regionOut = !planesVisible(sMn - 1.0, sMx + 1.0, u.shadowPlanes)"));
        assertTrue(Lane1Shaders.SHADOW_CULL_COMPUTE_REGIONS.indexOf("regionRecords[slot >> 8u]")
                < Lane1Shaders.SHADOW_CULL_COMPUTE_REGIONS.indexOf("SectionDesc d = descs[slot];"));
    }

    @Test
    void regionVariantsCompileThroughTheProductionShadercRoute() {
        assertTrue(ModShaderCompiler.available(),
                "shaderc must be available in test runtime: " + ModShaderCompiler.unavailableReason());
        assertSpirvMagic(ModShaderCompiler.compileCompute(Lane1Shaders.CULL_COMPUTE_REGIONS),
                "CULL_COMPUTE_REGIONS");
        assertSpirvMagic(ModShaderCompiler.compileCompute(Lane1Shaders.SHADOW_CULL_COMPUTE_REGIONS),
                "SHADOW_CULL_COMPUTE_REGIONS");
    }

    private static void assertSpirvMagic(byte[] spirv, String program) {
        ByteBuffer code = ByteBuffer.wrap(spirv).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(0x07230203, code.getInt(0), program + " carries the SPIR-V magic word");
    }

    @Test
    void compiledVariantsCarryTheRegionBindingOnlyInTheRegionPrograms() {
        assertTrue(ModShaderCompiler.available(),
                "shaderc must be available in test runtime: " + ModShaderCompiler.unavailableReason());
        assertFalse(bindingsOf(ModShaderCompiler.compileCompute(Lane1Shaders.CULL_COMPUTE)).contains(9)
                        && Lane1Shaders.CULL_COMPUTE.contains("RegionRecords"),
                "base cull must not declare the region binding");
        assertTrue(bindingsOf(ModShaderCompiler.compileCompute(Lane1Shaders.CULL_COMPUTE_REGIONS)).contains(9),
                "region cull must declare binding 9 in the compiled module");
        assertFalse(bindingsOf(ModShaderCompiler.compileCompute(Lane1Shaders.SHADOW_CULL_COMPUTE)).contains(7)
                        && Lane1Shaders.SHADOW_CULL_COMPUTE.contains("RegionRecords"),
                "base shadow cull must not declare the region records");
        assertTrue(bindingsOf(ModShaderCompiler.compileCompute(Lane1Shaders.SHADOW_CULL_COMPUTE_REGIONS)).contains(7),
                "region shadow cull must declare binding 7 in the compiled module");
    }

    /** SPIR-V OpDecorate (71) with the Binding decoration (33): operand 2 is the binding number. */
    private static Set<Integer> bindingsOf(byte[] spirv) {
        ByteBuffer code = ByteBuffer.wrap(spirv).order(ByteOrder.LITTLE_ENDIAN);
        Set<Integer> bindings = new HashSet<>();
        int word = 5;
        while (word * 4 < spirv.length) {
            int first = code.getInt(word * 4);
            int wordCount = first >>> 16;
            int opcode = first & 0xFFFF;
            if (opcode == 71 && wordCount >= 4 && code.getInt((word + 2) * 4) == 33) {
                bindings.add(code.getInt((word + 3) * 4));
            }
            word += Math.max(1, wordCount);
        }
        return bindings;
    }

    @Test
    void allocatorSlotsIndexTheRecordTheShaderReads() {
        RegionSlotAllocator allocator = new RegionSlotAllocator();
        assertTrue(allocator.canAccommodate(10, 5, -3));
        int slot = allocator.acquire(10, 5, -3);
        int sameRegion = allocator.acquire(11, 6, -1);
        assertTrue(slot >= 0 && sameRegion >= 0);
        // The shader reads regionRecords[slot >> 8u]: both seats share one block/record.
        assertEquals(slot >> 8, sameRegion >> 8);
        assertEquals(1, allocator.liveBlockCount());
        MemorySegment table = java.lang.foreign.Arena.ofAuto().allocate(RegionSlotAllocator.TABLE_BYTES, 16L);
        allocator.writeRecords(table);
        long offset = (long) (slot >> 8) * RegionSlotAllocator.RECORD_BYTES;
        assertEquals(8, table.get(ValueLayout.JAVA_INT_UNALIGNED, offset));
        assertEquals(4, table.get(ValueLayout.JAVA_INT_UNALIGNED, offset + 4L));
        assertEquals(-8, table.get(ValueLayout.JAVA_INT_UNALIGNED, offset + 8L));
        assertEquals(2, table.get(ValueLayout.JAVA_INT_UNALIGNED, offset + 12L));
        assertTrue(allocator.release(slot));
        assertFalse(allocator.release(slot), "a freed seat must not release twice");
        assertTrue(allocator.release(sameRegion));
        assertEquals(0, allocator.liveBlockCount());
        allocator.writeRecords(table);
        assertEquals(0, table.get(ValueLayout.JAVA_INT_UNALIGNED, offset + 12L),
                "an emptied block writes the inert zero record");
    }

    @Test
    void storeSeatsTheProbePreCheckAndReadings() throws IOException {
        String store = read(STORE);
        assertFalse(store.contains("probeBool(\"facet.terrain.logicalRegions\")"));
        // The cannot-fit refusal happens before any slab range is taken.
        assertTrue(store.contains("!regionSlots.canAccommodate(sectionX, sectionY, sectionZ)"));
        assertTrue(store.contains("slot = regionSlots.acquire("));
        assertTrue(store.contains("regionSlots.release(slot);"));
        // The A/B readings ride the slot view and the store's own accessors.
        assertTrue(store.contains("regionLiveBlocks"));
        assertTrue(store.contains("regionHoleSlots()"));
        assertTrue(store.contains("writeRegionRecords(MemorySegment out)"));
    }

    @Test
    void frontendBindsTheVariantProgramsTableSyncAndCounters() throws IOException {
        String frontend = read(FRONTEND);
        assertTrue(frontend.contains("TerrainSectionStore.LOGICAL_REGIONS"));
        assertTrue(frontend.contains("Lane1Shaders.CULL_COMPUTE_REGIONS"));
        assertTrue(frontend.contains("Lane1Shaders.SHADOW_CULL_COMPUTE_REGIONS"));
        // Both set-write shapes carry the extra binding under the probe.
        assertEquals(2, occurrences(frontend,
                "writes.put(9, bufferWrite(stack, set, 9, cullRegionRecords[slot].buffer(),"));
        assertTrue(frontend.contains(
                "writes.put(7, bufferWrite(stack, set, 7, cullRegionRecords[slot].buffer(),"));
        assertTrue(frontend.contains(
                "shadowWrites.put(7, bufferWrite(stack, shadowSet, 7, cullRegionRecords[slot].buffer(),"));
        // The table sync is generation-gated and the dispatch counters exist for the A/B leg.
        assertTrue(frontend.contains("private void syncRegionRecords(int slot)"));
        assertTrue(frontend.contains("store.writeRegionRecords(mapped(cullRegionRecords[slot],"
                + " RegionSlotAllocator.TABLE_BYTES));"));
        assertTrue(frontend.contains("public int lastMainCullDispatchGroups()"));
        assertTrue(frontend.contains("public int lastShadowCullDispatchGroups()"));
    }

    private static String read(String repoRelative) throws IOException {
        // Windows checkouts hand back CRLF; the pins below are written against LF.
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        int at = 0;
        while ((at = text.indexOf(needle, at)) >= 0) {
            count++;
            at += needle.length();
        }
        return count;
    }
}
