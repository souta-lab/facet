package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkRenderingAttachmentInfo;

import java.lang.reflect.Field;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The final-stage layout contract (diagnosis T1-4a, Wave 0): the pack's final
 * stage and the final poison render into the shared frame target, whose colour
 * image sits in {@code VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL} for the whole
 * pack window - {@code GllessFrameTarget.COLOR_RENDER_LAYOUT}, the layout its
 * acquire/release barriers move the image to at {@code beginPackRecording} and
 * keep it in. (It sat in GENERAL until the colour-layout conversion; declaring
 * the attachment-optimal layout for a GENERAL image was
 * VUID-VkRenderingAttachmentInfo-imageLayout-09592, measured in G3 on every
 * pack frame - the same VUID the declaration now has to match from the other
 * side.) Dynamic rendering performs no implicit layout transition. The
 * contract is two-sided:
 *
 * <ul>
 *   <li>the two seats that render into the shared frame target (the final stage
 *       in {@code runFullscreenPass} when a swapchain target is supplied, and
 *       {@code applyFinalPoison}) declare the layout the image is in, through
 *       the executor's {@code FRAME_TARGET_COLOR_LAYOUT};</li>
 *   <li>every other seat keeps the attachment-optimal declaration, because
 *       pack-owned attachments are transitioned to that layout before they are
 *       rendered into ({@code PackAttachments.transitionWriteToAttachment}).</li>
 * </ul>
 *
 * The seat pins below are structural (which layout each seat declares needs a
 * live command buffer to execute, so it is a code-shape contract per
 * AGENTS.md); the layout constants and the attachment-info struct seat are
 * executed directly in this class.
 *
 * The independentBlend half of T1-4 (VUID-00605) is not this contract's
 * subject: it was already resolved by the R-140 landing and is pinned by
 * {@link PackIndependentBlendContractTest}.
 */
class PackFinalLayoutContractTest {

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        String text = Files.isRegularFile(direct)
                ? Files.readString(direct)
                : Files.readString(Path.of("facet-vulkan").resolve(direct));
        return text.replace("\r\n", "\n");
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

    private static String bodyOf(String text, String signature) {
        int start = text.indexOf(signature);
        assertTrue(start >= 0, "seat exists: " + signature);
        return text.substring(start, text.indexOf("\n    }", start));
    }

    @Test
    void frameTargetColourLayoutIsAttachmentOptimalOnBothSides() throws IOException {
        String frameTarget = source("org/soutalab/facet/vulkan/GllessFrameTarget.java");
        assertEquals(1, occurrences(frameTarget,
                        "static final int COLOR_RENDER_LAYOUT ="
                                + " org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;"),
                "the shared frame target's colour image sits in COLOR_ATTACHMENT_OPTIMAL while it renders");
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertEquals(1, occurrences(executor,
                        "FRAME_TARGET_COLOR_LAYOUT = VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;"),
                "the executor's declaration constant names the same layout the image is in");
    }

    @Test
    void trackedBeginHelperHasOneRawCallWithAnExplicitLayoutForm() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertEquals(1, occurrences(executor, "VulkanDynamicRendering.beginRendering"),
                "the raw dynamic-rendering call survives only inside the tracked helper");
        assertTrue(executor.contains("beginRendering(cmd, stack, targets, clearColors,"
                        + " VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);"),
                "the default form keeps the attachment-optimal declaration for pack-owned targets");
        assertTrue(executor.contains("beginRendering(cmd, stack, targets, clearColors, colorLayout,"
                        + "\n                VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);")
                        || executor.contains("colorLayout, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL, false);"),
                "the explicit form defaults to the depth-stencil attachment layout with no stencil");
        assertTrue(executor.contains("colorLayout, depthLayout, false);")
                        || executor.contains("colorLayout, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL, false);"),
                "the raw dynamic-rendering helper passes colorLayout and depthLayout with no stencil");
    }

    @Test
    void finalStageDeclaresTheFrameTargetLayoutOnlyForTheSwapchainSeat() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        String body = bodyOf(executor, "private boolean runFullscreenPass");
        assertTrue(body.contains("beginRendering(cmd, stack, targets, null, FRAME_TARGET_COLOR_LAYOUT);"),
                "the final stage declares the layout the shared frame target's image is in");
        assertTrue(body.contains("beginRendering(cmd, stack, targets, clearColorsOf(outputs));"),
                "the pack-owned seats of the same method keep the attachment-optimal default");
    }

    @Test
    void finalPoisonDeclaresTheFrameTargetLayout() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        String body = bodyOf(executor, "private void applyFinalPoison");
        assertTrue(body.contains(
                        "beginRendering(cmd, stack, targets, clearColors, FRAME_TARGET_COLOR_LAYOUT);"),
                "the poison scope renders into the same target and declares the same layout");
    }

    /** Executed: both layout constants resolve to attachment-optimal, never GENERAL. */
    @Test
    void layoutConstantsExecuteToAttachmentOptimal() throws Exception {
        Field frame = Class.forName("org.soutalab.facet.vulkan.GllessFrameTarget")
                .getDeclaredField("COLOR_RENDER_LAYOUT");
        frame.setAccessible(true);
        Field executor = PackFrameExecutor.class.getDeclaredField("FRAME_TARGET_COLOR_LAYOUT");
        executor.setAccessible(true);
        assertEquals(VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, frame.getInt(null));
        assertEquals(frame.getInt(null), executor.getInt(null),
                "declaration layout must equal the layout the image sits in");
        assertNotEquals(VK10.VK_IMAGE_LAYOUT_GENERAL, frame.getInt(null));
        assertNotEquals(VK10.VK_IMAGE_LAYOUT_GENERAL, executor.getInt(null));
    }

    /** Executed: the attachment-info struct carries the declared layout verbatim. */
    @Test
    void attachmentInfoStructCarriesDeclaredLayout() throws Exception {
        Field executor = PackFrameExecutor.class.getDeclaredField("FRAME_TARGET_COLOR_LAYOUT");
        executor.setAccessible(true);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkRenderingAttachmentInfo info = VkRenderingAttachmentInfo.calloc(stack)
                    .sType$Default()
                    .imageView(0x1234L)
                    .imageLayout(executor.getInt(null))
                    .loadOp(VK10.VK_ATTACHMENT_LOAD_OP_LOAD)
                    .storeOp(VK10.VK_ATTACHMENT_STORE_OP_STORE);
            assertEquals(VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, info.imageLayout());
            assertEquals(0x1234L, info.imageView());
        }
    }
}
