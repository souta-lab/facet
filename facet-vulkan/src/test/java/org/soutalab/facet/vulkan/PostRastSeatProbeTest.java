package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PostRastSeatProbeTest {

    @Test
    void signatureMatchersRecognizeCalibratedGrassAndSandColors() {
        // Calibrated from fp2-presented-world-run3.png
        int grassTop = (0xFF << 24) | (120 << 16) | (171 << 8) | 117;
        int sandTop = (0xFF << 24) | (231 << 16) | (208 << 8) | 180;
        int darkTerrain = (0xFF << 24) | (64 << 16) | (70 << 8) | 28;
        int skyBlue = (0xFF << 24) | (120 << 16) | (167 << 8) | 255;

        assertTrue(PostRastSeatProbe.isGrassSig(grassTop));
        assertFalse(PostRastSeatProbe.isSandSig(grassTop));

        assertTrue(PostRastSeatProbe.isSandSig(sandTop));
        assertFalse(PostRastSeatProbe.isGrassSig(sandTop));

        assertFalse(PostRastSeatProbe.isGrassSig(darkTerrain));
        assertFalse(PostRastSeatProbe.isSandSig(darkTerrain));
        assertFalse(PostRastSeatProbe.isGrassSig(skyBlue));
        assertFalse(PostRastSeatProbe.isSandSig(skyBlue));
    }

    @Test
    void decodeColorRespectsRgbaAndBgraByteOrders() {
        ByteBuffer buf = MemoryUtil.memAlloc(8);
        try {
            // Pixel 0: RGBA bytes (120, 171, 117, 255)
            buf.put(0, (byte) 120);
            buf.put(1, (byte) 171);
            buf.put(2, (byte) 117);
            buf.put(3, (byte) 255);
            // Pixel 1: RGBA bytes (231, 208, 180, 255)
            buf.put(4, (byte) 231);
            buf.put(5, (byte) 208);
            buf.put(6, (byte) 180);
            buf.put(7, (byte) 255);

            int[] rgbaDecoded = PostRastSeatProbe.decodeColor(MemoryUtil.memAddress(buf), 2, true);
            assertEquals(0xFF78AB75, rgbaDecoded[0]);
            assertEquals(0xFFE7D0B4, rgbaDecoded[1]);
            assertTrue(PostRastSeatProbe.isGrassSig(rgbaDecoded[0]));
            assertTrue(PostRastSeatProbe.isSandSig(rgbaDecoded[1]));

            int[] bgraDecoded = PostRastSeatProbe.decodeColor(MemoryUtil.memAddress(buf), 2, false);
            assertEquals(0xFF75AB78, bgraDecoded[0]);
        } finally {
            MemoryUtil.memFree(buf);
        }
    }

    @Test
    void decodeDepthHandlesD32FloatAndD24UnormAndD16Unorm() {
        ByteBuffer buf = MemoryUtil.memAlloc(8);
        try {
            buf.putFloat(0, 0.25f);
            buf.putFloat(4, 0.992f);
            float[] d32 = PostRastSeatProbe.decodeDepth(MemoryUtil.memAddress(buf), 2, VK10.VK_FORMAT_D32_SFLOAT);
            assertEquals(0.25f, d32[0], 1e-6f);
            assertEquals(0.992f, d32[1], 1e-6f);

            buf.putInt(0, 0x00800000);
            buf.putInt(4, 0xFF000000);
            float[] d24 = PostRastSeatProbe.decodeDepth(MemoryUtil.memAddress(buf), 2, VK10.VK_FORMAT_D24_UNORM_S8_UINT);
            assertEquals(0.5f, d24[0], 1e-4f);
            assertEquals(0.0f, d24[1], 1e-6f);

            buf.putShort(0, (short) 65535);
            buf.putShort(2, (short) 0);
            float[] d16 = PostRastSeatProbe.decodeDepth(MemoryUtil.memAddress(buf), 2, VK10.VK_FORMAT_D16_UNORM);
            assertEquals(1.0f, d16[0], 1e-6f);
            assertEquals(0.0f, d16[1], 1e-6f);
        } finally {
            MemoryUtil.memFree(buf);
        }
    }

    @Test
    void analyzeBandCountsTopAndBottomOrientationsIndependently() {
        int w = PostRastSeatProbe.RECT_W;
        int h = PostRastSeatProbe.RECT_H;
        int[] argb = new int[w * h];
        float[] depth = new float[w * h];
        java.util.Arrays.fill(depth, 1.0f);

        int grassRgb = (0xFF << 24) | (120 << 16) | (171 << 8) | 117;
        int sandRgb = (0xFF << 24) | (231 << 16) | (208 << 8) | 180;

        // Place grass at calibrated top-down centroid (411, 372) and sand at (484, 313)
        int gx = PostRastSeatProbe.GRASS_X - PostRastSeatProbe.RECT_X;
        int gyTop = PostRastSeatProbe.GRASS_Y_TOP - PostRastSeatProbe.RECT_Y;
        int sx = PostRastSeatProbe.SAND_X - PostRastSeatProbe.RECT_X;
        int syTop = PostRastSeatProbe.SAND_Y_TOP - PostRastSeatProbe.RECT_Y;
        argb[gyTop * w + gx] = grassRgb;
        depth[gyTop * w + gx] = 0.42f;
        argb[syTop * w + sx] = sandRgb;
        depth[syTop * w + sx] = 0.55f;

        PostRastSeatProbe.BandStats top = PostRastSeatProbe.analyzeBand(
                argb, depth, PostRastSeatProbe.RECT_X, PostRastSeatProbe.RECT_Y, w, h,
                PostRastSeatProbe.TOP_BAND_START, PostRastSeatProbe.TOP_BAND_HEIGHT,
                PostRastSeatProbe.GRASS_Y_TOP, PostRastSeatProbe.SAND_Y_TOP);
        assertEquals(1, top.grassPx);
        assertEquals(1, top.sandPx);
        assertEquals(2, top.sigPx);
        assertEquals(0.42f, top.depthGrass, 1e-5f);
        assertEquals(0.55f, top.depthSand, 1e-5f);
        assertEquals(2, top.depthLt098);
    }
}
