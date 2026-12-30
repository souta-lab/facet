/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.soutalab.facet.vulkan.TestInstances;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for {@link PackFrameBracket#deferredFailureReason}: every way a
 * deferred (async worker) pack frame can fail to be accepted maps to a reason
 * string naming that exact failure, so a {@code frame_failed} backoff in a log
 * (issue #2970) carries its seat instead of the old undifferentiated
 * "failed without a completed command batch". Executes the production method
 * on constructed outcome records; no device is used.
 */
class PackFrameBracketDeferredFailureReasonTest {

    private static PackFrameBracket.RecordingOutcome outcome(
            boolean recorded, boolean finalCompleted, PackCommandBatch batch, Throwable error) {
        return new PackFrameBracket.RecordingOutcome(
                42L, 1, recorded, finalCompleted, batch, error, 0L, 0L);
    }

    @Test
    void mismatchNamesTheOutcomeFrame() {
        String reason = PackFrameBracket.deferredFailureReason(
                outcome(true, true, null, null), true);
        assertTrue(reason.startsWith("frame mismatch"), reason);
        assertTrue(reason.contains("42"), reason);
    }

    @Test
    void missingOutcomeIsNamed() {
        assertEquals("the worker produced no outcome",
                PackFrameBracket.deferredFailureReason(null, false));
    }

    @Test
    void throwableIsNamed() {
        String reason = PackFrameBracket.deferredFailureReason(
                outcome(false, false, null, new IllegalStateException("boom")), false);
        assertTrue(reason.contains("IllegalStateException"), reason);
        assertTrue(reason.contains("boom"), reason);
    }

    @Test
    void unrecordedOutcomeIsNamed() {
        assertEquals("the worker recorded nothing",
                PackFrameBracket.deferredFailureReason(
                        outcome(false, false, null, null), false));
    }

    @Test
    void unfinishedOutcomeIsNamed() {
        assertEquals("the worker's final stage did not complete",
                PackFrameBracket.deferredFailureReason(
                        outcome(true, false, null, null), false));
    }

    @Test
    void missingBatchIsNamed() {
        assertEquals("the worker produced no command batch",
                PackFrameBracket.deferredFailureReason(
                        outcome(true, true, null, null), false));
    }

    @Test
    void emptyBatchIsNamed() {
        assertEquals("the worker's command batch was empty",
                PackFrameBracket.deferredFailureReason(
                        outcome(true, true, PackCommandBatch.empty(42L, 1), null), false));
    }

    @Test
    void completeOutcomeFallsToTheAcceptanceReason() throws Exception {
        VkCommandBuffer buffer = new VkCommandBuffer(1L, TestInstances.allocate(VkDevice.class));
        String reason = PackFrameBracket.deferredFailureReason(
                outcome(true, true, PackCommandBatch.single(42L, 1, buffer), null), false);
        assertEquals("the outcome was complete but the frame was not accepted", reason);
    }
}
