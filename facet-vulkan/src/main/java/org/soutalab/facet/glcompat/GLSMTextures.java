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
import org.soutalab.facet.glcompat.GLContextState;
import org.soutalab.facet.glcompat.GLESFormatRemap;
import org.soutalab.facet.glcompat.GLStateManager.GLESTexImageRemap;
import org.soutalab.facet.glcompat.RenderSystem;
import org.soutalab.facet.glcompat.stacks.IntegerStateStack;
import org.soutalab.facet.glcompat.states.ImageUnitBinding;
import org.soutalab.facet.glcompat.states.TextureUnitArray;
import org.lwjgl.opengl.EXTTextureFilterAnisotropic;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL40;
import org.soutalab.facet.glcompat.DisplayListManager.RecordMode;
import org.soutalab.facet.glcompat.hooks.GLSMHooks;
import org.soutalab.facet.glcompat.hooks.GpuCommandPhase;
import org.soutalab.facet.glcompat.hooks.GpuCommandType;
import org.soutalab.facet.glcompat.recording.CommandRecorder;
import org.soutalab.facet.glcompat.recording.commands.TexImage1DCmd;
import org.soutalab.facet.glcompat.recording.commands.TexImage2DCmd;
import org.soutalab.facet.glcompat.recording.commands.TexImage3DCmd;
import org.soutalab.facet.glcompat.recording.commands.TexSubImage1DCmd;
import org.soutalab.facet.glcompat.recording.commands.TexSubImage3DCmd;
import org.soutalab.facet.glcompat.recording.commands.TexSubImage2DCmd;
import org.soutalab.facet.glcompat.stacks.TextureBindingStack;
import org.soutalab.facet.glcompat.states.PixelStoreState;
import org.soutalab.facet.vulkan.GlsmBufferState;
import org.soutalab.facet.vulkan.NativeTextureBindings;
import org.soutalab.facet.glcompat.states.TextureBinding;
import org.soutalab.facet.glcompat.texture.TextureInfo;
import org.soutalab.facet.glcompat.texture.TextureInfoCache;
import org.soutalab.facet.glcompat.texture.TextureStaging;
import org.soutalab.facet.glcompat.texture.TextureTargets;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

import java.nio.ByteBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import static org.soutalab.facet.glcompat.GLStateManager.BYPASS_CACHE;
import static org.soutalab.facet.glcompat.GLStateManager.beforeUncapturedStateChange;
import static org.soutalab.facet.glcompat.GLStateManager.MAX_TEXTURE_COORDS;
import static org.soutalab.facet.glcompat.GLStateManager.changeFormatIfDeprecated;
import static org.soutalab.facet.glcompat.GLStateManager.ctx;
import static org.soutalab.facet.glcompat.GLStateManager.deferDeleteTexture;
import static org.soutalab.facet.glcompat.GLStateManager.flushDeferredTextureDeletes;
import static org.soutalab.facet.glcompat.GLStateManager.getActiveTextureUnit;
import static org.soutalab.facet.glcompat.GLStateManager.getActiveTextureUnitForServerState;
import static org.soutalab.facet.glcompat.GLStateManager.getBoundTextureForGpuDiagnostics;
import static org.soutalab.facet.glcompat.GLStateManager.getBoundTextureForServerState;
import static org.soutalab.facet.glcompat.GLStateManager.getBoundTextureInfo;
import static org.soutalab.facet.glcompat.GLStateManager.getTexImageViaFboReadPixels;
import static org.soutalab.facet.glcompat.GLStateManager.getTexParameterOrDefault;
import static org.soutalab.facet.glcompat.GLStateManager.gpuCheckpoint;
import static org.soutalab.facet.glcompat.GLStateManager.handleRemovedTexParam;
import static org.soutalab.facet.glcompat.GLStateManager.isCachingEnabled;
import static org.soutalab.facet.glcompat.GLStateManager.isRecordingDisplayList;
import static org.soutalab.facet.glcompat.GLStateManager.lockBindCallback;
import static org.soutalab.facet.glcompat.GLStateManager.maybeGenerateMipmap;
import static org.soutalab.facet.glcompat.GLStateManager.mod;
import static org.soutalab.facet.glcompat.GLStateManager.onDeleteTexture;
import static org.soutalab.facet.glcompat.GLStateManager.packDimensions;
import static org.soutalab.facet.glcompat.GLStateManager.recordGpuCommand;
import static org.soutalab.facet.glcompat.GLStateManager.recordExitTextureBind;
import static org.soutalab.facet.glcompat.GLStateManager.remapPixelTypeForGLES;
import static org.soutalab.facet.glcompat.GLStateManager.remapTexClamp;
import static org.soutalab.facet.glcompat.GLStateManager.remapTypeForRemappedInternalFormat;
import static org.soutalab.facet.glcompat.GLStateManager.requireContext;
import static org.soutalab.facet.glcompat.GLStateManager.rejectExitCapture;
import static org.soutalab.facet.glcompat.GLStateManager.restorePixelPackBuffer;
import static org.soutalab.facet.glcompat.GLStateManager.restorePixelUnpackBuffer;
import static org.soutalab.facet.glcompat.GLStateManager.shouldBypassCache;
import static org.soutalab.facet.glcompat.GLStateManager.shouldUseDSA;
import static org.soutalab.facet.glcompat.GLStateManager.suspendPixelPackBuffer;
import static org.soutalab.facet.glcompat.GLStateManager.suspendPixelUnpackBuffer;
import static org.soutalab.facet.glcompat.GLStateManager.updateTexParameterfCache;
import static org.soutalab.facet.glcompat.GLStateManager.updateTexParameteriCache;
import static org.soutalab.facet.glcompat.GLStateManager.warnOnce;
import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;
import static org.soutalab.facet.glcompat.GLStateManager.postTextureUnitState;

public final class GLSMTextures {
    private GLSMTextures() {}

    // ---- cleanroom helpers (q-1336): name-array plumbing, own expression ----

    private static void fillNames(IntBuffer names, java.util.function.IntSupplier next) {
        for (int i = names.position(); i < names.limit(); i++) names.put(i, next.getAsInt());
    }

    private static void fillNames(int[] names, java.util.function.IntSupplier next) {
        for (int i = 0; i < names.length; i++) names[i] = next.getAsInt();
    }

    private static void forEachName(IntBuffer names, java.util.function.IntConsumer action) {
        for (int i = names.position(); i < names.limit(); i++) action.accept(names.get(i));
    }

    private static void forEachName(int[] names, java.util.function.IntConsumer action) {
        for (int name : names) action.accept(name);
    }

    // ---- cleanroom helpers (q-1347): substantive-core plumbing, own expression ----

    /** Records {@code record} into the display list unless recording is off; returns the mode read. */
    private static RecordMode recordUnlessNone(Runnable record) {
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode != RecordMode.NONE) record.run();
        return mode;
    }

    /** Entry points with no display-list form refuse while recording, each with its own message. */
    private static void requireNotRecording(String message) {
        if (DisplayListManager.isRecording()) throw new UnsupportedOperationException(message);
    }

    /** Pixel-type remap pair for an upload whose internal format was already remapped. */
    private static int remapUploadType(int internalformat, int format, int type) {
        return remapTypeForRemappedInternalFormat(internalformat, remapPixelTypeForGLES(format, type));
    }

    /**
     * GPU-command bracket around one texture operation: BEGIN record, optional
     * pixel-unpack suspension, the operation, restore, END record, checkpoint.
     * The diagnostic name and packed dimensions are suppliers so each phase
     * re-reads them exactly where the open-coded form did.
     */
    private static void runGpuBracket(GpuCommandType type, java.util.function.IntSupplier diagnostic,
                                      java.util.function.IntSupplier dimensions, boolean suspendUnpack,
                                      Runnable operation) {
        recordGpuCommand(type, GpuCommandPhase.BEGIN, diagnostic.getAsInt(), dimensions.getAsInt());
        if (suspendUnpack) suspendPixelUnpackBuffer();
        operation.run();
        if (suspendUnpack) restorePixelUnpackBuffer();
        recordGpuCommand(type, GpuCommandPhase.END, diagnostic.getAsInt(), dimensions.getAsInt());
        gpuCheckpoint(type);
    }

    /** Cached int tex-parameter: unchanged while caching suppresses the executor call. */
    private static boolean applyCachedIntParam(java.util.function.IntSupplier current,
                                               java.util.function.IntConsumer store, int param) {
        if (current.getAsInt() == param && isCachingEnabled()) return false;
        store.accept(param);
        return true;
    }

    /** Float twin of {@link #applyCachedIntParam}. */
    private static boolean applyCachedFloatParam(java.util.function.Supplier<Float> current,
                                                 java.util.function.Consumer<Float> store, float param) {
        if (current.get() == param && isCachingEnabled()) return false;
        store.accept(param);
        return true;
    }

    // ---- cleanroom helpers (q-1353): bind / image-unit / sampler / server-state plumbing ----

    /**
     * The unit save/restore helpers must return to: the same authority
     * texenv/texgen derive from. In single-table mode the manager route
     * moves only RenderStateTable's unit, leaving the GLSM context unit
     * stale, so saving the context unit and restoring through
     * glActiveTexture overwrote the table with the stale value and the
     * next texenv/bind landed on the wrong unit.
     */
    private static int authoritativeActiveTextureUnit() {
        return org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE
                ? org.soutalab.facet.vulkan.lane2.RenderStateTable.current().activeTextureUnit()
                : getActiveTextureUnit();
    }

    /**
     * Active-unit switch kept out of any display list being recorded: pause,
     * switch to {@code unit}, run {@code seat}, restore the saved unit and
     * resume. The multi-texture EXT spelling deliberately does not use this:
     * it neither pauses nor restores on failure.
     */
    private static void runWithPausedTextureUnit(int unit, Runnable seat) {
        final CommandRecorder paused = DisplayListManager.pauseRecording();
        final int saved = authoritativeActiveTextureUnit();
        try {
            glActiveTexture(GL13.GL_TEXTURE0 + unit);
            seat.run();
        } finally {
            glActiveTexture(GL13.GL_TEXTURE0 + saved);
            if (paused != null) DisplayListManager.resumeRecording(paused);
        }
    }

    /** Value-returning twin of {@link #runWithPausedTextureUnit}. */
    private static int readWithPausedTextureUnit(int unit, java.util.function.IntSupplier seat) {
        final CommandRecorder paused = DisplayListManager.pauseRecording();
        final int saved = authoritativeActiveTextureUnit();
        try {
            glActiveTexture(GL13.GL_TEXTURE0 + unit);
            return seat.getAsInt();
        } finally {
            glActiveTexture(GL13.GL_TEXTURE0 + saved);
            if (paused != null) DisplayListManager.resumeRecording(paused);
        }
    }

    /**
     * Per-element unit-range bind loop. Validation and remaining-count checks
     * stay at each entry point (they differ per family); {@code nameAt} keeps
     * each family's exact name-read form.
     */
    private interface UnitBinder {
        void bind(int unit, int name);
    }

    private static void bindNamesByUnit(int first, int count, java.util.function.IntUnaryOperator nameAt,
                                        UnitBinder binder) {
        for (int i = 0; i < count; i++) binder.bind(first + i, nameAt.applyAsInt(i));
    }

    /** Sampler vector parameter width: border color carries four components, everything else one. */
    private static int samplerParamCount(int pname) {
        return pname == GL_TEXTURE_BORDER_COLOR ? 4 : 1;
    }

    /**
     * Sampler parameter readback into an int buffer: the border-color form
     * writes up to four components, any other pname writes the scalar only
     * when the buffer has room. Suppliers keep the executor calls on exactly
     * the paths that made them.
     */
    private static void readSamplerParameteriv(int pname, IntBuffer params,
                                               java.util.function.Supplier<int[]> border,
                                               java.util.function.IntSupplier scalar) {
        if (pname == GL_TEXTURE_BORDER_COLOR) {
            int[] v = border.get();
            for (int i = 0; i < 4 && i < params.remaining(); i++) params.put(params.position() + i, v[i]);
        } else if (params.hasRemaining()) {
            params.put(params.position(), scalar.getAsInt());
        }
    }

    /** Float twin of {@link #readSamplerParameteriv}. */
    private static void readSamplerParameterfv(int pname, FloatBuffer params,
                                               java.util.function.Supplier<float[]> border,
                                               java.util.function.Supplier<Float> scalar) {
        if (pname == GL_TEXTURE_BORDER_COLOR) {
            float[] v = border.get();
            for (int i = 0; i < 4 && i < params.remaining(); i++) params.put(params.position() + i, v[i]);
        } else if (params.hasRemaining()) {
            params.put(params.position(), scalar.get());
        }
    }

    /**
     * Server-state bound-texture read: while caching, the active unit's single
     * slot answers only when {@code slotMatches} accepts the slot's target;
     * otherwise the backend binding query in {@code fallback} answers.
     */
    private static int cachedBoundTexture(java.util.function.IntPredicate slotMatches,
                                          java.util.function.IntSupplier fallback) {
        if (isCachingEnabled()) {
            final GLContextState glCtx = ctx();
            final TextureBindingStack unit = glCtx.textures.getTextureUnitBindings(glCtx.activeTextureUnit.getValue());
            if (slotMatches.test(unit.getTarget())) return unit.getBinding();
        }
        return fallback.getAsInt();
    }

    /**
     * Shared active-texture tail: record, COMPILE early-out, validate the unit
     * enum, then switch when bypassing, not caching, or the unit actually
     * changes. The current unit and the stack to modify are suppliers so each
     * spelling reads them where it originally did.
     */
    private static void switchActiveTextureUnit(int texture, java.util.function.IntSupplier currentUnit,
                                                java.util.function.Supplier<IntegerStateStack> unitStack,
                                                String function) {
        final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordActiveTexture(texture));
        if (mode == RecordMode.COMPILE) return;
        final int newTexture = texture - GL13.GL_TEXTURE0;
        if (!isValidTextureUnit(newTexture, texture, function)) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        final boolean caching = isCachingEnabled();
        // Single-table mode: texenv/texgen (and the native mirror) derive
        // their unit from RenderStateTable, so every executing active-unit
        // producer must move the table too, not only the GLSM context --
        // raw glActiveTexture, the capture SEM_ACTIVE_TEXTURE dispatch and
        // display-list replay all funnel through here. Unconditional, not
        // inside the cache gate below: reselection of the unit the context
        // already holds must still heal a stale table unit. COMPILE-only
        // recording returned above, so a compiled selection moves nothing
        // until replay. The table holds 16 units; a higher selection has
        // no table seat.
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE
                && newTexture >= 0 && newTexture < 16) {
            org.soutalab.facet.vulkan.lane2.RenderStateTable.current()
                    .setActiveTextureUnit(newTexture);
        }
        if (newTexture >= 0) {
            org.soutalab.facet.vulkan.NativeTextureBindings.current().activeUnit(newTexture);
        }
        if (BYPASS_CACHE || !caching || currentUnit.getAsInt() != newTexture) {
            if (caching) mod(unitStack.get()).setValue(newTexture);
            EXECUTOR.activeTexture(texture);
        }
    }

    /** Texture-2D enable/disable on the active unit, recorded as one command. */
    private static void setTexture2DEnabled(boolean enabled) {
        setTexture2DEnabled(enabled, true);
    }

    private static void setTexture2DEnabled(boolean enabled, boolean mirror) {
        final RecordMode mode = recordUnlessNone(() -> {
            if (enabled) DisplayListManager.recordEnable(GL11.GL_TEXTURE_2D);
            else DisplayListManager.recordDisable(GL11.GL_TEXTURE_2D);
        });
        if (mode == RecordMode.COMPILE) return;
        final int textureUnit = textureToggleUnit();
        postTextureUnitState(textureUnit, enabled);
        if (enabled) ctx().textures.getTextureUnitStates(textureUnit).enable();
        else ctx().textures.getTextureUnitStates(textureUnit).disable();
        if (mirror) {
            org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry
                    .mirrorCapability(GL11.GL_TEXTURE_2D, enabled, textureUnit);
        }
    }

    /** {@return the routed active texture unit GL_TEXTURE_2D reads and writes should use}. */
    public static int textureEnableUnit() {
        return textureToggleUnit();
    }

    /** Resolves the unit a GL_TEXTURE_2D toggle lands on across the table, native and context ledgers. */
    private static int textureToggleUnit() {
        final int ctxUnit = getActiveTextureUnit();
        if (!org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            return ctxUnit;
        }
        if (ctxUnit >= org.soutalab.facet.vulkan.NativeTextureBindings.UNIT_COUNT) {
            return ctxUnit;
        }
        return org.soutalab.facet.vulkan.NativeTextureBindings.current().activeUnit();
    }

    /** GLSM unit-state update for the raw/indexed doors that own their flat record. */
    public static void applyTexture2DEnabledState(boolean enabled) {
        setTexture2DEnabled(enabled, false);
    }

    /** Bind tail shared by both caching paths: mirror the bind, then settle any deferred-delete rescue. */
    private static void finishTextureBind(int target, int activeUnit, int texture, long claim) {
        // Mirror executed binds even during GL_COMPILE_AND_EXECUTE recording and on cache hits.
        NativeTextureBindings.current().bindTexture(target, texture);
        notifyTextureBindSync(target, activeUnit, texture);
        GLSMTextureLifetime.finishRescue(target, texture, claim);
    }

    /** Non-caching bind: the unit comes from server state, the executor always runs. */
    private static void bindTextureUncached(int target, int texture, long claim) {
        final int activeUnit = getActiveTextureUnitForServerState();
        recordGpuCommand(GpuCommandType.TEXTURE_BIND, target, texture);
        EXECUTOR.bindTexture(target, texture);
        finishTextureBind(target, activeUnit, texture, claim);
    }

    /**
     * Caching bind against the active unit's single slot: the executor runs
     * only when the cached name (or, for a zero bind, the cached target)
     * differs, but the mirror/rescue tail runs on cache hits too.
     */
    private static void bindTextureCached(GLContextState glCtx, int target, int texture, long claim) {
        final int activeUnit = glCtx.activeTextureUnit.getValue();
        final TextureBindingStack textureUnit = glCtx.textures.getTextureUnitBindings(activeUnit);
        final int cachedBinding = textureUnit.getBinding();
        final int cachedTarget = textureUnit.getTarget();

        if (cachedBinding != texture || (texture == 0 && cachedTarget != target)) {
            if (activeUnit != 0 || target != GL11.GL_TEXTURE_2D) beforeUncapturedStateChange();
            recordGpuCommand(GpuCommandType.TEXTURE_BIND, target, texture);
            EXECUTOR.bindTexture(target, texture);
            mod(textureUnit).setBinding(texture, target);
            if (texture != 0 && activeUnit > glCtx.maxBoundTextureUnit) {
                glCtx.maxBoundTextureUnit = activeUnit;
            }
            if (!lockBindCallback && target == GL11.GL_TEXTURE_2D && activeUnit == 0) {
                lockBindCallback = true;
                RenderSystem.bindTextureToUnit(0, texture);
                lockBindCallback = false;
            }
        }
        finishTextureBind(target, activeUnit, texture, claim);
    }

    /** Image-unit bookkeeping: track the binding, or warn when the unit is past the tracked table. */
    private static void trackImageUnitBinding(GLContextState glCtx, int unit, int texture, int level,
                                              boolean layered, int layer, int access, int format) {
        final ImageUnitBinding binding = glCtx.imageUnits.get(unit);
        if (binding == null) {
            GLStateManager.LOGGER.warn("glBindImageTexture unit {} exceeds GL_MAX_IMAGE_UNITS {}", unit, glCtx.imageUnits.size());
        } else {
            binding.setBinding(texture, level, texture != 0 && layered, texture != 0 ? layer : 0, access, format);
            if (texture != 0 && unit > glCtx.maxBoundImageUnit) glCtx.maxBoundImageUnit = unit;
        }
    }

    /** Targets whose whole texture binds layered to an image unit. */
    private static boolean isLayeredImageTarget(int target) {
        return switch (target) {
            case GL30.GL_TEXTURE_1D_ARRAY, GL30.GL_TEXTURE_2D_ARRAY, GL12.GL_TEXTURE_3D, GL13.GL_TEXTURE_CUBE_MAP, GL40.GL_TEXTURE_CUBE_MAP_ARRAY, GL32.GL_TEXTURE_2D_MULTISAMPLE_ARRAY -> true;
            default -> false;
        };
    }

    public static void glActiveTexture(int texture) {
        final GLContextState glCtx = ctx();
        glCtx.exitCapture.write(ExitStateCapture.ACTIVE_UNIT);
        switchActiveTextureUnit(texture, () -> glCtx.activeTextureUnit.getValue(),
                () -> glCtx.activeTextureUnit, "glActiveTexture");
    }

    public static void glClientActiveTexture(int texture) {
        // An enum outside GL_TEXTURE0..GL_TEXTURE0+MAX_TEXTURE_UNITS-1 is
        // undefined and records GL_INVALID_ENUM, as glActiveTexture's guard
        // does; returning silently would make glGetError report GL_NO_ERROR.
        // A defined unit past the tracked coordinate table
        // (MAX_TEXTURE_COORDS) is valid but untracked: warn and leave the
        // client unit standing, with no error. Client state is not compiled
        // into a display list, so both refusals answer at call time in
        // every record mode and neither moves the unit or the exit capture.
        if (texture < GL13.GL_TEXTURE0
                || texture - GL13.GL_TEXTURE0 >= GLStateManager.MAX_TEXTURE_UNITS) {
            warnOnce("client-active-texture-" + texture,
                "glClientActiveTexture({}) is not a valid texture unit enum; ignoring", texture);
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        final int unit = texture - GL13.GL_TEXTURE0;
        if (unit >= MAX_TEXTURE_COORDS) {
            warnOnce("client-active-texture-" + texture,
                "glClientActiveTexture({}) is outside the {} supported texture coordinate units; ignoring", texture, MAX_TEXTURE_COORDS);
            return;
        }
        final GLContextState glCtx = ctx();
        glCtx.exitCapture.write(ExitStateCapture.CLIENT_ACTIVE_UNIT);
        glCtx.clientActiveTextureUnit = unit;
    }

    /**
     * Binds a texture on the active unit. Every target shares the unit's single cached slot, so a 3D or array name is
     * tracked exactly like a 2D one; a zero bind also re-targets the slot when the previous name belonged to another
     * target. Rebinding a deferred-delete name rescues it, which resets its storage and parameters.
     */
    public static void glBindTexture(int target, int texture) {
        org.soutalab.facet.vulkan.CaptureUploadContext.facet$bindCensus("glsm", target, texture);
        // Record first so a compiling display list carries the call and replays its guard;
        // GL_COMPILE returns before the refusal can record an error.
        final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordBindTexture(target, texture));
        if (mode == RecordMode.COMPILE) return;
        if (TextureTargets.isProxyTarget(target)) {
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        // Rebinding a deferred-delete texture rescues it (Mesa/compat-profile behavior)
        final long claim = GLSMTextureLifetime.claimForBind(texture, target);
        if (claim == GLSMTextureLifetime.BIND_REJECTED) return;
        final GLContextState glCtx = ctx();
        recordExitTextureBind(glCtx, target, glCtx.activeTextureUnit.getValue());
        if (texture > 0) {
            TextureInfoCache.INSTANCE.getInfo(texture).setTarget(target);
        }

        if (!isCachingEnabled()) {
            bindTextureUncached(target, texture, claim);
            return;
        }
        bindTextureCached(glCtx, target, texture, claim);
    }

    /**
     * Whether {@link #glBindTexture(int, int)} accepts the bind: proxy targets are refused
     * with GL_INVALID_ENUM and a deferred-delete name claimed for another target is dropped.
     * The raw and capture routes consult this before mirroring a bind into the Lane 2
     * ledgers; the query changes no lifetime state.
     */
    public static boolean acceptsTextureBind(int target, int texture) {
        return !TextureTargets.isProxyTarget(target)
                && !GLSMTextureLifetime.rejectsBind(texture, target);
    }

    /** Reports a 2D bind to the pipeline host; other targets stay outside the fixed-function texture model. */
    private static void notifyTextureBindSync(int target, int unit, int texture) {
        if (target == GL11.GL_TEXTURE_2D) GLSMHooks.notifyTextureBindSync(unit, texture);
    }

    /** Post-upload bookkeeping shared by the buffered glTexImage2D spellings: LTW notice, then mipmap generation. */
    private static void finishTexImage2D(RecordMode mode, int target, int level, int format, boolean hasPixels) {
        if (mode == RecordMode.NONE && RenderSystem.isLTW()) LTWWorkaround.onTexImage2D(target, level, format, hasPixels);
        maybeGenerateMipmap(target, level);
    }

    public static void glTexImage2D(int target, int level, int internalformat, int width, int height, int border, int format, int type, IntBuffer pixels) {
        rejectExitCapture();
        final int internalFormat = changeFormatIfDeprecated(internalformat);
        final int pixelType = remapUploadType(internalFormat, format, type);
        final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordComplexCommand(TexImage2DCmd.fromIntBuffer(target, level, internalFormat, width, height, border, format, pixelType, pixels, ctx().pixelUnpackState)));
        if (mode == RecordMode.COMPILE) return;
        TextureInfoCache.INSTANCE.onTexImage2D(target, level, internalFormat, width, height, border, format, pixelType, pixels);
        runGpuBracket(GpuCommandType.TEX_IMAGE_2D, () -> getBoundTextureForGpuDiagnostics(), () -> packDimensions(width, height), true, () -> {
            if (shouldUseDSA(target)) {
                RenderSystem.textureImage2D(getBoundTextureForServerState(), target, level, internalFormat, width, height, border, format, pixelType, pixels);
            } else {
                // Non-main thread or proxy texture - use direct GL call
                EXECUTOR.texImage2D(target, level, internalFormat, width, height, border, format, pixelType, pixels);
            }
        });
        finishTexImage2D(mode, target, level, format, pixels != null);

    }

    public static void glTexImage2D(int target, int level, int internalformat, int width, int height, int border, int format, int type, FloatBuffer pixels) {
        rejectExitCapture();
        final int internalFormat = changeFormatIfDeprecated(internalformat);
        final int pixelType = remapUploadType(internalFormat, format, type);
        final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordComplexCommand(TexImage2DCmd.fromFloatBuffer(target, level, internalFormat, width, height, border, format, pixelType, pixels, ctx().pixelUnpackState)));
        if (mode == RecordMode.COMPILE) return;
        TextureInfoCache.INSTANCE.onTexImage2D(target, level, internalFormat, width, height, border, format, pixelType, pixels);
        runGpuBracket(GpuCommandType.TEX_IMAGE_2D, () -> getBoundTextureForGpuDiagnostics(), () -> packDimensions(width, height), true, () -> {
            EXECUTOR.texImage2D(target, level, internalFormat, width, height, border, format, pixelType, pixels);
        });
        finishTexImage2D(mode, target, level, format, pixels != null);

    }

    public static void glTexImage2D(int target, int level, int internalformat, int width, int height, int border, int format, int type, DoubleBuffer pixels) {
        rejectExitCapture();
        final int internalFormat = changeFormatIfDeprecated(internalformat);
        final int pixelType = remapUploadType(internalFormat, format, type);
        final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordComplexCommand(TexImage2DCmd.fromDoubleBuffer(target, level, internalFormat, width, height, border, format, pixelType, pixels, ctx().pixelUnpackState)));
        if (mode == RecordMode.COMPILE) return;
        TextureInfoCache.INSTANCE.onTexImage2D(target, level, internalFormat, width, height, border, format, pixelType, pixels);
        runGpuBracket(GpuCommandType.TEX_IMAGE_2D, () -> getBoundTextureForGpuDiagnostics(), () -> packDimensions(width, height), true, () -> {
            EXECUTOR.texImage2D(target, level, internalFormat, width, height, border, format, pixelType, pixels);
        });
        finishTexImage2D(mode, target, level, format, pixels != null);

    }

    public static void glTexImage2D(int target, int level, int internalformat, int width, int height, int border, int format, int type, ByteBuffer pixels) {
        rejectExitCapture();
        // Class-identity instrument (#1608, q-1664): attribution is the caller class on the
        // stack (RegionTexture), never the upload's shape. No-op unless armed.
        org.soutalab.facet.glcompat.backend.TextureIdentityLog.noteUploadIfRegionCaller(
                "glTexImage2D", getBoundTextureForServerState(), 0, 0, width, height);
        final int internalFormat = changeFormatIfDeprecated(internalformat);
        final int pixelType = remapUploadType(internalFormat, format, type);
        final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordComplexCommand(TexImage2DCmd.fromByteBuffer(target, level, internalFormat, width, height, border, format, pixelType, pixels, ctx().pixelUnpackState)));
        if (mode == RecordMode.COMPILE) return;
        TextureInfoCache.INSTANCE.onTexImage2D(target, level, internalFormat, width, height, border, format, pixelType, pixels != null ? pixels.asIntBuffer() : null);
        runGpuBracket(GpuCommandType.TEX_IMAGE_2D, () -> getBoundTextureForGpuDiagnostics(), () -> packDimensions(width, height), true, () -> {
            if (shouldUseDSA(target)) {
                RenderSystem.textureImage2D(getBoundTextureForServerState(), target, level, internalFormat, width, height, border, format, pixelType, pixels);
            } else {
                EXECUTOR.texImage2D(target, level, internalFormat, width, height, border, format, pixelType, pixels);
            }
        });
        finishTexImage2D(mode, target, level, format, pixels != null);

    }

    public static void glTexImage2D(int target, int level, int internalformat, int width, int height, int border, int format, int type, long pixels_buffer_offset) {
        rejectExitCapture();
        // Record the RAW caller arguments before the format/type remap below:
        // playback re-enters this entry point and must remap exactly once.
        final RecordMode recordMode = recordUnlessNone(() -> DisplayListManager.recordTexImage2DOffset(target, level, internalformat, width, height, border, format, type, pixels_buffer_offset));
        if (recordMode == RecordMode.COMPILE) return;
        final int internalFormat = changeFormatIfDeprecated(internalformat);
        final int pixelType = remapUploadType(internalFormat, format, type);
        TextureInfoCache.INSTANCE.onTexImage2D(target, level, internalFormat, width, height, border, format, pixelType, pixels_buffer_offset);
        runGpuBracket(GpuCommandType.TEX_IMAGE_2D, () -> getBoundTextureForGpuDiagnostics(), () -> packDimensions(width, height), false, () -> {
            EXECUTOR.texImage2D(target, level, internalFormat, width, height, border, format, pixelType, pixels_buffer_offset);
        });
        maybeGenerateMipmap(target, level);

    }

    public static void glDeleteTextures(int id) {
        rejectExitCapture();
        deferDeleteTexture(id);
        onDeleteTexture(id);
    }

    /** Clears every texture unit and image unit binding that still names {@code id}. */
    static void clearTextureBindings(GLContextState glCtx, int id) {
        for (int i = 0; i <= glCtx.maxBoundTextureUnit; i++) {
            if (glCtx.textures.getTextureUnitBindings(i).getBinding() == id) {
                mod(glCtx.textures.getTextureUnitBindings(i)).setBinding(0);
            }
        }
        for (int i = 0; i <= glCtx.maxBoundImageUnit; i++) {
            final ImageUnitBinding image = glCtx.imageUnits.get(i);
            if (image != null && image.getTexture() == id) {
                image.reset();
            }
        }
    }

    public static int glGenTextures() {
        flushDeferredTextureDeletes();
        return EXECUTOR.genTextures();
    }

    public static void glGenTextures(IntBuffer textures) {
        flushDeferredTextureDeletes();
        EXECUTOR.genTextures(textures);
    }

    /**
     * Whether {@code param} is a value GL defines for an enum-valued texture
     * parameter: the six minification filters, the two magnification filters
     * (a mipmap filter is GL_INVALID_ENUM there), and the wrap modes
     * (including the legacy GL_CLAMP the remap above rewrites and the
     * mirror-clamp spellings). Every other pname carries a number, not an
     * enum, and is left to its own seat. An undefined value is
     * GL_INVALID_ENUM with the parameter unchanged; recording it overwrote
     * the cached filter/wrap so glGetTexParameteri answered a refused value
     * back, and the executor record carried it too.
     */
    static boolean validTexParameterEnum(int pname, int param) {
        return switch (pname) {
            case GL11.GL_TEXTURE_MIN_FILTER -> param == GL11.GL_NEAREST || param == GL11.GL_LINEAR
                    || param == GL11.GL_NEAREST_MIPMAP_NEAREST || param == GL11.GL_LINEAR_MIPMAP_NEAREST
                    || param == GL11.GL_NEAREST_MIPMAP_LINEAR || param == GL11.GL_LINEAR_MIPMAP_LINEAR;
            case GL11.GL_TEXTURE_MAG_FILTER -> param == GL11.GL_NEAREST || param == GL11.GL_LINEAR;
            case GL11.GL_TEXTURE_WRAP_S, GL11.GL_TEXTURE_WRAP_T, GL12.GL_TEXTURE_WRAP_R ->
                    param == GL11.GL_REPEAT || param == GL11.GL_CLAMP
                    || param == GL12.GL_CLAMP_TO_EDGE || param == 0x812D || param == 0x8370
                    || param == 0x8742 || param == 0x8743 || param == 0x8912;
            default -> true;
        };
    }

    public static void glTexParameter(int target, int pname, IntBuffer params) {
        rejectExitCapture();
        final int first = params.remaining() >= 1 ? params.get(params.position()) : 0;
        if (handleRemovedTexParam(target, pname, first)) return;
        if (params.remaining() >= 1 && !validTexParameterEnum(pname, first)) return;
        if (params.remaining() >= 1) applyClampedFirstValue(target, pname, params, first);
        EXECUTOR.texParameteriv(target, pname, params);
    }

    /** Writes the clamp-remapped first element back and mirrors it into the 2D parameter cache. */
    private static void applyClampedFirstValue(int target, int pname, IntBuffer params, int val) {
        final int remapped = remapTexClamp(pname, val);
        if (remapped != val) params.put(params.position(), remapped);
        if (target == GL11.GL_TEXTURE_2D) updateTexParameteriCache(getBoundTextureInfo(), pname, remapped);
    }

    public static void glTexParameter(int target, int pname, FloatBuffer params) {
        rejectExitCapture();
        final float first = params.remaining() >= 1 ? params.get(params.position()) : 0f;
        if (handleRemovedTexParam(target, pname, (int) first)) return;
        if (params.remaining() >= 1 && !validTexParameterEnum(pname, Math.round(first))) return;
        if (params.remaining() >= 1) applyClampedFirstValue(target, pname, params, first);
        EXECUTOR.texParameterfv(target, pname, params);
    }

    /** Float twin of {@link #applyClampedFirstValue(int, int, IntBuffer, int)}. */
    private static void applyClampedFirstValue(int target, int pname, FloatBuffer params, float val) {
        final float remapped = remapTexClamp(pname, val);
        if (remapped != val) params.put(params.position(), remapped);
        if (target == GL11.GL_TEXTURE_2D) updateTexParameterfCache(getBoundTextureInfo(), pname, remapped);
    }

    public static void glTexParameteri(int target, int pname, int param) {
        rejectExitCapture();
        if (handleRemovedTexParam(target, pname, param)) return;
        final var clampedParam = remapTexClamp(pname, param);
        final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordTexParameteri(target, pname, clampedParam));
        if (mode == RecordMode.COMPILE) return;
        if (!validTexParameterEnum(pname, clampedParam)) return;
        if (getActiveTextureUnit() != 0) beforeUncapturedStateChange();
        if (target != GL11.GL_TEXTURE_2D) {
            EXECUTOR.texParameteri(target, pname, clampedParam);
            return;
        }
        if (!updateTexParameteriCache(getBoundTextureInfo(), pname, clampedParam)) return;

        EXECUTOR.texParameteri(target, pname, clampedParam);
    }

    public static void glTexParameterf(int target, int pname, float param) {
        rejectExitCapture();
        if (handleRemovedTexParam(target, pname, param > 0 ? (int) (param + 0.5f) : (int) (param - 0.5f))) return;
        final var clampedParam = remapTexClamp(pname, param);
        final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordTexParameterf(target, pname, clampedParam));
        if (mode == RecordMode.COMPILE) return;
        if (!validTexParameterEnum(pname, Math.round(clampedParam))) return;
        if (getActiveTextureUnit() != 0) beforeUncapturedStateChange();
        if (target != GL11.GL_TEXTURE_2D) {
            EXECUTOR.texParameterf(target, pname, clampedParam);
            return;
        }
        if (!updateTexParameterfCache(target, getBoundTextureForServerState(), pname, clampedParam)) return;

        EXECUTOR.texParameterf(target, pname, clampedParam);
    }

    public static int glGetTexParameteri(int target, int pname) {
        rejectExitCapture();
        if (target != GL11.GL_TEXTURE_2D || shouldBypassCache()) {
            return EXECUTOR.getTexParameteri(target, pname);
        }
        return getTexParameterOrDefault(getBoundTextureForServerState(), pname, () -> EXECUTOR.getTexParameteri(target, pname));
    }

    /** Cached-state queries cannot run while a display list compiles: fail with the query's own name. */
    private static void failIfRecordingNoCachedInfo(String function, int texture) {
        if (isRecordingDisplayList()) {
            throw new IllegalStateException(String.format(
                "%s called during display list recording with no cached TextureInfo for texture %d. " +
                "Cannot query OpenGL state during compilation!", function, texture));
        }
    }

    private static void failIfRecordingUncachedPname(String function, int pname, int texture) {
        if (isRecordingDisplayList()) {
            throw new IllegalStateException(String.format(
                "%s called during display list recording with uncached pname 0x%s for texture %d. " +
                "Cannot query OpenGL state during compilation!", function, Integer.toHexString(pname), texture));
        }
    }

    public static int glGetTexLevelParameteri(int target, int level, int pname) {
        rejectExitCapture();
        if (target != GL11.GL_TEXTURE_2D || shouldBypassCache()) {
            return EXECUTOR.getTexLevelParameteri(target, level, pname);
        }
        final TextureInfo info = TextureInfoCache.INSTANCE.getInfo(getBoundTextureForServerState());
        if (info == null) {
            failIfRecordingNoCachedInfo("glGetTexLevelParameteri", getBoundTextureForServerState());
            return EXECUTOR.getTexLevelParameteri(target, level, pname);
        }
        return switch (pname) {
            case GL11.GL_TEXTURE_WIDTH -> info.getWidth();
            case GL11.GL_TEXTURE_HEIGHT -> info.getHeight();
            case GL11.GL_TEXTURE_INTERNAL_FORMAT -> info.getInternalFormat();
            default -> {
                failIfRecordingUncachedPname("glGetTexLevelParameteri", pname, getBoundTextureForServerState());
                yield EXECUTOR.getTexLevelParameteri(target, level, pname);
            }
        };
    }

    public static void glGetTexImage(int target, int level, int format, int type, ByteBuffer pixels) {
        rejectExitCapture();
        if (!RenderSystem.isGLES()) {
            suspendPixelPackBuffer();
            EXECUTOR.getTexImage(target, level, format, type, pixels);
            restorePixelPackBuffer();
        } else {
            // No direct readback on GLES: go through the FBO blit path instead.
            getTexImageViaFboReadPixels(target, level, format, type, pixels);
        }
    }

    public static void glGetTexImage(int target, int level, int format, int type, IntBuffer pixels) {
        rejectExitCapture();
        if (!RenderSystem.isGLES()) {
            suspendPixelPackBuffer();
            EXECUTOR.getTexImage(target, level, format, type, pixels);
            restorePixelPackBuffer();
        } else {
            getTexImageViaFboReadPixels(target, level, format, type, pixels);
        }
    }

    public static void glBindTextureUnit(int unit, int texture) {
        if (isValidTextureUnit(unit, GL13.GL_TEXTURE0 + unit, "glBindTextureUnit")) bindTextureUnitByName(unit, texture);
    }

    /**
     * Binds a texture to a unit by name: the target comes from the texture itself, so a 3D or array name lands on its
     * own target instead of the 2D slot. A deferred name is rejected, and the unit switch is kept out of any display
     * list being recorded.
     */
    private static void bindTextureUnitByName(int unit, int texture) {
        if (GLSMTextureLifetime.isDeferredDelete(texture)) return;
        runWithPausedTextureUnit(unit, () -> {
            if (texture == 0) {
                // Read the target before the 2D unbind, which overwrites the unit's cached target.
                final int target = ctx().textures.getTextureUnitBindings(unit).getTarget();
                glBindTexture(GL11.GL_TEXTURE_2D, 0);
                if (!GLSMTextureLifetime.is2D(target)) glBindTexture(target, 0);
            } else {
                glBindTexture(GLSMTextureLifetime.targetOf(texture), texture);
            }
        });
    }

    public static void glTexSubImage2D(int target, int level, int xoffset, int yoffset, int width, int height, int format, int type, ByteBuffer pixels) {
        rejectExitCapture();
        // Dispatch census (#1608, q-1651): the GlStateManager route never passes the Hint dispatch.
        org.soutalab.facet.vulkan.CaptureUploadContext.facet$dispatchCensusBound("glsm", "glTexSubImage2D",
                target, level, xoffset, yoffset, width, height, getBoundTextureForServerState());
        // Class-identity instrument (#1608, q-1664): see the glTexImage2D hook.
        org.soutalab.facet.glcompat.backend.TextureIdentityLog.noteUploadIfRegionCaller(
                "glTexSubImage2D", getBoundTextureForServerState(), xoffset, yoffset, width, height);
        final int pixelType = remapPixelTypeForGLES(format, type);
        final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordComplexCommand(TexSubImage2DCmd.fromByteBuffer(target, level, xoffset, yoffset, width, height, format, pixelType, pixels, ctx().pixelUnpackState)));
        if (mode == RecordMode.COMPILE) return;
        runGpuBracket(GpuCommandType.TEX_SUB_IMAGE_2D, () -> getBoundTextureForGpuDiagnostics(), () -> packDimensions(width, height), true, () -> {
            if (shouldUseDSA(target)) {
                // Use DSA to upload directly to the texture - keeps GL binding state unchanged
                RenderSystem.textureSubImage2D(getBoundTextureForServerState(), target, level, xoffset, yoffset, width, height, format, pixelType, pixels);
            } else {
                // Non-main thread or proxy texture - use direct GL call
                EXECUTOR.texSubImage2D(target, level, xoffset, yoffset, width, height, format, pixelType, pixels);
            }
        });
        finishTexSubImage2D(target, level);

    }

    /** Post-upload bookkeeping for glTexSubImage2D: cache notice, then mipmap generation. */
    private static void finishTexSubImage2D(int target, int level) {
        TextureInfoCache.INSTANCE.onTexSubImage2D(target, level);
        maybeGenerateMipmap(target, level);
    }

    public static void glTexSubImage2D(int target, int level, int xoffset, int yoffset, int width, int height, int format, int type, IntBuffer pixels) {
        rejectExitCapture();
        // Dispatch census (#1608, q-1651): the GlStateManager route never passes the Hint dispatch.
        org.soutalab.facet.vulkan.CaptureUploadContext.facet$dispatchCensusBound("glsm", "glTexSubImage2D",
                target, level, xoffset, yoffset, width, height, getBoundTextureForServerState());
        final int pixelType = remapPixelTypeForGLES(format, type);
        final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordComplexCommand(TexSubImage2DCmd.fromIntBuffer(target, level, xoffset, yoffset, width, height, format, pixelType, pixels, ctx().pixelUnpackState)));
        if (mode == RecordMode.COMPILE) return;
        runGpuBracket(GpuCommandType.TEX_SUB_IMAGE_2D, () -> getBoundTextureForGpuDiagnostics(), () -> packDimensions(width, height), true, () -> {
            if (shouldUseDSA(target)) {
                RenderSystem.textureSubImage2D(getBoundTextureForServerState(), target, level, xoffset, yoffset, width, height, format, pixelType, pixels);
            } else {
                // Non-main thread or proxy texture - use direct GL call
                EXECUTOR.texSubImage2D(target, level, xoffset, yoffset, width, height, format, pixelType, pixels);
            }
        });
        finishTexSubImage2D(target, level);

    }

    public static void glTexSubImage2D(int target, int level, int xoffset, int yoffset, int width, int height, int format, int type, long pixels_buffer_offset) {
        rejectExitCapture();
        // Record the RAW caller arguments before the census and the pixel-type
        // remap below: playback re-enters this entry point and runs both once.
        final RecordMode recordMode = recordUnlessNone(() -> DisplayListManager.recordTexSubImage2DOffset(target, level, xoffset, yoffset, width, height, format, type, pixels_buffer_offset));
        if (recordMode == RecordMode.COMPILE) return;
        // Dispatch census (#1608, q-1651): the GlStateManager route never passes the Hint dispatch.
        org.soutalab.facet.vulkan.CaptureUploadContext.facet$dispatchCensusBound("glsm", "glTexSubImage2D",
                target, level, xoffset, yoffset, width, height, getBoundTextureForServerState());
        final int pixelType = remapPixelTypeForGLES(format, type);
        runGpuBracket(GpuCommandType.TEX_SUB_IMAGE_2D, () -> getBoundTextureForGpuDiagnostics(), () -> packDimensions(width, height), false, () -> {
            EXECUTOR.texSubImage2D(target, level, xoffset, yoffset, width, height, format, pixelType, pixels_buffer_offset);
        });
        finishTexSubImage2D(target, level);

    }

    /**
     * Hands out a native block for one packed BGRA upload of {@code width} x {@code height} pixels into the texture

     * bound to the active unit. Returns {@code null} when the tracked unpack state is not the default, because a padded

     * or offset upload cannot be described by this rectangle alone; the caller then uploads through
     * {@link #glTexSubImage2D}. Throws while a display list is recorded, since the block is released after the commit

     * and could not be replayed later.
     */
    public static TextureStaging beginTextureStaging(int level, int x, int y, int width, int height) {
        requireNotRecording("beginTextureStaging in display lists not supported");
        if (!ctx().pixelUnpackState.isDefault()) return null;
        return EXECUTOR.beginTextureStaging(level, x, y, width, height);
    }

    /**
     * Uploads the staged pixels and releases the block. The unpack buffer binding is suspended for the duration of the
     * upload so a producer's packed upload never lands in a bound pixel-unpack buffer.
     *
     * @return whether the backend issued the upload
     */
    public static boolean commitTextureStaging(TextureStaging staging) {
        requireNotRecording("commitTextureStaging in display lists not supported");
        suspendPixelUnpackBuffer();
        final boolean committed;
        try {
            committed = EXECUTOR.commitTextureStaging(staging);
        } finally {
            restorePixelUnpackBuffer();
        }
        if (committed) {
            TextureInfoCache.INSTANCE.onTexSubImage2D(GL11.GL_TEXTURE_2D, staging.level());
            maybeGenerateMipmap(GL11.GL_TEXTURE_2D, staging.level());
        }
        return committed;
    }

    /** Drops a staged block whose pixels are no longer wanted. */
    public static void abandonTextureStaging(TextureStaging staging) {
        EXECUTOR.abandonTextureStaging(staging);
    }

    /** Frees every block the backend keeps for reuse. */
    public static void trimTextureStaging() {
        EXECUTOR.trimTextureStaging();
    }

    public static void glCopyTexImage2D(int target, int level, int internalFormat, int x, int y, int width, int height, int border) {
        rejectExitCapture();
        final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordCopyTexImage2D(target, level, internalFormat, x, y, width, height, border));
        if (mode == RecordMode.COMPILE) return;
        runGpuBracket(GpuCommandType.COPY_TEX_IMAGE_2D, () -> getBoundTextureForGpuDiagnostics(), () -> packDimensions(width, height), false, () -> {
            EXECUTOR.copyTexImage2D(target, level, internalFormat, x, y, width, height, border);
        });
    }

    public static void glCopyTexSubImage2D(int target, int level, int xoffset, int yoffset, int x, int y, int width, int height) {
        rejectExitCapture();
        final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordCopyTexSubImage2D(target, level, xoffset, yoffset, x, y, width, height));
        if (mode == RecordMode.COMPILE) return;
        runGpuBracket(GpuCommandType.COPY_TEX_SUB_IMAGE_2D, () -> getBoundTextureForGpuDiagnostics(), () -> packDimensions(width, height), false, () -> {
            EXECUTOR.copyTexSubImage2D(target, level, xoffset, yoffset, x, y, width, height);
        });
    }

    public static void glPixelStorei(int pname, int param) {
        rejectExitCapture();
        final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordPixelStorei(pname, param));
        if (mode == RecordMode.COMPILE) return;
        if (!PixelStoreState.isKnownPname(pname)
                && (pname < 0x9127 || pname > 0x912E)) {
            // GL refuses a pixel-store pname outside the defined families
            // with GL_INVALID_ENUM. The compressed-block family
            // (GL_UNPACK_COMPRESSED_BLOCK_WIDTH..GL_PACK_COMPRESSED_BLOCK_SIZE,
            // 0x9127-0x912E) is defined but untracked here, so it stays
            // accepted without error exactly as before; only a truly
            // undefined pname is refused, and it moves no tracked state
            // (previously it fell through silently and the executor ledger
            // stored the bogus pname/value).
            EXECUTOR.recordError(GL11.GL_INVALID_ENUM);
            return;
        }
        if (PixelStoreState.isKnownPname(pname) && !PixelStoreState.isValidParam(pname, param)) {
            // GL refuses an illegal pixel-store value with GL_INVALID_VALUE and leaves the
            // tracked state everywhere untouched (the previously stored value still answers).
            EXECUTOR.recordError(GL11.GL_INVALID_VALUE);
            return;
        }
        if (isCachingEnabled()) {
            if (PixelStoreState.isPack(pname)) {
                ctx().pixelPackState = ctx().pixelPackState.with(pname, param);
            } else {
                ctx().pixelUnpackState = ctx().pixelUnpackState.with(pname, param);
            }
        }
        GlsmBufferState.current().pixelStore(pname, param);
        EXECUTOR.pixelStorei(pname, param);
    }

    public static void glCopyImageSubData(int srcName, int srcTarget, int srcLevel, int srcX, int srcY, int srcZ,
                                           int dstName, int dstTarget, int dstLevel, int dstX, int dstY, int dstZ,
                                           int srcWidth, int srcHeight, int srcDepth) {
        rejectExitCapture();
        runGpuBracket(GpuCommandType.COPY_IMAGE_SUB_DATA, () -> srcName, () -> dstName, false, () -> {
            EXECUTOR.copyImageSubData(srcName, srcTarget, srcLevel, srcX, srcY, srcZ,
                dstName, dstTarget, dstLevel, dstX, dstY, dstZ, srcWidth, srcHeight, srcDepth);
        });
    }

    /**
     * Reads a texture into the bound pixel-pack buffer at a byte offset. Unlike the client-buffer
     * overloads, this must preserve the PBO binding so that offset zero is not a null CPU pointer.
     */
    public static void glGetTexImage(int target, int level, int format, int type, long pixelBufferOffset) {
        rejectExitCapture();
        EXECUTOR.getTexImage(target, level, format, type, pixelBufferOffset);
    }

    public static void trackMaxBoundTextureUnit(int unit) {
            final GLContextState glCtx = ctx();
            if (unit > glCtx.maxBoundTextureUnit) glCtx.maxBoundTextureUnit = unit;
        }

    public static int getActiveTextureUnitForServerState() {
            if (isCachingEnabled()) {
                return getActiveTextureUnit();
            }
            return EXECUTOR.getInteger(GL13.GL_ACTIVE_TEXTURE) - GL13.GL_TEXTURE0;
        }

    public static int getBoundTextureForServerState() {
            // Every target shares the unit's single slot, so the cached name answers for 2D only while the slot
            // holds a 2D target. After a 1D/3D/array bind the driver keeps a separate 2D binding that the vanilla
            // per-unit name cache can leave in place without a rebind reaching GLSM.
            return cachedBoundTexture(GLSMTextureLifetime::is2D,
                () -> EXECUTOR.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        }

    /**
     * Get the texture bound to {@code target} on the active texture unit for server-side state operations.

     * Every target shares the unit's single cached slot, so the cached name answers only while the slot holds
     * exactly this target; for any other target the driver keeps a separate binding the slot cannot see, and
     * the query falls through to the backend's own binding query for that target (the shape the 2D reader
     * above already uses when the slot holds a non-2D target).
     */
    public static int getBoundTextureForTargetForServerState(int target) {
            return cachedBoundTexture(slotTarget -> slotTarget == target,
                () -> EXECUTOR.getInteger(TextureTargets.bindingQuery(target)));
        }

    public static int getBoundTextureForServerState(int unit) {
            if (!isCachingEnabled()) return -1;
            final TextureBindingStack binding = ctx().textures.getTextureUnitBindings(unit);
            if (GLSMTextureLifetime.is2D(binding.getTarget())) return binding.getBinding();
            // A non-2D bind owns the unit's single slot, so the driver keeps the 2D binding that a vanilla name cache can
            // leave in place. Reading it needs the unit active; the switch stays out of any display list being recorded.
            return readWithPausedTextureUnit(unit, () -> EXECUTOR.getInteger(GL11.GL_TEXTURE_BINDING_2D));
        }

    public static void glActiveTextureARB(int texture) {
            switchActiveTextureUnit(texture, GLSMTextures::getActiveTextureUnit,
                    () -> ctx().activeTextureUnit, "glActiveTextureARB");
        }

    public static int glCreateTextures(int target) {
            requireContext("glCreateTextures");
            final int texture = EXECUTOR.createTextures(target);
            TextureInfoCache.INSTANCE.getInfo(texture).setTarget(target);
            GLSMTextureLifetime.recordTarget(texture, target);
            return texture;
        }

    public static void enableTexture() {
            setTexture2DEnabled(true);
        }

    public static void disableTexture() {
            setTexture2DEnabled(false);
        }

    public static void setFilter(boolean bilinear, boolean mipmap) {
            // A mipmapped min filter always selects the trilinear constant, bilinear or not.
            final int minFilter = mipmap ? GL11.GL_LINEAR_MIPMAP_LINEAR : (bilinear ? GL11.GL_LINEAR : GL11.GL_NEAREST);
            final int magFilter = bilinear ? GL11.GL_LINEAR : GL11.GL_NEAREST;
            glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, minFilter);
            glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, magFilter);
        }

    public static boolean updateTexParameteriCache(int target, int texture, int pname, int param) {
        rejectExitCapture();
            // An undefined enum is refused for every target, not only the cached 2D one:
            // the DSA routes rely on this return to keep the executor record clean.
            if (!validTexParameterEnum(pname, param)) return false;
            // Only 2D textures carry a cached parameter set; every other target passes through.
            if (target == GL11.GL_TEXTURE_2D) return updateTexParameteriCache(TextureInfoCache.INSTANCE.getInfo(texture), pname, param);
            return true;
        }

    static boolean updateTexParameteriCache(TextureInfo info, int pname, int param) {
            if (!validTexParameterEnum(pname, param)) return false;
            if (info == null) return true;
            switch (pname) {
                case GL11.GL_TEXTURE_MIN_FILTER -> {
                    if (!applyCachedIntParam(info::getMinFilter, info::setMinFilter, param)) return false;
                }
                case GL11.GL_TEXTURE_MAG_FILTER -> {
                    if (!applyCachedIntParam(info::getMagFilter, info::setMagFilter, param)) return false;
                }
                case GL11.GL_TEXTURE_WRAP_S -> {
                    if (!applyCachedIntParam(info::getWrapS, info::setWrapS, param)) return false;
                }
                case GL11.GL_TEXTURE_WRAP_T -> {
                    if (!applyCachedIntParam(info::getWrapT, info::setWrapT, param)) return false;
                }
                case GL12.GL_TEXTURE_BASE_LEVEL -> {
                    if (!applyCachedIntParam(info::getBaseLevel, info::setBaseLevel, param)) return false;
                }
                case GL12.GL_TEXTURE_MAX_LEVEL -> {
                    if (!applyCachedIntParam(info::getMaxLevel, info::setMaxLevel, param)) return false;
                }
                case GL12.GL_TEXTURE_MIN_LOD -> {
                    if (!applyCachedIntParam(info::getMinLod, info::setMinLod, param)) return false;
                }
                case GL12.GL_TEXTURE_MAX_LOD -> {
                    if (!applyCachedIntParam(info::getMaxLod, info::setMaxLod, param)) return false;
                }
            }
            return true;
        }

    public static boolean updateTexParameterfCache(int target, int texture, int pname, float param) {
        rejectExitCapture();
            // Enum pnames round like glTexParameterf; an undefined value is refused
            // for every target so the DSA float route cannot record it either.
            if (!validTexParameterEnum(pname, Math.round(param))) return false;
            if (target == GL11.GL_TEXTURE_2D) return updateTexParameterfCache(TextureInfoCache.INSTANCE.getInfo(texture), pname, param);
            return true;
        }

    static boolean updateTexParameterfCache(TextureInfo info, int pname, float param) {
            if (!validTexParameterEnum(pname, Math.round(param))) return false;
            if (info == null) return true;
            switch (pname) {
                case EXTTextureFilterAnisotropic.GL_TEXTURE_MAX_ANISOTROPY_EXT -> {
                    if (!applyCachedFloatParam(info::getMaxAnisotropy, info::setMaxAnisotropy, param)) return false;
                }
                case GL14.GL_TEXTURE_LOD_BIAS -> {
                    if (!applyCachedFloatParam(info::getLodBias, info::setLodBias, param)) return false;
                }
            }
            return true;
        }

    public static float glGetTexParameterf(int target, int pname) {
        rejectExitCapture();
            if (target != GL11.GL_TEXTURE_2D || shouldBypassCache()) {
                return EXECUTOR.getTexParameterf(target, pname);
            }
            final int boundTexture = getBoundTextureForServerState();
            final TextureInfo info = TextureInfoCache.INSTANCE.getInfo(boundTexture);
            if(info == null) {
                failIfRecordingNoCachedInfo("glGetTexParameterf", boundTexture);
                return EXECUTOR.getTexParameterf(target, pname);
            }

            return switch (pname) {
                case EXTTextureFilterAnisotropic.GL_TEXTURE_MAX_ANISOTROPY_EXT -> info.getMaxAnisotropy();
                case GL14.GL_TEXTURE_LOD_BIAS -> info.getLodBias();
                default -> {
                    failIfRecordingUncachedPname("glGetTexParameterf", pname, boundTexture);
                    yield EXECUTOR.getTexParameterf(target, pname);
                }
            };
        }

    public static void glTexStorage2D(int target, int levels, int internalFormat, int width, int height) {
        rejectExitCapture();
            int texture = getBoundTextureForGpuDiagnostics();
            runGpuBracket(GpuCommandType.TEX_STORAGE_2D, () -> texture, () -> packDimensions(width, height), false, () -> {
                EXECUTOR.texStorage2D(target, levels, internalFormat, width, height);
            });
        }

    public static void glClearTexImage(int texture, int level, int format, int type, ByteBuffer data) {
        rejectExitCapture();
            runGpuBracket(GpuCommandType.CLEAR_TEX_IMAGE, () -> texture, () -> level, false, () -> {
                EXECUTOR.clearTexImage(texture, level, format, type, data);
            });
        }

    public static void glBindSampler(int unit, int sampler) {
        // Sampling state is not part of the captured draw state, so an open batch has to drain first.
        beforeUncapturedStateChange();
        RenderSystem.bindSamplerNow(unit, sampler);
    }

    public static void glBindSamplers(int first, IntBuffer samplers) {
        if (samplers != null) glBindSamplers(first, samplers.remaining(), samplers);
    }

    public static void glBindSamplers(int first, int count, IntBuffer samplers) {
        if (samplers == null) {
            bindNamesByUnit(first, count, i -> 0, GLSMTextures::glBindSampler);
            return;
        }
        requireRemaining(samplers, count);
        final int base = samplers.position();
        bindNamesByUnit(first, count, i -> samplers.get(base + i), GLSMTextures::glBindSampler);
    }

    public static void glBindSamplers(int first, int[] samplers) {
        if (samplers == null) return;
        bindNamesByUnit(first, samplers.length, i -> samplers[i], GLSMTextures::glBindSampler);
    }

    // Vector spellings (e97): these used to fall into the capture table's no-op
    // rows (fv was not registered at all), so a mod setting wrap/filter/border
    // through the vector form silently lost the state the scalar form kept.
    private static final int GL_TEXTURE_BORDER_COLOR = 0x1004;

    public static void glSamplerParameteriv(int sampler, int pname, IntBuffer params) {
        rejectExitCapture();
        EXECUTOR.samplerParameteriv(sampler, pname, readInts(params, samplerParamCount(pname)));
    }

    public static void glSamplerParameteriv(int sampler, int pname, int[] params) {
        rejectExitCapture();
        EXECUTOR.samplerParameteriv(sampler, pname, params);
    }

    public static void glSamplerParameterfv(int sampler, int pname, float[] params) {
        rejectExitCapture();
        EXECUTOR.samplerParameterfv(sampler, pname, params);
    }

    // The sampler vector marshalling scratch pair (#1822 next87): the Buffer
    // forms below and the capture name router's glSamplerParameter cases used
    // to allocate a fresh int[n] / float[n] on every call. The sole consumer
    // chain (DirectGlExecutor -> DirectGlResourceStore.samplerParameteriv /
    // samplerParameterfv) reads params[0] for scalar pnames and copies four
    // components for the border color, synchronously, and never retains the
    // array, so both marshalling families refill this shared pair instead.
    // The width is fixed at four: samplerParamCount never exceeds it, and
    // the border branch of the consumer only runs for the pname whose
    // marshalling width is four. Thread-local because capture arrivals are
    // not confined to one thread (the ClientArrayRange precedent).
    private static final ThreadLocal<int[]> SAMPLER_INT_SCRATCH =
            ThreadLocal.withInitial(() -> new int[4]);
    private static final ThreadLocal<float[]> SAMPLER_FLOAT_SCRATCH =
            ThreadLocal.withInitial(() -> new float[4]);

    /** The shared int scratch the sampler vector marshalling sites refill. */
    public static int[] facet$samplerIntScratch() {
        return SAMPLER_INT_SCRATCH.get();
    }

    /** The shared float scratch the sampler vector marshalling sites refill. */
    public static float[] facet$samplerFloatScratch() {
        return SAMPLER_FLOAT_SCRATCH.get();
    }

    /** Refills the int scratch from a guest buffer without moving its position. */
    public static int[] facet$fillSamplerInts(IntBuffer params, int n) {
        int[] values = SAMPLER_INT_SCRATCH.get();
        for (int i = 0; i < n && i < params.remaining(); i++) values[i] = params.get(params.position() + i);
        return values;
    }

    /** Refills the float scratch from a guest buffer without moving its position. */
    public static float[] facet$fillSamplerFloats(FloatBuffer params, int n) {
        float[] values = SAMPLER_FLOAT_SCRATCH.get();
        for (int i = 0; i < n && i < params.remaining(); i++) values[i] = params.get(params.position() + i);
        return values;
    }

    private static int[] readInts(IntBuffer params, int n) {
        return facet$fillSamplerInts(params, n);
    }

    private static float[] readFloats(FloatBuffer params, int n) {
        return facet$fillSamplerFloats(params, n);
    }

    public static int glGetSamplerParameteri(int sampler, int pname) {
        rejectExitCapture();
        return EXECUTOR.getSamplerParameteri(sampler, pname);
    }

    public static float glGetSamplerParameterf(int sampler, int pname) {
        rejectExitCapture();
        return EXECUTOR.getSamplerParameterf(sampler, pname);
    }

    public static void glGetSamplerParameteriv(int sampler, int pname, IntBuffer params) {
        rejectExitCapture();
        readSamplerParameteriv(pname, params,
            () -> EXECUTOR.getSamplerBorderColorIScratch(sampler),
            () -> EXECUTOR.getSamplerParameteri(sampler, pname));
    }

    public static int[] glGetSamplerBorderColorI(int sampler) {
        rejectExitCapture();
        return EXECUTOR.getSamplerBorderColorI(sampler);
    }

    public static float[] glGetSamplerBorderColor(int sampler) {
        rejectExitCapture();
        return EXECUTOR.getSamplerBorderColor(sampler);
    }

    /**
     * The refill-scratch form of {@link #glGetSamplerBorderColorI}: the
     * store's per-thread shared {@code int[4]}, refilled on every call. Only
     * for callers that read the four components synchronously and retain
     * nothing (the capture name router and the GL-less hint's sampler query
     * do exactly that); every other caller keeps the copying form above.
     */
    public static int[] facet$getSamplerBorderColorIScratch(int sampler) {
        rejectExitCapture();
        return EXECUTOR.getSamplerBorderColorIScratch(sampler);
    }

    /** The float twin of {@link #facet$getSamplerBorderColorIScratch}. */
    public static float[] facet$getSamplerBorderColorScratch(int sampler) {
        rejectExitCapture();
        return EXECUTOR.getSamplerBorderColorScratch(sampler);
    }

    public static void glGetSamplerParameterfv(int sampler, int pname, FloatBuffer params) {
        rejectExitCapture();
        readSamplerParameterfv(pname, params,
            () -> EXECUTOR.getSamplerBorderColorScratch(sampler),
            () -> EXECUTOR.getSamplerParameterf(sampler, pname));
    }

    public static void glBindTextures(int first, IntBuffer textures) {
        if (textures != null) glBindTextures(first, textures.remaining(), textures);
    }

    public static void glBindTextures(int first, int count, IntBuffer textures) {
        if (first < 0 || !isValidTextureUnit(first + count - 1, GL13.GL_TEXTURE0 + first + count - 1, "glBindTextures")) return;
        if (textures != null) requireRemaining(textures, count);
        bindNamesByUnit(first, count,
            i -> textures == null ? 0 : textures.get(textures.position() + i),
            GLSMTextures::bindTextureUnitByName);
    }

    public static void glBindTextures(int first, int[] textures) {
        if (textures != null) glBindTextures(first, textures.length, IntBuffer.wrap(textures));
    }

    public static void glBindMultiTextureEXT(int texunit, int target, int texture) {
        final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordBindMultiTextureEXT(texunit, target, texture));
        if (mode == RecordMode.COMPILE) return;
        if (isValidTextureUnit(texunit - GL13.GL_TEXTURE0, texunit, "glBindMultiTextureEXT")) {
            final int saved = authoritativeActiveTextureUnit();
            glActiveTexture(texunit);
            glBindTexture(target, texture);
            glActiveTexture(GL13.GL_TEXTURE0 + saved);
        }
    }

    /** {@return whether {@code texture} names a texture unit this state machine holds}. */
    public static boolean isValidTextureUnit(int texture) {
        final int unit = texture - GL13.GL_TEXTURE0;
        return unit >= 0 && unit < GLStateManager.MAX_TEXTURE_UNITS;
    }

    private static boolean isValidTextureUnit(int unit, int rawEnum, String function) {
        if (unit >= 0 && unit < GLStateManager.MAX_TEXTURE_UNITS) return true;
        warnOnce(function + rawEnum, "{}({}) is not a valid texture unit enum (expected GL_TEXTURE0..GL_TEXTURE{}); ignoring", function, rawEnum, GLStateManager.MAX_TEXTURE_UNITS - 1);
        return false;
    }

    private static void requireRemaining(IntBuffer buffer, int count) {
        if (buffer.remaining() < count) throw new IllegalArgumentException("Number of remaining buffer elements is " + buffer.remaining() + ", must be at least " + count);
    }

    public static void glTexImage1D(int target, int level, int internalformat, int width, int border, int format, int type, ByteBuffer pixels) {
        rejectExitCapture();
            final int internalFormat = changeFormatIfDeprecated(internalformat);
            final int pixelType = remapUploadType(internalFormat, format, type);
            final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordComplexCommand(TexImage1DCmd.fromByteBuffer(target, level, internalFormat, width, border, format, pixelType, pixels, ctx().pixelUnpackState)));
            if (mode == RecordMode.COMPILE) return;
            suspendPixelUnpackBuffer();
            EXECUTOR.texImage1D(target, level, internalFormat, width, border, format, pixelType, pixels);
            restorePixelUnpackBuffer();
        }

    public static void glTexImage3D(int target, int level, int internalformat, int width, int height, int depth, int border, int format, int type, ByteBuffer pixels) {
        rejectExitCapture();
            final int internalFormat = changeFormatIfDeprecated(internalformat);
            final int pixelType = remapUploadType(internalFormat, format, type);
            final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordComplexCommand(TexImage3DCmd.fromByteBuffer(target, level, internalFormat, width, height, depth, border, format, pixelType, pixels, ctx().pixelUnpackState)));
            if (mode == RecordMode.COMPILE) return;
            runGpuBracket(GpuCommandType.TEX_IMAGE_3D, () -> target, () -> packDimensions(width, height), true, () -> {
                EXECUTOR.texImage3D(target, level, internalFormat, width, height, depth, border, format, pixelType, pixels);
            });
        }

    public static void glTexImage3D(int target, int level, int internalformat, int width, int height, int depth, int border, int format, int type, IntBuffer pixels) {
        rejectExitCapture();
            final int internalFormat = changeFormatIfDeprecated(internalformat);
            final int pixelType = remapUploadType(internalFormat, format, type);
            final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordComplexCommand(TexImage3DCmd.fromIntBuffer(target, level, internalFormat, width, height, depth, border, format, pixelType, pixels, ctx().pixelUnpackState)));
            if (mode == RecordMode.COMPILE) return;
            runGpuBracket(GpuCommandType.TEX_IMAGE_3D, () -> target, () -> packDimensions(width, height), true, () -> {
                EXECUTOR.texImage3D(target, level, internalFormat, width, height, depth, border, format, pixelType, pixels);
            });
        }

    public static void glTexSubImage1D(int target, int level, int xoffset, int width, int format, int type, ByteBuffer pixels) {
        rejectExitCapture();
            final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordComplexCommand(TexSubImage1DCmd.fromByteBuffer(target, level, xoffset, width, format, type, pixels, ctx().pixelUnpackState)));
            if (mode == RecordMode.COMPILE) return;
            suspendPixelUnpackBuffer();
            EXECUTOR.texSubImage1D(target, level, xoffset, width, format, type, pixels);
            restorePixelUnpackBuffer();
        }

    public static void glTexSubImage3D(int target, int level, int xoffset, int yoffset, int zoffset, int width, int height, int depth, int format, int type, ByteBuffer pixels) {
        rejectExitCapture();
            final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordComplexCommand(TexSubImage3DCmd.fromByteBuffer(target, level, xoffset, yoffset, zoffset, width, height, depth, format, type, pixels, ctx().pixelUnpackState)));
            if (mode == RecordMode.COMPILE) return;
            runGpuBracket(GpuCommandType.TEX_SUB_IMAGE_3D, () -> target, () -> packDimensions(width, height), true, () -> {
                EXECUTOR.texSubImage3D(target, level, xoffset, yoffset, zoffset, width, height, depth, format, type, pixels);
            });
        }

    public static void glCopyTexImage1D(int target, int level, int internalFormat, int x, int y, int width, int border) {
        rejectExitCapture();
            final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordCopyTexImage1D(target, level, internalFormat, x, y, width, border));
            if (mode == RecordMode.COMPILE) return;
            EXECUTOR.copyTexImage1D(target, level, internalFormat, x, y, width, border);
        }

    public static void glCopyTexSubImage1D(int target, int level, int xoffset, int x, int y, int width) {
        rejectExitCapture();
            final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordCopyTexSubImage1D(target, level, xoffset, x, y, width));
            if (mode == RecordMode.COMPILE) return;
            EXECUTOR.copyTexSubImage1D(target, level, xoffset, x, y, width);
        }

    public static void glCopyTexSubImage3D(int target, int level, int xoffset, int yoffset, int zoffset, int x, int y, int width, int height) {
        rejectExitCapture();
            final RecordMode mode = recordUnlessNone(() -> DisplayListManager.recordCopyTexSubImage3D(target, level, xoffset, yoffset, zoffset, x, y, width, height));
            if (mode == RecordMode.COMPILE) return;
            EXECUTOR.copyTexSubImage3D(target, level, xoffset, yoffset, zoffset, x, y, width, height);
        }

    public static void glGenerateMipmap(int target) {
        rejectExitCapture();
            runGpuBracket(GpuCommandType.GENERATE_MIPMAP, () -> getBoundTextureForGpuDiagnostics(), () -> target, false, () -> {
                EXECUTOR.generateMipmap(target);
            });
        }

    /** The three wrap coordinates are the only parameters whose legacy GL_CLAMP value is rewritten. */
    private static boolean isWrapParameter(int pname) {
            return pname == GL11.GL_TEXTURE_WRAP_S || pname == GL11.GL_TEXTURE_WRAP_T || pname == GL12.GL_TEXTURE_WRAP_R;
        }

    public static int remapTexClamp(int pname, int param) {
            return isWrapParameter(pname) && param == GL11.GL_CLAMP ? GL12.GL_CLAMP_TO_EDGE : param;
        }

    public static float remapTexClamp(int pname, float param) {
            return isWrapParameter(pname) && (int) param == GL11.GL_CLAMP ? (float) GL12.GL_CLAMP_TO_EDGE : param;
        }

    public static void remapTexClampBuffer(int pname, IntBuffer params) {
            if (params.remaining() < 1) return;
            final int pos = params.position();
            // Writing the remapped value back unconditionally is a no-op when the clamp does not apply.
            params.put(pos, remapTexClamp(pname, params.get(pos)));
        }

    public static void glBindImageTexture(int unit, int texture, int level, boolean layered, int layer, int access, int format) {
        rejectExitCapture();
        // A deferred name cannot take an image binding until something binds it again, which reclaims it.
        if (GLSMTextureLifetime.isDeferredDelete(texture)) return;
        trackImageUnitBinding(ctx(), unit, texture, level, layered, layer, access, format);
        EXECUTOR.bindImageTexture(unit, texture, level, layered, layer, access, format);
    }

    public static void glBindImageTextures(int first, int count, IntBuffer textures) {
        if (first < 0 || count < 0) return;
        // Reading the last unit allocates the lazily sized table, so the range check also sizes it.
        if (count > 0 && ctx().imageUnits.get(first + count - 1) == null) return;
        if (textures != null) requireRemaining(textures, count);
        bindNamesByUnit(first, count,
            i -> textures == null ? 0 : textures.get(textures.position() + i),
            GLSMTextures::bindImageUnitByName);
    }

    public static void glBindImageTextures(int first, IntBuffer textures) {
        if (textures != null) glBindImageTextures(first, textures.remaining(), textures);
    }

    public static void glBindImageTextures(int first, int[] textures) {
        if (textures != null) glBindImageTextures(first, textures.length, IntBuffer.wrap(textures));
    }

    /**
     * Binds a whole texture to an image unit: level 0, layered for array, cube and multisample-array targets, and
     * read-write access in the texture's own internal format. A deferred name is rejected, and a format the driver
     * cannot bind as an image is skipped.
     */
    private static void bindImageUnitByName(int unit, int texture) {
        if (texture == 0) {
            // Clearing a unit still goes through the full bind so the tracked state stays consistent.
            glBindImageTexture(unit, 0, 0, false, 0, GL15.GL_READ_ONLY, GL30.GL_R8);
        } else if (!GLSMTextureLifetime.isDeferredDelete(texture)) {
            final int format = TextureInfoCache.INSTANCE.getInfo(texture).getInternalFormat();
            if (isImageFormat(format)) {
                glBindImageTexture(unit, texture, 0, isLayeredImageTarget(GLSMTextureLifetime.targetOf(texture)), 0, GL15.GL_READ_WRITE, format);
            }
        }
    }

    private static boolean isImageFormat(int format) {
        return switch (format) {
            case GL30.GL_RGBA32F, GL30.GL_RGBA16F, GL30.GL_RG32F, GL30.GL_RG16F, GL30.GL_R11F_G11F_B10F, GL30.GL_R32F, GL30.GL_R16F,
                 GL30.GL_RGBA32UI, GL30.GL_RGBA16UI, GL33.GL_RGB10_A2UI, GL30.GL_RGBA8UI, GL30.GL_RG32UI, GL30.GL_RG16UI, GL30.GL_RG8UI, GL30.GL_R32UI, GL30.GL_R16UI, GL30.GL_R8UI,
                 GL30.GL_RGBA32I, GL30.GL_RGBA16I, GL30.GL_RGBA8I, GL30.GL_RG32I, GL30.GL_RG16I, GL30.GL_RG8I, GL30.GL_R32I, GL30.GL_R16I, GL30.GL_R8I,
                 GL11.GL_RGBA16, GL11.GL_RGB10_A2, GL11.GL_RGBA8, GL30.GL_RG16, GL30.GL_RG8, GL30.GL_R16, GL30.GL_R8,
                 GL31.GL_RGBA16_SNORM, GL31.GL_RGBA8_SNORM, GL31.GL_RG16_SNORM, GL31.GL_RG8_SNORM, GL31.GL_R16_SNORM, GL31.GL_R8_SNORM -> true;
            default -> false;
        };
    }

    // ARB/NV bindless-texture handles (e254 census): the extension is not advertised
    // (the capability fields read false and the extension whitelist omits it), and the
    // engine's internal bindless table mints no GL handles a mod could hold. Before
    // this seat every raw spelling fell into the counted fallback, so a mod that called
    // anyway got a silent 0/false and its resident/uniform writes vanished unnamed.
    // The honest answers: no handle is ever minted (0, the invalid handle), no handle
    // is resident, and making one resident or writing one into a uniform is refused
    // by name through the shared guard instead of being silently dropped.
    private static final String BINDLESS_MSG =
            "ARB/NV bindless texture handles are not available in this engine.";

    // ---- generated-from-spec delegation surface (cleanroom q-1336) ----
    // One-line delegations re-emitted sorted by name from the GL API
    // surface spec; bodies are single calls into facet's own executor
    // or the substantive cores above.
    public static void forcePixelUnpackState(PixelStoreState target) { PixelStoreState.applyDiff(ctx().pixelUnpackState, target, false); }
    public static int getActiveTextureUnit() { return ctx().activeTextureUnit.getValue(); }
    public static IntegerStateStack getActiveTextureUnitStack() { return ctx().activeTextureUnit; }
    public static int getClientActiveTextureUnit() { return ctx().clientActiveTextureUnit; }
    public static ImageUnitBinding getImageUnitBinding(int unit) { return ctx().imageUnits.get(unit); }
    public static int getMaxBoundTextureUnit() { return ctx().maxBoundTextureUnit; }
    public static TextureUnitArray getTextures() { return ctx().textures; }
    public static void glCreateTextures(int target, IntBuffer textures) { fillNames(textures, () -> glCreateTextures(target)); }
    public static void glCreateTextures(int target, int[] textures) { fillNames(textures, () -> glCreateTextures(target)); }
    public static void glDeleteSamplers(IntBuffer samplers) { forEachName(samplers, GLSMTextures::glDeleteSamplers); }
    public static void glDeleteSamplers(int sampler) { rejectExitCapture(); EXECUTOR.deleteSamplers(sampler); }
    public static void glDeleteSamplers(int[] samplers) { forEachName(samplers, GLSMTextures::glDeleteSamplers); }
    public static void glDeleteTextures(IntBuffer ids) { rejectExitCapture(); forEachName(ids, id -> { deferDeleteTexture(id); onDeleteTexture(id); }); }
    public static void glDeleteTextures(int[] ids) { rejectExitCapture(); forEachName(ids, GLSMTextures::glDeleteTextures); }
    public static int glGenSamplers() { return EXECUTOR.genSamplers(); }
    public static void glGenSamplers(IntBuffer samplers) { requireContext("glGenSamplers"); fillNames(samplers, EXECUTOR::genSamplers); }
    public static void glGenSamplers(int[] samplers) { requireContext("glGenSamplers"); fillNames(samplers, EXECUTOR::genSamplers); }
    public static void glGenTextures(int[] textures) { requireContext("glGenTextures"); flushDeferredTextureDeletes(); fillNames(textures, EXECUTOR::genTextures); }
    public static long glGetImageHandle(int texture, int level, boolean layered, int layer, int format) { return 0L; }
    public static void glGetSamplerParameterIiv(int sampler, int pname, IntBuffer params) { glGetSamplerParameteriv(sampler, pname, params); }
    public static void glGetSamplerParameterIuiv(int sampler, int pname, IntBuffer params) { glGetSamplerParameteriv(sampler, pname, params); }
    public static long glGetTextureHandle(int texture) { return 0L; }
    public static long glGetTextureSamplerHandle(int texture, int sampler) { return 0L; }
    public static boolean glIsImageHandleResident(long handle) { return false; }
    public static boolean glIsSampler(int sampler) { rejectExitCapture(); return EXECUTOR.isSampler(sampler); }
    public static boolean glIsTexture(int texture) { rejectExitCapture(); return !GLSMTextureLifetime.isDeferredDelete(texture) && EXECUTOR.isTexture(texture); }
    public static boolean glIsTextureHandleResident(long handle) { return false; }
    public static void glMakeImageHandleNonResident(long handle) { GLSMDraws.guardUnsupportedFFP("glMakeImageHandleNonResident", BINDLESS_MSG); }
    public static void glMakeImageHandleResident(long handle, int access) { GLSMDraws.guardUnsupportedFFP("glMakeImageHandleResident", BINDLESS_MSG); }
    public static void glMakeTextureHandleNonResident(long handle) { GLSMDraws.guardUnsupportedFFP("glMakeTextureHandleNonResident", BINDLESS_MSG); }
    public static void glMakeTextureHandleResident(long handle) { GLSMDraws.guardUnsupportedFFP("glMakeTextureHandleResident", BINDLESS_MSG); }
    public static void glPixelStoref(int pname, float param) { glPixelStorei(pname, param < 0 ? -Math.round(-param) : Math.round(param)); }
    public static void glProgramUniformHandleui64(int program, int location, long value) { GLSMDraws.guardUnsupportedFFP("glProgramUniformHandleui64", BINDLESS_MSG); }
    public static void glProgramUniformHandleui64v(int program, int location, int count, long address) { GLSMDraws.guardUnsupportedFFP("glProgramUniformHandleui64v", BINDLESS_MSG); }
    public static void glSamplerParameterIiv(int sampler, int pname, IntBuffer params) { glSamplerParameteriv(sampler, pname, params); }
    public static void glSamplerParameterIiv(int sampler, int pname, int[] params) { glSamplerParameteriv(sampler, pname, params); }
    public static void glSamplerParameterIuiv(int sampler, int pname, IntBuffer params) { glSamplerParameteriv(sampler, pname, params); }
    public static void glSamplerParameterIuiv(int sampler, int pname, int[] params) { glSamplerParameteriv(sampler, pname, params); }
    public static void glSamplerParameterf(int sampler, int pname, float param) { rejectExitCapture(); EXECUTOR.samplerParameterf(sampler, pname, param); }
    public static void glSamplerParameterfv(int sampler, int pname, FloatBuffer params) { rejectExitCapture(); EXECUTOR.samplerParameterfv(sampler, pname, readFloats(params, samplerParamCount(pname))); }
    public static void glSamplerParameteri(int sampler, int pname, int param) { rejectExitCapture(); EXECUTOR.samplerParameteri(sampler, pname, param); }
    public static void glUniformHandleui64(int location, long value) { GLSMDraws.guardUnsupportedFFP("glUniformHandleui64", BINDLESS_MSG); }
    public static void glUniformHandleui64v(int location, int count, long address) { GLSMDraws.guardUnsupportedFFP("glUniformHandleui64v", BINDLESS_MSG); }
    public static GLESTexImageRemap remapTexImageForGLES(int internalformat, int format, int type) { return new GLESTexImageRemap(GLESFormatRemap.apply(internalformat, format, type, RenderSystem.isGLES())); }
    public static void restorePixelUnpackState(PixelStoreState applied) { PixelStoreState.applyDiff(applied, ctx().pixelUnpackState, false); }
    public static void setActiveTexture(int textureUnit) { glActiveTexture(textureUnit); }
}
