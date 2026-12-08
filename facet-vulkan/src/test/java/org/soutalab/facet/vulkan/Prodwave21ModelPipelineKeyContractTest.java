package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * Pins the model-instance pipeline key normalisation (prodwave21): the per-instance slots
 * (alpha reference, lighting, alpha function value, combine) ride in the instance record and
 * must not split pipelines, while every fixed-function slot the pipeline bakes still must,
 * and the one alpha-test bit that survives is whether the stage can discard at all.
 */
class Prodwave21ModelPipelineKeyContractTest {

    private static int[] baseState() {
        int[] state = new int[16];
        state[0] = 1;    // blend
        state[1] = 6;    // src colour factor (Vk)
        state[2] = 7;    // dst colour factor (Vk)
        state[3] = 1;    // depth test
        state[4] = 1;    // depth write
        state[5] = 513;  // encoded cull
        state[6] = Float.floatToIntBits(0.5f); // alpha reference (per-instance)
        state[7] = 515;  // depth func (GL)
        state[8] = 1;    // lighting (per-instance)
        state[9] = 1;    // src alpha factor (Vk)
        state[10] = 7;   // dst alpha factor (Vk)
        state[11] = 15;  // colour write mask
        state[12] = 0;   // colour op (Vk ADD)
        state[13] = 0;   // alpha op (Vk ADD)
        state[14] = 0x0204; // alpha function GL_GREATER (per-instance value)
        state[15] = 0;   // combine flag (per-instance)
        return state;
    }

    @Test
    void perInstanceSlotsDoNotSplitThePipelineKey() {
        int[] base = baseState();
        long key = VulkanModelInstances.facet$pipelineStateKey(base);

        int[] other = baseState();
        other[6] = Float.floatToIntBits(0.1f);
        other[8] = 0;
        other[14] = 0x0206; // GL_GEQUAL: a different comparison, still a discarding one
        other[15] = 1;
        assertEquals(key, VulkanModelInstances.facet$pipelineStateKey(other));
    }

    @Test
    void noDiscardIsTheOneAlphaBitThatSurvives() {
        int[] discarding = baseState();
        int[] noDiscard = baseState();
        noDiscard[14] = 0;
        noDiscard[6] = 0;
        assertNotEquals(VulkanModelInstances.facet$pipelineStateKey(discarding),
                VulkanModelInstances.facet$pipelineStateKey(noDiscard));
    }

    @Test
    void fixedFunctionSlotsStillSplitThePipelineKey() {
        long key = VulkanModelInstances.facet$pipelineStateKey(baseState());
        int[] slots = {0, 1, 2, 3, 4, 5, 7, 9, 10, 11, 12, 13};
        for (int slot : slots) {
            int[] changed = baseState();
            changed[slot] += 1;
            assertNotEquals(key, VulkanModelInstances.facet$pipelineStateKey(changed),
                    "slot " + slot + " must stay in the pipeline key");
        }
    }
}
