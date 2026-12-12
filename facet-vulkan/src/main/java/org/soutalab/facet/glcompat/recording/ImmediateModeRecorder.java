package org.soutalab.facet.glcompat.recording;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.soutalab.facet.glcompat.gtnh.client.renderer.DirectTessellator;
import org.soutalab.facet.glcompat.gtnh.client.renderer.TessellatorManager;
import org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.VertexFormatElement.Usage;
import org.soutalab.facet.glcompat.GLStateManager;
import org.soutalab.facet.glcompat.GLTypes;
import org.soutalab.facet.glcompat.QuadConverter;
import org.soutalab.facet.glcompat.ffp.VAOManager;
import org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;

import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;
import org.soutalab.facet.glcompat.GLSMBuffers;

import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memGetByte;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memGetInt;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memGetShort;

/**
 * Immediate-mode entry points (glBegin / glEnd / glVertex and the client-array
 * draw conversions) funnelled into a {@link DirectTessellator}. Display-list
 * compilation records through here, and so does the live core-profile
 * emulation of immediate mode, so both paths share one vertex sink.
 */
public final class ImmediateModeRecorder {
    private static final DirectTessellator tessellator = new DirectTessellator(TessellatorManager.DEFAULT_BUFFER_SIZE);

    /** Separate tessellator for the splash thread. Nulled after splash completes. */
    private static DirectTessellator splashTessellator;

    private ImmediateModeRecorder() {

    }

    public static void initSplashTessellator() {
        splashTessellator = new DirectTessellator(TessellatorManager.DEFAULT_BUFFER_SIZE);
    }

    public static void destroySplashTessellator() {
        splashTessellator = null;
    }

    private static DirectTessellator tessellator() {
        final DirectTessellator splash = splashTessellator;
        if (splash != null && Thread.currentThread() != GLStateManager.getMainThread()) {
            return splash;
        }
        return tessellator;
    }

    public static DirectTessellator getInternalTessellator() {
        return tessellator();
    }

    public static boolean isDrawing() {
        return tessellator().isDrawing();
    }

    /** Current texture coordinate, forwarded from GLStateManager.glTexCoord*. */
    public static void setTexCoord(float s, float t) {
        tessellator().setTextureUV(s, t);
    }

    /** Lightmap coordinate for texture unit 1, packed into the brightness word. */
    public static void setLightmapCoord(float s, float t) {
        final int low = (int) s & 0xFFFF;
        final int high = (int) t << 16;
        tessellator().setBrightness(high | low);
    }

    /** Current normal, forwarded from GLStateManager.glNormal*. */
    public static void setNormal(float x, float y, float z) {
        tessellator().setNormal(x, y, z);
    }

    /** Current colour, forwarded from GLStateManager.glColor* inside a begin/end block. */
    public static void setColor(float r, float g, float b, float a) {
        tessellator().setColorRGBA(channel(r), channel(g), channel(b), channel(a));
    }

    private static int channel(float value) {
        return (int) (value * 255.0f);
    }

    /** Open a primitive (GL_QUADS, GL_TRIANGLES, ...) on a freshly reset tessellator. */
    public static void begin(int primitiveType) {
        startPrimitive(primitiveType, false);
    }

    /** Like {@link #begin}, plus a colour sync from the cached GL state; live emulation only. */
    public static void beginLive(int primitiveType) {
        startPrimitive(primitiveType, true);
    }

    private static void startPrimitive(int primitiveType, boolean syncColor) {
        final DirectTessellator t = tessellator();
        t.reset();
        t.startDrawing(primitiveType);
        if (syncColor) {
            final var c = GLStateManager.getColor();
            t.setColorRGBA(channel(c.getRed()), channel(c.getGreen()), channel(c.getBlue()), channel(c.getAlpha()));
        }
    }

    /**
     * Close the open primitive and hand the tessellator back at once, so the
     * caller can place the accumulated draw at this exact command position.
     *
     * @return the tessellator holding the geometry, or null when it stayed empty
     */
    public static DirectTessellator end() {
        final DirectTessellator t = tessellator();
        if (t.isDrawing()) {
            t.setDrawing(false);
            return t.isEmpty() ? null : t;
        }
        throw new IllegalStateException("glEnd called without glBegin");
    }

    /** One vertex under the attributes current at call time. */
    public static void vertex(float x, float y, float z) {
        final DirectTessellator t = tessellator();
        if (t.isDrawing()) {
            t.addVertex(x, y, z);
            return;
        }
        throw new IllegalStateException("glVertex called outside glBegin/glEnd");
    }

    /**
     * Emit one vertex from the enabled client arrays at {@code index} ({@code glArrayElement}),
     * inside the open glBegin/glEnd block. Reuses the recorded-draw reader machinery, so VBO-backed
     * and client-memory arrays both read through the same bounds-checked path as glDrawArrays.
     *
     * @return whether a position array was readable (false leaves the vertex unemitted)
     */
    public static boolean arrayElement(int index) {
        if (!tessellator().isDrawing() || index < 0) {
            return false;
        }
        return withReaders(index, 1, false, false, () -> {
            readVertexFromBuffer(tessellator(), index);
            return true;
        });
    }

    /**
     * Whether any vertex has been captured. With immediate flushing this is
     * normally false (end() hands geometry back at once); it survives for the
     * edge cases where a primitive fails to convert, e.g. incomplete quads.
     */
    public static boolean hasGeometry() {
        return tessellator().getVertexCount() != 0;
    }

    /** Drop all captured state, current texcoord and normal included; used at display-list start. */
    public static void reset() {
        tessellator().reset();
    }

    private static final int LOC_POSITION = Usage.POSITION.getAttributeLocation();
    private static final int LOC_NORMAL = Usage.NORMAL.getAttributeLocation();
    private static final int LOC_COLOR = Usage.COLOR.getAttributeLocation();
    private static final int LOC_UV0 = Usage.PRIMARY_UV.getAttributeLocation();
    private static final int LOC_UV1 = Usage.SECONDARY_UV.getAttributeLocation();
    private static final int NUM_ATTRIBS = computeAttribSlotCount();

    private static int computeAttribSlotCount() {
        int highest = 0;
        for (Usage usage : Usage.values()) {
            highest = Math.max(highest, usage.getAttributeLocation());
        }
        return highest + 1;
    }

    private static final ByteBuffer[] scratchAttribBuffers = new ByteBuffer[NUM_ATTRIBS];
    private static final long[] scratchAttribBaseOffsets = new long[NUM_ATTRIBS];
    private static final int[] scratchVBOIds = new int[NUM_ATTRIBS];
    private static final ByteBuffer[] scratchVBOBuffers = new ByteBuffer[NUM_ATTRIBS];
    private static final long[] scratchVBOReadOffsets = new long[NUM_ATTRIBS];

    /** One enabled attribute staged for readback: where its bytes live and how to walk them. */
    private static final class AttribReader {
        ByteBuffer buffer;
        int step;
        int origin;
        int components;
        int location;
        VAOManager.Attrib source;
    }

    private static final AttribReader[] readerTable = new AttribReader[NUM_ATTRIBS];
    private static int secondaryCount;
    private static final int[] secondarySlots = new int[NUM_ATTRIBS - 1];
    private static int positionSlot = -1;
    private static final AtomicInteger INVALID_READ_LOG_COUNT = new AtomicInteger();
    private static final int INVALID_READ_LOG_LIMIT = 64;

    // Record-time loss census for client-array draws. The 0.3 line lost this draw family twice -
    // once at list registration and once at the uploader (14c9ee397) - and both times the loss was
    // silent: the list stored state commands only and replayed as nothing. These counters name the
    // ways a recorded client-array draw can still come back empty, so a leg can separate "the draw
    // never entered the recording" from "recorded but not drawn" instead of guessing from pixels.
    private static final AtomicInteger DLREC_PROCESS_CALLS = new AtomicInteger();
    private static final AtomicInteger DLREC_NULL_NO_POSITION = new AtomicInteger();
    private static final AtomicInteger DLREC_NULL_EMPTY = new AtomicInteger();
    private static final AtomicInteger DLREC_ADDRESS_ATTRIBS_READ = new AtomicInteger();

    /** Client-array draw conversions attempted during recording (all three process* entries). */
    public static int dlrecProcessCalls() {
        return DLREC_PROCESS_CALLS.get();
    }

    /** Conversions that produced nothing because no position reader could be built. */
    public static int dlrecNullNoPosition() {
        return DLREC_NULL_NO_POSITION.get();
    }

    /** Conversions that produced no geometry (empty index scan, unreadable element buffer, empty primitive). */
    public static int dlrecNullEmpty() {
        return DLREC_NULL_EMPTY.get();
    }

    /** Enabled attribs read through the raw-address form while recording. */
    public static int dlrecAddressAttribsRead() {
        return DLREC_ADDRESS_ATTRIBS_READ.get();
    }

    static {
        Arrays.setAll(readerTable, i -> new AttribReader());
    }

    /**
     * Process a glDrawArrays call during display list recording.
     * Reads vertex data from VBOs or client memory referenced by VAOManager and converts to immediate mode geometry.
     */
    public static DirectTessellator processDrawArraysFromAttribs(int mode, int first, int count) {
        DLREC_PROCESS_CALLS.incrementAndGet();
        return withReaders(first, count, null, true, () -> {
            final DirectTessellator result = readVerticesFromBuffer(mode, first, count);
            if (result == null) DLREC_NULL_EMPTY.incrementAndGet();
            return result;
        });
    }

    /**
     * glDrawElements with client-memory indices, recorded. The index range is
     * scanned up front, so the readback window covers only the vertices the
     * draw actually touches.
     */
    public static DirectTessellator processDrawElementsFromAttribs(int mode, int count, int indexType, long indices) {
        DLREC_PROCESS_CALLS.incrementAndGet();
        final long window = QuadConverter.scanMinMaxIndex(indices, indexType, count);
        if (window == -1L) {
            DLREC_NULL_EMPTY.incrementAndGet();
            return null;
        }
        final int lowVertex = (int) window;
        final int windowSize = (int) (window >>> 32) - lowVertex + 1;
        return withReaders(lowVertex, windowSize, null, true, () -> {
            begin(mode);
            final DirectTessellator t = tessellator();
            final int stride = GLTypes.sizeBytes(indexType);
            for (int i = 0; i < count; i++) {
                readVertexFromBuffer(t, indexFromClientMemory(indices + (long) i * stride, indexType));
            }
            final DirectTessellator result = end();
            if (result == null) DLREC_NULL_EMPTY.incrementAndGet();
            return result;
        });
    }

    /** One index read straight from client memory at {@code address}, widened per its GL type. */
    private static int indexFromClientMemory(long address, int indexType) {
        if (indexType == GL11.GL_UNSIGNED_BYTE) return memGetByte(address) & 0xFF;
        if (indexType == GL11.GL_UNSIGNED_SHORT) return memGetShort(address) & 0xFFFF;
        return memGetInt(address);
    }

    /**
     * Process a glDrawElements call during display list recording when a VBO is bound.
     */
    public static DirectTessellator processDrawElementsFromVBO(int mode, int indicesCount, int indexType, long indicesOffset, int eboId) {
        if (eboId == 0) return null;
        DLREC_PROCESS_CALLS.incrementAndGet();

        return withReaders(-1, 0, null, true, () -> {
            final int prevEBO = GLStateManager.getBoundEBO();
            GLSMBuffers.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, eboId);
            final int eboSize = EXECUTOR.getBufferParameteri(GL15.GL_ELEMENT_ARRAY_BUFFER, GL15.GL_BUFFER_SIZE);
            if (eboSize <= 0) {
                GLSMBuffers.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, prevEBO);
                DLREC_NULL_EMPTY.incrementAndGet();
                return null;
            }

            final int indexSize = VAOManager.Attrib.glTypeSizeBytes(indexType);
            final int eboReadOffset = (int) indicesOffset;
            final int eboReadSize = indicesCount * indexSize;
            if (eboReadOffset + eboReadSize > eboSize) {
                GLStateManager.LOGGER.warn("[EBO] Read range {}+{} exceeds buffer size {}", eboReadOffset, eboReadSize, eboSize);
                GLSMBuffers.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, prevEBO);
                DLREC_NULL_EMPTY.incrementAndGet();
                return null;
            }
            final ByteBuffer eboData = MemoryUtilities.memAlloc(eboReadSize);
            EXECUTOR.getBufferSubData(GL15.GL_ELEMENT_ARRAY_BUFFER, eboReadOffset, eboData);
            GLSMBuffers.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, prevEBO);

            try {
                final DirectTessellator result = readVerticesFromBufferIndexed(mode, eboData, indexType, 0, indicesCount);
                if (result == null) DLREC_NULL_EMPTY.incrementAndGet();
                return result;
            } finally {
                MemoryUtilities.memFree(eboData);
            }
        });
    }

    /**
     * Reads the vertex window back, prepares the attrib readers and runs {@code body};
     * without a position reader it returns {@code noPosition} instead. Readback buffers
     * are freed on every path, including a throwing body.
     */
    private static <T> T withReaders(int firstVertex, int vertexCount, T noPosition,
            boolean countNoPosition, Supplier<T> body) {
        final int readVBOCount = readbackAttribVBOs(firstVertex, vertexCount);
        try {
            prepareReaders();
            if (positionSlot < 0) {
                if (countNoPosition) DLREC_NULL_NO_POSITION.incrementAndGet();
                return noPosition;
            }
            return body.get();
        } finally {
            freeReadbackBuffers(readVBOCount);
        }
    }

    /**
     * Read data for all enabled attribs into scratchAttribBuffers.
     * For VBO-backed attribs, reads VBO data. For client-memory attribs, uses the client pointer directly.
     */
    private static int readbackAttribVBOs(int firstVertex, int vertexCount) {
        int readVBOCount = 0;
        final int prevVBO = GLStateManager.getBoundVBO();
        final boolean partialRead = firstVertex >= 0;

        for (int i = 0; i < NUM_ATTRIBS; i++) {
            scratchAttribBuffers[i] = null;
            scratchAttribBaseOffsets[i] = 0;
            final VAOManager.Attrib a = GLStateManager.getVertexAttrib(i);
            if (!a.enabled) continue;

            if (a.vboId != 0) {
                // VBO-backed attrib — read from GPU
                ByteBuffer existing = null;
                int existingIdx = -1;
                for (int j = 0; j < readVBOCount; j++) {
                    if (scratchVBOIds[j] == a.vboId) {
                        existing = scratchVBOBuffers[j];
                        existingIdx = j;
                        break;
                    }
                }

                if (existing != null) {
                    scratchAttribBuffers[i] = existing;
                    scratchAttribBaseOffsets[i] = scratchVBOReadOffsets[existingIdx];
                } else {
                    GLSMBuffers.glBindBuffer(GL15.GL_ARRAY_BUFFER, a.vboId);
                    final int bufferSize = EXECUTOR.getBufferParameteri(GL15.GL_ARRAY_BUFFER, GL15.GL_BUFFER_SIZE);
                    if (bufferSize <= 0) {
                        GLStateManager.LOGGER.warn("[VBO Readback] GL_BUFFER_SIZE={} for VBO {}", bufferSize, a.vboId);
                        continue;
                    }

                    final long readOffset;
                    final int readSize;
                    if (partialRead) {
                        final int stride = a.effectiveStride();
                        long rangeStart = a.offset + (long) firstVertex * stride;
                        long rangeEnd = a.offset + (long) (firstVertex + vertexCount - 1) * stride + (long) a.size * a.typeSizeBytes();

                        for (int k = 0; k < NUM_ATTRIBS; k++) {
                            if (k == i) continue;
                            final VAOManager.Attrib ak = GLStateManager.getVertexAttrib(k);
                            if (!ak.enabled || ak.vboId != a.vboId) continue;
                            final int ks = ak.effectiveStride();
                            rangeStart = Math.min(rangeStart, ak.offset + (long) firstVertex * ks);
                            rangeEnd = Math.max(rangeEnd, ak.offset + (long) (firstVertex + vertexCount - 1) * ks
                                + (long) ak.size * ak.typeSizeBytes());
                        }
                        rangeStart = Math.max(0, rangeStart);
                        rangeEnd = Math.min(bufferSize, rangeEnd);
                        readOffset = rangeStart;
                        readSize = (int) (rangeEnd - rangeStart);
                    } else {
                        readOffset = 0;
                        readSize = bufferSize;
                    }

                    if (readSize <= 0) continue;

                    final ByteBuffer buf = MemoryUtilities.memAlloc(readSize);
                    EXECUTOR.getBufferSubData(GL15.GL_ARRAY_BUFFER, readOffset, buf);
                    scratchAttribBuffers[i] = buf;
                    scratchAttribBaseOffsets[i] = readOffset;
                    scratchVBOIds[readVBOCount] = a.vboId;
                    scratchVBOReadOffsets[readVBOCount] = readOffset;
                    scratchVBOBuffers[readVBOCount] = buf;
                    readVBOCount++;
                }
            } else if (a.clientPointer != null) {
                // Client-memory attrib — use pointer directly (no allocation needed)
                scratchAttribBuffers[i] = a.clientPointer;
            } else if (a.clientAddress != 0L) {
                // Address-form attrib: the pointer argument was a raw memory address - no
                // ARRAY_BUFFER bound and no buffer object. This is the form every LWJGL
                // buffer-overload call takes once the transformer routes it to the
                // long-pointer entry points: GVCR2's Tessellator2 and Flan's TmtTessellator
                // both draw their display lists this way. The live path reads the same
                // address through VAOManager.uploadClientArraysToVBO; the recorder skipped
                // the attrib outright, so no position reader was ever built, the draw was
                // dropped at compile time, and the list kept only its state commands -
                // recorded, replayed, and presenting nothing. The extent is the draw's own
                // vertex window, the only bound an address carries; the base offset is
                // a.offset, which for this form IS the address (VAOManager.store), so the
                // readers index from the start of the wrapped window.
                final int extent = VAOManager.computeAddressUploadLength(a, firstVertex, vertexCount);
                if (extent > 0) {
                    scratchAttribBuffers[i] = MemoryUtilities.memByteBuffer(a.clientAddress, extent);
                    scratchAttribBaseOffsets[i] = a.offset;
                    DLREC_ADDRESS_ATTRIBS_READ.incrementAndGet();
                }
            }
        }

        GLSMBuffers.glBindBuffer(GL15.GL_ARRAY_BUFFER, prevVBO);

        return readVBOCount;
    }

    private static void freeReadbackBuffers(int readVBOCount) {
        for (int i = 0; i < readVBOCount; i++) {
            MemoryUtilities.memFree(scratchVBOBuffers[i]);
            scratchVBOBuffers[i] = null;
        }
    }

    /** Stage every scratch buffer that holds bytes into its reader slot, splitting position out. */
    private static void prepareReaders() {
        secondaryCount = 0;
        positionSlot = -1;

        for (int slot = 0; slot < NUM_ATTRIBS; slot++) {
            final ByteBuffer buf = scratchAttribBuffers[slot];
            if (buf == null) continue;
            bindReader(slot, buf);
            if (slot == LOC_POSITION) {
                positionSlot = slot;
            } else {
                secondarySlots[secondaryCount++] = slot;
            }
        }
    }

    private static void bindReader(int slot, ByteBuffer buf) {
        final VAOManager.Attrib a = GLStateManager.getVertexAttrib(slot);
        final AttribReader r = readerTable[slot];
        r.buffer = buf;
        r.step = a.effectiveStride();
        r.origin = (int) (a.offset - scratchAttribBaseOffsets[slot]);
        r.components = a.size;
        r.location = slot;
        r.source = a;
    }

    private static DirectTessellator readVerticesFromBuffer(int mode, int first, int count) {
        return readVertices(mode, count, i -> first + i);
    }

    private static DirectTessellator readVerticesFromBufferIndexed(int mode, ByteBuffer eboData, int indexType, int eboOffset, int indicesCount) {
        return readVertices(mode, indicesCount, i -> readIndex(eboData, indexType, eboOffset, i));
    }

    private static DirectTessellator readVertices(int mode, int count, IntUnaryOperator vertexAt) {
        begin(mode);
        final DirectTessellator t = tessellator();
        for (int i = 0; i < count; i++) {
            readVertexFromBuffer(t, vertexAt.applyAsInt(i));
        }
        return end();
    }

    public static int readIndex(ByteBuffer ebo, int indexType, int eboOffset, int i) {
        if (indexType == GL11.GL_UNSIGNED_BYTE) return ebo.get(eboOffset + i) & 0xFF;
        if (indexType == GL11.GL_UNSIGNED_SHORT) return ebo.getShort(eboOffset + i * 2) & 0xFFFF;
        if (indexType == GL11.GL_UNSIGNED_INT) return ebo.getInt(eboOffset + i * 4);
        return i;
    }

    private static void readVertexFromBuffer(DirectTessellator t, int vertexIndex) {
        for (int i = 0; i < secondaryCount; i++) {
            final AttribReader r = readerTable[secondarySlots[i]];
            final int base = r.origin + vertexIndex * r.step;
            if (!canRead(r, vertexIndex)) {
                logInvalidRead(r, vertexIndex, base);
                continue;
            }
            emitAttrib(t, r, base);
        }

        if (positionSlot >= 0) {
            final AttribReader r = readerTable[positionSlot];
            final int base = r.origin + vertexIndex * r.step;
            if (!canRead(r, vertexIndex)) {
                logInvalidRead(r, vertexIndex, base);
                return;
            }
            final float z = r.components >= 3 ? component(r, base, 2) : 0.0f;
            t.addVertex(component(r, base, 0), component(r, base, 1), z);
        }
    }

    private static boolean canRead(AttribReader reader, int vertexIndex) {
        if (reader.buffer == null || reader.components <= 0 || reader.step < 0 || vertexIndex < 0) {
            return false;
        }

        final long base = reader.origin + (long) vertexIndex * reader.step;
        final long end = base + (long) reader.components * reader.source.typeSizeBytes();
        return base >= 0 && end >= base && end <= reader.buffer.capacity();
    }

    private static void logInvalidRead(AttribReader reader, int vertexIndex, int base) {
        final int logNumber = INVALID_READ_LOG_COUNT.incrementAndGet();
        if (logNumber <= INVALID_READ_LOG_LIMIT) {
            GLStateManager.LOGGER.warn(
                "[ImmediateModeRecorder] Skipping out-of-bounds vertex attribute read #{} location={} vertex={} "
                    + "base={} capacity={} size={} type=0x{} stride={} vbo={}",
                logNumber,
                reader.location,
                vertexIndex,
                base,
                reader.buffer == null ? -1 : reader.buffer.capacity(),
                reader.components,
                Integer.toHexString(reader.source.type),
                reader.step,
                reader.source.vboId);
        }
    }

    private static float component(AttribReader r, int base, int index) {
        return r.source.readComponent(r.buffer, base, index);
    }

    private static float componentOr(AttribReader r, int base, int index, float fallback) {
        return r.components > index ? component(r, base, index) : fallback;
    }

    private static void emitAttrib(DirectTessellator t, AttribReader r, int base) {
        // LOC_* are runtime values (Usage.getAttributeLocation()), not compile-time
        // constants, so they cannot be switch case labels; dispatch with comparisons.
        if (r.location == LOC_NORMAL) {
            t.setNormal(component(r, base, 0), component(r, base, 1), component(r, base, 2));
        } else if (r.location == LOC_UV0) {
            t.setTextureUV(component(r, base, 0), componentOr(r, base, 1, 0.0f));
        } else if (r.location == LOC_UV1) {
            emitLightmap(t, r, base);
        } else if (r.location == LOC_COLOR) {
            t.setColorRGBA(
                channel(component(r, base, 0)),
                channel(component(r, base, 1)),
                channel(component(r, base, 2)),
                channel(componentOr(r, base, 3, 1.0f)));
        }
    }

    /** UV1 is the lightmap: two coordinates packed into the single brightness word. */
    private static void emitLightmap(DirectTessellator t, AttribReader r, int base) {
        if (r.source.type == GL11.GL_SHORT) {
            final int first = r.buffer.getShort(base) & 0xFFFF;
            final int second = r.components >= 2 ? r.buffer.getShort(base + 2) & 0xFFFF : 0;
            t.setBrightness(second << 16 | first);
        } else if (r.source.type == GL11.GL_FLOAT) {
            final int first = (int) r.buffer.getFloat(base) & 0xFFFF;
            final int second = r.components >= 2 ? (int) r.buffer.getFloat(base + 4) : 0;
            t.setBrightness(second << 16 | first);
        }
    }

}
