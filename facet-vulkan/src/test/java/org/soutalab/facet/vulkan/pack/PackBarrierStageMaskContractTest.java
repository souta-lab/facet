package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_GENERAL;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_UNDEFINED;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_TOP_OF_PIPE_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT;

/**
 * The P0-1 stage-mask contract: every layout the pack attachments
 * transition between maps to the precise pipeline stages that access an
 * image in that layout - never ALL_COMMANDS, whose full-pipeline drain
 * per transition was the frame's fixed synchronization tax, and never
 * zero, which would order nothing.
 */
class PackBarrierStageMaskContractTest {

    private static final int[] TRANSITIONED_LAYOUTS = {
            VK_IMAGE_LAYOUT_UNDEFINED,
            VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
            VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL,
            VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
            VK_IMAGE_LAYOUT_GENERAL,
            VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
            VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
    };

    @Test
    void noLayoutMapsToAllCommandsOrToNothing() {
        for (int layout : TRANSITIONED_LAYOUTS) {
            long mask = PackAttachments.stageMaskForLayout(layout);
            assertNotEquals(0L, mask, "layout " + layout + " must order its accesses");
            assertNotEquals(VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, mask,
                    "layout " + layout + " must not drain the whole pipeline");
            assertEquals(0L, mask & VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT,
                    "layout " + layout + " must not contain the ALL_COMMANDS bit");
        }
    }

    @Test
    void attachmentLayoutsMapToTheirAttachmentStages() {
        assertEquals(VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT,
                PackAttachments.stageMaskForLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL));
        assertEquals(VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT
                        | VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT,
                PackAttachments.stageMaskForLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL));
    }

    @Test
    void transferLayoutsMapToTheTransferStageOnly() {
        assertEquals(VK_PIPELINE_STAGE_2_TRANSFER_BIT,
                PackAttachments.stageMaskForLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL));
        assertEquals(VK_PIPELINE_STAGE_2_TRANSFER_BIT,
                PackAttachments.stageMaskForLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL));
    }

    @Test
    void sampledReadsAreBoundedToTheSamplingShaderStages() {
        long mask = PackAttachments.stageMaskForLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        assertTrue((mask & VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT) != 0L,
                "fragment sampling is the common case");
        assertTrue((mask & VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT) != 0L,
                "compute passes sample targets too");
        assertTrue((mask & VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT) != 0L,
                "pack vertex programs fetch textures (displacement)");
        assertEquals(0L, mask & (VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT
                        | VK_PIPELINE_STAGE_2_TRANSFER_BIT
                        | VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT
                        | VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT),
                "a sampled read waits on no attachment or transfer stage");
    }

    @Test
    void storageAccessIsBoundedToFragmentAndCompute() {
        long mask = PackAttachments.stageMaskForLayout(VK_IMAGE_LAYOUT_GENERAL);
        assertEquals(VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT
                        | VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, mask,
                "storage images are read and written by fragment and compute programs");
    }

    @Test
    void undefinedIsBoundedByTheTopOfThePipe() {
        assertEquals(VK_PIPELINE_STAGE_2_TOP_OF_PIPE_BIT,
                PackAttachments.stageMaskForLayout(VK_IMAGE_LAYOUT_UNDEFINED),
                "nothing has accessed an image in UNDEFINED: no stage waits");
    }
}
