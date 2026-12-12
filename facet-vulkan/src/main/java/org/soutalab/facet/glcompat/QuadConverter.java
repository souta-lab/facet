package org.soutalab.facet.glcompat;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.soutalab.facet.glcompat.debug.DrawDiagnostics;
import org.soutalab.facet.glcompat.debug.PerfSampler;
import org.soutalab.facet.glcompat.ffp.VAOManager;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;

import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memAddress0;
import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memAlloc;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memFree;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memGetByte;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memGetInt;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memGetShort;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memPutInt;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memPutShort;

/**
 * Shared quad-to-triangle EBO for core profile GL_QUADS emulation.
 *
 * <p>Maintains a single growable element buffer with pre-computed indices mapping
 * GL_QUADS vertex order to GL_TRIANGLES: {@code (3,0,1, 3,1,2)} per quad.
 * The sink executes with Vulkan's default FIRST provoking-vertex convention
 * and offers no LAST state, so each triangle is rotated to lead with v3:
 * under FIRST both emitted triangles then provoke from v3, which reproduces
 * GL's {@code GL_LAST_VERTEX_CONVENTION} semantics (the quad's fourth vertex
 * supplies the flat attributes) by construction. The rotation is a cyclic
 * permutation of Mesa {@code do_quad}'s LAST-path triangles
 * {@code (0,1,3), (1,2,3)}, so the b→d diagonal, coverage and winding are
 * unchanged.
 *
 * <p>Coupling warning: this rotation is only correct while the sink stays on
 * FIRST. If the sink ever gains provoking-vertex state and is switched to
 * LAST (e.g. via {@code VK_EXT_provoking_vertex}), the rotated form provokes
 * from the wrong vertex and breaks. This rotation and the matching one in
 * {@code DirectGlDrawAssembler.quadIndices} must then be unwound in the same
 * change - the two seats cannot be decided independently
 * (DIAG-SA-ADJACENT-2026-12-02).
 */
public final class QuadConverter {
    public static final int INDEX_TYPE = GL11.GL_UNSIGNED_INT;

    private static int eboId;
    private static int maxQuads;
    // The provoking convention the shared EBO's index form was built for
    // (q-1193): LAST builds the v3-lead rotation, FIRST the v0-lead natural
    // form. A mode change rebuilds the buffer in place.
    private static int builtProvokingMode = 0x8E4E;

    /** Scratch EBO for converted quad-element draws (drawQuadElementsAsTriangles). */
    private static int scratchEboId;
    private static int scratchEboCapacity; // in bytes

    private QuadConverter() {}

    /** q-1193: the guest's glProvokingVertex convention, read at conversion time. */
    private static boolean provokingFirst() {
        return GLStateManager.ctx().provokingVertexMode == 0x8E4D;
    }

    /** Amortized capacity: at least {@code floor}, doubling from {@code current} until {@code needed} fits. */
    private static int growPow2(int floor, int current, int needed) {
        int capacity = Math.max(floor, current);
        while (capacity < needed) {
            capacity *= 2;
        }
        return capacity;
    }

    // The one quad split used everywhere below: FIRST provoking keeps the
    // natural (a,b,c),(a,c,d); LAST rotates to (d,a,b),(d,b,c) so v3 leads
    // both triangles (see class javadoc). provokingFirst() is still read by
    // each caller at its original point (per quad where it was per quad).
    private static void emitQuadInts(long dstAddr, long offset, int a, int b, int c, int d, boolean first) {
        memPutInt(dstAddr + offset, first ? a : d);
        memPutInt(dstAddr + offset + 4, first ? b : a);
        memPutInt(dstAddr + offset + 8, first ? c : b);
        memPutInt(dstAddr + offset + 12, first ? a : d);
        memPutInt(dstAddr + offset + 16, first ? c : b);
        memPutInt(dstAddr + offset + 20, first ? d : c);
    }

    private static void emitQuadShorts(long dstAddr, long offset, short a, short b, short c, short d, boolean first) {
        memPutShort(dstAddr + offset, first ? a : d);
        memPutShort(dstAddr + offset + 2, first ? b : a);
        memPutShort(dstAddr + offset + 4, first ? c : b);
        memPutShort(dstAddr + offset + 6, first ? a : d);
        memPutShort(dstAddr + offset + 8, first ? c : b);
        memPutShort(dstAddr + offset + 10, first ? d : c);
    }

    private static void emitQuadIndices(long dstAddr, int dstType, int index, int a, int b, int c, int d, boolean first) {
        writeIndex(dstAddr, dstType, index, first ? a : d);
        writeIndex(dstAddr, dstType, index + 1, first ? b : a);
        writeIndex(dstAddr, dstType, index + 2, first ? c : b);
        writeIndex(dstAddr, dstType, index + 3, first ? a : d);
        writeIndex(dstAddr, dstType, index + 4, first ? c : b);
        writeIndex(dstAddr, dstType, index + 5, first ? d : c);
    }

    private static void ensureCapacity(int quadCount) {
        int mode = GLStateManager.ctx().provokingVertexMode;
        if (quadCount <= maxQuads && mode == builtProvokingMode) return;
        boolean first = mode == 0x8E4D; // GL_FIRST_VERTEX_CONVENTION

        final int newMaxQuads = growPow2(256, maxQuads, quadCount);

        if (eboId == 0) {
            eboId = EXECUTOR.genBuffers();
        }

        // Fill the fresh buffer with the split pattern: 6 ints per quad.
        final ByteBuffer indexData = memAlloc(newMaxQuads * 6 * 4);
        final long indexBase = memAddress0(indexData);
        for (int quad = 0; quad < newMaxQuads; quad++) {
            final int v0 = quad * 4;
            emitQuadInts(indexBase, (long) quad * 24, v0, v0 + 1, v0 + 2, v0 + 3, first);
        }

        // EBO binds must update GLStateManager too; otherwise drawElements can treat a non-zero
        // index offset as a client pointer when the real EBO binding is stale.
        GLSMBuffers.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, eboId);
        EXECUTOR.bufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, indexData, GL15.GL_STATIC_DRAW);
        builtProvokingMode = mode;

        memFree(indexData);
        maxQuads = newMaxQuads;
    }

    /**
     * Attach the shared quad index buffer to the currently bound facet-owned VAO.
     * The caller must have selected the VAO before invoking this method.
     */
    public static synchronized void attachSharedEboToCurrentVao() {
        ensureCapacity(1);
        GLSMBuffers.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, eboId);
    }

    static boolean needsSharedEboBind(int currentEbo, int sharedEbo) {
        return currentEbo != sharedEbo;
    }

    /**
     * Convert a GL_QUADS glDrawArrays call to indexed GL_TRIANGLES over the
     * shared EBO. {@code first} and {@code vertexCount} must be multiples of 4.
     */
    public static synchronized void drawQuadsAsTriangles(int first, int vertexCount) {
        drawSharedEbo(first, vertexCount, 0, false);
    }

    /** Instanced form of {@link #drawQuadsAsTriangles(int, int)}. */
    public static synchronized void drawQuadsAsTrianglesInstanced(int first, int vertexCount, int primcount) {
        drawSharedEbo(first, vertexCount, primcount, true);
    }

    // Caller holds the class monitor (both public entry points are synchronized).
    private static void drawSharedEbo(int first, int vertexCount, int primcount, boolean instanced) {
        final boolean perfDebugEnabled = PerfSampler.isEnabled();
        final long perfStart = perfDebugEnabled ? PerfSampler.begin(PerfSampler.Stage.QUAD_ARRAYS) : 0L;
        assert first % 4 == 0 : "QuadConverter: first (" + first + ") must be a multiple of 4";
        assert vertexCount % 4 == 0 : "QuadConverter: vertexCount (" + vertexCount + ") must be a multiple of 4";
        final int quadCount = vertexCount / 4;
        final int prevEbo = GLStateManager.getBoundEBO();
        ensureCapacity(first / 4 + quadCount);
        // External native GL code can detach the shared EBO without updating GLStateManager,
        // so rebind unconditionally before every indexed draw.
        GLSMBuffers.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, eboId);
        final long indexOffset = (long) (first / 4) * 6 * 4;
        if (instanced) {
            EXECUTOR.drawElementsInstanced(GL11.GL_TRIANGLES, quadCount * 6, INDEX_TYPE, indexOffset, primcount);
        } else {
            DrawDiagnostics.logQuadConversion(first, vertexCount, eboId, prevEbo, indexOffset);
            EXECUTOR.drawElements(GL11.GL_TRIANGLES, quadCount * 6, INDEX_TYPE, indexOffset);
        }
        if (prevEbo != eboId) {
            GLSMBuffers.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, prevEbo);
        }
        if (perfDebugEnabled) {
            PerfSampler.end(PerfSampler.Stage.QUAD_ARRAYS, perfStart);
        }
    }

    /**
     * Upload converted triangle indices to the scratch EBO and draw.
     * Saves/restores the caller's EBO binding so subsequent indexed draws
     * (or glGetBufferSubData reads) still see the original EBO.
     *
     * @param dst            off-heap buffer with triangle index data (freed by this method)
     * @param triIndexCount  number of triangle indices
     * @param indexType       GL_UNSIGNED_INT or GL_UNSIGNED_SHORT
     * @param bytesPerIndex  bytes per index element
     */
    private static void uploadAndDraw(ByteBuffer dst, int triIndexCount, int indexType, int bytesPerIndex) {
        final boolean perfDebugEnabled = PerfSampler.isEnabled();
        final long perfStart = perfDebugEnabled ? PerfSampler.begin(PerfSampler.Stage.QUAD_SCRATCH_UPLOAD_DRAW) : 0L;
        final int needed = triIndexCount * bytesPerIndex;
        final int prevEbo = GLStateManager.getBoundEBO();

        if (scratchEboId == 0) {
            scratchEboId = EXECUTOR.genBuffers();
        }

        GLSMBuffers.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, scratchEboId);

        if (needed > scratchEboCapacity) {
            scratchEboCapacity = growPow2(4096, scratchEboCapacity, needed);
            EXECUTOR.bufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, scratchEboCapacity, GL15.GL_STREAM_DRAW);
        }
        EXECUTOR.bufferSubData(GL15.GL_ELEMENT_ARRAY_BUFFER, 0, dst);

        EXECUTOR.drawElements(GL11.GL_TRIANGLES, triIndexCount, indexType, 0L);

        GLSMBuffers.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, prevEbo);
        memFree(dst);
        if (perfDebugEnabled) {
            PerfSampler.end(PerfSampler.Stage.QUAD_SCRATCH_UPLOAD_DRAW, perfStart);
        }
    }

    /**
     * Convert an indexed GL_QUADS draw to GL_TRIANGLES by reading the source EBO,
     * building a triangle index buffer, and issuing the converted draw.
     *
     * @param indexCount number of quad indices (must be multiple of 4)
     * @param type       GL_UNSIGNED_INT, GL_UNSIGNED_SHORT, or GL_UNSIGNED_BYTE
     * @param offset     byte offset into the currently bound EBO
     */
    public static synchronized void drawQuadElementsAsTriangles(int indexCount, int type, long offset) {
        final boolean perfDebugEnabled = PerfSampler.isEnabled();
        final long perfStart = perfDebugEnabled ? PerfSampler.begin(PerfSampler.Stage.QUAD_ELEMENTS) : 0L;
        if (indexCount == 0) {
            if (perfDebugEnabled) {
                PerfSampler.end(PerfSampler.Stage.QUAD_ELEMENTS, perfStart);
            }
            return;
        }
        assert indexCount % 4 == 0 : "QuadConverter: indexCount must be multiple of 4";
        final int quadCount = indexCount / 4;
        final int triIndexCount = quadCount * 6;

        final int bytesPerIndex = VAOManager.Attrib.glTypeSizeBytes(type);

        // Read source indices from caller's EBO
        final ByteBuffer src = memAlloc(indexCount * bytesPerIndex);
        EXECUTOR.getBufferSubData(GL15.GL_ELEMENT_ARRAY_BUFFER, offset, src);
        final long srcAddr = memAddress0(src);

        // Allocate output as GL_UNSIGNED_INT
        final ByteBuffer dst = memAlloc(triIndexCount * 4);
        final long dstAddr = memAddress0(dst);

        // Any type other than UINT/USHORT reads as UBYTE on this path (as before).
        final int srcType = type == GL11.GL_UNSIGNED_INT || type == GL11.GL_UNSIGNED_SHORT
                ? type : GL11.GL_UNSIGNED_BYTE;
        for (int i = 0; i < quadCount; i++) {
            emitQuadInts(dstAddr, (long) i * 24,
                    readIndex(srcAddr, srcType, i * 4), readIndex(srcAddr, srcType, i * 4 + 1),
                    readIndex(srcAddr, srcType, i * 4 + 2), readIndex(srcAddr, srcType, i * 4 + 3),
                    provokingFirst());
        }

        memFree(src);
        uploadAndDraw(dst, triIndexCount, GL11.GL_UNSIGNED_INT, 4);
        if (perfDebugEnabled) {
            PerfSampler.end(PerfSampler.Stage.QUAD_ELEMENTS, perfStart);
        }
    }

    public static synchronized void drawQuadElementsAsTriangles(IntBuffer indices) {
        if (indices.remaining() == 0) return;
        final int indexCount = indices.remaining();
        assert indexCount % 4 == 0;
        final int quadCount = indexCount >> 2;
        final int triIndexCount = quadCount * 6;

        final ByteBuffer dst = memAlloc(triIndexCount * 4);
        final long dstAddr = memAddress0(dst);
        final int basePos = indices.position();

        for (int i = 0; i < quadCount; i++) {
            final int base = basePos + i * 4;
            final int a = indices.get(base), b = indices.get(base + 1), c = indices.get(base + 2), d = indices.get(base + 3);
            emitQuadInts(dstAddr, (long) i * 24, a, b, c, d, provokingFirst());
        }

        uploadAndDraw(dst, triIndexCount, GL11.GL_UNSIGNED_INT, 4);
    }

    public static synchronized void drawQuadElementsAsTriangles(ShortBuffer indices) {
        final int indexCount = indices.remaining();
        if (indexCount == 0) return;
        final int quadCount = indexCount / 4;
        assert indexCount == quadCount * 4;
        final int triIndexCount = quadCount * 6;

        final ByteBuffer dst = memAlloc(triIndexCount * 2);
        final long dstAddr = memAddress0(dst);
        final int basePos = indices.position();

        for (int i = 0; i < quadCount; i++) {
            final int base = basePos + i * 4;
            final short a = indices.get(base), b = indices.get(base + 1), c = indices.get(base + 2), d = indices.get(base + 3);
            emitQuadShorts(dstAddr, (long) i * 12, a, b, c, d, provokingFirst());
        }

        uploadAndDraw(dst, triIndexCount, GL11.GL_UNSIGNED_SHORT, 2);
    }

    public static synchronized void drawQuadElementsAsTriangles(int count, int type, ByteBuffer indices) {
        if (count == 0) return;
        final int quadCount = count / 4;
        assert count == quadCount * 4;
        final int triIndexCount = quadCount * 6;
        final long srcAddr = memAddress0(indices) + indices.position();

        final ByteBuffer dst = memAlloc(triIndexCount * 4);
        final long dstAddr = memAddress0(dst);

        if (quadCount > 0 && type != GL11.GL_UNSIGNED_INT && type != GL11.GL_UNSIGNED_SHORT
                && type != GL11.GL_UNSIGNED_BYTE) {
            memFree(dst);
            return;
        }
        for (int i = 0; i < quadCount; i++) {
            emitQuadInts(dstAddr, (long) i * 24,
                    readIndex(srcAddr, type, i * 4), readIndex(srcAddr, type, i * 4 + 1),
                    readIndex(srcAddr, type, i * 4 + 2), readIndex(srcAddr, type, i * 4 + 3),
                    provokingFirst());
        }

        uploadAndDraw(dst, triIndexCount, GL11.GL_UNSIGNED_INT, 4);
    }

    private static IllegalArgumentException unsupportedIndexType(int type) {
        return new IllegalArgumentException("unsupported index type 0x%s".formatted(Integer.toHexString(type)));
    }

    /** One zero-extended index at {@code srcAddr + i * sizeof(srcType)}. */
    private static int readIndex(long srcAddr, int srcType, int i) {
        if (srcType == GL11.GL_UNSIGNED_BYTE) return memGetByte(srcAddr + i) & 0xFF;
        if (srcType == GL11.GL_UNSIGNED_SHORT) return memGetShort(srcAddr + i * 2L) & 0xFFFF;
        if (srcType == GL11.GL_UNSIGNED_INT) return memGetInt(srcAddr + i * 4L);
        throw unsupportedIndexType(srcType);
    }

    /** {@code readIndex} with {@code minVtx} subtracted, rebasing in the same pass. */
    private static int readRebased(long srcAddr, int srcType, int i, int minVtx) {
        return readIndex(srcAddr, srcType, i) - minVtx;
    }

    /** One index written at {@code dstAddr + i * sizeof(dstType)}. */
    private static void writeIndex(long dstAddr, int dstType, int i, int value) {
        if (dstType == GL11.GL_UNSIGNED_SHORT) {
            memPutShort(dstAddr + i * 2L, (short) value);
        } else if (dstType == GL11.GL_UNSIGNED_INT) {
            memPutInt(dstAddr + i * 4L, value);
        } else {
            throw unsupportedIndexType(dstType);
        }
    }

    /**
     * Emit six triangle indices per quad read from {@code srcAddr} into
     * {@code dstAddr} (caller-sized {@code quadCount * 6 * sizeof(dstType)}),
     * split per the class-javadoc rotation. Src: UBYTE/USHORT/UINT; dst:
     * USHORT/UINT (widening only).
     */
    public static void triangulateQuads(long srcAddr, int srcType, long dstAddr, int dstType, int quadCount) {
        triangulateQuads(srcAddr, srcType, dstAddr, dstType, quadCount, 0);
    }

    /**
     * Same as {@link #triangulateQuads(long, int, long, int, int)} but subtracts
     * {@code minVtx} from every emitted index, rebasing to a 0-based buffer in
     * one pass.
     */
    public static void triangulateQuads(long srcAddr, int srcType, long dstAddr, int dstType, int quadCount, int minVtx) {
        boolean first = provokingFirst();
        for (int i = 0; i < quadCount; i++) {
            final int srcBase = i * 4;
            emitQuadIndices(dstAddr, dstType, i * 6,
                    readRebased(srcAddr, srcType, srcBase, minVtx),
                    readRebased(srcAddr, srcType, srcBase + 1, minVtx),
                    readRebased(srcAddr, srcType, srcBase + 2, minVtx),
                    readRebased(srcAddr, srcType, srcBase + 3, minVtx),
                    first);
        }
    }

    /** Copy {@code count} indices across, widening only (narrowing is rejected by writeIndex). */
    public static void widenIndices(long srcAddr, int srcType, long dstAddr, int dstType, int count) {
        widenIndices(srcAddr, srcType, dstAddr, dstType, count, 0);
    }

    /**
     * Same as {@link #widenIndices(long, int, long, int, int)} but subtracts
     * {@code minVtx} from every written index in one pass.
     */
    public static void widenIndices(long srcAddr, int srcType, long dstAddr, int dstType, int count, int minVtx) {
        int i = 0;
        while (i < count) {
            writeIndex(dstAddr, dstType, i, readRebased(srcAddr, srcType, i, minVtx));
            i++;
        }
    }

    /**
     * Scan {@code count} indices at {@code srcAddr} of {@code srcType}. Returns
     * {@code (max << 32) | (min & 0xFFFFFFFFL)} or {@code -1L} for an unsupported
     * type or empty range.
     */
    public static long scanMinMaxIndex(long srcAddr, int srcType, int count) {
        if (count <= 0) return -1L;
        if (srcType != GL11.GL_UNSIGNED_BYTE && srcType != GL11.GL_UNSIGNED_SHORT
                && srcType != GL11.GL_UNSIGNED_INT) {
            return -1L;
        }
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;
        for (int i = 0; i < count; i++) {
            // UINT widens unsigned; the narrower types are already zero-extended.
            final long v = srcType == GL11.GL_UNSIGNED_INT
                    ? memGetInt(srcAddr + i * 4L) & 0xFFFFFFFFL
                    : readIndex(srcAddr, srcType, i);
            if (v < min) min = v;
            if (v > max) max = v;
        }
        // readIndex / writeIndex / rebase all route UINT through signed int;
        // reject the > 2^31 slice rather than emit negative indices downstream.
        if (max > Integer.MAX_VALUE) return -1L;
        return (max << 32) | (min & 0xFFFFFFFFL);
    }

    /** Delete the shared and scratch EBOs. */
    public static synchronized void destroy() {
        if (eboId != 0) {
            GLSMBuffers.glDeleteBuffers(eboId);
            eboId = 0;
            maxQuads = 0;
        }
        if (scratchEboId != 0) {
            GLSMBuffers.glDeleteBuffers(scratchEboId);
            scratchEboId = 0;
            scratchEboCapacity = 0;
        }
    }
}
