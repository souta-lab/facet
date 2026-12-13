package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression tests for #1542: copying pack {@code depthtex0} into the main target's depth
 * attachment before held Lane 3 draws settle onto the main target.
 */
class PackDepthCopyForHeldLane3Test {

    @Test
    void copyGateRequiresBothFinalDrawnAndHeldLane3() {
        assertFalse(PackFrameExecutor.shouldCopyPackDepthToMain(false, false));
        assertFalse(PackFrameExecutor.shouldCopyPackDepthToMain(true, false));
        assertFalse(PackFrameExecutor.shouldCopyPackDepthToMain(false, true));
        assertTrue(PackFrameExecutor.shouldCopyPackDepthToMain(true, true));
    }

    @Test
    void blitDestinationYFlipsOnlyWhenBorrowedMainTargetIsFlipped() {
        assertArrayEquals(new int[] {0, 1080}, PackFrameExecutor.computeDepthBlitDstY(1080, false));
        assertArrayEquals(new int[] {1080, 0}, PackFrameExecutor.computeDepthBlitDstY(1080, true));
    }
}
