package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

/**
 * Item 25 residual (q-facet-v040-1051): vanilla brackets the break overlay's
 * draws with glPolygonOffset(-3, -3), but the pack DESTROY window replayed it
 * with depthBiasEnable(false) fixed in the pipeline factory, so the offset
 * never reached the damaged-block draw. The DESTROY capture is single-program
 * (gbuffers_damagedblock), so the factory bakes vanilla's fixed value into
 * that program's pipeline only; every other window program stays bias-free.
 */
class PackDestroyDepthBiasContractTest {

    @Test
    void damagedBlockCarriesVanillaPolygonOffset() {
        assertArrayEquals(new float[]{-3.0f, -3.0f},
                PackPipelineFactory.windowDepthBias("gbuffers_damagedblock"));
    }

    @Test
    void otherWindowProgramsStayBiasFree() {
        assertArrayEquals(new float[]{0.0f, 0.0f},
                PackPipelineFactory.windowDepthBias("gbuffers_entities"));
        assertArrayEquals(new float[]{0.0f, 0.0f},
                PackPipelineFactory.windowDepthBias(null));
    }
}
