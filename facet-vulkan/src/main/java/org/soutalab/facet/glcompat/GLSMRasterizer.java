package org.soutalab.facet.glcompat;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.soutalab.facet.glcompat.DisplayListManager;
import org.soutalab.facet.glcompat.stacks.BooleanStateStack;
import org.soutalab.facet.glcompat.stacks.LineStateStack;
import org.soutalab.facet.glcompat.stacks.PointStateStack;
import org.soutalab.facet.glcompat.stacks.PolygonStateStack;
import org.soutalab.facet.glcompat.stacks.ScissorStateStack;
import org.soutalab.facet.glcompat.stacks.ViewPortStateStack;
import org.soutalab.facet.glcompat.states.ClipPlaneState;
import java.nio.ByteBuffer;
import org.soutalab.facet.glcompat.DisplayListManager.RecordMode;
import org.soutalab.facet.glcompat.stacks.IntegerStateStack;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;

import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import static org.soutalab.facet.glcompat.GLStateManager.BYPASS_CACHE;
import static org.soutalab.facet.glcompat.GLStateManager.beforeUncapturedStateChange;
import static org.soutalab.facet.glcompat.GLStateManager.MAX_CLIP_PLANES;
import static org.soutalab.facet.glcompat.GLStateManager.ctx;
import static org.soutalab.facet.glcompat.GLStateManager.rejectExitCapture;
import static org.soutalab.facet.glcompat.GLStateManager.hintShift;
import static org.soutalab.facet.glcompat.GLStateManager.isCachingEnabled;
import static org.soutalab.facet.glcompat.GLStateManager.isDriverHint;
import static org.soutalab.facet.glcompat.GLStateManager.isHintMode;
import static org.soutalab.facet.glcompat.GLStateManager.lineWidthMax;
import static org.soutalab.facet.glcompat.GLStateManager.lineWidthMin;
import static org.soutalab.facet.glcompat.GLStateManager.mod;
import static org.soutalab.facet.glcompat.GLStateManager.pointParameter;
import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;
import static org.soutalab.facet.glcompat.GLSMDraws.guardUnsupportedFFP;

public final class GLSMRasterizer {

    private GLSMRasterizer() {}

    public static void glPointParameterf(int pname, float param) {
        pointParameter(pname, param, 0.0f, 0.0f);
    }

    public static void glPointParameteri(int pname, int param) {
        pointParameter(pname, param, 0.0f, 0.0f);
    }

    public static void glPointParameter(int pname, FloatBuffer params) {
        final int pos = params.position();
        final boolean attenuation = pname == GL14.GL_POINT_DISTANCE_ATTENUATION;
        pointParameter(pname, params.get(pos), attenuation ? params.get(pos + 1) : 0.0f, attenuation ? params.get(pos + 2) : 0.0f);
    }

    public static void glPointParameter(int pname, IntBuffer params) {
        final int pos = params.position();
        final boolean attenuation = pname == GL14.GL_POINT_DISTANCE_ATTENUATION;
        pointParameter(pname, params.get(pos), attenuation ? params.get(pos + 1) : 0.0f, attenuation ? params.get(pos + 2) : 0.0f);
    }

    public static void glShadeModel(int mode) {
        final RecordMode recordMode = DisplayListManager.getRecordMode();
        if (recordMode != RecordMode.NONE) {
            DisplayListManager.recordShadeModel(mode);
            if (recordMode == RecordMode.COMPILE) {
                return;
            }
        }
        // GL defines only GL_FLAT and GL_SMOOTH; anything else is GL_INVALID_ENUM and
        // leaves the shade model unchanged instead of being recorded and answered back
        // by the GL_SHADE_MODEL query. Recorded display-list calls re-enter here on
        // replay, so a refused mode stays refused there too.
        if (mode != GL11.GL_FLAT && mode != GL11.GL_SMOOTH) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        ctx().exitCapture.write(ExitStateCapture.SHADE_MODEL);
        final boolean caching = isCachingEnabled();
        final int oldValue = ctx().shadeModelState.getValue();
        final boolean needsUpdate = BYPASS_CACHE || !caching || oldValue != mode;

        if (needsUpdate) {
            if (caching) {
                mod(ctx().shadeModelState).setValue(mode);
            }
        }
    }

    public static void glViewport(int x, int y, int width, int height) {
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordViewport(x, y, width, height);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!isValidViewport(width, height)) {
            EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
            return;
        }
        beforeUncapturedStateChange();
        EXECUTOR.viewport(x, y, width, height);
        org.soutalab.facet.vulkan.FramebufferViewportState.current().set(x, y, width, height);
        if (isCachingEnabled()) {
            mod(ctx().viewportState).setViewPort(x, y, width, height);
        }
    }

    /** {@return whether the width and height are legal viewport dimensions}. */
    public static boolean isValidViewport(int width, int height) {
        return width >= 0 && height >= 0;
    }

    public static void glLineWidth(float width) {
        rejectExitCapture();
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordLineWidth(width);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!isPositiveFinite(width)) {
            EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
            return;
        }
        final boolean caching = isCachingEnabled();
        if (BYPASS_CACHE || !caching || ctx().lineState.getWidth() != width) {
            if (caching) {
                mod(ctx().lineState).setWidth(width);
            }
            EXECUTOR.lineWidth(Math.max(lineWidthMin, Math.min(lineWidthMax, width)));
        }
        final org.soutalab.facet.vulkan.GlsmImmediateState immediate =
                org.soutalab.facet.vulkan.GlsmImmediateState.current();
        if (immediate.lineWidth() != width) {
            immediate.lineWidth(width);
        }
    }

    public static void glCullFace(int mode) {
        ctx().exitCapture.write(ExitStateCapture.CULL_FACE);
        final RecordMode recordMode = DisplayListManager.getRecordMode();
        if (recordMode != RecordMode.NONE) {
            DisplayListManager.recordCullFace(mode);
            if (recordMode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!isValidCullFace(mode)) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        final boolean caching = isCachingEnabled();
        if (BYPASS_CACHE || !caching || ctx().polygonState.getCullFaceMode() != mode) {
            if (caching) {
                mod(ctx().polygonState).setCullFaceMode(mode);
            }
            EXECUTOR.cullFace(mode);
        }
    }

    /** {@return whether the mode is a face {@code glCullFace} accepts}. */
    public static boolean isValidCullFace(int mode) {
        return mode == GL11.GL_FRONT || mode == GL11.GL_BACK || mode == GL11.GL_FRONT_AND_BACK;
    }

    public static void glFrontFace(int mode) {
        ctx().exitCapture.write(ExitStateCapture.FRONT_FACE);
        final RecordMode recordMode = DisplayListManager.getRecordMode();
        if (recordMode != RecordMode.NONE) {
            DisplayListManager.recordFrontFace(mode);
            if (recordMode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!isValidFrontFace(mode)) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        final boolean caching = isCachingEnabled();
        if (BYPASS_CACHE || !caching || ctx().polygonState.getFrontFace() != mode) {
            if (caching) {
                mod(ctx().polygonState).setFrontFace(mode);
            }
            EXECUTOR.frontFace(mode);
        }
    }

    /** {@return whether the mode is a winding {@code glFrontFace} accepts}. */
    public static boolean isValidFrontFace(int mode) {
        return mode == GL11.GL_CW || mode == GL11.GL_CCW;
    }

    public static void glHint(int target, int hint) {
        rejectExitCapture();
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordHint(target, hint);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        final int shift = hintShift(target);
        final boolean tracked = shift >= 0 && isHintMode(hint);
        if (tracked) {
            final IntegerStateStack hints = ctx().hintState;
            final int code = hint == GL11.GL_FASTEST ? 1 : hint == GL11.GL_NICEST ? 2 : 0;
            final int packed = hints.getValue() & ~(3 << shift) | code << shift;
            if (packed != hints.getValue()) mod(hints).setValue(packed);
        }
        // The removed targets (perspective correction, point smooth, fog, generate mipmap) would raise
        // GL_INVALID_ENUM on the core profile; a value the driver rejects is still forwarded so it reports
        // the error instead of the call being dropped.
        if (!isDriverHint(target) || !isHintMode(hint)) {
            EXECUTOR.hint(target, hint);
        }
    }

    public static void glLineStipple(int factor, short pattern) {
        rejectExitCapture();
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordLineStipple(factor, pattern);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        // GL rejects a repeat factor outside [1,256] with
        // GL_INVALID_VALUE; it does not clamp. Recording above still
        // comes first, so compile-only records the call silently and the
        // refusal (and its error) lands on replay, while
        // compile-and-execute refuses at once and again on replay. A
        // refused call moves nothing: neither the recorded pair (which
        // GL_LINE_STIPPLE_REPEAT/PATTERN answer from and the stipple
        // uniform packs) nor its executor-tracker mirror for the
        // bypass-cache query route.
        if (factor < 1 || factor > 256) {
            EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
            return;
        }
        mod(ctx().lineState).setStippleFactor(factor);
        mod(ctx().lineState).setStipplePattern(pattern);
        EXECUTOR.lineStipple(factor, pattern);
    }

    public static void glPointSize(float size) {
        rejectExitCapture();
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordPointSize(size);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!isPositiveFinite(size)) {
            EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
            return;
        }
        final boolean caching = isCachingEnabled();
        if (BYPASS_CACHE || !caching || ctx().pointState.getSize() != size) {
            if (caching) {
                mod(ctx().pointState).setSize(size);
            }
            EXECUTOR.pointSize(size);
        }
        final org.soutalab.facet.vulkan.GlsmImmediateState immediate =
                org.soutalab.facet.vulkan.GlsmImmediateState.current();
        if (immediate.pointSize() != size) {
            immediate.pointSize(size);
        }
    }

    private static boolean isPositiveFinite(float value) {
        return Float.isFinite(value) && value > 0.0f;
    }

    public static void glPolygonMode(int face, int polygonMode) {
        rejectExitCapture();
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordPolygonMode(face, polygonMode);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        // GL defines only GL_FRONT, GL_BACK and GL_FRONT_AND_BACK as faces and only
        // GL_POINT, GL_LINE and GL_FILL as modes; anything else is GL_INVALID_ENUM
        // and leaves both recorded modes unchanged. Without this the else branch
        // below treated an undefined face as GL_FRONT_AND_BACK and an undefined
        // mode was recorded, answered back by GL_POLYGON_MODE, written to the
        // Lane 2 ledger and forwarded, while the DirectGl tracker refused it.
        // Recorded display-list calls re-enter here on replay, so a refused call
        // stays refused there too. The refusal still records GL_INVALID_ENUM:
        // returning silently would make glGetError report GL_NO_ERROR for an
        // undefined face/mode, where the tracker this front forwards to
        // records 0x0500 for the same call. No cache, ledger or executor state
        // moves, in either cache mode, because the guard sits before all three.
        if ((face != GL11.GL_FRONT && face != GL11.GL_BACK && face != GL11.GL_FRONT_AND_BACK)
                || (polygonMode != GL11.GL_POINT && polygonMode != GL11.GL_LINE
                        && polygonMode != GL11.GL_FILL)) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        // Track front/back separately in cache (Mesa compat semantics), but always issue GL_FRONT_AND_BACK to the driver (core profile constraint).
        final boolean caching = isCachingEnabled();
        final boolean needsUpdate;
        if (face == GL11.GL_FRONT) {
            needsUpdate = BYPASS_CACHE || !caching || ctx().polygonState.getFrontMode() != polygonMode;
            if (caching && needsUpdate) mod(ctx().polygonState).setFrontMode(polygonMode);
        } else if (face == GL11.GL_BACK) {
            needsUpdate = BYPASS_CACHE || !caching || ctx().polygonState.getBackMode() != polygonMode;
            if (caching && needsUpdate) mod(ctx().polygonState).setBackMode(polygonMode);
        } else { // GL_FRONT_AND_BACK
            needsUpdate = BYPASS_CACHE || !caching || ctx().polygonState.getFrontMode() != polygonMode || ctx().polygonState.getBackMode() != polygonMode;
            if (caching && needsUpdate) {
                mod(ctx().polygonState).setFrontMode(polygonMode);
                mod(ctx().polygonState).setBackMode(polygonMode);
            }
        }
        // Lane 2 ledger dual-write (#1822), unconditional and face-exact: the executor forward
        // below collapses to GL_FRONT_AND_BACK and is skipped on a GLSM cache hit, either of
        // which would leave the ledger Lane 2 captures from diverged from the cache.
        org.soutalab.facet.vulkan.NativeRasterState.current().polygonMode(face, polygonMode);
        if (needsUpdate) {
            beforeUncapturedStateChange();
            EXECUTOR.polygonMode(face, polygonMode);
        }
    }

    public static void glPolygonOffset(float factor, float units) {
        ctx().exitCapture.write(ExitStateCapture.OFFSET_VALUES);
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordPolygonOffset(factor, units);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        final boolean caching = isCachingEnabled();
        if (BYPASS_CACHE || !caching || ctx().polygonState.getOffsetFactor() != factor || ctx().polygonState.getOffsetUnits() != units) {
            if (caching) {
                mod(ctx().polygonState).setOffsetFactor(factor);
                mod(ctx().polygonState).setOffsetUnits(units);
            }
            EXECUTOR.polygonOffset(factor, units);
        }
    }

    public static void glScissor(int x, int y, int width, int height) {
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordScissor(x, y, width, height);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!isValidScissor(width, height)) {
            EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
            return;
        }
        beforeUncapturedStateChange();
        EXECUTOR.scissor(x, y, width, height);
        if (isCachingEnabled()) {
            mod(ctx().scissorState).setScissor(x, y, width, height);
        }
        // Keep the raw-query/Lane 2 scissor ledger in step on replay and on the
        // manage paths that reach this front without the raw Native helper. The
        // call counter is owned by the raw route (noteScissorCall) and is not
        // advanced here.
        org.soutalab.facet.vulkan.NativeRasterState.current()
                .scissor(x, y, width, height);
    }

    /** {@return whether the width and height are legal scissor dimensions}. */
    public static boolean isValidScissor(int width, int height) {
        return width >= 0 && height >= 0;
    }

    public static void glClipPlane(int plane, DoubleBuffer equation) {
        rejectExitCapture();
        // Record first, then validate, the GLSMDepthStencilAlpha convention:
        // a GL_COMPILE-only call records the command and reports no error,
        // replay re-enters here and records the refusal there, and
        // GL_COMPILE_AND_EXECUTE records it at once and again on replay.
        // Only the components present are read (absolute, so the caller's
        // position never moves); a buffer short of the four equation
        // components records NaN in the missing slots, so the recorded call
        // refuses again on replay instead of throwing
        // IndexOutOfBoundsException from the recording or executing read.
        final int present = equation == null ? 0 : Math.min(4, equation.remaining());
        final int pos = equation == null ? 0 : equation.position();
        final double a = present > 0 ? equation.get(pos) : Double.NaN;
        final double b = present > 1 ? equation.get(pos + 1) : Double.NaN;
        final double c = present > 2 ? equation.get(pos + 2) : Double.NaN;
        final double d = present > 3 ? equation.get(pos + 3) : Double.NaN;
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordClipPlane(plane, a, b, c, d);
            if (mode == RecordMode.COMPILE) return;
        }
        // GL defines only GL_CLIP_PLANE0..GL_CLIP_PLANE0+MAX_CLIP_PLANES-1;
        // anything else is GL_INVALID_ENUM. The plane is checked before the
        // equation, so an undefined plane with a short or non-finite
        // equation still records the enum error. Returning silently (the
        // old shape) made glGetError report GL_NO_ERROR for a refused call.
        final int index = plane - GL11.GL_CLIP_PLANE0;
        if (index < 0 || index >= MAX_CLIP_PLANES) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        // A short equation, or a component that is not finite as the float
        // the eye-plane store keeps (NaN, an infinity, or a finite double
        // past the float range), is GL_INVALID_VALUE and installs nothing:
        // the old read threw on a short buffer and poisoned the stored
        // plane and the generation with a non-finite equation. No state,
        // saved slot or generation moves on either refusal, because both
        // guards sit before beforeModify and the generation bump.
        if (present < 4 || !isFiniteEquation(a, b, c, d)) {
            EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
            return;
        }
        beforeUncapturedStateChange();
        ctx().clipPlaneState.beforeModify();
        ctx().clipPlaneState.setPlane(index, a, b, c, d, ctx().modelViewMatrix);
        ctx().clipPlaneGeneration++;
    }

    private static boolean isFiniteEquation(double a, double b, double c, double d) {
        return Float.isFinite((float) a) && Float.isFinite((float) b)
                && Float.isFinite((float) c) && Float.isFinite((float) d);
    }

    public static void glGetClipPlane(int plane, DoubleBuffer equation) {
        rejectExitCapture();
        // A getter is an immediate query, not a display-list command: a
        // refused getter records its error unconditionally, including
        // during GL_COMPILE, and writes nothing to the caller's buffer.
        // The plane is checked before the buffer, matching the setter.
        final int index = plane - GL11.GL_CLIP_PLANE0;
        if (index < 0 || index >= MAX_CLIP_PLANES) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        if (equation == null || equation.remaining() < 4) {
            EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
            return;
        }
        ctx().clipPlaneState.getEyePlane(index, equation);
    }

    public static void enableScissorTest() {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordEnable(GL11.GL_SCISSOR_TEST);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            ctx().scissorTest.enable();
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.mirrorCapability(GL11.GL_SCISSOR_TEST, true);
        }

    public static void disableScissorTest() {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordDisable(GL11.GL_SCISSOR_TEST);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            ctx().scissorTest.disable();
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.mirrorCapability(GL11.GL_SCISSOR_TEST, false);
        }

    public static void enableCull() {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordEnable(GL11.GL_CULL_FACE);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            ctx().cullState.enable();
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.mirrorCapability(GL11.GL_CULL_FACE, true);
        }

    public static void disableCull() {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordDisable(GL11.GL_CULL_FACE);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            ctx().cullState.disable();
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.mirrorCapability(GL11.GL_CULL_FACE, false);
        }

    public static void glPolygonOffsetClamp(float factor, float units, float clamp) {
            if (clamp == 0.0f) {
                glPolygonOffset(factor, units);
                return;
            }
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordPolygonOffsetClamp(factor, units, clamp);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            ctx().exitCapture.write(ExitStateCapture.OFFSET_VALUES);
            final boolean caching = isCachingEnabled();
            if (BYPASS_CACHE || !caching || ctx().polygonState.getOffsetFactor() != factor || ctx().polygonState.getOffsetUnits() != units || ctx().polygonState.getOffsetClamp() != clamp) {
                if (caching) {
                    mod(ctx().polygonState).setOffsetFactor(factor);
                    mod(ctx().polygonState).setOffsetUnits(units);
                    mod(ctx().polygonState).setOffsetClamp(clamp);
                }
                EXECUTOR.polygonOffsetClamp(factor, units, clamp);
            }
        }

    public static boolean anyClipPlaneEnabled() {
            return ctx().clipPlaneEnabledMask != 0;
        }

    public static boolean anyClipPlaneEnabled(GLContextState glCtx) {
        return glCtx.clipPlaneEnabledMask != 0;
    }

    public static boolean clipEmulationActive() {
        return RenderSystem.isClipDistanceEmulated() && anyClipPlaneEnabled();
    }

    public static void glSampleCoverage(float value, boolean invert) {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordSampleCoverage(value, invert);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            // GL clamps the coverage value into [0,1] rather than erroring, so
            // clamp once here: this seat's recorded pair and the executor
            // tracker's mirror of it are what the GL_SAMPLE_COVERAGE_VALUE
            // queries answer from (cached and bypass-cache), so storing the
            // raw value made the query report a coverage GL never held.
            // NaN cannot be clamped into order, so the whole call is refused
            // with GL_INVALID_VALUE and neither the value nor the invert flag
            // moves. Validation sits after display-list recording and before
            // beforeUncapturedStateChange(), so a refused call bumps no
            // batch-state generation, compile-only records silently, and
            // replay (which re-enters here) records the error again.
            if (Float.isNaN(value)) {
                EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
                return;
            }
            final float clamped = Math.max(0.0f, Math.min(1.0f, value));
            beforeUncapturedStateChange();
            final GLContextState glCtx = ctx();
            glCtx.sampleCoverageValue = clamped;
            glCtx.sampleCoverageInvert = invert;
            EXECUTOR.sampleCoverage(clamped, invert);
        }

    // Tessellation / sample-shading seats (e192). No seat and no raw route
    // existed, so raw GL40/GL41 calls fell into the counted fallback and the
    // state queries had nothing to answer from. Recording is the honest form
    // here (not a guard: the calls are legal state setters); tessellation
    // pipeline consumption is the successor seat.
    public static void glPatchParameteri(int pname, int value) {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordPatchParameteri(pname, value);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            // GL_PATCH_VERTICES is the only integer patch pname; anything
            // else is GL_INVALID_ENUM, and a non-positive vertex count is
            // GL_INVALID_VALUE. Either refusal records its error and leaves
            // the recorded value unchanged instead of being dropped
            // silently, which would make glGetError report GL_NO_ERROR.
            // Validation sits before beforeUncapturedStateChange(), so a
            // refused call moves no state and does not bump the batch-state
            // generation. Recorded display-list calls re-enter here on
            // replay, so a refused call stays refused there too:
            // compile-only records silently, compile-and-execute errors at
            // once, and replay records the error again. A count above
            // GL_MAX_PATCH_VERTICES is not refused yet: no route answers
            // that limit query, so there is no honest bound to check
            // against (successor seat).
            if (pname != 0x8E72) {
                EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
                return;
            }
            if (value <= 0) {
                EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
                return;
            }
            beforeUncapturedStateChange();
            ctx().patchVertices = value;
        }

    public static void glPatchParameterfv(int pname, FloatBuffer values) {
            if (values == null) return;
            final float[] read = new float[Math.min(values.remaining(), 4)];
            values.get(values.position(), read);
            glPatchParameterfv(pname, read);
        }

    public static void glPatchParameterfv(int pname, float[] values) {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordPatchParameterfv(pname, java.nio.FloatBuffer.wrap(values));
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            // GL_PATCH_DEFAULT_OUTER_LEVEL and GL_PATCH_DEFAULT_INNER_LEVEL
            // are the only float patch pnames; anything else is
            // GL_INVALID_ENUM. The refusal records its error and leaves
            // both recorded level arrays unchanged instead of being
            // dropped silently. Validation sits before
            // beforeUncapturedStateChange(), so a refused call moves no
            // state and does not bump the batch-state generation.
            // Recorded display-list calls re-enter here on replay, so a
            // refused call stays refused there too: compile-only records
            // silently, compile-and-execute errors at once, and replay
            // records the error again.
            if (pname != 0x8E74 && pname != 0x8E75) {
                EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
                return;
            }
            beforeUncapturedStateChange();
            final GLContextState glCtx = ctx();
            if (pname == 0x8E74) {          // GL_PATCH_DEFAULT_OUTER_LEVEL (4 floats)
                System.arraycopy(values, 0, glCtx.patchDefaultOuterLevel, 0,
                        Math.min(values.length, 4));
            } else if (pname == 0x8E75) {   // GL_PATCH_DEFAULT_INNER_LEVEL (2 floats)
                System.arraycopy(values, 0, glCtx.patchDefaultInnerLevel, 0,
                        Math.min(values.length, 2));
            }
        }

    public static void glMinSampleShading(float value) {
            // A non-finite rate is refused whole, before display-list recording:
            // the [0,1] clamp below passes NaN straight through, and a recorded
            // NaN would poison the seat again on replay.
            if (!Float.isFinite(value)) {
                return;
            }
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordMinSampleShading(value);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            beforeUncapturedStateChange();
            // GL clamps the rate into [0,1] rather than erroring.
            ctx().minSampleShadingValue = Math.max(0.0f, Math.min(1.0f, value));
        }

    public static void glPrimitiveBoundingBox(float minX, float minY, float minZ, float minW,
            float maxX, float maxY, float maxZ, float maxW) {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordPrimitiveBoundingBox(minX, minY, minZ, minW, maxX, maxY, maxZ, maxW);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            beforeUncapturedStateChange();
            final float[] box = ctx().primitiveBoundingBox;
            box[0] = minX; box[1] = minY; box[2] = minZ; box[3] = minW;
            box[4] = maxX; box[5] = maxY; box[6] = maxZ; box[7] = maxW;
        }

    public static void glProvokingVertex(int mode) {
            final RecordMode recordMode = DisplayListManager.getRecordMode();
            if (recordMode != RecordMode.NONE) {
                DisplayListManager.recordProvokingVertex(mode);
                if (recordMode == RecordMode.COMPILE) {
                    return;
                }
            }
            // GL defines only GL_FIRST_VERTEX_CONVENTION and
            // GL_LAST_VERTEX_CONVENTION; anything else is GL_INVALID_ENUM and
            // leaves the recorded mode unchanged. The refusal still records
            // GL_INVALID_ENUM: dropping it silently would make glGetError
            // report GL_NO_ERROR for an undefined mode. Validation sits
            // before beforeUncapturedStateChange(), so a refused call moves
            // no state and does not bump the batch-state generation.
            // Recorded display-list calls re-enter here on replay, so a
            // refused call stays refused there too: compile-only records
            // silently, compile-and-execute errors at once, and replay
            // records the error again. The sink still renders with Vulkan's
            // FIRST convention (quad rotation compensates, see
            // QuadConverter); pipeline consumption via
            // VK_EXT_provoking_vertex is the successor seat.
            if (mode != 0x8E4D && mode != 0x8E4E) {
                EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
                return;
            }
            beforeUncapturedStateChange();
            ctx().provokingVertexMode = mode;
            EXECUTOR.provokingVertex(mode);
        }

    public static void glClampColor(int target, int mode) {
            final RecordMode recordMode = DisplayListManager.getRecordMode();
            if (recordMode != RecordMode.NONE) {
                DisplayListManager.recordClampColor(target, mode);
                if (recordMode == RecordMode.COMPILE) {
                    return;
                }
            }
            // GL defines only GL_CLAMP_VERTEX_COLOR, GL_CLAMP_FRAGMENT_COLOR
            // and GL_CLAMP_READ_COLOR as targets and only GL_TRUE, GL_FALSE
            // and GL_FIXED_ONLY as clamp modes; anything else is
            // GL_INVALID_ENUM and leaves every recorded mode unchanged
            // instead of being stored and answered back by the clamp
            // queries. The refusal still records GL_INVALID_ENUM: returning
            // silently would make glGetError report GL_NO_ERROR for an
            // undefined target/mode. Both enums are validated before
            // beforeUncapturedStateChange(), so a refused call moves no
            // state and does not bump the batch-state generation (an
            // undefined target with a valid mode used to bump it before
            // the switch refused it). Recorded display-list calls re-enter
            // here on replay, so a refused call stays refused there too:
            // compile-only records silently, compile-and-execute errors at
            // once, and replay records the error again.
            if ((target != 0x891A && target != 0x891B && target != 0x891C)
                    || (mode != 0 && mode != 1 && mode != 0x891D)) {
                EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
                return;
            }
            beforeUncapturedStateChange();
            final GLContextState glCtx = ctx();
            switch (target) {
                case 0x891A -> glCtx.clampVertexColor = mode;   // GL_CLAMP_VERTEX_COLOR
                case 0x891B -> glCtx.clampFragmentColor = mode; // GL_CLAMP_FRAGMENT_COLOR
                case 0x891C -> glCtx.clampReadColor = mode;     // GL_CLAMP_READ_COLOR
                default -> { return; }
            }
            EXECUTOR.clampColor(target, mode);
        }

    public static void glPolygonStipple(ByteBuffer pattern) {
            guardUnsupportedFFP("glPolygonStipple", "glPolygonStipple is not available in GL 3.3 core profile.");
        }

    public static IntegerStateStack getShadeModelState() {
            return ctx().shadeModelState;
        }

    public static BooleanStateStack getScissorTest() {
            return ctx().scissorTest;
        }

    public static BooleanStateStack getCullState() {
            return ctx().cullState;
        }

    public static BooleanStateStack getDitherState() {
            return ctx().ditherState;
        }

    public static BooleanStateStack getLineSmoothState() {
            return ctx().lineSmoothState;
        }

    public static BooleanStateStack getLineStippleState() {
            return ctx().lineStippleState;
        }

    public static BooleanStateStack getPointSmoothState() {
            return ctx().pointSmoothState;
        }

    public static BooleanStateStack getPolygonSmoothState() {
            return ctx().polygonSmoothState;
        }

    public static BooleanStateStack getPolygonStippleState() {
            return ctx().polygonStippleState;
        }

    public static BooleanStateStack getMultisampleState() {
            return ctx().multisampleState;
        }

    public static BooleanStateStack getSampleAlphaToCoverageState() {
            return ctx().sampleAlphaToCoverageState;
        }

    public static BooleanStateStack getSampleAlphaToOneState() {
            return ctx().sampleAlphaToOneState;
        }

    public static BooleanStateStack getSampleCoverageState() {
            return ctx().sampleCoverageState;
        }

    public static BooleanStateStack getPolygonOffsetPointState() {
            return ctx().polygonOffsetPointState;
        }

    public static BooleanStateStack getPolygonOffsetLineState() {
            return ctx().polygonOffsetLineState;
        }

    public static BooleanStateStack getPolygonOffsetFillState() {
            return ctx().polygonOffsetFillState;
        }

    public static LineStateStack getLineState() {
            return ctx().lineState;
        }

    public static PointStateStack getPointState() {
            return ctx().pointState;
        }

    public static IntegerStateStack getHintState() {
            return ctx().hintState;
        }

    public static BooleanStateStack getPointSpriteState() {
            return ctx().pointSpriteState;
        }

    public static BooleanStateStack getEdgeFlagState() {
            return ctx().edgeFlagState;
        }

    public static PolygonStateStack getPolygonState() {
            return ctx().polygonState;
        }

    public static BooleanStateStack getAutoNormalState() {
            return ctx().autoNormalState;
        }

    public static BooleanStateStack getMap1Color4State() {
            return ctx().map1Color4State;
        }

    public static BooleanStateStack getMap1IndexState() {
            return ctx().map1IndexState;
        }

    public static BooleanStateStack getMap1NormalState() {
            return ctx().map1NormalState;
        }

    public static BooleanStateStack getMap1TextureCoord1State() {
            return ctx().map1TextureCoord1State;
        }

    public static BooleanStateStack getMap1TextureCoord2State() {
            return ctx().map1TextureCoord2State;
        }

    public static BooleanStateStack getMap1TextureCoord3State() {
            return ctx().map1TextureCoord3State;
        }

    public static BooleanStateStack getMap1TextureCoord4State() {
            return ctx().map1TextureCoord4State;
        }

    public static BooleanStateStack getMap1Vertex3State() {
            return ctx().map1Vertex3State;
        }

    public static BooleanStateStack getMap1Vertex4State() {
            return ctx().map1Vertex4State;
        }

    public static BooleanStateStack getMap2Color4State() {
            return ctx().map2Color4State;
        }

    public static BooleanStateStack getMap2IndexState() {
            return ctx().map2IndexState;
        }

    public static BooleanStateStack getMap2NormalState() {
            return ctx().map2NormalState;
        }

    public static BooleanStateStack getMap2TextureCoord1State() {
            return ctx().map2TextureCoord1State;
        }

    public static BooleanStateStack getMap2TextureCoord2State() {
            return ctx().map2TextureCoord2State;
        }

    public static BooleanStateStack getMap2TextureCoord3State() {
            return ctx().map2TextureCoord3State;
        }

    public static BooleanStateStack getMap2TextureCoord4State() {
            return ctx().map2TextureCoord4State;
        }

    public static BooleanStateStack getMap2Vertex3State() {
            return ctx().map2Vertex3State;
        }

    public static BooleanStateStack getMap2Vertex4State() {
            return ctx().map2Vertex4State;
        }

    public static BooleanStateStack[] getClipPlaneStates() {
            return ctx().clipPlaneStates;
        }

    public static ClipPlaneState getClipPlaneState() {
            return ctx().clipPlaneState;
        }

    public static ViewPortStateStack getViewportState() {
            return ctx().viewportState;
        }

    public static ScissorStateStack getScissorState() {
            return ctx().scissorState;
        }
}
