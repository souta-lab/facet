package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The arena census' pure math and memory decode: positions carry the model
 * view baked in and the record's head matrix is the whole transform (the
 * {@code immediate_*_records.vert} convention), so the test projects with a
 * hand-built perspective in JOML column-major order and reads vertices and
 * records back out of raw mapped memory the way the seats hand them over.
 */
class ArenaCensusTest {

    /** Perspective: f=1 (90 deg), aspect 1, near 0.1 far 100, Vulkan [0,1] depth. */
    private static float[] perspective() {
        float[] m = new float[16];
        m[0] = 1;
        m[5] = 1;
        m[10] = 100f / (0.1f - 100f);
        m[11] = -1;
        m[14] = 0.1f * 100f / (0.1f - 100f);
        return m;
    }

    @Test
    void projectionPlacesAPrimitiveInsideTheSignatureRectangle() {
        float[] m = perspective();
        // A 2x2 quad ten units ahead, centred at x=-3: NDC x [-0.4,-0.2],
        // y [-0.1,0.1] - inside the signature rectangle's x span, straddling
        // its y span, so the bounds must intersect both zones' tests.
        double[] ndc = ArenaCensus.project(m,
                new float[]{-4, -2, -4, -2}, new float[]{-1, -1, 1, 1},
                new float[]{-10, -10, -10, -10}, 4);
        assertEquals(-0.4, ndc[0], 1e-6);
        assertEquals(-0.1, ndc[1], 1e-6);
        assertEquals(-0.2, ndc[2], 1e-6);
        assertEquals(0.1, ndc[3], 1e-6);
        assertTrue(ArenaCensus.intersects(ndc,
                ArenaCensus.RECT_X0, ArenaCensus.RECT_Y0,
                ArenaCensus.RECT_X1, ArenaCensus.RECT_Y1));
        assertTrue(ArenaCensus.intersects(ndc, -1, -1, 1, 1));
    }

    @Test
    void projectionRejectsPrimitivesBehindTheCamera() {
        float[] m = perspective();
        double[] ndc = ArenaCensus.project(m,
                new float[]{-1, 1, -1, 1}, new float[]{-1, -1, 1, 1},
                new float[]{10, 10, 10, 10}, 4);
        assertNull(ndc);
    }

    @Test
    void signatureRectangleMatchesTheMeasuredPixelExtent() {
        // 1280x720 kept frame, x 355..551, y 266..409 (rows from the top).
        assertEquals(2 * 355.0 / 1280 - 1, ArenaCensus.RECT_X0, 1e-3);
        assertEquals(2 * 551.0 / 1280 - 1, ArenaCensus.RECT_X1, 1e-3);
        assertEquals(1 - 2 * 409.0 / 720, ArenaCensus.RECT_Y0, 1e-3);
        assertEquals(1 - 2 * 266.0 / 720, ArenaCensus.RECT_Y1, 1e-3);
        assertFalse(ArenaCensus.intersects(new double[]{0.8, 0.8, 0.9, 0.9},
                ArenaCensus.RECT_X0, ArenaCensus.RECT_Y0,
                ArenaCensus.RECT_X1, ArenaCensus.RECT_Y1));
    }

    @Test
    void decodeReadsTheRecordMatrixAndDrawnRangeOutOfMappedMemory() {
        // One record (256 bytes, matrix at the head) and one quad of
        // POSITION_TEX_COLOR vertices (24-byte stride, position at 0) laid
        // out as a ring slice would hold them.
        ByteBuffer memory = MemoryUtil.memAlloc(256 + 4 * 24);
        long base = MemoryUtil.memAddress(memory);
        try {
            float[] m = perspective();
            for (int i = 0; i < 16; i++) {
                MemoryUtil.memPutFloat(base + i * 4L, m[i]);
            }
            float[] xs = {-4, -2, -4, -2};
            float[] ys = {-1, -1, 1, 1};
            for (int v = 0; v < 4; v++) {
                long at = base + 256 + v * 24L;
                MemoryUtil.memPutFloat(at, xs[v]);
                MemoryUtil.memPutFloat(at + 4, ys[v]);
                MemoryUtil.memPutFloat(at + 8, -10.0f);
            }
            float[] readBack = ArenaCensus.readMatrix(base);
            for (int i = 0; i < 16; i++) {
                assertEquals(m[i], readBack[i], 0.0f);
            }
            // The segment seat's quad addressing: pattern quad (firstIndex/6)
            // shifted by the entry's vertexOffset.
            long quadVertexBase = 7L + (12L / 6L) * 4L;
            assertEquals(15L, quadVertexBase);
            String zone = ArenaCensus.testPrimitive(ArenaCensus.SEAT_SEGMENT, 0, 0,
                    readBack, base + 256, 24, 0, 0L, 4);
            assertEquals("exact", zone);
            // A quad far right of the rectangle reports no zone.
            for (int v = 0; v < 4; v++) {
                MemoryUtil.memPutFloat(base + 256 + v * 24L, xs[v] + 30.0f);
            }
            assertNull(ArenaCensus.testPrimitive(ArenaCensus.SEAT_SEGMENT, 0, 1,
                    readBack, base + 256, 24, 0, 0L, 4));
        } finally {
            MemoryUtil.memFree(memory);
        }
    }
}
