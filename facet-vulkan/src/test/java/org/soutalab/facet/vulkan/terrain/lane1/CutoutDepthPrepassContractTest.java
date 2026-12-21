package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * q-facet-v040-2459: the Lane 1 cutout depth prepass (the pack path's
 * DEPTH_PREPASS shape ported to the vanilla path). Cutout is the only opaque
 * terrain kind whose fragment stage carries {@code discard}, so it has no
 * Early-Z variant and every occluded fragment paid the full fetch +
 * merged-light reconstruction before the late depth test rejected it
 * (q-2430: lane1_cutout 1450us of a 2563us whole-frame GPU, RX 6400,
 * Enigmatica 2: Expert - Extended 1.93a, validation on). These pins hold
 * the pure decision surface of the two-phase bind: which seats take it,
 * and that the three bind modes stay distinct pipeline-key citizens.
 */
class CutoutDepthPrepassContractTest {

    @Test
    void prepassRunsOnlyForMainCutoutOnTheShellSeatWithoutCapture() {
        assertTrue(Lane1TerrainFrontend.cutoutDepthPrepassActive(true, true, false),
                "shell seat + MAIN_CUTOUT + no capture: two phases");
        assertFalse(Lane1TerrainFrontend.cutoutDepthPrepassActive(false, true, false),
                "non-shell seats (pack snapshot replay, worker capture) keep the single pass");
        assertFalse(Lane1TerrainFrontend.cutoutDepthPrepassActive(true, false, false),
                "non-cutout kinds keep the single pass");
        assertFalse(Lane1TerrainFrontend.cutoutDepthPrepassActive(true, true, true),
                "capture-armed frames keep the single pass: capture fragments must not run twice");
    }

    @Test
    void bindModesAreDistinct() {
        assertEquals(0, Lane1TerrainFrontend.BIND_MODE_NORMAL);
        assertEquals(1, Lane1TerrainFrontend.BIND_MODE_DEPTH_PREPASS);
        assertEquals(2, Lane1TerrainFrontend.BIND_MODE_EQUAL_COLOR);
    }
}
