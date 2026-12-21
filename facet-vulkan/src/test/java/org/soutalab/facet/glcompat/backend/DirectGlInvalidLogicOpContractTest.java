package org.soutalab.facet.glcompat.backend;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * glLogicOp accepts only the sixteen logic ops (GL_CLEAR..GL_SET);
 * any other value generates GL_INVALID_ENUM and leaves the recorded
 * state unchanged. The tracker recorded any value verbatim, so the
 * GL_LOGIC_OP_MODE query answered the garbage back and logicOpVk()
 * silently mapped it to COPY. Valid ops, GL_COPY included, stay legal.
 */
class DirectGlInvalidLogicOpContractTest {

    private static final int GL_CLEAR = 0x1500;
    private static final int GL_COPY = 0x1503;
    private static final int GL_SET = 0x150F;
    private static final int GL_LOGIC_OP_MODE = 0x0BF0;
    private static final int GL_INVALID_ENUM = 0x0500;
    private static final int GL_NO_ERROR = 0;

    private static DirectGlStateTracker freshTracker() {
        return new DirectGlRuntime().stateTracker;
    }

    @Test
    void invalidOpcodesAreRefusedAndRecordedAsError() {
        DirectGlStateTracker tracker = freshTracker();
        assertEquals(GL_COPY, tracker.getInteger(GL_LOGIC_OP_MODE));
        assertEquals(GL_NO_ERROR, tracker.getError());
        for (int bad : new int[] {0, 1, 0x14FF, 0x1510, 0x1E01, -1}) {
            tracker.logicOp(bad);
            assertEquals(GL_COPY, tracker.getInteger(GL_LOGIC_OP_MODE),
                    "invalid opcode leaves the recorded op unchanged");
            assertEquals(GL_INVALID_ENUM, tracker.getError());
            assertEquals(GL_NO_ERROR, tracker.getError(), "error is read-and-clear");
        }
        // A recorded non-default op must survive a refused call too.
        tracker.logicOp(0x1506); // GL_XOR
        tracker.logicOp(0x1510);
        assertEquals(0x1506, tracker.getInteger(GL_LOGIC_OP_MODE));
        assertEquals(GL_INVALID_ENUM, tracker.getError());
    }

    @Test
    void validOpcodesStayLegal() {
        DirectGlStateTracker tracker = freshTracker();
        for (int opcode = GL_CLEAR; opcode <= GL_SET; opcode++) {
            tracker.logicOp(opcode);
            assertEquals(opcode, tracker.getInteger(GL_LOGIC_OP_MODE));
        }
        tracker.logicOp(GL_COPY);
        assertEquals(GL_COPY, tracker.getInteger(GL_LOGIC_OP_MODE));
        assertEquals(GL_NO_ERROR, tracker.getError());
    }
}
