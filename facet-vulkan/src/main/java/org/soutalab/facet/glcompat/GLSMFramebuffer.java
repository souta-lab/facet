package org.soutalab.facet.glcompat;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.soutalab.facet.glcompat.GpuCommandDiagnostics;
import org.soutalab.facet.glcompat.stacks.IntegerStateStack;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import org.soutalab.facet.glcompat.DisplayListManager.RecordMode;
import org.soutalab.facet.glcompat.hooks.GpuCommandPhase;
import org.soutalab.facet.glcompat.hooks.GpuCommandType;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

import java.nio.IntBuffer;

import static org.soutalab.facet.glcompat.GLStateManager.beforeUncapturedStateChange;
import static org.soutalab.facet.glcompat.GLStateManager.ctx;
import static org.soutalab.facet.glcompat.GLStateManager.rejectExitCapture;
import static org.soutalab.facet.glcompat.GLStateManager.gpuCheckpoint;
import static org.soutalab.facet.glcompat.GLStateManager.isCachingEnabled;
import static org.soutalab.facet.glcompat.GLStateManager.mod;
import static org.soutalab.facet.glcompat.GLStateManager.recordGpuCommand;
import static org.soutalab.facet.glcompat.GLStateManager.requireContext;
import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;
import static org.soutalab.facet.glcompat.GLStateManager.initConfig;
import static org.soutalab.facet.glcompat.GLStateManager.isGpuDiagnosticCacheTrusted;
import static org.soutalab.facet.glcompat.GLStateManager.remapPixelTypeForGLES;
import static org.soutalab.facet.glcompat.GLStateManager.restorePixelPackBuffer;
import static org.soutalab.facet.glcompat.GLStateManager.suspendPixelPackBuffer;

public final class GLSMFramebuffer {

    private GLSMFramebuffer() {}

    private static long firstClearBlockNanos;
    private static boolean firstClearPending;

    /** Arms first-clear timing for the frame that follows. Called after each presentation. */
    static void armFirstClear() {
        firstClearPending = true;
    }

    /**
     * Whether {@code mode} names a buffer glDrawBuffer/glReadBuffer can
     * select: GL_NONE, the default-framebuffer buffers, an auxiliary
     * buffer, or one of the colour attachments Facet's framebuffer table
     * holds (32 slots). The read seat's set is the draw seat's minus
     * GL_FRONT_AND_BACK only: GL_LEFT/GL_RIGHT are valid read buffers
     * (aliases of GL_FRONT_LEFT/GL_FRONT_RIGHT in the GL spec), while
     * GL_FRONT_AND_BACK names a pair and cannot be read from. Anything
     * else is GL_INVALID_ENUM.
     */
    private static boolean validBufferMode(int mode, boolean read) {
        if (mode == GL11.GL_NONE
                || (mode >= GL30.GL_COLOR_ATTACHMENT0 && mode < GL30.GL_COLOR_ATTACHMENT0 + 32)
                || (mode >= 0x0409 && mode <= 0x040C)) { // GL_AUX0..GL_AUX3
            return true;
        }
        if (mode < 0x0400 || mode > GL11.GL_FRONT_AND_BACK) {
            return false;
        }
        return !read || mode != GL11.GL_FRONT_AND_BACK;
    }

    public static void glDrawBuffer(int mode) {
        rejectExitCapture();
        // Record first, then validate: a GL_COMPILE-only call records
        // silently with no error at compile time, replay re-enters here
        // and records the refusal error there, and
        // GL_COMPILE_AND_EXECUTE errors at once and again on replay.
        // Dropping a refused call before recording (the old shape) made
        // replay silent, where every other recordable refusal in this
        // front errors on replay.
        final RecordMode recordMode = DisplayListManager.getRecordMode();
        if (recordMode != RecordMode.NONE) {
            DisplayListManager.recordDrawBuffer(mode);
            if (recordMode == RecordMode.COMPILE) {
                return;
            }
        }
        // An undefined mode is GL_INVALID_ENUM with state unchanged.
        // Installing it left a value GL_DRAW_BUFFER then answered back
        // and routed the bound framebuffer's draws to a buffer that
        // does not exist.
        if (!validBufferMode(mode, false)) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        if (DepthEcho.replaying()) return;
        if (!isCachingEnabled() || ctx().drawBuffer.getValue() != mode) beforeUncapturedStateChange();
        if (isCachingEnabled()) mod(ctx().drawBuffer).setValue(mode);
        EXECUTOR.drawBuffer(mode);
    }

    public static void glNamedFramebufferDrawBuffer(int framebuffer, int mode) {
        rejectExitCapture();
        if (!validBufferMode(mode, false)) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        if (framebuffer == ctx().drawFramebuffer
                && (framebuffer != 0 || !isCachingEnabled() || ctx().drawBuffer.getValue() != mode)) {
            beforeUncapturedStateChange();
        }
        if (framebuffer == 0 && isCachingEnabled()) mod(ctx().drawBuffer).setValue(mode);
        EXECUTOR.namedFramebufferDrawBuffer(framebuffer, mode);
    }

    public static void glClear(int mask) {
        rejectExitCapture();
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordClear(mask);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if ((mask & GL11.GL_DEPTH_BUFFER_BIT) != 0 && DepthEcho.protectsDepth(getDrawFramebuffer())) {
            mask &= ~GL11.GL_DEPTH_BUFFER_BIT;
            if (mask == 0) return;
        }
        recordGpuCommand(GpuCommandType.CLEAR, GpuCommandPhase.BEGIN, mask, 0);
        if (firstClearPending && GLStateManager.isMainThread() && getDrawFramebuffer() == 0) {
            firstClearPending = false;
            final long start = System.nanoTime();
            EXECUTOR.clear(mask);
            final long end = System.nanoTime();
            if (end > start) {
                firstClearBlockNanos += end - start;
            }
        } else {
            EXECUTOR.clear(mask);
        }
        recordGpuCommand(GpuCommandType.CLEAR, GpuCommandPhase.END, mask, 0);
        gpuCheckpoint(GpuCommandType.CLEAR);
    }

    public static long takeFirstClearBlockNanos() {
        final long value = firstClearBlockNanos;
        firstClearBlockNanos = 0L;
        return value;
    }

    public static void glReadBuffer(int mode) {
        rejectExitCapture();
        // Record first, then validate, as in glDrawBuffer above:
        // GL_COMPILE records silently, replay records the refusal
        // error, GL_COMPILE_AND_EXECUTE errors at once and on replay.
        final RecordMode recordMode = DisplayListManager.getRecordMode();
        if (recordMode != RecordMode.NONE) {
            DisplayListManager.recordReadBuffer(mode);
            if (recordMode == RecordMode.COMPILE) {
                return;
            }
        }
        // Same undefined-mode refusal as glDrawBuffer, with the read
        // seat's narrower set (see validBufferMode).
        if (!validBufferMode(mode, true)) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        EXECUTOR.readBuffer(mode);
    }

    /** GL_MAX_DRAW_BUFFERS as every query route advertises it. */
    private static final int MAX_DRAW_BUFFERS = 8;

    /**
     * The error a glDrawBuffers list is refused with, or GL_NO_ERROR.
     * A count outside [0, GL_MAX_DRAW_BUFFERS] is GL_INVALID_VALUE,
     * checked before any element is read: the display-list record
     * holds only the first eight slots, so replay can only refuse
     * faithfully if the count alone decides, and a raw list longer
     * than the advertised maximum must not be read past it. Every
     * element within the count must name a buffer the draw seat
     * accepts (see validBufferMode: GL_NONE, a default-framebuffer
     * buffer, an auxiliary buffer, or a colour attachment in the
     * 32-slot table; GL_BACK stays accepted, as existing callers and
     * tests use it in the plural form). An element naming no buffer
     * is GL_INVALID_ENUM; the same non-GL_NONE buffer listed twice is
     * GL_INVALID_OPERATION (GL_NONE may repeat, disabling outputs).
     * The whole list is checked before anything is installed, so a
     * refusal moves no cache, executor state, or generation.
     */
    private static int drawBuffersRefusal(int count, IntBuffer bufs) {
        if (count < 0 || count > MAX_DRAW_BUFFERS) {
            return GL11.GL_INVALID_VALUE;
        }
        final int end = bufs.position() + Math.min(count, bufs.remaining());
        for (int i = bufs.position(); i < end; i++) {
            int buffer = bufs.get(i);
            if (!validBufferMode(buffer, false)) {
                return GL11.GL_INVALID_ENUM;
            }
            if (buffer != GL11.GL_NONE) {
                for (int j = bufs.position(); j < i; j++) {
                    if (bufs.get(j) == buffer) {
                        return GL11.GL_INVALID_OPERATION;
                    }
                }
            }
        }
        return GL11.GL_NO_ERROR;
    }

    private static int drawBuffersRefusal(int[] bufs) {
        if (bufs.length > MAX_DRAW_BUFFERS) {
            return GL11.GL_INVALID_VALUE;
        }
        for (int i = 0; i < bufs.length; i++) {
            if (!validBufferMode(bufs[i], false)) {
                return GL11.GL_INVALID_ENUM;
            }
            if (bufs[i] != GL11.GL_NONE) {
                for (int j = 0; j < i; j++) {
                    if (bufs[j] == bufs[i]) {
                        return GL11.GL_INVALID_OPERATION;
                    }
                }
            }
        }
        return GL11.GL_NO_ERROR;
    }

    public static void glDrawBuffers(int buffer) {
        rejectExitCapture();
        // Record first, then validate, as in glDrawBuffer: GL_COMPILE
        // records silently, replay records the refusal error, and
        // GL_COMPILE_AND_EXECUTE errors at once and again on replay.
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordDrawBuffers(1, buffer);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!validBufferMode(buffer, false)) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        beforeUncapturedStateChange();
        if (ctx().drawFramebuffer == 0 && isCachingEnabled()) mod(ctx().drawBuffer).setValue(buffer);
        EXECUTOR.drawBuffers(buffer);
    }

    public static void glDrawBuffers(IntBuffer bufs) {
        glDrawBuffers(bufs.remaining(), bufs);
    }

    /**
     * The counted form the raw and display-list replay routes enter
     * through: {@code count} is the caller's list length, which may
     * exceed the entries {@code bufs} carries when the list is
     * refused on count alone (the record holds eight slots, a raw
     * over-long list is not read). Recording keeps the true count,
     * so GL_COMPILE records silently, replay refuses with
     * GL_INVALID_VALUE, and GL_COMPILE_AND_EXECUTE refuses at once
     * and again on replay, exactly as the element refusals do.
     */
    public static void glDrawBuffers(int count, IntBuffer bufs) {
        rejectExitCapture();
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordDrawBuffers(count, bufs);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        int refusal = drawBuffersRefusal(count, bufs);
        if (refusal != GL11.GL_NO_ERROR) {
            EXECUTOR.recordError(refusal);
            return;
        }
        beforeUncapturedStateChange();
        final int entries = Math.min(count, bufs.remaining());
        if (entries > 0 && ctx().drawFramebuffer == 0 && isCachingEnabled()) {
            mod(ctx().drawBuffer).setValue(bufs.get(bufs.position()));
        }
        IntBuffer view = bufs.duplicate();
        view.limit(view.position() + entries);
        EXECUTOR.drawBuffers(view);
    }

    public static void glDrawBuffers(int[] bufs) {
        rejectExitCapture();
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordDrawBuffers(bufs.length, IntBuffer.wrap(bufs));
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        int refusal = drawBuffersRefusal(bufs);
        if (refusal != GL11.GL_NO_ERROR) {
            EXECUTOR.recordError(refusal);
            return;
        }
        beforeUncapturedStateChange();
        if (bufs.length > 0 && ctx().drawFramebuffer == 0 && isCachingEnabled()) {
            mod(ctx().drawBuffer).setValue(bufs[0]);
        }
        EXECUTOR.drawBuffers(bufs);
    }

    public static void glNamedFramebufferDrawBuffers(int framebuffer, IntBuffer bufs) {
        rejectExitCapture();
        int refusal = drawBuffersRefusal(bufs.remaining(), bufs);
        if (refusal != GL11.GL_NO_ERROR) {
            EXECUTOR.recordError(refusal);
            return;
        }
        if (framebuffer == ctx().drawFramebuffer && bufs.hasRemaining()
                && (framebuffer != 0 || !isCachingEnabled()
                        || ctx().drawBuffer.getValue() != bufs.get(bufs.position()))) {
            beforeUncapturedStateChange();
        }
        if (framebuffer == 0 && bufs.hasRemaining() && isCachingEnabled()) {
            mod(ctx().drawBuffer).setValue(bufs.get(bufs.position()));
        }
        EXECUTOR.namedFramebufferDrawBuffers(framebuffer, bufs);
    }

    public static void glBindFramebuffer(int target, int framebuffer) {
        rejectExitCapture();
        if (target != GL30.GL_FRAMEBUFFER && target != GL30.GL_DRAW_FRAMEBUFFER
                && target != GL30.GL_READ_FRAMEBUFFER) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        if (target == GL30.GL_FRAMEBUFFER) {
            if (ctx().drawFramebuffer == framebuffer && ctx().readFramebuffer == framebuffer) return;
            if (ctx().drawFramebuffer != framebuffer) ctx().drawFramebufferGeneration++;
            ctx().drawFramebuffer = framebuffer;
            ctx().readFramebuffer = framebuffer;
        } else if (target == GL30.GL_DRAW_FRAMEBUFFER) {
            if (ctx().drawFramebuffer == framebuffer) return;
            ctx().drawFramebufferGeneration++;
            ctx().drawFramebuffer = framebuffer;
        } else if (target == GL30.GL_READ_FRAMEBUFFER) {
            if (ctx().readFramebuffer == framebuffer) return;
            ctx().readFramebuffer = framebuffer;
        }
        recordGpuCommand(GpuCommandType.FRAMEBUFFER_BIND, target, framebuffer);
        EXECUTOR.bindFramebuffer(target, framebuffer);
    }

    public static void glDeleteFramebuffers(int framebuffer) {
        rejectExitCapture();
        if (ctx().drawFramebuffer == framebuffer) ctx().drawFramebuffer = 0;
        if (ctx().readFramebuffer == framebuffer) ctx().readFramebuffer = 0;
        // Slots of a deleted framebuffer no longer keep their textures alive.
        final int[] slots = ctx().framebufferTextures.remove(framebuffer);
        if (slots != null) {
            for (int slot = 0; slot < slots.length; slot++) GLSMTextureLifetime.setFramebufferSlot(slots, slot, 0);
        }
        EXECUTOR.deleteFramebuffers(framebuffer);
    }

    public static void glDeleteFramebuffers(IntBuffer framebuffers) {
        for (int i = framebuffers.position(); i < framebuffers.limit(); i++) glDeleteFramebuffers(framebuffers.get(i));
    }

    public static void glDeleteFramebuffers(int[] framebuffers) {
        for (int framebuffer : framebuffers) glDeleteFramebuffers(framebuffer);
    }

    public static int glGenFramebuffers() {
        return EXECUTOR.genFramebuffers();
    }

    public static void glGenFramebuffers(IntBuffer framebuffers) {
        requireContext("glGenFramebuffers");
        for (int i = framebuffers.position(); i < framebuffers.limit(); i++) framebuffers.put(i, EXECUTOR.genFramebuffers());
    }

    public static void glGenFramebuffers(int[] framebuffers) {
        requireContext("glGenFramebuffers");
        for (int i = 0; i < framebuffers.length; i++) framebuffers[i] = EXECUTOR.genFramebuffers();
    }

    public static int glCheckFramebufferStatus(int target) {
        rejectExitCapture();
        return EXECUTOR.checkFramebufferStatus(target);
    }

    public static void glFramebufferParameteri(int target, int pname, int param) {
        rejectExitCapture();
        EXECUTOR.framebufferParameteri(target, pname, param);
    }

    public static void glNamedFramebufferParameteri(int framebuffer, int pname, int param) {
        rejectExitCapture();
        EXECUTOR.namedFramebufferParameteri(framebuffer, pname, param);
    }

    public static int glGetFramebufferParameteri(int target, int pname) {
        rejectExitCapture();
        return EXECUTOR.getFramebufferParameteri(target, pname);
    }

    public static void glGetFramebufferParameteriv(int target, int pname, IntBuffer params) {
        params.put(params.position(), glGetFramebufferParameteri(target, pname));
    }

    public static void glGetFramebufferParameteriv(int target, int pname, int[] params) {
        params[0] = glGetFramebufferParameteri(target, pname);
    }

    public static int glGetNamedFramebufferParameteri(int framebuffer, int pname) {
        rejectExitCapture();
        return EXECUTOR.getNamedFramebufferParameteri(framebuffer, pname);
    }

    public static void glGetNamedFramebufferParameteriv(int framebuffer, int pname, IntBuffer params) {
        params.put(params.position(), glGetNamedFramebufferParameteri(framebuffer, pname));
    }

    public static void glGetNamedFramebufferParameteriv(int framebuffer, int pname, int[] params) {
        params[0] = glGetNamedFramebufferParameteri(framebuffer, pname);
    }

    public static int glGetFramebufferAttachmentParameteri(int target, int attachment, int pname) {
        rejectExitCapture();
        return EXECUTOR.getFramebufferAttachmentParameteri(target, attachment, pname);
    }

    public static int glGetRenderbufferParameteri(int target, int pname) {
        rejectExitCapture();
        return EXECUTOR.getRenderbufferParameteri(target, pname);
    }

    public static void glGetRenderbufferParameteriv(int target, int pname, IntBuffer params) {
        params.put(params.position(), glGetRenderbufferParameteri(target, pname));
    }

    public static void glGetRenderbufferParameteriv(int target, int pname, int[] params) {
        params[0] = glGetRenderbufferParameteri(target, pname);
    }

    public static void glFramebufferTexture2D(int target, int attachment, int textarget, int texture, int level) {
        rejectExitCapture();
        if (!GLSMTextureLifetime.beginAttach(target, attachment, texture)) return;
        EXECUTOR.framebufferTexture2D(target, attachment, textarget, texture, level);
    }

    public static void glFramebufferTexture1D(int target, int attachment, int textarget, int texture, int level) {
        rejectExitCapture();
        if (!GLSMTextureLifetime.beginAttach(target, attachment, texture)) return;
        EXECUTOR.framebufferTexture1D(target, attachment, textarget, texture, level);
    }

    public static void glFramebufferTexture3D(int target, int attachment, int textarget, int texture, int level, int zoffset) {
        rejectExitCapture();
        if (!GLSMTextureLifetime.beginAttach(target, attachment, texture)) return;
        EXECUTOR.framebufferTexture3D(target, attachment, textarget, texture, level, zoffset);
    }

    public static void glFramebufferTextureLayer(int target, int attachment, int texture, int level, int layer) {
        rejectExitCapture();
        if (!GLSMTextureLifetime.beginAttach(target, attachment, texture)) return;
        EXECUTOR.framebufferTextureLayer(target, attachment, texture, level, layer);
    }

    public static void glNamedFramebufferTexture(int framebuffer, int attachment, int texture, int level) {
        rejectExitCapture();
        if (!GLSMTextureLifetime.beginAttach(ctx(), framebuffer, attachment, texture)) return;
        EXECUTOR.namedFramebufferTexture(framebuffer, attachment, texture, level);
    }

    public static void glNamedFramebufferTextureLayer(int framebuffer, int attachment, int texture, int level, int layer) {
        final int previous = swapDrawFramebuffer(framebuffer);
        glFramebufferTextureLayer(GL30.GL_DRAW_FRAMEBUFFER, attachment, texture, level, layer);
        swapDrawFramebuffer(previous);
    }

    public static void glFramebufferTextureFace(int target, int attachment, int texture, int level, int face) {
        glFramebufferTexture2D(target, attachment, face, texture, level);
    }

    public static void glNamedFramebufferTextureEXT(int framebuffer, int attachment, int texture, int level) {
        final int previous = swapDrawFramebuffer(framebuffer);
        glFramebufferTexture(GL30.GL_DRAW_FRAMEBUFFER, attachment, texture, level);
        swapDrawFramebuffer(previous);
    }

    public static void glNamedFramebufferTexture1DEXT(int framebuffer, int attachment, int textarget, int texture, int level) {
        final int previous = swapDrawFramebuffer(framebuffer);
        glFramebufferTexture1D(GL30.GL_DRAW_FRAMEBUFFER, attachment, textarget, texture, level);
        swapDrawFramebuffer(previous);
    }

    public static void glNamedFramebufferTexture2DEXT(int framebuffer, int attachment, int textarget, int texture, int level) {
        final int previous = swapDrawFramebuffer(framebuffer);
        glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, attachment, textarget, texture, level);
        swapDrawFramebuffer(previous);
    }

    public static void glNamedFramebufferTexture3DEXT(int framebuffer, int attachment, int textarget, int texture, int level, int zoffset) {
        final int previous = swapDrawFramebuffer(framebuffer);
        glFramebufferTexture3D(GL30.GL_DRAW_FRAMEBUFFER, attachment, textarget, texture, level, zoffset);
        swapDrawFramebuffer(previous);
    }

    public static void glNamedFramebufferTextureFaceEXT(int framebuffer, int attachment, int texture, int level, int face) {
        glNamedFramebufferTexture2DEXT(framebuffer, attachment, face, texture, level);
    }

    private static int swapDrawFramebuffer(int framebuffer) {
        final GLContextState glCtx = ctx();
        final int previous = glCtx.drawFramebuffer;
        glCtx.drawFramebuffer = framebuffer;
        EXECUTOR.bindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, framebuffer);
        return previous;
    }

    public static void attachTextureForReading(int attachment, int texture) {
        if (GLSMTextureLifetime.isDeferredDelete(texture)) return;
        final GLContextState glCtx = ctx();
        GLSMTextureLifetime.trackFramebufferAttachment(glCtx, glCtx.readFramebuffer, attachment, texture);
        EXECUTOR.framebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, attachment, GL11.GL_TEXTURE_2D, texture, 0);
    }

    public static boolean glIsFramebuffer(int framebuffer) { rejectExitCapture(); return EXECUTOR.isFramebuffer(framebuffer); }

    public static boolean glIsRenderbuffer(int renderbuffer) { rejectExitCapture(); return EXECUTOR.isRenderbuffer(renderbuffer); }

    public static void glBindRenderbuffer(int target, int renderbuffer) {
        rejectExitCapture();
        org.soutalab.facet.vulkan.GlsmClientArrayState.current().bindRenderbuffer(renderbuffer);
        EXECUTOR.bindRenderbuffer(target, renderbuffer);
    }

    public static void glDeleteRenderbuffers(int renderbuffer) {
        rejectExitCapture();
        if (org.soutalab.facet.vulkan.GlsmClientArrayState.current().boundRenderbuffer() == renderbuffer) {
            org.soutalab.facet.vulkan.GlsmClientArrayState.current().bindRenderbuffer(0);
        }
        EXECUTOR.deleteRenderbuffers(renderbuffer);
    }

    public static void glRenderbufferStorage(int target, int internalformat, int width, int height) { rejectExitCapture(); EXECUTOR.renderbufferStorage(target, internalformat, width, height); }

    public static void glRenderbufferStorageMultisample(int target, int samples, int internalformat, int width, int height) { rejectExitCapture(); EXECUTOR.renderbufferStorageMultisample(target, samples, internalformat, width, height); }

    public static void glNamedRenderbufferStorage(int renderbuffer, int internalformat, int width, int height) {
        rejectExitCapture();
        EXECUTOR.namedRenderbufferStorage(renderbuffer, internalformat, width, height);
    }

    public static void glNamedFramebufferRenderbuffer(int framebuffer, int attachment, int renderbuffertarget, int renderbuffer) {
        final int previous = swapDrawFramebuffer(framebuffer);
        glFramebufferRenderbuffer(GL30.GL_DRAW_FRAMEBUFFER, attachment, renderbuffertarget, renderbuffer);
        swapDrawFramebuffer(previous);
    }

    public static int glGenRenderbuffers() { return EXECUTOR.genRenderbuffers(); }

    public static void glGenRenderbuffers(IntBuffer renderbuffers) {
        requireContext("glGenRenderbuffers");
        for (int i = renderbuffers.position(); i < renderbuffers.limit(); i++) renderbuffers.put(i, EXECUTOR.genRenderbuffers());
    }

    public static void glGenRenderbuffers(int[] renderbuffers) {
        requireContext("glGenRenderbuffers");
        for (int i = 0; i < renderbuffers.length; i++) renderbuffers[i] = EXECUTOR.genRenderbuffers();
    }

    public static void glFramebufferRenderbuffer(int target, int attachment, int renderbuffertarget, int renderbuffer) {
        rejectExitCapture();
        if (DepthEcho.replaying()) return;
        // A renderbuffer replaces the texture in the slot, so the slot no longer keeps a texture alive.
        GLSMTextureLifetime.beginAttach(target, attachment, 0);
        EXECUTOR.framebufferRenderbuffer(target, attachment, renderbuffertarget, renderbuffer);
    }

    public static boolean framebufferCompletenessIsMeaningful() { return EXECUTOR.framebufferCompletenessIsMeaningful(); }

    public static void glReadPixels(int x, int y, int width, int height, int format, int type, ByteBuffer pixels) {
        rejectExitCapture();
            type = remapPixelTypeForGLES(format, type);
            suspendPixelPackBuffer();
            EXECUTOR.readPixels(x, y, width, height, format, type, pixels);
            restorePixelPackBuffer();
        }

    public static void glReadPixels(int x, int y, int width, int height, int format, int type, FloatBuffer pixels) {
        rejectExitCapture();
            type = remapPixelTypeForGLES(format, type);
            suspendPixelPackBuffer();
            EXECUTOR.readPixels(x, y, width, height, format, type, pixels);
            restorePixelPackBuffer();
        }

    public static void glReadPixels(int x, int y, int width, int height, int format, int type, IntBuffer pixels) {
        rejectExitCapture();
            type = remapPixelTypeForGLES(format, type);
            suspendPixelPackBuffer();
            EXECUTOR.readPixels(x, y, width, height, format, type, pixels);
            restorePixelPackBuffer();
        }

    public static void glReadPixels(int x, int y, int width, int height, int format, int type, long pixelBufferOffset) {
        rejectExitCapture();
            type = remapPixelTypeForGLES(format, type);
            EXECUTOR.readPixels(x, y, width, height, format, type, pixelBufferOffset);
        }

    public static void glFramebufferTexture(int target, int attachment, int texture, int level) {
        rejectExitCapture();
        if (!GLSMTextureLifetime.beginAttach(target, attachment, texture)) return;
        EXECUTOR.framebufferTexture(target, attachment, texture, level);
    }

    public static void glBlitFramebuffer(int srcX0, int srcY0, int srcX1, int srcY1, int dstX0, int dstY0, int dstX1, int dstY1, int mask, int filter) {
        rejectExitCapture();
        if ((mask & GL11.GL_DEPTH_BUFFER_BIT) != 0 && DepthEcho.protectsDepth(getDrawFramebuffer())) {
            mask &= ~GL11.GL_DEPTH_BUFFER_BIT;
            if (mask == 0) return;
        }
            final boolean cacheTrusted = isGpuDiagnosticCacheTrusted();
            final int diagnosticReadFramebuffer = GpuCommandDiagnostics.trustedValue(cacheTrusted, ctx().readFramebuffer);
            final int diagnosticDrawFramebuffer = GpuCommandDiagnostics.trustedValue(cacheTrusted, ctx().drawFramebuffer);
            recordGpuCommand(
                GpuCommandType.BLIT_FRAMEBUFFER,
                GpuCommandPhase.BEGIN,
                diagnosticReadFramebuffer,
                diagnosticDrawFramebuffer
            );
            EXECUTOR.blitFramebuffer(srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, mask, filter);
            recordGpuCommand(
                GpuCommandType.BLIT_FRAMEBUFFER,
                GpuCommandPhase.END,
                diagnosticReadFramebuffer,
                diagnosticDrawFramebuffer
            );
            gpuCheckpoint(GpuCommandType.BLIT_FRAMEBUFFER);
        }

    public static boolean isFramebufferEnabled() {
            return initConfig != null && initConfig.isFramebufferSupported() && initConfig.isFboEnabled();
        }

    public static int getDrawFramebufferGeneration() {
            return ctx().drawFramebufferGeneration;
        }

    public static IntegerStateStack getDrawBuffer() {
            return ctx().drawBuffer;
        }

    public static int getDrawFramebuffer() {
            return ctx().drawFramebuffer;
        }

    public static int getReadFramebuffer() {
            return ctx().readFramebuffer;
        }
}
