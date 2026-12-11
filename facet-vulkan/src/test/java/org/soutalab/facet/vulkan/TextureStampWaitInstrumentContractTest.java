package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * UP-1 (S3 tail hunt, 2026-12-09): the texture staging pool's exhaustion wait -
 * {@code facet$awaitTextureStamp}, driven by the gated flush and the synchronous enqueue drain - was
 * invisible to the instrument the evidence mining read. The validation report's
 * {@code uploadSubmitWait*} windows difference only {@code bootstrapSubmitWaitMillis}, which counts the
 * {@code endCommands} one-copy path's fence waits, and {@code bootstrapQueueWaitMillis} is never
 * incremented anywhere, so its zero proved nothing. The buffer upload ring already had its own counters
 * ({@code uploadRingPressureWaits} and kin, all zero in every G4 run); the texture stamp wait had none:
 * the timeline path's {@code awaitValue} recorded nothing, and the fence path folded into the
 * all-reasons deferred-wait totals.
 * <p>
 * Issue #451 conversion: the recorder and the run summary are now executed on an unconstructed
 * context (no live device) instead of pinned by source text. The one seat that stays structural,
 * documented here per AGENTS.md: {@code facet$awaitTextureStamp} itself, whose timeline and fence
 * completion paths need a live device - it records through {@code facet$recordTextureStampWait}
 * in a finally bracket, which is the behaviour executed below.
 */
class TextureStampWaitInstrumentContractTest {

    @Test
    void theRecorderTimesIntoItsOwnCounters() throws Exception {
        VulkanContext context = TestInstances.allocate(VulkanContext.class);
        long bootstrapBefore = VulkanContext.bootstrapSubmitWaitMillis;
        recordWait(context, System.nanoTime() - 5_000_000L);
        recordWait(context, System.nanoTime() - 1_000_000L);
        assertEquals(2L, longField(context, "textureStampWaits"),
                "the wait count is the texture seat's own");
        assertTrue(longField(context, "textureStampWaitMillis") >= 5L,
                "the wait total is the texture seat's own");
        assertTrue(longField(context, "textureStampWaitWorstMillis") >= 5L,
                "the worst single wait is kept, so a tail can be told from a sum");
        assertEquals(bootstrapBefore, VulkanContext.bootstrapSubmitWaitMillis,
                "the bootstrap one-copy totals must not absorb this seat: that conflation is the gap");
    }

    @Test
    void theRunSummarySurfacesTheStampCountersBesideTheRingCounters() throws Exception {
        VulkanContext context = TestInstances.allocate(VulkanContext.class);
        setField(context, "flushBatchedSubmitCallers", new long[8]);
        setField(context, "uploadBytesByKind", new long[2]);
        setField(context, "uploadCopiesByKind", new long[2]);
        setField(context, "pendingUploads", new java.util.ArrayList<>());
        setField(context, "pendingBatchedSubmits", new java.util.ArrayList<>());
        recordWait(context, System.nanoTime() - 3_000_000L);
        String summary = context.uploadBatchSummary();
        assertTrue(summary.contains(" uploadRingPressureWaits="),
                "the buffer ring's own counters stay in the summary as the comparison point: " + summary);
        assertTrue(summary.contains(" textureStampWaits=1"),
                "the stamp wait count is reported at run end, where a leg reads it: " + summary);
        assertTrue(summary.contains(" textureStampWaitMillis="),
                "the stamp wait total is reported at run end: " + summary);
        assertTrue(summary.contains(" textureStampWaitWorstMillis="),
                "the stamp wait worst is reported at run end: " + summary);
    }

    private static void recordWait(VulkanContext context, long startedNanos) throws Exception {
        java.lang.reflect.Method recorder = VulkanContext.class.getDeclaredMethod(
                "facet$recordTextureStampWait", long.class);
        recorder.setAccessible(true);
        recorder.invoke(context, startedNanos);
    }

    private static long longField(Object target, String name) throws Exception {
        java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.getLong(target);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
