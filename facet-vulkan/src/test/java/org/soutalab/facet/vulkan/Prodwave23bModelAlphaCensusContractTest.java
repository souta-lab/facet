package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins the arithmetic of the FACET_MODEL_RECORDS alpha census (prodwave23b, q-facet-v040-0785):
 * the noDiscard share the Early-Z gate reads is an integer permille over the frame's own
 * noDiscard + discard total, and an empty frame reports 0 rather than dividing by zero.
 * The counting seats themselves (pipelineFor for runs, writeInstance for instances) are
 * device-side and are exercised by the census leg, not here.
 */
class Prodwave23bModelAlphaCensusContractTest {

    @Test
    void emptyFrameReportsZero() {
        assertEquals(0, VulkanModelInstances.censusPermille(0, 0));
    }

    @Test
    void allNoDiscardIsFullPermille() {
        assertEquals(1000, VulkanModelInstances.censusPermille(10, 10));
    }

    @Test
    void gateThresholdIsTenPercent() {
        // The gate: below 100 permille (10%) the Early-Z split is deferred, at or above it proceeds.
        assertEquals(99, VulkanModelInstances.censusPermille(99, 1000));
        assertEquals(100, VulkanModelInstances.censusPermille(100, 1000));
        assertEquals(100, VulkanModelInstances.censusPermille(1, 10));
    }

    @Test
    void permilleFloors() {
        assertEquals(333, VulkanModelInstances.censusPermille(1, 3));
        assertEquals(666, VulkanModelInstances.censusPermille(2, 3));
    }
}
