package org.soutalab.facet.glcompat.ffp;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.soutalab.facet.glcompat.gtnh.client.renderer.cel.api.util.NormI8;
import org.soutalab.facet.glcompat.gtnh.client.renderer.vertex.VertexFormatElement.Usage;
import org.soutalab.facet.glcompat.GLContextState;
import org.soutalab.facet.glcompat.GLSMBuffers;
import org.soutalab.facet.glcompat.GLSMCurrentAttribs;
import org.soutalab.facet.glcompat.GLSMVertexInput;
import org.soutalab.facet.glcompat.GLStateManager;
import org.soutalab.facet.glcompat.hooks.BatchStateGuard;
import org.soutalab.facet.glcompat.hooks.GLSMHooks;
import org.soutalab.facet.glcompat.hooks.ImmediateExtendedAttribHandler;
import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2LongMap;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectSet;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL31;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memAddress0;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memAlloc;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memCalloc;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memFree;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memGetByte;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memGetInt;
import static org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities.memGetShort;
import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;

/**
 * Supplies {@code mc_midTexCoord} and {@code at_tangent} to mod geometry drawn through the
 * {@code glVertexPointer}/{@code glTexCoordPointer} client-array path over a VBO.
 *
 * <p>That path bypasses the Tessellator, so the vertex data reaching the draw carries neither
 * attribute. The rebuild reads the source range out of the mod's own buffer, lets the host handler
 * derive both attributes per primitive, and points attribute locations 12/13 at a cached scratch
 * buffer for the duration of the draw.</p>
 *
 * <p>The cache is keyed on the source buffer identities and layouts. Buffers that get respecified
 * often enough within a short span are treated as streaming, which keeps a per-frame rewritten VBO
 * from paying for a rebuild that is invalid by the next frame.</p>
 */
public final class FfpExtendedAttribs {

    private static final int POSITION_LOC = Usage.POSITION.getAttributeLocation();
    private static final int UV_LOC = Usage.PRIMARY_UV.getAttributeLocation();
    private static final int NORMAL_LOC = Usage.NORMAL.getAttributeLocation();
    private static final int SRC_POS_OFFSET = 0;
    private static final int SRC_TEX_OFFSET = 12;
    private static final int SRC_NORMAL_OFFSET = 20;
    private static final int SRC_STRIDE_FLAT = 20;
    private static final int SRC_STRIDE_SMOOTH = 24;
    private static final int MAX_CACHE = 1024;
    private static final int MAX_EXT_VERTS = 1 << 20;
    private static final int MAX_RESPECS = 8;
    private static final int RESPEC_DECAY_FRAMES = 2;
    private static final int MIN_STREAM_SPAN_FRAMES = 4;
    private static final int STREAM_EXPIRE_FRAMES = 60;

    private static final LinkedHashMap<Key, ExtBuffer> cache = new LinkedHashMap<>(64, 0.75f, true);
    private static final Key lookup = new Key();

    private static final LinkedHashMap<EboKey, Boolean> eboPatternCache = new LinkedHashMap<>(64, 0.75f, true);
    private static final EboKey eboLookup = new EboKey();
    private static final ByteBuffer EBO_PROBE_FIRST_QUAD = ByteBuffer.allocateDirect(6 * Integer.BYTES)
            .order(ByteOrder.nativeOrder());

    private static final Int2ObjectMap<ObjectSet<Key>> keysBySource = new Int2ObjectOpenHashMap<>();
    private static final Int2ObjectMap<ObjectSet<EboKey>> eboKeysBySource = new Int2ObjectOpenHashMap<>();
    // One packed run record per source: (runStartFrame << 32) | respecCount.
    // The count and the run's start frame are always read and written
    // together on the respec path, so they share one probe; the last-respec
    // frame stays its own map because the streaming-expiry read
    // (isStreaming) asks it alone, including for sources with no run.
    private static final Int2LongMap respecRuns = new Int2LongOpenHashMap();
    private static final Int2IntMap respecFrames = new Int2IntOpenHashMap();
    private static final IntSet streamingSources = new IntOpenHashSet();
    private static final IntSet persistentSources = new IntOpenHashSet();
    private static int frame;

    private FfpExtendedAttribs() {}

    /** Advances the frame clock that expires streaming sources and respecification runs. */
    public static void endFrame() {
        frame++;
    }

    /** Whether any rebuilt data or element-buffer verdict is cached, so buffer notifications can skip the work. */
    public static boolean isEmpty() {
        return cache.isEmpty() && eboPatternCache.isEmpty();
    }

    /** Marks an internal draw so the rebuild does not intercept geometry the FFP layer issues on its own behalf. */
    public static void beginInternalDraw() {
        GLStateManager.ctx().internalDrawDepth++;
    }

    public static void endInternalDraw() {
        final GLContextState glCtx = GLStateManager.ctx();
        if (glCtx.internalDrawDepth > 0) glCtx.internalDrawDepth--;
    }

    private static void beginInternalGl() {
        GLStateManager.ctx().internalGlDepth++;
    }

    private static void endInternalGl() {
        final GLContextState glCtx = GLStateManager.ctx();
        if (glCtx.internalGlDepth > 0) glCtx.internalGlDepth--;
    }

    private static boolean isNotConventionalTexturedArray(VAOManager.Attrib a) {
        return a == null || !a.enabled || a.genericPointer || a.vboId == 0 || a.size < 2;
    }

    /**
     * Binds rebuilt attributes for a {@code glDrawArrays} call, returning whether they were bound.
     *
     * <p>Only whole quads and triangles are rebuilt: the handler derives one value set per primitive,
     * so a partial primitive or a mode without a per-primitive normal has no defined result.</p>
     */
    public static boolean maybeBind(GLContextState glCtx, int mode, int first, int count) {
        final ImmediateExtendedAttribHandler handler = GLSMHooks.immediateExtendedHandler;
        if (handler == null || glCtx.internalDrawDepth > 0 || first < 0) return false;
        final int vertsPerPrim = ImmediateExtendedAttribHandler.extPrimVerts(mode, count);
        if (vertsPerPrim == 0 || !handler.wantsExtended()) return false;

        final VAOManager.Attrib pos = glCtx.vaos.attrib(POSITION_LOC);
        final VAOManager.Attrib uv = glCtx.vaos.attrib(UV_LOC);
        if (isNotConventionalTexturedArray(pos) || isNotConventionalTexturedArray(uv)) return false;
        if (isStreaming(pos.vboId) || isStreaming(uv.vboId)) return false;

        VAOManager.Attrib normal = vertsPerPrim == 3 ? glCtx.vaos.attrib(NORMAL_LOC) : null;
        if (normal != null && (normal.genericPointer || !normal.enabled || normal.size < 3 || normal.vboId == 0
            || isStreaming(normal.vboId))) {
            normal = null;
        }

        return bindExt(handler, pos, uv, normal, first, count, vertsPerPrim, mode);
    }

    /**
     * Binds rebuilt attributes for an indexed draw whose element buffer spells quads as six indices,
     * returning whether they were bound.
     *
     * <p>Mod geometry frequently ships quad layouts as indexed triangles, which draws triangles but
     * describes quads. The rebuild keeps the quad grouping by reading the index pattern, so the
     * per-quad values match what the mod authored.</p>
     */
    public static boolean maybeBindIndexed(GLContextState glCtx, int mode, int indexCount, int indexType, long indexOffset) {
        final ImmediateExtendedAttribHandler handler = GLSMHooks.immediateExtendedHandler;
        if (handler == null || glCtx.internalDrawDepth > 0) return false;
        if (mode != GL11.GL_TRIANGLES || indexCount <= 0 || indexCount % 6 != 0) return false;
        if (!handler.wantsExtended()) return false;

        final VAOManager.Attrib pos = glCtx.vaos.attrib(POSITION_LOC);
        final VAOManager.Attrib uv = glCtx.vaos.attrib(UV_LOC);
        if (isNotConventionalTexturedArray(pos) || isNotConventionalTexturedArray(uv)) return false;
        if (isStreaming(pos.vboId) || isStreaming(uv.vboId) || isStreaming(glCtx.vaos.boundEBO)) return false;

        final int indexSize = indexTypeBytes(indexType);
        if (indexSize == 0 || indexOffset % (6L * indexSize) != 0) return false;
        final int first = (int) (indexOffset / indexSize) / 6 * 4;
        final int count = indexCount / 6 * 4;
        if (!isQuadPatternEbo(glCtx.vaos.boundEBO, indexOffset, indexCount, indexType, indexSize, first)) return false;

        return bindExt(handler, pos, uv, null, first, count, 4, GL11.GL_QUADS);
    }

    private static boolean bindExt(ImmediateExtendedAttribHandler handler, VAOManager.Attrib pos, VAOManager.Attrib uv,
                                   VAOManager.Attrib normal, int first, int count, int vertsPerPrim, int mode) {
        final int extVbo = getOrBuild(handler, pos, uv, normal, first, count, vertsPerPrim, mode);
        if (extVbo == 0) return false;

        final int savedVBO = GLSMBuffers.getBoundVBO();
        GLSMBuffers.glBindBuffer(GL15.GL_ARRAY_BUFFER, extVbo);
        ImmediateExtendedAttribHandler.setupExtAttribPointers(0L, ImmediateExtendedAttribHandler.EXT_STRIDE);
        GLSMBuffers.glBindBuffer(GL15.GL_ARRAY_BUFFER, savedVBO);
        return true;
    }

    /** Drops the rebuilt attributes so later draws do not read a buffer the caller may repurpose. */
    public static void unbind() {
        GLSMVertexInput.glDisableVertexAttribArray(ImmediateExtendedAttribHandler.LOC_MID_TEX);
        GLSMVertexInput.glDisableVertexAttribArray(ImmediateExtendedAttribHandler.LOC_TANGENT);
        setNeutralCurrentValues();
    }

    /**
     * Leaves attribute locations 12/13 at values that describe no sprite, so a draw without rebuilt
     * attributes cannot sample a stale mid coordinate. The value writes are bracketed out of the
     * batch flush because they carry no caller state.
     */
    public static void setNeutralCurrentValues() {
        BatchStateGuard.suspend();
        try {
            GLSMCurrentAttribs.glVertexAttrib2f(ImmediateExtendedAttribHandler.LOC_MID_TEX, 0.5f, 0.5f);
            GLSMCurrentAttribs.glVertexAttrib4f(ImmediateExtendedAttribHandler.LOC_TANGENT, 1.0f, 0.0f, 0.0f, 1.0f);
        } finally {
            BatchStateGuard.resume();
        }
    }

    /** Drops everything derived from a deleted buffer. */
    public static void onDeleteBuffer(GLContextState glCtx, int vboId) {
        if (glCtx.internalGlDepth > 0 || vboId == 0) return;
        dropDerivedFrom(vboId);
        glCtx.writeMappedBuffers.remove(vboId);
        respecRuns.remove(vboId);
        respecFrames.remove(vboId);
        streamingSources.remove(vboId);
        persistentSources.remove(vboId);
    }

    /**
     * Invalidates data derived from a buffer whose contents or storage changed.
     *
     * <p>A buffer respecified several times within a few frames is a per-frame rewrite, so it stops
     * being a rebuild candidate: the rebuilt range would be wrong by the next draw anyway. The first
     * respecification of such a run keeps the verdict open until the run is long enough to be sure,
     * which keeps a one-off update of a static buffer on the rebuild path.</p>
     */
    public static void onBufferRespecified(GLContextState glCtx, int vboId) {
        if (glCtx.internalGlDepth > 0 || vboId == 0) return;
        if (streamingSources.contains(vboId)) {
            respecFrames.put(vboId, frame);
            return;
        }
        if (!dropDerivedFrom(vboId)) return;
        // One probe answers both run questions: a run count is only ever
        // stored as 1 (startRespecRun) or one more than a stored count, and
        // the streaming and restart gates below end a run long before its
        // count could wrap to the packed record's absent value 0, so a zero
        // count is exactly "no run in progress". The run's start frame rides
        // in the same packed value, so a continuing run needs no second map
        // probe for its span (the three-map shape measured slower than the
        // two-probe shape it replaced: all-seats audit, seat 64, 0.939x).
        final long packedRun = respecRuns.get(vboId);
        final int priorRespecs = (int) packedRun;
        final boolean sameRun = priorRespecs != 0 && frame - respecFrames.get(vboId) <= RESPEC_DECAY_FRAMES;
        if (!sameRun) {
            startRespecRun(vboId);
            return;
        }
        final int respecs = priorRespecs + 1;
        final int span = frame - (int) (packedRun >>> 32);
        if (respecs >= MAX_RESPECS && span >= MIN_STREAM_SPAN_FRAMES && span <= respecs) {
            markStreaming(vboId);
            return;
        }
        if (span > respecs) {
            startRespecRun(vboId);
            return;
        }
        respecRuns.put(vboId, (packedRun & 0xFFFFFFFF00000000L) | (respecs & 0xFFFFFFFFL));
        respecFrames.put(vboId, frame);
    }

    /** Marks a persistently mapped buffer as streaming: its contents change without a respecification call. */
    public static void markPersistent(GLContextState glCtx, int vboId) {
        if (glCtx.internalGlDepth > 0 || vboId == 0) return;
        markStreaming(vboId);
        persistentSources.add(vboId);
    }

    /** Drops every rebuilt range and source verdict. */
    public static void reset() {
        invalidateAll();
        respecRuns.clear();
        respecFrames.clear();
        streamingSources.clear();
        persistentSources.clear();
    }

    private static void startRespecRun(int vboId) {
        respecRuns.put(vboId, ((long) frame << 32) | 1L);
        respecFrames.put(vboId, frame);
    }

    private static void markStreaming(int vboId) {
        respecRuns.remove(vboId);
        respecFrames.put(vboId, frame);
        if (streamingSources.add(vboId)) dropDerivedFrom(vboId);
    }

    private static boolean isStreaming(int vboId) {
        if (vboId == 0 || !streamingSources.contains(vboId)) return false;
        if (persistentSources.contains(vboId)) return true;
        if (frame - respecFrames.get(vboId) > STREAM_EXPIRE_FRAMES) {
            streamingSources.remove(vboId);
            respecFrames.remove(vboId);
            return false;
        }
        return true;
    }

    private static boolean isQuadPatternEbo(int ebo, long offset, int indexCount, int indexType, int indexSize,
                                            int firstVertex) {
        if (ebo == 0) return false;
        eboLookup.set(ebo, offset, indexCount, indexType);
        final Boolean cached = eboPatternCache.get(eboLookup);
        if (cached != null) return cached;

        // Fast-reject non-quad EBOs by probing only the first quad (at most 24 bytes) before
        // allocating and reading back the full index range (DS-5 / q-0170).
        boolean match = true;
        final int firstQuadBytes = 6 * indexSize;
        for (int i = 0; i < firstQuadBytes; i++) {
            EBO_PROBE_FIRST_QUAD.put(i, (byte) 0);
        }
        EBO_PROBE_FIRST_QUAD.position(0).limit(firstQuadBytes);
        EXECUTOR.getBufferSubData(GL15.GL_ELEMENT_ARRAY_BUFFER, offset, EBO_PROBE_FIRST_QUAD);
        final long probeAddr = memAddress0(EBO_PROBE_FIRST_QUAD);
        if (!matchesQuadAt(probeAddr, firstVertex, indexSize)) {
            match = false;
        } else if (indexCount > 6) {
            final int restIndices = indexCount - 6;
            final ByteBuffer buf = memCalloc(restIndices, indexSize);
            EXECUTOR.getBufferSubData(GL15.GL_ELEMENT_ARRAY_BUFFER, offset + firstQuadBytes, buf);
            final long addr = memAddress0(buf);
            for (int quad = 1, quads = indexCount / 6; quad < quads; quad++) {
                final int base = firstVertex + quad * 4;
                final long p = addr + (long) (quad - 1) * 6 * indexSize;
                if (!matchesQuadAt(p, base, indexSize)) {
                    match = false;
                    break;
                }
            }
            memFree(buf);
        }

        cacheEboPattern(eboLookup.copy(), match);
        return match;
    }

    private static boolean matchesQuadAt(long p, int base, int indexSize) {
        return readIndex(p, 0, indexSize) == base
                && readIndex(p, 1, indexSize) == base + 1
                && readIndex(p, 2, indexSize) == base + 2
                && readIndex(p, 3, indexSize) == base + 2
                && readIndex(p, 4, indexSize) == base + 3
                && readIndex(p, 5, indexSize) == base;
    }

    static void cacheEboPattern(EboKey stored, boolean match) {
        if (eboPatternCache.size() >= MAX_CACHE && !eboPatternCache.containsKey(stored)) {
            evictEldestEboPattern();
        }
        eboPatternCache.put(stored, match);
        ObjectSet<EboKey> ebos = eboKeysBySource.get(stored.ebo);
        if (ebos == null) eboKeysBySource.put(stored.ebo, ebos = new ObjectOpenHashSet<>());
        ebos.add(stored);
    }

    private static void evictEldestEboPattern() {
        var it = eboPatternCache.entrySet().iterator();
        if (!it.hasNext()) return;
        EboKey eldest = it.next().getKey();
        it.remove();
        ObjectSet<EboKey> ebos = eboKeysBySource.get(eldest.ebo);
        if (ebos != null && ebos.remove(eldest) && ebos.isEmpty()) {
            eboKeysBySource.remove(eldest.ebo);
        }
    }

    static int eboPatternCacheSizeForTest() {
        return eboPatternCache.size();
    }

    static Boolean getCachedEboPatternForTest(int ebo, long offset, int count, int type) {
        eboLookup.set(ebo, offset, count, type);
        return eboPatternCache.get(eboLookup);
    }

    static void putEboPatternForTest(int ebo, long offset, int count, int type, boolean match) {
        EboKey key = new EboKey();
        key.set(ebo, offset, count, type);
        cacheEboPattern(key, match);
    }

    private static long readIndex(long base, int index, int indexSize) {
        return switch (indexSize) {
            case 1 -> memGetByte(base + index) & 0xFFL;
            case 2 -> memGetShort(base + (long) index * 2) & 0xFFFFL;
            default -> memGetInt(base + (long) index * 4) & 0xFFFFFFFFL;
        };
    }

    private static int indexTypeBytes(int indexType) {
        return switch (indexType) {
            case GL11.GL_UNSIGNED_BYTE -> 1;
            case GL11.GL_UNSIGNED_SHORT -> 2;
            case GL11.GL_UNSIGNED_INT -> 4;
            default -> 0;
        };
    }

    private static int getOrBuild(ImmediateExtendedAttribHandler handler, VAOManager.Attrib pos, VAOManager.Attrib uv,
                                  VAOManager.Attrib normal, int first, int count, int vertsPerPrim, int mode) {
        if (first + count > MAX_EXT_VERTS) return 0;
        lookup.set(pos, uv, normal, mode, first % vertsPerPrim);
        ExtBuffer buf = cache.get(lookup);
        if (buf == null) {
            buf = new ExtBuffer();
            putExtBuffer(lookup.copy(), buf);
        }

        final long range = (long) first << 32 | (count & 0xFFFFFFFFL);
        if (buf.vbo != 0 && buf.builtRanges.contains(range)) return buf.vbo;
        if (!ensureCapacity(buf, first + count)) return 0;
        buildRange(handler, buf.vbo, pos, uv, normal, first, count, vertsPerPrim);
        buf.builtRanges.add(range);
        return buf.vbo;
    }

    static void putExtBuffer(Key stored, ExtBuffer buf) {
        if (cache.size() >= MAX_CACHE && !cache.containsKey(stored)) {
            evictEldestExtBuffer();
        }
        cache.put(stored, buf);
        indexKey(stored);
    }

    private static void evictEldestExtBuffer() {
        var it = cache.entrySet().iterator();
        if (!it.hasNext()) return;
        Map.Entry<Key, ExtBuffer> eldest = it.next();
        Key key = eldest.getKey();
        ExtBuffer buf = eldest.getValue();
        it.remove();
        unindexKey(key);
        if (buf != null && buf.vbo != 0) {
            beginInternalGl();
            try {
                GLSMBuffers.glDeleteBuffers(buf.vbo);
            } finally {
                endInternalGl();
            }
        }
    }

    static int extCacheSizeForTest() {
        return cache.size();
    }

    static boolean containsExtCacheEntryForTest(int posVbo) {
        Key probe = new Key();
        probe.posVBO = posVbo;
        return cache.get(probe) != null;
    }

    static void putExtCacheEntryForTest(int posVbo) {
        Key key = new Key();
        key.posVBO = posVbo;
        putExtBuffer(key, new ExtBuffer());
    }

    static int respecCountForTest(int vboId) {
        return (int) respecRuns.get(vboId);
    }

    static boolean isStreamingForTest(int vboId) {
        return isStreaming(vboId);
    }

    private static boolean ensureCapacity(ExtBuffer buf, int neededVerts) {
        if (buf.vbo != 0 && buf.capacityVerts >= neededVerts) return true;
        final int extStride = ImmediateExtendedAttribHandler.EXT_STRIDE;
        final int newCapacity = Math.min(MAX_EXT_VERTS, Math.max(neededVerts, buf.capacityVerts * 2));
        beginInternalGl();
        try {
            final int vbo = GLSMBuffers.glGenBuffers();
            if (vbo == 0) return false;
            final int savedVBO = GLSMBuffers.getBoundVBO();
            GLSMBuffers.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
            GLSMBuffers.glBufferData(GL15.GL_ARRAY_BUFFER, (long) newCapacity * extStride, GL15.GL_STATIC_DRAW);
            GLSMBuffers.glBindBuffer(GL15.GL_ARRAY_BUFFER, savedVBO);
            if (buf.vbo != 0) {
                final int savedRead = GLSMBuffers.getBoundCopyReadBuffer();
                final int savedWrite = GLSMBuffers.getBoundCopyWriteBuffer();
                GLSMBuffers.glBindBuffer(GL31.GL_COPY_READ_BUFFER, buf.vbo);
                GLSMBuffers.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, vbo);
                GLSMBuffers.glCopyBufferSubData(GL31.GL_COPY_READ_BUFFER, GL31.GL_COPY_WRITE_BUFFER, 0L, 0L,
                    (long) buf.capacityVerts * extStride);
                GLSMBuffers.glBindBuffer(GL31.GL_COPY_READ_BUFFER, savedRead);
                GLSMBuffers.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, savedWrite);
                GLSMBuffers.glDeleteBuffers(buf.vbo);
            }
            buf.vbo = vbo;
            buf.capacityVerts = newCapacity;
            return true;
        } finally {
            endInternalGl();
        }
    }

    private static void buildRange(ImmediateExtendedAttribHandler handler, int extVbo, VAOManager.Attrib pos,
                                   VAOManager.Attrib uv, VAOManager.Attrib normal, int first, int count, int vertsPerPrim) {
        final int posStride = pos.effectiveStride();
        final int uvStride = uv.effectiveStride();
        final boolean smooth = normal != null;
        final int normalStride = smooth ? normal.effectiveStride() : 0;
        final int srcStride = smooth ? SRC_STRIDE_SMOOTH : SRC_STRIDE_FLAT;
        final int srcNormalOffset = smooth ? SRC_NORMAL_OFFSET : -1;

        final ByteBuffer posBuf = readRange(pos, first, count, posStride);
        final ByteBuffer uvBuf = readRange(uv, first, count, uvStride);
        final ByteBuffer normalBuf = smooth ? readRange(normal, first, count, normalStride) : null;

        final ByteBuffer src = memAlloc(count * srcStride).order(ByteOrder.nativeOrder());
        for (int i = 0; i < count; i++) {
            final int posByte = i * posStride;
            final int uvByte = i * uvStride;
            final int dst = i * srcStride;
            src.putFloat(dst, pos.readComponent(posBuf, posByte, 0));
            src.putFloat(dst + 4, pos.readComponent(posBuf, posByte, 1));
            src.putFloat(dst + 8, pos.size >= 3 ? pos.readComponent(posBuf, posByte, 2) : 0.0f);
            src.putFloat(dst + SRC_TEX_OFFSET, uv.readComponent(uvBuf, uvByte, 0));
            src.putFloat(dst + SRC_TEX_OFFSET + 4, uv.readComponent(uvBuf, uvByte, 1));
            if (smooth) {
                final int normalByte = i * normalStride;
                src.putInt(dst + SRC_NORMAL_OFFSET, NormI8.pack(
                    normal.readComponent(normalBuf, normalByte, 0),
                    normal.readComponent(normalBuf, normalByte, 1),
                    normal.readComponent(normalBuf, normalByte, 2)));
            }
        }

        final int extStride = ImmediateExtendedAttribHandler.EXT_STRIDE;
        final ByteBuffer ext = memCalloc(count, extStride);
        handler.buildPacked(memAddress0(src), srcStride, SRC_POS_OFFSET, SRC_TEX_OFFSET, srcNormalOffset, count,
            vertsPerPrim, memAddress0(ext), extStride);

        beginInternalGl();
        try {
            final int savedVBO = GLSMBuffers.getBoundVBO();
            GLSMBuffers.glBindBuffer(GL15.GL_ARRAY_BUFFER, extVbo);
            ext.position(0).limit(count * extStride);
            GLSMBuffers.glBufferSubData(GL15.GL_ARRAY_BUFFER, (long) first * extStride, ext);
            GLSMBuffers.glBindBuffer(GL15.GL_ARRAY_BUFFER, savedVBO);
        } finally {
            endInternalGl();
        }

        memFree(posBuf);
        memFree(uvBuf);
        if (normalBuf != null) memFree(normalBuf);
        memFree(src);
        memFree(ext);
    }

    private static ByteBuffer readRange(VAOManager.Attrib a, int first, int count, int stride) {
        final int bytes = (count - 1) * stride + a.size * a.typeSizeBytes();
        final ByteBuffer dst = memAlloc(bytes).order(ByteOrder.nativeOrder());
        dst.position(0).limit(bytes);
        final int savedVBO = GLSMBuffers.getBoundVBO();
        GLSMBuffers.glBindBuffer(GL15.GL_ARRAY_BUFFER, a.vboId);
        EXECUTOR.getBufferSubData(GL15.GL_ARRAY_BUFFER, a.offset + (long) first * stride, dst);
        GLSMBuffers.glBindBuffer(GL15.GL_ARRAY_BUFFER, savedVBO);
        dst.position(0).limit(bytes);
        return dst;
    }

    private static boolean dropDerivedFrom(int srcId) {
        final ObjectSet<EboKey> ebos = eboKeysBySource.remove(srcId);
        if (ebos != null) {
            for (EboKey key : ebos) eboPatternCache.remove(key);
        }
        final ObjectSet<Key> keys = keysBySource.get(srcId);
        if (keys == null || keys.isEmpty()) return ebos != null;
        IntArrayList toFree = null;
        for (Key key : keys.toArray(new Key[0])) {
            final ExtBuffer buf = cache.remove(key);
            if (buf != null && buf.vbo != 0) {
                if (toFree == null) toFree = new IntArrayList();
                toFree.add(buf.vbo);
            }
            unindexKey(key);
        }
        freeExtVbos(toFree);
        return true;
    }

    private static void indexKey(Key key) {
        addToBucket(key.posVBO, key);
        if (key.uvVBO != key.posVBO) addToBucket(key.uvVBO, key);
        if (key.normalVBO != key.posVBO && key.normalVBO != key.uvVBO) addToBucket(key.normalVBO, key);
    }

    private static void unindexKey(Key key) {
        removeFromBucket(key.posVBO, key);
        if (key.uvVBO != key.posVBO) removeFromBucket(key.uvVBO, key);
        if (key.normalVBO != key.posVBO && key.normalVBO != key.uvVBO) removeFromBucket(key.normalVBO, key);
    }

    private static void addToBucket(int source, Key key) {
        if (source == 0) return;
        ObjectSet<Key> set = keysBySource.get(source);
        if (set == null) keysBySource.put(source, set = new ObjectOpenHashSet<>());
        set.add(key);
    }

    private static void removeFromBucket(int source, Key key) {
        if (source == 0) return;
        final ObjectSet<Key> set = keysBySource.get(source);
        if (set != null && set.remove(key) && set.isEmpty()) keysBySource.remove(source);
    }

    private static void invalidateAll() {
        eboPatternCache.clear();
        eboKeysBySource.clear();
        invalidateExtBuffers();
    }

    private static void invalidateExtBuffers() {
        if (cache.isEmpty()) return;
        final IntArrayList toFree = new IntArrayList(cache.size());
        for (ExtBuffer buf : cache.values()) {
            if (buf.vbo != 0) toFree.add(buf.vbo);
        }
        cache.clear();
        keysBySource.clear();
        freeExtVbos(toFree);
    }

    private static void freeExtVbos(IntArrayList vbos) {
        if (vbos == null || vbos.isEmpty()) return;
        beginInternalGl();
        try {
            for (int i = 0; i < vbos.size(); i++) {
                GLSMBuffers.glDeleteBuffers(vbos.getInt(i));
            }
        } finally {
            endInternalGl();
        }
    }

    static final class ExtBuffer {
        int vbo;
        int capacityVerts;
        final LongOpenHashSet builtRanges = new LongOpenHashSet();
    }

    static final class EboKey {
        int ebo;
        int count;
        int type;
        long offset;

        void set(int ebo, long offset, int count, int type) {
            this.ebo = ebo;
            this.offset = offset;
            this.count = count;
            this.type = type;
        }

        EboKey copy() {
            final EboKey key = new EboKey();
            key.set(ebo, offset, count, type);
            return key;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof EboKey other)) return false;
            return ebo == other.ebo && count == other.count && type == other.type && offset == other.offset;
        }

        @Override
        public int hashCode() {
            int h = ebo;
            h = h * 31 + count;
            h = h * 31 + type;
            h = h * 31 + Long.hashCode(offset);
            return h;
        }
    }

    static final class Key {
        int posVBO;
        int uvVBO;
        int normalVBO;
        int posStride;
        int uvStride;
        int normalStride;
        int posFmt;
        int uvFmt;
        int normalFmt;
        int mode;
        int phase;
        long posOffset;
        long uvOffset;
        long normalOffset;

        void set(VAOManager.Attrib pos, VAOManager.Attrib uv, VAOManager.Attrib normal, int mode, int phase) {
            posVBO = pos.vboId;
            posOffset = pos.offset;
            posStride = pos.effectiveStride();
            posFmt = fmt(pos);
            uvVBO = uv.vboId;
            uvOffset = uv.offset;
            uvStride = uv.effectiveStride();
            uvFmt = fmt(uv);
            if (normal != null) {
                normalVBO = normal.vboId;
                normalOffset = normal.offset;
                normalStride = normal.effectiveStride();
                normalFmt = fmt(normal);
            } else {
                normalVBO = 0;
                normalOffset = 0;
                normalStride = 0;
                normalFmt = 0;
            }
            this.mode = mode;
            this.phase = phase;
        }

        private static int fmt(VAOManager.Attrib a) {
            return (a.size & 0x7F) | (a.normalized ? 0x80 : 0) | (a.type << 8);
        }

        Key copy() {
            final Key key = new Key();
            key.posVBO = posVBO;
            key.posOffset = posOffset;
            key.posStride = posStride;
            key.posFmt = posFmt;
            key.uvVBO = uvVBO;
            key.uvOffset = uvOffset;
            key.uvStride = uvStride;
            key.uvFmt = uvFmt;
            key.normalVBO = normalVBO;
            key.normalOffset = normalOffset;
            key.normalStride = normalStride;
            key.normalFmt = normalFmt;
            key.mode = mode;
            key.phase = phase;
            return key;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Key other)) return false;
            return posVBO == other.posVBO && uvVBO == other.uvVBO && normalVBO == other.normalVBO
                && posStride == other.posStride && uvStride == other.uvStride && normalStride == other.normalStride
                && posFmt == other.posFmt && uvFmt == other.uvFmt && normalFmt == other.normalFmt
                && mode == other.mode && phase == other.phase
                && posOffset == other.posOffset && uvOffset == other.uvOffset && normalOffset == other.normalOffset;
        }

        @Override
        public int hashCode() {
            int h = posVBO;
            h = h * 31 + uvVBO;
            h = h * 31 + normalVBO;
            h = h * 31 + posStride;
            h = h * 31 + uvStride;
            h = h * 31 + normalStride;
            h = h * 31 + posFmt;
            h = h * 31 + uvFmt;
            h = h * 31 + normalFmt;
            h = h * 31 + mode;
            h = h * 31 + phase;
            h = h * 31 + Long.hashCode(posOffset);
            h = h * 31 + Long.hashCode(uvOffset);
            h = h * 31 + Long.hashCode(normalOffset);
            return h;
        }
    }
}
