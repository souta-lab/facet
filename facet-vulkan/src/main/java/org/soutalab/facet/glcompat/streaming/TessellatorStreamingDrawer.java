package org.soutalab.facet.glcompat.streaming;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.soutalab.facet.glcompat.gtnh.client.renderer.DirectTessellator;
import org.soutalab.facet.glcompat.gtnh.client.renderer.cel.util.ModelQuadUtil;
import org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.DefaultVertexFormat;
import org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.VertexFlags;
import org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.VertexFormat;
import org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.VertexFormatElement;
import org.soutalab.facet.glcompat.GLStateManager;
import org.soutalab.facet.glcompat.GLContextState;
import org.soutalab.facet.glcompat.GLSMDraws;
import org.soutalab.facet.glcompat.GLSMCurrentAttribs;
import org.soutalab.facet.glcompat.ITessellatorData;
import org.soutalab.facet.glcompat.QuadConverter;
import org.soutalab.facet.glcompat.debug.DrawDiagnostics;
import org.soutalab.facet.glcompat.debug.PerfSampler;
import org.soutalab.facet.glcompat.ffp.ShaderManager;
import org.soutalab.facet.glcompat.ffp.FfpExtendedAttribs;
import org.soutalab.facet.glcompat.hooks.GLSMConfig;
import org.soutalab.facet.glcompat.hooks.GLSMHooks;
import org.soutalab.facet.glcompat.hooks.ImmediateExtendedAttribHandler;
import org.soutalab.facet.glcompat.hooks.LineDrawHandler;
import org.soutalab.facet.glcompat.states.Color4;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memAddress0;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memAlloc;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memCopy;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memFree;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memPutFloat;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memPutInt;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memPutLong;
import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;
import org.soutalab.facet.glcompat.GLSMBuffers;
import org.soutalab.facet.glcompat.GLSMVertexInput;

/**
 * Streaming draw path for tessellator output.
 * <p>
 * Instead of submitting the fixed-function client arrays the way vanilla does, each batch is
 * copied into a vertex buffer and drawn through a VAO, which is what a GL 3.3 core-profile
 * context accepts. Where the hardware supports it (GL 4.4 and up) the copy lands in a
 * persistent-mapped ring whose reuse is fenced; on older hardware, and whenever the ring
 * cannot take a batch, an orphaned buffer per vertex format takes over. Both buffer kinds
 * own a VAO set indexed by the format flags, sixteen combinations in total.
 */
public class TessellatorStreamingDrawer {

    private static final Logger LOG = LogManager.getLogger("TessellatorStreamingDrawer");
    private static final int FORMAT_COUNT = VertexFlags.BITSET_SIZE; // 16
    private static final int INITIAL_REPACK_CAPACITY = 0x10000;
    private static final int RAW_VERTEX_STRIDE_INTS = 8;

    // Ring used when persistent mapping is available; the per-format orphan
    // buffers below are both the fallback for older GL and the overflow path.
    private static PersistentStreamingBuffer ringBuffer;
    private static final OrphanStreamingBuffer[] fallbackBuffers = new OrphanStreamingBuffer[FORMAT_COUNT];

    // Staging for the extended-attribute interleave (see tryExtended).
    private static ByteBuffer extStaging;
    private static long extStagingAddress;
    private static int extStagingCapacity;

    // Staging that raw tessellator vertices are packed into before upload.
    private static ByteBuffer packBuffer;
    private static IntBuffer packIntView;
    private static long packAddress;
    private static int packCapacity;

    // Expanded geometry for line draws submitted as quads.
    private static ByteBuffer lineStripBuffer;
    private static long lineStripAddress;
    private static int lineStripCapacity;

    private static boolean booted;

    static {
        packBuffer = memAlloc(INITIAL_REPACK_CAPACITY);
        packCapacity = INITIAL_REPACK_CAPACITY;
        packAddress = memAddress0(packBuffer);
        packIntView = packBuffer.order(ByteOrder.nativeOrder()).asIntBuffer();
    }

    private static void init() {
        if (booted) return;
        booted = true;

        ringBuffer = PersistentStreamingBuffer.createOrNull(PersistentStreamingBuffer.DEFAULT_CAPACITY,
            PerfSampler.FenceSource.TESSELLATOR);
        if (ringBuffer != null) {
            LOG.info("Persistent streaming buffer created ({}MB)", PersistentStreamingBuffer.DEFAULT_CAPACITY / (1024 * 1024));
        }
    }

    /**
     * Draw the vanilla Tessellator's data using streaming VBO+VAO instead of FFP client arrays.
     */
    public static int draw(ITessellatorData tess) {
        final boolean perfDebugEnabled = PerfSampler.isEnabled();
        final long perfStart = perfDebugEnabled ? PerfSampler.begin(PerfSampler.Stage.STREAM_DRAW) : 0L;
        if (!tess.isDrawing()) {
            throw new IllegalStateException("Not tesselating!");
        }

        tess.setDrawing(false);

        final int vertexCount = tess.getVertexCount();
        if (vertexCount == 0) {
            final int result = tess.getRawBufferIndex() * 4;
            tess.angelica$reset();
            if (perfDebugEnabled) {
                PerfSampler.end(PerfSampler.Stage.STREAM_DRAW, perfStart);
            }
            return result;
        }

        // A quad draw without normals still needs one per face when the active program reads them; the handler
        // derives it from the four corners instead of the constant vanilla fills in.
        final ImmediateExtendedAttribHandler normalHandler = GLSMHooks.immediateExtendedHandler;
        final boolean faceNormals = !tess.hasNormals() && normalHandler != null
            && ImmediateExtendedAttribHandler.extPrimVerts(tess.getDrawMode(), vertexCount) == 4
            && normalHandler.wantsFaceNormals();
        final boolean hasNormals = tess.hasNormals() || faceNormals;

        // Determine the optimal vertex format from the tessellator's flags
        GLStateManager.requireExitVertexDefaults(!hasNormals, !tess.hasTexture(), !tess.hasColor(), !tess.hasBrightness());
        final int flags = VertexFlags.convertToFlags(tess.hasTexture(), tess.hasColor(), hasNormals, tess.hasBrightness());
        final VertexFormat format = DefaultVertexFormat.ALL_FORMATS[flags];
        final int vertexSize = format.getVertexSize();

        final int requiredBytes = Math.multiplyExact(vertexCount, vertexSize);
        ensureRepackCapacity(requiredBytes);

        final int[] rawBuffer = tess.getRawBuffer();
        final int rawBufferIndex = tess.getRawBufferIndex();
        if (faceNormals) normalHandler.writeFaceNormals(rawBuffer, vertexCount);
        final int packedBytes = packRawVertices(packIntView, rawBuffer, rawBufferIndex, flags);
        final long writePtr;
        writePtr = packedBytes >= 0
            ? packAddress + packedBytes
            : format.writeToBuffer0(packAddress, rawBuffer, rawBufferIndex);
        packBuffer.position(0);
        packBuffer.limit((int) (writePtr - packAddress));

        final boolean singleQuadFastPath = isSingleQuadFastPath(
            tess.getDrawMode(), vertexCount, flags, rawBuffer, rawBufferIndex);
        final int idRuns = TessellatorEntityIds.runsFor(tess, vertexCount);
        final GLContextState swappedCtx = idRuns >= 1 ? GLStateManager.ctx() : null;
        final long restoreIds = swappedCtx == null ? 0L : exchangeEntityIds(swappedCtx, TessellatorEntityIds.firstRunIds());
        try {
            if (!tryExtended(packBuffer, flags, format, vertexSize, tess.getDrawMode(), vertexCount,
                    singleQuadFastPath, idRuns)) {
                uploadAndDraw(
                    packBuffer,
                    flags,
                    format,
                    vertexSize,
                    tess.getDrawMode(),
                    vertexCount,
                    singleQuadFastPath);
            }
        } finally {
            if (swappedCtx != null) exchangeEntityIds(swappedCtx, restoreIds);
        }
        if (perfDebugEnabled) {
            PerfSampler.count(PerfSampler.Source.STREAM_TESSELLATOR);
        }

        // Shrink rawBuffer if oversized
        if (tess.getRawBufferSize() > 0x20000 && tess.getRawBufferIndex() < (tess.getRawBufferSize() << 3)) {
            tess.setRawBufferSize(0x10000);
            tess.setRawBuffer(new int[tess.getRawBufferSize()]);
        }

        final int result = tess.getRawBufferIndex() * 4;
        tess.angelica$reset();
        TessellatorEntityIds.onReset(tess);
        if (perfDebugEnabled) {
            PerfSampler.end(PerfSampler.Stage.STREAM_DRAW, perfStart);
        }
        return result;
    }

    /**
     * Materialises the attributes the caller never supplied, so every vertex in the packed buffer
     * carries the full streaming layout.
     *
     * <p>Batched entity and TESR draws read {@link ITessellatorData#getRawBuffer()} directly and
     * merge vertices into shared buffers, so a missing colour, lightmap, normal or texture
     * coordinate has to be filled from the current GL state before the buffer is queued rather
     * than at draw time.</p>
     */
    public static void fillMissingAttributes(ITessellatorData tess) {
        final int vertexCount = tess.getVertexCount();
        final int[] rawBuffer = tess.getRawBuffer();
        if (rawBuffer == null || rawBuffer.length < vertexCount * ModelQuadUtil.VERTEX_SIZE) {
            throw new IllegalStateException("Packed vertex buffer does not hold " + vertexCount
                + " vertices in the shared " + ModelQuadUtil.VERTEX_SIZE + "-int layout");
        }

        final int defaultColor = tess.hasColor() ? 0 : packDefaultColor(GLSMCurrentAttribs.getColor());

        final int defaultBrightness = tess.hasBrightness() ? 0 : GLSMConfig.packedLastBrightness();

        final ImmediateExtendedAttribHandler normalHandler = GLSMHooks.immediateExtendedHandler;
        final boolean faceNormals = !tess.hasNormals() && normalHandler != null
            && ImmediateExtendedAttribHandler.extPrimVerts(tess.getDrawMode(), vertexCount) == 4 && normalHandler.wantsFaceNormals();
        final boolean fillNormal = !tess.hasNormals() && !faceNormals;
        GLStateManager.requireExitVertexDefaults(fillNormal, !tess.hasTexture(), !tess.hasColor(), !tess.hasBrightness());

        int defaultNormal = 0;
        if (fillNormal) {
            final Vector3f n = ShaderManager.getCurrentNormal();
            final int nx = packNormalComponent(n.x) & 0xFF;
            final int ny = packNormalComponent(n.y) & 0xFF;
            defaultNormal = nx | (ny << 8) | (packNormalComponent(n.z) << 16);
        }

        final int defaultTexU, defaultTexV;
        if (tess.hasTexture()) {
            defaultTexU = 0;
            defaultTexV = 0;
        } else {
            final Vector4f tc = ShaderManager.getCurrentTexCoord();
            defaultTexU = Float.floatToRawIntBits(tc.x);
            defaultTexV = Float.floatToRawIntBits(tc.y);
        }

        // {slot index, default} for each attribute the caller did not supply.
        final int[][] fills = new int[5][];
        int fillCount = 0;
        if (!tess.hasTexture()) {
            fills[fillCount++] = new int[] {ModelQuadUtil.TEX_X_INDEX, defaultTexU};
            fills[fillCount++] = new int[] {ModelQuadUtil.TEX_Y_INDEX, defaultTexV};
        }
        if (!tess.hasColor()) fills[fillCount++] = new int[] {ModelQuadUtil.COLOR_INDEX, defaultColor};
        if (fillNormal) fills[fillCount++] = new int[] {ModelQuadUtil.NORMAL_INDEX, defaultNormal};
        if (!tess.hasBrightness()) fills[fillCount++] = new int[] {ModelQuadUtil.LIGHT_INDEX, defaultBrightness};
        for (int i = 0; i < vertexCount; i++) {
            final int base = i * ModelQuadUtil.VERTEX_SIZE;
            for (int f = 0; f < fillCount; f++) {
                rawBuffer[base | fills[f][0]] = fills[f][1];
            }
        }
        if (faceNormals) {
            normalHandler.writeFaceNormals(rawBuffer, vertexCount);
        }
    }

    // ABGR word for the current colour attribute, one clamped byte per channel.
    private static int packDefaultColor(Color4 c) {
        return (channelByte(c.getAlpha()) << 24) | (channelByte(c.getBlue()) << 16)
            | (channelByte(c.getGreen()) << 8) | channelByte(c.getRed());
    }

    private static int channelByte(float channel) {
        return (int) (Color4.clamp01(channel) * 255);
    }

    private static int packNormalComponent(float value) {
        final float clamped = Math.max(-1.0f, Math.min(1.0f, value));
        return (int) (clamped * 127);
    }

    /** Streams a {@link DirectTessellator} batch; the entry point live immediate-mode emulation draws through. */
    public static void drawDirect(DirectTessellator dt) {
        final boolean perfDebugEnabled = PerfSampler.isEnabled();
        final long perfStart = perfDebugEnabled ? PerfSampler.begin(PerfSampler.Stage.STREAM_DRAW_DIRECT) : 0L;
        final VertexFormat format = dt.getVertexFormat();
        final int vertexCount = format == null ? 0 : dt.getVertexCount();
        if (vertexCount > 0) {
            final int drawMode = dt.getDrawMode();
            final int vertexSize = format.getVertexSize();
            final ByteBuffer buffer = dt.getWriteBuffer();
            final int flags = format.getVertexFlags();

            if (!tryExtended(buffer, flags, format, vertexSize, drawMode, vertexCount, false, 0)) {
                uploadAndDraw(buffer, flags, format, vertexSize, drawMode, vertexCount, false);
            }
            if (perfDebugEnabled) {
                PerfSampler.count(PerfSampler.Source.DIRECT_EXTERNAL);
            }
        }
        if (perfDebugEnabled) {
            PerfSampler.end(PerfSampler.Stage.STREAM_DRAW_DIRECT, perfStart);
        }
    }

    /**
     * Draws vertex data that an external batch system has already packed.
     *
     * @param packedData  positioned at 0, with its limit set to the total byte count
     * @param drawMode    GL draw mode (GL_QUADS, GL_TRIANGLES, etc.)
     * @param flags       vertex format flags (from VertexFlags)
     * @param vertexCount how many vertices the buffer holds
     */
    public static void drawPacked(ByteBuffer packedData, int drawMode, int flags, int vertexCount) {
        final VertexFormat format = DefaultVertexFormat.ALL_FORMATS[flags];
        if (tryExtended(packedData, flags, format, format.getVertexSize(), drawMode, vertexCount, false, 0)) return;
        uploadAndDraw(packedData, flags, format, format.getVertexSize(), drawMode, vertexCount, false);
    }

    private static String debugSnapshot = "Stream: not initialized";
    private static long debugSnapshotNanos;
    private static final long DEBUG_UPDATE_INTERVAL_NS = 500_000_000L; // 500ms

    public static String getDebugInfo() {
        if (!booted) return "Stream: not initialized";

        final long now = System.nanoTime();
        if (now - debugSnapshotNanos < DEBUG_UPDATE_INTERVAL_NS) return debugSnapshot;
        debugSnapshotNanos = now;

        final int liveFallbacks = countFallbackBuffers();
        final int fallbackBytes = fallbackCapacityBytes();
        debugSnapshot = ringBuffer != null
            ? String.format("Stream: Persistent %s (%s free) + %d orphan (%s)",
                humanBytes(ringBuffer.getCapacity()), humanBytes(ringBuffer.getRemaining()),
                liveFallbacks, humanBytes(fallbackBytes))
            : String.format("Stream: Orphan (%d bufs, %s)", liveFallbacks, humanBytes(fallbackBytes));
        return debugSnapshot;
    }

    private static int countFallbackBuffers() {
        int live = 0;
        for (OrphanStreamingBuffer fallback : fallbackBuffers) {
            if (fallback != null) live++;
        }
        return live;
    }

    private static int fallbackCapacityBytes() {
        int total = 0;
        for (OrphanStreamingBuffer fallback : fallbackBuffers) {
            if (fallback != null) total += fallback.getCapacity();
        }
        return total;
    }

    private static String humanBytes(int bytes) {
        final String formatted;
        if (bytes >= 1024 * 1024) {
            formatted = String.format("%5.1fMB", bytes / (1024.0 * 1024.0));
        } else if (bytes >= 1024) {
            formatted = String.format("%5.1fKB", bytes / 1024.0);
        } else {
            formatted = String.format("%5dB", bytes);
        }
        return formatted;
    }

    public static void endFrame() {
        if (ringBuffer != null) ringBuffer.endFrame();
    }

    // Uploads one packed batch and draws it: the ring first, the format's
    // orphan buffer when the ring is absent or cannot take the batch.

    private static void uploadAndDraw(
        ByteBuffer packed,
        int flags,
        VertexFormat format,
        int vertexSize,
        int drawMode,
        int vertexCount,
        boolean singleQuadFastPath
    ) {
        final boolean perfDebugEnabled = PerfSampler.isEnabled();
        final long perfStart = perfDebugEnabled ? PerfSampler.begin(PerfSampler.Stage.STREAM_UPLOAD_AND_DRAW) : 0L;
        if (LineQuads.isLineMode(drawMode) && drawLinesAsQuads(packed, format, drawMode, vertexCount)) {
            if (perfDebugEnabled) {
                PerfSampler.end(PerfSampler.Stage.STREAM_UPLOAD_AND_DRAW, perfStart);
            }
            return;
        }
        final boolean perfSampled = perfStart != 0L;
        final StreamingVaos streamVaos = GLStateManager.getStreamingVaos();
        final boolean lineQuads = LineQuads.isQuadFormat(format);
        final int[] persistentVAOs = lineQuads ? streamVaos.lineQuadPersistentVAOs : streamVaos.persistentVAOs;
        final int[] orphanVAOs = lineQuads ? streamVaos.lineQuadOrphanVAOs : streamVaos.orphanVAOs;
        ensureVAO(persistentVAOs, orphanVAOs, flags, format);

        int firstVertex = -1;
        if (ringBuffer != null) {
            final long uploadStart = perfSampled ? PerfSampler.now() : 0L;
            final int alignment = drawMode == GL11.GL_QUADS ? 4 : lineQuads ? LineQuads.VERTICES_PER_SEGMENT : 1;
            firstVertex = ringBuffer.upload(packed, vertexSize, alignment);
            if (perfSampled) {
                PerfSampler.record(PerfSampler.Stage.STREAM_PERSISTENT_UPLOAD, uploadStart, PerfSampler.now());
            }
        }

        // A non-negative first vertex means the ring took the batch; anything
        // else goes through this format's orphan buffer from offset zero.
        final boolean persistentPath = firstVertex >= 0;
        final int vao = persistentPath ? persistentVAOs[flags] : orphanVAOs[flags];
        final int bufferId = persistentPath ? ringBuffer.getBufferId() : fallbackBuffers[flags].getBufferId();
        GLSMVertexInput.glBindVertexArray(vao);
        if (!persistentPath) {
            final long uploadStart = perfSampled ? PerfSampler.now() : 0L;
            fallbackBuffers[flags].upload(packed);
            if (perfSampled) {
                PerfSampler.record(PerfSampler.Stage.STREAM_ORPHAN_UPLOAD, uploadStart, PerfSampler.now());
            }
            firstVertex = 0;
        }

        DrawDiagnostics.logStreamingDraw(
            drawMode,
            flags,
            vertexSize,
            vertexCount,
            Math.multiplyExact(vertexCount, vertexSize),
            firstVertex,
            persistentPath,
            vao,
            bufferId,
            packed);
        GLStateManager.prepareWideLineEmulation(drawMode);
        if (DrawDiagnostics.isEnabled()) {
            final int activeProgram = GLStateManager.getActiveProgram();
            if (activeProgram != 0) {
                DrawDiagnostics.logDrawOnActiveProgram("stream", drawMode, flags, vertexCount, activeProgram);
            }
        }
        final long preDrawStart = perfSampled ? PerfSampler.now() : 0L;
        ShaderManager.getInstance().preDraw(flags);
        if (perfSampled) {
            PerfSampler.record(PerfSampler.Stage.STREAM_SHADER_PREDRAW, preDrawStart, PerfSampler.now());
        }
        final long drawStart = perfSampled ? PerfSampler.now() : 0L;
        drawWithQuadConversion(drawMode, firstVertex, vertexCount, singleQuadFastPath);
        if (perfSampled) {
            PerfSampler.record(PerfSampler.Stage.STREAM_DRAW_CALL, drawStart, PerfSampler.now());
        }
        GLSMVertexInput.glBindVertexArray(0);
        ShaderManager.getInstance().clearClientVertexFlags();
        if (perfDebugEnabled) {
            PerfSampler.end(PerfSampler.Stage.STREAM_UPLOAD_AND_DRAW, perfStart);
        }
    }

    /**
     * Expands a line draw into quads and streams them. The FFP path needs the line-quad vertex key, so the draw
     * runs with {@code lineQuadsActive} set; a host line program takes the direction-only layout instead.
     */
    private static boolean drawLinesAsQuads(ByteBuffer packed, VertexFormat format, int drawMode, int vertexCount) {
        int segments = LineQuads.segmentCount(drawMode, vertexCount);
        if (segments <= 0) return false;
        LineDrawHandler handler = GLSMHooks.lineDrawHandler;
        boolean custom = handler != null && handler.bindLineProgram();
        GLContextState state = null;
        boolean previous = false;
        if (!custom) {
            if (!GLSMDraws.ffpWidensLineQuads()) return false;
            state = GLStateManager.ctx();
            previous = state.lineQuadsActive;
            state.lineQuadsActive = true;
        }
        try {
            drawLineQuads(packed, format, drawMode, vertexCount, segments, !custom);
            return true;
        } finally {
            if (custom) handler.restoreProgram();
            else state.lineQuadsActive = previous;
        }
    }

    private static void drawLineQuads(ByteBuffer packed, VertexFormat format, int drawMode, int vertexCount, int segments, boolean otherEnd) {
        final VertexFormat quadFormat = LineQuads.quadFormat(format);
        final int quadVertexSize = quadFormat.getVertexSize();
        final int quadVertices = Math.multiplyExact(segments, LineQuads.VERTICES_PER_SEGMENT);
        final int quadBytes = Math.multiplyExact(quadVertices, quadVertexSize);
        final long src = memAddress0(packed) + packed.position();
        ensureLineQuadCapacity(quadBytes);
        if (otherEnd) {
            LineQuads.expandWithOtherEnd(src, format, drawMode, vertexCount, lineStripAddress);
        } else {
            LineQuads.expandWithDirection(src, format, drawMode, vertexCount, lineStripAddress);
        }
        lineStripBuffer.position(0);
        lineStripBuffer.limit(quadBytes);
        final boolean culled = LineQuads.disableCulling();
        try {
            uploadAndDraw(lineStripBuffer, quadFormat.getVertexFlags(), quadFormat, quadVertexSize, GL11.GL_TRIANGLES, quadVertices, false);
        } finally {
            LineQuads.restoreCulling(culled);
        }
        // Give back a staging buffer that has grown far past this draw's needs.
        if (lineStripCapacity > 0x20000 && quadBytes < (lineStripCapacity >> 3)) releaseLineQuads();
    }

    private static int growPow2(int floor, int current, int required) {
        int minimum = Math.max(floor, current);
        if (required <= minimum) return minimum;
        // A signed int cannot represent the next power of two above 1 GiB.
        return required > (1 << 30) ? required : Integer.highestOneBit(required - 1) << 1;
    }

    static void releaseLineQuads() {
        if (lineStripBuffer == null) return;
        memFree(lineStripBuffer);
        lineStripBuffer = null;
        lineStripCapacity = 0;
        lineStripAddress = 0L;
    }

    static void ensureLineQuadCapacity(int requiredBytes) {
        if (lineStripBuffer != null && requiredBytes <= lineStripCapacity) return;

        final int newCapacity = growPow2(0x4000, lineStripCapacity, requiredBytes);
        ByteBuffer replacement = memAlloc(newCapacity);
        if (lineStripBuffer != null) memFree(lineStripBuffer);
        lineStripBuffer = replacement;
        lineStripAddress = memAddress0(lineStripBuffer);
        lineStripCapacity = newCapacity;
    }

    /**
     * Rebuilds {@code mc_midTexCoord} and {@code at_tangent} into a combined buffer when the current program reads
     * them, then draws it. Mirrors {@link #uploadAndDraw} with the extended attributes appended to every vertex, so
     * the draw does not have to go through the separate rebuild in {@link FfpExtendedAttribs}.
     *
     * @return whether the call drew, so the caller can skip the plain path
     */
    private static boolean tryExtended(ByteBuffer packed, int flags, VertexFormat format, int vertexSize,
                                       int drawMode, int vertexCount, boolean singleQuadFastPath, int idRuns) {
        final ImmediateExtendedAttribHandler extHandler = GLSMHooks.immediateExtendedHandler;
        if (extHandler == null) return false;
        if (LineQuads.isLineMode(drawMode) || LineQuads.isQuadFormat(format)) return false;

        final int extPrim = ImmediateExtendedAttribHandler.extPrimVerts(drawMode, vertexCount);
        final int texOffset = ImmediateExtendedAttribHandler.texOffset(format);
        final boolean doExt = extHandler.wantsExtended() && extPrim != 0 && format.hasTexture() && texOffset >= 0;
        final boolean doIds = extHandler.wantsEntityIds() && idRuns > 1;
        if (!doExt && !doIds) return false;

        final long srcBase = memAddress0(packed) + packed.position();
        final int extBase = vertexSize;
        final int idBase = vertexSize + ImmediateExtendedAttribHandler.EXT_STRIDE;
        final int combinedStride = idBase + ImmediateExtendedAttribHandler.ENTITY_IDS_STRIDE;
        final int combinedBytes = Math.multiplyExact(vertexCount, combinedStride);
        ensureExtStaging(combinedBytes);
        interleaveBase(srcBase, extStagingAddress, vertexCount, vertexSize, combinedStride, doExt, doIds);
        if (doExt) {
            final int normalOffset = ImmediateExtendedAttribHandler.normalOffset(format);
            extHandler.buildPacked(srcBase, vertexSize, 0, texOffset, normalOffset, vertexCount, extPrim,
                extStagingAddress + extBase, combinedStride);
        }
        if (doIds) {
            TessellatorEntityIds.write(extStagingAddress + idBase, combinedStride, vertexCount, idRuns);
        }
        extStaging.position(0);
        extStaging.limit(combinedBytes);
        uploadAndDrawExtended(extStaging, flags, format, combinedStride, drawMode, vertexCount, singleQuadFastPath);
        releaseExtStagingSlack(combinedBytes);
        return true;
    }

    private static void interleaveBase(long src, long dst, int vertexCount, int vertexSize, int combinedStride,
                                       boolean fillExt, boolean fillIds) {
        for (int vertex = 0; vertex < vertexCount; vertex++) {
            final long vertexDst = dst + (long) vertex * combinedStride;
            memCopy(src + (long) vertex * vertexSize, vertexDst, vertexSize);
        }
        if (!fillExt) writeNeutralExtended(dst, combinedStride, vertexCount, vertexSize);
        if (!fillIds) writeZeroIds(dst, combinedStride, vertexCount, vertexSize + ImmediateExtendedAttribHandler.EXT_STRIDE);
    }

    private static void writeNeutralExtended(long dst, int combinedStride, int vertexCount, int extOffset) {
        for (int vertex = 0; vertex < vertexCount; vertex++) {
            final long extended = dst + (long) vertex * combinedStride + extOffset;
            memPutFloat(extended, 0.5f);
            memPutFloat(extended + 4, 0.5f);
            memPutInt(extended + 8, 0);
        }
    }

    private static void writeZeroIds(long dst, int combinedStride, int vertexCount, int idOffset) {
        for (int vertex = 0; vertex < vertexCount; vertex++) {
            memPutLong(dst + (long) vertex * combinedStride + idOffset, 0L);
        }
    }

    // Installs {@code ids} as the context's recorded entity ids for one draw
    // and hands back what was there before, so the caller can put it back.
    // Installing a different value is what marks the attribute dirty.
    private static long exchangeEntityIds(GLContextState glCtx, long ids) {
        final long replaced = glCtx.entityIds;
        glCtx.entityIds = ids;
        if (replaced != ids) glCtx.dirtyEntityIdsAttrib = true;
        return replaced;
    }

    private static void uploadAndDrawExtended(ByteBuffer combined, int flags, VertexFormat format, int combinedStride,
                                              int drawMode, int vertexCount, boolean singleQuadFastPath) {
        final StreamingVaos vaos = GLStateManager.getStreamingVaos();
        ensureVAO(vaos.persistentVAOs, vaos.orphanVAOs, flags, format);
        ensureExtendedVAOs(vaos, flags, format);

        int firstVertex = -1;
        if (ringBuffer != null) {
            final int alignment = drawMode == GL11.GL_QUADS ? 4 : 1;
            firstVertex = ringBuffer.upload(combined, combinedStride, alignment);
        }

        final boolean ringTookBatch = firstVertex >= 0;
        GLSMVertexInput.glBindVertexArray(ringTookBatch ? vaos.extendedPersistentVAOs[flags] : vaos.extendedOrphanVAOs[flags]);
        if (!ringTookBatch) {
            fallbackBuffers[flags].upload(combined);
            firstVertex = 0;
        }

        GLStateManager.prepareWideLineEmulation(drawMode);
        ShaderManager.getInstance().preDraw(flags);
        drawWithQuadConversion(drawMode, firstVertex, vertexCount, singleQuadFastPath);
        GLSMVertexInput.glBindVertexArray(0);
        ShaderManager.getInstance().clearClientVertexFlags();
    }

    // One VAO slot of the gen/bind/setup/attach-EBO/unbind sequence shared by
    // the plain and extended, persistent and orphan sets. The trailing
    // buffer-0/VAO-0 rebinds are deliberate: caller state must not leak.
    private static void ensureOneVAO(int[] vaos, int flags, int bufferId, VertexFormat format, boolean extended) {
        if (vaos[flags] != 0) return;
        vaos[flags] = GLSMVertexInput.glGenVertexArrays();
        GLSMVertexInput.glBindVertexArray(vaos[flags]);
        GLSMBuffers.glBindBuffer(GL15.GL_ARRAY_BUFFER, bufferId);
        if (extended) {
            setupExtendedBufferState(format);
        } else {
            format.setupBufferState(0L);
        }
        QuadConverter.attachSharedEboToCurrentVao();
        GLSMBuffers.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        GLSMVertexInput.glBindVertexArray(0);
    }

    private static void ensureExtendedVAOs(StreamingVaos vaos, int flags, VertexFormat format) {
        ensureOneVAO(vaos.extendedOrphanVAOs, flags, fallbackBuffers[flags].getBufferId(), format, true);
        if (ringBuffer != null) {
            ensureOneVAO(vaos.extendedPersistentVAOs, flags, ringBuffer.getBufferId(), format, true);
        }
    }

    private static void setupExtendedBufferState(VertexFormat format) {
        final int combinedStride = format.getVertexSize() + ImmediateExtendedAttribHandler.EXT_STRIDE
            + ImmediateExtendedAttribHandler.ENTITY_IDS_STRIDE;
        long offset = 0;
        for (final VertexFormatElement element : format.getElements()) {
            element.setupBufferState(offset, combinedStride);
            offset += element.getByteSize();
        }
        ImmediateExtendedAttribHandler.setupExtAttribPointers(offset, combinedStride);
        ImmediateExtendedAttribHandler.setupEntityIdsPointer(offset + ImmediateExtendedAttribHandler.EXT_STRIDE, combinedStride);
    }

    private static void ensureExtStaging(int requiredBytes) {
        if (extStaging != null && requiredBytes <= extStagingCapacity) return;

        final int newCapacity = growPow2(0x4000, extStagingCapacity, requiredBytes);
        ByteBuffer replacement = memAlloc(newCapacity);
        if (extStaging != null) memFree(extStaging);
        extStaging = replacement;
        extStagingAddress = memAddress0(extStaging);
        extStagingCapacity = newCapacity;
    }

    private static void releaseExtStagingSlack(int lastRequiredBytes) {
        if (extStagingCapacity <= 0x20000 || lastRequiredBytes >= (extStagingCapacity >> 3)) return;
        ByteBuffer replacement = memAlloc(0x4000);
        memFree(extStaging);
        extStaging = replacement;
        extStagingCapacity = replacement.capacity();
        extStagingAddress = memAddress0(extStaging);
    }

    private static void drawWithQuadConversion(int drawMode, int firstVertex, int vertexCount, boolean singleQuadFastPath) {
        GLSMDraws.drawCalls++;
        FfpExtendedAttribs.beginInternalDraw();
        try {
            if (drawMode == GL11.GL_QUADS) {
                if (singleQuadFastPath) {
                    EXECUTOR.drawArrays(GL11.GL_TRIANGLE_FAN, firstVertex, 4);
                } else {
                    QuadConverter.drawQuadsAsTriangles(firstVertex, vertexCount);
                }
            } else if (drawMode == GL11.GL_QUAD_STRIP) {
                EXECUTOR.drawArrays(GL11.GL_TRIANGLE_STRIP, firstVertex, vertexCount & ~1);
            } else if (drawMode == GL11.GL_POLYGON) {
                EXECUTOR.drawArrays(GL11.GL_TRIANGLE_FAN, firstVertex, vertexCount);
            } else {
                EXECUTOR.drawArrays(drawMode, firstVertex, vertexCount);
            }
        } finally {
            FfpExtendedAttribs.endInternalDraw();
        }
    }

    /** Grows the pack staging buffer to at least {@code requiredBytes}; external batch systems call this before {@link #drawPacked}. */
    public static void ensureRepackCapacity(int requiredBytes) {
        final int newCapacity = nextRepackCapacity(packCapacity, requiredBytes);
        if (packBuffer != null && newCapacity == packCapacity) return;

        ByteBuffer replacement = memAlloc(newCapacity);
        if (packBuffer != null) memFree(packBuffer);
        packBuffer = replacement;
        packAddress = memAddress0(packBuffer);
        packIntView = packBuffer.order(ByteOrder.nativeOrder()).asIntBuffer();
        packCapacity = newCapacity;
    }

    /**
     * Packs the common legacy raw layouts without invoking one writer for every attribute.
     * Returns {@code -1} when the format contains an attribute that still needs the generic writer.
     */
    static int packRawVertices(IntBuffer destination, int[] rawBuffer, int rawBufferIndex, int flags) {
        if (!supportsRawPacking(flags)) {
            return -1;
        }

        destination.clear();
        if (flags == VertexFlags.COLOR_BIT) {
            for (int index = 0; index < rawBufferIndex; index += RAW_VERTEX_STRIDE_INTS) {
                destination.put(rawBuffer, index, 3);
                destination.put(rawBuffer[index + 5]);
            }
        } else {
            final int copiedInts = flags == (VertexFlags.TEXTURE_BIT | VertexFlags.COLOR_BIT) ? 6
                : flags == VertexFlags.TEXTURE_BIT ? 5 : 3;
            for (int index = 0; index < rawBufferIndex; index += RAW_VERTEX_STRIDE_INTS) {
                destination.put(rawBuffer, index, copiedInts);
            }
        }
        return destination.position() * Integer.BYTES;
    }

    static boolean supportsRawPacking(int flags) {
        return flags == 0
            || flags == VertexFlags.TEXTURE_BIT
            || flags == VertexFlags.COLOR_BIT
            || flags == (VertexFlags.TEXTURE_BIT | VertexFlags.COLOR_BIT);
    }

    /**
     * A single rectangular quad can use a non-indexed fan and avoid the shared quad EBO.
     * Flat-sensitive attributes must be constant so the provoking vertex remains equivalent.
     */
    static boolean isSingleQuadFastPath(int drawMode, int vertexCount, int flags, int[] rawBuffer, int rawBufferIndex) {
        if (drawMode != GL11.GL_QUADS || vertexCount != 4 || rawBufferIndex != RAW_VERTEX_STRIDE_INTS * 4) {
            return false;
        }
        if (!isParallelogram(rawBuffer, 0)) {
            return false;
        }
        if ((flags & VertexFlags.TEXTURE_BIT) != 0 && !isParallelogram(rawBuffer, 3)) {
            return false;
        }
        // Flat-sensitive slots must be constant across the quad.
        for (int[] slot : CONSTANT_SLOTS) {
            if ((flags & slot[0]) != 0 && !hasConstantAttribute(rawBuffer, slot[1])) {
                return false;
            }
        }
        return (flags & VertexFlags.BRIGHTNESS_BIT) == 0 || hasConstantAttribute(rawBuffer, 7);
    }

    // {flag bit, raw slot} pairs isSingleQuadFastPath requires constant.
    private static final int[][] CONSTANT_SLOTS = {
        {VertexFlags.COLOR_BIT, 5},
        {VertexFlags.NORMAL_BIT, 6},
    };

    private static boolean hasConstantAttribute(int[] rawBuffer, int attributeOffset) {
        final int first = rawBuffer[attributeOffset];
        return rawBuffer[RAW_VERTEX_STRIDE_INTS + attributeOffset] == first
            && rawBuffer[RAW_VERTEX_STRIDE_INTS * 2 + attributeOffset] == first
            && rawBuffer[RAW_VERTEX_STRIDE_INTS * 3 + attributeOffset] == first;
    }

    private static boolean isParallelogram(int[] rawBuffer, int attributeOffset) {
        for (int component = 0; component < (attributeOffset == 0 ? 3 : 2); component++) {
            final float first = Float.intBitsToFloat(rawBuffer[attributeOffset + component]);
            final float second = Float.intBitsToFloat(rawBuffer[RAW_VERTEX_STRIDE_INTS + attributeOffset + component]);
            final float third = Float.intBitsToFloat(rawBuffer[RAW_VERTEX_STRIDE_INTS * 2 + attributeOffset + component]);
            final float fourth = Float.intBitsToFloat(rawBuffer[RAW_VERTEX_STRIDE_INTS * 3 + attributeOffset + component]);
            if (first + third != second + fourth) {
                return false;
            }
        }
        return true;
    }

    /** Calculates the next power-of-two repack capacity, including after a full drawer destroy. */
    static int nextRepackCapacity(int currentCapacity, int requiredBytes) {
        if (requiredBytes < 0) throw new IllegalArgumentException("Negative repack size");
        if (currentCapacity == 0 && requiredBytes == 0) return INITIAL_REPACK_CAPACITY;
        return requiredBytes <= currentCapacity
                ? currentCapacity
                : growPow2(INITIAL_REPACK_CAPACITY, currentCapacity, requiredBytes);
    }

    /** Native address of the pack staging buffer; the next {@link #ensureRepackCapacity} call may move it. */
    public static long getRepackAddress() {
        return packAddress;
    }

    /** The pack staging buffer itself. Set its position/limit before handing it to {@link #drawPacked}. */
    public static ByteBuffer getRepackBuffer() {
        return packBuffer;
    }

    private static void ensureVAO(int[] persistentVAOs, int[] orphanVAOs, int flags, VertexFormat format) {
        init();
        if (fallbackBuffers[flags] == null) fallbackBuffers[flags] = new OrphanStreamingBuffer();

        ensureOneVAO(orphanVAOs, flags, fallbackBuffers[flags].getBufferId(), format, false);
        if (ringBuffer != null) {
            ensureOneVAO(persistentVAOs, flags, ringBuffer.getBufferId(), format, false);
        }
    }

    /** Delete live resources, or discard references after the old display context has died. */
    public static void destroy() {
        releaseLineQuads();
        final StreamingVaos vaos = GLStateManager.getStreamingVaos();
        if (GLStateManager.displayContextMigrated()) {
            vaos.reset();
            return;
        }
        final int[][] vaoSets = {
            vaos.persistentVAOs, vaos.orphanVAOs, vaos.extendedPersistentVAOs, vaos.extendedOrphanVAOs,
        };
        for (int i = 0; i < FORMAT_COUNT; i++) {
            for (int[] vaoSet : vaoSets) {
                if (vaoSet[i] != 0) {
                    GLSMVertexInput.glDeleteVertexArrays(vaoSet[i]);
                    vaoSet[i] = 0;
                }
            }
            final OrphanStreamingBuffer fallback = fallbackBuffers[i];
            if (fallback != null) {
                fallback.destroy();
                fallbackBuffers[i] = null;
            }
        }
        if (extStaging != null) {
            memFree(extStaging);
            extStaging = null;
            extStagingAddress = 0;
            extStagingCapacity = 0;
        }
        if (ringBuffer != null) {
            ringBuffer.destroy();
            ringBuffer = null;
        }
        if (packBuffer != null) {
            memFree(packBuffer);
            packBuffer = null;
            packIntView = null;
            packAddress = 0;
            packCapacity = 0;
        }
        booted = false;
    }
}
