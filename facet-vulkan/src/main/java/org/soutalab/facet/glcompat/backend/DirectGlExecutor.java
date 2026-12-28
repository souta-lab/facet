package org.soutalab.facet.glcompat.backend;


import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.ShortBuffer;

import org.soutalab.facet.core.glcompat.DirectGlVulkanSink;
import org.soutalab.facet.core.state.LightStateRegister;
import org.soutalab.facet.glcompat.GLContextState;
import org.soutalab.facet.glcompat.GLStateManager;
import org.soutalab.facet.glcompat.ffp.ShaderManager;
import org.soutalab.facet.glcompat.gtnh.bytebuf.MemoryUtilities;
import org.soutalab.facet.glcompat.streaming.TessellatorStreamingDrawer;
import org.soutalab.facet.glcompat.texture.TextureStaging;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL20;

/**
 * facet's single internal executor for the converted GLSM front: the ONLY way
 * the direct-GL converter reaches the GPU. This is deliberately NOT the
 * supplier's RenderBackend SPI: there is no interface, no ServiceLoader, no
 * second implementation and no per-GL-function abstraction layer for its own
 * sake. State forwards are absorbed by the dispatcher's own tracked state;
 * resource and draw operations bottom out on facet's DirectGlVulkanSink
 * (facet-core, section 2.3 interface 3) at Vulkan granularity.
 *
 * Method signatures originate from the LGPL-3.0 GLSM backend surface
 * (Angelica GLSM, LGPL-3.0); the bodies are facet's own.
 */
public final class DirectGlExecutor {

    /** The one executor instance the converted front calls. */
    public static final DirectGlExecutor EXECUTOR = new DirectGlExecutor();

    /** The state machine and sink translation behind this facade (facet's own). */
    private final DirectGlRuntime runtime = new DirectGlRuntime();

    /**
     * Installs the Vulkan sink the converter submits through (renderer bootstrap seat).
     * On the production executor this connection also completes the Lane 3 initialization
     * wiring (C1, DECODERS ruling as disposed by ruling item 25 section 3.2), idempotently:
     * the FFP shader emulation is enabled, and the immediate-mode direct drawer is installed
     * on the host config. Test executors (own instances) and sink removal wire nothing.
     */
    public void setSink(DirectGlVulkanSink sink) {
        this.runtime.setSink(sink);
        if (this == EXECUTOR && sink != null) {
            if (!ShaderManager.isEnabled()) {
                ShaderManager.enable();
            }
            GLStateManager.installDirectDrawer(TessellatorStreamingDrawer::drawDirect);
        }
    }

    /** The installed sink, or {@code null} before bootstrap. */
    public DirectGlVulkanSink sink() {
        return this.runtime.sink();
    }

    /** Register -> converter sync, called by {@code DirectGlDispatcher.enterLane3}. */
    public void syncFromRegister(LightStateRegister register) {
        this.runtime.stateTracker.syncFromRegister(register);
    }

    /** Converter -> register sync, called by {@code DirectGlDispatcher.exitLane3}. */
    public void syncToRegister(LightStateRegister register) {
        this.runtime.stateTracker.syncToRegister(register);
    }

    /** Draws the converter dropped before the sink (no program / no sink / bad state). */
    public int droppedDraws() {
        return this.runtime.droppedDraws();
    }

    /**
     * The program the runtime store currently names - the one the draw assembler will
     * resolve against. Game-side glUseProgram writes here too (through GLSMPrograms),
     * so this can differ from the program a caller last issued itself; the FFP layer
     * compares against it before assuming its own program is still bound.
     */
    public int currentProgram() {
        return this.runtime.programStore.currentProgram;
    }

    /** Whether the resource store holds a record for the buffer id (glprobe discriminator readout). */
    public boolean hasBufferRecord(int buffer) {
        return this.runtime.resourceStore.hasBufferRecord(buffer);
    }

    /** The buffer shadow's capacity, or -1 for no record / no shadow (glprobe discriminator readout). */
    public int bufferShadowCapacity(int buffer) {
        return this.runtime.resourceStore.bufferShadowCapacity(buffer);
    }

    /** Client-side texture staging buffers cached between uploads (supplier field, kept). */

    /** Persistent-buffer writes are tracked by the sink's own upload path; nothing to do here. */
    public void onPersistentBufferWrite(int glId, long offset, long size) {
    }

    /** Package-private so tests can hold an executor of their own; production uses {@link #EXECUTOR}. */
    DirectGlExecutor() {
    }

    public void init() {
        this.runtime.init();
    }

    public void shutdown() {
        this.runtime.shutdown();
    }

    public boolean isAvailable() {
        return this.runtime.isAvailable();
    }

    public String getName() {
        return this.runtime.getName();
    }

    public boolean hasContext() {
        return this.runtime.hasContext();
    }

    public boolean isCurrent() {
        return this.runtime.isCurrent();
    }

    public int getMinGLSLVersion() {
        return this.runtime.getMinGLSLVersion();
    }

    public void flush() {
        this.runtime.flush();
    }

    public void finish() {
        this.runtime.finish();
    }

    public void enable(int cap) {
        this.runtime.stateTracker.enable(cap);
        // Lane 2 ledger mirror (#1822), the blendColor precedent below: GLSM's
        // GL_STENCIL_TEST BooleanState (the GLSM front, display-list replay and the attrib
        // stack's restore alike) reaches only this seat, and Lane 2's group capture
        // reads the enable from NativeRasterState alone. The raw capability route
        // (DirectGlCaptureEntry) does not pass here and writes the ledger itself.
        if (cap == DirectGlRuntime.GL_STENCIL_TEST) {
            org.soutalab.facet.vulkan.NativeRasterState.current().stencilTestEnabled(true);
        } else if (cap == DirectGlRuntime.GL_COLOR_LOGIC_OP) {
            // The GL_COLOR_LOGIC_OP twin (#1822): GLSM's colorLogicOpState reaches only this
            // seat on the GLSM front, display-list replay and the attrib stack's restore.
            org.soutalab.facet.vulkan.NativeRasterState.current().logicOpEnabled(true);
        }
    }

    public void enablei(int cap, int index) {
        this.runtime.stateTracker.enablei(cap, index);
    }

    public void disable(int cap) {
        this.runtime.stateTracker.disable(cap);
        if (cap == DirectGlRuntime.GL_STENCIL_TEST) { // Lane 2 ledger mirror, see enable (#1822)
            org.soutalab.facet.vulkan.NativeRasterState.current().stencilTestEnabled(false);
        } else if (cap == DirectGlRuntime.GL_COLOR_LOGIC_OP) { // likewise (#1822)
            org.soutalab.facet.vulkan.NativeRasterState.current().logicOpEnabled(false);
        }
    }

    public void disablei(int cap, int index) {
        this.runtime.stateTracker.disablei(cap, index);
    }

    public void blendFuncSeparatei(int buf, int srcRGB, int dstRGB, int srcAlpha, int dstAlpha) {
        this.runtime.stateTracker.blendFuncSeparatei(buf, srcRGB, dstRGB, srcAlpha, dstAlpha);
    }

    public void blendFunc(int sfactor, int dfactor) {
        this.runtime.stateTracker.blendFunc(sfactor, dfactor);
    }

    public void blendFuncSeparate(int srcRGB, int dstRGB, int srcAlpha, int dstAlpha) {
        this.runtime.stateTracker.blendFuncSeparate(srcRGB, dstRGB, srcAlpha, dstAlpha);
    }

    public void blendEquation(int mode) {
        this.runtime.stateTracker.blendEquation(mode);
    }

    public void blendEquationSeparate(int modeRGB, int modeAlpha) {
        this.runtime.stateTracker.blendEquationSeparate(modeRGB, modeAlpha);
    }

    public void blendEquationSeparatei(int buf, int modeRGB, int modeAlpha) {
        this.runtime.stateTracker.blendEquationSeparatei(buf, modeRGB, modeAlpha);
    }

    public void blendColor(float red, float green, float blue, float alpha) {
        // Executor state path for glBlendColor (attrib/GLStateManager restores
        // bypass the GLSM setter): GL clamps the recorded colour to [0, 1] and
        // a NaN component refuses the whole call, so tracker and ledger agree
        // with GL_BLEND_COLOR instead of one seat clamping alone.
        if (Float.isNaN(red) || Float.isNaN(green) || Float.isNaN(blue) || Float.isNaN(alpha)) {
            return;
        }
        float clampedRed = Math.max(0.0f, Math.min(1.0f, red));
        float clampedGreen = Math.max(0.0f, Math.min(1.0f, green));
        float clampedBlue = Math.max(0.0f, Math.min(1.0f, blue));
        float clampedAlpha = Math.max(0.0f, Math.min(1.0f, alpha));
        this.runtime.stateTracker.blendColor(clampedRed, clampedGreen, clampedBlue, clampedAlpha);
        // Lane 2 ledger mirror (#1822), the stencilMask precedent below: attrib-stack
        // restores call the executor directly, bypassing the GLSM setters, and Lane 2's
        // group capture reads the colour from NativeRasterState alone.
        org.soutalab.facet.vulkan.NativeRasterState.current()
                .blendColor(clampedRed, clampedGreen, clampedBlue, clampedAlpha);
    }

    public void depthFunc(int func) {
        this.runtime.stateTracker.depthFunc(func);
    }

    public void depthMask(boolean flag) {
        this.runtime.stateTracker.depthMask(flag);
    }

    public void colorMask(boolean red, boolean green, boolean blue, boolean alpha) {
        this.runtime.stateTracker.colorMask(red, green, blue, alpha);
        mirrorColorMask(red, green, blue, alpha);
    }

    /** Indexed colour mask: buffer 0 lands on the live mask; higher indices are
     * recorded per buffer (q-1224) instead of being dropped or clobbering buffer 0. */
    public void colorMaski(int index, boolean red, boolean green, boolean blue, boolean alpha) {
        this.runtime.stateTracker.colorMaski(index, red, green, blue, alpha);
        if (index == 0) {
            mirrorColorMask(red, green, blue, alpha);
        }
    }

    /**
     * Lane 2 ledger mirror for buffer 0's colour mask (#1822 and display-list replay):
     * attrib-stack restores and display-list replay call the executor directly, bypassing
     * the GLSM setters, and the Lane 2 clear seats (FramebufferClearState) read the mask
     * from NativeRasterState alone. In SINGLE_TABLE mode the table is the write-through
     * owner, so keep it consistent with the raw NativeRasterState.glColorMask route too.
     */
    private static void mirrorColorMask(boolean red, boolean green, boolean blue, boolean alpha) {
        org.soutalab.facet.vulkan.NativeRasterState.current().colorMask(
                (red ? 1 : 0) | (green ? 2 : 0) | (blue ? 4 : 0) | (alpha ? 8 : 0));
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            org.soutalab.facet.vulkan.lane2.RenderStateTable.current()
                    .setColorMask(red, green, blue, alpha);
        }
    }

    public void cullFace(int mode) {
        this.runtime.stateTracker.cullFace(mode);
    }

    public void frontFace(int mode) {
        this.runtime.stateTracker.frontFace(mode);
    }

    public void polygonMode(int face, int mode) {
        this.runtime.stateTracker.polygonMode(face, mode);
        // Lane 2 ledger mirror (#1822), the blendColor precedent above: attrib-stack restores
        // call the executor directly, bypassing the GLSM setters, and Lane 2's group capture
        // reads the mode from NativeRasterState alone.
        org.soutalab.facet.vulkan.NativeRasterState.current().polygonMode(face, mode);
    }

    public void polygonOffset(float factor, float units) {
        this.runtime.stateTracker.polygonOffset(factor, units);
    }

    // The six stencil setters mirror into the Lane 2 ledger (#1822, the q-1167 write-mask
    // precedent widened to the whole state): attrib-stack restores (replayStencil) call the
    // executor directly with the Separate forms, bypassing the GLSM setters, and Lane 2's
    // group capture reads func/op/masks from NativeRasterState alone. The unseparated forms
    // write both faces, GL's own semantics (0x0408 GL_FRONT_AND_BACK).
    public void stencilFunc(int func, int ref, int mask) {
        this.runtime.stateTracker.stencilFunc(func, ref, mask);
        org.soutalab.facet.vulkan.NativeRasterState.current().stencilFunc(0x0408, func, ref, mask);
    }

    public void stencilOp(int sfail, int dpfail, int dppass) {
        this.runtime.stateTracker.stencilOp(sfail, dpfail, dppass);
        org.soutalab.facet.vulkan.NativeRasterState.current().stencilOp(0x0408, sfail, dpfail, dppass);
    }

    public void stencilMask(int mask) {
        this.runtime.stateTracker.stencilMask(mask);
        // The front half is also the clear seats' mask (q-1167).
        org.soutalab.facet.vulkan.NativeRasterState.current().stencilWriteMask(0x0408, mask);
    }

    public void stencilFuncSeparate(int face, int func, int ref, int mask) {
        this.runtime.stateTracker.stencilFuncSeparate(face, func, ref, mask);
        org.soutalab.facet.vulkan.NativeRasterState.current().stencilFunc(face, func, ref, mask);
    }

    public void stencilOpSeparate(int face, int sfail, int dpfail, int dppass) {
        this.runtime.stateTracker.stencilOpSeparate(face, sfail, dpfail, dppass);
        org.soutalab.facet.vulkan.NativeRasterState.current().stencilOp(face, sfail, dpfail, dppass);
    }

    public void stencilMaskSeparate(int face, int mask) {
        this.runtime.stateTracker.stencilMaskSeparate(face, mask);
        // Front (or front-and-back) still governs clears (q-1167); the face form keeps
        // the back mask too, which only the stencil test reads.
        org.soutalab.facet.vulkan.NativeRasterState.current().stencilWriteMask(face, mask);
    }

    public void viewport(int x, int y, int width, int height) {
        this.runtime.stateTracker.viewport(x, y, width, height);
    }

    public void depthRange(double nearVal, double farVal) {
        this.runtime.stateTracker.depthRange(nearVal, farVal);
        // Lane 2 ledger mirror (#1822), the blendColor precedent above: every scalar route - the
        // GLSM setter (raw glDepthRange/glDepthRangef through FacetGllessHint, the GlStateManager
        // face, glDepthRangeIndexed index 0) and the attrib-stack and GLStateManager restores -
        // passes here, and Lane 2's group capture reads the range from NativeRasterState alone.
        // The ledger clamps to [0,1]; the tracker keeps the raw values Lane 3 has always issued.
        org.soutalab.facet.vulkan.NativeRasterState.current().depthRange(nearVal, farVal);
    }

    public void scissor(int x, int y, int width, int height) {
        this.runtime.stateTracker.scissor(x, y, width, height);
    }

    public void clearColor(float red, float green, float blue, float alpha) {
        // Executor state path for glClearColor (attrib/GLStateManager restores
        // bypass the GLSM setter): GL clamps the recorded colour to [0, 1] and
        // a NaN component refuses the whole call. The clamp/refusal lives here
        // and in GLSMBlend, not in the shared latch: glClearBufferfv stores its
        // raw caller value in that latch (float attachments clear unclamped),
        // as the raw depth half already does through clearDepth below.
        if (Float.isNaN(red) || Float.isNaN(green) || Float.isNaN(blue) || Float.isNaN(alpha)) {
            return;
        }
        float clampedRed = Math.max(0.0f, Math.min(1.0f, red));
        float clampedGreen = Math.max(0.0f, Math.min(1.0f, green));
        float clampedBlue = Math.max(0.0f, Math.min(1.0f, blue));
        float clampedAlpha = Math.max(0.0f, Math.min(1.0f, alpha));
        this.runtime.stateTracker.clearColor(clampedRed, clampedGreen, clampedBlue, clampedAlpha);
        // One GL clear-colour state, two ledgers: the Lane 3 tracker above and the
        // Lane 2 latch (FramebufferClearState) the queued/main clears snapshot.
        // Mirror here so every executor caller (GLSM setters, attrib restore)
        // keeps both in step, as glClearStencil already does (q-1162).
        org.soutalab.facet.vulkan.FramebufferClearState.current()
                .clearColor(clampedRed, clampedGreen, clampedBlue, clampedAlpha);
    }

    public void clearDepth(double depth) {
        this.runtime.stateTracker.clearDepth(depth);
        org.soutalab.facet.vulkan.FramebufferClearState.current()
                .clearDepth(Math.max(0.0D, Math.min(1.0D, depth)));
    }

    public void clearStencil(int s) {
        this.runtime.stateTracker.clearStencil(s);
        // Lane 2 latch mirror (#1822), as clearColor above: attrib-stack restores call the
        // executor directly, bypassing the GLSM setter that wrote the latch, so Lane 2's
        // queued clears snapshotted a stale stencil value.
        org.soutalab.facet.vulkan.FramebufferClearState.current().clearStencil(s);
    }

    public void clear(int mask) {
        this.runtime.framebufferController.clear(mask);
    }

    public void clearBufferfv(int buffer, int drawBuffer, FloatBuffer values) {
        this.runtime.framebufferController.clearBufferfv(buffer, drawBuffer, values);
    }

    public void clearBufferiv(int buffer, int drawBuffer, IntBuffer values) {
        this.runtime.framebufferController.clearBufferiv(buffer, drawBuffer, values);
    }

    public void clearBufferfi(int buffer, int drawBuffer, float depth, int stencil) {
        this.runtime.framebufferController.clearBufferfi(buffer, drawBuffer, depth, stencil);
    }

    public void lineWidth(float width) {
        this.runtime.stateTracker.lineWidth(width);
    }

    public void lineStipple(int factor, short pattern) {
        // Record the pair the GLSM seat already validated, so the
        // bypass-cache GL_LINE_STIPPLE_REPEAT/PATTERN queries answer the
        // stipple that was set instead of the blanket 0.
        this.runtime.stateTracker.lineStipple(factor, pattern);
    }

    public void pointSize(float size) {
        this.runtime.stateTracker.pointSize(size);
    }

    public void logicOp(int opcode) {
        this.runtime.stateTracker.logicOp(opcode);
        // Lane 2 ledger mirror (#1822), the blendColor precedent above: every glLogicOp route -
        // the GLSM front (which forwards even on a cache hit), the raw stub, display-list replay
        // and the attrib-stack restore - reaches this seat, and Lane 2's group capture reads the
        // opcode from NativeRasterState alone. Value-guarded in the ledger.
        org.soutalab.facet.vulkan.NativeRasterState.current().logicOp(opcode);
    }

    public void hint(int target, int mode) {
        this.runtime.hint(target, mode);
    }

    public void drawArrays(int mode, int first, int count) {
        this.runtime.drawAssembler.drawArrays(mode, first, count);
    }

    public void drawElements(int mode, int count, int type, long indices) {
        this.runtime.drawAssembler.drawElements(mode, count, type, indices);
    }

    public void multiDrawElementsIndirect(int mode, int type, long indirect, int drawcount, int stride) {
        this.runtime.drawAssembler.multiDrawElementsIndirect(mode, type, indirect, drawcount, stride);
    }

    public void multiDrawArraysIndirect(int mode, long indirect, int drawcount, int stride) {
        this.runtime.drawAssembler.multiDrawArraysIndirect(mode, indirect, drawcount, stride);
    }

    public void copyBufferSubData(int readTarget, int writeTarget, long readOffset, long writeOffset, long size) {
        this.runtime.resourceStore.copyBufferSubData(readTarget, writeTarget, readOffset, writeOffset, size);
    }

    public void drawElementsInstanced(int mode, int count, int type, long indices, int primcount) {
        this.runtime.drawAssembler.drawElementsInstanced(mode, count, type, indices, primcount);
    }

    public void drawElementsBaseVertex(int mode, int count, int type, long indices, int baseVertex) {
        this.runtime.drawAssembler.drawElementsBaseVertex(mode, count, type, indices, baseVertex);
    }

    public void multiDrawElementsBaseVertex(int mode, long pCount, int type, long pIndices, int drawcount, long pBaseVertex) {
        this.runtime.drawAssembler.multiDrawElementsBaseVertex(mode, pCount, type, pIndices, drawcount, pBaseVertex);
    }

    public void multiDrawArrays(int mode, IntBuffer firsts, IntBuffer counts) {
        this.runtime.drawAssembler.multiDrawArrays(mode, firsts, counts);
    }

    public void primitiveRestartIndex(int index) {
        this.runtime.drawAssembler.primitiveRestartIndex(index);
    }

    public void pointParameterf(int pname, float param) {
        this.runtime.pointParameterf(pname, param);
    }

    public void pointParameteri(int pname, int param) {
        this.runtime.pointParameteri(pname, param);
    }

    public void drawBuffer(int mode) {
        this.runtime.framebufferController.drawBuffer(mode);
    }

    public void dispatchCompute(int numGroupsX, int numGroupsY, int numGroupsZ) {
        this.runtime.drawAssembler.dispatchCompute(numGroupsX, numGroupsY, numGroupsZ);
    }

    public void dispatchComputeIndirect(long offset) {
        this.runtime.drawAssembler.dispatchComputeIndirect(offset);
    }

    public int genTextures() {
        return this.runtime.resourceStore.genTextures();
    }

    public void genTextures(IntBuffer textures) {
        this.runtime.resourceStore.genTextures(textures);
    }

    public void deleteTextures(int texture) {
        this.runtime.resourceStore.deleteTextures(texture);
    }

    public void bindTexture(int target, int texture) {
        this.runtime.resourceStore.bindTexture(target, texture);
    }

    public void activeTexture(int texture) {
        this.runtime.resourceStore.activeTexture(texture);
    }

    public void texImage2D(int target, int level, int internalFormat, int width, int height, int border, int format, int type, ByteBuffer pixels) {
        this.runtime.resourceStore.texImage2D(target, level, internalFormat, width, height, border, format, type, pixels);
    }

    public void texImage2D(int target, int level, int internalFormat, int width, int height, int border, int format, int type, DoubleBuffer pixels) {
        this.runtime.resourceStore.texImage2D(target, level, internalFormat, width, height, border, format, type, pixels);
    }

    public void texImage2D(int target, int level, int internalFormat, int width, int height, int border, int format, int type, FloatBuffer pixels) {
        this.runtime.resourceStore.texImage2D(target, level, internalFormat, width, height, border, format, type, pixels);
    }

    public void texImage2D(int target, int level, int internalFormat, int width, int height, int border, int format, int type, IntBuffer pixels) {
        this.runtime.resourceStore.texImage2D(target, level, internalFormat, width, height, border, format, type, pixels);
    }

    public void texImage2D(int target, int level, int internalFormat, int width, int height, int border, int format, int type, long pixelBufferOffset) {
        this.runtime.resourceStore.texImage2D(target, level, internalFormat, width, height, border, format, type, pixelBufferOffset);
    }

    public void texSubImage2D(int target, int level, int xoffset, int yoffset, int width, int height, int format, int type, ByteBuffer pixels) {
        this.runtime.resourceStore.texSubImage2D(target, level, xoffset, yoffset, width, height, format, type, pixels);
    }

    public void texSubImage2D(int target, int level, int xoffset, int yoffset, int width, int height, int format, int type, IntBuffer pixels) {
        this.runtime.resourceStore.texSubImage2D(target, level, xoffset, yoffset, width, height, format, type, pixels);
    }

    public void copyTexSubImage2D(int target, int level, int xoffset, int yoffset, int x, int y, int width, int height) {
        this.runtime.resourceStore.copyTexSubImage2D(target, level, xoffset, yoffset, x, y, width, height);
    }

    public void compressedTexImage2D(int target, int level, int internalFormat, int width, int height, int border, ByteBuffer pixels) {
        this.runtime.resourceStore.compressedTexImage2D(target, level, internalFormat, width, height, border, pixels);
    }

    public void compressedTexImage2D(int target, int level, int internalFormat, int width, int height, int border, int imageSize, long data) {
        this.runtime.resourceStore.compressedTexImage2D(target, level, internalFormat, width, height, border, imageSize, data);
    }

    public int compressedTexLevelSize(int target, int level) {
        return this.runtime.resourceStore.compressedTexLevelSize(target, level);
    }

    public void compressedTexSubImage2D(int target, int level, int xoffset, int yoffset, int width, int height, int format, ByteBuffer pixels) {
        this.runtime.resourceStore.compressedTexSubImage2D(target, level, xoffset, yoffset, width, height, format, pixels);
    }

    public void compressedTexImage3D(int target, int level, int internalFormat, int width, int height, int depth, int border, ByteBuffer pixels) {
        this.runtime.resourceStore.compressedTexImage3D(target, level, internalFormat, width, height, depth, border, pixels);
    }

    public void compressedTexSubImage3D(int target, int level, int xoffset, int yoffset, int zoffset, int width, int height, int depth, int format, ByteBuffer pixels) {
        this.runtime.resourceStore.compressedTexSubImage3D(target, level, xoffset, yoffset, zoffset, width, height, depth, format, pixels);
    }

    public void getCompressedTexImage(int target, int level, ByteBuffer pixels) {
        this.runtime.resourceStore.getCompressedTexImage(target, level, pixels);
    }

    public void texParameteri(int target, int pname, int param) {
        this.runtime.resourceStore.texParameteri(target, pname, param);
    }

    public void texParameterf(int target, int pname, float param) {
        this.runtime.resourceStore.texParameterf(target, pname, param);
    }

    public void texParameteriv(int target, int pname, IntBuffer params) {
        this.runtime.resourceStore.texParameteriv(target, pname, params);
    }

    public void texParameterfv(int target, int pname, FloatBuffer params) {
        this.runtime.resourceStore.texParameterfv(target, pname, params);
    }

    public int getTexParameteri(int target, int pname) {
        return this.runtime.resourceStore.getTexParameteri(target, pname);
    }

    public float getTexParameterf(int target, int pname) {
        return this.runtime.resourceStore.getTexParameterf(target, pname);
    }

    public int getTexLevelParameteri(int target, int level, int pname) {
        return this.runtime.resourceStore.getTexLevelParameteri(target, level, pname);
    }

    public void generateMipmap(int target) {
        this.runtime.resourceStore.generateMipmap(target);
    }

    public void pixelStorei(int pname, int param) {
        this.runtime.stateTracker.pixelStorei(pname, param);
    }

    public int genSamplers() {
        return this.runtime.resourceStore.genSamplers();
    }

    public void deleteSamplers(int sampler) {
        this.runtime.resourceStore.deleteSamplers(sampler);
    }

    public void bindSampler(int unit, int sampler) {
        this.runtime.resourceStore.bindSampler(unit, sampler);
    }

    public void samplerParameteri(int sampler, int pname, int param) {
        this.runtime.resourceStore.samplerParameteri(sampler, pname, param);
    }

    public void samplerParameterf(int sampler, int pname, float param) {
        this.runtime.resourceStore.samplerParameterf(sampler, pname, param);
    }

    public void samplerParameteriv(int sampler, int pname, int[] params) {
        this.runtime.resourceStore.samplerParameteriv(sampler, pname, params);
    }

    public void samplerParameterfv(int sampler, int pname, float[] params) {
        this.runtime.resourceStore.samplerParameterfv(sampler, pname, params);
    }

    public int getSamplerParameteri(int sampler, int pname) {
        return this.runtime.resourceStore.getSamplerParameteri(sampler, pname);
    }

    public float getSamplerParameterf(int sampler, int pname) {
        return this.runtime.resourceStore.getSamplerParameterf(sampler, pname);
    }

    public int[] getSamplerBorderColorI(int sampler) {
        return this.runtime.resourceStore.getSamplerBorderColorI(sampler);
    }

    public float[] getSamplerBorderColor(int sampler) {
        return this.runtime.resourceStore.getSamplerBorderColor(sampler);
    }

    /** The refill-scratch form of {@link #getSamplerBorderColorI(int)}; see the store. */
    public int[] getSamplerBorderColorIScratch(int sampler) {
        return this.runtime.resourceStore.samplerBorderColorIScratch(sampler);
    }

    /** The refill-scratch form of {@link #getSamplerBorderColor(int)}; see the store. */
    public float[] getSamplerBorderColorScratch(int sampler) {
        return this.runtime.resourceStore.samplerBorderColorScratch(sampler);
    }

    public int genFramebuffers() {
        return this.runtime.framebufferController.genFramebuffers();
    }

    public void deleteFramebuffers(int framebuffer) {
        this.runtime.framebufferController.deleteFramebuffers(framebuffer);
    }

    public void bindFramebuffer(int target, int framebuffer) {
        this.runtime.framebufferController.bindFramebuffer(target, framebuffer);
    }

    public void framebufferTexture2D(int target, int attachment, int textarget, int texture, int level) {
        this.runtime.framebufferController.framebufferTexture2D(target, attachment, textarget, texture, level);
    }

    public void framebufferTexture(int target, int attachment, int texture, int level) {
        this.runtime.framebufferController.framebufferTexture(target, attachment, texture, level);
    }

    public int genRenderbuffers() {
        return this.runtime.framebufferController.genRenderbuffers();
    }

    public void deleteRenderbuffers(int renderbuffer) {
        this.runtime.framebufferController.deleteRenderbuffers(renderbuffer);
    }

    public void bindRenderbuffer(int target, int renderbuffer) {
        this.runtime.framebufferController.bindRenderbuffer(target, renderbuffer);
    }

    public void renderbufferStorage(int target, int internalformat, int width, int height) {
        this.runtime.framebufferController.renderbufferStorage(target, internalformat, width, height);
    }

    public void renderbufferStorageMultisample(int target, int samples, int internalformat, int width, int height) {
        this.runtime.framebufferController.renderbufferStorageMultisample(target, samples, internalformat, width, height);
    }

    public void namedRenderbufferStorage(int renderbuffer, int internalformat, int width, int height) {
        this.runtime.framebufferController.namedRenderbufferStorage(renderbuffer, internalformat, width, height);
    }

    public void framebufferRenderbuffer(int target, int attachment, int renderbuffertarget, int renderbuffer) {
        this.runtime.framebufferController.framebufferRenderbuffer(target, attachment, renderbuffertarget, renderbuffer);
    }

    public int checkFramebufferStatus(int target) {
        return this.runtime.framebufferController.checkFramebufferStatus(target);
    }

    public void framebufferParameteri(int target, int pname, int param) {
        this.runtime.framebufferController.framebufferParameteri(target, pname, param);
    }

    public void namedFramebufferParameteri(int framebuffer, int pname, int param) {
        this.runtime.framebufferController.namedFramebufferParameteri(framebuffer, pname, param);
    }

    public int getFramebufferParameteri(int target, int pname) {
        return this.runtime.framebufferController.getFramebufferParameteri(target, pname);
    }

    public int getNamedFramebufferParameteri(int framebuffer, int pname) {
        return this.runtime.framebufferController.getNamedFramebufferParameteri(framebuffer, pname);
    }

    public void blitFramebuffer(int srcX0, int srcY0, int srcX1, int srcY1, int dstX0, int dstY0, int dstX1, int dstY1, int mask, int filter) {
        this.runtime.framebufferController.blitFramebuffer(srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, mask, filter);
    }

    public void drawBuffers(int buffer) {
        this.runtime.framebufferController.drawBuffers(buffer);
    }

    public void drawBuffers(IntBuffer bufs) {
        this.runtime.framebufferController.drawBuffers(bufs);
    }

    public void readBuffer(int mode) {
        this.runtime.framebufferController.readBuffer(mode);
    }

    public void readPixels(int x, int y, int width, int height, int format, int type, ByteBuffer pixels) {
        this.runtime.framebufferController.readPixels(x, y, width, height, format, type, pixels);
    }

    public void readPixels(int x, int y, int width, int height, int format, int type, FloatBuffer pixels) {
        this.runtime.framebufferController.readPixels(x, y, width, height, format, type, pixels);
    }

    public void readPixels(int x, int y, int width, int height, int format, int type, IntBuffer pixels) {
        this.runtime.framebufferController.readPixels(x, y, width, height, format, type, pixels);
    }

    public void getTexImage(int target, int level, int format, int type, ByteBuffer pixels) {
        this.runtime.resourceStore.getTexImage(target, level, format, type, pixels);
    }

    public void getTexImage(int target, int level, int format, int type, IntBuffer pixels) {
        this.runtime.resourceStore.getTexImage(target, level, format, type, pixels);
    }

    public void getTexImage(int target, int level, int format, int type, long pixelBufferOffset) {
        this.runtime.resourceStore.getTexImage(target, level, format, type, pixelBufferOffset);
    }

    public int getFramebufferAttachmentParameteri(int target, int attachment, int pname) {
        return this.runtime.framebufferController.getFramebufferAttachmentParameteri(target, attachment, pname);
    }

    public int getRenderbufferParameteri(int target, int pname) {
        return this.runtime.framebufferController.getRenderbufferParameteri(target, pname);
    }

    public int createShader(int type) {
        return this.runtime.programStore.createShader(type);
    }

    public void deleteShader(int shader) {
        this.runtime.programStore.deleteShader(shader);
    }

    public void shaderSource(int shader, CharSequence source) {
        this.runtime.programStore.shaderSource(shader, source);
    }

    public void compileShader(int shader) {
        this.runtime.programStore.compileShader(shader);
    }

    /** The refusal kind of a program's last link attempt; see DirectGlProgramStore#linkRefusalReason. */
    public DirectGlRefusalCensus.Reason linkRefusalReason(int program) {
        return this.runtime.programStore.linkRefusalReason(program);
    }

    public int createProgram() {
        return this.runtime.programStore.createProgram();
    }

    public void deleteProgram(int program) {
        this.runtime.programStore.deleteProgram(program);
    }

    public void attachShader(int program, int shader) {
        this.runtime.programStore.attachShader(program, shader);
    }

    public void detachShader(int program, int shader) {
        this.runtime.programStore.detachShader(program, shader);
    }

    public void linkProgram(int program) {
        this.runtime.programStore.linkProgram(program);
    }

    public void useProgram(int program) {
        this.runtime.programStore.useProgram(program);
    }

    /** The guest's own {@code glUseProgram} (see {@code DirectGlProgramStore.useGuestProgram}). */
    public void useGuestProgram(int program) {
        this.runtime.programStore.useGuestProgram(program);
    }

    /** Records the guest's selection only (see {@code DirectGlProgramStore.setGuestProgram}). */
    public void setGuestProgram(int program) {
        this.runtime.programStore.setGuestProgram(program);
    }

    /** The guest's own program selection - what the register publishes at excursion exit. */
    public int guestProgram() {
        return this.runtime.programStore.guestProgram;
    }

    public String getShaderInfoLog(int shader, int maxLength) {
        return this.runtime.programStore.getShaderInfoLog(shader, maxLength);
    }

    public void getShaderInfoLog(int shader, IntBuffer length, ByteBuffer infoLog) {
        this.runtime.programStore.getShaderInfoLog(shader, length, infoLog);
    }

    public String getProgramInfoLog(int program, int maxLength) {
        return this.runtime.programStore.getProgramInfoLog(program, maxLength);
    }

    public void getProgramInfoLog(int program, IntBuffer length, ByteBuffer infoLog) {
        this.runtime.programStore.getProgramInfoLog(program, length, infoLog);
    }

    public int getShaderi(int shader, int pname) {
        return this.runtime.programStore.getShaderi(shader, pname);
    }

    public int getProgrami(int program, int pname) {
        return this.runtime.programStore.getProgrami(program, pname);
    }

    public void getProgramiv(int program, int pname, IntBuffer params) {
        this.runtime.programStore.getProgramiv(program, pname, params);
    }

    public String getActiveUniform(int program, int index, int maxLength, IntBuffer sizeType) {
        return this.runtime.programStore.getActiveUniform(program, index, maxLength, sizeType);
    }

    public void getActiveUniform(int program, int index, IntBuffer length, IntBuffer size, IntBuffer type, ByteBuffer name) {
        this.runtime.programStore.getActiveUniform(program, index, length, size, type, name);
    }

    public void getActiveAttrib(int program, int index, IntBuffer length, IntBuffer size, IntBuffer type, ByteBuffer name) {
        this.runtime.programStore.getActiveAttrib(program, index, length, size, type, name);
    }

    public String getActiveAttrib(int program, int index, int maxLength, IntBuffer sizeType) {
        return this.runtime.programStore.getActiveAttrib(program, index, maxLength, sizeType);
    }

    public void bindAttribLocation(int program, int index, CharSequence name) {
        this.runtime.programStore.bindAttribLocation(program, index, name);
    }

    public int getAttribLocation(int program, CharSequence name) {
        return this.runtime.programStore.getAttribLocation(program, name);
    }

    public int getAttribLocation(int program, ByteBuffer name) {
        return this.runtime.programStore.getAttribLocation(program, name);
    }

    public int getUniformLocation(int program, CharSequence name) {
        return this.runtime.programStore.getUniformLocation(program, name);
    }

    public int getUniformLocation(int program, ByteBuffer name) {
        return this.runtime.programStore.getUniformLocation(program, name);
    }

    public void getShaderSource(int shader, IntBuffer length, ByteBuffer source) {
        this.runtime.programStore.getShaderSource(shader, length, source);
    }

    public void uniform1i(int location, int v0) {
        this.runtime.programStore.uniform1i(location, v0);
    }

    public void uniform1ui(int location, int v0) {
        this.runtime.programStore.uniform1ui(location, v0);
    }

    public void uniform2ui(int location, int v0, int v1) {
        this.runtime.programStore.uniform2ui(location, v0, v1);
    }

    public void uniform3ui(int location, int v0, int v1, int v2) {
        this.runtime.programStore.uniform3ui(location, v0, v1, v2);
    }

    public void uniform4ui(int location, int v0, int v1, int v2, int v3) {
        this.runtime.programStore.uniform4ui(location, v0, v1, v2, v3);
    }

    public void uniform1d(int location, double v0) {
        this.runtime.programStore.uniform1d(location, v0);
    }

    public void uniform1f(int location, float v0) {
        this.runtime.programStore.uniform1f(location, v0);
    }

    public void uniform2f(int location, float v0, float v1) {
        this.runtime.programStore.uniform2f(location, v0, v1);
    }

    public void uniform2i(int location, int v0, int v1) {
        this.runtime.programStore.uniform2i(location, v0, v1);
    }

    public void uniform3f(int location, float v0, float v1, float v2) {
        this.runtime.programStore.uniform3f(location, v0, v1, v2);
    }

    public void uniform3i(int location, int v0, int v1, int v2) {
        this.runtime.programStore.uniform3i(location, v0, v1, v2);
    }

    public void uniform4f(int location, float v0, float v1, float v2, float v3) {
        this.runtime.programStore.uniform4f(location, v0, v1, v2, v3);
    }

    public void uniform4i(int location, int v0, int v1, int v2, int v3) {
        this.runtime.programStore.uniform4i(location, v0, v1, v2, v3);
    }

    public void programUniform1f(int program, int location, float v0) {
        this.runtime.programStore.programUniform1f(program, location, v0);
    }

    public void programUniform2f(int program, int location, float v0, float v1) {
        this.runtime.programStore.programUniform2f(program, location, v0, v1);
    }

    public void programUniform3f(int program, int location, float v0, float v1, float v2) {
        this.runtime.programStore.programUniform3f(program, location, v0, v1, v2);
    }

    public void programUniform4f(int program, int location, float v0, float v1, float v2, float v3) {
        this.runtime.programStore.programUniform4f(program, location, v0, v1, v2, v3);
    }

    public void programUniform1i(int program, int location, int v0) {
        this.runtime.programStore.programUniform1i(program, location, v0);
    }

    public void programUniform2i(int program, int location, int v0, int v1) {
        this.runtime.programStore.programUniform2i(program, location, v0, v1);
    }

    public void programUniform3i(int program, int location, int v0, int v1, int v2) {
        this.runtime.programStore.programUniform3i(program, location, v0, v1, v2);
    }

    public void programUniform4i(int program, int location, int v0, int v1, int v2, int v3) {
        this.runtime.programStore.programUniform4i(program, location, v0, v1, v2, v3);
    }

    public void programUniformFloatv(int program, int location, int count, int components,
                                     FloatBuffer values) {
        this.runtime.programStore.programUniformFloatv(program, location, count, components, values);
    }

    public void programUniformIntv(int program, int location, int count, int components,
                                   IntBuffer values) {
        this.runtime.programStore.programUniformIntv(program, location, count, components, values);
    }

    public void programUniformMatrix(int program, int location, int columns, int rows,
                                     boolean transpose, FloatBuffer matrices, int count) {
        this.runtime.programStore.programUniformMatrix(program, location, columns, rows, transpose,
                matrices, count);
    }

    public void uniform3(int location, FloatBuffer value) {
        this.runtime.programStore.uniform3(location, value);
    }

    public void uniform4(int location, FloatBuffer value) {
        this.runtime.programStore.uniform4(location, value);
    }

    public void uniformMatrix3(int location, boolean transpose, FloatBuffer value) {
        this.runtime.programStore.uniformMatrix3(location, transpose, value);
    }

    public void uniformMatrix4(int location, boolean transpose, FloatBuffer value) {
        this.runtime.programStore.uniformMatrix4(location, transpose, value);
    }

    public void vertexAttrib2f(int index, float v0, float v1) {
        this.runtime.drawAssembler.vertexAttrib2f(index, v0, v1);
    }

    public void vertexAttrib3f(int index, float v0, float v1, float v2) {
        this.runtime.drawAssembler.vertexAttrib3f(index, v0, v1, v2);
    }

    public void vertexAttrib4f(int index, float v0, float v1, float v2, float v3) {
        this.runtime.drawAssembler.vertexAttrib4f(index, v0, v1, v2, v3);
    }

    public int genBuffers() {
        return this.runtime.resourceStore.genBuffers();
    }

    public void deleteBuffers(int buffer) {
        this.runtime.resourceStore.deleteBuffers(buffer);
    }

    public void deleteBuffers(IntBuffer buffers) {
        this.runtime.resourceStore.deleteBuffers(buffers);
    }

    public void bindBuffer(int target, int buffer) {
        this.runtime.resourceStore.bindBuffer(target, buffer);
        this.runtime.resourceStore.syncIndexedZero(target, buffer);
    }

    public boolean isBufferDeletePending(int buffer) {
        return this.runtime.resourceStore.isBufferDeletePending(buffer);
    }

    public int reserveBufferName() {
        return this.runtime.resourceStore.reserveBufferName();
    }

    public void bindBufferBase(int target, int index, int buffer) {
        this.runtime.resourceStore.bindBufferBase(target, index, buffer);
    }

    public void bindBufferRange(int target, int index, int buffer, long offset, long size) {
        this.runtime.resourceStore.bindBufferRange(target, index, buffer, offset, size);
    }

    public int getUniformBlockIndex(int program, CharSequence name) {
        return this.runtime.programStore.getUniformBlockIndex(program, name);
    }

    public void uniformBlockBinding(int program, int blockIndex, int binding) {
        this.runtime.programStore.uniformBlockBinding(program, blockIndex, binding);
    }

    public int getIndexedBufferBinding(int target, int index) {
        return this.runtime.resourceStore.getIndexedBufferBinding(target, index);
    }

    public void bufferData(int target, long size, int usage) {
        this.runtime.resourceStore.bufferData(target, size, usage);
    }

    public void bufferData(int target, ByteBuffer data, int usage) {
        this.runtime.resourceStore.bufferData(target, data, usage);
    }

    public void bufferData(int target, FloatBuffer data, int usage) {
        this.runtime.resourceStore.bufferData(target, data, usage);
    }

    public void bufferData(int target, ShortBuffer data, int usage) {
        this.runtime.resourceStore.bufferData(target, data, usage);
    }

    public void bufferData(int target, IntBuffer data, int usage) {
        this.runtime.resourceStore.bufferData(target, data, usage);
    }

    public void bufferData(int target, DoubleBuffer data, int usage) {
        this.runtime.resourceStore.bufferData(target, data, usage);
    }

    public void bufferData(int target, int[] data, int usage) {
        this.runtime.resourceStore.bufferData(target, data, usage);
    }

    public void bufferData(int target, float[] data, int usage) {
        this.runtime.resourceStore.bufferData(target, data, usage);
    }

    public void bufferSubData(int target, long offset, ByteBuffer data) {
        this.runtime.resourceStore.bufferSubData(target, offset, data);
    }

    public void bufferSubData(int target, long offset, ShortBuffer data) {
        this.runtime.resourceStore.bufferSubData(target, offset, data);
    }

    public void bufferSubData(int target, long offset, IntBuffer data) {
        this.runtime.resourceStore.bufferSubData(target, offset, data);
    }

    public void bufferSubData(int target, long offset, FloatBuffer data) {
        this.runtime.resourceStore.bufferSubData(target, offset, data);
    }

    public void bufferSubData(int target, long offset, DoubleBuffer data) {
        this.runtime.resourceStore.bufferSubData(target, offset, data);
    }

    public ByteBuffer mapBuffer(int target, int access) {
        return this.runtime.resourceStore.mapBuffer(target, access);
    }

    public ByteBuffer mapBuffer(int target, int access, long length, ByteBuffer old_buffer) {
        return this.runtime.resourceStore.mapBuffer(target, access, length, old_buffer);
    }

    public boolean unmapBuffer(int target) {
        return this.runtime.resourceStore.unmapBuffer(target);
    }

    public void bufferStorage(int target, ByteBuffer data, int flags) {
        this.runtime.resourceStore.bufferStorage(target, data, flags);
    }

    public void bufferStorage(int target, long size, int flags) {
        this.runtime.resourceStore.bufferStorage(target, size, flags);
    }

    public void getBufferSubData(int target, long offset, ByteBuffer data) {
        this.runtime.resourceStore.getBufferSubData(target, offset, data);
    }

    public void getBufferSubData(int target, long offset, ShortBuffer data) {
        this.runtime.resourceStore.getBufferSubData(target, offset, data);
    }

    public void getBufferSubData(int target, long offset, IntBuffer data) {
        this.runtime.resourceStore.getBufferSubData(target, offset, data);
    }

    public void getBufferSubData(int target, long offset, FloatBuffer data) {
        this.runtime.resourceStore.getBufferSubData(target, offset, data);
    }

    public void getBufferSubData(int target, long offset, DoubleBuffer data) {
        this.runtime.resourceStore.getBufferSubData(target, offset, data);
    }

    public int getBufferParameteri(int target, int pname) {
        return this.runtime.resourceStore.getBufferParameteri(target, pname);
    }

    public boolean isBuffer(int buffer) {
        return this.runtime.resourceStore.isBuffer(buffer);
    }

    public boolean isTexture(int texture) {
        return this.runtime.resourceStore.isTexture(texture);
    }

    public boolean isFramebuffer(int framebuffer) {
        return this.runtime.framebufferController.isFramebuffer(framebuffer);
    }

    public boolean isRenderbuffer(int renderbuffer) {
        return this.runtime.framebufferController.isRenderbuffer(renderbuffer);
    }

    public boolean isSampler(int sampler) {
        return this.runtime.resourceStore.isSampler(sampler);
    }

    public boolean isQuery(int query) {
        return this.runtime.stateTracker.isQuery(query);
    }

    public ByteBuffer mapBufferRange(int target, long offset, long length, int access) {
        return this.runtime.resourceStore.mapBufferRange(target, offset, length, access);
    }

    public void flushMappedBufferRange(int target, long offset, long length) {
        this.runtime.resourceStore.flushMappedBufferRange(target, offset, length);
    }

    public void flushMappedNamedBufferRange(int buffer, long offset, long length) {
        this.runtime.resourceStore.flushMappedNamedBufferRange(buffer, offset, length);
    }

    public int genVertexArrays() {
        return this.runtime.drawAssembler.genVertexArrays();
    }

    public long getContextHandle() {
        return this.runtime.getContextHandle();
    }

    public void deleteVertexArrays(int array) {
        this.runtime.drawAssembler.deleteVertexArrays(array);
    }

    public void bindVertexArray(int array) {
        this.runtime.drawAssembler.bindVertexArray(array);
    }

    public void vertexAttribPointer(int index, int size, int type, boolean normalized, int stride, long pointer) {
        this.runtime.drawAssembler.vertexAttribPointer(index, size, type, normalized, stride, pointer);
    }

    public void vertexAttribIPointer(int index, int size, int type, int stride, long pointer) {
        this.runtime.drawAssembler.vertexAttribIPointer(index, size, type, stride, pointer);
    }

    public void enableVertexAttribArray(int index) {
        this.runtime.drawAssembler.enableVertexAttribArray(index);
    }

    public void disableVertexAttribArray(int index) {
        this.runtime.drawAssembler.disableVertexAttribArray(index);
    }

    public void getVertexAttribi(int index, int pname, IntBuffer params) {
        this.runtime.drawAssembler.getVertexAttribi(index, pname, params);
    }

    public void vertexAttribDivisor(int index, int divisor) {
        this.runtime.drawAssembler.vertexAttribDivisor(index, divisor);
    }

    public void bindVertexBuffer(int bindingindex, int buffer, long offset, int stride) {
        this.runtime.drawAssembler.bindVertexBuffer(bindingindex, buffer, offset, stride);
    }

    public void vertexAttribFormat(int attribindex, int size, int type, boolean normalized, int relativeoffset) {
        this.runtime.drawAssembler.vertexAttribFormat(attribindex, size, type, normalized, relativeoffset);
    }

    public void vertexAttribIFormat(int attribindex, int size, int type, int relativeoffset) {
        this.runtime.drawAssembler.vertexAttribIFormat(attribindex, size, type, relativeoffset);
    }

    public void vertexAttribBinding(int attribindex, int bindingindex) {
        this.runtime.drawAssembler.vertexAttribBinding(attribindex, bindingindex);
    }

    public int createTextures(int target) {
        return this.runtime.resourceStore.createTextures(target);
    }

    public void bindTextureUnit(int unit, int texture) {
        this.runtime.resourceStore.bindTextureUnit(unit, texture);
    }

    public void textureParameteri(int texture, int target, int pname, int param) {
        this.runtime.resourceStore.textureParameteri(texture, target, pname, param);
    }

    public void textureParameterf(int texture, int target, int pname, float param) {
        this.runtime.resourceStore.textureParameterf(texture, target, pname, param);
    }

    public void textureParameteriv(int texture, int target, int pname, IntBuffer params) {
        this.runtime.resourceStore.textureParameteriv(texture, target, pname, params);
    }

    public void texStorage1D(int target, int levels, int internalFormat, int width) {
        this.runtime.resourceStore.texStorage1D(target, levels, internalFormat, width);
    }

    public void texStorage2D(int target, int levels, int internalFormat, int width, int height) {
        this.runtime.resourceStore.texStorage2D(target, levels, internalFormat, width, height);
    }

    public void texStorage3D(int target, int levels, int internalFormat, int width, int height, int depth) {
        this.runtime.resourceStore.texStorage3D(target, levels, internalFormat, width, height, depth);
    }

    public void textureStorage1D(int texture, int levels, int internalFormat, int width) {
        this.runtime.resourceStore.textureStorage1D(texture, levels, internalFormat, width);
    }

    public void textureStorage2D(int texture, int levels, int internalFormat, int width, int height) {
        this.runtime.resourceStore.textureStorage2D(texture, levels, internalFormat, width, height);
    }

    public void textureStorage3D(int texture, int levels, int internalFormat, int width, int height, int depth) {
        this.runtime.resourceStore.textureStorage3D(texture, levels, internalFormat, width, height, depth);
    }

    public void generateTextureMipmap(int texture) {
        this.runtime.resourceStore.generateTextureMipmap(texture);
    }

    public void textureImage2DEXT(int texture, int target, int level, int internalformat, int width, int height, int border, int format, int type, ByteBuffer pixels) {
        this.runtime.resourceStore.textureImage2DEXT(texture, target, level, internalformat, width, height, border, format, type, pixels);
    }

    public void textureImage2DEXT(int texture, int target, int level, int internalformat, int width, int height, int border, int format, int type, IntBuffer pixels) {
        this.runtime.resourceStore.textureImage2DEXT(texture, target, level, internalformat, width, height, border, format, type, pixels);
    }

    public void textureSubImage2D(int texture, int level, int xoffset, int yoffset, int width, int height, int format, int type, ByteBuffer pixels) {
        this.runtime.resourceStore.textureSubImage2D(texture, level, xoffset, yoffset, width, height, format, type, pixels);
    }

    public void textureSubImage2D(int texture, int level, int xoffset, int yoffset, int width, int height, int format, int type, IntBuffer pixels) {
        this.runtime.resourceStore.textureSubImage2D(texture, level, xoffset, yoffset, width, height, format, type, pixels);
    }

    public int createFramebuffers() {
        return this.runtime.framebufferController.createFramebuffers();
    }

    public void namedFramebufferTexture(int framebuffer, int attachment, int texture, int level) {
        this.runtime.framebufferController.namedFramebufferTexture(framebuffer, attachment, texture, level);
    }

    public void namedFramebufferDrawBuffer(int framebuffer, int mode) {
        this.runtime.framebufferController.namedFramebufferDrawBuffer(framebuffer, mode);
    }

    public void namedFramebufferReadBuffer(int framebuffer, int mode) {
        this.runtime.framebufferController.namedFramebufferReadBuffer(framebuffer, mode);
    }

    public void namedFramebufferDrawBuffers(int framebuffer, IntBuffer bufs) {
        this.runtime.framebufferController.namedFramebufferDrawBuffers(framebuffer, bufs);
    }

    public void blitNamedFramebuffer(int readFramebuffer, int drawFramebuffer, int srcX0, int srcY0, int srcX1, int srcY1, int dstX0, int dstY0, int dstX1, int dstY1, int mask, int filter) {
        this.runtime.framebufferController.blitNamedFramebuffer(readFramebuffer, drawFramebuffer, srcX0, srcY0, srcX1, srcY1, dstX0, dstY0, dstX1, dstY1, mask, filter);
    }

    public int createBuffers() {
        return this.runtime.resourceStore.createBuffers();
    }

    public void namedBufferData(int buffer, ByteBuffer data, int usage) {
        this.runtime.resourceStore.namedBufferData(buffer, data, usage);
    }

    public void namedBufferData(int buffer, FloatBuffer data, int usage) {
        this.runtime.resourceStore.namedBufferData(buffer, data, usage);
    }

    public void namedBufferData(int buffer, long size, int usage) {
        this.runtime.resourceStore.namedBufferData(buffer, size, usage);
    }

    public void namedBufferSubData(int buffer, long offset, ByteBuffer data) {
        this.runtime.resourceStore.namedBufferSubData(buffer, offset, data);
    }

    public void copyTextureSubImage2D(int texture, int target, int level, int xoffset, int yoffset, int x, int y, int width, int height) {
        this.runtime.resourceStore.copyTextureSubImage2D(texture, target, level, xoffset, yoffset, x, y, width, height);
    }

    public int getTextureParameteri(int texture, int target, int pname) {
        return this.runtime.resourceStore.getTextureParameteri(texture, target, pname);
    }

    public float getTextureParameterf(int texture, int target, int pname) {
        return this.runtime.resourceStore.getTextureParameterf(texture, target, pname);
    }

    public int getTextureLevelParameteri(int texture, int level, int pname) {
        return this.runtime.resourceStore.getTextureLevelParameteri(texture, level, pname);
    }

    public void textureSubImage3D(int texture, int level, int xoffset, int yoffset, int zoffset, int width, int height, int depth, int format, int type, ByteBuffer pixels) {
        this.runtime.resourceStore.textureSubImage3D(texture, level, xoffset, yoffset, zoffset, width, height, depth, format, type, pixels);
    }

    public void compressedTextureSubImage3D(int texture, int level, int xoffset, int yoffset, int zoffset, int width, int height, int depth, int format, ByteBuffer pixels) {
        this.runtime.resourceStore.compressedTextureSubImage3D(texture, level, xoffset, yoffset, zoffset, width, height, depth, format, pixels);
    }

    public void copyTextureSubImage3D(int texture, int level, int xoffset, int yoffset, int zoffset, int x, int y, int width, int height) {
        this.runtime.resourceStore.copyTextureSubImage3D(texture, level, xoffset, yoffset, zoffset, x, y, width, height);
    }

    public void clearTexSubImage(int texture, int level, int xoffset, int yoffset, int zoffset, int width, int height, int depth, int format, int type, ByteBuffer data) {
        this.runtime.resourceStore.clearTexSubImage(texture, level, xoffset, yoffset, zoffset, width, height, depth, format, type, data);
    }

    public void textureParameterfv(int texture, int target, int pname, FloatBuffer params) {
        this.runtime.resourceStore.textureParameterfv(texture, target, pname, params);
    }

    public void texParameterIiv(int target, int pname, IntBuffer params) {
        this.runtime.resourceStore.texParameterIiv(target, pname, params);
    }

    public void texParameterIuiv(int target, int pname, IntBuffer params) {
        this.runtime.resourceStore.texParameterIuiv(target, pname, params);
    }

    public void textureParameterIiv(int texture, int target, int pname, IntBuffer params) {
        this.runtime.resourceStore.textureParameterIiv(texture, target, pname, params);
    }

    public void textureParameterIuiv(int texture, int target, int pname, IntBuffer params) {
        this.runtime.resourceStore.textureParameterIuiv(texture, target, pname, params);
    }

    public void getTextureImage(int texture, int level, int format, int type, ByteBuffer pixels) {
        this.runtime.resourceStore.getTextureImage(texture, level, format, type, pixels);
    }

    public void getCompressedTextureImage(int texture, int level, ByteBuffer pixels) {
        this.runtime.resourceStore.getCompressedTextureImage(texture, level, pixels);
    }

    public int getInteger(int pname) {
        return this.runtime.stateTracker.getInteger(pname);
    }

    public void getInteger(int pname, IntBuffer params) {
        this.runtime.stateTracker.getInteger(pname, params);
    }

    public int getIntegerIndexed(int pname, int index) {
        return this.runtime.stateTracker.getIntegerIndexed(pname, index);
    }

    public float getFloat(int pname) {
        return this.runtime.stateTracker.getFloat(pname);
    }

    public void getFloat(int pname, FloatBuffer params) {
        this.runtime.stateTracker.getFloat(pname, params);
    }

    public boolean getBoolean(int pname) {
        return this.runtime.stateTracker.getBoolean(pname);
    }

    public void getBoolean(int pname, ByteBuffer params) {
        this.runtime.stateTracker.getBoolean(pname, params);
    }

    public String getString(int pname) {
        return this.runtime.stateTracker.getString(pname);
    }

    public String getStringi(int name, int index) {
        return this.runtime.stateTracker.getStringi(name, index);
    }

    public int getError() {
        return this.runtime.stateTracker.getError();
    }

    public void recordError(int error) {
        this.runtime.stateTracker.recordError(error);
    }

    public long fenceSync(int condition, int flags) {
        return this.runtime.stateTracker.fenceSync(condition, flags);
    }

    public int clientWaitSync(long sync, int flags, long timeout) {
        return this.runtime.stateTracker.clientWaitSync(sync, flags, timeout);
    }

    public void deleteSync(long sync) {
        this.runtime.stateTracker.deleteSync(sync);
    }

    public void clearBufferSubData(int target, int internalFormat, long offset, long size, int format, int type, ByteBuffer data) {
        this.runtime.resourceStore.clearBufferSubData(target, internalFormat, offset, size, format, type, data);
    }

    public void clearBufferData(int target, int internalformat, int format, int type, ByteBuffer data) {
        this.runtime.resourceStore.clearBufferData(target, internalformat, format, type, data);
    }

    public void clearTexImage(int texture, int level, int format, int type, ByteBuffer data) {
        this.runtime.resourceStore.clearTexImage(texture, level, format, type, data);
    }

    public void bindImageTexture(int unit, int texture, int level, boolean layered, int layer, int access, int format) {
        this.runtime.resourceStore.bindImageTexture(unit, texture, level, layered, layer, access, format);
    }

    public void memoryBarrier(int barriers) {
        this.runtime.stateTracker.memoryBarrier(barriers);
    }

    public void copyImageSubData(int srcName, int srcTarget, int srcLevel, int srcX, int srcY, int srcZ, int dstName, int dstTarget, int dstLevel, int dstX, int dstY, int dstZ, int srcWidth, int srcHeight, int srcDepth) {
        this.runtime.resourceStore.copyImageSubData(srcName, srcTarget, srcLevel, srcX, srcY, srcZ, dstName, dstTarget, dstLevel, dstX, dstY, dstZ, srcWidth, srcHeight, srcDepth);
    }

    // -- Default-body methods carried from the supplier class (native conversion) --

    public void abandonTextureStaging(TextureStaging staging) {
        this.runtime.resourceStore.abandonTextureStaging(staging);
    }

    public void beginQuery(int target, int id) {
        this.runtime.stateTracker.beginQuery(target, id);
    }

    public TextureStaging beginTextureStaging(int level, int x, int y, int width, int height) {
        return this.runtime.resourceStore.beginTextureStaging(level, x, y, width, height);
    }

    public void bindFragDataLocation(int program, int colorNumber, CharSequence name) {
        this.runtime.programStore.bindFragDataLocation(program, colorNumber, name);
    }

    public boolean commitTextureStaging(TextureStaging staging) {
        return this.runtime.resourceStore.commitTextureStaging(staging);
    }

    public void copyTexImage1D(int target, int level, int internalFormat, int x, int y, int width, int border) {
        this.runtime.resourceStore.copyTexImage1D(target, level, internalFormat, x, y, width, border);
    }

    public void copyTexImage2D(int target, int level, int internalFormat, int x, int y, int width, int height, int border) {
        this.runtime.resourceStore.copyTexImage2D(target, level, internalFormat, x, y, width, height, border);
    }

    public void copyTexSubImage1D(int target, int level, int xoffset, int x, int y, int width) {
        this.runtime.resourceStore.copyTexSubImage1D(target, level, xoffset, x, y, width);
    }

    public void copyTexSubImage3D(int target, int level, int xoffset, int yoffset, int zoffset, int x, int y, int width, int height) {
        this.runtime.resourceStore.copyTexSubImage3D(target, level, xoffset, yoffset, zoffset, x, y, width, height);
    }

    public void debugMessageCallback(GLDebugMessageListener listener, long userParam) {}

    public void debugMessageControl(int source, int type, int severity, IntBuffer ids, boolean enabled) {}

    public void debugMessageInsert(int source, int type, int id, int severity, CharSequence message) {}

    public void deleteQueries(int id) {
        this.runtime.stateTracker.deleteQuery(id);
    }

    public int disableDebugOutput() { return 0; }

    public void drawArraysInstanced(int mode, int first, int count, int primcount) {
        // This backend does not serve instanced arrays draws (the sink's vertex input
        // is per-vertex only). The draw is refused and counted in the drop census, not
        // thrown at the caller: an exception here escaped through the capture route
        // into the mod that issued the draw (R-165).
        this.runtime.drawAssembler.noteRefusedDraw(DirectGlDropCensus.Reason.INSTANCED_DRAW_REFUSED);
    }

    public void drawRangeElements(int mode, int start, int end, int count, int type, long indices) {
            drawElements(mode, count, type, indices);
        }

    public void drawRangeElementsBaseVertex(int mode, int start, int end, int count, int type, long indices, int baseVertex) {
            drawElementsBaseVertex(mode, count, type, indices, baseVertex);
        }

    public void endQuery(int target) {
        this.runtime.stateTracker.endQuery(target);
    }

    public boolean framebufferCompletenessIsMeaningful() { return true; }

    public void framebufferTexture1D(int target, int attachment, int textarget, int texture, int level) {
            // Served by the framebuffer controller, which lowers every texture
            // attachment to its (texture, level) record - the same lowering
            // framebufferTexture2D takes. This seat used to throw (#439).
            this.runtime.framebufferController.framebufferTexture1D(target, attachment, textarget, texture, level);
        }

    public void framebufferTexture3D(int target, int attachment, int textarget, int texture, int level, int zoffset) {
            this.runtime.framebufferController.framebufferTexture3D(target, attachment, textarget, texture, level, zoffset);
        }

    public void framebufferTextureLayer(int target, int attachment, int texture, int level, int layer) {
            this.runtime.framebufferController.framebufferTextureLayer(target, attachment, texture, level, layer);
        }

    public void genQueries(IntBuffer ids) {
        this.runtime.stateTracker.genQueries(ids);
    }

    public int genQueries() {
        return this.runtime.stateTracker.genQuery();
    }

    public void getAttachedShaders(int program, IntBuffer count, IntBuffer shaders) {
            if (count != null) count.put(0, 0);
        }

    public void getAttachedShaders(int program, int[] count, int[] shaders) {
            getAttachedShaders(program, count == null ? null : IntBuffer.wrap(count), shaders == null ? null : IntBuffer.wrap(shaders));
        }

    public int getDebugMessageLog(int count, IntBuffer sources, IntBuffer types, IntBuffer ids, IntBuffer severities, IntBuffer lengths, ByteBuffer messageLog) { return 0; }

    public double getDouble(int pname) { return getFloat(pname); }

    public void getDouble(int pname, DoubleBuffer params) { if (params.remaining() > 0) params.put(params.position(), getDouble(pname)); }

    public long getInteger64Indexed(int pname, int index) { return getIntegerIndexed(pname, index); }

    public String getObjectLabel(int identifier, int name) { return ""; }

    public void getProgramBinary(int program, IntBuffer length, IntBuffer binaryFormat, ByteBuffer binary) {
        this.runtime.programStore.getProgramBinary(program, length, binaryFormat, binary);
    }

    public int getQueryObjecti(int id, int pname) {
        return (int) this.runtime.stateTracker.queryObjectValue(id, pname);
    }

    public void getQueryObjecti(int id, int pname, IntBuffer params) {
        if (params != null && params.remaining() > 0) {
            params.put(params.position(), getQueryObjecti(id, pname));
        }
    }

    public void getQueryObjectui(int id, int pname, IntBuffer params) {
        if (params != null && params.remaining() > 0) {
            params.put(params.position(), getQueryObjectui(id, pname));
        }
    }

    public int getQueryObjectui(int id, int pname) {
        return (int) this.runtime.stateTracker.queryObjectValue(id, pname);
    }

    public long getQueryObjectui64(int id, int pname) {
        return this.runtime.stateTracker.queryObjectValue(id, pname);
    }

    public int getSynci(long sync, int pname, IntBuffer length) {
        return this.runtime.stateTracker.getSynci(sync, pname, length);
    }

    public void getUniformfv(int program, int location, FloatBuffer params) {
        this.runtime.programStore.getUniformfv(program, location, params);
    }

    public void getUniformiv(int program, int location, IntBuffer params) {
        this.runtime.programStore.getUniformiv(program, location, params);
    }

    public boolean handleMakeCurrent(Object drawable) { return false; }

    public boolean handleReleaseContext(Object drawable) { return false; }

    public boolean handleSwapBuffers() { return false; }

    public boolean hasContextOnThread() { return hasContext(); }

    public boolean isAnisotropicSupported() { return true; }

    public boolean isBufferImmutable(int glId) { return false; }

    public boolean isEnabledIndexed(int cap, int index) {
        // The tracker's indexed record is the authority; routing through
        // getIntegerIndexed answered 0 for every capability pname (q-1164).
        return this.runtime.stateTracker.isEnabledIndexed(cap, index);
    }

    public boolean isProgram(int obj) {
        return this.runtime.programStore.isProgram(obj);
    }

    public boolean isSDLGPU() { return false; }

    public boolean isShader(int obj) {
        return this.runtime.programStore.isShader(obj);
    }

    public boolean isVertexArray(int array) {
            // The draw assembler owns the vertex-array records (genVertexArrays /
            // deleteVertexArrays above delegate to it); it answers this directly.
            // This seat used to throw (#439).
            return this.runtime.drawAssembler.isVertexArray(array);
        }

    public long mapBufferRangeAddress(int target, long offset, long length, int access) {
            final ByteBuffer buf = mapBufferRange(target, offset, length, access);
            return buf == null ? 0L : MemoryUtilities.memAddress0(buf);
        }

    public void multiDrawArraysIndirectCount(int mode, long indirect, long drawcount, int maxdrawcount, int stride) {
        // Indirect draw-count buffers are not served; counted refusal, not a throw
        // (same family as drawArraysInstanced, R-165).
        this.runtime.drawAssembler.noteRefusedDraw(DirectGlDropCensus.Reason.INDIRECT_COUNT_REFUSED);
    }

    public void multiDrawElementsIndirectCount(int mode, int type, long indirect, long drawcount, int maxdrawcount, int stride) {
        // Indirect draw-count buffers are not served; counted refusal, not a throw
        // (same family as drawArraysInstanced, R-165).
        this.runtime.drawAssembler.noteRefusedDraw(DirectGlDropCensus.Reason.INDIRECT_COUNT_REFUSED);
    }

    public void objectLabel(int identifier, int name, CharSequence label) {}

    public void polygonOffsetClamp(float factor, float units, float clamp) {
        // EXT_polygon_offset_clamp sets factor/units too; dropping them left the
        // tracked offset stale while GLSM reported the new values (#1822). Forward
        // factor/units; only the clamp is ignored, counted instead of thrown (#439).
        this.runtime.stateTracker.polygonOffset(factor, units);
        DirectGlRefusalCensus.note(DirectGlRefusalCensus.Reason.UNSUPPORTED_FEATURE,
                "polygonOffsetClamp ignored (offset clamp is not served)");
    }

    public void popDebugGroup() {}

    public void programBinary(int program, int binaryFormat, ByteBuffer binary) {
        this.runtime.programStore.programBinary(program, binaryFormat, binary);
    }

    public void programParameteri(int program, int pname, int value) {
        this.runtime.programStore.programParameteri(program, pname, value);
    }

    public void provokingVertex(int provokeMode) {
        // q-1193 consumption: the sink has no provoking-vertex pipeline state, so
        // the mode is consumed where indices are synthesized (quad expansion in
        // the assembler). Triangle/strip/fan flat supply stays FIRST until the
        // VK_EXT_provoking_vertex pipeline seat lands.
        this.runtime.drawAssembler.provokingVertex(provokeMode);
    }

    public void clampColor(int target, int mode) {
        // q-1193: no consumption seat is needed yet. The only served readback
        // forms (TextureCopyService.facet$readPixels) write fixed-point
        // destinations (GL_UNSIGNED_BYTE / GL_UNSIGNED_INT_8_8_8_8_REV), which
        // GL clamps to [0,1] on conversion regardless of GL_CLAMP_READ_COLOR;
        // GL_FLOAT readback is refused, so an unclamped float answer can never
        // be owed. Serving float readback must consume the clamp seat first.
    }

    public void pushDebugGroup(int source, int id, CharSequence message) {}

    public void queryCounter(int id, int target) {
        this.runtime.stateTracker.queryCounter(id, target);
    }

    public void sampleCoverage(float value, boolean invert) {
        // Record the pair the GLSM seat already clamped/validated, so the
        // bypass-cache GL_SAMPLE_COVERAGE_VALUE/INVERT queries answer the
        // coverage that was set instead of the blanket 0/false.
        this.runtime.stateTracker.sampleCoverage(value, invert);
    }

    public int setupDebugOutput(DebugMessageHandler handler) { return 0; }

    public void specializeShader(int shader, CharSequence entryPoint, IntBuffer constantIndex, IntBuffer constantValue) {
        // Externally supplied SPIR-V binaries are not served (the converter
        // compiles GLSL itself), but the refusal is counted, not thrown at the
        // mod that issued it - the #439 contract every other unserved entry
        // point follows. The shader stays uncompiled, so a later link of a
        // program carrying it fails through the ordinary link path (q-1246).
        DirectGlRefusalCensus.note(DirectGlRefusalCensus.Reason.UNSUPPORTED_FEATURE,
                "specializeShader refused (externally supplied SPIR-V binaries unsupported)");
    }

    public boolean supportsDebugOutput() { return false; }

    public boolean supportsProgramBinary() { return false; }

    public void texImage1D(int target, int level, int internalFormat, int width, int border, int format, int type, ByteBuffer pixels) {
        this.runtime.resourceStore.texImage1D(target, level, internalFormat, width, border, format, type, pixels);
    }

    public void texImage3D(int target, int level, int internalFormat, int width, int height, int depth, int border, int format, int type, ByteBuffer pixels) {
        this.runtime.resourceStore.texImage3D(target, level, internalFormat, width, height, depth, border, format, type, pixels);
    }

    public void texImage3D(int target, int level, int internalFormat, int width, int height, int depth, int border, int format, int type, IntBuffer pixels) {
        this.runtime.resourceStore.texImage3D(target, level, internalFormat, width, height, depth, border, format, type, pixels);
    }

    public void texSubImage1D(int target, int level, int xoffset, int width, int format, int type, ByteBuffer pixels) {
        this.runtime.resourceStore.texSubImage1D(target, level, xoffset, width, format, type, pixels);
    }

    public void texSubImage3D(int target, int level, int xoffset, int yoffset, int zoffset, int width, int height, int depth, int format, int type, ByteBuffer pixels) {
        this.runtime.resourceStore.texSubImage3D(target, level, xoffset, yoffset, zoffset, width, height, depth, format, type, pixels);
    }

    public void trimTextureStaging() {
        this.runtime.resourceStore.trimTextureStaging();
    }

    public void uniform1fv(int location, FloatBuffer values) {
        this.runtime.programStore.uniform1fv(location, values);
    }

    public void uniform1fv(int location, float[] values) {
        this.runtime.programStore.uniform1fv(location, values);
    }

    public void uniform1iv(int location, IntBuffer value) {
        this.runtime.programStore.uniform1iv(location, value);
    }

    public void uniform2(int location, FloatBuffer value) {
        this.runtime.programStore.uniform2(location, value);
    }

    public void uniform2iv(int location, IntBuffer value) {
        this.runtime.programStore.uniform2iv(location, value);
    }

    public void uniform3fv(int location, float[] values) {
        this.runtime.programStore.uniform3fv(location, values);
    }

    public void uniform3iv(int location, IntBuffer value) {
        this.runtime.programStore.uniform3iv(location, value);
    }

    public void uniform4fv(int location, float[] values) {
        this.runtime.programStore.uniform4fv(location, values);
    }

    public void uniform4iv(int location, IntBuffer value) {
        this.runtime.programStore.uniform4iv(location, value);
    }

    public void uniformMatrix2(int location, boolean transpose, FloatBuffer matrices) {
        this.runtime.programStore.uniformMatrix2(location, transpose, matrices);
    }

    public void validateProgram(int program) {
        this.runtime.programStore.validateProgram(program);
    }

    public void waitSync(long sync, int flags, long timeout) {
        this.runtime.stateTracker.waitSync(sync, flags, timeout);
    }

    // -- Window/display seats -------------------------------------------------
    // The supplier class delegated these to LWJGL2's Display. facet's window is
    // its own SDL3 GL-less window owned by the frame layer; the converter never
    // pumps it, so these are inert answers at this seat.

    // -- Nested helpers carried from the supplier class (native conversion) --

    // -- Overloads and staging helpers carried from the supplier class --

       public void drawBuffers(int[] bufs) { drawBuffers(IntBuffer.wrap(bufs)); }

       public void readPixels(int x, int y, int width, int height, int format, int type, long pixelBufferOffset) {
            // Delegates to the framebuffer controller like the client-pointer forms;
            // this seat used to throw (#439).
            this.runtime.framebufferController.readPixels(x, y, width, height, format, type, pixelBufferOffset);
        }

       public String getShaderInfoLog(int shader) {
            return getShaderInfoLog(shader, getShaderi(shader, GL20.GL_INFO_LOG_LENGTH));
        }

       public String getProgramInfoLog(int program) {
            return getProgramInfoLog(program, getProgrami(program, GL20.GL_INFO_LOG_LENGTH));
        }

       public String getShaderSource(int shader, int maxLength) {
        return this.runtime.programStore.getShaderSource(shader, maxLength);
    }

    // -- Vsync and gate helpers carried from the supplier class --

    // -- Array/buffer convenience overloads (LWJGL3 call shapes the front uses) --

    public void getShaderInfoLog(int shader, int[] length, ByteBuffer infoLog) {
        getShaderInfoLog(shader, IntBuffer.wrap(length), infoLog);
    }

    public void getProgramInfoLog(int program, int[] length, ByteBuffer infoLog) {
        getProgramInfoLog(program, IntBuffer.wrap(length), infoLog);
    }

    public void getShaderSource(int shader, int[] length, ByteBuffer source) {
        getShaderSource(shader, IntBuffer.wrap(length), source);
    }

    public void getActiveUniform(int program, int index, int[] length, int[] size, int[] type, ByteBuffer name) {
        getActiveUniform(program, index, IntBuffer.wrap(length), IntBuffer.wrap(size), IntBuffer.wrap(type), name);
    }

    public void getActiveAttrib(int program, int index, int[] length, int[] size, int[] type, ByteBuffer name) {
        getActiveAttrib(program, index, IntBuffer.wrap(length), IntBuffer.wrap(size), IntBuffer.wrap(type), name);
    }

    public void uniformMatrix3(int location, boolean transpose, float[] matrices) {
        uniformMatrix3(location, transpose, FloatBuffer.wrap(matrices));
    }

    public void uniformMatrix4(int location, boolean transpose, float[] matrices) {
        uniformMatrix4(location, transpose, FloatBuffer.wrap(matrices));
    }

    public void multiDrawArrays(int mode, int[] firsts, int[] counts) {
        multiDrawArrays(mode, IntBuffer.wrap(firsts), IntBuffer.wrap(counts));
    }

    /** Count-explicit form (#1822 next86): only the first {@code drawcount} pairs are live. */
    public void multiDrawArrays(int mode, int[] firsts, int[] counts, int drawcount) {
        this.runtime.drawAssembler.multiDrawArrays(mode, firsts, counts, drawcount);
    }

    public void drawElements(int mode, int count, int type, ByteBuffer indices) {
        // Buffer form: the indices live in client memory, not in an element buffer - hand
        // the buffer itself to the runtime's client-indices path. Flattening it to a raw
        // address here would route it down the EBO-offset overload, where an unbound
        // element buffer makes the draw drop unread.
        this.runtime.drawAssembler.drawElements(mode, count, type, indices);
    }

    public void drawElements(int mode, ByteBuffer indices) {
        this.runtime.drawAssembler.drawElements(mode, indices.remaining(), GL11.GL_UNSIGNED_BYTE, indices);
    }

    public void drawElements(int mode, ShortBuffer indices) {
        this.runtime.drawAssembler.drawElements(mode, indices);
    }

    public void drawElements(int mode, IntBuffer indices) {
        this.runtime.drawAssembler.drawElements(mode, indices);
    }

    public void texSubImage2D(int target, int level, int xoffset, int yoffset, int width, int height, int format, int type, long pixels) {
        // Address form: the upload reads from the given native address at submit time.
        texSubImage2D(target, level, xoffset, yoffset, width, height, format, type,
            pixels == 0L ? null : MemoryUtilities.memByteBuffer(pixels, Integer.MAX_VALUE));
    }

    public int getUniformBlockIndex(int program, ByteBuffer name) {
        final byte[] bytes = new byte[name.remaining()];
        name.duplicate().get(bytes);
        return getUniformBlockIndex(program, new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
    }
}
