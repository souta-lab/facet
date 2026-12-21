package org.soutalab.facet.glcompat.backend;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * glBlendEquation, glBlendEquationSeparate and glBlendEquationSeparatei
 * accept only the five blend equations; any other mode generates
 * GL_INVALID_ENUM and leaves the recorded state unchanged. The tracker
 * recorded any value verbatim, so the GL_BLEND_EQUATION_* queries
 * answered the garbage back and blendOp() silently mapped it to
 * FUNC_ADD. Valid equations stay legal.
 */
class DirectGlInvalidBlendEquationContractTest {

    private static final int GL_FUNC_ADD = 0x8006;
    private static final int GL_MIN = 0x8007;
    private static final int GL_MAX = 0x8008;
    private static final int GL_FUNC_SUBTRACT = 0x800A;
    private static final int GL_FUNC_REVERSE_SUBTRACT = 0x800B;
    private static final int GL_BLEND_EQUATION_RGB = 0x8009;
    private static final int GL_BLEND_EQUATION_ALPHA = 0x883D;
    private static final int GL_INVALID_ENUM = 0x0500;
    private static final int GL_NO_ERROR = 0;

    private static DirectGlStateTracker freshTracker() {
        return new DirectGlRuntime().stateTracker;
    }

    @Test
    void invalidModesAreRefusedAndRecordedAsError() {
        DirectGlStateTracker tracker = freshTracker();
        assertEquals(GL_NO_ERROR, tracker.getError());
        // A recorded per-buffer deviation must survive a refused call too.
        tracker.blendEquationSeparatei(1, GL_MIN, GL_MAX);
        for (int bad : new int[] {0, 1, 0x8009, 0x0302, -1}) {
            tracker.blendEquation(bad);
            assertEquals(GL_FUNC_ADD, tracker.getInteger(GL_BLEND_EQUATION_RGB),
                    "invalid mode leaves the RGB equation unchanged");
            assertEquals(GL_FUNC_ADD, tracker.getInteger(GL_BLEND_EQUATION_ALPHA),
                    "invalid mode leaves the alpha equation unchanged");
            assertArrayEquals(new int[] {GL_MIN, GL_MAX}, tracker.blendEquationForBuffer(1),
                    "invalid mode leaves per-buffer equations unchanged");
            assertEquals(GL_INVALID_ENUM, tracker.getError());
            assertEquals(GL_NO_ERROR, tracker.getError(), "error is read-and-clear");

            tracker.blendEquationSeparate(GL_MIN, bad);
            assertEquals(GL_FUNC_ADD, tracker.getInteger(GL_BLEND_EQUATION_RGB));
            assertEquals(GL_FUNC_ADD, tracker.getInteger(GL_BLEND_EQUATION_ALPHA));
            assertEquals(GL_INVALID_ENUM, tracker.getError());

            tracker.blendEquationSeparate(bad, GL_MAX);
            assertEquals(GL_FUNC_ADD, tracker.getInteger(GL_BLEND_EQUATION_RGB));
            assertEquals(GL_FUNC_ADD, tracker.getInteger(GL_BLEND_EQUATION_ALPHA));
            assertEquals(GL_INVALID_ENUM, tracker.getError());

            tracker.blendEquationSeparatei(0, GL_MIN, bad);
            assertEquals(GL_FUNC_ADD, tracker.getInteger(GL_BLEND_EQUATION_RGB));
            assertEquals(GL_FUNC_ADD, tracker.getInteger(GL_BLEND_EQUATION_ALPHA));
            assertEquals(GL_INVALID_ENUM, tracker.getError());

            tracker.blendEquationSeparatei(1, bad, GL_MAX);
            assertArrayEquals(new int[] {GL_MIN, GL_MAX}, tracker.blendEquationForBuffer(1),
                    "invalid separatei mode leaves the buffer equation unchanged");
            assertEquals(GL_INVALID_ENUM, tracker.getError());
        }
    }

    @Test
    void validEquationsStayLegal() {
        DirectGlStateTracker tracker = freshTracker();
        for (int mode : new int[] {GL_FUNC_ADD, GL_MIN, GL_MAX,
                GL_FUNC_SUBTRACT, GL_FUNC_REVERSE_SUBTRACT}) {
            tracker.blendEquation(mode);
            assertEquals(mode, tracker.getInteger(GL_BLEND_EQUATION_RGB));
            assertEquals(mode, tracker.getInteger(GL_BLEND_EQUATION_ALPHA));
        }
        tracker.blendEquationSeparate(GL_MIN, GL_MAX);
        assertEquals(GL_MIN, tracker.getInteger(GL_BLEND_EQUATION_RGB));
        assertEquals(GL_MAX, tracker.getInteger(GL_BLEND_EQUATION_ALPHA));
        tracker.blendEquationSeparatei(1, GL_FUNC_SUBTRACT, GL_FUNC_REVERSE_SUBTRACT);
        assertArrayEquals(new int[] {GL_FUNC_SUBTRACT, GL_FUNC_REVERSE_SUBTRACT},
                tracker.blendEquationForBuffer(1));
        assertEquals(GL_NO_ERROR, tracker.getError());
    }
}
