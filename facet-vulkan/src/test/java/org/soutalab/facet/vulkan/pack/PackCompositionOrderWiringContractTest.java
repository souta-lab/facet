package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The executor-wiring halves of hunt bundle L-F (ledger R-200), pinned by
 * source shape because both seats need a live Vulkan device to exercise
 * behaviourally: O-1's both-side clear arming in
 * {@link PackAttachments#beginFrame()} and O-3's translucent feedback
 * snapshot in {@code PackFrameExecutor.runGBufferStage}. The plan-level
 * halves are pinned behaviourally in {@code PackCompositionOrderContractTest}
 * and {@code PackFlipDirectivesContractTest}.
 *
 * <p>Execution half: the pure transition state machines behind the wiring
 * are driven directly - an image armed for clear, transitioned to
 * attachment, written, then transitioned to sampled reading emits exactly
 * the barriers the composition order relies on, and a second sampled
 * transition for an already-visible stage emits none. The executor seat
 * pins are the structural remainder per AGENTS.md.
 */
class PackCompositionOrderWiringContractTest {

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        String text = Files.isRegularFile(direct)
                ? Files.readString(direct)
                : Files.readString(Path.of("facet-vulkan").resolve(direct));
        return text.replace("\r\n", "\n");
    }

    private static String attachments() throws IOException {
        return source("org/soutalab/facet/vulkan/pack/PackAttachments.java");
    }

    @Test
    void beginFrameArmsEveryImageOfAClearingTarget() throws IOException {
        String source = attachments();
        int begin = source.indexOf("void beginFrame()");
        assertTrue(begin >= 0, "beginFrame exists");
        String body = source.substring(begin, source.indexOf("\n    }", begin));
        assertTrue(body.contains("for (TargetImage image : target.images)"),
                "the frame head arms BOTH sides of a ping-pong pair: a pass may "
                        + "write either side first, and arming only the write side "
                        + "left ordinary read-side draws loading stale content "
                        + "forever (hunt O-1)");
        assertTrue(body.contains("image.clearArmed = true"),
                "each image of a clearing target is armed");
        assertFalse(body.contains("target.write().clearArmed = true"),
                "the old write-side-only arming must not return");
    }

    @Test
    void attachmentsExposeTheOwnWriteSnapshot() throws IOException {
        String source = attachments();
        assertTrue(source.contains("void copyReadToOwnWrite(VkCommandBuffer cmd, String name)"),
                "the read-to-own-write snapshot seat exists");
        int seat = source.indexOf("void copyReadsToOwnWrites");
        assertTrue(seat >= 0, "the batched read-to-own-write snapshot seat exists");
        String body = source.substring(seat, source.indexOf("\n    }", seat));
        assertTrue(body.contains("vkCmdCopyImage"),
                "the snapshot is a level-0 image copy");
        assertTrue(body.contains("VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL"),
                "the read image returns to the sampled layout the pass flow expects");
    }

    @Test
    void translucentHalfSnapshotsFeedbackTargetsBeforeAttaching() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        int stage = executor.indexOf("private void runGBufferStage");
        assertTrue(stage >= 0, "runGBufferStage exists");
        String body = executor.substring(stage, executor.indexOf("\n    }", stage));
        int guard = body.indexOf("if (pass.translucent())");
        int snapshot = body.indexOf("attachments.copyReadsToOwnWrites(cmd, alternateOutputs)");
        int attach = body.indexOf("attachments.transitionToAttachment(cmd, output");
        assertTrue(guard >= 0, "the snapshot is translucent-half only - the opaque "
                + "half builds the frame's picture from scratch");
        assertTrue(snapshot > guard, "the snapshot runs under the translucent guard");
        assertTrue(attach > snapshot, "feedback write sides are seeded from the read "
                + "side before they are attached for drawing (hunt O-3)");
    }

    @Test
    void attachmentThenSampledTransitionsEmitTheCompositionBarriers() {
        PackAttachments.TargetImage image = new PackAttachments.TargetImage();
        image.image = 42L;
        assertEquals(VK_IMAGE_LAYOUT_UNDEFINED, image.layout);
        assertTrue(image.clearArmed, "a fresh image is armed for its first clear");
        java.util.List<PackAttachments.PendingBarrier> pending = new java.util.ArrayList<>();
        PackAttachments.recordAttachmentTransition(pending, image,
                VK_IMAGE_ASPECT_COLOR_BIT, 1, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        assertEquals(1, pending.size());
        assertEquals(VK_IMAGE_LAYOUT_UNDEFINED, pending.get(0).oldLayout());
        assertEquals(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, pending.get(0).newLayout());
        assertEquals(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, image.layout);
        assertTrue(image.attachmentWritePending, "the write is owed a visibility barrier");
        PackAttachments.recordSampledTransition(pending, image,
                VK_IMAGE_ASPECT_COLOR_BIT, 1, VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT);
        // The sampled transition chains onto the attachment one and folds:
        // one barrier, undefined to shader-read, at the flush.
        assertEquals(1, pending.size(), "chained transitions fold into one barrier");
        assertEquals(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, pending.get(0).newLayout());
        assertEquals(VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT, pending.get(0).dstStageMask(),
                "visibility is published to the consuming stage alone");
        assertEquals(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, image.layout);
        assertFalse(image.attachmentWritePending);
        // Already visible to fragment: a repeat sampled transition is free.
        PackAttachments.recordSampledTransition(pending, image,
                VK_IMAGE_ASPECT_COLOR_BIT, 1, VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT);
        assertEquals(1, pending.size(), "no redundant barrier for an already-visible stage");
    }

    @Test
    void rewritingAnAttachmentWithoutABarrierEmitsTheWawBarrier() {
        PackAttachments.TargetImage image = new PackAttachments.TargetImage();
        image.image = 43L;
        image.layout = VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
        java.util.List<PackAttachments.PendingBarrier> pending = new java.util.ArrayList<>();
        PackAttachments.recordAttachmentTransition(pending, image,
                VK_IMAGE_ASPECT_COLOR_BIT, 1, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        assertEquals(0, pending.size(), "first attachment use needs no barrier");
        PackAttachments.recordAttachmentTransition(pending, image,
                VK_IMAGE_ASPECT_COLOR_BIT, 1, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        assertEquals(1, pending.size(),
                "a second write with no intervening barrier gets the equal-layout WAW barrier");
        assertEquals(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, pending.get(0).oldLayout());
        assertEquals(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, pending.get(0).newLayout());
    }
}
