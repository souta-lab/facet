package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for q-facet-v040-1333, the same-shape follow-up to the texture-batch stack OOM
 * (q-facet-v040-1331): no {@code MemoryStack} frame may grow with a batch whose size the game
 * or a backlog controls. The submit chunk planner is pinned by execution; the per-item frame
 * shapes (queued clears, descriptor-set frees, Lane1 descriptor writes) are pinned by source
 * shape, the same treatment {@code TransferPreludeOrderingTest} gives the per-upload frame.
 *
 * <p>Execution half: the chunk planner and its per-entry byte estimate are
 * driven at their boundaries (exact budget fit, entry cap, oversize entries
 * in every position). The per-item frame shapes stay source pins: they are
 * the placement of stack frames inside device-bound recording loops, which
 * a headless test cannot execute - a code-shape contract per AGENTS.md.
 */
class MemoryStackBatchAccumulationTest {

    private static final String BASE = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";

    private static String read(String repoRelative) throws IOException {
        Path direct = Paths.get(repoRelative);
        Path file = Files.exists(direct) ? direct : Paths.get("..").resolve(repoRelative);
        return Files.readString(file).replace("\r\n", "\n");
    }

    private static String methodBody(String source, String signature, String nextSignature) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "missing method: " + signature);
        int end = source.indexOf(nextSignature, start + signature.length());
        assertTrue(end > start, "missing next method: " + nextSignature);
        return source.substring(start, end);
    }

    @Test
    void submitChunkPlannerBoundsEstimatedStackBytes() {
        // 128 plain entries estimate exactly the budget and ride one chunk.
        int[] plain = new int[256];
        Arrays.fill(plain, VulkanContext.submitEntryStackBytes(0, 0));
        assertEquals(128, VulkanContext.planSubmitChunkEnd(plain, 0, plain.length));
        assertEquals(256, VulkanContext.planSubmitChunkEnd(plain, 128, plain.length));

        // Semaphore-heavy entries split earlier: the byte budget binds, not the entry cap.
        int[] heavy = new int[64];
        Arrays.fill(heavy, VulkanContext.submitEntryStackBytes(64, 64));
        int end = VulkanContext.planSubmitChunkEnd(heavy, 0, heavy.length);
        assertTrue(end < 64, "heavy entries must split before the entry cap");
        int bytes = 0;
        for (int i = 0; i < end; i++) {
            bytes += heavy[i];
        }
        assertTrue(bytes <= VulkanContext.SUBMIT_CHUNK_STACK_BUDGET,
                "chunk estimate stays inside the stack budget");

        // A single oversize entry still progresses instead of stalling the batch.
        int[] oversize = {VulkanContext.SUBMIT_CHUNK_STACK_BUDGET * 4, 128};
        assertEquals(1, VulkanContext.planSubmitChunkEnd(oversize, 0, oversize.length));
    }

    @Test
    void queuedClearsRecordUnderPerClearStackFrames() throws IOException {
        String recorder = read(BASE + "Lane2ImmediateRecorder.java");
        String body = methodBody(recorder, "void facet$recordQueuedClearsInPass",
                "private void facet$recordNativeQueuedClear");
        int loop = body.indexOf("for (QueuedClear clear : clears)");
        int push = body.indexOf("try (MemoryStack stack = MemoryStack.stackPush())");
        assertTrue(loop >= 0 && push > loop,
                "the stack frame opens inside the clear loop, one per clear");
    }

    @Test
    void descriptorSetFreesSliceUnderPerChunkStackFrames() throws IOException {
        for (String pipeline : new String[]{
                "VulkanImmediateBlockRecordsPipeline.java",
                "VulkanImmediateItemRecordsPipeline.java",
                "VulkanImmediateParticleRecordsPipeline.java",
                "VulkanImmediateTextureRecordsPipeline.java"}) {
            String source = read(BASE + pipeline);
            assertFalse(source.contains("stack.longs(entry.getValue())"),
                    pipeline + " must not copy a whole retired array onto one stack frame");
            assertTrue(source.contains("from += 512"),
                    pipeline + " frees retired sets in bounded slices");
        }
    }

    @Test
    void lane1DescriptorWritesUpdatePerSet() throws IOException {
        String frontend = read(BASE + "terrain/lane1/Lane1TerrainFrontend.java");
        String body = methodBody(frontend, "private void writeBufferDescriptors",
                "private VkWriteDescriptorSet bufferWrite");
        int streamLoop = body.indexOf("for (int stream = 0; stream < 2; stream++)");
        int push = body.indexOf("try (MemoryStack stack = MemoryStack.stackPush())");
        int update = body.indexOf("VK10.vkUpdateDescriptorSets");
        assertTrue(streamLoop >= 0 && push > streamLoop && update > push,
                "each set is written and updated under its own stack frame");
    }

    @Test
    void submitEntryEstimateGrowsWithSemaphoreCounts() {
        int plain = VulkanContext.submitEntryStackBytes(0, 0);
        assertTrue(plain > 0, "even a semaphore-free entry estimates its submit info");
        assertTrue(VulkanContext.submitEntryStackBytes(1, 0) > plain,
                "each wait semaphore adds handle, stage and timeline value bytes");
        assertTrue(VulkanContext.submitEntryStackBytes(0, 1) > plain,
                "each signal semaphore adds handle and value bytes");
        assertTrue(VulkanContext.submitEntryStackBytes(4, 4)
                        > VulkanContext.submitEntryStackBytes(2, 2),
                "the estimate is monotonic in both semaphore counts, so a "
                        + "semaphore-heavy batch always chunks earlier");
        assertEquals(VulkanContext.submitEntryStackBytes(3, 5)
                        - VulkanContext.submitEntryStackBytes(3, 4),
                VulkanContext.submitEntryStackBytes(0, 1) - plain,
                "per-semaphore cost is linear: no hidden batch term");
    }

    @Test
    void submitChunkPlannerBoundaries() {
        int budget = VulkanContext.SUBMIT_CHUNK_STACK_BUDGET;
        // Empty range plans an empty chunk at the same index.
        assertEquals(0, VulkanContext.planSubmitChunkEnd(new int[0], 0, 0));
        assertEquals(3, VulkanContext.planSubmitChunkEnd(new int[5], 3, 3));
        // Entries that exactly fill the budget ride together; one more byte splits.
        int[] exact = {budget / 2, budget - budget / 2, 1};
        assertEquals(2, VulkanContext.planSubmitChunkEnd(exact, 0, exact.length),
                "a chunk may estimate exactly the budget, never past it");
        assertEquals(3, VulkanContext.planSubmitChunkEnd(exact, 2, exact.length));
        // The entry cap binds even when the byte budget would allow more.
        int[] tiny = new int[300];
        Arrays.fill(tiny, 1);
        assertEquals(128, VulkanContext.planSubmitChunkEnd(tiny, 0, tiny.length),
                "at most 128 entries share one stack frame");
        assertEquals(256, VulkanContext.planSubmitChunkEnd(tiny, 128, tiny.length));
        assertEquals(300, VulkanContext.planSubmitChunkEnd(tiny, 256, tiny.length));
        // An oversize entry in the middle ends the chunk before it, then
        // progresses alone instead of stalling or swallowing its neighbours.
        int[] middle = {128, budget * 2, 128};
        assertEquals(1, VulkanContext.planSubmitChunkEnd(middle, 0, middle.length));
        assertEquals(2, VulkanContext.planSubmitChunkEnd(middle, 1, middle.length),
                "the oversize entry submits alone");
        assertEquals(3, VulkanContext.planSubmitChunkEnd(middle, 2, middle.length));
        // Walking the planner over a mixed batch covers every entry exactly once,
        // each chunk inside the budget or a single oversize entry.
        int[] mixed = new int[500];
        for (int i = 0; i < mixed.length; i++) {
            mixed[i] = VulkanContext.submitEntryStackBytes(i % 7, i % 5);
        }
        int from = 0;
        while (from < mixed.length) {
            int end = VulkanContext.planSubmitChunkEnd(mixed, from, mixed.length);
            assertTrue(end > from, "the planner always progresses");
            assertTrue(end - from <= 128, "chunk respects the entry cap");
            int bytes = 0;
            for (int i = from; i < end; i++) {
                bytes += mixed[i];
            }
            assertTrue(bytes <= budget || end - from == 1,
                    "chunk estimate stays inside the stack budget");
            from = end;
        }
        assertEquals(mixed.length, from, "every entry is planned exactly once");
    }
}
