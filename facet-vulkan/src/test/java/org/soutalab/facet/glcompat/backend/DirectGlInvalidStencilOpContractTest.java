package org.soutalab.facet.glcompat.backend;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * glStencilOp and glStencilOpSeparate accept only the eight stencil
 * actions; any other action generates GL_INVALID_ENUM and leaves the
 * recorded state unchanged. The tracker recorded any value verbatim,
 * so the GL_STENCIL_* queries answered the garbage back and
 * stencilOp() silently mapped it to KEEP. Valid actions stay legal.
 */
class DirectGlInvalidStencilOpContractTest {

    private static final int GL_ZERO = 0;
    private static final int GL_KEEP = 0x1E00;
    private static final int GL_REPLACE = 0x1E01;
    private static final int GL_INCR = 0x1E02;
    private static final int GL_DECR = 0x1E03;
    private static final int GL_INVERT = 0x150A;
    private static final int GL_INCR_WRAP = 0x8507;
    private static final int GL_DECR_WRAP = 0x8508;
    private static final int GL_BACK = 0x0405;
    private static final int GL_INVALID_ENUM = 0x0500;
    private static final int GL_NO_ERROR = 0;

    private static final int[] FRONT = {0x0B94, 0x0B95, 0x0B96};
    private static final int[] BACK = {0x8801, 0x8802, 0x8803};

    private static DirectGlStateTracker freshTracker() {
        return new DirectGlRuntime().stateTracker;
    }

    @Test
    void invalidActionsAreRefusedAndRecordedAsError() {
        DirectGlStateTracker tracker = freshTracker();
        assertEquals(GL_NO_ERROR, tracker.getError());
        for (int bad : new int[] {1, 0x1E04, GL_BACK, -1, 0x8509}) {
            for (int pos = 0; pos < 3; pos++) {
                int[] ops = {GL_REPLACE, GL_REPLACE, GL_REPLACE};
                ops[pos] = bad;
                tracker.stencilOp(ops[0], ops[1], ops[2]);
                for (int pname : FRONT) {
                    assertEquals(GL_KEEP, tracker.getInteger(pname),
                            "invalid action leaves the front actions unchanged");
                }
                for (int pname : BACK) {
                    assertEquals(GL_KEEP, tracker.getInteger(pname),
                            "invalid action leaves the back actions unchanged");
                }
                assertEquals(GL_INVALID_ENUM, tracker.getError());
                assertEquals(GL_NO_ERROR, tracker.getError(), "error is read-and-clear");

                tracker.stencilOpSeparate(GL_BACK, ops[0], ops[1], ops[2]);
                for (int pname : BACK) {
                    assertEquals(GL_KEEP, tracker.getInteger(pname),
                            "invalid separate action leaves the back actions unchanged");
                }
                assertEquals(GL_INVALID_ENUM, tracker.getError());
            }
        }
    }

    @Test
    void validActionsStayLegal() {
        DirectGlStateTracker tracker = freshTracker();
        for (int op : new int[] {GL_ZERO, GL_KEEP, GL_REPLACE, GL_INCR,
                GL_DECR, GL_INVERT, GL_INCR_WRAP, GL_DECR_WRAP}) {
            tracker.stencilOp(op, op, op);
            for (int pname : FRONT) {
                assertEquals(op, tracker.getInteger(pname));
            }
            for (int pname : BACK) {
                assertEquals(op, tracker.getInteger(pname));
            }
        }
        assertEquals(GL_NO_ERROR, tracker.getError());
    }
}
