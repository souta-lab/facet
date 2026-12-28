package org.soutalab.facet.glcompat;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.soutalab.facet.glcompat.recording.ImmediateModeRecorder;
import org.soutalab.facet.glcompat.ffp.VAOManager;
import org.soutalab.facet.glcompat.states.ViewportState;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;

import java.nio.ByteBuffer;

import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;

/**
 * Software emulation of GL feedback mode
 */
public class FeedbackManager {

    private static final int FB_3D = 0x01;
    private static final int FB_4D = 0x02;
    private static final int FB_COLOR = 0x04;
    private static final int FB_TEXTURE = 0x08;

    private static int renderMode = GL11.GL_RENDER;
    private static FloatBuffer feedbackBuffer;
    private static int feedbackBufferSize;
    private static int feedbackMask;
    private static int feedbackCount;

    private static final Matrix4f mvpMatrix = new Matrix4f();
    private static final Vector4f clipVec = new Vector4f();

    private static ByteBuffer readbackBuf = ByteBuffer.allocateDirect(256 * 1024).order(ByteOrder.nativeOrder());
    private static ByteBuffer indexReadbackBuf = ByteBuffer.allocateDirect(4 * 1024).order(ByteOrder.nativeOrder());

    @FunctionalInterface
    private interface IndexReader {

        int read(int i);
    }

    /** Returns the current software render mode, mirroring what {@code glGetIntegerv(GL_RENDER_MODE)} reports. */
    public static int getRenderMode() {
        return renderMode;
    }

    public static boolean isFeedbackMode() {
        return renderMode == GL11.GL_FEEDBACK;
    }

    public static void glFeedbackBuffer(int type, FloatBuffer buffer) {
        // Only the five feedback types are defined; anything else is
        // GL_INVALID_ENUM and must leave the installed buffer, its size and
        // the vertex mask untouched. computeMask's default answered an
        // undefined type with the GL_2D mask while the call still replaced
        // the buffer, so feedback silently landed in the refused buffer
        // with the wrong per-vertex shape. The guard refused the call but
        // recorded no error, so glGetError still answered GL_NO_ERROR; it
        // also sat behind the feedback-mode check, so an undefined type
        // inside feedback mode was refused silently too. Validate the enum
        // first, before the mode check and before touching the buffer.
        if (type != GL11.GL_2D && type != GL11.GL_3D && type != GL11.GL_3D_COLOR
                && type != GL11.GL_3D_COLOR_TEXTURE && type != GL11.GL_4D_COLOR_TEXTURE) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        if (renderMode == GL11.GL_FEEDBACK) {
            // GL defines re-specifying the feedback buffer while already in
            // feedback mode as GL_INVALID_OPERATION. The refusal left the
            // installed buffer, size, mask and collected count standing, but
            // only logged, so glGetError answered GL_NO_ERROR.
            EXECUTOR.recordError(GL11.GL_INVALID_OPERATION);
            return;
        }
        feedbackBuffer = buffer;
        feedbackBufferSize = buffer.remaining();
        feedbackMask = computeMask(type);
        feedbackCount = 0;
    }

    public static int glRenderMode(int mode) {
        // Only GL_RENDER, GL_SELECT and GL_FEEDBACK are defined; anything else is
        // GL_INVALID_ENUM and must leave the current mode (and the feedback count
        // collected in it) untouched, so the GL_RENDER_MODE query never answers a
        // refused mode back. The guard refused the call but recorded no error,
        // so glGetError still answered GL_NO_ERROR.
        if (mode != GL11.GL_RENDER && mode != GL11.GL_SELECT && mode != GL11.GL_FEEDBACK) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return 0;
        }
        if (mode == GL11.GL_FEEDBACK && feedbackBuffer == null) {
            // GL defines entering feedback mode before glFeedbackBuffer has
            // ever been called as GL_INVALID_OPERATION. The seat entered
            // feedback anyway with no buffer installed, so feedback tokens
            // had nowhere to land and glGetError answered GL_NO_ERROR.
            // Refuse before the count/mode move, leaving the current mode
            // (and anything collected in it) standing.
            EXECUTOR.recordError(GL11.GL_INVALID_OPERATION);
            return 0;
        }
        int result = switch (renderMode) {
            case GL11.GL_FEEDBACK -> (feedbackCount > feedbackBufferSize) ? -1 : feedbackCount;
            case GL11.GL_RENDER, GL11.GL_SELECT -> 0;
            default -> 0;
        };

        if (mode == GL11.GL_SELECT) {
            GLStateManager.LOGGER.warn("glRenderMode(GL_SELECT): selection mode not emulated");
        }

        feedbackCount = 0;
        renderMode = mode;
        return result;
    }

    public static void glPassThrough(float token) {
        if (renderMode == GL11.GL_FEEDBACK) {
            feedbackToken(GL11.GL_PASS_THROUGH_TOKEN);
            feedbackToken(token);
        }
    }

    private static void feedbackToken(float token) {
        if (feedbackCount < feedbackBufferSize) {
            feedbackBuffer.put(feedbackBuffer.position() + feedbackCount, token);
        }
        feedbackCount++;
    }

    private static void feedbackVertex(float winX, float winY, float winZ, float winW) {
        feedbackToken(winX);
        feedbackToken(winY);
        if ((feedbackMask & FB_3D) != 0) feedbackToken(winZ);
        if ((feedbackMask & FB_4D) != 0) feedbackToken(winW);
        if ((feedbackMask & FB_COLOR) != 0) {
            feedbackToken(1f);
            feedbackToken(1f);
            feedbackToken(1f);
            feedbackToken(1f);
        }
        if ((feedbackMask & FB_TEXTURE) != 0) {
            feedbackToken(0f);
            feedbackToken(0f);
            feedbackToken(0f);
            feedbackToken(1f);
        }
    }

    private static void transformAndEmitVertex(float x, float y, float z) {
        clipVec.set(x, y, z, 1.0f);
        mvpMatrix.transform(clipVec);

        final float w = clipVec.w;
        final float ndcX = clipVec.x / w;
        final float ndcY = clipVec.y / w;
        final float ndcZ = clipVec.z / w;

        final ViewportState vp = GLStateManager.getViewportState();
        final float winX = vp.x + vp.width * (ndcX + 1.0f) * 0.5f;
        final float winY = vp.y + vp.height * (ndcY + 1.0f) * 0.5f;
        final float winZ = (float) ((vp.depthRangeFar - vp.depthRangeNear) * ndcZ + (vp.depthRangeFar + vp.depthRangeNear)) * 0.5f;
        final float winW = 1.0f / w;

        feedbackVertex(winX, winY, winZ, winW);
    }

    private static int positionStride() {
        final int s = GLStateManager.getVertexAttrib(0).effectiveStride();
        return (s != 0) ? s : 12;
    }

    private static long positionOffset() {
        return GLStateManager.getVertexAttrib(0).offset;
    }

    public static void processDrawArrays(int mode, int first, int count) {
        computeMVP();
        final int stride = positionStride();
        final long posOffset = positionOffset();
        final int byteCount = count * stride;
        ensureReadbackCapacity(byteCount);
        readbackBuf.clear().limit(byteCount);
        EXECUTOR.getBufferSubData(GL15.GL_ARRAY_BUFFER, (long) first * stride + posOffset, readbackBuf);

        emitAllPrimitives(mode, count, i -> i, stride);
    }

    public static void processDrawElements(int mode, int indexCount, int type, long eboOffset) {
        computeMVP();
        final int stride = positionStride();

        final int elementSize = VAOManager.Attrib.glTypeSizeBytes(type);
        final int indexByteCount = indexCount * elementSize;
        ensureIndexReadbackCapacity(indexByteCount);
        indexReadbackBuf.clear().limit(indexByteCount);
        EXECUTOR.getBufferSubData(GL15.GL_ELEMENT_ARRAY_BUFFER, eboOffset, indexReadbackBuf);
        final ByteBuffer indexBuf = indexReadbackBuf;

        int minIdx = Integer.MAX_VALUE, maxIdx = Integer.MIN_VALUE;
        for (int i = 0; i < indexCount; i++) {
            final int idx = ImmediateModeRecorder.readIndex(indexBuf, type, 0, i);
            if (idx < minIdx) minIdx = idx;
            if (idx > maxIdx) maxIdx = idx;
        }

        final long posOffset = positionOffset();
        final int vertexCount = maxIdx - minIdx + 1;
        final int byteCount = vertexCount * stride;
        ensureReadbackCapacity(byteCount);
        readbackBuf.clear().limit(byteCount);
        EXECUTOR.getBufferSubData(GL15.GL_ARRAY_BUFFER, (long) minIdx * stride + posOffset, readbackBuf);

        final int base = minIdx;
        emitAllPrimitives(mode, indexCount, i -> ImmediateModeRecorder.readIndex(indexBuf, type, 0, i) - base, stride);
    }

    public static void processDrawElements(int mode, ByteBuffer indices) {
        final int basePos = indices.position();
        processDrawElementsImpl(mode, indices.remaining(), i -> indices.get(basePos + i) & 0xFF);
    }

    public static void processDrawElements(int mode, ShortBuffer indices) {
        final int basePos = indices.position();
        processDrawElementsImpl(mode, indices.remaining(), i -> indices.get(basePos + i) & 0xFFFF);
    }

    public static void processDrawElements(int mode, IntBuffer indices) {
        final int basePos = indices.position();
        processDrawElementsImpl(mode, indices.remaining(), i -> indices.get(basePos + i));
    }

    public static void processDrawElements(int mode, int count, int type, ByteBuffer indices) {
        final int pos = indices.position();
        final IndexReader reader = switch (type) {
            case GL11.GL_UNSIGNED_BYTE -> i -> indices.get(pos + i) & 0xFF;
            case GL11.GL_UNSIGNED_SHORT -> i -> indices.getShort(pos + i * 2) & 0xFFFF;
            case GL11.GL_UNSIGNED_INT -> i -> indices.getInt(pos + i * 4);
            default -> i -> 0;
        };
        processDrawElementsImpl(mode, count, reader);
    }

    private static void processDrawElementsImpl(int mode, int count, IndexReader reader) {
        computeMVP();
        final int stride = positionStride();

        int minIdx = Integer.MAX_VALUE, maxIdx = Integer.MIN_VALUE;
        for (int i = 0; i < count; i++) {
            final int idx = reader.read(i);
            if (idx < minIdx) minIdx = idx;
            if (idx > maxIdx) maxIdx = idx;
        }

        readVerticesFromVBO(minIdx, maxIdx, stride);
        final int base = minIdx;
        emitAllPrimitives(mode, count, i -> reader.read(i) - base, stride);
    }

    private static void computeMVP() {
        mvpMatrix.set(GLStateManager.getProjectionMatrix()).mul(GLStateManager.getModelViewMatrix());
    }

    private static int computeMask(int type) {
        return switch (type) {
            case GL11.GL_2D -> 0;
            case GL11.GL_3D -> FB_3D;
            case GL11.GL_3D_COLOR -> FB_3D | FB_COLOR;
            case GL11.GL_3D_COLOR_TEXTURE -> FB_3D | FB_COLOR | FB_TEXTURE;
            case GL11.GL_4D_COLOR_TEXTURE -> FB_3D | FB_4D | FB_COLOR | FB_TEXTURE;
            default -> 0;
        };
    }

    private static void ensureReadbackCapacity(int bytes) {
        if (readbackBuf.capacity() < bytes) {
            readbackBuf = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
        }
    }

    private static void ensureIndexReadbackCapacity(int bytes) {
        if (indexReadbackBuf.capacity() < bytes) {
            indexReadbackBuf = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
        }
    }

    private static void readVerticesFromVBO(int minIdx, int maxIdx, int stride) {
        final long posOffset = positionOffset();
        final int vertexCount = maxIdx - minIdx + 1;
        final int byteCount = vertexCount * stride;
        ensureReadbackCapacity(byteCount);
        readbackBuf.clear().limit(byteCount);
        EXECUTOR.getBufferSubData(GL15.GL_ARRAY_BUFFER, (long) minIdx * stride + posOffset, readbackBuf);
    }

    private static void emitVertex(int vertexIndex, int stride) {
        final float x = readbackBuf.getFloat(vertexIndex * stride);
        final float y = readbackBuf.getFloat(vertexIndex * stride + 4);
        final float z = readbackBuf.getFloat(vertexIndex * stride + 8);
        transformAndEmitVertex(x, y, z);
    }

    private static void emitAllPrimitives(int mode, int count, IndexReader reader, int stride) {
        switch (mode) {
            case GL11.GL_POINTS:
                for (int i = 0; i < count; i++) {
                    feedbackToken(GL11.GL_POINT_TOKEN);
                    emitVertex(reader.read(i), stride);
                }
                break;

            case GL11.GL_LINES:
                for (int i = 0; i + 1 < count; i += 2) {
                    feedbackToken(i == 0 ? GL11.GL_LINE_RESET_TOKEN : GL11.GL_LINE_TOKEN);
                    emitVertex(reader.read(i), stride);
                    emitVertex(reader.read(i + 1), stride);
                }
                break;

            case GL11.GL_LINE_STRIP:
                for (int i = 0; i + 1 < count; i++) {
                    feedbackToken(i == 0 ? GL11.GL_LINE_RESET_TOKEN : GL11.GL_LINE_TOKEN);
                    emitVertex(reader.read(i), stride);
                    emitVertex(reader.read(i + 1), stride);
                }
                break;

            case GL11.GL_LINE_LOOP:
                for (int i = 0; i + 1 < count; i++) {
                    feedbackToken(i == 0 ? GL11.GL_LINE_RESET_TOKEN : GL11.GL_LINE_TOKEN);
                    emitVertex(reader.read(i), stride);
                    emitVertex(reader.read(i + 1), stride);
                }
                if (count > 2) {
                    feedbackToken(GL11.GL_LINE_TOKEN);
                    emitVertex(reader.read(count - 1), stride);
                    emitVertex(reader.read(0), stride);
                }
                break;

            case GL11.GL_TRIANGLES:
                for (int i = 0; i + 2 < count; i += 3) {
                    feedbackToken(GL11.GL_POLYGON_TOKEN);
                    feedbackToken(3);
                    emitVertex(reader.read(i), stride);
                    emitVertex(reader.read(i + 1), stride);
                    emitVertex(reader.read(i + 2), stride);
                }
                break;

            case GL11.GL_TRIANGLE_STRIP:
                for (int i = 0; i + 2 < count; i++) {
                    feedbackToken(GL11.GL_POLYGON_TOKEN);
                    feedbackToken(3);
                    if ((i & 1) == 0) {
                        emitVertex(reader.read(i), stride);
                        emitVertex(reader.read(i + 1), stride);
                    } else {
                        emitVertex(reader.read(i + 1), stride);
                        emitVertex(reader.read(i), stride);
                    }
                    emitVertex(reader.read(i + 2), stride);
                }
                break;

            case GL11.GL_TRIANGLE_FAN:
                for (int i = 1; i + 1 < count; i++) {
                    feedbackToken(GL11.GL_POLYGON_TOKEN);
                    feedbackToken(3);
                    emitVertex(reader.read(0), stride);
                    emitVertex(reader.read(i), stride);
                    emitVertex(reader.read(i + 1), stride);
                }
                break;

            case GL11.GL_QUADS:
                for (int i = 0; i + 3 < count; i += 4) {
                    feedbackToken(GL11.GL_POLYGON_TOKEN);
                    feedbackToken(4);
                    emitVertex(reader.read(i), stride);
                    emitVertex(reader.read(i + 1), stride);
                    emitVertex(reader.read(i + 2), stride);
                    emitVertex(reader.read(i + 3), stride);
                }
                break;

            case GL11.GL_QUAD_STRIP:
                for (int i = 0; i + 3 < count; i += 2) {
                    feedbackToken(GL11.GL_POLYGON_TOKEN);
                    feedbackToken(4);
                    emitVertex(reader.read(i), stride);
                    emitVertex(reader.read(i + 1), stride);
                    emitVertex(reader.read(i + 3), stride);
                    emitVertex(reader.read(i + 2), stride);
                }
                break;

            case GL11.GL_POLYGON:
                if (count >= 3) {
                    feedbackToken(GL11.GL_POLYGON_TOKEN);
                    feedbackToken(count);
                    for (int i = 0; i < count; i++) {
                        emitVertex(reader.read(i), stride);
                    }
                }
                break;

            default:
                throw new UnsupportedOperationException("Feedback mode: unsupported primitive mode 0x" + Integer.toHexString(mode));
        }
    }

    static void reset() {
        renderMode = GL11.GL_RENDER;
        feedbackBuffer = null;
        feedbackBufferSize = 0;
        feedbackMask = 0;
        feedbackCount = 0;
    }
}
