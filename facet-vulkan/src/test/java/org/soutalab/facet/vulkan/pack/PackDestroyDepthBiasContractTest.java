package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Item 25 residual contract (q-facet-v040-1051): vanilla draws the destroy-progress
 * overlay under {@code glPolygonOffset(-3, -3)}, the Lane 2 immediate path replays
 * that offset per group, but the pack path fixed {@code depthBiasEnable(false)} in
 * every pipeline it built, so the DESTROY window (render stage 13, program
 * {@code gbuffers_damagedblock}) drew at the block surface's own depth. The fix
 * bakes the offset statically into that one program's pipeline: the window is
 * single-program by construction, so no per-group propagation is needed.
 * <p>
 * Execution form: the baked constants, the enable decision and the request
 * record that carries the pair into the factory are driven directly. The two
 * device-bound seats - the factory's rasterization state consuming the request
 * pair, and the executor scoping the request to {@code gbuffers_damagedblock}
 * alone (every other program requesting (0, 0)) - need a live device / pack
 * frame and are structural, documented here per AGENTS.md.
 */
class PackDestroyDepthBiasContractTest {

    @Test
    void theBakedBiasIsVanillasPolygonOffset() {
        assertEquals(-3.0f, PackPipelineFactory.DESTROY_DEPTH_BIAS_CONSTANT_FACTOR,
                "GL units -3 maps to the Vulkan constant factor (BH-11 mapping)");
        assertEquals(-3.0f, PackPipelineFactory.DESTROY_DEPTH_BIAS_SLOPE_FACTOR,
                "GL factor -3 maps to the Vulkan slope factor (BH-11 mapping)");
    }

    @Test
    void onlyANonZeroBiasPairEnablesPipelineDepthBias() {
        assertFalse(PackPipelineFactory.depthBiasEnabled(0.0f, 0.0f),
                "every pre-fix request carries (0, 0) and must stay bias-free");
        assertTrue(PackPipelineFactory.depthBiasEnabled(
                PackPipelineFactory.DESTROY_DEPTH_BIAS_CONSTANT_FACTOR,
                PackPipelineFactory.DESTROY_DEPTH_BIAS_SLOPE_FACTOR));
        assertTrue(PackPipelineFactory.depthBiasEnabled(-3.0f, 0.0f),
                "either factor alone turns the bias on");
        assertTrue(PackPipelineFactory.depthBiasEnabled(0.0f, -3.0f),
                "either factor alone turns the bias on");
    }

    @Test
    void theRequestCarriesTheBiasPairToTheFactory() {
        // The convenience constructors every non-destroy seat uses carry
        // (0, 0): bias-free by construction, not by a factory default.
        PackPipelineFactory.GraphicsRequest plain = new PackPipelineFactory.GraphicsRequest(
                "gbuffers_basic", new int[0], new int[0], null, 0L,
                List.of(), 0, null, true, true, false, 0, null);
        assertEquals(0.0f, plain.depthBiasConstantFactor());
        assertEquals(0.0f, plain.depthBiasSlopeFactor());
        assertFalse(PackPipelineFactory.depthBiasEnabled(
                plain.depthBiasConstantFactor(), plain.depthBiasSlopeFactor()));

        // The full request the executor builds for the destroy window
        // carries the baked pair through to the factory unchanged.
        PackPipelineFactory.GraphicsRequest destroy = new PackPipelineFactory.GraphicsRequest(
                "gbuffers_damagedblock/destroyBias", new int[0], new int[0], null, 0L,
                List.of(), 0, null, true, true, false, 0, null,
                false, false, 0.0f, 1.0f, false,
                PackPipelineFactory.DESTROY_DEPTH_BIAS_CONSTANT_FACTOR,
                PackPipelineFactory.DESTROY_DEPTH_BIAS_SLOPE_FACTOR);
        assertEquals(-3.0f, destroy.depthBiasConstantFactor());
        assertEquals(-3.0f, destroy.depthBiasSlopeFactor());
        assertTrue(PackPipelineFactory.depthBiasEnabled(
                destroy.depthBiasConstantFactor(), destroy.depthBiasSlopeFactor()),
                "the rasterization state is request-driven, not fixed false");
    }
}
