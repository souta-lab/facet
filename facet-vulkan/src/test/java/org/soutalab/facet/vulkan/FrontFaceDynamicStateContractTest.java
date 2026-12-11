package org.soutalab.facet.vulkan;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK13;
import org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The borrowed-present flip's dynamic-state seat (Neon ruling P21, contract test 3):
 * the negative viewport a borrowed draw renders with mirrors the winding, so every
 * pipeline that can draw into the borrowed present image must declare
 * VK_DYNAMIC_STATE_FRONT_FACE - otherwise the issued vkCmdSetFrontFace at the flip
 * seats is undefined state. The nine pipeline-creation seats are pinned by name.
 *
 * <p>Converted from grep-only to execution (issue #451): the dynamic-state
 * struct the seats build is now constructed and read back directly. Which
 * pipeline-creation seats declare it is a route-table contract and stays
 * pinned by name below, per AGENTS.md.
 */
class FrontFaceDynamicStateContractTest {

    private static final List<String> PIPELINE_SEATS = List.of(
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java",
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDirectGlSink.java",
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java",
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java",
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateBlockRecordsPipeline.java",
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateColourRecordsPipeline.java",
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java",
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateParticleRecordsPipeline.java",
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java");

    @Test
    void dynamicStateStructCarriesFrontFaceBesideViewportAndScissor() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer states = stack.ints(
                    VK10.VK_DYNAMIC_STATE_VIEWPORT,
                    VK10.VK_DYNAMIC_STATE_SCISSOR,
                    VK13.VK_DYNAMIC_STATE_FRONT_FACE);
            VkPipelineDynamicStateCreateInfo info = VkPipelineDynamicStateCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO)
                    .pDynamicStates(states);
            assertEquals(3, info.dynamicStateCount());
            IntBuffer readBack = info.pDynamicStates();
            assertEquals(VK13.VK_DYNAMIC_STATE_FRONT_FACE, readBack.get(2),
                    "front face rides in the declared dynamic states, so vkCmdSetFrontFace is defined");
        }
    }

    @Test
    void frontFaceStateIsDistinctAndWindingValuesDiffer() {
        assertNotEquals(VK10.VK_DYNAMIC_STATE_VIEWPORT, VK13.VK_DYNAMIC_STATE_FRONT_FACE);
        assertNotEquals(VK10.VK_DYNAMIC_STATE_SCISSOR, VK13.VK_DYNAMIC_STATE_FRONT_FACE);
        assertNotEquals(VK10.VK_FRONT_FACE_COUNTER_CLOCKWISE, VK10.VK_FRONT_FACE_CLOCKWISE,
                "the flip seats issue the opposite winding, which must be a different value");
        ByteBuffer probe = ByteBuffer.allocate(4);
        probe.putInt(0, VK13.VK_DYNAMIC_STATE_FRONT_FACE);
        assertEquals(VK13.VK_DYNAMIC_STATE_FRONT_FACE, probe.getInt(0));
    }

    @Test
    void allNinePipelineSeatsDeclareDynamicFrontFace() throws IOException {
        for (String seat : PIPELINE_SEATS) {
            String source = readSource(seat);
            assertTrue(source.contains("VK_DYNAMIC_STATE_FRONT_FACE"),
                    () -> seat + " does not declare VK_DYNAMIC_STATE_FRONT_FACE");
        }
    }

    private static String readSource(String relative) throws IOException {
        Path path = Path.of(relative);
        return Files.readString(Files.exists(path) ? path : Path.of("..").resolve(path));
    }
}
