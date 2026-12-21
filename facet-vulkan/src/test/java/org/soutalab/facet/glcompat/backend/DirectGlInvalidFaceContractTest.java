package org.soutalab.facet.glcompat.backend;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The face argument of glPolygonMode / glStencilFuncSeparate /
 * glStencilOpSeparate / glStencilMaskSeparate must be GL_FRONT,
 * GL_BACK or GL_FRONT_AND_BACK; anything else generates
 * GL_INVALID_ENUM and leaves both faces' state unchanged. The tracker
 * routed any other value into its GL_FRONT_AND_BACK branch, so a
 * garbage face silently moved both faces. Valid faces stay legal.
 */
class DirectGlInvalidFaceContractTest {

    private static final int GL_FRONT = 0x0404;
    private static final int GL_BACK = 0x0405;
    private static final int GL_FRONT_AND_BACK = 0x0408;
    private static final int GL_INVALID_ENUM = 0x0500;
    private static final int GL_NO_ERROR = 0;

    private static final int GL_POLYGON_MODE = 0x0B40;
    private static final int GL_STENCIL_FUNC = 0x0B92;
    private static final int GL_STENCIL_BACK_FUNC = 0x8800;
    private static final int GL_STENCIL_REF = 0x0B97;
    private static final int GL_STENCIL_BACK_REF = 0x8CA3;
    private static final int GL_STENCIL_FAIL = 0x0B94;
    private static final int GL_STENCIL_BACK_FAIL = 0x8801;
    private static final int GL_STENCIL_WRITEMASK = 0x0B98;
    private static final int GL_STENCIL_BACK_WRITEMASK = 0x8CA5;

    private static DirectGlStateTracker freshTracker() {
        return new DirectGlRuntime().stateTracker;
    }

    @Test
    void invalidFaceIsRefusedAndRecordedAsError() {
        DirectGlStateTracker tracker = freshTracker();
        tracker.polygonMode(GL_FRONT_AND_BACK, 0x1B01); // GL_LINE, both faces
        tracker.stencilFuncSeparate(GL_FRONT, 0x0202, 3, 0x0F); // GL_EQUAL
        tracker.stencilFuncSeparate(GL_BACK, 0x0205, 5, 0xF0); // GL_GEQUAL
        tracker.stencilOpSeparate(GL_FRONT, 0x1E01, 0x1E02, 0x1E03);
        tracker.stencilOpSeparate(GL_BACK, 0x150A, 0x8507, 0x8508);
        tracker.stencilMaskSeparate(GL_FRONT, 0x0F);
        tracker.stencilMaskSeparate(GL_BACK, 0xF0);
        for (int bad : new int[] {0, 0x0406, -1}) {
            tracker.polygonMode(bad, 0x1B00); // GL_POINT would move both
            assertEquals(0x1B01, tracker.getInteger(GL_POLYGON_MODE),
                    "invalid face leaves the polygon mode unchanged");
            assertEquals(GL_INVALID_ENUM, tracker.getError());
            tracker.stencilFuncSeparate(bad, 0x0207, 9, 0xFF); // GL_ALWAYS
            assertEquals(0x0202, tracker.getInteger(GL_STENCIL_FUNC));
            assertEquals(0x0205, tracker.getInteger(GL_STENCIL_BACK_FUNC));
            assertEquals(3, tracker.getInteger(GL_STENCIL_REF));
            assertEquals(5, tracker.getInteger(GL_STENCIL_BACK_REF));
            assertEquals(GL_INVALID_ENUM, tracker.getError());
            tracker.stencilOpSeparate(bad, 0x1E00, 0x1E00, 0x1E00); // GL_KEEP
            assertEquals(0x1E01, tracker.getInteger(GL_STENCIL_FAIL));
            assertEquals(0x150A, tracker.getInteger(GL_STENCIL_BACK_FAIL));
            assertEquals(GL_INVALID_ENUM, tracker.getError());
            tracker.stencilMaskSeparate(bad, 0xFF);
            assertEquals(0x0F, tracker.getInteger(GL_STENCIL_WRITEMASK));
            assertEquals(0xF0, tracker.getInteger(GL_STENCIL_BACK_WRITEMASK));
            assertEquals(GL_INVALID_ENUM, tracker.getError());
            assertEquals(GL_NO_ERROR, tracker.getError(), "error is read-and-clear");
        }
    }

    @Test
    void validFacesStayLegal() {
        DirectGlStateTracker tracker = freshTracker();
        tracker.polygonMode(GL_FRONT, 0x1B01);
        assertEquals(0x1B01, tracker.getInteger(GL_POLYGON_MODE));
        tracker.polygonMode(GL_BACK, 0x1B00);
        assertEquals(0x1B01, tracker.getInteger(GL_POLYGON_MODE),
                "GL_BACK moves only the back face");
        tracker.polygonMode(GL_FRONT_AND_BACK, 0x1B02); // GL_FILL
        assertEquals(0x1B02, tracker.getInteger(GL_POLYGON_MODE));
        tracker.stencilFuncSeparate(GL_FRONT_AND_BACK, 0x0202, 7, 0xFF);
        assertEquals(0x0202, tracker.getInteger(GL_STENCIL_FUNC));
        assertEquals(0x0202, tracker.getInteger(GL_STENCIL_BACK_FUNC));
        assertEquals(7, tracker.getInteger(GL_STENCIL_REF));
        assertEquals(7, tracker.getInteger(GL_STENCIL_BACK_REF));
        tracker.stencilOpSeparate(GL_BACK, 0x1E01, 0x1E02, 0x1E03);
        assertEquals(0x1E01, tracker.getInteger(GL_STENCIL_BACK_FAIL));
        tracker.stencilMaskSeparate(GL_FRONT, 0x3C);
        assertEquals(0x3C, tracker.getInteger(GL_STENCIL_WRITEMASK));
        assertEquals(GL_NO_ERROR, tracker.getError());
    }
}
