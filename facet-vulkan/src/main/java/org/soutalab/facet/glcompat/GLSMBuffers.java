package org.soutalab.facet.glcompat;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */

import java.nio.Buffer;
import org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities;
import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.ShortBuffer;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GL44;

import org.soutalab.facet.glcompat.ffp.FfpExtendedAttribs;
import org.soutalab.facet.vulkan.GlsmBufferState;
import org.soutalab.facet.vulkan.NativeGeometryBuffer;
import org.soutalab.facet.vulkan.PixelUnpackState;

import static org.soutalab.facet.glcompat.GLStateManager.copyOf;
import static org.soutalab.facet.glcompat.GLStateManager.ctx;
import static org.soutalab.facet.glcompat.GLStateManager.invalidateDeletedBuffer;
import static org.soutalab.facet.glcompat.GLStateManager.rejectExitCapture;
import static org.soutalab.facet.glcompat.GLStateManager.shouldBypassCache;
import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;

public final class GLSMBuffers {
    private GLSMBuffers() {}

    // ---- cleanroom helpers (q-1336): typed-family plumbing, own expression ----

    /** Runs {@code upload} against a native copy, freeing it on every path. */
    private static void withNativeCopy(ByteBuffer copy, java.util.function.Consumer<ByteBuffer> upload) {
        try {
            upload.accept(copy);
        } finally {
            MemoryUtilities.memFree(copy);
        }
    }

    /**
     * Allocates a native staging buffer, lets {@code fetch} fill it, then drains
     * it through {@code drain}. The staging buffer is rewound before draining:
     * the readback position contract is the executor's, not this layer's, so the
     * array form must read from the first written byte whatever position the
     * executor left behind (an executor that advances the position otherwise
     * leaves an empty view and every array readback underflows).
     */
    private static void readbackInto(int bytes, java.util.function.Consumer<ByteBuffer> fetch,
                                     java.util.function.Consumer<ByteBuffer> drain) {
        final ByteBuffer staging = MemoryUtilities.memAlloc(bytes);
        try {
            fetch.accept(staging);
            staging.rewind();
            drain.accept(staging);
        } finally {
            MemoryUtilities.memFree(staging);
        }
    }

    private static void fillNames(IntBuffer names, java.util.function.IntSupplier next) {
        for (int i = names.position(); i < names.limit(); i++) names.put(i, next.getAsInt());
    }

    private static void fillNames(int[] names, java.util.function.IntSupplier next) {
        for (int i = 0; i < names.length; i++) names[i] = next.getAsInt();
    }

    private static void forEachName(int[] names, java.util.function.IntConsumer action) {
        for (int name : names) action.accept(name);
    }

    // ---- cleanroom helpers (q-1347): substantive-core plumbing, own expression ----

    /** Bound-buffer action; primitive buffer name so no boxed key reaches fastutil seats. */
    private interface BoundBufferAction {
        void accept(GLContextState glCtx, int buffer);
    }

    /** Runs {@code action} with the buffer bound to {@code target}, when one is bound. */
    private static void withBoundBuffer(int target, BoundBufferAction action) {
        final GLContextState glCtx = ctx();
        final int buffer = bufferForTarget(glCtx, target);
        if (buffer != 0) action.accept(glCtx, buffer);
    }

    /** Tells the FFP layer derived data for {@code buffer} went stale, when it tracks any. */
    private static void notifyBufferRespecified(GLContextState glCtx, int buffer) {
        if (!FfpExtendedAttribs.isEmpty()) FfpExtendedAttribs.onBufferRespecified(glCtx, buffer);
    }

    /** Map entry preamble: reject, then the write-map bookkeeping for the access form. */
    private static void prepareBufferMap(int target, int access, boolean range) {
        rejectExitCapture();
        if (range) onBufferMapRange(target, access);
        else onBufferMap(target, access);
    }

    /** {@return the effective GL binding name}: a delete-pending buffer binds nothing. */
    private static int liveBuffer(int buffer) {
        return buffer != 0 && EXECUTOR.isBufferDeletePending(buffer) ? 0 : buffer;
    }

    /**
     * Indexed bind: track the slot first, then issue the executor bind. A
     * negative index is past every indexed binding point's range (the GL
     * index is unsigned), so it records {@code GL_INVALID_VALUE} and returns
     * before the exit capture, the tracked slot, the generic target bind or
     * the executor's indexed ledger can move; unguarded, the generic bind
     * still landed and the executor stored the buffer under the negative
     * index with {@code GL_NO_ERROR}. Only the negative index is refused:
     * the upper bound differs by target and indices past the tracked slots
     * are defined-but-untracked here, so no valid index is over-refused. An
     * indexed buffer bind has no display-list command here (a valid call
     * executes at once, compile included), so the refusal likewise errors
     * at once in every record mode.
     */
    private static void bindIndexedBuffer(int target, int index, int buffer, Runnable executorBind) {
        if (index < 0) {
            EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
            return;
        }
        rejectExitCapture();
        buffer = liveBuffer(buffer);
        trackIndexedBufferBinding(ctx(), target, index, buffer);
        // GL binds the generic target together with the indexed point: the scalar
        // *_BUFFER_BINDING queries read it from the shared buffer owner.
        if (target == GL31.GL_UNIFORM_BUFFER || target == GL43.GL_SHADER_STORAGE_BUFFER) {
            GlsmBufferState.current().bind(target, buffer);
        }
        executorBind.run();
    }

    // ---- cleanroom helpers (q-1353): bind / delete plumbing ----

    /**
     * Delete bookkeeping for one nonzero buffer name: FFP derived-data
     * notification, then cache invalidation. The executor delete stays at
     * each entry point -- per-name, single raw-buffer, and per-element
     * forms differ there.
     */
    private static void trackBufferDeleted(int buffer) {
        FfpExtendedAttribs.onDeleteBuffer(ctx(), buffer);
        invalidateDeletedBuffer(buffer);
        GlsmBufferState.current().unbindName(buffer);
        if (NativeGeometryBuffer.boundId() == buffer) NativeGeometryBuffer.unbind();
        if (PixelUnpackState.current().pixelUnpackBuffer() == buffer) {
            PixelUnpackState.current().pixelUnpackBuffer(0);
        }
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.forgetPixelPackBuffer(buffer);
    }

    /**
     * Records {@code buffer} as bound to {@code target} in the cached state,
     * the setter twin of {@link #bufferForTarget}. The element-array slot
     * lives in the VAO manager, so that case is a call, not a field store.
     * Untracked targets record nothing; the executor bind still runs.
     */
    private static void setBoundBufferForTarget(int target, int buffer) {
        buffer = liveBuffer(buffer);
        switch (target) {
            case GL15.GL_ARRAY_BUFFER -> ctx().boundVBO = buffer;
            case GL15.GL_ELEMENT_ARRAY_BUFFER -> ctx().vaos.onBindEBO(buffer);
            case GL21.GL_PIXEL_UNPACK_BUFFER -> ctx().boundPixelUnpackBuffer = buffer;
            case GL21.GL_PIXEL_PACK_BUFFER -> ctx().boundPixelPackBuffer = buffer;
            case GL31.GL_COPY_READ_BUFFER -> ctx().boundCopyReadBuffer = buffer;
            case GL31.GL_COPY_WRITE_BUFFER -> ctx().boundCopyWriteBuffer = buffer;
            default -> { }
        }
        // The raw/capture query owners read these shared records, so every bind
        // route (GLSM, hint, capture) has to land in them together with the context.
        GlsmBufferState.current().bind(target, buffer);
        if (target == GL31.GL_UNIFORM_BUFFER || target == GL43.GL_SHADER_STORAGE_BUFFER) {
            trackIndexedBufferBinding(ctx(), target, 0, buffer);
        }
        if (target == GL15.GL_ARRAY_BUFFER) NativeGeometryBuffer.bindId(buffer);
        if (target == GL21.GL_PIXEL_UNPACK_BUFFER) PixelUnpackState.current().pixelUnpackBuffer(buffer);
        if (target == GL21.GL_PIXEL_PACK_BUFFER) {
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.notePixelPackBuffer(buffer);
        }
    }

    public static void glDeleteBuffers(int buffer) {
        rejectExitCapture();
        if (buffer == 0) return;
        trackBufferDeleted(buffer);
        EXECUTOR.deleteBuffers(buffer);
    }

    public static void glDeleteBuffers(IntBuffer buffers) {
        rejectExitCapture();
        for (int i = buffers.position(); i < buffers.limit(); i++) {
            final int buffer = buffers.get(i);
            if (buffer == 0) continue;
            trackBufferDeleted(buffer);
        }
        EXECUTOR.deleteBuffers(buffers);
    }

    public static void glBindBuffer(int target, int buffer) {
        rejectExitCapture();
        final int effective = liveBuffer(buffer);
        setBoundBufferForTarget(target, effective);
        EXECUTOR.bindBuffer(target, effective);
    }

    public static void glDeleteSync(long sync) {
        rejectExitCapture();
        EXECUTOR.deleteSync(sync);
    }

    public static void nglBufferData(int target, long size, long data, int usage) {
        if (data != 0L) {
            glBufferData(target, MemoryUtilities.memByteBuffer(data, checkedSize(size)), usage);
            return;
        }
        glBufferData(target, size, usage);
    }

    private static int bufferForTarget(GLContextState glCtx, int target) {
        return switch (target) {
            case GL15.GL_ARRAY_BUFFER -> glCtx.boundVBO;
            case GL15.GL_ELEMENT_ARRAY_BUFFER -> glCtx.vaos.boundEBO;
            case GL31.GL_COPY_READ_BUFFER -> glCtx.boundCopyReadBuffer;
            case GL31.GL_COPY_WRITE_BUFFER -> glCtx.boundCopyWriteBuffer;
            case GL21.GL_PIXEL_UNPACK_BUFFER -> glCtx.boundPixelUnpackBuffer;
            case GL21.GL_PIXEL_PACK_BUFFER -> glCtx.boundPixelPackBuffer;
            default -> 0;
        };
    }

    private static void onBufferRespec(int target) {
        rejectExitCapture();
        withBoundBuffer(target, (glCtx, buffer) -> onNamedBufferRespec(buffer));
    }

    private static void onNamedBufferRespec(int buffer) {
        rejectExitCapture();
        // ctx() is read only when FFP tracking exists, as before; the helper
        // re-checks emptiness on the already-read context.
        if (!FfpExtendedAttribs.isEmpty()) notifyBufferRespecified(ctx(), buffer);
    }

    /** A map that can write changes the contents without a respecification call, so derived data goes stale. */
    private static void onBufferMap(int target, int access) {
        if (access != GL15.GL_READ_ONLY) onBufferWriteMap(target);
    }

    private static void onBufferMapRange(int target, int access) {
        if ((access & GL30.GL_MAP_WRITE_BIT) == 0) return;
        final boolean persistent = (access & GL44.GL_MAP_PERSISTENT_BIT) != 0;
        if (!persistent) {
            onBufferWriteMap(target);
            return;
        }
        markPersistentlyMapped(target);
    }

    private static void onBufferWriteMap(int target) {
        withBoundBuffer(target, (glCtx, buffer) -> {
            glCtx.writeMappedBuffers.add(buffer);
            notifyBufferRespecified(glCtx, buffer);
        });
    }

    private static void onBufferUnmap(int target) {
        withBoundBuffer(target, (glCtx, buffer) -> {
            if (glCtx.writeMappedBuffers.remove(buffer)) notifyBufferRespecified(glCtx, buffer);
        });
    }

    /** Immutable storage handed to a persistent map is rewritten without any further buffer call. */
    private static void markPersistentlyMapped(int target) {
        withBoundBuffer(target, FfpExtendedAttribs::markPersistent);
    }

    private static void onBufferStorage(int target, int flags) {
        rejectExitCapture();
        if ((flags & GL44.GL_MAP_PERSISTENT_BIT) != 0) {
            if (!EXECUTOR.isBufferImmutable(bufferForTarget(ctx(), target))) markPersistentlyMapped(target);
            return;
        }
        onBufferRespec(target);
    }

    static int checkedSize(long size) {            if (size < 0 || size > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("Buffer range does not fit a ByteBuffer wrapper: " + size);
            }
            return (int) size;
        }

    public static ByteBuffer glMapBuffer(int target, int access) {
        prepareBufferMap(target, access, false);
        return EXECUTOR.mapBuffer(target, access);
    }

    public static ByteBuffer glMapBuffer(int target, int access, long length, ByteBuffer old_buffer) {
        prepareBufferMap(target, access, false);
        return EXECUTOR.mapBuffer(target, access, length, old_buffer);
    }

    public static ByteBuffer glMapBufferRange(int target, long offset, long length, int access) {
        prepareBufferMap(target, access, true);
        return EXECUTOR.mapBufferRange(target, offset, length, access);
    }

    public static long glMapBufferRangeAddress(int target, long offset, long length, int access) {
        prepareBufferMap(target, access, true);
        return EXECUTOR.mapBufferRangeAddress(target, offset, length, access);
    }

    public static boolean glUnmapBuffer(int target) {
        rejectExitCapture();
        onBufferUnmap(target);
        return EXECUTOR.unmapBuffer(target);
    }

    public static void glBindBufferBase(int target, int index, int buffer) {
        final int effective = liveBuffer(buffer);
        bindIndexedBuffer(target, index, effective, () -> EXECUTOR.bindBufferBase(target, index, effective));
    }

    public static void glBindBufferRange(int target, int index, int buffer, long offset, long size) {
        final int effective = liveBuffer(buffer);
        bindIndexedBuffer(target, index, effective,
            () -> EXECUTOR.bindBufferRange(target, index, effective, offset, size));
    }

    /**
     * Returns the slot array that holds {@code index} for {@code target}, or {@code null} when the target is not an

     * indexed buffer target or the index lies outside the tracked slots.
     */
    private static int[] indexedBufferBindings(GLContextState glCtx, int target, int index) {
        if (index < 0 || index >= GLStateManager.INDEXED_BUFFER_SLOTS) return null;
        return switch (target) {
            case GL31.GL_UNIFORM_BUFFER -> glCtx.uniformBufferBindings;
            case GL43.GL_SHADER_STORAGE_BUFFER -> glCtx.storageBufferBindings;
            default -> null;
        };
    }

    private static void trackIndexedBufferBinding(GLContextState glCtx, int target, int index, int buffer) {
        final int[] bindings = indexedBufferBindings(glCtx, target, index);
        if (bindings == null) return;
        bindings[index] = buffer;
    }

    public static int getIndexedBufferBinding(int target, int index) {
        if (!shouldBypassCache()) {
            final int[] bindings = indexedBufferBindings(ctx(), target, index);
            if (bindings != null) return bindings[index];
        }
        return EXECUTOR.getIndexedBufferBinding(target, index);
    }

    public static void glClearBufferData(int target, int internalformat, int format, int type, ByteBuffer data) {
        onBufferRespec(target);
        EXECUTOR.clearBufferData(target, internalformat, format, type, data);
    }

    public static void glClearBufferSubData(int target, int internalFormat, long offset, long size, int format, int type, ByteBuffer data) {
        onBufferRespec(target);
        EXECUTOR.clearBufferSubData(target, internalFormat, offset, size, format, type, data);
    }

    public static void glCopyBufferSubData(int readTarget, int writeTarget, long readOffset, long writeOffset, long size) {
        onBufferRespec(writeTarget);
        EXECUTOR.copyBufferSubData(readTarget, writeTarget, readOffset, writeOffset, size);
    }

    public static long nglMapBuffer(int target, int access) {
        // The native-address spelling is the same map as glMapBuffer, so it
        // runs the same preamble: a write map records the buffer in
        // writeMappedBuffers and invalidates FFP derived data, which is
        // what lets glUnmapBuffer notify again when the writes land.
        // Skipping it left ngl-mapped writes invisible to both.
        prepareBufferMap(target, access, false);
        final ByteBuffer buf = EXECUTOR.mapBuffer(target, access);
        return buf == null ? 0L : MemoryUtilities.memAddress0(buf);
    }

    // ---- generated-from-spec delegation surface (cleanroom q-1336) ----
    // One-line delegations re-emitted sorted by name from the GL API
    // surface spec; bodies are single calls into facet's own executor
    // or the substantive cores above.
    public static int getBoundCopyReadBuffer() { return ctx().boundCopyReadBuffer; }
    public static int getBoundCopyWriteBuffer() { return ctx().boundCopyWriteBuffer; }
    public static int getBoundVBO() { return ctx().boundVBO; }
    public static void glBufferData(int target, LongBuffer data, int usage) { onBufferRespec(target); glBufferData(target, MemoryUtilities.memByteBuffer(data), usage); }
    public static void glBufferData(int target, double[] data, int usage) { withNativeCopy(GLStateManager.copyOf(data), copy -> glBufferData(target, copy, usage)); }
    public static void glBufferData(int target, float[] data, int usage) { onBufferRespec(target); EXECUTOR.bufferData(target, data, usage); }
    public static void glBufferData(int target, int[] data, int usage) { onBufferRespec(target); EXECUTOR.bufferData(target, data, usage); }
    public static void glBufferData(int target, java.nio.ByteBuffer data, int usage) { onBufferRespec(target); EXECUTOR.bufferData(target, data, usage); }
    public static void glBufferData(int target, java.nio.DoubleBuffer data, int usage) { onBufferRespec(target); EXECUTOR.bufferData(target, data, usage); }
    public static void glBufferData(int target, java.nio.FloatBuffer data, int usage) { onBufferRespec(target); EXECUTOR.bufferData(target, data, usage); }
    public static void glBufferData(int target, java.nio.IntBuffer data, int usage) { onBufferRespec(target); EXECUTOR.bufferData(target, data, usage); }
    public static void glBufferData(int target, java.nio.ShortBuffer data, int usage) { onBufferRespec(target); EXECUTOR.bufferData(target, data, usage); }
    public static void glBufferData(int target, long size, int usage) { onBufferRespec(target); EXECUTOR.bufferData(target, size, usage); }
    public static void glBufferData(int target, long[] data, int usage) { withNativeCopy(GLStateManager.copyOf(data), copy -> glBufferData(target, copy, usage)); }
    public static void glBufferData(int target, short[] data, int usage) { withNativeCopy(GLStateManager.copyOf(data), copy -> glBufferData(target, copy, usage)); }
    public static void glBufferStorage(int target, DoubleBuffer data, int flags) { glBufferStorage(target, MemoryUtilities.memByteBuffer(data), flags); }
    public static void glBufferStorage(int target, FloatBuffer data, int flags) { glBufferStorage(target, MemoryUtilities.memByteBuffer(data), flags); }
    public static void glBufferStorage(int target, IntBuffer data, int flags) { glBufferStorage(target, MemoryUtilities.memByteBuffer(data), flags); }
    public static void glBufferStorage(int target, ShortBuffer data, int flags) { glBufferStorage(target, MemoryUtilities.memByteBuffer(data), flags); }
    public static void glBufferStorage(int target, double[] data, int flags) { withNativeCopy(GLStateManager.copyOf(data), copy -> glBufferStorage(target, copy, flags)); }
    public static void glBufferStorage(int target, float[] data, int flags) { withNativeCopy(GLStateManager.copyOf(data), copy -> glBufferStorage(target, copy, flags)); }
    public static void glBufferStorage(int target, int[] data, int flags) { withNativeCopy(GLStateManager.copyOf(data), copy -> glBufferStorage(target, copy, flags)); }
    public static void glBufferStorage(int target, java.nio.ByteBuffer data, int flags) { onBufferStorage(target, flags); EXECUTOR.bufferStorage(target, data, flags); }
    public static void glBufferStorage(int target, long size, int flags) { onBufferStorage(target, flags); EXECUTOR.bufferStorage(target, size, flags); }
    public static void glBufferStorage(int target, short[] data, int flags) { withNativeCopy(GLStateManager.copyOf(data), copy -> glBufferStorage(target, copy, flags)); }
    public static void glBufferSubData(int target, long offset, LongBuffer data) { glBufferSubData(target, offset, MemoryUtilities.memByteBuffer(data)); }
    public static void glBufferSubData(int target, long offset, double[] data) { withNativeCopy(GLStateManager.copyOf(data), copy -> glBufferSubData(target, offset, copy)); }
    public static void glBufferSubData(int target, long offset, float[] data) { withNativeCopy(GLStateManager.copyOf(data), copy -> glBufferSubData(target, offset, copy)); }
    public static void glBufferSubData(int target, long offset, int[] data) { withNativeCopy(GLStateManager.copyOf(data), copy -> glBufferSubData(target, offset, copy)); }
    public static void glBufferSubData(int target, long offset, java.nio.ByteBuffer data) { onBufferRespec(target); EXECUTOR.bufferSubData(target, offset, data); }
    public static void glBufferSubData(int target, long offset, java.nio.DoubleBuffer data) { onBufferRespec(target); EXECUTOR.bufferSubData(target, offset, data); }
    public static void glBufferSubData(int target, long offset, java.nio.FloatBuffer data) { onBufferRespec(target); EXECUTOR.bufferSubData(target, offset, data); }
    public static void glBufferSubData(int target, long offset, java.nio.IntBuffer data) { onBufferRespec(target); EXECUTOR.bufferSubData(target, offset, data); }
    public static void glBufferSubData(int target, long offset, java.nio.ShortBuffer data) { onBufferRespec(target); EXECUTOR.bufferSubData(target, offset, data); }
    public static void glBufferSubData(int target, long offset, long[] data) { withNativeCopy(GLStateManager.copyOf(data), copy -> glBufferSubData(target, offset, copy)); }
    public static void glBufferSubData(int target, long offset, short[] data) { withNativeCopy(GLStateManager.copyOf(data), copy -> glBufferSubData(target, offset, copy)); }
    public static int glClientWaitSync(long sync, int flags, long timeout) { rejectExitCapture(); return EXECUTOR.clientWaitSync(sync, flags, timeout); }
    public static int glCreateBuffers() { return EXECUTOR.createBuffers(); }
    public static void glCreateBuffers(IntBuffer buffers) { fillNames(buffers, EXECUTOR::createBuffers); }
    public static void glCreateBuffers(int[] buffers) { fillNames(buffers, EXECUTOR::createBuffers); }
    public static void glDeleteBuffers(int[] buffers) { forEachName(buffers, GLSMBuffers::glDeleteBuffers); }
    public static long glFenceSync(int condition, int flags) { rejectExitCapture(); return EXECUTOR.fenceSync(condition, flags); }
    public static void glFlushMappedBufferRange(int target, long offset, long length) { rejectExitCapture(); EXECUTOR.flushMappedBufferRange(target, offset, length); }
    public static void glFlushMappedNamedBufferRange(int buffer, long offset, long length) { rejectExitCapture(); EXECUTOR.flushMappedNamedBufferRange(buffer, offset, length); }
    public static int glGenBuffers() { return EXECUTOR.genBuffers(); }
    public static void glGenBuffers(IntBuffer buffers) { fillNames(buffers, EXECUTOR::genBuffers); }
    public static void glGenBuffers(int[] buffers) { fillNames(buffers, EXECUTOR::genBuffers); }
    public static int glGetBufferParameter(int target, int pname) { return glGetBufferParameteri(target, pname); }
    public static void glGetBufferParameter(int target, int pname, IntBuffer params) { params.put(params.position(), glGetBufferParameteri(target, pname)); }
    public static int glGetBufferParameteri(int target, int pname) { rejectExitCapture(); return EXECUTOR.getBufferParameteri(target, pname); }
    public static void glGetBufferParameteriv(int target, int pname, IntBuffer params) { params.put(params.position(), glGetBufferParameteri(target, pname)); }
    public static void glGetBufferParameteriv(int target, int pname, int[] params) { params[0] = glGetBufferParameteri(target, pname); }
    public static void glGetBufferSubData(int target, long offset, LongBuffer data) { glGetBufferSubData(target, offset, MemoryUtilities.memByteBuffer(data)); }
    public static void glGetBufferSubData(int target, long offset, double[] data) { readbackInto(data.length << 3, copy -> glGetBufferSubData(target, offset, copy), copy -> copy.asDoubleBuffer().get(data)); }
    public static void glGetBufferSubData(int target, long offset, float[] data) { readbackInto(data.length << 2, copy -> glGetBufferSubData(target, offset, copy), copy -> copy.asFloatBuffer().get(data)); }
    public static void glGetBufferSubData(int target, long offset, int[] data) { readbackInto(data.length << 2, copy -> glGetBufferSubData(target, offset, copy), copy -> copy.asIntBuffer().get(data)); }
    public static void glGetBufferSubData(int target, long offset, java.nio.ByteBuffer data) { rejectExitCapture(); EXECUTOR.getBufferSubData(target, offset, data); }
    public static void glGetBufferSubData(int target, long offset, java.nio.DoubleBuffer data) { rejectExitCapture(); EXECUTOR.getBufferSubData(target, offset, data); }
    public static void glGetBufferSubData(int target, long offset, java.nio.FloatBuffer data) { rejectExitCapture(); EXECUTOR.getBufferSubData(target, offset, data); }
    public static void glGetBufferSubData(int target, long offset, java.nio.IntBuffer data) { rejectExitCapture(); EXECUTOR.getBufferSubData(target, offset, data); }
    public static void glGetBufferSubData(int target, long offset, java.nio.ShortBuffer data) { rejectExitCapture(); EXECUTOR.getBufferSubData(target, offset, data); }
    public static void glGetBufferSubData(int target, long offset, long[] data) { readbackInto(data.length << 3, copy -> glGetBufferSubData(target, offset, copy), copy -> copy.asLongBuffer().get(data)); }
    public static void glGetBufferSubData(int target, long offset, short[] data) { readbackInto(data.length << 1, copy -> glGetBufferSubData(target, offset, copy), copy -> copy.asShortBuffer().get(data)); }
    public static int glGetSynci(long sync, int pname, IntBuffer length) { rejectExitCapture(); return EXECUTOR.getSynci(sync, pname, length); }
    public static boolean glIsBuffer(int buffer) { rejectExitCapture(); return EXECUTOR.isBuffer(buffer); }
    public static ByteBuffer glMapBuffer(int target, int access, ByteBuffer old_buffer) { return glMapBuffer(target, access); }
    public static ByteBuffer glMapBufferRange(int target, long offset, long length, int access, ByteBuffer old_buffer) { return glMapBufferRange(target, offset, length, access); }
    public static void glMemoryBarrier(int barriers) { rejectExitCapture(); EXECUTOR.memoryBarrier(barriers); }
    public static void glNamedBufferData(int buffer, ByteBuffer data, int usage) { onNamedBufferRespec(buffer); EXECUTOR.namedBufferData(buffer, data, usage); }
    public static void glNamedBufferData(int buffer, DoubleBuffer data, int usage) { glNamedBufferData(buffer, MemoryUtilities.memByteBuffer(data), usage); }
    public static void glNamedBufferData(int buffer, FloatBuffer data, int usage) { onNamedBufferRespec(buffer); EXECUTOR.namedBufferData(buffer, data, usage); }
    public static void glNamedBufferData(int buffer, IntBuffer data, int usage) { glNamedBufferData(buffer, MemoryUtilities.memByteBuffer(data), usage); }
    public static void glNamedBufferData(int buffer, LongBuffer data, int usage) { glNamedBufferData(buffer, MemoryUtilities.memByteBuffer(data), usage); }
    public static void glNamedBufferData(int buffer, ShortBuffer data, int usage) { glNamedBufferData(buffer, MemoryUtilities.memByteBuffer(data), usage); }
    public static void glNamedBufferData(int buffer, double[] data, int usage) { withNativeCopy(GLStateManager.copyOf(data), copy -> glNamedBufferData(buffer, copy, usage)); }
    public static void glNamedBufferData(int buffer, float[] data, int usage) { withNativeCopy(GLStateManager.copyOf(data), copy -> glNamedBufferData(buffer, copy, usage)); }
    public static void glNamedBufferData(int buffer, int[] data, int usage) { withNativeCopy(GLStateManager.copyOf(data), copy -> glNamedBufferData(buffer, copy, usage)); }
    public static void glNamedBufferData(int buffer, long size, int usage) { onNamedBufferRespec(buffer); EXECUTOR.namedBufferData(buffer, size, usage); }
    public static void glNamedBufferData(int buffer, long[] data, int usage) { withNativeCopy(GLStateManager.copyOf(data), copy -> glNamedBufferData(buffer, copy, usage)); }
    public static void glNamedBufferData(int buffer, short[] data, int usage) { withNativeCopy(GLStateManager.copyOf(data), copy -> glNamedBufferData(buffer, copy, usage)); }
    public static void glNamedBufferSubData(int buffer, long offset, ByteBuffer data) { onNamedBufferRespec(buffer); EXECUTOR.namedBufferSubData(buffer, offset, data); }
    public static void glNamedBufferSubData(int buffer, long offset, DoubleBuffer data) { glNamedBufferSubData(buffer, offset, MemoryUtilities.memByteBuffer(data)); }
    public static void glNamedBufferSubData(int buffer, long offset, FloatBuffer data) { glNamedBufferSubData(buffer, offset, MemoryUtilities.memByteBuffer(data)); }
    public static void glNamedBufferSubData(int buffer, long offset, IntBuffer data) { glNamedBufferSubData(buffer, offset, MemoryUtilities.memByteBuffer(data)); }
    public static void glNamedBufferSubData(int buffer, long offset, LongBuffer data) { glNamedBufferSubData(buffer, offset, MemoryUtilities.memByteBuffer(data)); }
    public static void glNamedBufferSubData(int buffer, long offset, ShortBuffer data) { glNamedBufferSubData(buffer, offset, MemoryUtilities.memByteBuffer(data)); }
    public static void glNamedBufferSubData(int buffer, long offset, double[] data) { withNativeCopy(GLStateManager.copyOf(data), copy -> glNamedBufferSubData(buffer, offset, copy)); }
    public static void glNamedBufferSubData(int buffer, long offset, float[] data) { withNativeCopy(GLStateManager.copyOf(data), copy -> glNamedBufferSubData(buffer, offset, copy)); }
    public static void glNamedBufferSubData(int buffer, long offset, int[] data) { withNativeCopy(GLStateManager.copyOf(data), copy -> glNamedBufferSubData(buffer, offset, copy)); }
    public static void glNamedBufferSubData(int buffer, long offset, long[] data) { withNativeCopy(GLStateManager.copyOf(data), copy -> glNamedBufferSubData(buffer, offset, copy)); }
    public static void glNamedBufferSubData(int buffer, long offset, short[] data) { withNativeCopy(GLStateManager.copyOf(data), copy -> glNamedBufferSubData(buffer, offset, copy)); }
    public static void glWaitSync(long sync, int flags, long timeout) { rejectExitCapture(); EXECUTOR.waitSync(sync, flags, timeout); }
    public static void nglBufferSubData(int target, long offset, long size, long data) { glBufferSubData(target, offset, MemoryUtilities.memByteBuffer(data, checkedSize(size))); }
    public static void nglGetBufferSubData(int target, long offset, long size, long data) { glGetBufferSubData(target, offset, MemoryUtilities.memByteBuffer(data, checkedSize(size))); }
}
