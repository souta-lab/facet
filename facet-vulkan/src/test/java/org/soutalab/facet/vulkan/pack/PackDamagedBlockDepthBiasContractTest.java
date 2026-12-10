package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;

/**
 * Item 25 residual (q-facet-v040-1051): vanilla draws the block-break overlay
 * under {@code glPolygonOffset(-3, -3)}, but the pack pipeline factory used to
 * fix {@code depthBiasEnable(false)} for every program, so the DESTROY window
 * (served solely by {@code gbuffers_damagedblock}) replayed the overlay with
 * no depth bias at all. The bias is baked statically into that one program's
 * pipelines: units -&gt; constantFactor, factor -&gt; slopeFactor (the BH-11
 * GL-to-Vulkan mapping the non-pack Lane 2 replay already uses).
 */
class PackDamagedBlockDepthBiasContractTest {

    @Test
    void onlyTheDamagedBlockProgramBakesTheBias() {
        assertTrue(PackPipelineFactory.bakesDamagedBlockDepthBias("gbuffers_damagedblock"));
        assertFalse(PackPipelineFactory.bakesDamagedBlockDepthBias("gbuffers_terrain"));
        assertFalse(PackPipelineFactory.bakesDamagedBlockDepthBias("gbuffers_entities"));
        assertFalse(PackPipelineFactory.bakesDamagedBlockDepthBias(null));
    }

    @Test
    void bakedValuesAreVanillasPolygonOffset() {
        assertEquals(-3.0f, PackPipelineFactory.DAMAGED_BLOCK_DEPTH_BIAS_CONSTANT);
        assertEquals(-3.0f, PackPipelineFactory.DAMAGED_BLOCK_DEPTH_BIAS_SLOPE);
    }

    @Test
    void biasCarryingRequestKeepsItsValues() {
        var request = new PackPipelineFactory.GraphicsRequest(
                "gbuffers_damagedblock@854x480/[44]/124", new int[0], new int[0], null, 0L,
                List.of(44), 124, null,
                true, false, false, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST,
                org.soutalab.facet.core.shader.DepthCompareOp.DEFAULT,
                true,
                PackPipelineFactory.DAMAGED_BLOCK_DEPTH_BIAS_CONSTANT,
                PackPipelineFactory.DAMAGED_BLOCK_DEPTH_BIAS_SLOPE);
        assertTrue(request.depthBiasEnable());
        assertEquals(-3.0f, request.depthBiasConstantFactor());
        assertEquals(-3.0f, request.depthBiasSlopeFactor());
    }

    @Test
    void legacyRequestShapeDefaultsToNoBias() {
        var request = new PackPipelineFactory.GraphicsRequest(
                "gbuffers_terrain@854x480/[44]/124", new int[0], new int[0], null, 0L,
                List.of(44), 124, null,
                true, true, true, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST,
                org.soutalab.facet.core.shader.DepthCompareOp.DEFAULT);
        assertFalse(request.depthBiasEnable());
        assertEquals(0.0f, request.depthBiasConstantFactor());
        assertEquals(0.0f, request.depthBiasSlopeFactor());
    }
}
