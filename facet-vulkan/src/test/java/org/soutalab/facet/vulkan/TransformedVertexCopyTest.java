package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The staged transform in {@code VulkanDynamicMesh.facet$copyTransformedVertices} (issue #1561):
 * positions are rewritten in cached scratch and bulk-copied into the mapped target, so the bytes
 * must match the direct per-vertex form exactly - across a staging-chunk boundary, for the
 * axis-aligned and full-matrix shapes, and when source and target alias. Tail attributes ride
 * the bulk copy unchanged.
 */
class TransformedVertexCopyTest {

    private static final int STRIDE = 24;

    private static ByteBuffer vertices(int count) {
        ByteBuffer buffer = MemoryUtil.memAlloc(count * STRIDE);
        for (int i = 0; i < count; i++) {
            long vertex = MemoryUtil.memAddress(buffer) + (long) i * STRIDE;
            MemoryUtil.memPutFloat(vertex, i * 0.5f - 3.0f);
            MemoryUtil.memPutFloat(vertex + 4, 100.0f - i);
            MemoryUtil.memPutFloat(vertex + 8, -2000.0f + i * 0.25f);
            for (int tail = 12; tail < STRIDE; tail++) {
                MemoryUtil.memPutByte(vertex + tail, (byte) (i + tail));
            }
        }
        return buffer;
    }

    private static void assertVertex(long base, int i, float x, float y, float z) {
        long vertex = base + (long) i * STRIDE;
        assertEquals(x, MemoryUtil.memGetFloat(vertex), "x of vertex " + i);
        assertEquals(y, MemoryUtil.memGetFloat(vertex + 4), "y of vertex " + i);
        assertEquals(z, MemoryUtil.memGetFloat(vertex + 8), "z of vertex " + i);
        for (int tail = 12; tail < STRIDE; tail++) {
            assertEquals((byte) (i + tail), MemoryUtil.memGetByte(vertex + tail),
                    "tail byte " + tail + " of vertex " + i);
        }
    }

    @Test
    void axisAlignedAcrossStageChunks() {
        // More vertices than one 256 KiB stage holds at this stride, so the chunk loop turns over.
        int count = 12000;
        ByteBuffer source = vertices(count);
        ByteBuffer target = MemoryUtil.memAlloc(count * STRIDE);
        try {
            float[] modelView = new float[16];
            modelView[0] = 4.0f;
            modelView[5] = 4.0f;
            modelView[10] = 1.0f;
            modelView[15] = 1.0f;
            modelView[12] = 10.0f;
            modelView[13] = -20.0f;
            VulkanDynamicMesh.facet$copyTransformedVertices(MemoryUtil.memAddress(source),
                    MemoryUtil.memAddress(target), STRIDE, count, modelView);
            for (int i : new int[] {0, 1, 10921, 10922, count - 1}) {
                assertVertex(MemoryUtil.memAddress(target), i,
                        4.0f * (i * 0.5f - 3.0f) + 10.0f,
                        4.0f * (100.0f - i) - 20.0f,
                        -2000.0f + i * 0.25f);
            }
        } finally {
            MemoryUtil.memFree(source);
            MemoryUtil.memFree(target);
        }
    }

    @Test
    void fullMatrixAndAliasedSource() {
        int count = 64;
        ByteBuffer buffer = vertices(count);
        try {
            float[] modelView = new float[16];
            modelView[0] = 0.0f;
            modelView[1] = 1.0f;
            modelView[4] = -1.0f;
            modelView[5] = 0.0f;
            modelView[10] = 2.0f;
            modelView[15] = 1.0f;
            modelView[12] = 1.5f;
            modelView[13] = 2.5f;
            modelView[14] = -0.5f;
            long address = MemoryUtil.memAddress(buffer);
            VulkanDynamicMesh.facet$copyTransformedVertices(address, address, STRIDE, count, modelView);
            for (int i : new int[] {0, 1, count - 1}) {
                float x = i * 0.5f - 3.0f;
                float y = 100.0f - i;
                float z = -2000.0f + i * 0.25f;
                assertVertex(address, i, -y + 1.5f, x + 2.5f, 2.0f * z - 0.5f);
            }
        } finally {
            MemoryUtil.memFree(buffer);
        }
    }

    @Test
    void identityCopiesVerbatim() {
        int count = 32;
        ByteBuffer source = vertices(count);
        ByteBuffer target = MemoryUtil.memAlloc(count * STRIDE);
        try {
            float[] modelView = new float[16];
            modelView[0] = modelView[5] = modelView[10] = modelView[15] = 1.0f;
            VulkanDynamicMesh.facet$copyTransformedVertices(MemoryUtil.memAddress(source),
                    MemoryUtil.memAddress(target), STRIDE, count, modelView);
            for (int i : new int[] {0, count - 1}) {
                assertVertex(MemoryUtil.memAddress(target), i,
                        i * 0.5f - 3.0f, 100.0f - i, -2000.0f + i * 0.25f);
            }
        } finally {
            MemoryUtil.memFree(source);
            MemoryUtil.memFree(target);
        }
    }
}
