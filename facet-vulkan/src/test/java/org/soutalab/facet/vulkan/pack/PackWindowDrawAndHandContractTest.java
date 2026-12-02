package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.Lane2CaptureLedger;
import org.soutalab.facet.core.shader.PackDrawData;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK13.VK_SHADER_STAGE_FRAGMENT_BIT;
import static org.lwjgl.vulkan.VK13.VK_SHADER_STAGE_GEOMETRY_BIT;
import static org.lwjgl.vulkan.VK13.VK_SHADER_STAGE_VERTEX_BIT;

/**
 * Regression contracts for the PR #459 real-GPU findings on RX 6400 (RADV) and UHD 630 (ANV):
 * <ul>
 *   <li>Single merged push-constant range covering [0, 12) across VERTEX|FRAGMENT|GEOMETRY so
 *       vkCreatePipelineLayout never violates VUID-VkPipelineLayoutCreateInfo-pPushConstantRanges-00292
 *       or VUID-VkGraphicsPipelineCreateInfo-layout-10069.</li>
 *   <li>Global record indexing into {@code windowDrawRing} so non-zero frame-in-flight slots
 *       push {@code slot * windowDrawCapacity + localIndex} matching the slice written by
 *       {@code nextWindowDraw} instead of reading slot 0's records.</li>
 *   <li>Translucent first-person hand draws (e.g. {@code RenderPlayer.renderRightArm} with
 *       {@code bipedRightArmwear}) route to {@code gbuffers_hand_water} (alpha-blended) while
 *       opaque hand draws remain on {@code gbuffers_hand}.</li>
 * </ul>
 */
final class PackWindowDrawAndHandContractTest {

    @Test
    void pushConstantRangeCoversBothFragCoordYAndDrawIndexWithoutStageOverlap() {
        int expectedStages = VK_SHADER_STAGE_VERTEX_BIT
                | VK_SHADER_STAGE_FRAGMENT_BIT
                | VK_SHADER_STAGE_GEOMETRY_BIT;
        assertEquals(expectedStages, PackDescriptorManager.PACK_PUSH_STAGE_FLAGS);
        assertEquals(PackDrawData.PUSH_OFFSET_BYTES + Integer.BYTES,
                PackDescriptorManager.PACK_PUSH_SIZE_BYTES);
        assertTrue(PackDescriptorManager.PACK_PUSH_SIZE_BYTES >= 12);
    }

    @Test
    void windowDrawRecordIndexIncludesFrameSlotBaseOffset() {
        int framesInFlight = 3;
        int capacity = 1024;
        assertEquals(0, PackFrameExecutor.windowDrawRecordIndex(0, framesInFlight, capacity, 0));
        assertEquals(7, PackFrameExecutor.windowDrawRecordIndex(0, framesInFlight, capacity, 7));
        assertEquals(1024, PackFrameExecutor.windowDrawRecordIndex(1, framesInFlight, capacity, 0));
        assertEquals(1031, PackFrameExecutor.windowDrawRecordIndex(1, framesInFlight, capacity, 7));
        assertEquals(2048, PackFrameExecutor.windowDrawRecordIndex(2, framesInFlight, capacity, 0));
        assertEquals(0, PackFrameExecutor.windowDrawRecordIndex(3, framesInFlight, capacity, 0));
    }

    @Test
    void handProgramRoutesTranslucentDrawsToGbUffersHandWater() {
        Lane2CaptureLedger.Input opaqueHand = new Lane2CaptureLedger.Input(
                1L, Lane2CaptureLedger.InputKind.HAND, false, true, 4, 24, 7, 10, true,
                Lane2CaptureLedger.SkySubStage.NONE, false);
        Lane2CaptureLedger.Input translucentHand = new Lane2CaptureLedger.Input(
                2L, Lane2CaptureLedger.InputKind.HAND, true, true, 4, 24, 7, 106, true,
                Lane2CaptureLedger.SkySubStage.NONE, false);
        assertEquals("gbuffers_hand", opaqueHand.programName());
        assertEquals("gbuffers_hand_water", translucentHand.programName());
    }
}
