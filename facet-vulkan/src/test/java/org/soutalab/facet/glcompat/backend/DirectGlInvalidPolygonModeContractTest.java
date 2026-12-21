package org.soutalab.facet.glcompat.backend;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * glPolygonMode accepts only GL_POINT, GL_LINE and GL_FILL as the
 * mode; any other value generates GL_INVALID_ENUM and leaves the
 * recorded state unchanged. The tracker recorded any mode verbatim,
 * so the GL_POLYGON_MODE query answered the garbage back and the
 * raster sync consumed it. The face argument is guarded separately;
 * the three valid modes stay legal on every face.
 */
class DirectGlInvalidPolygonModeContractTest {

    private static final int GL_POINT = 0x1B00;
    private static final int GL_LINE = 0x1B01;
    private static final int GL_FILL = 0x1B02;
    private static final int GL_FRONT = 0x0404;
    private static final int GL_BACK = 0x0405;
    private static final int GL_FRONT_AND_BACK = 0x0408;
    private static final int GL_POLYGON_MODE = 0x0B40;
    private static final int GL_INVALID_ENUM = 0x0500;
    private static final int GL_NO_ERROR = 0;

    private static DirectGlStateTracker freshTracker() {
        return new DirectGlRuntime().stateTracker;
    }

    @Test
    void invalidModesAreRefusedAndRecordedAsError() {
        DirectGlStateTracker tracker = freshTracker();
        assertEquals(GL_NO_ERROR, tracker.getError());
        // Distinct recorded front/back modes must both survive.
        tracker.polygonMode(GL_FRONT, GL_LINE);
        tracker.polygonMode(GL_BACK, GL_POINT);
        for (int bad : new int[] {0, 0x1AFF, 0x1B03, 0x0404, -1}) {
            for (int face : new int[] {GL_FRONT, GL_BACK, GL_FRONT_AND_BACK}) {
                tracker.polygonMode(face, bad);
                assertEquals(GL_LINE, tracker.getInteger(GL_POLYGON_MODE),
                        "invalid mode leaves the front mode unchanged");
                assertEquals(GL_POINT, tracker.polygonModeBack,
                        "invalid mode leaves the back mode unchanged");
                assertEquals(GL_INVALID_ENUM, tracker.getError());
                assertEquals(GL_NO_ERROR, tracker.getError(), "error is read-and-clear");
            }
        }
    }

    @Test
    void validModesStayLegal() {
        DirectGlStateTracker tracker = freshTracker();
        for (int mode : new int[] {GL_POINT, GL_LINE, GL_FILL}) {
            tracker.polygonMode(GL_FRONT, mode);
            assertEquals(mode, tracker.getInteger(GL_POLYGON_MODE));
            tracker.polygonMode(GL_BACK, mode);
            assertEquals(mode, tracker.polygonModeBack);
            tracker.polygonMode(GL_FRONT_AND_BACK, mode);
            assertEquals(mode, tracker.getInteger(GL_POLYGON_MODE));
            assertEquals(mode, tracker.polygonModeBack);
        }
        assertEquals(GL_NO_ERROR, tracker.getError());
    }
}
