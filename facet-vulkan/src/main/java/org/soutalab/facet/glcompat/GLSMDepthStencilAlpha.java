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
import org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry;
import org.soutalab.facet.glcompat.stacks.AlphaStateStack;
import org.soutalab.facet.glcompat.stacks.BooleanStateStack;
import org.soutalab.facet.glcompat.stacks.DepthStateStack;
import org.soutalab.facet.glcompat.stacks.StencilStateStack;
import org.soutalab.facet.glcompat.states.AlphaState;
import org.soutalab.facet.glcompat.DisplayListManager.RecordMode;
import org.soutalab.facet.glcompat.hooks.DeferredAlphaHandler;
import org.soutalab.facet.glcompat.hooks.DeferredDepthColorHandler;
import org.soutalab.facet.glcompat.hooks.GLSMConfig;
import org.soutalab.facet.glcompat.hooks.GLSMHooks;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;

import static org.soutalab.facet.glcompat.GLStateManager.BYPASS_CACHE;
import static org.soutalab.facet.glcompat.GLStateManager.beforeUncapturedStateChange;
import static org.soutalab.facet.glcompat.GLStateManager.ctx;
import static org.soutalab.facet.glcompat.GLStateManager.rejectExitCapture;
import static org.soutalab.facet.glcompat.GLStateManager.isCachingEnabled;
import static org.soutalab.facet.glcompat.GLStateManager.mod;
import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;

public final class GLSMDepthStencilAlpha {

    private GLSMDepthStencilAlpha() {}

    // GL defines eight comparison functions, GL_NEVER..GL_ALWAYS, for the depth,
    // alpha and stencil tests; anything else is GL_INVALID_ENUM and leaves the
    // recorded function (and, for stencil/alpha, its ref/mask/reference) unchanged.
    public static boolean isComparisonFunc(int func) {
        return func >= GL11.GL_NEVER && func <= GL11.GL_ALWAYS;
    }

    // GL defines eight stencil actions for glStencilOp/glStencilOpSeparate;
    // anything else is GL_INVALID_ENUM and leaves every recorded action
    // unchanged. The DirectGl tracker already refuses these, but this seat
    // recorded them first, so the GL_STENCIL_FAIL / pass queries answered a
    // refused action back and the Lane 2 ledger carried it (mapped to
    // GL_KEEP at capture) while the executor kept the old actions.
    private static boolean isStencilOp(int op) {
        return switch (op) {
            case GL11.GL_ZERO, GL11.GL_KEEP, GL11.GL_REPLACE, GL11.GL_INCR,
                    GL14.GL_INCR_WRAP, GL11.GL_DECR, GL14.GL_DECR_WRAP,
                    GL11.GL_INVERT -> true;
            default -> false;
        };
    }

    // GL defines three faces for the Separate stencil setters, GL_FRONT,
    // GL_BACK and GL_FRONT_AND_BACK; anything else is GL_INVALID_ENUM and
    // leaves both faces unchanged. The DirectGl tracker already refuses
    // these, but the Separate setters below dual-write the Lane 2 ledger
    // unconditionally and the ledger reads an undefined face as
    // front-and-back, so a refused call moved both ledger faces (and its
    // version) while the cache and executor kept the old state.
    private static boolean isStencilFace(int face) {
        return face == GL11.GL_FRONT || face == GL11.GL_BACK
                || face == GL11.GL_FRONT_AND_BACK;
    }

    // A refused undefined enum still records GL_INVALID_ENUM: returning
    // silently would make glGetError report GL_NO_ERROR, where the DirectGl
    // tracker this front forwards to records 0x0500 for the same call. Every
    // guard below sits after display-list recording (a COMPILE-only call
    // returns before it and records nothing; a recorded call re-enters here
    // on replay and is refused, with the error, there) and before the cache,
    // the Lane 2 ledger and the executor, so no state moves in either cache
    // mode.
    private static void recordInvalidEnum() {
        EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
    }

    private static boolean areStencilOps(int fail, int zfail, int zpass) {
        return isStencilOp(fail) && isStencilOp(zfail) && isStencilOp(zpass);
    }

    // GL clamps the clear depth, the alpha reference and both depth-range
    // ends to [0, 1] before recording them. These setters recorded the raw
    // value instead (only the FramebufferClearState ledger clamped the
    // clear depth), so an out-of-range call left the query answering a
    // value the clear never used, and NaN -- which no clamp orders --
    // poisoned the recorded state outright. Clamp once here, refuse NaN
    // with GL_INVALID_VALUE (the glSampleCoverage shape; recording stays
    // first, so compile-only is silent and replay records the error), and
    // every mirror (cache, ledger, executor, deferred handler) sees the
    // same value. glDepthRange below still refuses NaN silently: it has no
    // display-list record yet, so an error there would fire at compile
    // time; it joins this shape with its recording seat.
    private static double clamp01(double value) {
        return Math.max(0.0D, Math.min(1.0D, value));
    }

    private static float clamp01(float value) {
        return Math.max(0.0F, Math.min(1.0F, value));
    }

    public static void glDepthFunc(int func) {
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordDepthFunc(func);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        // Recorded display-list calls re-enter here on replay, so a refused
        // function stays refused there too.
        if (!isComparisonFunc(func)) {
            recordInvalidEnum();
            return;
        }
        ctx().exitCapture.write(ExitStateCapture.DEPTH_FUNC);
        final boolean caching = isCachingEnabled();
        if (BYPASS_CACHE || !caching || func != ctx().depthState.getFunc()) {
            if (caching) mod(ctx().depthState).setFunc(func);
            EXECUTOR.depthFunc(func);
        }
    }

    public static void glDepthMask(boolean mask) {
        // The deferred entity overlay replay keeps depth writes off for every caller, including a
        // layer that asks for them itself or a mod subclass that overrides the layer.
        if (mask && GLSMConfig.forceDepthMaskOff) {
            mask = false;
        }
        ctx().exitCapture.writeDepthColor(ExitStateCapture.DEPTH_MASK);
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordDepthMask(mask);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        final DeferredDepthColorHandler dch = GLSMHooks.depthColorHandler;
        if (dch != null && dch.isDepthColorLocked()) {
            ctx().depthState.beforeModify();
            dch.deferDepthEnable(mask);
            return;
        }
        final boolean caching = isCachingEnabled();
        if (BYPASS_CACHE || !caching || mask != ctx().depthState.isMaskEnabled()) {
            if (caching) mod(ctx().depthState).setMaskEnabled(mask);
        }
        // Publish the requested mask even when the GLSM cache already matches: a raw
        // direct-capture call can arrive inside a Lane 3 excursion whose tracker seeded
        // an older register value, and the excursion exit publishes that tracker. The
        // fallback query record must follow replay execution too (COMPILE returned above).
        org.soutalab.facet.vulkan.FacetBackend backend =
                org.soutalab.facet.vulkan.FacetBackends.current();
        if (backend != null) {
            backend.setDepthMask(mask);
        }
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            org.soutalab.facet.vulkan.lane2.RenderStateTable.current().setDepthWriteEnabled(mask);
        }
        DirectGlCaptureEntry.noteDepthMask(mask);
        EXECUTOR.depthMask(mask);
    }

    public static void glClearDepth(double depth) {
        rejectExitCapture();
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordClearDepth(depth);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (Double.isNaN(depth)) {
            EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
            return;
        }
        final double clamped = clamp01(depth);
        org.soutalab.facet.vulkan.FramebufferClearState.current()
                .clearDepth(clamped);
        if (isCachingEnabled()) mod(ctx().depthState).setClearValue(clamped);
        EXECUTOR.clearDepth(clamped);
    }

    public static void glAlphaFunc(int function, float reference) {
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordAlphaFunc(function, reference);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!isComparisonFunc(function)) {
            recordInvalidEnum();
            return;
        }
        if (Float.isNaN(reference)) {
            EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
            return;
        }
        reference = clamp01(reference);
        ctx().exitCapture.writeAlpha();
        final DeferredAlphaHandler ah = GLSMHooks.alphaHandler;
        if (ah != null && ah.isAlphaTestLocked()) {
            ctx().alphaState.beforeModify();
            ah.deferAlphaFunc(function, reference);
            return;
        }
        if (isCachingEnabled()
            && (function != ctx().alphaState.getFunction() || Float.compare(reference, ctx().alphaState.getReference()) != 0)) {
            mod(ctx().alphaState);
            ctx().alphaState.setFunction(function);
            ctx().alphaState.setReference(reference);
            ctx().fragmentGeneration++;
        }
    }

    public static void glStencilFunc(int func, int ref, int mask) {
        rejectExitCapture();
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordStencilFunc(func, ref, mask);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!isComparisonFunc(func)) {
            recordInvalidEnum();
            return;
        }
        // Lane 2 ledger, unconditional (#1822): the executor mirror below runs only on a
        // cache change, and a cache hit must still repair a value another route wrote -
        // the glStencilMask dual-write shape. Value-guarded in the ledger.
        org.soutalab.facet.vulkan.NativeRasterState.current().stencilFunc(GL11.GL_FRONT_AND_BACK, func, ref, mask);
        final boolean caching = isCachingEnabled();
        // The unseparated form writes both faces, so the cache check must too: comparing
        // only the front would drop the call that restores a back face a Separate setter moved.
        if (BYPASS_CACHE || !caching || ctx().stencilState.getFuncFront() != func || ctx().stencilState.getRefFront() != ref || ctx().stencilState.getValueMaskFront() != mask
                || ctx().stencilState.getFuncBack() != func || ctx().stencilState.getRefBack() != ref || ctx().stencilState.getValueMaskBack() != mask) {
            beforeUncapturedStateChange();
            if (caching) {
                mod(ctx().stencilState).setFunc(func, ref, mask);
            }
            EXECUTOR.stencilFunc(func, ref, mask);
        }
    }

    public static void glStencilMask(int mask) {
        rejectExitCapture();
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordStencilMask(mask);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        // Lane 2 ledger, unconditional (q-1167): a cache hit must still repair a value
        // another route wrote, the glClearStencil dual-write shape below.
        org.soutalab.facet.vulkan.NativeRasterState.current().stencilWriteMask(GL11.GL_FRONT_AND_BACK, mask);
        final boolean caching = isCachingEnabled();
        if (BYPASS_CACHE || !caching || ctx().stencilState.getWriteMaskFront() != mask || ctx().stencilState.getWriteMaskBack() != mask) {
            beforeUncapturedStateChange();
            if (caching) {
                mod(ctx().stencilState).setWriteMask(mask);
            }
            EXECUTOR.stencilMask(mask);
        }
    }

    public static void glStencilOp(int fail, int zfail, int zpass) {
        rejectExitCapture();
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordStencilOp(fail, zfail, zpass);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        // Recorded display-list calls re-enter here on replay, so a refused
        // action stays refused there too.
        if (!areStencilOps(fail, zfail, zpass)) {
            recordInvalidEnum();
            return;
        }
        // Lane 2 ledger, unconditional (#1822), the glStencilFunc shape above.
        org.soutalab.facet.vulkan.NativeRasterState.current().stencilOp(GL11.GL_FRONT_AND_BACK, fail, zfail, zpass);
        final boolean caching = isCachingEnabled();
        if (BYPASS_CACHE || !caching || ctx().stencilState.getFailOpFront() != fail || ctx().stencilState.getZFailOpFront() != zfail || ctx().stencilState.getZPassOpFront() != zpass
                || ctx().stencilState.getFailOpBack() != fail || ctx().stencilState.getZFailOpBack() != zfail || ctx().stencilState.getZPassOpBack() != zpass) {
            beforeUncapturedStateChange();
            if (caching) {
                mod(ctx().stencilState).setOp(fail, zfail, zpass);
            }
            EXECUTOR.stencilOp(fail, zfail, zpass);
        }
    }

    public static void glClearStencil(int s) {
        rejectExitCapture();
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordClearStencil(s);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        org.soutalab.facet.vulkan.FramebufferClearState.current().clearStencil(s);
        final boolean caching = isCachingEnabled();
        if (BYPASS_CACHE || !caching || ctx().stencilState.getClearValue() != s) {
            if (caching) {
                mod(ctx().stencilState).setClearValue(s);
            }
            EXECUTOR.clearStencil(s);
        }
    }

    public static void glStencilFuncSeparate(int face, int func, int ref, int mask) {
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordStencilFuncSeparate(face, func, ref, mask);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!isStencilFace(face) || !isComparisonFunc(func)) {
            recordInvalidEnum();
            return;
        }
        // Lane 2 ledger, unconditional (#1822), the glStencilFunc shape above.
        org.soutalab.facet.vulkan.NativeRasterState.current().stencilFunc(face, func, ref, mask);
        final boolean caching = isCachingEnabled();
        boolean needsUpdate = BYPASS_CACHE || !caching;
        if (!needsUpdate) {
            if (face == GL11.GL_FRONT || face == GL11.GL_FRONT_AND_BACK) {
                needsUpdate = ctx().stencilState.getFuncFront() != func || ctx().stencilState.getRefFront() != ref || ctx().stencilState.getValueMaskFront() != mask;
            }
            if (!needsUpdate && (face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK)) {
                needsUpdate = ctx().stencilState.getFuncBack() != func || ctx().stencilState.getRefBack() != ref || ctx().stencilState.getValueMaskBack() != mask;
            }
        }
        if (needsUpdate) {
            beforeUncapturedStateChange();
            if (caching) {
                if (face == GL11.GL_FRONT || face == GL11.GL_FRONT_AND_BACK) {
                    mod(ctx().stencilState).setFuncFront(func);
                    mod(ctx().stencilState).setRefFront(ref);
                    mod(ctx().stencilState).setValueMaskFront(mask);
                }
                if (face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK) {
                    mod(ctx().stencilState).setFuncBack(func);
                    mod(ctx().stencilState).setRefBack(ref);
                    mod(ctx().stencilState).setValueMaskBack(mask);
                }
            }
            EXECUTOR.stencilFuncSeparate(face, func, ref, mask);
        }
    }

    public static void glStencilMaskSeparate(int face, int mask) {
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordStencilMaskSeparate(face, mask);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!isStencilFace(face)) {
            recordInvalidEnum();
            return;
        }
        // Lane 2 ledger, unconditional (#1822): the front mask governs clears (q-1167)
        // and the back mask is the stencil test's; both land, face as given.
        org.soutalab.facet.vulkan.NativeRasterState.current().stencilWriteMask(face, mask);
        final boolean caching = isCachingEnabled();
        boolean needsUpdate = BYPASS_CACHE || !caching;
        if (!needsUpdate) {
            if (face == GL11.GL_FRONT || face == GL11.GL_FRONT_AND_BACK) {
                needsUpdate = ctx().stencilState.getWriteMaskFront() != mask;
            }
            if (!needsUpdate && (face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK)) {
                needsUpdate = ctx().stencilState.getWriteMaskBack() != mask;
            }
        }
        if (needsUpdate) {
            beforeUncapturedStateChange();
            if (caching) {
                if (face == GL11.GL_FRONT || face == GL11.GL_FRONT_AND_BACK) {
                    mod(ctx().stencilState).setWriteMaskFront(mask);
                }
                if (face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK) {
                    mod(ctx().stencilState).setWriteMaskBack(mask);
                }
            }
            EXECUTOR.stencilMaskSeparate(face, mask);
        }
    }

    public static void glStencilOpSeparate(int face, int sfail, int dpfail, int dppass) {
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) {
            DisplayListManager.recordStencilOpSeparate(face, sfail, dpfail, dppass);
            if (mode == RecordMode.COMPILE) {
                return;
            }
        }
        if (!isStencilFace(face) || !areStencilOps(sfail, dpfail, dppass)) {
            recordInvalidEnum();
            return;
        }
        // Lane 2 ledger, unconditional (#1822), the glStencilFunc shape above.
        org.soutalab.facet.vulkan.NativeRasterState.current().stencilOp(face, sfail, dpfail, dppass);
        final boolean caching = isCachingEnabled();
        boolean needsUpdate = BYPASS_CACHE || !caching;
        if (!needsUpdate) {
            if (face == GL11.GL_FRONT || face == GL11.GL_FRONT_AND_BACK) {
                needsUpdate = ctx().stencilState.getFailOpFront() != sfail || ctx().stencilState.getZFailOpFront() != dpfail || ctx().stencilState.getZPassOpFront() != dppass;
            }
            if (!needsUpdate && (face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK)) {
                needsUpdate = ctx().stencilState.getFailOpBack() != sfail || ctx().stencilState.getZFailOpBack() != dpfail || ctx().stencilState.getZPassOpBack() != dppass;
            }
        }
        if (needsUpdate) {
            beforeUncapturedStateChange();
            if (caching) {
                if (face == GL11.GL_FRONT || face == GL11.GL_FRONT_AND_BACK) {
                    mod(ctx().stencilState).setFailOpFront(sfail);
                    mod(ctx().stencilState).setZFailOpFront(dpfail);
                    mod(ctx().stencilState).setZPassOpFront(dppass);
                }
                if (face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK) {
                    mod(ctx().stencilState).setFailOpBack(sfail);
                    mod(ctx().stencilState).setZFailOpBack(dpfail);
                    mod(ctx().stencilState).setZPassOpBack(dppass);
                }
            }
            EXECUTOR.stencilOpSeparate(face, sfail, dpfail, dppass);
        }
    }

    public static boolean isEffectiveDepthMaskEnabled() {
            return ctx().depthState.isEffectiveMaskEnabled();
        }

    public static boolean isEffectiveAlphaTestEnabled() {
            return ctx().alphaTest.isEffectivelyEnabled();
        }

    public static AlphaState getEffectiveAlphaState(AlphaState out) {
            return ctx().alphaState.readEffective(out);
        }

    public static void enableAlphaTest() {
            if (applyAlphaTestEnabledState(true)) {
                org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.mirrorCapability(GL11.GL_ALPHA_TEST, true);
            }
        }

    public static void disableAlphaTest() {
            if (applyAlphaTestEnabledState(false)) {
                org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.mirrorCapability(GL11.GL_ALPHA_TEST, false);
            }
        }

    /** GLSM cache/deferral update for the raw/indexed doors that own their flat record. */
    public static boolean applyAlphaTestEnabledState(boolean enabled) {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                if (enabled) DisplayListManager.recordEnable(GL11.GL_ALPHA_TEST);
                else DisplayListManager.recordDisable(GL11.GL_ALPHA_TEST);
                if (mode == RecordMode.COMPILE) {
                    return false;
                }
            }
            final DeferredAlphaHandler ah = GLSMHooks.alphaHandler;
            if (ah != null && ah.isAlphaTestLocked()) {
                ctx().exitCapture.capability(GL11.GL_ALPHA_TEST, -1);
                ctx().alphaTest.beforeModify();
                ah.deferAlphaTestToggle(enabled);
            } else if (enabled) {
                ctx().alphaTest.enable();
            } else {
                ctx().alphaTest.disable();
            }
            ctx().fragmentGeneration++;
            return true;
        }

    public static void enableDepthTest() {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordEnable(GL11.GL_DEPTH_TEST);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            ctx().depthTest.enable();
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.mirrorCapability(GL11.GL_DEPTH_TEST, true);
        }

    public static void disableDepthTest() {
            final RecordMode mode = DisplayListManager.getRecordMode();
            if (mode != RecordMode.NONE) {
                DisplayListManager.recordDisable(GL11.GL_DEPTH_TEST);
                if (mode == RecordMode.COMPILE) {
                    return;
                }
            }
            ctx().depthTest.disable();
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.mirrorCapability(GL11.GL_DEPTH_TEST, false);
        }

    public static void glDepthRange(double near, double far) {
        rejectExitCapture();
        if (Double.isNaN(near) || Double.isNaN(far)) {
            return;
        }
        near = clamp01(near);
        far = clamp01(far);
        if (!isCachingEnabled() || ctx().viewportState.depthRangeNear != near || ctx().viewportState.depthRangeFar != far) {
            beforeUncapturedStateChange();
        }
            if (isCachingEnabled()) mod(ctx().viewportState).setDepthRange(near, far);
            EXECUTOR.depthRange(near, far);
        }

    public static DepthStateStack getDepthState() {
            return ctx().depthState;
        }

    public static BooleanStateStack getDepthTest() {
            return ctx().depthTest;
        }

    public static AlphaStateStack getAlphaState() {
            return ctx().alphaState;
        }

    public static BooleanStateStack getAlphaTest() {
            return ctx().alphaTest;
        }

    public static BooleanStateStack getStencilTest() {
            return ctx().stencilTest;
        }

    public static StencilStateStack getStencilState() {
            return ctx().stencilState;
        }
}
