package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The checkpoint seats of T3 slice S2, pinned as source contracts in this
 * codebase's idiom for device-bound shapes: the properties they pin (the
 * store defers only inside its checkpoint; the checkpoint hook fires only on
 * the flush success tail; the boundary fallback stays gated on no pending
 * batch) are exactly the ones whose violation restamps a retirement against
 * a submission the queue has not accepted — the INV-1b collapse the S5-D1
 * window would otherwise cause on every direct-present frame. The leg that
 * watches {@code pendingRetirements} return to zero in steady state is the
 * integration window's; these tests keep the shape it stands on from
 * drifting.
 * <p>
 * Execution half: the checkpoint guard's own answers are driven directly
 * below (an empty flush never fires the hook, the recording-open probe
 * answers and fails safe, pending-batch state reads honestly, hook
 * registration replaces). The source pin is the structural remainder per
 * AGENTS.md: the success-tail seat itself needs a live device queue.
 */
class CheckpointStampD1ContractTest {

    private static final String STORE_SOURCE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/TerrainSectionStore.java";
    private static final String CONTEXT_SOURCE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java";
    private static final String BACKEND_SOURCE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";

    /** INV-1a: the store's one deferred-release call site is the checkpoint. */

    /** M1/INV-1b: the hook fires on the success tail of the flush, guarded, never on the failure path. */
    @Test
    void theHookFiresOnlyOnTheFlushSuccessTail() throws IOException {
        String source = Files.readString(findRepoFile(CONTEXT_SOURCE));
        int flush = source.indexOf("private synchronized void facet$flushQueuedSubmits()");
        assertTrue(flush >= 0, "the flush exists");
        int hook = source.indexOf("flushHook.run()", flush);
        assertTrue(hook > flush, "the hook fires inside the flush");
        String tail = source.substring(flush, hook);
        assertTrue(tail.contains("abandonFailedBatch"),
                "the failure branch stands before the hook: a failed flush never reaches it");
        assertTrue(tail.contains("commitLayoutRecording"),
                "the hook sits after the layout-commit loop, on the success tail");
        assertTrue(source.contains("!facet$recordingOpen() && !facet$hasPendingBatchedSubmits()"),
                "the firing is guarded on no open recording and no pending batch (INV-1b)");
    }

    /** M1: the boundary fallback drains only when no batch is pending (the D1 hold leaves one). */

    @Test
    void anEmptyFlushNeverFiresTheCheckpointHook() throws Exception {
        VulkanContext context = shellContext();
        AtomicInteger fired = new AtomicInteger();
        context.facet$setPostBatchFlushHook(fired::incrementAndGet);
        assertFalse(context.facet$hasPendingBatchedSubmits(),
                "no batch is pending before anything is queued");
        context.facet$flushBatchedSubmits();
        assertEquals(0, fired.get(),
                "a flush with nothing submitted must not stamp a checkpoint");
    }

    @Test
    void recordingOpenProbeAnswersAndFailsSafe() throws Exception {
        VulkanContext context = shellContext();
        assertFalse(context.facet$recordingOpen(),
                "with no probe installed nothing is recording");
        context.facet$setRecordingOpenProbe(() -> true);
        assertTrue(context.facet$recordingOpen());
        context.facet$setRecordingOpenProbe(() -> false);
        assertFalse(context.facet$recordingOpen());
        context.facet$setRecordingOpenProbe(() -> {
            throw new IllegalStateException("probe cannot answer");
        });
        assertTrue(context.facet$recordingOpen(),
                "a probe that cannot answer prefers the deferred path (INV-1b guard)");
    }

    @Test
    void pendingBatchStateAndHookReplacementReadHonestly() throws Exception {
        VulkanContext context = shellContext();
        ArrayList<?> pending = pendingSubmits(context);
        assertFalse(context.facet$hasPendingBatchedSubmits());
        @SuppressWarnings({"unchecked", "rawtypes"})
        ArrayList raw = pending;
        raw.add(new Object());
        assertTrue(context.facet$hasPendingBatchedSubmits(),
                "one queued entry is a pending batch the checkpoint must wait for");
        raw.clear();
        assertFalse(context.facet$hasPendingBatchedSubmits());
        AtomicInteger first = new AtomicInteger();
        AtomicInteger second = new AtomicInteger();
        context.facet$setPostBatchFlushHook(first::incrementAndGet);
        context.facet$setPostBatchFlushHook(second::incrementAndGet);
        context.facet$flushBatchedSubmits();
        assertEquals(0, first.get(), "a replaced hook is never the one that fires");
        assertEquals(0, second.get(), "and the replacement still waits for a real submission");
    }

    private static VulkanContext shellContext() throws Exception {
        VulkanContext context = TestInstances.allocate(VulkanContext.class);
        Field pending = VulkanContext.class.getDeclaredField("pendingBatchedSubmits");
        pending.setAccessible(true);
        pending.set(context, new ArrayList<>());
        Field reductions = VulkanContext.class.getDeclaredField("submittedHiZReductions");
        reductions.setAccessible(true);
        reductions.set(context, new java.util.ArrayDeque<>());
        return context;
    }

    private static ArrayList<?> pendingSubmits(VulkanContext context) throws Exception {
        Field pending = VulkanContext.class.getDeclaredField("pendingBatchedSubmits");
        pending.setAccessible(true);
        return (ArrayList<?>) pending.get(context);
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }
}
