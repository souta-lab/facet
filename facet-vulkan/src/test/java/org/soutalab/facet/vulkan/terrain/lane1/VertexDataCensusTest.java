package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.geometry.PackedAxisQuad;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The vertex-data census' pure math: the axis stage's corner construction and
 * the camera-relative projection the scan tests stored quads with. The
 * projection matrix here is a hand-built perspective in JOML column-major
 * order, matching the layout FrustumExtractor produces and the draw push
 * carries.
 */
class VertexDataCensusTest {

    /** Perspective: f=1 (90 deg), aspect 1, near 0.1 far 100, Vulkan [0,1] depth. */
    private static float[] perspective() {
        float[] m = new float[16];
        m[0] = 1;
        m[5] = 1;
        // Row 2 (z): far/(near-far) and near*far/(near-far); row 3 (w): -z_eye.
        m[10] = 100f / (0.1f - 100f);
        m[11] = -1;
        m[14] = 0.1f * 100f / (0.1f - 100f);
        return m;
    }

    @Test
    void axisCornersFollowTheVertexStageConstruction() {
        // Y-facing quad (a section top face): x/z vary with the extents, y fixed.
        PackedAxisQuad top = PackedAxisQuad.of(3, 17, 5, 1, false, 4, 2, 7, 0, 0, 15, 0, 255,
                0, 0, 0, 0);
        double[] lx = new double[4];
        double[] ly = new double[4];
        double[] lz = new double[4];
        VertexDataCensus.axisCorners(top, lx, ly, lz);
        assertArrayEquals(new double[]{3, 7, 3, 7}, lx, 0.0);
        assertArrayEquals(new double[]{17, 17, 17, 17}, ly, 0.0);
        assertArrayEquals(new double[]{5, 5, 7, 7}, lz, 0.0);

        // X-facing quad: z/y vary, x fixed.
        PackedAxisQuad side = PackedAxisQuad.of(2, 10, 4, 0, true, 3, 5, 7, 0, 0, 15, 0, 255,
                0, 0, 0, 0);
        VertexDataCensus.axisCorners(side, lx, ly, lz);
        assertArrayEquals(new double[]{2, 2, 2, 2}, lx, 0.0);
        assertArrayEquals(new double[]{10, 10, 15, 15}, ly, 0.0);
        assertArrayEquals(new double[]{4, 7, 4, 7}, lz, 0.0);
    }

    @Test
    void projectionPlacesAQuadAheadOfTheCameraInsideTheViewport() {
        float[] m = perspective();
        // A 2x2 quad ten blocks ahead (camera looks down -z), centred at x=-3:
        // the signature rectangle sits left of centre, so the quad must too.
        double[] ndc = VertexDataCensus.project(m, 0, 0, 0,
                new double[]{-4, -2, -4, -2}, new double[]{-1, -1, 1, 1},
                new double[]{-10, -10, -10, -10});
        assertEquals(-0.4, ndc[0], 1e-9);
        assertEquals(-0.1, ndc[1], 1e-9);
        assertEquals(-0.2, ndc[2], 1e-9);
        assertEquals(0.1, ndc[3], 1e-9);
        assertTrue(VertexDataCensus.intersects(ndc,
                VertexDataCensus.RECT_X0, VertexDataCensus.RECT_Y0,
                VertexDataCensus.RECT_X1, VertexDataCensus.RECT_Y1));
        assertTrue(VertexDataCensus.intersects(ndc, -1, -1, 1, 1));
    }

    @Test
    void projectionRejectsQuadsBehindTheCamera() {
        float[] m = perspective();
        double[] ndc = VertexDataCensus.project(m, 0, 0, 0,
                new double[]{-1, 1, -1, 1}, new double[]{-1, -1, 1, 1},
                new double[]{10, 10, 10, 10});
        assertNull(ndc);
    }

    @Test
    void projectionIsCameraRelative() {
        float[] m = perspective();
        // The same quad, with the camera moved to its doorstep: identical NDC.
        double[] atOrigin = VertexDataCensus.project(m, 0, 0, 0,
                new double[]{-1, 1, -1, 1}, new double[]{-1, -1, 1, 1},
                new double[]{-10, -10, -10, -10});
        double[] moved = VertexDataCensus.project(m, 100.5, 64, -32.5,
                new double[]{99.5, 101.5, 99.5, 101.5}, new double[]{63, 63, 65, 65},
                new double[]{-42.5, -42.5, -42.5, -42.5});
        assertArrayEquals(atOrigin, moved, 1e-9);
    }

    @Test
    void signatureRectangleMatchesTheMeasuredPixelExtent() {
        // 1280x720 kept frame, x 355..551, y 266..409 (rows from the top).
        assertEquals(2 * 355.0 / 1280 - 1, VertexDataCensus.RECT_X0, 1e-3);
        assertEquals(2 * 551.0 / 1280 - 1, VertexDataCensus.RECT_X1, 1e-3);
        assertEquals(1 - 2 * 409.0 / 720, VertexDataCensus.RECT_Y0, 1e-3);
        assertEquals(1 - 2 * 266.0 / 720, VertexDataCensus.RECT_Y1, 1e-3);
        assertFalse(VertexDataCensus.intersects(new double[]{0.8, 0.8, 0.9, 0.9},
                VertexDataCensus.RECT_X0, VertexDataCensus.RECT_Y0,
                VertexDataCensus.RECT_X1, VertexDataCensus.RECT_Y1));
    }
}
