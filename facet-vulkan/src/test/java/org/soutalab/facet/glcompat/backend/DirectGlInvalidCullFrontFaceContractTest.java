package org.soutalab.facet.glcompat.backend;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * glCullFace accepts GL_FRONT, GL_BACK or GL_FRONT_AND_BACK and
 * glFrontFace accepts GL_CW or GL_CCW; any other mode generates
 * GL_INVALID_ENUM and leaves the recorded state unchanged. The
 * tracker recorded any value verbatim, so the GL_CULL_FACE_MODE /
 * GL_FRONT_FACE queries answered the garbage back and the raster
 * sync consumed it. Valid modes stay legal.
 */
class DirectGlInvalidCullFrontFaceContractTest {

    private static final int GL_FRONT = 0x0404;
    private static final int GL_BACK = 0x0405;
    private static final int GL_FRONT_AND_BACK = 0x0408;
    private static final int GL_CW = 0x0900;
    private static final int GL_CCW = 0x0901;
    private static final int GL_INVALID_ENUM = 0x0500;
    private static final int GL_NO_ERROR = 0;

    private static final int GL_CULL_FACE_MODE = 0x0B45;
    private static final int GL_FRONT_FACE = 0x0B46;

    private static DirectGlStateTracker freshTracker() {
        return new DirectGlRuntime().stateTracker;
    }

    @Test
    void invalidModesAreRefusedAndRecordedAsError() {
        DirectGlStateTracker tracker = freshTracker();
        tracker.cullFace(GL_FRONT);
        tracker.frontFace(GL_CW);
        assertEquals(GL_NO_ERROR, tracker.getError());
        for (int bad : new int[] {0, 0x0406, GL_CW, -1}) {
            tracker.cullFace(bad);
            assertEquals(GL_FRONT, tracker.getInteger(GL_CULL_FACE_MODE),
                    "invalid cull mode leaves the recorded mode unchanged");
            assertEquals(GL_INVALID_ENUM, tracker.getError());
            assertEquals(GL_NO_ERROR, tracker.getError(), "error is read-and-clear");
        }
        for (int bad : new int[] {0, 0x0902, GL_FRONT, -1}) {
            tracker.frontFace(bad);
            assertEquals(GL_CW, tracker.getInteger(GL_FRONT_FACE),
                    "invalid winding leaves the recorded winding unchanged");
            assertEquals(GL_INVALID_ENUM, tracker.getError());
            assertEquals(GL_NO_ERROR, tracker.getError(), "error is read-and-clear");
        }
    }

    @Test
    void validModesStayLegal() {
        DirectGlStateTracker tracker = freshTracker();
        for (int mode : new int[] {GL_FRONT, GL_BACK, GL_FRONT_AND_BACK}) {
            tracker.cullFace(mode);
            assertEquals(mode, tracker.getInteger(GL_CULL_FACE_MODE));
        }
        for (int mode : new int[] {GL_CW, GL_CCW}) {
            tracker.frontFace(mode);
            assertEquals(mode, tracker.getInteger(GL_FRONT_FACE));
        }
        assertEquals(GL_NO_ERROR, tracker.getError());
    }
}
