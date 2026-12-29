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
import org.soutalab.facet.glcompat.stacks.BlendStateStack;
import org.soutalab.facet.glcompat.stacks.BooleanStateStack;
import org.soutalab.facet.glcompat.stacks.Color4Stack;
import org.soutalab.facet.glcompat.stacks.ColorMaskStack;
import org.soutalab.facet.glcompat.states.ColorMask;
import static org.soutalab.facet.glcompat.GLStateManager.rejectExitCapture;
import org.soutalab.facet.glcompat.stacks.IntegerStateStack;
import org.soutalab.facet.glcompat.states.BlendState;
import org.soutalab.facet.glcompat.DisplayListManager.RecordMode;
import org.soutalab.facet.glcompat.hooks.DeferredBlendHandler;
import org.soutalab.facet.glcompat.hooks.DeferredDepthColorHandler;
import org.soutalab.facet.glcompat.hooks.GLSMConfig;
import org.soutalab.facet.glcompat.hooks.GLSMHooks;
import org.lwjgl.opengl.GL11;

import static org.soutalab.facet.glcompat.GLStateManager.BYPASS_CACHE;
import static org.soutalab.facet.glcompat.GLStateManager.beforeUncapturedStateChange;
import static org.soutalab.facet.glcompat.GLStateManager.ctx;
import static org.soutalab.facet.glcompat.GLStateManager.isCachingEnabled;
import static org.soutalab.facet.glcompat.GLStateManager.issueBlendFunc;
import static org.soutalab.facet.glcompat.GLStateManager.issueBlendFuncSeparatei;
import static org.soutalab.facet.glcompat.GLStateManager.mod;
import static org.soutalab.facet.glcompat.GLStateManager.postBlendFuncChange;
import static org.soutalab.facet.glcompat.GLStateManager.postVanillaBlendChangeIfMoved;
import static org.soutalab.facet.glcompat.GLStateManager.snapshotVanillaBlendFunc;
import static org.soutalab.facet.glcompat.GLStateManager.tryBlendFuncSeparate;
import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;
import static org.soutalab.facet.glcompat.backend.DirectGlStateTracker.isBlendEquation;
import static org.soutalab.facet.glcompat.backend.DirectGlStateTracker.isBlendFactor;
import static org.soutalab.facet.glcompat.GLStateManager.postVanillaBlendChange;

public final class GLSMBlend {

    private GLSMBlend() {}

    /** Records one display-list command; returns true when recording is COMPILE-only. */
    private static boolean compileOnly(Runnable record) {
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode == RecordMode.NONE) {
            return false;
        }
        record.run();
        return mode == RecordMode.COMPILE;
    }

    /** Whether the state cache must be bypassed for this call. */
    private static boolean bypassCache(boolean caching) {
        return BYPASS_CACHE || !caching;
    }

    // GL clamps every glBlendColor / glClearColor component to [0, 1] before
    // recording it, as it does the clear depth and alpha reference. The setters
    // recorded the raw value, so GL_BLEND_COLOR / GL_COLOR_CLEAR_VALUE (and the
    // Lane 2 ledgers) answered a colour no blend or clear ever used, and a NaN
    // component -- which no clamp orders -- poisoned the recorded colour
    // outright. Clamp once here so cache, executor/tracker and ledgers agree;
    // a NaN in any component refuses the whole call with GL_INVALID_VALUE and
    // state standing (the glSampleCoverage shape; the glClearDepth/glAlphaFunc
    // seats record the same error). Recording stays first with the raw
    // values, so GL_COMPILE is silent and replay clamps/refuses again.
    private static float clamp01(float value) {
        return Math.max(0.0f, Math.min(1.0f, value));
    }

    private static boolean anyNaN(float red, float green, float blue, float alpha) {
        return Float.isNaN(red) || Float.isNaN(green) || Float.isNaN(blue) || Float.isNaN(alpha);
    }

    public static void glBlendColor(float red, float green, float blue, float alpha) {
        rejectExitCapture();
        if (compileOnly(() -> DisplayListManager.recordBlendColor(red, green, blue, alpha))) {
            return;
        }
        if (anyNaN(red, green, blue, alpha)) {
            EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
            return;
        }
        // Final locals, not the parameters: the record lambda above captures
        // the raw parameters, so they must stay effectively final.
        final float clampedRed = clamp01(red);
        final float clampedGreen = clamp01(green);
        final float clampedBlue = clamp01(blue);
        final float clampedAlpha = clamp01(alpha);
        final boolean caching = isCachingEnabled();
        if (bypassCache(caching) || clampedRed != ctx().blendState.getBlendColorR() || clampedGreen != ctx().blendState.getBlendColorG() || clampedBlue != ctx().blendState.getBlendColorB() || clampedAlpha != ctx().blendState.getBlendColorA()) {
            beforeUncapturedStateChange();
            if (caching) {
                mod(ctx().blendState);
                ctx().blendState.setBlendColorR(clampedRed);
                ctx().blendState.setBlendColorG(clampedGreen);
                ctx().blendState.setBlendColorB(clampedBlue);
                ctx().blendState.setBlendColorA(clampedAlpha);
            }
            EXECUTOR.blendColor(clampedRed, clampedGreen, clampedBlue, clampedAlpha);
        }
    }

    public static void glBlendFunc(int srcFactor, int dstFactor) {
        ctx().exitCapture.writeBlend();
        if (compileOnly(() -> DisplayListManager.recordBlendFunc(srcFactor, dstFactor, srcFactor, dstFactor))) {
            return;
        }
        if (!isBlendFactor(srcFactor) || !isBlendFactor(dstFactor)) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        final boolean snapshotted = snapshotVanillaBlendFunc();
        final DeferredBlendHandler bh = GLSMHooks.blendHandler;
        if (bh != null && bh.isBlendLocked()) {
            final BlendStateStack blend = ctx().blendState;
            blend.beforeModify();
            bh.deferBlendFunc(srcFactor, dstFactor, srcFactor, dstFactor);
            postVanillaBlendChangeIfMoved(snapshotted);
            return;
        }
        // Cache thread check - only update state on main thread, but always make GL call if needed
        final boolean caching = isCachingEnabled();
        if (bypassCache(caching)
                || ctx().blendState.isFuncUnknown()
                || ctx().blendState.getSrcRgb() != srcFactor
                || ctx().blendState.getDstRgb() != dstFactor
                || ctx().blendState.getSrcAlpha() != srcFactor
                || ctx().blendState.getDstAlpha() != dstFactor) {
            if (caching) {
                final BlendStateStack blend = mod(ctx().blendState);
                blend.setAll(srcFactor, dstFactor, srcFactor, dstFactor);
                blend.clearFuncUnknownState();
            }
            issueBlendFunc(srcFactor, dstFactor, srcFactor, dstFactor);
            postBlendFuncChange(srcFactor, dstFactor, srcFactor, dstFactor);
        }
        postVanillaBlendChangeIfMoved(snapshotted);
    }

    public static void glBlendEquationSeparate(int modeRGB, int modeAlpha) {
        applyBlendEquation(modeRGB, modeAlpha, true, false);
    }

    private static void applyBlendEquation(int modeRGB, int modeAlpha, boolean separate,
                                           boolean bufferZeroOnly) {
        rejectExitCapture();
        // The bufferZeroOnly caller (glBlendEquationSeparatei for buffer 0) runs
        // only when not recording - and since the indexed form records at its own
        // head, no recording caller reaches this helper with bufferZeroOnly set.
        // The unindexed forms record through compileOnly here.
        if (DisplayListManager.isRecording() && !bufferZeroOnly) {
            if (compileOnly(() -> DisplayListManager.recordBlendEquation(modeRGB, modeAlpha))) {
                return;
            }
        }
        if (!isBlendEquation(modeRGB) || !isBlendEquation(modeAlpha)) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        final boolean caching = isCachingEnabled();
        // A buffer-0-only write does not broadcast, so it neither needs nor consumes the
        // invalidation an indexed write above 0 left (as in glColorMaski(0, ...)).
        final boolean broadcastOwed = !bufferZeroOnly && ctx().blendState.isEquationUnknown();
        if (bypassCache(caching) || broadcastOwed
                || ctx().blendState.getEquationRgb() != modeRGB || ctx().blendState.getEquationAlpha() != modeAlpha) {
            // The batch records the blend factors per draw but not the equation, so changing it
            // has to drain what is already queued.
            beforeUncapturedStateChange();
            if (caching) {
                mod(ctx().blendState);
                ctx().blendState.setEquationRgb(modeRGB);
                ctx().blendState.setEquationAlpha(modeAlpha);
                if (!bufferZeroOnly) ctx().blendState.clearEquationUnknownState();
            }
            if (bufferZeroOnly) {
                EXECUTOR.blendEquationSeparatei(0, modeRGB, modeAlpha);
            } else if (separate) {
                EXECUTOR.blendEquationSeparate(modeRGB, modeAlpha);
            } else {
                EXECUTOR.blendEquation(modeRGB);
            }
        }
    }

    public static void glBlendFuncSeparate(int srcRGB, int dstRGB, int srcAlpha, int dstAlpha) {
        tryBlendFuncSeparate(srcRGB, dstRGB, srcAlpha, dstAlpha);
    }

    public static void glColorMask(boolean red, boolean green, boolean blue, boolean alpha) {
        glColorMask(red, green, blue, alpha, false);
    }

    private static void glColorMask(boolean red, boolean green, boolean blue, boolean alpha,
                                    boolean bufferZeroOnly) {
        ctx().exitCapture.writeDepthColor(ExitStateCapture.COLOR_MASK);
        // The indexed caller records COLOR_MASK_I itself; only the unindexed form owns this record.
        if (!bufferZeroOnly && compileOnly(() -> DisplayListManager.recordColorMask(red, green, blue, alpha))) {
            return;
        }
        final DeferredDepthColorHandler dch = GLSMHooks.depthColorHandler;
        if (dch != null && dch.isDepthColorLocked()) {
            final ColorMaskStack mask = ctx().colorMask;
            mask.beforeModify();
            dch.deferColorMask(red, green, blue, alpha);
            return;
        }
        // Cache thread check - only update state on main thread, but always make GL call if needed
        final boolean caching = isCachingEnabled();
        // An indexed write beyond buffer 0 left the other buffers' masks outside the cache:
        // the unindexed form must reach the executor to broadcast over them. A buffer-0-only
        // write does not broadcast, so it neither needs nor consumes that invalidation.
        final boolean broadcastOwed = !bufferZeroOnly && ctx().colorMask.isMaskUnknown();
        if (bypassCache(caching) || broadcastOwed || red != ctx().colorMask.red || green != ctx().colorMask.green || blue != ctx().colorMask.blue || alpha != ctx().colorMask.alpha) {
            if (caching) {
                mod(ctx().colorMask).setAll(red, green, blue, alpha);
                if (!bufferZeroOnly) ctx().colorMask.clearMaskUnknownState();
            }
            if (bufferZeroOnly) {
                EXECUTOR.colorMaski(0, red, green, blue, alpha);
            } else {
                EXECUTOR.colorMask(red, green, blue, alpha);
            }
        }
    }

    /** Indexed colour mask: index 0 takes the unindexed path for the cache/deferred
     * seats but must not broadcast over the other buffers' recorded masks (q-1224). */
    public static void glColorMaski(int index, boolean red, boolean green, boolean blue, boolean alpha) {
        if (compileOnly(() -> DisplayListManager.recordColorMaski(index, red, green, blue, alpha))) {
            return;
        }
        if (index == 0) {
            glColorMask(red, green, blue, alpha, true);
        } else {
            rejectExitCapture();
            EXECUTOR.colorMaski(index, red, green, blue, alpha);
            ctx().colorMask.setMaskUnknownState(ctx().attribDepth);
        }
    }

    public static void glClearColor(float red, float green, float blue, float alpha) {
        rejectExitCapture();
        if (compileOnly(() -> DisplayListManager.recordClearColor(red, green, blue, alpha))) {
            return;
        }
        if (anyNaN(red, green, blue, alpha)) {
            EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
            return;
        }
        final float clampedRed = clamp01(red);
        final float clampedGreen = clamp01(green);
        final float clampedBlue = clamp01(blue);
        final float clampedAlpha = clamp01(alpha);
        org.soutalab.facet.vulkan.FramebufferClearState.current().clearColor(clampedRed, clampedGreen, clampedBlue, clampedAlpha);
        final boolean caching = isCachingEnabled();
        if (bypassCache(caching) || clampedRed != ctx().clearColor.getRed() || clampedGreen != ctx().clearColor.getGreen() || clampedBlue != ctx().clearColor.getBlue() || clampedAlpha != ctx().clearColor.getAlpha()) {
            if (caching) {
                mod(ctx().clearColor);
                ctx().clearColor.setRed(clampedRed);
                ctx().clearColor.setGreen(clampedGreen);
                ctx().clearColor.setBlue(clampedBlue);
                ctx().clearColor.setAlpha(clampedAlpha);
            }
            EXECUTOR.clearColor(clampedRed, clampedGreen, clampedBlue, clampedAlpha);
        }
    }

    public static void glLogicOp(int opcode) {
        rejectExitCapture();
        // Record first, then validate: a GL_COMPILE-only call records
        // silently with no error at compile time, replay re-enters here
        // and records the refusal error there, and
        // GL_COMPILE_AND_EXECUTE errors at once and again on replay.
        // Dropping a refused call before recording (the old shape) made
        // replay silent, where every other recordable refusal in this
        // front errors on replay.
        if (compileOnly(() -> DisplayListManager.recordLogicOp(opcode))) {
            return;
        }
        // GL defines only the sixteen logic ops GL_CLEAR..GL_SET; any other
        // opcode is GL_INVALID_ENUM with state unchanged. Installing it
        // left the GL_LOGIC_OP_MODE query answering a refused opcode back
        // and handed it to the executor, whose Vulkan mapping silently
        // fell back to COPY. The guard sits before the cache and the
        // executor, so no state moves in either cache mode and replay
        // cannot install the opcode.
        if (opcode < GL11.GL_CLEAR || opcode > GL11.GL_SET) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        final boolean caching = isCachingEnabled();
        if (!caching || ctx().logicOpMode.getValue() != opcode) beforeUncapturedStateChange();
        if (caching) mod(ctx().logicOpMode).setValue(opcode);
        EXECUTOR.logicOp(opcode);
    }

    public static void enableBlend() {
        setBlendEnabled(true);
    }

    public static void disableBlend() {
        setBlendEnabled(false);
    }

    /**
     * Applies one raw capability toggle without display-list recording or the mirror
     * broadcast (the raw capability door mirrors it itself), keeping the deferred handler,
     * HUD cache flag, and vanilla blend-change side effects aligned with the GLSM wrapper.
     */
    public static void applyRawCapabilityState(boolean enabled) {
        final boolean wasEnabled = ctx().blendMode.isEffectivelyEnabled();
        final DeferredBlendHandler bh = GLSMHooks.blendHandler;
        if (bh != null && bh.isBlendLocked()) {
            ctx().exitCapture.capability(GL11.GL_BLEND, -1);
            ctx().blendMode.beforeModify();
            bh.deferBlendModeToggle(enabled);
        } else if (enabled) {
            ctx().blendMode.enable();
        } else {
            ctx().blendMode.disable();
        }
        if (GLSMConfig.hudCacheOverride) {
            GLSMConfig.hudCacheBlendEnabled = enabled;
        }
        if (wasEnabled != enabled && ctx().blendMode.isEffectivelyEnabled() == enabled) {
            postVanillaBlendChange();
        }
    }

    private static void setBlendEnabled(boolean enabled) {
        if (compileOnly(() -> {
            if (enabled) {
                DisplayListManager.recordEnable(GL11.GL_BLEND);
            } else {
                DisplayListManager.recordDisable(GL11.GL_BLEND);
            }
        })) {
            return;
        }
        final boolean wasEnabled = ctx().blendMode.isEffectivelyEnabled();
        final DeferredBlendHandler bh = GLSMHooks.blendHandler;
        if (bh != null && bh.isBlendLocked()) {
            ctx().exitCapture.capability(GL11.GL_BLEND, -1);
            ctx().blendMode.beforeModify();
            bh.deferBlendModeToggle(enabled);
        } else if (enabled) {
            ctx().blendMode.enable();
        } else {
            ctx().blendMode.disable();
        }
        org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.mirrorCapability(GL11.GL_BLEND, enabled);
        if (GLSMConfig.hudCacheOverride) {
            GLSMConfig.hudCacheBlendEnabled = enabled;
        }
        // Directional: only the transition this call asked for is posted.
        if (wasEnabled != enabled && ctx().blendMode.isEffectivelyEnabled() == enabled) {
            postVanillaBlendChange();
        }
    }

    public static boolean isEffectiveBlendEnabled() {
        return ctx().blendMode.isEffectivelyEnabled();
    }

    public static ColorMask getEffectiveColorMask(ColorMask out) {
        return ctx().colorMask.readEffective(out);
    }

    public static BlendState getEffectiveBlendState(BlendState out) {
        return ctx().blendState.readEffective(out);
    }

    public static void glBlendFuncSeparatei(int buf, int srcRGB, int dstRGB, int srcAlpha, int dstAlpha) {
        rejectExitCapture();
        if (compileOnly(() -> DisplayListManager.recordBlendFuncSeparatei(buf, srcRGB, dstRGB, srcAlpha, dstAlpha))) {
            return;
        }
        if (!isBlendFactor(srcRGB) || !isBlendFactor(dstRGB)
                || !isBlendFactor(srcAlpha) || !isBlendFactor(dstAlpha)) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        // Buffer 0 takes the unindexed path for the cache/deferred seats but must not
        // broadcast over the other buffers' recorded factors (as glColorMaski(0, ...) does):
        // the cache and glGet answer for buffer 0, and the unknown marking stays so the
        // next unindexed set still broadcasts over buffers above 0. While still recording
        // (COMPILE_AND_EXECUTE), keep the direct executor write the indexed form has always
        // taken.
        if (buf == 0 && !DisplayListManager.isRecording()) {
            tryBlendFuncSeparate(srcRGB, dstRGB, srcAlpha, dstAlpha, true);
            return;
        }
        EXECUTOR.blendFuncSeparatei(buf, srcRGB, dstRGB, srcAlpha, dstAlpha);
        if (buf == 0 && isCachingEnabled()) {
            mod(ctx().blendState).setAll(srcRGB, dstRGB, srcAlpha, dstAlpha);
        }
        ctx().blendState.setFuncUnknownState(ctx().attribDepth);
    }

    /** Indexed blend equations: recorded per buffer by the executor; the cached (buffer 0)
     * equations no longer describe every buffer, so the next unindexed set must broadcast. */
    public static void glBlendEquationSeparatei(int buf, int modeRGB, int modeAlpha) {
        rejectExitCapture();
        if (compileOnly(() -> DisplayListManager.recordBlendEquationSeparatei(buf, modeRGB, modeAlpha))) {
            return;
        }
        if (!isBlendEquation(modeRGB) || !isBlendEquation(modeAlpha)) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        // The batch does not record the equation per draw (see applyBlendEquation); draining
        // here also moves the batch generation, so a popAttrib that re-broadcasts the restored
        // equations over this write drains the draws made under it first.
        if (buf == 0 && !DisplayListManager.isRecording()) {
            // As in glBlendFuncSeparatei(0, ...): cache/deferred seats via the unindexed
            // path, no broadcast over buffers above 0, unknown marking kept for them.
            applyBlendEquation(modeRGB, modeAlpha, true, true);
            ctx().blendState.setEquationUnknownState(ctx().attribDepth);
            return;
        }
        beforeUncapturedStateChange();
        EXECUTOR.blendEquationSeparatei(buf, modeRGB, modeAlpha);
        if (buf == 0 && isCachingEnabled()) {
            final BlendStateStack blend = mod(ctx().blendState);
            blend.setEquationRgb(modeRGB);
            blend.setEquationAlpha(modeAlpha);
        }
        ctx().blendState.setEquationUnknownState(ctx().attribDepth);
    }

    /**
     * Whether the HUD-cache alpha/blend override may be in force for a draw: only while the
     * back-face redirect is active AND the bound target is the main framebuffer. A mod that
     * binds its own FBO mid-redirect (Xaero's minimap framebuffer) must draw with its real
     * alpha/blend state, or its internal alpha masks (circular clip, transparent background,
     * icon compositing) are overwritten by the override (ruling 2026-12-07, finding 1).
     */
    public static boolean hudCacheOverrideEffective(boolean redirectActive, boolean boundIsMain) {
        return redirectActive && boundIsMain;
    }

    public static void setHudCacheOverride(boolean enabled) {
        if (GLSMConfig.hudCacheOverride != enabled) {
            GLSMConfig.hudCacheOverride = enabled;
            if (enabled) {
                // Sync the blend flag the alpha forcing reads: toggles outside the
                // capture window (or inside a mod FBO while suspended) ran with the
                // override off and never updated it, so an element inheriting its
                // blend state across this boundary would capture with the previous
                // window's stale value (#3380).
                GLSMConfig.hudCacheBlendEnabled = ctx().blendMode.isEffectivelyEnabled();
            }
            reissueBlendFunc();
        }
    }

    /** Controls alpha coverage accumulation for the current context's translucency layer. */
    public static void setLayerBlending(boolean enabled) {
        final GLContextState glCtx = ctx();
        if (glCtx.layerBlending == enabled) return;
        GLStateManager.checkCompiling("setLayerBlending");
        beforeUncapturedStateChange();
        glCtx.layerBlending = enabled;
        reissueBlendFunc();
    }

    /** Returns whether the current context accumulates translucency layer coverage. */
    public static boolean isLayerBlending() {
        return ctx().layerBlending;
    }

    private static void reissueBlendFunc() {
        final BlendStateStack blend = ctx().blendState;
        final DeferredBlendHandler bh = GLSMHooks.blendHandler;
        if (bh == null || !bh.isOverrideHeld()) {
            issueBlendFunc(blend);
            blend.clearFuncUnknownState();
        } else {
            blend.setFuncUnknownState(ctx().attribDepth);
        }
    }

    public static void glBlendEquation(int mode) {
        applyBlendEquation(mode, mode, false, false);
    }

    public static void tryBlendFuncSeparate(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        tryBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha, false);
    }

    private static void tryBlendFuncSeparate(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha,
                                             boolean bufferZeroOnly) {
        final GLContextState glCtx = ctx();
        glCtx.exitCapture.writeBlend();
        if (compileOnly(() -> DisplayListManager.recordBlendFunc(srcRgb, dstRgb, srcAlpha, dstAlpha))) {
            return;
        }
        if (!isBlendFactor(srcRgb) || !isBlendFactor(dstRgb)
                || !isBlendFactor(srcAlpha) || !isBlendFactor(dstAlpha)) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        final boolean snapshotted = snapshotVanillaBlendFunc();
        final DeferredBlendHandler bh = GLSMHooks.blendHandler;
        if (bh != null && bh.isBlendLocked()) {
            glCtx.blendState.beforeModify();
            bh.deferBlendFunc(srcRgb, dstRgb, srcAlpha, dstAlpha);
            postVanillaBlendChangeIfMoved(snapshotted);
            return;
        }
        // Cache thread check - only update state on main thread, but always make GL call if needed
        final boolean caching = isCachingEnabled();
        final BlendStateStack blend = glCtx.blendState;
        // A buffer-0-only write neither needs nor consumes the broadcast an indexed
        // write above 0 left owed (as in glColorMaski(0, ...)).
        final boolean broadcastOwed = !bufferZeroOnly && blend.isFuncUnknown();
        if (bypassCache(caching) || broadcastOwed || blend.getSrcRgb() != srcRgb || blend.getDstRgb() != dstRgb
            || blend.getSrcAlpha() != srcAlpha || blend.getDstAlpha() != dstAlpha) {
            if (caching) {
                mod(blend).setAll(srcRgb, dstRgb, srcAlpha, dstAlpha);
                if (!bufferZeroOnly) blend.clearFuncUnknownState();
            }
            if (bufferZeroOnly) {
                issueBlendFuncSeparatei(0, srcRgb, dstRgb, srcAlpha, dstAlpha);
                blend.setFuncUnknownState(glCtx.attribDepth);
            } else {
                issueBlendFunc(srcRgb, dstRgb, srcAlpha, dstAlpha);
            }
            postBlendFuncChange(srcRgb, dstRgb, srcAlpha, dstAlpha);
        }
        postVanillaBlendChangeIfMoved(snapshotted);
    }

    public static void defaultBlendFunc() {
        tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
    }

    public static BlendStateStack getBlendState() {
        return ctx().blendState;
    }

    public static ColorMaskStack getColorMask() {
        return ctx().colorMask;
    }

    public static BooleanStateStack getBlendMode() {
        return ctx().blendMode;
    }

    public static BooleanStateStack getIndexLogicOpState() {
        return ctx().indexLogicOpState;
    }

    public static Color4Stack getClearColor() {
        return ctx().clearColor;
    }

    public static IntegerStateStack getLogicOpMode() {
        return ctx().logicOpMode;
    }

    public static BooleanStateStack getColorLogicOpState() {
        return ctx().colorLogicOpState;
    }
}
