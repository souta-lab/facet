package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * q-0967: the queueSubmitByPath census (SUBMIT-CENSUS-0963 section 4-1) must attribute every
 * vkQueueSubmit to a path - endCommands by caller label, submitWithSemaphores by overload form,
 * and the raw sites that bypass the counted paths - instead of leaving one undifferentiated total.
 */
class QueueSubmitByPathCensusTest {

    @Test
    void endCommandsLabelsAreCountedAndSummarised() {
        VulkanContext.noteQueueSubmitEndCommands("texture-copy");
        VulkanContext.noteQueueSubmitEndCommands("texture-copy");
        VulkanContext.noteQueueSubmitEndCommands("buffer-readback");
        VulkanContext.noteQueueSubmitEndCommands(null);

        String summary = VulkanContext.queueSubmitByPathSummary();
        assertTrue(summary.contains("texture-copy=2"), summary);
        assertTrue(summary.contains("buffer-readback=1"), summary);
        assertTrue(summary.contains("unlabelled=1"), summary);
    }

    @Test
    void summaryNamesEveryPath() {
        String summary = VulkanContext.queueSubmitByPathSummary();
        assertTrue(summary.contains("endCommands{"), summary);
        assertTrue(summary.contains("semaphoreScalar="), summary);
        assertTrue(summary.contains("semaphoreArray="), summary);
        assertTrue(summary.contains("batchedDeferred="), summary);
        assertTrue(summary.contains("rawPresent="), summary);
        assertTrue(summary.contains("rawBorrowDrain="), summary);
        assertTrue(summary.contains("rawAsyncCompute="), summary);
        assertTrue(summary.contains("rawPackOneShot="), summary);
    }

    @Test
    void uploadSummaryCarriesTheCensus() throws Exception {
        // The wiring, executed (issue #451 conversion; was a source-string pin): an unconstructed
        // context - no live device - with only the summary's array/list seats initialised must
        // embed the census in its run-end upload line, exactly as a live run's line does.
        VulkanContext context = TestInstances.allocate(VulkanContext.class);
        setField(context, "flushBatchedSubmitCallers", new long[8]);
        setField(context, "uploadBytesByKind", new long[2]);
        setField(context, "uploadCopiesByKind", new long[2]);
        setField(context, "pendingUploads", new java.util.ArrayList<>());
        setField(context, "pendingBatchedSubmits", new java.util.ArrayList<>());
        String summary = context.uploadBatchSummary();
        assertTrue(summary.contains(
                        "queueSubmitByPath=[" + VulkanContext.queueSubmitByPathSummary() + "]"),
                "the run-end line embeds the census: " + summary);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
