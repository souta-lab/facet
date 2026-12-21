package org.soutalab.facet.glcompat.backend;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * glLineWidth/glPointSize with a non-positive width or size generate
 * GL_INVALID_VALUE and leave the recorded value unchanged. The tracker
 * recorded zero, negative and NaN values verbatim, so the GL_LINE_WIDTH /
 * GL_POINT_SIZE queries answered them back and the raster sync consumed
 * them. Positive values stay legal.
 */
class DirectGlLineWidthPointSizeContractTest {

    private static final int GL_LINE_WIDTH = 0x0B21;
    private static final int GL_POINT_SIZE = 0x0B11;
    private static final int GL_INVALID_VALUE = 0x0501;
    private static final int GL_NO_ERROR = 0;

    private static DirectGlStateTracker freshTracker() {
        return new DirectGlRuntime().stateTracker;
    }

    @Test
    void nonPositiveLineWidthIsRefusedAndRecordedAsError() {
        DirectGlStateTracker tracker = freshTracker();
        tracker.lineWidth(2.5f);
        for (float bad : new float[] {0.0f, -1.0f, Float.NaN}) {
            tracker.lineWidth(bad);
            assertEquals(2.5f, tracker.getFloat(GL_LINE_WIDTH),
                    "non-positive width leaves the recorded line width unchanged");
            assertEquals(GL_INVALID_VALUE, tracker.getError());
            assertEquals(GL_NO_ERROR, tracker.getError(), "error is read-and-clear");
        }
    }

    @Test
    void nonPositivePointSizeIsRefusedAndRecordedAsError() {
        DirectGlStateTracker tracker = freshTracker();
        tracker.pointSize(3.5f);
        for (float bad : new float[] {0.0f, -2.0f, Float.NaN}) {
            tracker.pointSize(bad);
            assertEquals(3.5f, tracker.getFloat(GL_POINT_SIZE),
                    "non-positive size leaves the recorded point size unchanged");
            assertEquals(GL_INVALID_VALUE, tracker.getError());
            assertEquals(GL_NO_ERROR, tracker.getError(), "error is read-and-clear");
        }
    }

    @Test
    void positiveValuesStayLegal() {
        DirectGlStateTracker tracker = freshTracker();
        tracker.lineWidth(0.5f);
        tracker.pointSize(1.0f);
        assertEquals(0.5f, tracker.getFloat(GL_LINE_WIDTH));
        assertEquals(1.0f, tracker.getFloat(GL_POINT_SIZE));
        assertEquals(GL_NO_ERROR, tracker.getError());
    }
}
