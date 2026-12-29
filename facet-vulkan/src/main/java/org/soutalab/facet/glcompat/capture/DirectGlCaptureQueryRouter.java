package org.soutalab.facet.glcompat.capture;

import java.nio.ByteBuffer;
import org.lwjgl.system.MemoryUtil;
import org.soutalab.facet.glcompat.DisplayListManager;
import org.soutalab.facet.glcompat.GLStateManager;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;
import org.soutalab.facet.glcompat.states.PixelStoreState;
import org.soutalab.facet.glcompat.ffp.ShaderManager;
import org.soutalab.facet.vulkan.BufferStorageRecord;
import org.soutalab.facet.vulkan.FramebufferAttachmentTable;
import org.soutalab.facet.vulkan.FramebufferBindings;
import org.soutalab.facet.vulkan.FramebufferClearState;
import org.soutalab.facet.vulkan.FramebufferViewportState;
import org.soutalab.facet.vulkan.GlAnisotropyCap;
import org.soutalab.facet.vulkan.GlComputeLimits;
import org.soutalab.facet.vulkan.GlsmBufferState;
import org.soutalab.facet.vulkan.GlsmClientArrayState;
import org.soutalab.facet.vulkan.GlsmEnableState;
import org.soutalab.facet.vulkan.GlsmIndexedRasterState;
import org.soutalab.facet.vulkan.GlsmImmediateState;
import org.soutalab.facet.vulkan.ImmediateFogState;
import org.soutalab.facet.vulkan.Lane2ImmediateRecorder;
import org.soutalab.facet.vulkan.NativeGeometryBuffer;
import org.soutalab.facet.vulkan.NativeImageBindings;
import org.soutalab.facet.vulkan.NativeRasterState;
import org.soutalab.facet.vulkan.NativeTextureBindings;
import org.soutalab.facet.vulkan.PixelUnpackState;
import org.soutalab.facet.vulkan.TextureParameterRecord;
import org.soutalab.facet.vulkan.VulkanTextureRegistry;
import org.soutalab.facet.vulkan.lane2.Lane2StateMirror;

/**
 * The {@code glGet*} composite query router split out of {@link DirectGlCaptureEntry}
 * (issue #449, duty 3).
 *
 * <p>Pure structural split, no behaviour change: every pname is answered by the same seat
 * (raster, texture bindings, buffer state, HAL framebuffer, backend mirrors, Lane 2 register)
 * and {@link DirectGlCaptureEntry} retains thin delegating wrappers for all public entry points.
 */
final class DirectGlCaptureQueryRouter {

    private DirectGlCaptureQueryRouter() {
    }

    /**
     * Per-thread refill scratch for the {@code GL_COLOR_CLEAR_VALUE} float
     * query (#1822 next, following the next87 sampler-marshalling precedent
     * in this query family). {@code mainClearValues} rewrites all four
     * components on every call and the router's sole use reads them
     * synchronously into the guest's output buffer before returning, so one
     * scratch per thread replaces a fresh {@code float[4]} on every query;
     * the scratch is never handed out beyond that synchronous read.
     */
    private static final ThreadLocal<float[]> CLEAR_VALUE_SCRATCH =
            ThreadLocal.withInitial(() -> new float[4]);

    /**
     * Per-thread refill scratch for the four-component {@code GL_TEXTURE_BORDER_COLOR}
     * query: the record fills it and the router reads it synchronously into the
     * caller's buffer before returning, so no array escapes the call.
     */
    private static final ThreadLocal<float[]> BORDER_COLOR_SCRATCH =
            ThreadLocal.withInitial(() -> new float[4]);

    /** The driver's fixed-point integer reporting scale for color components. */
    private static final double COLOR_SCALE = Integer.MAX_VALUE;

    /**
     * {@return the per-thread scratch refilled with the main clear colour} -
     * the same four components {@code mainClearValues} writes into a fresh
     * array, under the consume-synchronously, never-retain discipline of
     * {@link #CLEAR_VALUE_SCRATCH}. Package-private so the contract test can
     * drive the refill without a capture entry.
     */
    static float[] facet$mainClearValueScratch() {
        float[] scratch = CLEAR_VALUE_SCRATCH.get();
        FramebufferClearState.current().mainClearValues(scratch);
        return scratch;
    }

    /** {@return the scalar answer for a tracked pname}, or {@link Integer#MIN_VALUE} when untracked. */
    public static int getInteger(int pname) {
        DirectGlCaptureEntry entry = DirectGlCaptureEntry.installed();
        if (entry == null) {
            return Integer.MIN_VALUE;
        }
        int value = getIntegerValue(entry, pname);
        DirectGlCaptureEntry.noteTextureUnitAnswer(pname, value);
        DirectGlCaptureEntry.noteImageUnitAnswer(pname, value);
        return value;
    }

    /**
     * The indexed half of the router, for LWJGL3's replaced {@code glGetIntegeri_v} /
     * {@code glGetInteger64i_v} natives. The compute work-group family answers per index from
     * the published device limits ({@link GlComputeLimits}); every other pname keeps the
     * scalar answer, so an indexed query for a tracked scalar reads the same value it does
     * today. {@link Integer#MIN_VALUE} remains the internal "untracked" signal - the writer
     * settles it before it can reach a caller.
     */
    public static int getIntegerIndexed(int pname, int index) {
        int compute = GlComputeLimits.answer(pname, index);
        if (compute != Integer.MIN_VALUE) return compute;
        // Indexed capability queries (glGetIntegeri_v(GL_BLEND, i)) answer per index;
        // the scalar fallthrough has no capability case and answered 0 (q-1164).
        if (pname == 0x0BE2 || pname == 0x0C11) { // GL_BLEND / GL_SCISSOR_TEST: the indexed caps
            return DirectGlCaptureEntry.sharedEnabledIndexed(pname, index) ? 1 : 0;
        }
        if (pname == 0x8E52) { // GL_SAMPLE_MASK_VALUE: per-index word (q-1182)
            return GlsmIndexedRasterState.current().sampleMask(index);
        }
        if (pname == 0x8A28) { // GL_UNIFORM_BUFFER_BINDING
            return DirectGlExecutor.EXECUTOR.getIndexedBufferBinding(0x8A11, index);
        }
        if (pname == 0x90D6) { // GL_SHADER_STORAGE_BUFFER_BINDING
            return DirectGlExecutor.EXECUTOR.getIndexedBufferBinding(0x90D2, index);
        }
        return getInteger(pname);
    }

    /**
     * Answers tracked integer state for LWJGL3's replaced native query. Untracked capability
     * limits are left to the caller, which can also answer them before this provider is installed.
     *
     * @return whether the pname was answered
     */
    public static boolean getIntegers(int pname, long out) {
        DirectGlCaptureEntry entry = DirectGlCaptureEntry.installed();
        if (entry == null || out == 0L) {
            return false;
        }
        if (!isVectorIntegerPname(pname) && getIntegerValue(entry, pname) == Integer.MIN_VALUE) {
            return false;
        }
        getInts(entry, pname, out);
        return true;
    }

    /** The same float router for LWJGL3's replaced native query. */
    public static void getFloats(int pname, long out, boolean asDouble) {
        if (out == 0L) {
            return;
        }
        DirectGlCaptureEntry entry = DirectGlCaptureEntry.installed();
        if (entry != null) {
            routeFloats(entry, pname, out, asDouble);
        } else {
            putFloatOrDouble(out, 0, 0.0f, asDouble);
        }
    }

    /** {@return whether the boolean query was answered}; the caller's buffer receives one byte per component. */
    public static boolean getBooleans(int pname, long out) {
        DirectGlCaptureEntry entry = DirectGlCaptureEntry.installed();
        if (entry == null || out == 0L) {
            return false;
        }
        routeBooleans(entry, pname, out);
        return true;
    }

    /** {@return the value a texture parameter query answers}: the record, or GL's initial state. */
    public static int textureParameterValue(int textureName, int pname) {
        return VulkanTextureRegistry.captureStore().parameters().valueOrDefault(textureName, pname);
    }

    /** The buffer-object query for the transformer's natives: GL_BUFFER_SIZE, everything else 0. */
    public static void getBufferParameter(String name, int target, int pname, long out) {
        if (out == 0L) {
            return;
        }
        if (pname == 0x8764) { // GL_BUFFER_SIZE - LWJGL needs this to size glMapBuffer results
            DirectGlCaptureEntry entry = DirectGlCaptureEntry.installed();
            int bound = entry == null ? 0 : entry.boundBuffer(target);
            NativeGeometryBuffer nativeBuffer = NativeGeometryBuffer.find(bound);
            ByteBuffer storage = bound == 0 ? null : GlsmBufferState.current().storage(bound);
            int size = nativeBuffer != null ? nativeBuffer.byteSize()
                    : BufferStorageRecord.current().logicalSizeOf(bound, storage == null ? 0 : storage.capacity());
            if ("glGetBufferParameteri64v".equals(name)) {
                MemoryUtil.memPutLong(out, size);
            } else {
                MemoryUtil.memPutInt(out, size);
            }
            return;
        }
        MemoryUtil.memPutInt(out, 0);
    }

    /** The non-DSA tex-parameter query for the transformer's natives: (target, pname, out). */
    public static void getTexParameter(String name, int target, int paramPname, long out) {
        if (out == 0L) {
            return;
        }
        int textureName = 0;
        if (target != 0x8063 && target != 0x8064 && target != 0x8070 && target != 0x851B) {
            int bound = NativeTextureBindings.current().boundTexture(target);
            textureName = bound < 0 ? 0 : bound;
        }
        answerTexParameter(name, textureName, paramPname, out);
    }

    /** The DSA tex-parameter query: the explicit texture name is the record key. */
    public static void getTextureParameter(String name, int textureName, int paramPname, long out) {
        if (out == 0L) {
            return;
        }
        answerTexParameter(name, textureName, paramPname, out);
    }

    private static void answerTexParameter(String name, int textureName, int paramPname, long out) {
        if (paramPname == 0x1004) { // GL_TEXTURE_BORDER_COLOR - four components
            float[] border = BORDER_COLOR_SCRATCH.get();
            VulkanTextureRegistry.captureStore().parameters().borderColor(textureName, border);
            if (name.endsWith("fv")) {
                for (int i = 0; i < 4; i++) {
                    MemoryUtil.memPutFloat(out + (long) i * 4L, border[i]);
                }
            } else {
                boolean unsigned = name.endsWith("Iuiv");
                for (int i = 0; i < 4; i++) {
                    MemoryUtil.memPutInt(out + (long) i * 4L,
                            unsigned ? colorToUnsignedInt(border[i]) : colorToInt(border[i]));
                }
            }
            return;
        }
        if (name.endsWith("fv")) {
            float value;
            if (TextureParameterRecord.isFloatPname(paramPname)) {
                value = VulkanTextureRegistry.captureStore().parameters().floatValueOr(
                        textureName, paramPname, TextureParameterRecord.defaultFloatValue(paramPname));
            } else {
                value = textureParameterValue(textureName, paramPname);
            }
            MemoryUtil.memPutFloat(out, value);
        } else {
            MemoryUtil.memPutInt(out, textureParameterValue(textureName, paramPname));
        }
    }

    /** Color state queried as an integer reports fixed-point components, matching GL's color queries. */
    private static int colorToInt(float value) {
        return (int) (value * COLOR_SCALE);
    }

    private static int roundToInt(float value) {
        if (Float.isNaN(value)) return 0;
        final int magnitude = (int) Math.floor(Math.abs(value) + 0.5f);
        return value < 0.0f ? -magnitude : magnitude;
    }

    private static int colorToUnsignedInt(float value) {
        if (!(value > 0.0f)) {
            return 0;
        }
        if (value >= 1.0f) {
            return 0xFFFFFFFF;
        }
        return (int) Math.round(value * (double) 0xFFFFFFFFL);
    }

    /** The scalar half of {@link #getInts}; {@link Integer#MIN_VALUE} means "not a tracked scalar pname". */
    /** The stencil slice of {@link #getIntegerValue}; MIN_VALUE for non-stencil pnames. */
    private static int stencilIntegerValue(int pname) {
        switch (pname) {
            // Stencil state pnames: the GLSM StencilState ledger is written by every
            // stencil setter on both routes (capture noop-routing and the transformer
            // hint), so answer from it. This entrance used to answer only
            // GL_STENCIL_BACK_WRITEMASK with a hardcoded 0xFF and leave the rest
            // unanswered (read as 0), diverging from the GLSM/tracker entrances.
            case 0x0B92: return GLStateManager.ctx().stencilState.getFuncFront(); // GL_STENCIL_FUNC
            case 0x0B93: return GLStateManager.ctx().stencilState.getValueMaskFront(); // GL_STENCIL_VALUE_MASK
            case 0x0B94: return GLStateManager.ctx().stencilState.getFailOpFront(); // GL_STENCIL_FAIL
            case 0x0B95: return GLStateManager.ctx().stencilState.getZFailOpFront(); // GL_STENCIL_PASS_DEPTH_FAIL
            case 0x0B96: return GLStateManager.ctx().stencilState.getZPassOpFront(); // GL_STENCIL_PASS_DEPTH_PASS
            case 0x0B97: return GLStateManager.ctx().stencilState.getRefFront(); // GL_STENCIL_REF
            case 0x0B98: return GLStateManager.ctx().stencilState.getWriteMaskFront(); // GL_STENCIL_WRITEMASK
            case 0x0B91: return GLStateManager.ctx().stencilState.getClearValue(); // GL_STENCIL_CLEAR_VALUE
            case 0x8800: return GLStateManager.ctx().stencilState.getFuncBack(); // GL_STENCIL_BACK_FUNC
            case 0x8801: return GLStateManager.ctx().stencilState.getFailOpBack(); // GL_STENCIL_BACK_FAIL
            case 0x8802: return GLStateManager.ctx().stencilState.getZFailOpBack(); // GL_STENCIL_BACK_PASS_DEPTH_FAIL
            case 0x8803: return GLStateManager.ctx().stencilState.getZPassOpBack(); // GL_STENCIL_BACK_PASS_DEPTH_PASS
            case 0x8CA3: return GLStateManager.ctx().stencilState.getRefBack(); // GL_STENCIL_BACK_REF
            case 0x8CA4: return GLStateManager.ctx().stencilState.getValueMaskBack(); // GL_STENCIL_BACK_VALUE_MASK
            case 0x8CA5: return GLStateManager.ctx().stencilState.getWriteMaskBack(); // GL_STENCIL_BACK_WRITEMASK
            default:
                return Integer.MIN_VALUE;
        }
    }

    static int getIntegerValue(DirectGlCaptureEntry entry, int pname) {
        // Stencil pnames answer from their own method: this switch is at HotSpot's
        // HugeMethodLimit and the stencil family pushed it over (q-1175). No stencil
        // answer is Integer.MIN_VALUE, so it doubles as the not-a-stencil-pname mark.
        int stencil = stencilIntegerValue(pname);
        if (stencil != Integer.MIN_VALUE) {
            return stencil;
        }
        NativeRasterState raster = NativeRasterState.current();
        NativeTextureBindings textures = NativeTextureBindings.current();
        switch (pname) {
            case 0x0BE1: // GL_BLEND_SRC
            case 0x80C9: return raster.blendSrcRgb(); // GL_BLEND_SRC_RGB
            case 0x0BE0: // GL_BLEND_DST
            case 0x80C8: return raster.blendDstRgb(); // GL_BLEND_DST_RGB
            case 0x80CB: return raster.blendSrcAlpha();
            case 0x80CA: return raster.blendDstAlpha();
            case 0x8009: return raster.blendEquationRgb();
            case 0x883D: return raster.blendEquationAlpha();
            case 0x0B45: return raster.cullFace();
            case 0x0B46: return raster.frontFace();
            case 0x8E4F: return GLStateManager.ctx().provokingVertexMode; // GL_PROVOKING_VERTEX (q-1185)
            case 0x891A: return GLStateManager.ctx().clampVertexColor;    // GL_CLAMP_VERTEX_COLOR
            case 0x891B: return GLStateManager.ctx().clampFragmentColor;  // GL_CLAMP_FRAGMENT_COLOR
            case 0x891C: return GLStateManager.ctx().clampReadColor;      // GL_CLAMP_READ_COLOR

            case 0x8068: // GL_TEXTURE_BINDING_1D
                return textureBindingOrZero(0x0DE0);
            case 0x806A: // GL_TEXTURE_BINDING_3D
                return textureBindingOrZero(0x806F);
            case 0x8514: // GL_TEXTURE_BINDING_CUBE_MAP
                return textureBindingOrZero(0x8513);
            case 0x8CA7: // GL_RENDERBUFFER_BINDING
                return GlsmClientArrayState.current().boundRenderbuffer();
            case 0x8919: // GL_SAMPLER_BINDING - the active unit's bound sampler
                return DirectGlExecutor.EXECUTOR.getInteger(0x8919);
            case 0x8A28: { // GL_UNIFORM_BUFFER_BINDING - the generic binding record
                int bound = GlsmBufferState.current().bound(0x8A11);
                return bound < 0 ? 0 : bound;
            }
            case 0x8F36: { // GL_COPY_READ_BUFFER_BINDING
                int bound = GlsmBufferState.current().bound(0x8F36);
                return bound < 0 ? 0 : bound;
            }
            case 0x8F37: { // GL_COPY_WRITE_BUFFER_BINDING
                int bound = GlsmBufferState.current().bound(0x8F37);
                return bound < 0 ? 0 : bound;
            }
            case 0x8895: // GL_ELEMENT_ARRAY_BUFFER_BINDING - the binding the indexed decode reads
                return GlsmBufferState.current().bound(0x8893);
            case 0x90D6: { // GL_SHADER_STORAGE_BUFFER_BINDING - the generic binding record
                int bound = GlsmBufferState.current().bound(0x90D2);
                return bound < 0 ? 0 : bound;
            }
            case 0x88ED: // GL_PIXEL_PACK_BUFFER_BINDING
                return entry.pixelPackBuffer;
            case 0x88EF: // GL_PIXEL_UNPACK_BUFFER_BINDING
                return PixelUnpackState.current().pixelUnpackBuffer();
            case 0x8894: // GL_ARRAY_BUFFER_BINDING, including a native API resource's opaque identity
                return NativeGeometryBuffer.boundId();
            case 0x8069: { // GL_TEXTURE_BINDING_2D - the name bound to TEXTURE_2D on the active unit
                return textures.texture2d();
            }
            case 0x84E0: // GL_ACTIVE_TEXTURE
                return 0x84C0 + textures.activeUnit();
            case 0x8CA6: // GL_DRAW_FRAMEBUFFER_BINDING / GL_FRAMEBUFFER_BINDING
                return FramebufferBindings.current().drawFramebuffer();
            case 0x8CAA: // GL_READ_FRAMEBUFFER_BINDING
                return FramebufferBindings.current().readFramebuffer();
            case 0x0B33: // GL_LIST_INDEX - the display list being compiled, which the model path keys on
                return Lane2StateMirror.current().register().compilingListId();
            case 0x8B8D: // GL_CURRENT_PROGRAM
                return Lane2StateMirror.current().register().activeProgramId();
            case 0x0BC1: { // GL_ALPHA_TEST_FUNC
                // The mirror is the authority while a backend exists; without one the recorded value is, which is
                // what the attribute stack puts back and what a mod's raw glAlphaFunc reported here.
                Lane2ImmediateRecorder vulkan = DirectGlCaptureEntry.vulkanBackend();
                return vulkan != null ? vulkan.facet$alphaTestFuncGl() : entry.attribAlphaFunc;
            }
            case 0x0BC2: { // GL_ALPHA_TEST_REF - fixed-point like every other integer color/ref query
                Lane2ImmediateRecorder vulkan = DirectGlCaptureEntry.vulkanBackend();
                float reference = vulkan != null ? vulkan.facet$alphaTestReference() : entry.attribAlphaReference;
                return colorToInt(reference);
            }
            case 0x0B50: return DirectGlCaptureEntry.sharedEnabled(0x0B50) ? 1 : 0; // GL_LIGHTING
            case 0x0B60: return DirectGlCaptureEntry.sharedEnabled(0x0B60) ? 1 : 0; // GL_FOG
            case 0x0B71: return DirectGlCaptureEntry.sharedEnabled(0x0B71) ? 1 : 0; // GL_DEPTH_TEST
            case 0x0B72: { // GL_DEPTH_WRITEMASK
                Lane2ImmediateRecorder vulkan = DirectGlCaptureEntry.vulkanBackend();
                boolean mask = vulkan != null ? vulkan.facet$depthWritesLive()
                        : DirectGlCaptureEntry.sharedEnabled(DirectGlCaptureEntry.GL_DEPTH_WRITEMASK_CAP);
                return mask ? 1 : 0;
            }
            case 0x0BD0: return 1; // GL_DITHER - matches the boolean query
            case 0x0BC0: return DirectGlCaptureEntry.sharedEnabled(0x0BC0) ? 1 : 0; // GL_ALPHA_TEST
            case 0x0C11: return DirectGlCaptureEntry.sharedEnabled(0x0C11) ? 1 : 0; // GL_SCISSOR_TEST
            // The delivered frame is RGBA8 colour with D24 depth and no stencil. Mods probe these to pick a format or
            // a shadow path; the old answer was zero for every one of them, which reads as "no colour bits at all".
            // The colour answers describe the frame, so while a non-default chain pair is the current target
            // they are stale for the target actually being drawn into - QUEUE 405 (S6) counts that mismatch
            // (targetFormatBitsAnsweredStale) rather than changing an answer mods pick formats by.
            case 0x0D52: noteBitsAnswer(0x0D52, 8); return 8; // GL_RED_BITS
            case 0x0D53: noteBitsAnswer(0x0D53, 8); return 8; // GL_GREEN_BITS
            case 0x0D54: noteBitsAnswer(0x0D54, 8); return 8; // GL_BLUE_BITS
            case 0x0D55: noteBitsAnswer(0x0D55, 8); return 8; // GL_ALPHA_BITS
            case 0x0D56: return 24; // GL_DEPTH_BITS
            case 0x0D57: return 0; // GL_STENCIL_BITS - this renderer keeps no stencil
            // Display/format probes: the window is double buffered, not stereo, and the delivered frame has no MSAA.
            case 0x0C32: return 1; // GL_DOUBLEBUFFER
            case 0x0C33: return 0; // GL_STEREO
            case 0x80A8: return 0; // GL_SAMPLE_BUFFERS
            case 0x80A9: return 0; // GL_SAMPLES
            case 0x8D57: // GL_MAX_SAMPLES - 0, deliberately (verified for issue #438):
                // renderbufferStorageMultisample records the requested count and never honors
                // it - the sink texture is created single-sample, and every image creation in
                // the tree is VK_SAMPLE_COUNT_1_BIT. The spec minimum of 4 would advertise
                // MSAA this renderer does not serve; the honest answer stays 0, in one story
                // with SAMPLE_BUFFERS/SAMPLES above. If real multisample serving lands, this
                // answer must rise with it.
                return 0;
            case 0x0B40: // GL_POLYGON_MODE - the front face, as GL's scalar query reports it
                return NativeRasterState.current().polygonModeFront();
            case 0x0C40: // GL_RENDER_MODE - no feedback or selection mode is ever entered
                return 0x1C00; // GL_RENDER
            case 0x0D50: // GL_SUBPIXEL_BITS - the 8-bit subpixel precision Vulkan rasterization reports
                return 8;
            case 0x0B54: // GL_SHADE_MODEL - the shaders interpolate the vertex colour, which is GL_SMOOTH
                return 0x1D01;
            case 0x0B52: // GL_LIGHT_MODEL_TWO_SIDE - the shader lights one side of every face
                return 0;
            case 0x0C01: // GL_DRAW_BUFFER - the draw target's current selection
                return DirectGlExecutor.EXECUTOR.getInteger(0x0C01);
            case 0x0C02: // GL_READ_BUFFER - the read target's current selection
                return DirectGlExecutor.EXECUTOR.getInteger(0x0C02);
            case 0x0BA0: // GL_MATRIX_MODE - the stack glMatrixMode selected, as GL reports it
                return Lane2StateMirror.current().matrixMode();
            case 0x0B74: { // GL_DEPTH_FUNC
                // Answered from the mirror: raw glDepthFunc and GlStateManager both feed it, and neither necessarily
                // touches this provider's own record. With no backend the record is the answer, the same one
                // glPushAttrib(GL_DEPTH_BUFFER_BIT) saves and glPopAttrib puts back.
                Lane2ImmediateRecorder vulkan = DirectGlCaptureEntry.vulkanBackend();
                return vulkan != null ? vulkan.facet$depthFuncGl() : entry.attribDepthFunc;
            }
            case 0x0CF0, 0x0CF1, 0x0CF2, 0x0CF3, 0x0CF4, 0x0CF5,
                 0x806B, 0x806C, 0x806D, 0x806E,
                 0x0D00, 0x0D01, 0x0D02, 0x0D03, 0x0D04, 0x0D05:
                // The full PACK_* / UNPACK_* family answered from the one pixel-store record
                // the GLSM, capture and raw hint routes all write.
                return GlsmBufferState.current().pixelStore(pname);
            case 0x0B65: // GL_FOG_MODE
                return ImmediateFogState.current().glMode();
            case 0x0D3B: // GL_MAX_CLIENT_ATTRIB_STACK_DEPTH - the bounded stack the push/pop routes use
                return 16;
            case 0x85B5: // GL_VERTEX_ARRAY_BINDING - the bound vertex-array name is owned by GlsmClientArrayState
                return GlsmClientArrayState.current().boundVertexArray();
            case 0x8CDF: // GL_MAX_COLOR_ATTACHMENTS - the MRT ledger size: a chain target holds a colour image
                // per slot up to DirectGlCaptureEntry.COLOR_ATTACHMENT_SLOTS, and a pass is built with that many attachments
                return DirectGlCaptureEntry.COLOR_ATTACHMENT_SLOTS;
            case 0x8824: // GL_MAX_DRAW_BUFFERS - the same ledger
                return DirectGlCaptureEntry.COLOR_ATTACHMENT_SLOTS;
            case 0x84E8: { // GL_MAX_RENDERBUFFER_SIZE
                Lane2ImmediateRecorder vulkan = DirectGlCaptureEntry.vulkanBackend();
                return vulkan != null ? vulkan.facet$maxTextureSize() : 16384;
            }
            case 0x0D33: { // GL_MAX_TEXTURE_SIZE
                Lane2ImmediateRecorder vulkan = DirectGlCaptureEntry.vulkanBackend();
                return vulkan != null ? vulkan.facet$maxTextureSize() : 16384;
            }
            case 0x8869: // GL_MAX_VERTEX_ATTRIBS
                return 16;
            case 0x8DFB: // GL_MAX_VERTEX_UNIFORM_VECTORS - a quarter of the component count
                return 1024;
            case 0x8DFD: // GL_MAX_FRAGMENT_UNIFORM_VECTORS
                return 1024;
            case 0x821B: // GL_MAJOR_VERSION
                // Kept consistent with the version string this provider advertises; a capability claim has to be
                // one story (see GlContextTerms and the monolith's measured note on the 4.4 support test).
                return GlContextTerms.current().major();
            case 0x821C: // GL_MINOR_VERSION
                return GlContextTerms.current().minor();
            case 0x9126: { // GL_CONTEXT_PROFILE_MASK
                // Every latched terms value is 3.3 and makes its profile claim (core or
                // compatibility bit - issue #438); the MIN_VALUE fallthrough is retained only
                // as a guard against a future terms value that claims nothing.
                int mask = GlContextTerms.current().profileMask();
                return mask >= 0 ? mask : Integer.MIN_VALUE;
            }
            case 0x935C: // GL_CLIP_ORIGIN - the clip control ledger, the state actually in force
                return org.soutalab.facet.vulkan.ClipControlState.current().origin();
            case 0x935D: // GL_CLIP_DEPTH_MODE
                return org.soutalab.facet.vulkan.ClipControlState.current().depthMode();
            case 0x821D: // GL_NUM_EXTENSIONS - the whitelist the capabilities flags claim;
                // naming nothing here rebuilt those flags false (item 19, 2026-12-11)
                return DirectGlCaptureEntry.advertisedExtensions().size();
            case 0x8F38: // GL_MAX_IMAGE_UNITS - the served count, not the binding ledger size
                return DirectGlCaptureEntry.IMAGE_UNITS_SERVED;
            case 0x84FF: // GL_MAX_TEXTURE_MAX_ANISOTROPY - the published device cap
                // (GlAnisotropyCap): the created device's limit when it carries the
                // samplerAnisotropy feature, 1 before any device publishes or without it.
                // Issue #437's draft answered a flat 1 ("the sampler path does not filter
                // anisotropically"); BH-32 has since wired the atlas sampler to the
                // mirror's resolved anisotropy, so the cap is the honest answer here.
                return GlAnisotropyCap.maxTextureMaxAnisotropyInt();
            case 0x8872: // GL_MAX_TEXTURE_IMAGE_UNITS - the per-stage count the binding ledger backs
                return DirectGlCaptureEntry.TEXTURE_UNITS_PER_STAGE;
            case 0x8B4C: // GL_MAX_VERTEX_TEXTURE_IMAGE_UNITS - the pipeline binds vertex-stage samplers too
                return DirectGlCaptureEntry.TEXTURE_UNITS_PER_STAGE;
            case 0x8F39: // GL_MAX_COMBINED_IMAGE_UNITS_AND_FRAGMENT_OUTPUTS - served image units
                // plus writable fragment outputs (issue #438: this pname is not a texture count)
                return DirectGlCaptureEntry.COMBINED_IMAGE_UNITS_AND_FRAGMENT_OUTPUTS;
            case 0x8B4D: // GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS as LWJGL2 names it (GL20's constant is 35661)
                return DirectGlCaptureEntry.TEXTURE_UNITS_COMBINED;
            // The scalar compute limits: the device values the snapshot publishes. The indexed
            // pair (WORK_GROUP_COUNT 0x91BE / WORK_GROUP_SIZE 0x91BF) is answered per index by
            // getIntegerIndexed, never here - a scalar read of a three-component pname has no
            // honest single component to give.
            case 0x90EB: // GL_MAX_COMPUTE_WORK_GROUP_INVOCATIONS
            case 0x8262: // GL_MAX_COMPUTE_SHARED_MEMORY_SIZE
            case 0x91BB: // GL_MAX_COMPUTE_UNIFORM_BLOCKS
            case 0x91BC: // GL_MAX_COMPUTE_TEXTURE_IMAGE_UNITS
            case 0x91BD: // GL_MAX_COMPUTE_IMAGE_UNIFORMS
            case 0x90DB: // GL_MAX_COMPUTE_SHADER_STORAGE_BLOCKS
                return GlComputeLimits.answer(pname, 0);
            default:
                if (GLStateManager.isEnableCap(pname)) {
                    return DirectGlCaptureEntry.sharedEnabled(pname) ? 1 : 0;
                }
                return Integer.MIN_VALUE;
        }
    }

    /** The texture bound to {@code target} on the active unit, or 0 when the binding record holds none. */
    private static int textureBindingOrZero(int target) {
        int bound = NativeTextureBindings.current().boundTexture(target);
        return bound < 0 ? 0 : bound;
    }

    /** Whether {@link #getInts} answers {@code pname} as a vector without a scalar slot. */
    private static boolean isVectorIntegerPname(int pname) {
        return switch (pname) {
            case 0x0BA2, 0x0C10, 0x0C23, 0x0B40, 0x0D3A,
                 0x0B12, 0x846D, 0x0B22, 0x846E, 0x0B70, 0x8005, 0x0C22 -> true;
            default -> false;
        };
    }

    static void getInts(DirectGlCaptureEntry entry, int pname, long out) {
        if (out == 0L) {
            return;
        }
        int value;
        switch (pname) {
            case 0x0D3A: { // GL_MAX_VIEWPORT_DIMS - the device's viewport limits, both components
                MemoryUtil.memPutInt(out, org.soutalab.facet.vulkan.GlDeviceLimits.maxViewportWidth());
                MemoryUtil.memPutInt(out + 4, org.soutalab.facet.vulkan.GlDeviceLimits.maxViewportHeight());
                return;
            }
            case 0x0BA2: // GL_VIEWPORT
                MemoryUtil.memPutInt(out, FramebufferViewportState.current().x());
                MemoryUtil.memPutInt(out + 4, FramebufferViewportState.current().y());
                MemoryUtil.memPutInt(out + 8, FramebufferViewportState.current().width());
                MemoryUtil.memPutInt(out + 12, FramebufferViewportState.current().height());
                return;
            case 0x0C23: { // GL_COLOR_WRITEMASK - four integers, R,G,B,A
                int mask = NativeRasterState.current().colorMask();
                for (int i = 0; i < 4; i++) {
                    MemoryUtil.memPutInt(out + (long) i * 4L, (mask >>> i) & 1);
                }
                return;
            }
            case 0x0C10: // GL_SCISSOR_BOX - independent of the viewport, even when scissor is disabled
                MemoryUtil.memPutInt(out, NativeRasterState.current().scissorX());
                MemoryUtil.memPutInt(out + 4, NativeRasterState.current().scissorY());
                MemoryUtil.memPutInt(out + 8, NativeRasterState.current().scissorWidth());
                MemoryUtil.memPutInt(out + 12, NativeRasterState.current().scissorHeight());
                return;
            case 0x0B40: // GL_POLYGON_MODE - both faces, as GL reports the two-component vector
                MemoryUtil.memPutInt(out, NativeRasterState.current().polygonModeFront());
                MemoryUtil.memPutInt(out + 4, NativeRasterState.current().polygonModeBack());
                return;
            case 0x0B22: // GL_LINE_WIDTH_RANGE
            case 0x846E: // GL_ALIASED_LINE_WIDTH_RANGE
                MemoryUtil.memPutInt(out, roundToInt(lineWidthRangeMin()));
                MemoryUtil.memPutInt(out + 4, roundToInt(lineWidthRangeMax()));
                return;
            case 0x0B12: // GL_POINT_SIZE_RANGE
            case 0x846D: // GL_ALIASED_POINT_SIZE_RANGE
                MemoryUtil.memPutInt(out, roundToInt(pointSizeRangeMin()));
                MemoryUtil.memPutInt(out + 4, roundToInt(pointSizeRangeMax()));
                return;
            case 0x0B70: // GL_DEPTH_RANGE - the tracked near/far pair
                MemoryUtil.memPutInt(out, roundToInt((float) GLStateManager.ctx().viewportState.depthRangeNear));
                MemoryUtil.memPutInt(out + 4, roundToInt((float) GLStateManager.ctx().viewportState.depthRangeFar));
                return;
            case 0x8005: { // GL_BLEND_COLOR - four fixed-point channels
                MemoryUtil.memPutInt(out, colorToInt(GLStateManager.ctx().blendState.getBlendColorR()));
                MemoryUtil.memPutInt(out + 4, colorToInt(GLStateManager.ctx().blendState.getBlendColorG()));
                MemoryUtil.memPutInt(out + 8, colorToInt(GLStateManager.ctx().blendState.getBlendColorB()));
                MemoryUtil.memPutInt(out + 12, colorToInt(GLStateManager.ctx().blendState.getBlendColorA()));
                return;
            }
            case 0x0C22: { // GL_COLOR_CLEAR_VALUE - four fixed-point channels
                float[] clear = facet$mainClearValueScratch();
                for (int i = 0; i < 4; i++) MemoryUtil.memPutInt(out + (long) i * 4L, colorToInt(clear[i]));
                return;
            }
            case 0x8872: // GL_MAX_TEXTURE_IMAGE_UNITS
                value = DirectGlCaptureEntry.TEXTURE_UNITS_PER_STAGE;
                break;
            case 0x8F38: // GL_MAX_IMAGE_UNITS
                value = DirectGlCaptureEntry.IMAGE_UNITS_SERVED;
                break;
            case 0x0B33: // GL_LIST_INDEX - the list glNewList opened, 0 when none is open
                value = Lane2StateMirror.current().register().compilingListId();
                break;
            case 0x0B30: // GL_LIST_MODE - GL_COMPILE (0x1300) or GL_COMPILE_AND_EXECUTE (0x1301); 0 when none is open
                value = Lane2StateMirror.current().register().compilingListId() == 0 ? 0
                        : DisplayListManager.isCompileAndExecute() ? 0x1301 : 0x1300;
                break;
            default:
                value = getIntegerValue(entry, pname);
                if (value == Integer.MIN_VALUE) {
                    value = 0;
                }
        }
        DirectGlCaptureEntry.noteTextureUnitAnswer(pname, value);
        DirectGlCaptureEntry.noteImageUnitAnswer(pname, value);
        MemoryUtil.memPutInt(out, value);
    }

    static void getLongs(DirectGlCaptureEntry entry, int pname, long out) {
        if (out != 0L) {
            MemoryUtil.memPutLong(out, 0L);
        }
    }

    static void getFloats(DirectGlCaptureEntry entry, GlFn fn, int pname, long out) {
        routeFloats(entry, pname, out, "glGetDoublev".equals(fn.name));
    }

    /**
     * Answers a float query with the number of components its pname has.
     * <p>
     * One float was written for every pname before this, which left the rest of the caller's buffer uninitialised: a
     * sixteen-float matrix read produced one zero and fifteen words of whatever the allocation held, and every
     * transform built from it was garbage. Matrices read the renderer's live state mirror (identity only before a
     * backend exists); scalar and vector queries write exactly the number of components implied by their pname.
     */
    static void routeFloats(DirectGlCaptureEntry entry, int pname, long out, boolean asDouble) {
        ImmediateFogState fog = ImmediateFogState.current();
        if (out != 0L && pname >= 0x0B62 && pname <= 0x0B66) {
            if (pname == 0x0B66) {
                float[] color = fog.getFogColor();
                for (int i = 0; i < 4; i++) putFloatOrDouble(out, i, i == 3 ? fog.colorAlpha() : color[i], asDouble);
            } else {
                float value = pname == 0x0B62 ? fog.getFogDensity() : pname == 0x0B63 ? fog.getFogStart()
                        : pname == 0x0B64 ? fog.getFogEnd() : fog.glMode();
                putFloatOrDouble(out, 0, value, asDouble);
            }
            return;
        }

        if (out == 0L) {
            return;
        }
        if (PixelStoreState.isKnownPname(pname)) {
            putFloatOrDouble(out, 0, GlsmBufferState.current().pixelStore(pname), asDouble);
            return;
        }
        NativeRasterState raster = NativeRasterState.current();
        switch (pname) {
            case 0x8038: { // GL_POLYGON_OFFSET_FACTOR
                putFloatOrDouble(out, 0, raster.polygonOffsetFactor(), asDouble);
                return;
            }
            case 0x2A00: { // GL_POLYGON_OFFSET_UNITS
                putFloatOrDouble(out, 0, raster.polygonOffsetUnits(), asDouble);
                return;
            }
            case 0x0BA2: { // GL_VIEWPORT
                putFloatOrDouble(out, 0, FramebufferViewportState.current().x(), asDouble);
                putFloatOrDouble(out, 1, FramebufferViewportState.current().y(), asDouble);
                putFloatOrDouble(out, 2, FramebufferViewportState.current().width(), asDouble);
                putFloatOrDouble(out, 3, FramebufferViewportState.current().height(), asDouble);
                return;
            }
            case 0x0C10: { // GL_SCISSOR_BOX
                putFloatOrDouble(out, 0, raster.scissorX(), asDouble);
                putFloatOrDouble(out, 1, raster.scissorY(), asDouble);
                putFloatOrDouble(out, 2, raster.scissorWidth(), asDouble);
                putFloatOrDouble(out, 3, raster.scissorHeight(), asDouble);
                return;
            }
            case 0x0C23: { // GL_COLOR_WRITEMASK, as glGetFloatv reports the four channels
                int mask = raster.colorMask();
                for (int i = 0; i < 4; i++) {
                    putFloatOrDouble(out, i, ((mask >>> i) & 1), asDouble);
                }
                return;
            }
            case 0x0B72: { // GL_DEPTH_WRITEMASK, the same boolean state through the float query
                Lane2ImmediateRecorder vulkan = DirectGlCaptureEntry.vulkanBackend();
                boolean mask = vulkan != null ? vulkan.facet$depthWritesLive() : entry.attribDepthWrites;
                putFloatOrDouble(out, 0, mask ? 1.0f : 0.0f, asDouble);
                return;
            }
            case 0x0C22: { // GL_COLOR_CLEAR_VALUE
                float[] clearScratch = facet$mainClearValueScratch();
                for (int i = 0; i < 4; i++) {
                    putFloatOrDouble(out, i, clearScratch[i], asDouble);
                }
                return;
            }
            case 0x0B73: { // GL_DEPTH_CLEAR_VALUE
                putFloatOrDouble(out, 0, (float) FramebufferClearState.current().depth(), asDouble);
                return;
            }
            case 0x0B91: { // GL_STENCIL_CLEAR_VALUE, from the same ledger the int query reads
                putFloatOrDouble(out, 0, GLStateManager.ctx().stencilState.getClearValue(), asDouble);
                return;
            }
            case 0x0BC1: { // GL_ALPHA_TEST_FUNC, as a float as glGetFloatv reports enums
                Lane2ImmediateRecorder vulkan = DirectGlCaptureEntry.vulkanBackend();
                float func = vulkan != null ? vulkan.facet$alphaTestFuncGl() : entry.attribAlphaFunc;
                putFloatOrDouble(out, 0, func, asDouble);
                return;
            }
            case 0x0BC2: { // GL_ALPHA_TEST_REF
                Lane2ImmediateRecorder vulkan = DirectGlCaptureEntry.vulkanBackend();
                float reference = vulkan != null ? vulkan.facet$alphaTestReference() : entry.attribAlphaReference;
                putFloatOrDouble(out, 0, reference, asDouble);
                return;
            }
            case 0x0BA6: // GL_MODELVIEW_MATRIX
            case 0x0BA7: // GL_PROJECTION_MATRIX
            case 0x0BA8: // GL_TEXTURE_MATRIX
                // The renderer's own mirror when it has one. Vanilla reads the terrain's projection and model-view
                // through exactly this call (ActiveRenderInfo.updateRenderInfo -> GlStateManager.getFloat), and it
                // builds the frustum the chunk traversal culls with from the same two reads (ClippingHelperImpl). An
                // identity here therefore does two things at once: every section but the camera's own is culled, and
                // the surviving geometry is drawn with clip coordinates equal to camera-relative world coordinates.
                float[] mirrored = mirroredMatrix(pname);
                if (pname == 0x0BA7 && mirrored != null
                        && org.soutalab.facet.vulkan.ClipControlState.current().depthMode()
                                == org.soutalab.facet.vulkan.ClipControlState.ZERO_TO_ONE) {
                    // R-287 bundle 3 discriminator: what projection a guest
                    // actually reads back under ReversedZ.
                    org.soutalab.facet.vulkan.R287DepthCensus.noteProjRead(mirrored);
                }
                for (int i = 0; i < 16; i++) {
                    putFloatOrDouble(out, i, mirrored != null ? mirrored[i] : (i % 5 == 0 ? 1.0f : 0.0f), asDouble);
                }
                return;
            case 0x0B00: // GL_CURRENT_COLOR
                putFloatOrDouble(out, 0, GlsmImmediateState.current().red(), asDouble);
                putFloatOrDouble(out, 1, GlsmImmediateState.current().green(), asDouble);
                putFloatOrDouble(out, 2, GlsmImmediateState.current().blue(), asDouble);
                putFloatOrDouble(out, 3, GlsmImmediateState.current().alpha(), asDouble);
                return;
            case 0x0B70: { // GL_DEPTH_RANGE - the recorded range, the ledger GLSMQueries answers from
                putFloatOrDouble(out, 0, (float) GLStateManager.ctx().viewportState.depthRangeNear, asDouble);
                putFloatOrDouble(out, 1, (float) GLStateManager.ctx().viewportState.depthRangeFar, asDouble);
                return;
            }
            case 0x0B21: // GL_LINE_WIDTH
                putFloatOrDouble(out, 0, GlsmImmediateState.current().lineWidth(), asDouble);
                return;
            case 0x0B11: // GL_POINT_SIZE
                putFloatOrDouble(out, 0, GlsmImmediateState.current().pointSize(), asDouble);
                return;
            case 0x8005: { // GL_BLEND_COLOR - the recorded constant colour (GLSMBlend records every glBlendColor)
                putFloatOrDouble(out, 0, GLStateManager.ctx().blendState.getBlendColorR(), asDouble);
                putFloatOrDouble(out, 1, GLStateManager.ctx().blendState.getBlendColorG(), asDouble);
                putFloatOrDouble(out, 2, GLStateManager.ctx().blendState.getBlendColorB(), asDouble);
                putFloatOrDouble(out, 3, GLStateManager.ctx().blendState.getBlendColorA(), asDouble);
                return;
            }
            case 0x8459: { // GL_CURRENT_SECONDARY_COLOR - the tracked secondary colour, in all four components
                // The state lives in the GLSM context (glSecondaryColor's only record); the descriptor table
                // declares this pname a four-component float vector, like GL_CURRENT_COLOR.
                putFloatOrDouble(out, 0, GLStateManager.ctx().secondaryColor.getRed(), asDouble);
                putFloatOrDouble(out, 1, GLStateManager.ctx().secondaryColor.getGreen(), asDouble);
                putFloatOrDouble(out, 2, GLStateManager.ctx().secondaryColor.getBlue(), asDouble);
                putFloatOrDouble(out, 3, GLStateManager.ctx().secondaryColor.getAlpha(), asDouble);
                return;
            }
            case 0x84FF: // GL_MAX_TEXTURE_MAX_ANISOTROPY - the float spelling of the int answer,
                // from the same published cap so the two spellings cannot disagree
                putFloatOrDouble(out, 0, GlAnisotropyCap.maxTextureMaxAnisotropy(), asDouble);
                return;
            case 0x0B53: { // GL_LIGHT_MODEL_AMBIENT - the ambient the shader lighting uses
                Lane2ImmediateRecorder vulkan = DirectGlCaptureEntry.vulkanBackend();
                float[] ambient = vulkan == null ? GlsmImmediateState.current().lightAmbientDefault() : vulkan.facet$lightAmbient();
                for (int i = 0; i < 4; i++) {
                    putFloatOrDouble(out, i, ambient != null && i < ambient.length ? ambient[i] : 0.0f, asDouble);
                }
                return;
            }
            case 0x0B12: // GL_POINT_SIZE_RANGE - the device's effective range (R-239 A-6 supply)
                putFloatOrDouble(out, 0, pointSizeRangeMin(), asDouble);
                putFloatOrDouble(out, 1, pointSizeRangeMax(), asDouble);
                return;
            case 0x0B13: // GL_POINT_SIZE_GRANULARITY - the device's step between point sizes
                putFloatOrDouble(out, 0, pointSizeGranularity(), asDouble);
                return;
            case 0x0B23: // GL_LINE_WIDTH_GRANULARITY
                putFloatOrDouble(out, 0, 1.0f, asDouble);
                return;
            case 0x0B22: // GL_LINE_WIDTH_RANGE - two values, not the point size
                putFloatOrDouble(out, 0, lineWidthRangeMin(), asDouble);
                putFloatOrDouble(out, 1, lineWidthRangeMax(), asDouble);
                return;
            case 0x0D3A: { // GL_MAX_VIEWPORT_DIMS - the float spelling of the int answer
                putFloatOrDouble(out, 0, org.soutalab.facet.vulkan.GlDeviceLimits.maxViewportWidth(), asDouble);
                putFloatOrDouble(out, 1, org.soutalab.facet.vulkan.GlDeviceLimits.maxViewportHeight(), asDouble);
                return;
            }
            case 0x846D: // GL_ALIASED_POINT_SIZE_RANGE - the same effective range as the smooth spelling
                putFloatOrDouble(out, 0, pointSizeRangeMin(), asDouble);
                putFloatOrDouble(out, 1, pointSizeRangeMax(), asDouble);
                return;
            case 0x8129: // GL_POINT_DISTANCE_ATTENUATION - GL's initial value, in all three components
                putFloatOrDouble(out, 0, 1.0f, asDouble);
                putFloatOrDouble(out, 1, 0.0f, asDouble);
                putFloatOrDouble(out, 2, 0.0f, asDouble);
                return;
            case 0x846E: // GL_ALIASED_LINE_WIDTH_RANGE - the device's range, not the width currently set
                putFloatOrDouble(out, 0, lineWidthRangeMin(), asDouble);
                putFloatOrDouble(out, 1, lineWidthRangeMax(), asDouble);
                return;
            case 0x0B02: { // GL_CURRENT_NORMAL - the FFP owner's current normal (glNormal's only seat)
                org.joml.Vector3f normal = ShaderManager.getCurrentNormal();
                putFloatOrDouble(out, 0, normal.x, asDouble);
                putFloatOrDouble(out, 1, normal.y, asDouble);
                putFloatOrDouble(out, 2, normal.z, asDouble);
                return;
            }
            case 0x0B03: { // GL_CURRENT_TEXTURE_COORDS - the FFP owner's current texcoord (unit 0 seat)
                org.joml.Vector4f texCoord = ShaderManager.getCurrentTexCoord();
                putFloatOrDouble(out, 0, texCoord.x, asDouble);
                putFloatOrDouble(out, 1, texCoord.y, asDouble);
                putFloatOrDouble(out, 2, texCoord.z, asDouble);
                putFloatOrDouble(out, 3, texCoord.w, asDouble);
                return;
            }
            case 0x0B01: // GL_CURRENT_INDEX - the tracked current colour index (glIndex* seat)
                putFloatOrDouble(out, 0, GLStateManager.ctx().currentIndex, asDouble);
                return;
            case 0x8451: // GL_CURRENT_FOG_COORDINATE - the tracked fog coordinate (glFogCoord* seat)
                putFloatOrDouble(out, 0, GLStateManager.ctx().currentFogCoordinate, asDouble);
                return;
            // The raster family: glRasterPos is guard-refused in this converter (GLSMDraws), so the
            // raster state can never leave GL's initial values; the answers below are those initials,
            // in every component - the default's single component left the rest of the buffer stale.
            case 0x0B04: // GL_CURRENT_RASTER_COLOR - GL's initial (1,1,1,1)
                putFloatOrDouble(out, 0, 1.0f, asDouble);
                putFloatOrDouble(out, 1, 1.0f, asDouble);
                putFloatOrDouble(out, 2, 1.0f, asDouble);
                putFloatOrDouble(out, 3, 1.0f, asDouble);
                return;
            case 0x0B06: // GL_CURRENT_RASTER_TEXTURE_COORDS - GL's initial (0,0,0,1)
            case 0x845F: // GL_CURRENT_RASTER_SECONDARY_COLOR - the spec's initial value, in all four components
                // OpenGL Compatibility Profile spec Table 23.13 initial value; glRasterPos is refused, so the
                // raster secondary colour can never move off (0, 0, 0, 1).

                putFloatOrDouble(out, 0, 0.0f, asDouble);
                putFloatOrDouble(out, 1, 0.0f, asDouble);
                putFloatOrDouble(out, 2, 0.0f, asDouble);
                putFloatOrDouble(out, 3, 1.0f, asDouble);
                return;
            case 0x0B07: // GL_CURRENT_RASTER_POSITION - GL's initial (0,0,0,1)
                putFloatOrDouble(out, 0, 0.0f, asDouble);
                putFloatOrDouble(out, 1, 0.0f, asDouble);
                putFloatOrDouble(out, 2, 0.0f, asDouble);
                putFloatOrDouble(out, 3, 1.0f, asDouble);
                return;
            // The evaluator grid domains: no glMapGrid / glEvalCoord writer exists in this tree, so
            // the domains hold GL's initial values for their whole life.
            case 0x0DD0: // GL_MAP1_GRID_DOMAIN - GL's initial (0,1)
                putFloatOrDouble(out, 0, 0.0f, asDouble);
                putFloatOrDouble(out, 1, 1.0f, asDouble);
                return;
            case 0x0DD2: // GL_MAP2_GRID_DOMAIN - GL's initial (0,1,0,1)
                putFloatOrDouble(out, 0, 0.0f, asDouble);
                putFloatOrDouble(out, 1, 1.0f, asDouble);
                putFloatOrDouble(out, 2, 0.0f, asDouble);
                putFloatOrDouble(out, 3, 1.0f, asDouble);
                return;
            default:
                putFloatOrDouble(out, 0, 0.0f, asDouble);
        }
    }

    /**
     * The matrix the renderer's mirror holds for a GL matrix pname, or null when no mirror is published.
     * <p>
     * The provider is the only thing that can answer these reads, and answering the identity is not a neutral choice -
     * it is a culling frustum and a camera transform. The backend publishes what its own hooks observed, so the two
     * agree on what the frame's matrices are.
     */
    private static float[] mirroredMatrix(int pname) {
        Lane2ImmediateRecorder vulkan = DirectGlCaptureEntry.vulkanBackend();
        if (vulkan == null) {
            return null;
        }
        // Peeked, not copied: the caller writes the sixteen values out at once, and vanilla asks per entity.
        switch (pname) {
            case 0x0BA6:
                return vulkan.facet$peekMirroredMatrix(org.soutalab.facet.vulkan.lane2.Lane2ImmediateState.MATRIX_MODE_MODELVIEW);
            case 0x0BA7:
                return vulkan.facet$peekMirroredMatrix(org.soutalab.facet.vulkan.lane2.Lane2ImmediateState.MATRIX_MODE_PROJECTION);
            case 0x0BA8:
                return vulkan.facet$peekMirroredMatrix(org.soutalab.facet.vulkan.lane2.Lane2ImmediateState.MATRIX_MODE_TEXTURE);
            default:
                return null;
        }
    }

    private static void putFloatOrDouble(long out, int index, float value, boolean asDouble) {
        if (asDouble) {
            MemoryUtil.memPutDouble(out + (long) index * 8L, value);
        } else {
            MemoryUtil.memPutFloat(out + (long) index * 4L, value);
        }
    }

    /** {@return the effective minimum of the published line-width range, matching GLSM and the state tracker. */
    private static float lineWidthRangeMin() {
        return org.soutalab.facet.vulkan.GlDeviceLimits.lineWidthMin();
    }

    /** {@return the effective maximum of the published line-width range, matching GLSM and the state tracker. */
    private static float lineWidthRangeMax() {
        return org.soutalab.facet.vulkan.GlDeviceLimits.lineWidthMax();
    }

    /** {@return the min of the point-size range the queries answer}: the device's effective range, or 1.0 before a backend exists. */
    private static float pointSizeRangeMin() {
        Lane2ImmediateRecorder vulkan = DirectGlCaptureEntry.vulkanBackend();
        return vulkan != null ? vulkan.facet$pointSizeRangeMin() : 1.0f;
    }

    /** {@return the max of the point-size range the queries answer}: the device's effective range, or 1.0 before a backend exists. */
    private static float pointSizeRangeMax() {
        Lane2ImmediateRecorder vulkan = DirectGlCaptureEntry.vulkanBackend();
        return vulkan != null ? vulkan.facet$pointSizeRangeMax() : 1.0f;
    }

    /** {@return the point-size granularity the query answers}: the device's step, or 1.0 before a backend exists. */
    private static float pointSizeGranularity() {
        Lane2ImmediateRecorder vulkan = DirectGlCaptureEntry.vulkanBackend();
        return vulkan != null ? vulkan.facet$pointSizeGranularity() : 1.0f;
    }

    /**
     * Hands one framebuffer bit-count answer to the format census (QUEUE 405, S6): the answer is this
     * provider's flat value for the delivered frame, and the backend counts it when the current target's
     * pair class carries different bits. Without a Vulkan backend there is no pair class to disagree
     * with, so nothing is counted.
     */
    private static void noteBitsAnswer(int pname, int answeredBits) {
        Lane2ImmediateRecorder vulkan = DirectGlCaptureEntry.vulkanBackend();
        if (vulkan != null) {
            vulkan.facet$noteTargetFormatBitsAnswer(pname, answeredBits);
        }
    }

    static void routeBooleans(DirectGlCaptureEntry entry, int pname, long out) {
        if (out == 0L) {
            return;
        }
        if (PixelStoreState.isKnownPname(pname)) {
            MemoryUtil.memPutByte(out, (byte) (GlsmBufferState.current().pixelStore(pname) != 0 ? 1 : 0));
            return;
        }
        // The query used to write a single false byte and nothing else, whatever was asked. Callers that save and restore
        // GL state read the whole vector: glColorMask(true,true,true,true) is recorded here, and the readback answered
        // [0,85,85,85] because only the first byte was written and it was false (#388).
        switch (pname) {
            case 0x0C23: { // GL_COLOR_WRITEMASK
                int mask = NativeRasterState.current().colorMask();
                for (int i = 0; i < 4; i++) {
                    MemoryUtil.memPutByte(out + i, (byte) (((mask >>> i) & 1) != 0 ? 1 : 0));
                }
                return;
            }
            case 0x0B72: { // GL_DEPTH_WRITEMASK
                // GL's default is enabled. The mirror is the authority: glDepthMask goes through the hint to the backend
                // and never reaches this provider's enable record.
                Lane2ImmediateRecorder vulkan = DirectGlCaptureEntry.vulkanBackend();
                boolean mask = vulkan != null ? vulkan.facet$depthWritesLive() : DirectGlCaptureEntry.sharedEnabled(DirectGlCaptureEntry.GL_DEPTH_WRITEMASK_CAP);
                MemoryUtil.memPutByte(out, (byte) (mask ? 1 : 0));
                return;
            }
            case 0x0BD0: { // GL_DITHER
                // GL's default is enabled and dithering has no effect in this renderer, so the answer stays true.
                MemoryUtil.memPutByte(out, (byte) 1);
                return;
            }
            case 0x0BE2: // GL_BLEND
                MemoryUtil.memPutByte(out, (byte) (DirectGlCaptureEntry.sharedEnabled(0x0BE2) ? 1 : 0));
                return;
            case 0x0B90: // GL_STENCIL_TEST
                MemoryUtil.memPutByte(out, (byte) (DirectGlCaptureEntry.sharedEnabled(0x0B90) ? 1 : 0));
                return;
            case 0x0B71: // GL_DEPTH_TEST
                MemoryUtil.memPutByte(out, (byte) (DirectGlCaptureEntry.sharedEnabled(0x0B71) ? 1 : 0));
                return;
            case 0x0C11: // GL_SCISSOR_TEST
                MemoryUtil.memPutByte(out, (byte) (DirectGlCaptureEntry.sharedEnabled(0x0C11) ? 1 : 0));
                return;
            case 0x8037: // GL_POLYGON_OFFSET_FILL
                MemoryUtil.memPutByte(out, (byte) (DirectGlCaptureEntry.sharedEnabled(0x8037) ? 1 : 0));
                return;
            case 0x2A02: // GL_POLYGON_OFFSET_LINE (#1822, the fill enable's siblings)
                MemoryUtil.memPutByte(out, (byte) (DirectGlCaptureEntry.sharedEnabled(0x2A02) ? 1 : 0));
                return;
            case 0x2A01: // GL_POLYGON_OFFSET_POINT
                MemoryUtil.memPutByte(out, (byte) (DirectGlCaptureEntry.sharedEnabled(0x2A01) ? 1 : 0));
                return;
            case 0x0B44: // GL_CULL_FACE
                MemoryUtil.memPutByte(out, (byte) (DirectGlCaptureEntry.sharedEnabled(0x0B44) ? 1 : 0));
                return;
            case 0x0B50: // GL_LIGHTING
                MemoryUtil.memPutByte(out, (byte) (DirectGlCaptureEntry.sharedEnabled(0x0B50) ? 1 : 0));
                return;
            case 0x0B60: // GL_FOG
                MemoryUtil.memPutByte(out, (byte) (DirectGlCaptureEntry.sharedEnabled(0x0B60) ? 1 : 0));
                return;
            case 0x0BC0: // GL_ALPHA_TEST
                MemoryUtil.memPutByte(out, (byte) (DirectGlCaptureEntry.sharedEnabled(0x0BC0) ? 1 : 0));
                return;
            case 0x0DE1: // GL_TEXTURE_2D
                MemoryUtil.memPutByte(out, (byte) (DirectGlCaptureEntry.sharedEnabled(0x0DE1) ? 1 : 0));
                return;
            default:
                if (GLStateManager.isEnableCap(pname)) {
                    MemoryUtil.memPutByte(out,
                            (byte) (DirectGlCaptureEntry.sharedEnabled(pname) ? 1 : 0));
                    return;
                }
                // A query this provider has no record for: the spec says the value is undefined, and writing false over
                // the caller's whole destination would destroy whatever it had laid out next. One byte stays, as before.
                MemoryUtil.memPutByte(out, (byte) 0);
        }
    }
}
