package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK10;
import org.soutalab.facet.core.shader.DescriptorBindingPlan;
import org.soutalab.facet.core.shader.ShaderStage;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * q-facet-v040-0913: the VkDescriptorSetLayout rows are generated from the binding plan
 * (single source), so a binding the vertex shader reads can never again lose
 * VK_SHADER_STAGE_VERTEX_BIT in the layout. The pre-fix hand-written stageFlags gave
 * binding 7 (lightMap) and binding 8 (FogBlock) FRAGMENT only while the vertex shader
 * reads both — a VUID-VkGraphicsPipelineCreateInfo-layout-00756 violation that hid the
 * lightmap from the vertex stage and rendered vanilla terrain black.
 */
class Lane1SetLayoutStageFlagsContractTest {

    @Test
    void visibilityMaskAndFogUseDifferentDescriptorTypesAtBindingEight() {
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var visibility = Lane1TerrainFrontend.bufferWrite(stack, 1L, 8, 2L, 128L);
            var fog = Lane1TerrainFrontend.uniformBufferWrite(stack, 3L, 8, 4L, 64L);
            assertEquals(8, visibility.dstBinding());
            assertEquals(8, fog.dstBinding());
            assertEquals(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, visibility.descriptorType());
            assertEquals(rowsByBinding(false).get(8).descriptorType(), fog.descriptorType());
        }
    }

    private static Map<Integer, Lane1TerrainFrontend.SetLayoutBinding> rowsByBinding(boolean capture) {
        return Lane1TerrainFrontend.setLayoutBindings(capture).stream()
                .collect(Collectors.toMap(Lane1TerrainFrontend.SetLayoutBinding::binding, Function.identity()));
    }

    private static int expectedStageFlags(EnumSet<ShaderStage> stages) {
        int flags = 0;
        for (ShaderStage stage : stages) {
            flags |= switch (stage) {
                case VERTEX -> VK10.VK_SHADER_STAGE_VERTEX_BIT;
                case FRAGMENT -> VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
                case GEOMETRY -> VK10.VK_SHADER_STAGE_GEOMETRY_BIT;
                case COMPUTE -> VK10.VK_SHADER_STAGE_COMPUTE_BIT;
            };
        }
        return flags;
    }

    private static int expectedDescriptorType(DescriptorBindingPlan.Kind kind) {
        return switch (kind) {
            case STORAGE_BUFFER -> VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
            case COMBINED_IMAGE_SAMPLER -> VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
            case UNIFORM_BUFFER -> VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
            case SAMPLER -> VK10.VK_DESCRIPTOR_TYPE_SAMPLER;
            case SAMPLED_IMAGE -> VK10.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE;
            case STORAGE_IMAGE -> VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
        };
    }

    @Test
    void layoutRowsMatchTheBindingPlanExactly() {
        for (boolean capture : new boolean[]{false, true}) {
            DescriptorBindingPlan plan = capture
                    ? Lane1TerrainFrontend.captureBindingPlan()
                    : Lane1TerrainFrontend.bindingPlan();
            List<Lane1TerrainFrontend.SetLayoutBinding> rows =
                    Lane1TerrainFrontend.setLayoutBindings(capture);
            assertEquals(plan.bindings().size(), rows.size(), "capture=" + capture);
            for (int i = 0; i < rows.size(); i++) {
                DescriptorBindingPlan.Binding binding = plan.bindings().get(i);
                Lane1TerrainFrontend.SetLayoutBinding row = rows.get(i);
                assertEquals(binding.binding(), row.binding(), "capture=" + capture + " row " + i);
                assertEquals(expectedDescriptorType(binding.kind()), row.descriptorType(),
                        "binding " + binding.binding());
                assertEquals(binding.descriptorCount(), row.descriptorCount(),
                        "binding " + binding.binding());
                assertEquals(expectedStageFlags(binding.stages()), row.stageFlags(),
                        "binding " + binding.binding());
            }
        }
    }

    @Test
    void lightMapAndFogBlockAreVisibleToTheVertexStage() {
        for (boolean capture : new boolean[]{false, true}) {
            Map<Integer, Lane1TerrainFrontend.SetLayoutBinding> rows = rowsByBinding(capture);
            int vertexAndFragment = VK10.VK_SHADER_STAGE_VERTEX_BIT | VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
            assertEquals(vertexAndFragment, rows.get(7).stageFlags(),
                    "binding 7 (lightMap) must be visible to the vertex stage, capture=" + capture);
            assertEquals(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, rows.get(7).descriptorType());
            assertEquals(vertexAndFragment, rows.get(8).stageFlags(),
                    "binding 8 (FogBlock) must be visible to the vertex stage, capture=" + capture);
            assertEquals(VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, rows.get(8).descriptorType());
        }
    }

    @Test
    void captureBindingStaysFragmentOnlyUntilAVertexCaptureExists() {
        Map<Integer, Lane1TerrainFrontend.SetLayoutBinding> rows = rowsByBinding(true);
        assertTrue(rows.containsKey(SampledTexelCapture.CAPTURE_BINDING));
        assertEquals(VK10.VK_SHADER_STAGE_FRAGMENT_BIT,
                rows.get(SampledTexelCapture.CAPTURE_BINDING).stageFlags(),
                "the capture buffer is written by the fragment stage alone today; "
                        + "a vertex-stage capture must widen captureBindingPlan(), not the layout");
        assertEquals(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                rows.get(SampledTexelCapture.CAPTURE_BINDING).descriptorType());
    }
}
