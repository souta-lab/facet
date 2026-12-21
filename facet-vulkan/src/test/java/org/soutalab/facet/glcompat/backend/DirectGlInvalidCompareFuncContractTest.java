package org.soutalab.facet.glcompat.backend;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * glDepthFunc and glStencilFunc/glStencilFuncSeparate accept only
 * the comparison funcs GL_NEVER..GL_ALWAYS; any other func
 * generates GL_INVALID_ENUM and leaves the recorded state
 * unchanged. The tracker recorded any value verbatim, so the
 * GL_DEPTH_FUNC / GL_STENCIL_FUNC queries answered the garbage
 * back and compareOp silently mapped it to LESS_OR_EQUAL. Valid
 * funcs stay legal.
 */
class DirectGlInvalidCompareFuncContractTest {

    private static final int GL_NEVER = 0x0200;
    private static final int GL_LESS = 0x0201;
    private static final int GL_EQUAL = 0x0202;
    private static final int GL_ALWAYS = 0x0207;
    private static final int GL_FRONT = 0x0404;
    private static final int GL_BACK = 0x0405;
    private static final int GL_INVALID_ENUM = 0x0500;
    private static final int GL_NO_ERROR = 0;

    private static final int GL_DEPTH_FUNC = 0x0B74;
    private static final int GL_STENCIL_FUNC = 0x0B92;
    private static final int GL_STENCIL_REF = 0x0B97;
    private static final int GL_STENCIL_BACK_FUNC = 0x8800;
    private static final int GL_STENCIL_BACK_REF = 0x8CA3;

    private static DirectGlStateTracker freshTracker() {
        return new DirectGlRuntime().stateTracker;
    }

    @Test
    void invalidFuncsAreRefusedAndRecordedAsError() {
        DirectGlStateTracker tracker = freshTracker();
        tracker.depthFunc(GL_EQUAL);
        tracker.stencilFunc(GL_LESS, 3, 0xFF);
        assertEquals(GL_NO_ERROR, tracker.getError());
        for (int bad : new int[] {0, 0x01FF, 0x0208, GL_FRONT, -1}) {
            tracker.depthFunc(bad);
            assertEquals(GL_EQUAL, tracker.getInteger(GL_DEPTH_FUNC),
                    "invalid depth func leaves the recorded func unchanged");
            assertEquals(GL_INVALID_ENUM, tracker.getError());
            assertEquals(GL_NO_ERROR, tracker.getError(), "error is read-and-clear");

            tracker.stencilFunc(bad, 9, 0x0F);
            assertEquals(GL_LESS, tracker.getInteger(GL_STENCIL_FUNC),
                    "invalid stencil func leaves the front func unchanged");
            assertEquals(GL_LESS, tracker.getInteger(GL_STENCIL_BACK_FUNC),
                    "invalid stencil func leaves the back func unchanged");
            assertEquals(3, tracker.getInteger(GL_STENCIL_REF),
                    "invalid stencil func leaves the ref unchanged");
            assertEquals(GL_INVALID_ENUM, tracker.getError());

            tracker.stencilFuncSeparate(GL_BACK, bad, 9, 0x0F);
            assertEquals(GL_LESS, tracker.getInteger(GL_STENCIL_BACK_FUNC),
                    "invalid separate func leaves the back func unchanged");
            assertEquals(3, tracker.getInteger(GL_STENCIL_BACK_REF),
                    "invalid separate func leaves the back ref unchanged");
            assertEquals(GL_INVALID_ENUM, tracker.getError());
        }
    }

    @Test
    void validFuncsStayLegal() {
        DirectGlStateTracker tracker = freshTracker();
        for (int func = GL_NEVER; func <= GL_ALWAYS; func++) {
            tracker.depthFunc(func);
            assertEquals(func, tracker.getInteger(GL_DEPTH_FUNC));
            tracker.stencilFuncSeparate(GL_FRONT, func, 1, 0xFF);
            assertEquals(func, tracker.getInteger(GL_STENCIL_FUNC));
            tracker.stencilFuncSeparate(GL_BACK, func, 2, 0xFF);
            assertEquals(func, tracker.getInteger(GL_STENCIL_BACK_FUNC));
        }
        assertEquals(GL_NO_ERROR, tracker.getError());
    }
}
