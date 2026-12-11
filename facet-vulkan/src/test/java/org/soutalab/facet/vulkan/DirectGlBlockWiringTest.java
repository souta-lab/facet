package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Test;

/**
 * Source contracts for the guest-block descriptor supply (COMPAT-LUX-SINK-BLOCKS):
 * the two push methods exist on the sink contract as defaults (so a sink without
 * blocks is untouched), the program store registers the table at link, the draw
 * assembler resolves and pushes beside the sampler push, and the production sink
 * carries the per-program layout and per-draw program set seats. The behaviour
 * itself is covered by {@link DirectGlBlockPlanTest} and the backend supply test.
 * The seat-occurrence pins are structural (link/draw wiring needs a live
 * program and device, so it is a code-shape contract per AGENTS.md); the
 * sink defaults, the block records, and the range-binding store are
 * executed directly in this class.
 */
class DirectGlBlockWiringTest {

    private static final String CORE_SINK =
            "facet-core/src/main/java/org/soutalab/facet/core/glcompat/DirectGlVulkanSink.java";
    private static final String PROGRAM_STORE =
            "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/DirectGlProgramStore.java";
    private static final String DRAW_ASSEMBLER =
            "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/DirectGlDrawAssembler.java";
    private static final String RESOURCE_STORE =
            "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/DirectGlResourceStore.java";
    private static final String SINK =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDirectGlSink.java";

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

    @Test
    void theSinkContractCarriesBothPushesAsDefaults() throws IOException {
        String core = read(CORE_SINK);
        assertTrue(core.contains("default void registerProgramBlocks(long programHandle, BlockDesc[] blocks)"),
                "registration is a default: a block-free sink keeps its exact surface");
        assertTrue(core.contains("default void setProgramBlockBuffers(long programHandle, BlockBufferDesc[] buffers)"),
                "the per-draw push is a default for the same reason");
        assertTrue(core.contains("record BlockDesc(String name, boolean storage, int set, int binding)"));
        assertTrue(core.contains("record BlockBufferDesc(int blockIndex, long bufferHandle, long offsetBytes, long sizeBytes)"));
    }

    @Test
    void linkRegistersAndDrawsPush() throws IOException {
        String store = read(PROGRAM_STORE);
        assertEquals(1, occurrences(store, "registerProgramBlocks(created, blockDescs(compiled))"),
                "the block table is registered exactly once, at link, beside attribs and resources");
        String assembler = read(DRAW_ASSEMBLER);
        assertEquals(2, occurrences(assembler, "setProgramBlockBuffers("),
                "the resolved buffers are pushed exactly once per submission: once in the draw"
                        + " submit and once in the compute dispatch (bundle I), which mirrors the"
                        + " draw's two pushes so a rebind since the last dispatch is what the sink sees");
        assertEquals(1, occurrences(assembler, "setProgramBlockBuffers(activeSinkHandle,"),
                "the draw submit pushes against the active (ClipControl-aware) graphics sink handle");
        assertEquals(1, occurrences(assembler, "setProgramBlockBuffers(program.sinkHandle,"),
                "the compute dispatch pushes against program.sinkHandle");
        assertTrue(assembler.contains("DirectGlBlockBuffers.resolve(program, this.shell.resourceStore)"),
                "resolution reads the resource store's bindings as they stand for the draw");
    }

    @Test
    void rangeBindingsKeepTheirOffsetAndSize() throws IOException {
        String store = read(RESOURCE_STORE);
        assertTrue(store.contains("this.boundIndexedRanges.put(indexedKey(target, index), new long[] {offset, size})"),
                "glBindBufferRange's offset/size are recorded, no longer dropped at the store");
        assertTrue(store.contains("public long[] getIndexedBufferRange(int target, int index)"),
                "the recorded range is readable by the draw path");
    }

    @Test
    void theProductionSinkCarriesTheBlockSeats() throws IOException {
        String sink = read(SINK);
        assertTrue(sink.contains("public void registerProgramBlocks(long programHandle, BlockDesc[] blocks)"),
                "the production sink records the table and plans it");
        assertTrue(sink.contains("public void setProgramBlockBuffers(long programHandle, BlockBufferDesc[] buffers)"),
                "the production sink records each draw's resolution");
        assertTrue(sink.contains("private ProgramSetDraw allocateProgramSet("),
                "a block program's set 0 is allocated per draw, like the sampler set");
        assertTrue(sink.contains("private long programLayoutFor(ProgramRec program)"),
                "the pipeline layout is per program shape, shared only by equal shapes");
        assertTrue(sink.contains("VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT"),
                "guest buffers carry storage usage so a storage block can name them");
    }

    /** Executed: both pushes are interface defaults; the block records carry their seats. */
    @Test
    void sinkDefaultsAndBlockRecordsExecute() throws Exception {
        Class<?> shaderOps = Class.forName(
                "org.soutalab.facet.core.glcompat.DirectGlVulkanSink$ShaderOps");
        Class<?> blockDesc = Class.forName(
                "org.soutalab.facet.core.glcompat.DirectGlVulkanSink$BlockDesc");
        Class<?> blockBufferDesc = Class.forName(
                "org.soutalab.facet.core.glcompat.DirectGlVulkanSink$BlockBufferDesc");
        java.lang.reflect.Method register = shaderOps.getMethod(
                "registerProgramBlocks", long.class,
                java.lang.reflect.Array.newInstance(blockDesc, 0).getClass());
        java.lang.reflect.Method push = shaderOps.getMethod(
                "setProgramBlockBuffers", long.class,
                java.lang.reflect.Array.newInstance(blockBufferDesc, 0).getClass());
        assertTrue(register.isDefault(), "registration stays a default");
        assertTrue(push.isDefault(), "the per-draw push stays a default");
        Object desc = blockDesc.getDeclaredConstructor(
                String.class, boolean.class, int.class, int.class)
                .newInstance("Lights", true, 0, 3);
        assertEquals("Lights", blockDesc.getMethod("name").invoke(desc));
        assertEquals(true, blockDesc.getMethod("storage").invoke(desc));
        assertEquals(0, blockDesc.getMethod("set").invoke(desc));
        assertEquals(3, blockDesc.getMethod("binding").invoke(desc));
        Object buffer = blockBufferDesc.getDeclaredConstructor(
                int.class, long.class, long.class, long.class)
                .newInstance(2, 0xBEEFL, 256L, 1024L);
        assertEquals(2, blockBufferDesc.getMethod("blockIndex").invoke(buffer));
        assertEquals(0xBEEFL, blockBufferDesc.getMethod("bufferHandle").invoke(buffer));
        assertEquals(256L, blockBufferDesc.getMethod("offsetBytes").invoke(buffer));
        assertEquals(1024L, blockBufferDesc.getMethod("sizeBytes").invoke(buffer));
    }

    /** Executed: range bindings keep offset/size; base form and unbind clear them. */
    @Test
    void rangeBindingStoreExecutes() throws Exception {
        Class<?> storeType = Class.forName(
                "org.soutalab.facet.glcompat.backend.DirectGlResourceStore");
        Object store = TestInstances.allocate(storeType);
        for (String map : new String[] {"buffers", "boundBuffers", "boundIndexedBuffers", "boundIndexedRanges"}) {
            java.lang.reflect.Field field = storeType.getDeclaredField(map);
            field.setAccessible(true);
            field.set(store, new java.util.HashMap<>());
        }
        int uniformBuffer = 0x8A11;
        java.lang.reflect.Method bindRange = storeType.getMethod(
                "bindBufferRange", int.class, int.class, int.class, long.class, long.class);
        java.lang.reflect.Method bindBase = storeType.getMethod(
                "bindBufferBase", int.class, int.class, int.class);
        java.lang.reflect.Method range = storeType.getMethod(
                "getIndexedBufferRange", int.class, int.class);
        java.lang.reflect.Method binding = storeType.getMethod(
                "getIndexedBufferBinding", int.class, int.class);
        for (java.lang.reflect.Method method
                : new java.lang.reflect.Method[] {bindRange, bindBase, range, binding}) {
            method.setAccessible(true);
        }
        bindRange.invoke(store, uniformBuffer, 2, 42, 256L, 1024L);
        assertEquals(42, binding.invoke(store, uniformBuffer, 2));
        assertArrayEquals(new long[] {256L, 1024L},
                (long[]) range.invoke(store, uniformBuffer, 2));
        // A different index is a different binding point.
        assertNull(range.invoke(store, uniformBuffer, 3));
        assertEquals(0, binding.invoke(store, uniformBuffer, 3));
        // Returned range is a copy: mutating it does not corrupt the store.
        long[] copy = (long[]) range.invoke(store, uniformBuffer, 2);
        copy[0] = -1L;
        assertArrayEquals(new long[] {256L, 1024L},
                (long[]) range.invoke(store, uniformBuffer, 2));
        // Base form rebinds the whole buffer and drops the recorded range.
        bindBase.invoke(store, uniformBuffer, 2, 43);
        assertEquals(43, binding.invoke(store, uniformBuffer, 2));
        assertNull(range.invoke(store, uniformBuffer, 2));
        // Range again, then unbind: both binding and range clear.
        bindRange.invoke(store, uniformBuffer, 2, 44, 0L, 512L);
        assertArrayEquals(new long[] {0L, 512L},
                (long[]) range.invoke(store, uniformBuffer, 2));
        bindBase.invoke(store, uniformBuffer, 2, 0);
        assertEquals(0, binding.invoke(store, uniformBuffer, 2));
        assertNull(range.invoke(store, uniformBuffer, 2));
    }
}
