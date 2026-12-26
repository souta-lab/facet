package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;

/**
 * Regression contracts for the #1494 residual VUID-VkImageMemoryBarrier-oldLayout-01197 pair
 * measured after PR #1941 (facet-1494confirm3-1217 RESULT 2026-12-17, run1/latest.log lines
 * 10979 and 11058, image 0x240000000024): two barriers at pause open declared oldLayouts that
 * mirrored the image's real layout, one in each direction within one second.
 * <p>
 * The seat is commit order in {@link VulkanForeignLayoutLedger}: a recording's transitions
 * become the confirmed fact when its recording is committed, so the last commit wins. The
 * frame coordinator's submissions ride the context's deferred batch, but the coordinator
 * committed the frame buffer's recording at queue time (in its submission bookkeeping, and
 * at each aux splice), while one-shot buffers queued earlier in the same batch were only
 * committed by the batch flush. Commit order therefore diverged from queue execution order
 * whenever a batch mixed the two, and the confirmed fact could end mirrored against the
 * layout the queue actually left the owned frame image in - after which the next
 * {@code transitionForeignLayout} barrier declared the stale side as its oldLayout.
 * <p>
 * The behavioural test executes the production ledger device-free and pins the semantics
 * the fix relies on: committing two recordings in queue order leaves the confirmed fact at
 * the layout the queue executed last. The remaining tests are source-shape pins, allowed
 * per AGENTS.md because the wiring itself is the contract: the coordinator and the batch
 * flush are device-bound and have no device-free seat, so only the shape can pin that no
 * seat commits a deferred recording before the flush, and that the flush commits every
 * entry (frame, one-shot and external alike) in batch order.
 */
class LedgerCommitOrderContractTest {

    @Test
    void committingInQueueOrderLeavesConfirmedAtTheLastExecutedLayout() {
        long image = 0x14942079L;
        long oneShotCmd = 0x149421L;
        long frameCmd = 0x149422L;
        VulkanGlTexture.declareForeignImage(image, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        try {
            // Queue order: the one-shot recording moves the image to SHADER_READ_ONLY first,
            // the frame recording moves it back to COLOR_ATTACHMENT second.
            VulkanForeignLayoutLedger.beginLayoutRecording(oneShotCmd, "commit-order contract one-shot");
            VulkanForeignLayoutLedger.noteForeignTransition(oneShotCmd, image,
                    VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            VulkanForeignLayoutLedger.beginLayoutRecording(frameCmd, "commit-order contract frame");
            VulkanForeignLayoutLedger.noteForeignTransition(frameCmd, image,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);

            // The old shape committed the frame recording at queue time and the one-shot at
            // flush time: the ledger would end at SHADER_READ_ONLY_OPTIMAL although the queue
            // left the image in COLOR_ATTACHMENT_OPTIMAL. Committing in queue order - the
            // batch flush's order - ends at the executed layout.
            VulkanForeignLayoutLedger.commitLayoutRecording(oneShotCmd);
            VulkanForeignLayoutLedger.commitLayoutRecording(frameCmd);
            assertEquals(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                    VulkanForeignLayoutLedger.foreignLayoutOf(image),
                    "confirmed must follow commit order, so commits must happen in queue order");
        } finally {
            VulkanForeignLayoutLedger.abandonLayoutRecording(oneShotCmd, "contract cleanup");
            VulkanForeignLayoutLedger.abandonLayoutRecording(frameCmd, "contract cleanup");
        }
    }

    @Test
    void coordinatorDoesNotCommitDeferredRecordingsBeforeTheBatchFlush() throws IOException {
        String coordinator = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java"))
                .replace("\r\n", "\n");
        assertFalse(coordinator.contains("VulkanGlTexture.commitLayoutRecording("),
                "the coordinator must not commit a foreign-layout recording itself: its frame and "
                        + "splice submissions are deferred-batch entries whose recordings the batch "
                        + "flush commits in queue order (#1494)");
    }

    @Test
    void batchFlushCommitsEveryEntryInBatchOrder() throws IOException {
        String context = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java"))
                .replace("\r\n", "\n");
        String flush = methodSlice(context,
                "        // The queue accepted every entry in this batch, so each entry's recorded layout transitions are fact",
                2600);
        assertTrue(flush.contains("VulkanGlTexture.commitLayoutRecording(entry.commandBuffer);"),
                "the batch flush must commit each entry's layout recording");
        assertFalse(flush.contains("!entry.externalBuffer"),
                "the flush commit must not skip external entries: coordinator splice buffers ride "
                        + "as external entries but carry a layout recording (#1494)");
        String asyncPresent = methodSlice(context,
                "    private synchronized void facet$detachBatchAndPresent(long swapchainHandle,", 4000);
        assertTrue(asyncPresent.contains("VulkanGlTexture.commitLayoutRecording(entry.commandBuffer);"),
                "the async present detach must commit each entry's layout recording in batch order");
        assertFalse(asyncPresent.contains("!entry.externalBuffer"),
                "the async present commit must not skip external entries (#1494)");
        String asyncComposed = methodSlice(context,
                "    private synchronized void facet$detachComposedPresent(long swapchainHandle,", 4500);
        assertTrue(asyncComposed.contains("VulkanGlTexture.commitLayoutRecording(entry.commandBuffer);"),
                "the async composed-present detach must commit each entry's layout recording in batch order");
        assertFalse(asyncComposed.contains("!entry.externalBuffer"),
                "the async composed-present commit must not skip external entries (#1494)");
    }

    private static String methodSlice(String source, String signature, int window) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "signature not found: " + signature);
        return source.substring(start, Math.min(source.length(), start + window));
    }

    private static Path findRepoFile(String relative) {
        Path path = Paths.get(relative);
        if (Files.exists(path)) {
            return path;
        }
        Path parent = Paths.get("").toAbsolutePath();
        while (parent != null) {
            Path candidate = parent.resolve(relative);
            if (Files.exists(candidate)) {
                return candidate;
            }
            parent = parent.getParent();
        }
        return path;
    }
}
