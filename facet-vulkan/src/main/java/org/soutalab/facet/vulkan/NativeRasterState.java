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
    // GL's initial blend function is ONE, ZERO for both the RGB and the alpha pair, and every
    // other seat starts there: the GLSM BlendState, the Lane 3 DirectGlStateTracker, the
    // RenderStateTable and the Lane2StateMirror (#1822). This owner started at SRC_ALPHA,
    // ONE_MINUS_SRC_ALPHA / ONE, ONE_MINUS_SRC_ALPHA instead, so until the game's first
    // blend-function write a GL_BLEND_SRC_RGB query, an excursion seed and a blended Lane 2
    // draw all answered factors no other seat (and no GL driver) would - the same kind of
    // drift the depth function's LEQUAL initial was corrected for (R-136).
    private int blendSrcRgb = Lane2ImmediateState.BLEND_ONE;
    private int blendDstRgb = Lane2ImmediateState.BLEND_ZERO;
    private int blendSrcAlpha = Lane2ImmediateState.BLEND_ONE;
    private int blendDstAlpha = Lane2ImmediateState.BLEND_ZERO;
    private int blendEquationRgb = Lane2ImmediateState.BLEND_FUNC_ADD;
    private int blendEquationAlpha = Lane2ImmediateState.BLEND_FUNC_ADD;
    // GL's initial blend colour is (0,0,0,0) in every seat (GLSM BlendState, Lane 3 tracker).
    // Lane 2 had no field at all (#1822): its factors map GL_CONSTANT_COLOR/ALPHA onto the
    // Vulkan constant factors, but the pipelines declared no BLEND_CONSTANTS dynamic state
    // and nothing issued the colour, so such a batch blended against the calloc (0,0,0,0)
    // whatever glBlendColor had set. This ledger is what the group capture reads.
    private float blendColorR, blendColorG, blendColorB, blendColorA;
    private int colorMask = 0xF;
    // Front glStencilMask write mask (q-1167): Lane 2's clear seats read it through
    // FramebufferClearState.effectiveClearMask; before this field the live mask lived only
    // in the GLSM cache and the Lane 3 tracker, neither readable from Lane 2. Full by default.
    private int stencilWriteMask = 0xFFFFFFFF;
    // The rest of GL's stencil state, front and back (#1822). Lane 2 held only the front write
    // mask above, so a batch drawn under GL_STENCIL_TEST was neither clipped nor wrote stencil:
    // nothing on the Lane 2 side knew the test was on. GL's initial values: test off, func
    // ALWAYS, ref 0, value mask all-ones, ops KEEP, write masks all-ones - the GLSM StencilState
    // and the Lane 3 tracker start at the same values. The executor's stencil mirrors and its
    // GL_STENCIL_TEST enable/disable write these (every route - raw, capture, display-list
    // replay, attrib restore - passes it), and the raw capability route writes the enable.
    private boolean stencilTestEnabled;
    private int stencilFunc = Lane2StencilState.GL_ALWAYS, stencilRef, stencilCompareMask = 0xFFFFFFFF;
    private int stencilFail = Lane2StencilState.GL_KEEP, stencilZFail = Lane2StencilState.GL_KEEP;
    private int stencilZPass = Lane2StencilState.GL_KEEP;
    private int stencilBackFunc = Lane2StencilState.GL_ALWAYS, stencilBackRef;
    private int stencilBackCompareMask = 0xFFFFFFFF, stencilBackWriteMask = 0xFFFFFFFF;
    private int stencilBackFail = Lane2StencilState.GL_KEEP, stencilBackZFail = Lane2StencilState.GL_KEEP;
    private int stencilBackZPass = Lane2StencilState.GL_KEEP;
    /** The enabled-state snapshot {@link #stencilCapture} hands out; null after any stencil write. */
    private Lane2StencilState stencilSnapshot;
    private boolean cullEnabled;
    private int cullFace = Lane2ImmediateState.CULL_BACK;
    private int frontFace = 0x0901;
    // glPolygonMode's front/back modes (#1822): Lane 2 had no field at all and every immediate
    // pipeline hardcoded VK_POLYGON_MODE_FILL, so a wireframe/point batch rendered filled. GL's
    // initial mode is GL_FILL for both faces, as in the GLSM cache and the Lane 3 tracker. The
    // group capture reads the front (VulkanPolygonModeState: the front governs, Lane 3's rule).
    private int polygonModeFront = VulkanPolygonModeState.GL_FILL;
    private int polygonModeBack = VulkanPolygonModeState.GL_FILL;
    // glDepthRange's near/far (#1822): Lane 2 had no field at all and every viewport it issued
    // hardcoded minDepth 0 / maxDepth 1, so a batch drawn under glDepthRange(0, 0.1) wrote the
    // full range. GL's initial range is [0,1], as in the GLSM ViewportState and the Lane 3
    // tracker. Held clamped (see depthRange): the values reach a VkViewport, which rejects
    // anything outside [0,1] without VK_EXT_depth_range_unrestricted.
    private float depthRangeNear;
    private float depthRangeFar = 1.0f;
    private boolean scissorEnabled;
    private boolean scissorCalled;
    private int scissorX, scissorY, scissorWidth = 1280, scissorHeight = 720;
    private boolean polygonOffsetEnabled;
    // GL_POLYGON_OFFSET_LINE / _POINT (#1822): GL keeps one enable per polygon mode, and a polygon
    // rasterized in line or point mode is offset only under its own enable. The ledger held the
    // fill enable alone, so a wireframe batch under GL_POLYGON_OFFSET_LINE drew unbiased and one
    // under only GL_POLYGON_OFFSET_FILL drew biased. Read through polygonOffsetEnabledForMode.
    private boolean polygonOffsetLineEnabled;
    private boolean polygonOffsetPointEnabled;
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
    // Each setter also forwards to the GLSM / Lane 3 executor seat (mirroring DirectGlCaptureEntry's
    // E4-c dual-write) so changes issued during a Lane 3 excursion (e.g. FP2's colorMask(false,...)
    // in renderTransparentStencilPass and blendFuncSeparate in renderTransparentFragmentPass) reach
    // DirectGlStateTracker instead of only updating Lane 2's NativeRasterState.
    public static void glBlendFunc(int source, int destination) {
        org.soutalab.facet.glcompat.GLSMBlend.glBlendFunc(source, destination);
        current().blendFunc(source, destination, source, destination);
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            org.soutalab.facet.vulkan.lane2.RenderStateTable.current().setBlendFunc(source, destination);
        }
    }
    public static void glBlendFuncSeparate(int sourceRgb, int destinationRgb, int sourceAlpha, int destinationAlpha) {
        org.soutalab.facet.glcompat.GLSMBlend.glBlendFuncSeparate(sourceRgb, destinationRgb, sourceAlpha, destinationAlpha);
        current().blendFunc(sourceRgb, destinationRgb, sourceAlpha, destinationAlpha);
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            org.soutalab.facet.vulkan.lane2.RenderStateTable.current()
                    .setBlendFuncSeparate(sourceRgb, destinationRgb, sourceAlpha, destinationAlpha);
        }
    }
    public static void glBlendEquation(int equation) {
        org.soutalab.facet.glcompat.GLSMBlend.glBlendEquation(equation);
        current().blendEquation(equation, equation);
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            org.soutalab.facet.vulkan.lane2.RenderStateTable.current().setBlendEquation(equation, equation);
        }
    }
    public static void glBlendEquationSeparate(int rgb, int alpha) {
        org.soutalab.facet.glcompat.GLSMBlend.glBlendEquationSeparate(rgb, alpha);
        current().blendEquation(rgb, alpha);
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            org.soutalab.facet.vulkan.lane2.RenderStateTable.current().setBlendEquation(rgb, alpha);
        }
    }
    public static void glSampleCoverage(float value, boolean invert) {
        // No raster-seat field: the coverage pair lives in the GLSM rasterizer state
        // (GLContextState.sampleCoverageValue/Invert). This door exists so the
        // transformer's raw route reaches it instead of the counted fallback (e86).
        org.soutalab.facet.glcompat.GLSMRasterizer.glSampleCoverage(value, invert);
    }
    public static void glBlendColor(float red, float green, float blue, float alpha) {
        // GLSMBlend writes the GLSM blend state and, through the executor, the Lane 3
        // tracker and this ledger (the executor mirror is the one seat every route -
        // raw, capture, display-list replay, attrib restore - passes through).
        org.soutalab.facet.glcompat.GLSMBlend.glBlendColor(red, green, blue, alpha);
        // GLSMBlend forwards to the executor only on a change against its own cache;
        // the ledger write here is idempotent and keeps this seat exact regardless.
        current().blendColor(red, green, blue, alpha);
    }

    public static void glProvokingVertex(int mode) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glProvokingVertex(mode);
    }
    public static void glClampColor(int target, int mode) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glClampColor(target, mode);
    }
    public static void glColorMask(boolean red, boolean green, boolean blue, boolean alpha) {
        org.soutalab.facet.glcompat.GLSMBlend.glColorMask(red, green, blue, alpha);
        current().colorMask((red ? 1 : 0) | (green ? 2 : 0) | (blue ? 4 : 0) | (alpha ? 8 : 0));
        if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
            org.soutalab.facet.vulkan.lane2.RenderStateTable.current().setColorMask(red, green, blue, alpha);
        }
    }
    public static void glCullFace(int face) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glCullFace(face);
        current().cullFace(face);
    }
    public static void glFrontFace(int face) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glFrontFace(face);
        current().frontFace(face);
    }
    public static void glPolygonMode(int face, int mode) {
        // GLSMRasterizer writes the GLSM cache and, through the executor, the Lane 3 tracker and
        // this ledger; the ledger write here is idempotent and keeps this seat exact on the
        // GLSM cache-hit path, where the executor is not called (the glBlendColor shape).
        org.soutalab.facet.glcompat.GLSMRasterizer.glPolygonMode(face, mode);
        current().polygonMode(face, mode);
    }
    public static void glPolygonOffset(float factor, float units) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glPolygonOffset(factor, units);
        current().polygonOffset(factor, units);
    }
    public static void glScissor(int x, int y, int width, int height) {
        org.soutalab.facet.glcompat.GLSMRasterizer.glScissor(x, y, width, height);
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
    public float blendColorR() { return this.blendColorR; }
    public float blendColorG() { return this.blendColorG; }
    public float blendColorB() { return this.blendColorB; }
    public float blendColorA() { return this.blendColorA; }
    public void blendColor(float red, float green, float blue, float alpha) {
        if (this.blendColorR == red && this.blendColorG == green
                && this.blendColorB == blue && this.blendColorA == alpha) return;
        changing();
        this.blendColorR = red; this.blendColorG = green;
        this.blendColorB = blue; this.blendColorA = alpha;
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
    /** The FRONT write mask - the one the clear seats read (q-1167); see {@link #stencilBackWriteMask}. */
    public int stencilWriteMask() { return this.stencilWriteMask; }
    /** Writes the front write mask only (the clear seats' q-1167 door); the face form writes either face. */
    public void stencilWriteMask(int mask) {
        if (this.stencilWriteMask == mask) return;
        changing();
        this.stencilWriteMask = mask;
        this.stencilSnapshot = null;
        this.version++;
    }
    public int stencilBackWriteMask() { return this.stencilBackWriteMask; }
    /** {@code glStencilMaskSeparate}'s shape: {@code face} is GL_FRONT, GL_BACK or GL_FRONT_AND_BACK. */
    public void stencilWriteMask(int face, int mask) {
        if (face != Lane2StencilState.GL_BACK) {
            stencilWriteMask(mask);
        }
        if (face != Lane2StencilState.GL_FRONT && this.stencilBackWriteMask != mask) {
            changing();
            this.stencilBackWriteMask = mask;
            this.stencilSnapshot = null;
            this.version++;
        }
    }
    public boolean stencilTestEnabled() { return this.stencilTestEnabled; }
    public void stencilTestEnabled(boolean enabled) {
        if (this.stencilTestEnabled == enabled) return;
        changing();
        this.stencilTestEnabled = enabled;
        this.version++;
    }
    public int stencilFunc() { return this.stencilFunc; }
    public int stencilRef() { return this.stencilRef; }
    public int stencilCompareMask() { return this.stencilCompareMask; }
    public int stencilBackFunc() { return this.stencilBackFunc; }
    public int stencilBackRef() { return this.stencilBackRef; }
    public int stencilBackCompareMask() { return this.stencilBackCompareMask; }
    /** {@code glStencilFuncSeparate}'s shape; GL_FRONT_AND_BACK (the unseparated form) writes both faces. */
    public void stencilFunc(int face, int func, int ref, int mask) {
        boolean front = face != Lane2StencilState.GL_BACK;
        boolean back = face != Lane2StencilState.GL_FRONT;
        if ((!front || (this.stencilFunc == func && this.stencilRef == ref && this.stencilCompareMask == mask))
                && (!back || (this.stencilBackFunc == func && this.stencilBackRef == ref
                        && this.stencilBackCompareMask == mask))) {
            return;
        }
        changing();
        if (front) {
            this.stencilFunc = func; this.stencilRef = ref; this.stencilCompareMask = mask;
        }
        if (back) {
            this.stencilBackFunc = func; this.stencilBackRef = ref; this.stencilBackCompareMask = mask;
        }
        this.stencilSnapshot = null;
        this.version++;
    }
    public int stencilFail() { return this.stencilFail; }
    public int stencilZFail() { return this.stencilZFail; }
    public int stencilZPass() { return this.stencilZPass; }
    public int stencilBackFail() { return this.stencilBackFail; }
    public int stencilBackZFail() { return this.stencilBackZFail; }
    public int stencilBackZPass() { return this.stencilBackZPass; }
    /** {@code glStencilOpSeparate}'s shape; GL_FRONT_AND_BACK (the unseparated form) writes both faces. */
    public void stencilOp(int face, int fail, int zfail, int zpass) {
        boolean front = face != Lane2StencilState.GL_BACK;
        boolean back = face != Lane2StencilState.GL_FRONT;
        if ((!front || (this.stencilFail == fail && this.stencilZFail == zfail && this.stencilZPass == zpass))
                && (!back || (this.stencilBackFail == fail && this.stencilBackZFail == zfail
                        && this.stencilBackZPass == zpass))) {
            return;
        }
        changing();
        if (front) {
            this.stencilFail = fail; this.stencilZFail = zfail; this.stencilZPass = zpass;
        }
        if (back) {
            this.stencilBackFail = fail; this.stencilBackZFail = zfail; this.stencilBackZPass = zpass;
        }
        this.stencilSnapshot = null;
        this.version++;
    }

    /**
     * {@return the stencil state a group opened now captures} (#1822): {@link Lane2StencilState#DISABLED}
     * while the test is off - so a disabled-state write never splits a group - and otherwise one
     * snapshot shared by every capture until the next stencil write, so the capture allocates only
     * when the ledger actually moved.
     */
    public Lane2StencilState stencilCapture() {
        if (!this.stencilTestEnabled) {
            return Lane2StencilState.DISABLED;
        }
        Lane2StencilState snapshot = this.stencilSnapshot;
        if (snapshot == null) {
            snapshot = Lane2StencilState.enabledFromGl(
                    this.stencilFunc, this.stencilRef, this.stencilCompareMask, this.stencilWriteMask,
                    this.stencilFail, this.stencilZFail, this.stencilZPass,
                    this.stencilBackFunc, this.stencilBackRef, this.stencilBackCompareMask, this.stencilBackWriteMask,
                    this.stencilBackFail, this.stencilBackZFail, this.stencilBackZPass);
            this.stencilSnapshot = snapshot;
        }
        return snapshot;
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
    public int polygonModeFront() { return this.polygonModeFront; }
    public int polygonModeBack() { return this.polygonModeBack; }
    /** Routes one {@code glPolygonMode} write by face, as the Lane 3 tracker does. */
    public void polygonMode(int face, int mode) {
        int front = face == VulkanPolygonModeState.GL_BACK ? this.polygonModeFront : mode;
        int back = face == VulkanPolygonModeState.GL_FRONT ? this.polygonModeBack : mode;
        if (this.polygonModeFront == front && this.polygonModeBack == back) return;
        changing();
        this.polygonModeFront = front;
        this.polygonModeBack = back;
        // The front mode decides a pipeline now (see VulkanPolygonModeState), so the version the
        // signature cache and the model replay compare has to see it move.
        this.version++;
    }
    public float depthRangeNear() { return this.depthRangeNear; }
    public float depthRangeFar() { return this.depthRangeFar; }
    /**
     * One {@code glDepthRange} write (#1822). Each end is clamped to [0,1] as GL specifies; there is no
     * ordering rule, so a reversed range (near > far) is legal GL and is kept as given, the way the Lane 3
     * viewport issues it. A NaN end has no GL-defined clamp, so it takes that end's GL initial value
     * (near 0, far 1) rather than reach the VkViewport, where NaN depth bounds are invalid.
     */
    public void depthRange(double near, double far) {
        float clampedNear = clampDepthRangeEnd(near, 0.0f);
        float clampedFar = clampDepthRangeEnd(far, 1.0f);
        if (this.depthRangeNear == clampedNear && this.depthRangeFar == clampedFar) return;
        changing();
        this.depthRangeNear = clampedNear;
        this.depthRangeFar = clampedFar;
        // A model replay's tuple carries the range (it decides the viewport its run is issued under),
        // so the version the replay compares has to see it move.
        this.version++;
    }

    /** GL's [0,1] clamp for one depth-range end; NaN takes {@code nanValue}. -0.0 clamps to +0.0. */
    public static float clampDepthRangeEnd(double value, float nanValue) {
        if (Double.isNaN(value)) {
            return nanValue;
        }
        return value <= 0.0 ? 0.0f : value >= 1.0 ? 1.0f : (float) value;
    }
    public int frontFace() { return this.frontFace; }
    public void frontFace(int face) {
        if (this.frontFace == face) return;
        changing();
        this.frontFace = face;
        this.version++;
    }

    /**
     * Packs {@code cullEnabled}, {@code cullFace} and {@code frontFace} into a compact 4-bit mask
     * for {@link org.soutalab.facet.vulkan.lane2.RenderStateTable#packedKeyState()}, or {@code -1}
     * if an uncommon enum value requires the full signature path.
     */
    public int packedCullBits() {
        int faceCode;
        switch (this.cullFace) {
            case 0x0404: faceCode = 1; break; // GL_FRONT
            case 0x0405: faceCode = 2; break; // GL_BACK
            case 0x0408: faceCode = 3; break; // GL_FRONT_AND_BACK
            default: return -1;
        }
        int frontBit;
        if (this.frontFace == 0x0901) { // GL_CCW
            frontBit = 0;
        } else if (this.frontFace == 0x0900) { // GL_CW
            frontBit = 1;
        } else {
            return -1;
        }
        return (this.cullEnabled ? 1 : 0) | (faceCode << 1) | (frontBit << 3);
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
    public boolean polygonOffsetLineEnabled() { return this.polygonOffsetLineEnabled; }
    public void polygonOffsetLineEnabled(boolean enabled) {
        if (this.polygonOffsetLineEnabled == enabled) return;
        changing();
        this.polygonOffsetLineEnabled = enabled;
    }
    public boolean polygonOffsetPointEnabled() { return this.polygonOffsetPointEnabled; }
    public void polygonOffsetPointEnabled(boolean enabled) {
        if (this.polygonOffsetPointEnabled == enabled) return;
        changing();
        this.polygonOffsetPointEnabled = enabled;
    }

    /**
     * {@return the polygon-offset enable GL applies to polygons rasterized in one front mode}
     * (#1822): GL_POLYGON_OFFSET_LINE governs GL_LINE, GL_POLYGON_OFFSET_POINT governs GL_POINT and
     * GL_POLYGON_OFFSET_FILL governs GL_FILL. The front mode is the one Lane 2 and Lane 3 rasterize
     * with (see {@link VulkanPolygonModeState}: the front governs), so it picks the enable too. An
     * unknown mode reads as fill, as {@link VulkanPolygonModeState#encode} encodes it.
     */
    public boolean polygonOffsetEnabledForMode(int glFrontMode) {
        switch (glFrontMode) {
            case VulkanPolygonModeState.GL_LINE:
                return this.polygonOffsetLineEnabled;
            case VulkanPolygonModeState.GL_POINT:
                return this.polygonOffsetPointEnabled;
            default:
                return this.polygonOffsetEnabled;
        }
    }

    /**
     * {@return whether the group capture applies a depth bias}: an offset was ever set and the enable
     * for the current front mode is on (#1822). One call, so the two capture seats stay as short as
     * the fill-only read they replace (both sit near HotSpot's HugeMethodLimit).
     */
    public boolean polygonOffsetEffective() {
        return this.polygonOffsetCalled && polygonOffsetEnabledForMode(this.polygonModeFront);
    }
    public boolean polygonOffsetCalled() { return this.polygonOffsetCalled; }
    public float polygonOffsetFactor() { return this.polygonOffsetFactor; }
    public float polygonOffsetUnits() { return this.polygonOffsetUnits; }
    public void polygonOffset(float factor, float units) {
        if (!this.polygonOffsetCalled || this.polygonOffsetFactor != factor || this.polygonOffsetUnits != units) changing();
        this.polygonOffsetFactor = factor; this.polygonOffsetUnits = units; this.polygonOffsetCalled = true;
    }
}
