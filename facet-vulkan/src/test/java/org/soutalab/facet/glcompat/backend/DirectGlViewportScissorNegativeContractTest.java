package org.soutalab.facet.glcompat.backend;

import org.junit.jupiter.api.Test;

import java.nio.IntBuffer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * glViewport/glScissor with a negative width or height generate
 * GL_INVALID_VALUE and leave the recorded rectangle unchanged. The tracker
 * recorded the negative dimensions verbatim, so the GL_VIEWPORT query
 * answered them back and the scissor sync wrote them into the raster ledger.
 * Zero dimensions stay legal, as GL allows them.
 */
class DirectGlViewportScissorNegativeContractTest {

    private static final int GL_VIEWPORT = 0x0BA2;
    private static final int GL_INVALID_VALUE = 0x0501;
    private static final int GL_NO_ERROR = 0;

    private static DirectGlStateTracker freshTracker() {
        return new DirectGlRuntime().stateTracker;
    }

    private static int[] viewportOf(DirectGlStateTracker tracker) {
        IntBuffer params = IntBuffer.allocate(4);
        tracker.getInteger(GL_VIEWPORT, params);
        return new int[] {params.get(0), params.get(1), params.get(2), params.get(3)};
    }

    @Test
    void negativeViewportDimensionsAreRefusedAndRecordedAsError() {
        DirectGlStateTracker tracker = freshTracker();
        tracker.viewport(10, 20, 800, 600);
        tracker.viewport(0, 0, -1, 600);
        assertArrayEquals(new int[] {10, 20, 800, 600}, viewportOf(tracker),
                "negative width leaves the recorded viewport unchanged");
        assertEquals(GL_INVALID_VALUE, tracker.getError());
        assertEquals(GL_NO_ERROR, tracker.getError(), "error is read-and-clear");
        tracker.viewport(0, 0, 800, -1);
        assertArrayEquals(new int[] {10, 20, 800, 600}, viewportOf(tracker),
                "negative height leaves the recorded viewport unchanged");
        assertEquals(GL_INVALID_VALUE, tracker.getError());
    }

    @Test
    void negativeScissorDimensionsAreRefusedAndRecordedAsError() {
        DirectGlStateTracker tracker = freshTracker();
        tracker.scissor(5, 6, 100, 50);
        tracker.scissor(0, 0, -100, 50);
        assertArrayEquals(new int[] {5, 6, 100, 50}, tracker.scissor,
                "negative width leaves the recorded scissor box unchanged");
        assertEquals(GL_INVALID_VALUE, tracker.getError());
        tracker.scissor(0, 0, 100, -50);
        assertArrayEquals(new int[] {5, 6, 100, 50}, tracker.scissor,
                "negative height leaves the recorded scissor box unchanged");
        assertEquals(GL_INVALID_VALUE, tracker.getError());
    }

    @Test
    void zeroAndPositiveDimensionsStayLegal() {
        DirectGlStateTracker tracker = freshTracker();
        tracker.viewport(-10, -20, 0, 0);
        assertArrayEquals(new int[] {-10, -20, 0, 0}, viewportOf(tracker),
                "zero viewport dimensions and negative origin stay legal");
        tracker.scissor(-5, -6, 0, 25);
        assertArrayEquals(new int[] {-5, -6, 0, 25}, tracker.scissor,
                "zero scissor width and negative origin stay legal");
        assertEquals(GL_NO_ERROR, tracker.getError());
    }
}
