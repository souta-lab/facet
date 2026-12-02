package org.soutalab.facet.vulkan;

import org.soutalab.facet.vulkan.lane2.Lane2ImmediateState;

/**
 * Render-thread raster state owned by the Vulkan frontend. Minecraft's API and the raw-GL adapter both mutate this
 * owner; drawing never imports a second set of GL records. It exists before device creation and survives swapchain
 * recreation. A queued draw still copies its values at acceptance, so later mutations cannot change earlier draws.
 */
public final class NativeRasterState {
    private static final NativeRasterState CURRENT = new NativeRasterState();

    public static NativeRasterState current() { return CURRENT; }

    /**
     * BH-03's one-flag control: the alpha comparison function the immediate path applies, overriding
     * whatever the game set. {@code -Dfacet.glstub.alphaFuncOverride=<GL enum>} (GL_LEQUAL 0x0203,
     * GL_ALWAYS 0x0207, ...), with 0 meaning "use the game's own function". It exists because the game
     * sets its own functions and a fixture knob for every piece of GL state is what this avoids: the
     * same jar, scene and crop can then be compared under two functions, which is how the shader's
     * comparison switch is verified rather than assumed. The constant lived on the GL entrance until
     * E4-b1 seated it with the raster state it overrides.
     */
    private static final int ALPHA_FUNC_OVERRIDE = org.soutalab.facet.core.FacetDebugFlags.probeInt("facet.glstub.alphaFuncOverride", 0).intValue();

    /** {@return the launch-flag alpha function override}, 0 for "the game's own". */
    public static int alphaFuncOverride() { return ALPHA_FUNC_OVERRIDE; }

    /** {@return the version of the values a queued draw copies}; see {@link #version}. */
    public long version() {
        return this.version;
    }

    private boolean blendEnabled;
    private int blendSrcRgb = Lane2ImmediateState.BLEND_SRC_ALPHA;
    private int blendDstRgb = Lane2ImmediateState.BLEND_ONE_MINUS_SRC_ALPHA;
    private int blendSrcAlpha = Lane2ImmediateState.BLEND_ONE;
    private int blendDstAlpha = Lane2ImmediateState.BLEND_ONE_MINUS_SRC_ALPHA;
    private int blendEquationRgb = Lane2ImmediateState.BLEND_FUNC_ADD;
    private int blendEquationAlpha = Lane2ImmediateState.BLEND_FUNC_ADD;
    private int colorMask = 0xF;
    private boolean cullEnabled;
    private int cullFace = Lane2ImmediateState.CULL_BACK;
    private int frontFace = 0x0901;
    private boolean scissorEnabled;
    private boolean scissorCalled;
    private int scissorX, scissorY, scissorWidth = 1280, scissorHeight = 720;
    private boolean polygonOffsetEnabled;
    private boolean polygonOffsetCalled;
    private float polygonOffsetFactor, polygonOffsetUnits;
    private Runnable beforeChange;
    private boolean notifying;
    /**
     * The one projection listener for the cull pair (C-4 single-ledger ruling, NEON-SEAM-ESCALATION
     * section 2, option B): the Lane 2 state mirror registers here so that every write to
     * {@link #cullEnabled} / {@link #cullFace} - the GlStateManager route through the mirror, the raw
     * capability route, and the transformer's direct {@link #glCullFace} route alike - republishes the
     * register key the converter syncs from. Fired only on an actual value change, after the new value
     * and the version bump are in place; the listener must not write raster state back.
     */
    private Runnable cullChangeListener;
    /**
     * Bumped by each setter whose value a model replay's tuple carries, and only when the value actually changes.
     * <p>
     * The state model wraps this owner but is not its only writer: the raw-GL adapter writes blend factors, equations,
     * cull and the colour mask here directly, so a version kept beside the wrapper's fields would miss exactly the
     * mutations a direct-GL mod makes between two model replays. It lives here, next to the fields, for that reason -
     * and {@link Lane2ImmediateState#stateVersion()} folds it into the number the replay path compares.
     */
    private long version;

    /** The callback submits deferred glyph geometry under the OLD state. It must run before changing any value. */
    public void beforeChange(Runnable callback) { this.beforeChange = callback; }

    /** Registers the single cull-projection listener; see {@link #cullChangeListener}. */
    public void onCullChanged(Runnable listener) { this.cullChangeListener = listener; }

    private void cullChanged() {
        Runnable listener = this.cullChangeListener;
        if (listener != null) {
            listener.run();
        }
    }

    /** Also used by adapter state that has not yet moved into this owner (for example depth-test capability). */
    public void flushBeforeChange() { changing(); }

    private void changing() {
        if (this.beforeChange != null && !this.notifying) {
            this.notifying = true;
            try { this.beforeChange.run(); }
            finally { this.notifying = false; }
        }
    }

    // Raw mod GL raster setters, connected directly to this owner (the former NativeRasterAdapter
    // indirection was removed in E4-b2): the transformer rewrites the LWJGL natives onto these.
    public static void glBlendFunc(int source, int destination) {
        current().blendFunc(source, destination, source, destination);
    }
    public static void glBlendFuncSeparate(int sourceRgb, int destinationRgb, int sourceAlpha, int destinationAlpha) {
        current().blendFunc(sourceRgb, destinationRgb, sourceAlpha, destinationAlpha);
    }
    public static void glBlendEquation(int equation) { current().blendEquation(equation, equation); }
    public static void glBlendEquationSeparate(int rgb, int alpha) { current().blendEquation(rgb, alpha); }
    public static void glColorMask(boolean red, boolean green, boolean blue, boolean alpha) {
        current().colorMask((red ? 1 : 0) | (green ? 2 : 0) | (blue ? 4 : 0) | (alpha ? 8 : 0));
    }
    public static void glCullFace(int face) { current().cullFace(face); }
    public static void glFrontFace(int face) { current().frontFace(face); }
    public static void glPolygonOffset(float factor, float units) { current().polygonOffset(factor, units); }
    public static void glScissor(int x, int y, int width, int height) {
        current().noteScissorCall();
        current().scissor(x, y, width, height);
    }

    public boolean blendEnabled() { return this.blendEnabled; }
    public void blendEnabled(boolean enabled) {
        if (this.blendEnabled == enabled) return;
        changing();
        this.blendEnabled = enabled;
        this.version++;
    }
    public int blendSrcRgb() { return this.blendSrcRgb; }
    public int blendDstRgb() { return this.blendDstRgb; }
    public int blendSrcAlpha() { return this.blendSrcAlpha; }
    public int blendDstAlpha() { return this.blendDstAlpha; }
    public void blendFunc(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        if (this.blendSrcRgb == srcRgb && this.blendDstRgb == dstRgb
                && this.blendSrcAlpha == srcAlpha && this.blendDstAlpha == dstAlpha) return;
        changing();
        this.blendSrcRgb = srcRgb; this.blendDstRgb = dstRgb;
        this.blendSrcAlpha = srcAlpha; this.blendDstAlpha = dstAlpha;
        this.version++;
    }
    public int blendEquationRgb() { return this.blendEquationRgb; }
    public int blendEquationAlpha() { return this.blendEquationAlpha; }
    public void blendEquation(int rgb, int alpha) {
        if (this.blendEquationRgb == rgb && this.blendEquationAlpha == alpha) return;
        changing();
        this.blendEquationRgb = rgb; this.blendEquationAlpha = alpha;
        this.version++;
    }
    public int colorMask() { return this.colorMask; }
    public void colorMask(int mask) {
        if (this.colorMask == mask) return;
        changing();
        this.colorMask = mask;
        this.version++;
    }
    public boolean cullEnabled() { return this.cullEnabled; }
    public void cullEnabled(boolean enabled) {
        if (this.cullEnabled == enabled) return;
        changing();
        this.cullEnabled = enabled;
        this.version++;
        cullChanged();
    }
    public int cullFace() { return this.cullFace; }
    public void cullFace(int face) {
        if (this.cullFace == face) return;
        changing();
        this.cullFace = face;
        // The face decides a pipeline now (see VulkanCullState), so a model replay's tuple has to see it move. These
        // two setters were the only raster writers that did not bump the version: a replay that changed only the culled
        // face between two frames kept serving the previous tuple - and with it the previous cull mode - while the
        // mirror and every glGet answered the new one.
        this.version++;
        cullChanged();
    }
    public int frontFace() { return this.frontFace; }
    public void frontFace(int face) {
        if (this.frontFace == face) return;
        changing();
        this.frontFace = face;
        this.version++;
    }
    public boolean scissorTest() { return this.scissorEnabled; }
    public void scissorTest(boolean enabled) {
        if (this.scissorEnabled == enabled) return;
        changing();
        this.scissorEnabled = enabled;
    }
    public boolean scissorCalled() { return this.scissorCalled; }
    /**
     * BH-09's diagnostic counts, seated with the state they describe since E4-c removed the
     * monolith that kept them: {@code scissorCallCount} counts the {@code glScissor} calls that
     * reached this owner through a game-facing door (the capture entry's scissor case or the
     * transformer's {@code glScissor} route - the attribute stack's internal restore writes the
     * rectangle directly and is not a game call), and {@code scissorToggleCount} counts the
     * {@code GL_SCISSOR_TEST} enable/disable calls the capture entry's capability door saw.
     * The validation harness reads both at the end of a leg to answer "did this scene clip".
     */
    private long scissorCallCount;
    private long scissorToggleCount;

    public long scissorCallCount() { return this.scissorCallCount; }
    public long scissorToggleCount() { return this.scissorToggleCount; }
    public void noteScissorCall() { this.scissorCallCount++; }
    public void noteScissorToggle() { this.scissorToggleCount++; }
    public int scissorX() { return this.scissorX; }
    public int scissorY() { return this.scissorY; }
    public int scissorWidth() { return this.scissorWidth; }
    public int scissorHeight() { return this.scissorHeight; }
    public int[] scissorBox() {
        return this.scissorCalled ? new int[] {this.scissorX, this.scissorY, this.scissorWidth, this.scissorHeight} : null;
    }

    /** Scratch the fill-in variant returns; callers that keep the values must copy it before the next ask. */
    private final int[] scissorBoxScratch = new int[4];

    /**
     * {@return the live scissor box in a shared array}, or null when none was set. The group capture reads it and
     * copies it immediately; going through {@link #scissorBox()} there allocated the box once for the getter and again
     * for the defensive copy, on every accepted group.
     */
    public int[] scissorBoxScratch() {
        if (!this.scissorCalled) {
            return null;
        }
        this.scissorBoxScratch[0] = this.scissorX;
        this.scissorBoxScratch[1] = this.scissorY;
        this.scissorBoxScratch[2] = this.scissorWidth;
        this.scissorBoxScratch[3] = this.scissorHeight;
        return this.scissorBoxScratch;
    }
    public void initializeScissor(int width, int height) {
        if (this.scissorCalled) return;
        this.scissorWidth = width; this.scissorHeight = height;
    }
    public void scissor(int x, int y, int width, int height) {
        if (!this.scissorCalled || this.scissorX != x || this.scissorY != y
                || this.scissorWidth != width || this.scissorHeight != height) changing();
        this.scissorX = x; this.scissorY = y; this.scissorWidth = width; this.scissorHeight = height;
        this.scissorCalled = true;
    }
    public boolean polygonOffsetFillEnabled() { return this.polygonOffsetEnabled; }
    public void polygonOffsetFillEnabled(boolean enabled) {
        if (this.polygonOffsetEnabled == enabled) return;
        changing();
        this.polygonOffsetEnabled = enabled;
    }
    public boolean polygonOffsetCalled() { return this.polygonOffsetCalled; }
    public float polygonOffsetFactor() { return this.polygonOffsetFactor; }
    public float polygonOffsetUnits() { return this.polygonOffsetUnits; }
    public void polygonOffset(float factor, float units) {
        if (!this.polygonOffsetCalled || this.polygonOffsetFactor != factor || this.polygonOffsetUnits != units) changing();
        this.polygonOffsetFactor = factor; this.polygonOffsetUnits = units; this.polygonOffsetCalled = true;
    }
}
