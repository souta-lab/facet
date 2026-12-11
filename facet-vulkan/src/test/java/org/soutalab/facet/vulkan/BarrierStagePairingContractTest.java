package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_TRANSFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_VERTEX_SHADER_BIT;

/**
 * Regression pin for DS-11 / DS-12 (PERF-BUG-HUNT 2026-12-04, q-facet-v040-0181/0182): a
 * pipeline barrier's stage scope must pair with the accesses the barrier itself declares. The
 * masked-clear barriers in {@link GllessFrameTarget} and the depth copy's barriers in
 * {@link CopyReadSide} named the full consumer set / {@code ALL_COMMANDS} on sides whose
 * declared access happens in one or two stages, ordering unrelated stages against the work
 * for no declared access.
 *
 * <p>Execution half: the stage/access pairing tables are driven directly for every layout
 * class, including the conservative fallbacks. The two source pins below are the structural
 * remainder per AGENTS.md: which helper a recorded barrier names is a code-shape contract
 * that only a device recording could observe.
 */
final class BarrierStagePairingContractTest {

    private static final int SHADER_STAGES = VK_PIPELINE_STAGE_VERTEX_SHADER_BIT
            | VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
    private static final int FRAGMENT_TESTS_STAGES = VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT
            | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;

    @Test
    void maskedColorPreBarrierDestinationIsTheAttachmentStageAlone() {
        // The pre-barrier's only destination access is COLOR_ATTACHMENT_WRITE.
        assertEquals(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
                GllessFrameTarget.maskedColorPreBarrierDstStage());
    }

    @Test
    void maskedClearHandBackSourcePairsWithItsDeclaredAccesses() {
        // Colour half alone: the masked draw's attachment write. With the depth half: plus the
        // depth clear's transfer write.
        assertEquals(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
                GllessFrameTarget.maskedClearToAttachmentSrcStage(false));
        assertEquals(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                GllessFrameTarget.maskedClearToAttachmentSrcStage(true));
    }

    @Test
    void depthLayoutStagePairsWithDepthLayoutAccess() {
        assertEquals(VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                CopyReadSide.depthLayoutStage(VK_IMAGE_LAYOUT_UNDEFINED));
        assertEquals(VK_PIPELINE_STAGE_TRANSFER_BIT,
                CopyReadSide.depthLayoutStage(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL));
        assertEquals(VK_PIPELINE_STAGE_TRANSFER_BIT,
                CopyReadSide.depthLayoutStage(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL));
        assertEquals(SHADER_STAGES,
                CopyReadSide.depthLayoutStage(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
        assertEquals(FRAGMENT_TESTS_STAGES,
                CopyReadSide.depthLayoutStage(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL));
        // A layout that pins no usage keeps the conservative full scope.
        assertEquals(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                CopyReadSide.depthLayoutStage(VK_IMAGE_LAYOUT_GENERAL));
    }

    @Test
    void maskedClearBarriersUseThePairedStageHelpers() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/org/soutalab/facet/vulkan/GllessFrameTarget.java"));
        int pre = source.indexOf("private void recordMaskedColorPreBarrier");
        int post = source.indexOf("private void recordMaskedFrameClearToAttachment");
        assertTrue(pre >= 0 && post > pre);
        assertTrue(source.substring(pre, post).contains("maskedColorPreBarrierDstStage()"),
                "recordMaskedColorPreBarrier must scope its destination by the paired helper");
        int end = source.indexOf("private void recordGameClearsToTransfer", post);
        assertTrue(source.substring(post, end).contains("maskedClearToAttachmentSrcStage(depth)"),
                "recordMaskedFrameClearToAttachment must scope its source by the paired helper");
    }

    @Test
    void depthCopyBarriersUseTheLayoutStagePairing() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java"));
        int start = source.indexOf("public String facet$serveDepthCopy");
        int end = source.indexOf("static String facet$layoutName", start);
        assertTrue(start >= 0 && end > start);
        String body = source.substring(start, end);
        assertTrue(body.contains("depthLayoutStage(sourceFrom) | depthLayoutStage(destFrom)"),
                "the depth copy's first barrier must scope its source by the layouts it serves from");
        assertTrue(body.contains("DEPTH_COPY_HAND_BACK_STAGES"),
                "the depth copy's hand-back barrier must use the paired destination stages");
    }

    @Test
    void depthLayoutAccessPairsWithTheStageForEveryLayoutClass() throws Exception {
        // The access half of the pairing, executed via reflection (private seat).
        java.lang.reflect.Method access = CopyReadSide.class.getDeclaredMethod("depthLayoutAccess", int.class);
        access.setAccessible(true);
        assertEquals(0, access.invoke(null, VK_IMAGE_LAYOUT_UNDEFINED));
        assertEquals(org.lwjgl.vulkan.VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                access.invoke(null, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL));
        assertEquals(org.lwjgl.vulkan.VK10.VK_ACCESS_TRANSFER_READ_BIT,
                access.invoke(null, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL));
        assertEquals(org.lwjgl.vulkan.VK10.VK_ACCESS_SHADER_READ_BIT,
                access.invoke(null, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
        int depthAccess = org.lwjgl.vulkan.VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT
                | org.lwjgl.vulkan.VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
        assertEquals(depthAccess, access.invoke(null, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL));
        assertEquals(depthAccess, access.invoke(null, VK_IMAGE_LAYOUT_GENERAL),
                "an unpinned layout keeps the depth attachment access pair");
    }

    @Test
    void unpinnedLayoutsKeepTheConservativeFullStageScope() {
        assertEquals(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                CopyReadSide.depthLayoutStage(org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL));
        assertEquals(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                CopyReadSide.depthLayoutStage(org.lwjgl.vulkan.KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR));
        assertEquals(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, CopyReadSide.depthLayoutStage(-1));
    }

    @Test
    void handBackStagesAreExactlyTheDepthConsumers() throws Exception {
        java.lang.reflect.Field field = CopyReadSide.class.getDeclaredField("DEPTH_COPY_HAND_BACK_STAGES");
        field.setAccessible(true);
        int stages = field.getInt(null);
        assertEquals(FRAGMENT_TESTS_STAGES | SHADER_STAGES, stages);
        assertEquals(0, stages & VK_PIPELINE_STAGE_TRANSFER_BIT, "the copy itself is not a hand-back consumer");
        assertEquals(0, stages & VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT);
        assertEquals(0, stages & VK_PIPELINE_STAGE_ALL_COMMANDS_BIT);
    }
}
