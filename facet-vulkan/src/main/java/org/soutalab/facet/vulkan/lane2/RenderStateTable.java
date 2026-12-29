package org.soutalab.facet.vulkan.lane2;

import org.soutalab.facet.core.FacetDebugFlags;
import org.soutalab.facet.core.state.RenderStateKey;
import org.soutalab.facet.vulkan.ImmediateFogState;
import org.soutalab.facet.vulkan.NativeRasterState;
import org.soutalab.facet.vulkan.NativeTextureBindings;
import org.soutalab.facet.vulkan.VulkanPolygonModeState;

/**
 * The single render-state table of the final form (NEON-FINALFORM-2026-12-08, convergence
 * Step 2): the one store the {@code GlStateManager} route and the Lane 3 (direct GL11)
 * route both write, replacing the multi-mirror household in which
 * {@link Lane2StateMirror} (plus its {@code LightStateRegister}), {@link Lane2ImmediateState}
 * and {@code NativeRasterState} each kept their own copy of overlapping fixed-function state
 * and every {@code GlStateManager} call paid three to four writes plus the LWJGL trampoline.
 *
 * <p>Shape, as the design fixes it: primitive state in plain fields, the matrix stacks in
 * fixed-length {@code float[32 * 16]} arrays (modelview, projection, and the two texture-unit
 * stacks the fixed pipeline actually uses), and a {@code long dirtyMask} naming the state
 * groups a write actually moved. All values are kept in GL's own encodings, like the mirror
 * household before it, so a value read here is the value a {@code glGet*} would answer.
 *
 * <p>What this table deliberately does <em>not</em> own:
 * <ul>
 *   <li>the cull pair. The C-4 single-ledger ruling (pinned by
 *   {@code CullSingleLedgerContractTest}) keeps it in {@link NativeRasterState} alone; this
 *   table's cull accessors delegate to that ledger exactly as the mirror's do, and the key
 *   projection derives from it, so no second copy can drift (SM-1).</li>
 *   <li>the converter-owned key bits (stencil / scissor / logic-op / polygon mode). Between
 *   excursions their only holder is the register key the converter publishes; this table's
 *   {@link #key()} projection carries the fields this table owns and leaves those bits at
 *   their defaults, the same split the mirror's {@code publishKey} documents.</li>
 * </ul>
 *
 * <p>Flush order (SM-2): a setter that actually changes a value runs the deferred-glyph flush
 * <em>before</em> the value moves, through the same single callback owner the legacy routes
 * use ({@link NativeRasterState#flushBeforeChange()}), and only in authoritative mode
 * (below) - in parity mode the legacy route has already flushed under the old state by the
 * time this table is written, and a second flush would find nothing pending.
 *
 * <p>Modes, both read once from the probe list like every other redesign probe:
 * {@code facet.state.singleTable} makes this table authoritative - the GlStateManager mixin
 * writes only here and cancels the original body. {@code facet.state.singleTableParity}
 * leaves the legacy route authoritative and keeps this table written alongside it so
 * {@link StateParityAudit} can hash-compare the two at every draw. With both off, nothing
 * in the game writes this table and its behaviour is exactly the legacy household's.
 *
 * <p>Threading: render thread only, like every store it succeeds.
 */
public final class RenderStateTable {

    private static final float[] IDENTITY_16 = new float[] {
        1.0f, 0.0f, 0.0f, 0.0f,
        0.0f, 1.0f, 0.0f, 0.0f,
        0.0f, 0.0f, 1.0f, 0.0f,
        0.0f, 0.0f, 0.0f, 1.0f
    };

    // GL constants, as ABI values: like the mirror, this class takes no LWJGL dependency
    // for a dozen stable numbers.
    public static final int GL_ZERO = 0;
    public static final int GL_ONE = 1;
    public static final int GL_LESS = 513;
    public static final int GL_ALWAYS = 519;
    public static final int GL_FRONT = 1028;
    public static final int GL_BACK = 1029;
    public static final int GL_FRONT_AND_BACK = 1032;
    public static final int GL_MODELVIEW = 5888;
    public static final int GL_PROJECTION = 5889;
    public static final int GL_TEXTURE = 5890;
    public static final int GL_SMOOTH = 7425;
    public static final int GL_FUNC_ADD = 0x8006;
    public static final int GL_EXP = 2048;

    /** Matrix stack depth: the fixed-function stacks go this deep at most (the register's own bound). */
    public static final int MAX_MATRIX_DEPTH = 32;
    /** Floats per matrix: a 4x4, column-major. */
    public static final int MATRIX_FLOATS = 16;
    /** Texture units whose binding this table records; the game's own range, as the mirror's. */
    public static final int TEXTURE_UNITS = 16;

    // dirtyMask groups: a bit is set only by a write that actually changed the group's values.
    public static final long DIRTY_BLEND = 1L << 0;
    public static final long DIRTY_DEPTH = 1L << 1;
    public static final long DIRTY_ALPHA = 1L << 2;
    public static final long DIRTY_COLOR = 1L << 3;
    public static final long DIRTY_TEXTURE = 1L << 4;
    public static final long DIRTY_MATRIX = 1L << 5;
    public static final long DIRTY_LIGHT = 1L << 6;
    public static final long DIRTY_FOG = 1L << 7;
    /** The cull pair moved in its ledger (this table's own cull writes; see the class doc). */
    public static final long DIRTY_CULL = 1L << 8;
    /** Any key-carried field moved, so {@link #key()} republishes a different value. */
    public static final long DIRTY_KEY = 1L << 9;

    /** {@code facet.state.singleTable}: the mixin writes only this table and cancels the body. */
    public static final boolean SINGLE_TABLE =
            true;

    private static final RenderStateTable CURRENT = new RenderStateTable();

    // -- blend ----------------------------------------------------------------
    private boolean blendEnabled;
    private int blendSrcRgb = GL_ONE;
    private int blendDstRgb = GL_ZERO;
    private int blendSrcAlpha = GL_ONE;
    private int blendDstAlpha = GL_ZERO;
    private int blendEquationRgb = GL_FUNC_ADD;
    private int blendEquationAlpha = GL_FUNC_ADD;

    // -- depth / alpha ----------------------------------------------------------
    private boolean depthTestEnabled = true;
    private boolean depthWriteEnabled = true;
    // GL's initial depth function is GL_LESS (513), as in GlStateManager's own DepthState (SM-3).
    private int depthFunc = GL_LESS;
    private boolean alphaTestEnabled;
    // GL's initial alpha function is GL_ALWAYS with reference 0 (SM-3); the funnel's separate
    // 0.1 starting reference is a recorder-side override, not GL state, and stays there.
    private int alphaFunc = GL_ALWAYS;
    private float alphaRef;

    // -- colour -------------------------------------------------------------------
    private int colorWriteMask = 0xF;
    private float colorRed = 1.0f;
    private float colorGreen = 1.0f;
    private float colorBlue = 1.0f;
    private float colorAlpha = 1.0f;

    // -- texture --------------------------------------------------------------------
    // GL keeps the texture-2D enable per unit, and the table does too: the reduction to one
    // flag was measured wrong (FF-FINAL-JAR section 12). The game's lightmap pair
    // (EntityRenderer.enableLightmap/disableLightmap) toggles the enable on unit 1 and
    // restores unit 0 as the active unit, so a single flag ends every frame reading
    // "disabled" although unit 0's texturing was never switched off - and the immediate
    // path, which reads the base sampler's flag to decide the white-texture substitution,
    // then drew the whole HUD (crosshair, hotbar) with the white stand-in while the world,
    // whose draws interleave with unit-0 enables, stayed correct. The mirror still keeps
    // one flag for the household; it is adopted into, and published from, unit 0's slot,
    // the base sampler the household's consumers read.
    private final boolean[] texture2dEnabled = new boolean[TEXTURE_UNITS];
    private int activeTextureUnit;
    private final int[] boundTextureIds = new int[TEXTURE_UNITS];

    // -- lighting ---------------------------------------------------------------------
    private int shadeModel = GL_SMOOTH;
    private boolean lightingEnabled;
    private int lightsEnabledMask;
    // Eye-space directions, three floats per light for lights 0 and 1. GL's default position is
    // (0, 0, 1, 0) - a directional light down +z - for every light (SM-3).
    private final float[] lightDirections = {0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 1.0f};
    // GL's diffuse defaults: light 0 is (1, 1, 1), every other light (0, 0, 0) (SM-3).
    private final float[] lightDiffuse = {1.0f, 1.0f, 1.0f, 0.0f, 0.0f, 0.0f};
    // GL_LIGHT_MODEL_AMBIENT's default is (0.2, 0.2, 0.2) (SM-3).
    private final float[] lightAmbient = {0.2f, 0.2f, 0.2f};
    /** Bumped by every lighting-payload change; the table's analogue of the funnel's lightGeneration. */
    private long lightGeneration;

    // -- fog ----------------------------------------------------------------------------
    // The ImmediateFogState defaults, carried here so the table can be the fog's single owner
    // under the cutover; the fog owner itself is untouched while the legacy route runs.
    private boolean fogEnabled;
    private int fogGlMode = GL_EXP;
    private float fogDensity = 1.0f;
    private float fogStart;
    private float fogEnd = 1.0f;
    private float fogRed;
    private float fogGreen;
    private float fogBlue;
    private float fogAlpha = 1.0f;
    private boolean fogRadialRequested;
    /**
     * Whether a fog parameter or colour was genuinely supplied to this table - by the GlStateManager
     * fog mixin, the game's own setters - as opposed to mirrored in from the fog owner's syncTable
     * (which republishes the owner's whole record, initial tuple included, on any fog write). The
     * terrain feed's never-parameterised guard reads this beside the owner's own flag: in
     * single-table mode the mixin's parameter writes land here, while an enable toggle alone -
     * which still triggers the write-through of the initial tuple into the owner - must not count
     * (q-facet-v040-0924).
     */
    private boolean fogParametersFed;
    /** Depth of {@code ImmediateFogState.syncTable} mirror writes currently in flight. */
    private int fogMirrorSyncDepth;

    /** Marks the start of the fog owner's mirror sync: fog writes inside it are not genuine feeds. */
    public void beginFogMirrorSync() { this.fogMirrorSyncDepth++; }

    /**
     * Marks the end of the fog owner's mirror sync. Floored at zero: an end with no
     * matching begin must not drive the depth negative, or every later classification
     * inverts - genuine writes stop counting as feeds (depth never returns to zero
     * outside a sync) while the next balanced mirror sync runs at depth zero and its
     * republished tuple counts as a genuine feed, defeating the never-parameterised
     * guard this depth exists for.
     */
    public void endFogMirrorSync() {
        if (this.fogMirrorSyncDepth > 0) {
            this.fogMirrorSyncDepth--;
        }
    }

    /** {@return whether a genuine fog parameter or colour supply reached this table}. */
    public boolean fogParametersFed() { return this.fogParametersFed; }

    // -- matrices ---------------------------------------------------------------------------
    private int matrixMode = GL_MODELVIEW;
    private final float[] modelviewStack = new float[MAX_MATRIX_DEPTH * MATRIX_FLOATS];
    private int modelviewDepth = 1;
    /**
     * The x, y and z of each modelview level's translation column before rounding to float. Every writer but
     * {@link #translate} leaves it alone: an entry counts only while it still rounds to the float in the stack.
     */
    private final double[] modelviewOrigin = new double[MAX_MATRIX_DEPTH * 3];
    private final float[] projectionStack = new float[MAX_MATRIX_DEPTH * MATRIX_FLOATS];
    private int projectionDepth = 1;
    // Per-unit texture stacks for the two units the fixed pipeline uses (SM-1: textureStack0 /
    // textureStack1 have exactly one owner). A texture-mode write addressed to any other unit
    // lands on unit 0's stack, the funnel's own clamp.
    private final float[] textureStack0 = new float[MAX_MATRIX_DEPTH * MATRIX_FLOATS];
    private int textureDepth0 = 1;
    private final float[] textureStack1 = new float[MAX_MATRIX_DEPTH * MATRIX_FLOATS];
    private int textureDepth1 = 1;

    private long dirtyMask;

    // -- versions: the funnel's replay-cache contract, answered from this table once the
    // consumers read it (the ffstep2 consumer cutover). The composition mirrors
    // Lane2ImmediateState's exactly, so a version a consumer cached against the funnel means
    // the same thing against the table: the key version covers every value the state
    // signature carries, the colour and the per-light mask ride their own counters because
    // the signature does not carry them, and the raster ledger's version is added because
    // the cull pair and the raw route's raster writes live there in every mode.
    /** Bumped by every value-changing write to a signature-carried field this table owns. */
    private long keyVersion;
    /** Bumped by a value-changing {@link #setColor}. */
    private long colorVersion;
    /** Bumped by a value-changing per-light enable ({@link #setLightEnabled}). */
    private long lightMaskVersion;
    /** Bumped by a projection-stack mutation only; modelview mutations bump nothing. */
    private long projectionVersion;
    /** Bumped by a texture-stack mutation only. */
    private long textureVersion;
    /**
     * Bumped by every matrix mutation on any stack (and by a matrix-mode change, which
     * moves no top but is marked with the same dirty bit). This is the version the
     * recorder's captured {@code glModelView}/{@code glProjection} pair is keyed
     * against: under the single-table cutover the GlStateManager mixin writes only
     * this table and cancels the body, so the backend matrix methods that used to
     * set the recorder's dirty flag never run, and without a version to compare the
     * captured pair froze at whatever a stray dirty-setting call (the panorama's
     * gluPerspective) last captured - all six panorama faces baked with face 0's
     * modelview and the GUI drawn under the panorama projection (issue #955).
     */
    private long matrixVersion;

    /**
     * Whether this instance's writes run the before-change flush. The production singleton is
     * authoritative exactly when the single-table probe is on; in parity mode the legacy route
     * flushes first and this table's writes must not flush again (see the class doc).
     */
    private boolean flushOnChange = SINGLE_TABLE;

    private final float[] scratchTop = new float[MATRIX_FLOATS];
    private final float[] scratchOut = new float[MATRIX_FLOATS];

    public RenderStateTable() {
        java.util.Arrays.fill(this.texture2dEnabled, true);
        writeIdentity(this.modelviewStack, 0);
        writeIdentity(this.projectionStack, 0);
        writeIdentity(this.textureStack0, 0);
        writeIdentity(this.textureStack1, 0);
    }

    public static RenderStateTable current() {
        return CURRENT;
    }

    /** Whether the single-table cutover is in force for this process. */
    public static boolean singleTable() {
        return SINGLE_TABLE;
    }

    /** Test and audit seat: whether this instance flushes before a change (SM-2). */
    public void setFlushOnChange(boolean flush) {
        this.flushOnChange = flush;
    }

    public boolean flushOnChange() {
        return this.flushOnChange;
    }

    /**
     * The SM-2 flush: pending deferred glyphs are submitted under the state in force
     * <em>before</em> this write, through the one callback owner every route shares.
     */
    private void flushBeforeChange() {
        if (this.flushOnChange) {
            NativeRasterState.current().flushBeforeChange();
        }
    }

    // -- dirty mask -----------------------------------------------------------------

    /** The groups a write has moved since the last {@link #consumeDirtyMask()}. */
    public long dirtyMask() {
        return this.dirtyMask;
    }

    /** Reads and clears the dirty mask: the consumer's per-draw acknowledgement. */
    public long consumeDirtyMask() {
        long mask = this.dirtyMask;
        this.dirtyMask = 0L;
        return mask;
    }

    private void markDirty(long bits) {
        this.dirtyMask |= bits;
        if ((bits & DIRTY_MATRIX) != 0L) {
            this.matrixVersion++;
        }
    }

    // -- blend -------------------------------------------------------------------------

    public void setBlendEnabled(boolean enabled) {
        if (this.blendEnabled == enabled) {
            return;
        }
        flushBeforeChange();
        this.blendEnabled = enabled;
        this.keyVersion++;
        markDirty(DIRTY_BLEND | DIRTY_KEY);
    }

    public boolean blendEnabled() {
        return this.blendEnabled;
    }

    /** {@code GlStateManager.blendFunc}: one factor pair for RGB and alpha alike. */
    public void setBlendFunc(int srcFactor, int dstFactor) {
        setBlendFuncSeparate(srcFactor, dstFactor, srcFactor, dstFactor);
    }

    public void setBlendFuncSeparate(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        if (this.blendSrcRgb == srcRgb && this.blendDstRgb == dstRgb
                && this.blendSrcAlpha == srcAlpha && this.blendDstAlpha == dstAlpha) {
            return;
        }
        flushBeforeChange();
        this.blendSrcRgb = srcRgb;
        this.blendDstRgb = dstRgb;
        this.blendSrcAlpha = srcAlpha;
        this.blendDstAlpha = dstAlpha;
        this.keyVersion++;
        markDirty(DIRTY_BLEND);
    }

    public int blendSrcRgb() {
        return this.blendSrcRgb;
    }

    public int blendDstRgb() {
        return this.blendDstRgb;
    }

    public int blendSrcAlpha() {
        return this.blendSrcAlpha;
    }

    public int blendDstAlpha() {
        return this.blendDstAlpha;
    }

    public void setBlendEquation(int rgb, int alpha) {
        if (this.blendEquationRgb == rgb && this.blendEquationAlpha == alpha) {
            return;
        }
        flushBeforeChange();
        this.blendEquationRgb = rgb;
        this.blendEquationAlpha = alpha;
        this.keyVersion++;
        markDirty(DIRTY_BLEND);
    }

    public int blendEquationRgb() {
        return this.blendEquationRgb;
    }

    public int blendEquationAlpha() {
        return this.blendEquationAlpha;
    }

    // -- depth / alpha ----------------------------------------------------------------------

    public void setDepthTestEnabled(boolean enabled) {
        if (this.depthTestEnabled == enabled) {
            return;
        }
        flushBeforeChange();
        this.depthTestEnabled = enabled;
        this.keyVersion++;
        markDirty(DIRTY_DEPTH | DIRTY_KEY);
    }

    public boolean depthTestEnabled() {
        return this.depthTestEnabled;
    }

    public void setDepthWriteEnabled(boolean enabled) {
        if (this.depthWriteEnabled == enabled) {
            return;
        }
        flushBeforeChange();
        this.depthWriteEnabled = enabled;
        this.keyVersion++;
        markDirty(DIRTY_DEPTH | DIRTY_KEY);
    }

    public boolean depthWriteEnabled() {
        return this.depthWriteEnabled;
    }

    public void setDepthFunc(int glFunc) {
        if (this.depthFunc == glFunc) {
            return;
        }
        flushBeforeChange();
        this.depthFunc = glFunc;
        this.keyVersion++;
        markDirty(DIRTY_DEPTH);
    }

    public int depthFunc() {
        return this.depthFunc;
    }

    public void setAlphaTestEnabled(boolean enabled) {
        if (this.alphaTestEnabled == enabled) {
            return;
        }
        flushBeforeChange();
        this.alphaTestEnabled = enabled;
        this.keyVersion++;
        markDirty(DIRTY_ALPHA);
    }

    public boolean alphaTestEnabled() {
        return this.alphaTestEnabled;
    }

    public void setAlphaFunc(int glFunc, float reference) {
        // GL clamps the alpha reference to [0, 1]; NaN, which no clamp orders, is refused
        // without moving the recorded pair. Clamping at this owner (and the other alpha
        // mirrors) keeps every route -- GLSM, raw capture, the GlStateManager funnel --
        // reporting the same value instead of only the GLSM record being clamped.
        if (Float.isNaN(reference)) {
            return;
        }
        reference = Math.max(0.0f, Math.min(1.0f, reference));
        if (this.alphaFunc == glFunc && this.alphaRef == reference) {
            return;
        }
        flushBeforeChange();
        this.alphaFunc = glFunc;
        this.alphaRef = reference;
        this.keyVersion++;
        markDirty(DIRTY_ALPHA);
    }

    public int alphaFunc() {
        return this.alphaFunc;
    }

    public float alphaRef() {
        return this.alphaRef;
    }

    // -- cull: the NativeRasterState ledger's projection, never a copy (C-4 / SM-1) -------------

    public void setCullEnabled(boolean enabled) {
        NativeRasterState raster = NativeRasterState.current();
        if (raster.cullEnabled() == enabled) {
            return;
        }
        // The ledger's own setter runs the glyph flush before its value moves; this table
        // adds only its dirty bookkeeping, so the flush still happens exactly once.
        raster.cullEnabled(enabled);
        markDirty(DIRTY_CULL | DIRTY_KEY);
    }

    public void setCullFace(int glFace) {
        switch (glFace) {
            case GL_FRONT:
            case GL_BACK:
            case GL_FRONT_AND_BACK:
                break;
            default:
                throw new IllegalArgumentException("not a cull face: " + glFace);
        }
        NativeRasterState raster = NativeRasterState.current();
        if (raster.cullFace() == glFace) {
            return;
        }
        raster.cullFace(glFace);
        markDirty(DIRTY_CULL | DIRTY_KEY);
    }

    public boolean cullEnabled() {
        return NativeRasterState.current().cullEnabled();
    }

    public int cullFace() {
        return NativeRasterState.current().cullFace();
    }

    /** The key's cull mode, derived from the ledger's (enabled, face) pair, as the mirror derives it. */
    public int cullMode() {
        NativeRasterState raster = NativeRasterState.current();
        if (!raster.cullEnabled()) {
            return RenderStateKey.CULL_OFF;
        }
        return switch (raster.cullFace()) {
            case GL_FRONT -> RenderStateKey.CULL_FRONT;
            case GL_FRONT_AND_BACK -> RenderStateKey.CULL_FRONT_AND_BACK;
            default -> RenderStateKey.CULL_BACK;
        };
    }

    // -- colour --------------------------------------------------------------------------------

    public void setColorMask(boolean red, boolean green, boolean blue, boolean alpha) {
        int mask = (red ? 1 : 0) | (green ? 2 : 0) | (blue ? 4 : 0) | (alpha ? 8 : 0);
        setColorMask(mask);
    }

    public void setColorMask(int mask) {
        // Write-through to the raster ledger, as cull and fog already do: the clear
        // seats (the carried main clear, the latch issue, the effective-mask rule)
        // read NativeRasterState.colorMask() at glClear time, and in single-table
        // mode the GlStateManager route cancels its body, so without this write an
        // alpha-only mask set through GlStateManager (VoxelMap's destination-alpha
        // mask pass) never reached them and its clear erased every channel. The
        // excursion-entry syncToHousehold republishing is too late for a clear
        // issued in between.
        NativeRasterState raster = NativeRasterState.current();
        if (this.colorWriteMask == mask) {
            if (raster.colorMask() != mask) {
                raster.colorMask(mask);
            }
            return;
        }
        flushBeforeChange();
        this.colorWriteMask = mask;
        raster.colorMask(mask);
        this.keyVersion++;
        markDirty(DIRTY_COLOR | DIRTY_KEY);
    }

    public int colorWriteMask() {
        return this.colorWriteMask;
    }

    public void setColor(float red, float green, float blue, float alpha) {
        if (this.colorRed == red && this.colorGreen == green
                && this.colorBlue == blue && this.colorAlpha == alpha) {
            return;
        }
        flushBeforeChange();
        this.colorRed = red;
        this.colorGreen = green;
        this.colorBlue = blue;
        this.colorAlpha = alpha;
        this.colorVersion++;
        markDirty(DIRTY_COLOR);
    }

    public float colorRed() {
        return this.colorRed;
    }

    public float colorGreen() {
        return this.colorGreen;
    }

    public float colorBlue() {
        return this.colorBlue;
    }

    public float colorAlpha() {
        return this.colorAlpha;
    }

    // -- texture ---------------------------------------------------------------------------------

    /**
     * {@code GlStateManager.enableTexture2D/disableTexture2D}: as in GL, the change lands
     * on the <em>active</em> unit's flag - the lightmap pair's toggles belong to unit 1 and
     * must not reach the base sampler's flag (section 12 of the final-form record).
     */
    public void setTexture2dEnabled(boolean enabled) {
        if (this.texture2dEnabled[this.activeTextureUnit] == enabled) {
            return;
        }
        flushBeforeChange();
        boolean oldValue = this.texture2dEnabled[this.activeTextureUnit];
        this.texture2dEnabled[this.activeTextureUnit] = enabled;
        markDirty(DIRTY_TEXTURE);
        if (org.soutalab.facet.vulkan.GuiTexTrace.ENABLED) {
            org.soutalab.facet.vulkan.GuiTexTrace.tex2dSet(enabled);
            org.soutalab.facet.vulkan.GuiTexTrace.tex2dTransition("setter", oldValue, enabled);
        }
    }

    /** {@return whether texturing is enabled on unit 0}, the base sampler's flag. */
    public boolean texture2dEnabled() {
        return this.texture2dEnabled[0];
    }

    /** {@return whether texturing is enabled on {@code unit}}. */
    public boolean texture2dEnabled(int unit) {
        return this.texture2dEnabled[unit];
    }

    public void setActiveTextureUnit(int unit) {
        if (unit < 0 || unit >= TEXTURE_UNITS) {
            throw new IllegalArgumentException("activeTextureUnit must be 0..15");
        }
        if (this.activeTextureUnit == unit) {
            return;
        }
        flushBeforeChange();
        this.activeTextureUnit = unit;
        markDirty(DIRTY_TEXTURE | DIRTY_KEY);
    }

    public int activeTextureUnit() {
        return this.activeTextureUnit;
    }

    /** {@code GlStateManager.bindTexture}: the name lands on the active unit's slot. */
    public void bindTexture(int glTextureId) {
        bindTexture(this.activeTextureUnit, glTextureId);
    }

    public void bindTexture(int unit, int glTextureId) {
        if (unit < 0 || unit >= TEXTURE_UNITS) {
            throw new IllegalArgumentException("texture unit must be 0..15");
        }
        if (this.boundTextureIds[unit] == glTextureId) {
            return;
        }
        flushBeforeChange();
        this.boundTextureIds[unit] = glTextureId;
        markDirty(DIRTY_TEXTURE);
    }

    /** The GL name bound on {@code unit}, or 0 when nothing is bound there. */
    public int boundTextureId(int unit) {
        return this.boundTextureIds[unit];
    }

    /** The GL name bound on the active unit. */
    public int boundTextureId() {
        return this.boundTextureIds[this.activeTextureUnit];
    }

    // -- lighting ----------------------------------------------------------------------------------

    public void setShadeModel(int glMode) {
        if (this.shadeModel == glMode) {
            return;
        }
        flushBeforeChange();
        this.shadeModel = glMode;
        markDirty(DIRTY_LIGHT);
    }

    public int shadeModel() {
        return this.shadeModel;
    }

    public void setLightingEnabled(boolean enabled) {
        if (this.lightingEnabled == enabled) {
            return;
        }
        flushBeforeChange();
        this.lightingEnabled = enabled;
        this.lightGeneration++;
        this.keyVersion++;
        markDirty(DIRTY_LIGHT);
    }

    public boolean lightingEnabled() {
        return this.lightingEnabled;
    }

    public void setLightEnabled(int index, boolean enabled) {
        if (index < 0 || index >= 2) {
            return;
        }
        int next = enabled
                ? this.lightsEnabledMask | (1 << index)
                : this.lightsEnabledMask & ~(1 << index);
        if (next == this.lightsEnabledMask) {
            return;
        }
        // SM-2: the flush submits deferred glyphs under the old state, so it runs before
        // the mask (and its versions) move, as in every other setter here.
        flushBeforeChange();
        this.lightsEnabledMask = next;
        this.lightGeneration++;
        this.lightMaskVersion++;
        markDirty(DIRTY_LIGHT);
    }

    public boolean lightEnabled(int index) {
        return index >= 0 && index < 2 && (this.lightsEnabledMask & (1 << index)) != 0;
    }

    public int lightsEnabledMask() {
        return this.lightsEnabledMask;
    }

    /**
     * {@code glLight(GL_POSITION)}: the position is stored the way GL stores it - multiplied by
     * the modelview in force at the call. Only the direction components are kept, the funnel's
     * own reduction (a {@code w} of zero is the only case vanilla's item lighting produces).
     */
    public void setLightPosition(int index, float x, float y, float z) {
        if (index < 0 || index >= 2) {
            return;
        }
        float[] m = this.modelviewStack;
        int top = (this.modelviewDepth - 1) * MATRIX_FLOATS;
        float nx = m[top] * x + m[top + 4] * y + m[top + 8] * z;
        float ny = m[top + 1] * x + m[top + 5] * y + m[top + 9] * z;
        float nz = m[top + 2] * x + m[top + 6] * y + m[top + 10] * z;
        int base = index * 3;
        if (nx == this.lightDirections[base] && ny == this.lightDirections[base + 1]
                && nz == this.lightDirections[base + 2]) {
            return;
        }
        flushBeforeChange();
        this.lightDirections[base] = nx;
        this.lightDirections[base + 1] = ny;
        this.lightDirections[base + 2] = nz;
        this.lightGeneration++;
        markDirty(DIRTY_LIGHT);
    }

    public void setLightDiffuse(int index, float r, float g, float b) {
        if (index < 0 || index >= 2) {
            return;
        }
        int base = index * 3;
        if (r == this.lightDiffuse[base] && g == this.lightDiffuse[base + 1]
                && b == this.lightDiffuse[base + 2]) {
            return;
        }
        flushBeforeChange();
        this.lightDiffuse[base] = r;
        this.lightDiffuse[base + 1] = g;
        this.lightDiffuse[base + 2] = b;
        this.lightGeneration++;
        markDirty(DIRTY_LIGHT);
    }

    public void setLightAmbient(float r, float g, float b) {
        if (r == this.lightAmbient[0] && g == this.lightAmbient[1] && b == this.lightAmbient[2]) {
            return;
        }
        flushBeforeChange();
        this.lightAmbient[0] = r;
        this.lightAmbient[1] = g;
        this.lightAmbient[2] = b;
        this.lightGeneration++;
        markDirty(DIRTY_LIGHT);
    }

    /**
     * Restores a lighting snapshot taken at {@code glPushAttrib(GL_LIGHTING_BIT)}: the values
     * are already eye-space, so - unlike {@link #setLightPosition} - no modelview is folded in.
     * The funnel's restore contract, carried here so a Lane 3 attribute pop has one table to
     * land on.
     *
     * @param directions six floats, light 0 then light 1, eye-space
     * @param diffuse    six floats, light 0 then light 1
     * @param ambient    three floats, {@code GL_LIGHT_MODEL_AMBIENT}
     * @param shadeModel {@code GL_SHADE_MODEL}
     * @return whether any value moved
     */
    public boolean restoreLightState(float[] directions, float[] diffuse, float[] ambient, int shadeModel) {
        // Validate every array before the flush and the copies: the ambient comparison is
        // skipped once directions or diffuse already differ, so a short or null ambient used
        // to throw only after flushBeforeChange and the first two copies - a partial restore
        // with no generation bump or dirty mark for the values that did move.
        if (directions == null || directions.length < 6
                || diffuse == null || diffuse.length < 6
                || ambient == null || ambient.length < 3) {
            throw new IllegalArgumentException(
                    "a light restore needs six direction floats, six diffuse floats and three ambient floats");
        }
        boolean changed = false;
        for (int i = 0; i < 6; i++) {
            if (directions[i] != this.lightDirections[i] || diffuse[i] != this.lightDiffuse[i]) {
                changed = true;
                break;
            }
        }
        if (!changed) {
            for (int i = 0; i < 3; i++) {
                if (ambient[i] != this.lightAmbient[i]) {
                    changed = true;
                    break;
                }
            }
        }
        if (!changed && shadeModel == this.shadeModel) {
            return false;
        }
        flushBeforeChange();
        System.arraycopy(directions, 0, this.lightDirections, 0, 6);
        System.arraycopy(diffuse, 0, this.lightDiffuse, 0, 6);
        System.arraycopy(ambient, 0, this.lightAmbient, 0, 3);
        this.shadeModel = shadeModel;
        this.lightGeneration++;
        markDirty(DIRTY_LIGHT);
        return true;
    }

    /** The eye-space light directions, six floats (light 0 then light 1). The array is the table's own. */
    public float[] lightDirections() {
        return this.lightDirections;
    }

    public float[] lightDiffuse() {
        return this.lightDiffuse;
    }

    public float[] lightAmbient() {
        return this.lightAmbient;
    }

    public long lightGeneration() {
        return this.lightGeneration;
    }

    // -- versions (the funnel's replay-cache contract, answered here after the cutover) ------------

    /**
     * {@return the version of every replay-visible value outside the matrices and the light
     * payload}: this table's key version plus the raster ledger's version (the cull pair and
     * the raw route's raster writes live there) plus the colour and light-mask counters -
     * {@link Lane2ImmediateState#stateVersion()}'s composition, term for term.
     */
    public long stateVersion() {
        return this.keyVersion + NativeRasterState.current().version()
                + this.colorVersion + this.lightMaskVersion;
    }

    /**
     * {@return the version of the values the state signature is built from}: {@link
     * #stateVersion()} without the colour and the per-light enables, which the signature does
     * not carry - {@link Lane2ImmediateState#keyStateVersion()}'s composition.
     */
    public long keyStateVersion() {
        return this.keyVersion + NativeRasterState.current().version();
    }

    private long packedKeyVersion = -1L;
    private long packedKeyBits = -1L;

    /**
     * Packs every key-relevant boolean/enum field owned by this table and {@link NativeRasterState}
     * into a single 64-bit bitmask (bits 0..44 and 46..47; {@link Lane2ImmediateState} owns bit 45),
     * or {@code -1L} when an uncommon GL enum is active.
     * Cached against {@link #keyVersion} so repeated queries on unchanged table state are O(1).
     */
    public long packedKeyState() {
        int cullBits = NativeRasterState.current().packedCullBits();
        if (cullBits < 0) {
            return -1L;
        }
        // An enabled colour logic op (#1822) is the uncommon case these bits do not carry: the
        // state's logic-op slot discriminates it, so it takes the full signature path rather
        // than a packed hit recorded under a plain colour write. Disabled encodes to the one
        // slot value whatever the opcode, so the common case keeps its packed hits.
        if (NativeRasterState.current().logicOpEnabled()) {
            return -1L;
        }
        long tableBits;
        if (this.packedKeyVersion == this.keyVersion) {
            tableBits = this.packedKeyBits;
        } else {
            tableBits = computePackedTableBits();
            this.packedKeyBits = tableBits;
            this.packedKeyVersion = this.keyVersion;
        }
        if (tableBits < 0L) {
            return -1L;
        }
        // The front polygon mode (#1822) rides bits 46-47: the state's polygon slot discriminates
        // it, so without it a GL_LINE or GL_POINT offer whose other bits matched an earlier fill
        // offer took that fill key from the packed cache and drew filled. FILL encodes to 0, so
        // the common-case mask is the one it always was.
        long polygonBits = VulkanPolygonModeState.encode(NativeRasterState.current().polygonModeFront());
        return tableBits | (((long) cullBits) << 41) | (polygonBits << 46);
    }

    private long computePackedTableBits() {
        int sRgb = packBlendFactor(this.blendSrcRgb);
        int dRgb = packBlendFactor(this.blendDstRgb);
        int sAlpha = packBlendFactor(this.blendSrcAlpha);
        int dAlpha = packBlendFactor(this.blendDstAlpha);
        int eqRgb = packBlendEq(this.blendEquationRgb);
        int eqAlpha = packBlendEq(this.blendEquationAlpha);
        int aFunc = packCompareFunc(this.alphaFunc);
        int dFunc = packCompareFunc(this.depthFunc);
        if ((sRgb | dRgb | sAlpha | dAlpha | eqRgb | eqAlpha | aFunc | dFunc) < 0) {
            return -1L;
        }
        return (this.blendEnabled ? 1L : 0L)
                | (((long) sRgb) << 1)
                | (((long) dRgb) << 6)
                | (((long) sAlpha) << 11)
                | (((long) dAlpha) << 16)
                | (((long) eqRgb) << 21)
                | (((long) eqAlpha) << 24)
                | (((long) (this.colorWriteMask & 0xF)) << 27)
                | (this.alphaTestEnabled ? (1L << 31) : 0L)
                | (((long) aFunc) << 32)
                | (this.depthTestEnabled ? (1L << 35) : 0L)
                | (this.depthWriteEnabled ? (1L << 36) : 0L)
                | (((long) dFunc) << 37)
                | (this.lightingEnabled ? (1L << 40) : 0L);
    }

    private static int packBlendFactor(int glFactor) {
        switch (glFactor) {
            case 0: return 0;      // GL_ZERO
            case 1: return 1;      // GL_ONE
            case 0x0300: return 2; // GL_SRC_COLOR
            case 0x0301: return 3; // GL_ONE_MINUS_SRC_COLOR
            case 0x0302: return 4; // GL_SRC_ALPHA
            case 0x0303: return 5; // GL_ONE_MINUS_SRC_ALPHA
            case 0x0304: return 6; // GL_DST_ALPHA
            case 0x0305: return 7; // GL_ONE_MINUS_DST_ALPHA
            case 0x0306: return 8; // GL_DST_COLOR
            case 0x0307: return 9; // GL_ONE_MINUS_DST_COLOR
            case 0x0308: return 10; // GL_SRC_ALPHA_SATURATE
            case 0x8001: return 11; // GL_CONSTANT_COLOR
            case 0x8002: return 12; // GL_ONE_MINUS_CONSTANT_COLOR
            case 0x8003: return 13; // GL_CONSTANT_ALPHA
            case 0x8004: return 14; // GL_ONE_MINUS_CONSTANT_ALPHA
            default: return -1;
        }
    }

    private static int packBlendEq(int glEq) {
        switch (glEq) {
            case 0x8006: return 0; // GL_FUNC_ADD
            case 0x8007: return 1; // GL_MIN
            case 0x8008: return 2; // GL_MAX
            case 0x800A: return 3; // GL_FUNC_SUBTRACT
            case 0x800B: return 4; // GL_FUNC_REVERSE_SUBTRACT
            default: return -1;
        }
    }

    private static int packCompareFunc(int glFunc) {
        int code = glFunc - 0x0200;
        return (code >= 0 && code <= 7) ? code : -1;
    }

    /** {@return the version of the projection stack; see {@link #stateVersion()}. */
    public long projectionVersion() {
        return this.projectionVersion;
    }

    /** {@return the version of the texture-matrix stacks, both units; see {@link #stateVersion()}. */
    public long textureMatrixVersion() {
        return this.textureVersion;
    }

    /**
     * {@return the version of every matrix stack together}: bumped by each matrix
     * mutation, so a consumer holding captured copies of the tops can tell they are
     * stale by one comparison instead of trusting a dirty flag the single-table
     * write route never sets on it (issue #955).
     */
    public long matrixVersion() {
        return this.matrixVersion;
    }

    /** A matrix mutation on the active stack: the mode decides which version it moves. */
    private void markMatrixDirty() {
        if (this.matrixMode == GL_PROJECTION) {
            this.projectionVersion++;
        } else if (this.matrixMode == GL_TEXTURE) {
            this.textureVersion++;
        }
        markDirty(DIRTY_MATRIX);
    }

    // -- fog ----------------------------------------------------------------------------------------

    public void setFogEnabled(boolean enabled) {
        if (this.fogEnabled == enabled) {
            return;
        }
        flushBeforeChange();
        this.fogEnabled = enabled;
        markDirty(DIRTY_FOG);
        writeFogToOwner();
    }

    public boolean fogEnabled() {
        return this.fogEnabled;
    }

    /** A {@code glFog} parameter by pname, the fog mixin's own routing (0x0B65 mode, 0x0B62 density, 0x0B63 start, 0x0B64 end, 0x855A fog-distance mode). */
    public void setFogParameter(int pname, float value) {
        // Refuse an unknown pname or an out-of-range mode/density/distance value before the fed
        // flag moves: counting it as a feed defeated the black-fog guard (issue #3072). The rule
        // is the fog owner's, shared so the two stores cannot drift.
        if (!ImmediateFogState.validParameter(pname, value)) {
            return;
        }
        if (this.fogMirrorSyncDepth == 0) {
            this.fogParametersFed = true;
        }
        switch (pname) {
            case 0x0B65:
                if (this.fogGlMode == (int) value) {
                    return;
                }
                flushBeforeChange();
                this.fogGlMode = (int) value;
                break;
            case 0x0B62:
                if (this.fogDensity == value) {
                    return;
                }
                flushBeforeChange();
                this.fogDensity = value;
                break;
            case 0x0B63:
                if (this.fogStart == value) {
                    return;
                }
                flushBeforeChange();
                this.fogStart = value;
                break;
            case 0x0B64:
                if (this.fogEnd == value) {
                    return;
                }
                flushBeforeChange();
                this.fogEnd = value;
                break;
            case 0x855A: {
                boolean radial = (int) value == 0x855B;
                if (this.fogRadialRequested == radial) {
                    return;
                }
                flushBeforeChange();
                this.fogRadialRequested = radial;
                break;
            }
            default:
                return;
        }
        markDirty(DIRTY_FOG);
        writeFogToOwner();
    }

    public void setFogColor(float r, float g, float b, float a) {
        // Refuse a non-finite colour before the fed flag moves, the fog
        // owner's shared rule (see ImmediateFogState.validColor).
        if (!ImmediateFogState.validColor(r, g, b, a)) {
            return;
        }
        if (this.fogMirrorSyncDepth == 0) {
            this.fogParametersFed = true;
        }
        if (this.fogRed == r && this.fogGreen == g && this.fogBlue == b && this.fogAlpha == a) {
            return;
        }
        flushBeforeChange();
        this.fogRed = r;
        this.fogGreen = g;
        this.fogBlue = b;
        this.fogAlpha = a;
        markDirty(DIRTY_FOG);
        writeFogToOwner();
    }

    /**
     * The fog write-through (the consumer cutover's one deliberate two-store group): in
     * single-table mode the GlStateManager fog route writes only this table, but the fog's
     * readers - the recorder's per-group snapshot, the backend's per-frame terrain latch,
     * the converter's glGet and attribute answers - still read {@link ImmediateFogState},
     * the owner the raw glFog route writes. Rather than branch every reader, the two
     * stores are kept equal at the write seam: this table's fog setters mirror into the
     * owner here, and the owner's setters mirror back into this table (see
     * {@code ImmediateFogState}), each side's write landing as a value-guarded no-op on
     * the other, so the pair cannot recurse. Fog calls are a handful per frame, so the
     * second store costs nothing measurable; every other state group has exactly one
     * store. Only the production singleton in single-table mode writes through - a test's
     * own instance must not move the process's fog owner.
     */
    private void writeFogToOwner() {
        if (!SINGLE_TABLE || this != CURRENT) {
            return;
        }
        ImmediateFogState fog = ImmediateFogState.current();
        // The write-through runs under the owner's mirror-sync guard: each mirrored entry would
        // otherwise fire the owner's syncTable echo, which republishes the owner's pre-write
        // record into this table and rolls the genuine values being written through back to the
        // stale tuple (q-facet-v040-0923).
        fog.beginTableMirrorSync();
        try {
            fog.enabled(this.fogEnabled);
            // Mirrored entries: this write-through republishes the table's whole record on any fog
            // change, so it must not by itself mark the owner parameter-fed (q-facet-v040-0924).
            fog.parameterMirrored(0x0B65, this.fogGlMode);
            fog.parameterMirrored(0x0B62, this.fogDensity);
            fog.parameterMirrored(0x0B63, this.fogStart);
            fog.parameterMirrored(0x0B64, this.fogEnd);
            fog.parameterMirrored(0x855A, this.fogRadialRequested ? 0x855B : 0x855C);
            fog.colorMirrored(this.fogRed, this.fogGreen, this.fogBlue, this.fogAlpha);
        } finally {
            fog.endTableMirrorSync();
        }
    }

    public int fogGlMode() {
        return this.fogGlMode;
    }

    public float fogDensity() {
        return this.fogDensity;
    }

    public float fogStart() {
        return this.fogStart;
    }

    public float fogEnd() {
        return this.fogEnd;
    }

    public float fogRed() {
        return this.fogRed;
    }

    public float fogGreen() {
        return this.fogGreen;
    }

    public float fogBlue() {
        return this.fogBlue;
    }

    public float fogAlpha() {
        return this.fogAlpha;
    }

    public boolean fogRadialRequested() {
        return this.fogRadialRequested;
    }

    // -- matrices --------------------------------------------------------------------------------------

    public void setMatrixMode(int glMode) {
        if (glMode != GL_MODELVIEW && glMode != GL_PROJECTION && glMode != GL_TEXTURE) {
            throw new IllegalArgumentException("not a matrix mode: " + glMode);
        }
        if (this.matrixMode == glMode) {
            return;
        }
        this.matrixMode = glMode;
        markDirty(DIRTY_MATRIX);
    }

    public int matrixMode() {
        return this.matrixMode;
    }

    /** The stack the current mode addresses: modelview, projection, or the active unit's texture stack. */
    private float[] activeStack() {
        return switch (this.matrixMode) {
            case GL_PROJECTION -> this.projectionStack;
            case GL_TEXTURE -> this.activeTextureUnit == 1 ? this.textureStack1 : this.textureStack0;
            default -> this.modelviewStack;
        };
    }

    private int activeDepth() {
        return switch (this.matrixMode) {
            case GL_PROJECTION -> this.projectionDepth;
            case GL_TEXTURE -> this.activeTextureUnit == 1 ? this.textureDepth1 : this.textureDepth0;
            default -> this.modelviewDepth;
        };
    }

    private void setActiveDepth(int depth) {
        switch (this.matrixMode) {
            case GL_PROJECTION -> this.projectionDepth = depth;
            case GL_TEXTURE -> {
                if (this.activeTextureUnit == 1) {
                    this.textureDepth1 = depth;
                } else {
                    this.textureDepth0 = depth;
                }
            }
            default -> this.modelviewDepth = depth;
        }
    }

    public void pushMatrix() {
        float[] stack = activeStack();
        int depth = activeDepth();
        if (depth >= MAX_MATRIX_DEPTH) {
            throw new IllegalStateException("matrix stack overflow at depth " + MAX_MATRIX_DEPTH);
        }
        System.arraycopy(stack, (depth - 1) * MATRIX_FLOATS, stack, depth * MATRIX_FLOATS, MATRIX_FLOATS);
        setActiveDepth(depth + 1);
        markMatrixDirty();
    }

    public void popMatrix() {
        int depth = activeDepth();
        if (depth <= 1) {
            throw new IllegalStateException("matrix stack underflow: the base matrix cannot be popped");
        }
        setActiveDepth(depth - 1);
        markMatrixDirty();
    }

    public void loadIdentity() {
        float[] stack = activeStack();
        writeIdentity(stack, (activeDepth() - 1) * MATRIX_FLOATS);
        markMatrixDirty();
    }

    /** Replaces the active stack's top with the given 16 floats (column-major). */
    public void setCurrentMatrix(float[] matrix) {
        if (matrix == null || matrix.length != MATRIX_FLOATS) {
            throw new IllegalArgumentException("a matrix is exactly " + MATRIX_FLOATS + " floats");
        }
        float[] stack = activeStack();
        System.arraycopy(matrix, 0, stack, (activeDepth() - 1) * MATRIX_FLOATS, MATRIX_FLOATS);
        markMatrixDirty();
    }

    /** Copies the active stack's top into {@code out} (16 floats, column-major). */
    public void currentMatrix(float[] out) {
        if (out == null || out.length != MATRIX_FLOATS) {
            throw new IllegalArgumentException("out must hold exactly " + MATRIX_FLOATS + " floats");
        }
        float[] stack = activeStack();
        System.arraycopy(stack, (activeDepth() - 1) * MATRIX_FLOATS, out, 0, MATRIX_FLOATS);
    }

    /** Post-multiplies the active top by the given column-major 4x4 ({@code glMultMatrix}). */
    public void multMatrix(float[] matrix) {
        if (matrix == null || matrix.length != MATRIX_FLOATS) {
            throw new IllegalArgumentException("a matrix is exactly " + MATRIX_FLOATS + " floats");
        }
        float[] stack = activeStack();
        int top = (activeDepth() - 1) * MATRIX_FLOATS;
        System.arraycopy(stack, top, this.scratchTop, 0, MATRIX_FLOATS);
        multiplyInto(this.scratchTop, matrix, this.scratchOut);
        System.arraycopy(this.scratchOut, 0, stack, top, MATRIX_FLOATS);
        markMatrixDirty();
    }

    public void translate(float x, float y, float z) {
        if (this.matrixMode == GL_MODELVIEW) {
            translateModelview(x, y, z);
            return;
        }
        float[] stack = activeStack();
        int top = (activeDepth() - 1) * MATRIX_FLOATS;
        for (int row = 0; row < 4; row++) {
            float m0 = stack[top + row];
            float m4 = stack[top + 4 + row];
            float m8 = stack[top + 8 + row];
            float m12 = stack[top + 12 + row];
            stack[top + 12 + row] = (m0 * x) + (m4 * y) + (m8 * z) + m12;
        }
        markMatrixDirty();
    }

    /**
     * Accumulates the modelview translation in double precision, so moving a model part out and back
     * ({@code ModelRenderer.render} on an unrotated part) ends on the matrix it started from. In float the round trip
     * left the last bit off, and a layer drawn after the body (spider eyes, glint) missed the body's depth.
     */
    private void translateModelview(float x, float y, float z) {
        float[] stack = this.modelviewStack;
        int level = this.modelviewDepth - 1;
        int top = level * MATRIX_FLOATS;
        double dx = x;
        double dy = y;
        double dz = z;
        for (int row = 0; row < 3; row++) {
            int at = level * 3 + row;
            float rounded = stack[top + 12 + row];
            double origin = this.modelviewOrigin[at];
            if ((float) origin != rounded) {
                origin = rounded;
            }
            origin += stack[top + row] * dx + stack[top + 4 + row] * dy + stack[top + 8 + row] * dz;
            this.modelviewOrigin[at] = origin;
            stack[top + 12 + row] = (float) origin;
        }
        // The bottom row of an affine matrix is 0 0 0 1; a projective modelview still composes.
        stack[top + 15] += stack[top + 3] * x + stack[top + 7] * y + stack[top + 11] * z;
        markMatrixDirty();
    }

    public void scale(float x, float y, float z) {
        float[] stack = activeStack();
        int top = (activeDepth() - 1) * MATRIX_FLOATS;
        for (int row = 0; row < 4; row++) {
            stack[top + row] *= x;
            stack[top + 4 + row] *= y;
            stack[top + 8 + row] *= z;
        }
        markMatrixDirty();
    }

    /** {@code GlStateManager.rotate}: angle in degrees around the (unnormalised) axis. */
    public void rotate(float angleDegrees, float x, float y, float z) {
        // Non-finite angle/axis: no-op before the dirty mark, as in
        // LightStateRegister.rotateCurrentMatrix - NaN would poison the stack top.
        if (angleDegrees == 0.0f || !Float.isFinite(angleDegrees) || !Float.isFinite(x)
                || !Float.isFinite(y) || !Float.isFinite(z)) {
            return;
        }
        float[] stack = activeStack();
        int top = (activeDepth() - 1) * MATRIX_FLOATS;
        rotateTopInPlace(stack, top, angleDegrees, x, y, z);
        markMatrixDirty();
    }

    /** {@code GlStateManager.ortho}: replaces the active top with the projection. */
    public void ortho(double left, double right, double bottom, double top,
                      double near, double far) {
        float[] m = this.scratchOut;
        java.util.Arrays.fill(m, 0.0f);
        m[0] = (float) (2.0 / (right - left));
        m[5] = (float) (2.0 / (top - bottom));
        m[10] = (float) (-2.0 / (far - near));
        m[12] = (float) (-(right + left) / (right - left));
        m[13] = (float) (-(top + bottom) / (top - bottom));
        m[14] = (float) (-(far + near) / (far - near));
        m[15] = 1.0f;
        float[] stack = activeStack();
        System.arraycopy(m, 0, stack, (activeDepth() - 1) * MATRIX_FLOATS, MATRIX_FLOATS);
        markMatrixDirty();
    }

    // Named-stack accessors, for the audit, the converter bridge and tests: the mode-selected
    // accessors above are the game-facing ones; these name their stack outright.

    public int modelviewDepth() {
        return this.modelviewDepth;
    }

    public int projectionDepth() {
        return this.projectionDepth;
    }

    public int textureDepth(int unit) {
        return unit == 1 ? this.textureDepth1 : this.textureDepth0;
    }

    public void modelviewMatrix(float[] out) {
        copyTop(this.modelviewStack, this.modelviewDepth, out);
    }

    public void projectionMatrix(float[] out) {
        copyTop(this.projectionStack, this.projectionDepth, out);
    }

    /** The named unit's texture-stack top (unit 1 has its own stack; every other unit reads unit 0's, the funnel's clamp). */
    public void textureMatrix(int unit, float[] out) {
        if (unit == 1) {
            copyTop(this.textureStack1, this.textureDepth1, out);
        } else {
            copyTop(this.textureStack0, this.textureDepth0, out);
        }
    }

    /** Replaces the modelview top outright: the converter's excursion write-back seat. */
    public void setModelviewMatrix(float[] matrix) {
        if (matrix == null || matrix.length != MATRIX_FLOATS) {
            throw new IllegalArgumentException("a matrix is exactly " + MATRIX_FLOATS + " floats");
        }
        System.arraycopy(matrix, 0, this.modelviewStack, (this.modelviewDepth - 1) * MATRIX_FLOATS, MATRIX_FLOATS);
        markDirty(DIRTY_MATRIX);
    }

    /** Replaces the projection top outright: the converter's excursion write-back seat. */
    public void setProjectionMatrix(float[] matrix) {
        if (matrix == null || matrix.length != MATRIX_FLOATS) {
            throw new IllegalArgumentException("a matrix is exactly " + MATRIX_FLOATS + " floats");
        }
        System.arraycopy(matrix, 0, this.projectionStack, (this.projectionDepth - 1) * MATRIX_FLOATS, MATRIX_FLOATS);
        this.projectionVersion++;
        markDirty(DIRTY_MATRIX);
    }

    /** Replaces the named unit's texture-stack top outright: the funnel's {@code setMatrix} texture seat. */
    public void setTextureMatrix(int unit, float[] matrix) {
        if (matrix == null || matrix.length != MATRIX_FLOATS) {
            throw new IllegalArgumentException("a matrix is exactly " + MATRIX_FLOATS + " floats");
        }
        if (unit == 1) {
            System.arraycopy(matrix, 0, this.textureStack1, (this.textureDepth1 - 1) * MATRIX_FLOATS, MATRIX_FLOATS);
        } else {
            System.arraycopy(matrix, 0, this.textureStack0, (this.textureDepth0 - 1) * MATRIX_FLOATS, MATRIX_FLOATS);
        }
        this.textureVersion++;
        markDirty(DIRTY_MATRIX);
    }

    private static void copyTop(float[] stack, int depth, float[] out) {
        if (out == null || out.length != MATRIX_FLOATS) {
            throw new IllegalArgumentException("out must hold exactly " + MATRIX_FLOATS + " floats");
        }
        System.arraycopy(stack, (depth - 1) * MATRIX_FLOATS, out, 0, MATRIX_FLOATS);
    }

    // -- key projection ----------------------------------------------------------------------------------

    /**
     * This table's fields in the shared {@link RenderStateKey} encoding. The converter-owned
     * bits (stencil / scissor / logic-op / polygon mode) stay at their defaults here: between
     * excursions the register key is their only holder (see the class doc), and folding them
     * in would give this projection a second, divergent copy of them.
     */
    public RenderStateKey key() {
        return RenderStateKey.builder()
                .blendEnabled(this.blendEnabled)
                .depthTestEnabled(this.depthTestEnabled)
                .depthWriteEnabled(this.depthWriteEnabled)
                .cullMode(cullMode())
                .colorWriteMask(this.colorWriteMask)
                .activeTextureUnit(this.activeTextureUnit)
                .build();
    }

    // -- whole-state operations ----------------------------------------------------------------------------

    /** Restores the GL default state (SM-3). For tests and world-unload resets. */
    public void reset() {
        this.blendEnabled = false;
        this.blendSrcRgb = GL_ONE;
        this.blendDstRgb = GL_ZERO;
        this.blendSrcAlpha = GL_ONE;
        this.blendDstAlpha = GL_ZERO;
        this.blendEquationRgb = GL_FUNC_ADD;
        this.blendEquationAlpha = GL_FUNC_ADD;
        this.depthTestEnabled = true;
        this.depthWriteEnabled = true;
        this.depthFunc = GL_LESS;
        this.alphaTestEnabled = false;
        this.alphaFunc = GL_ALWAYS;
        this.alphaRef = 0.0f;
        this.colorWriteMask = 0xF;
        this.colorRed = 1.0f;
        this.colorGreen = 1.0f;
        this.colorBlue = 1.0f;
        this.colorAlpha = 1.0f;
        java.util.Arrays.fill(this.texture2dEnabled, true);
        this.activeTextureUnit = 0;
        java.util.Arrays.fill(this.boundTextureIds, 0);
        this.shadeModel = GL_SMOOTH;
        this.lightingEnabled = false;
        this.lightsEnabledMask = 0;
        this.lightDirections[0] = 0.0f;
        this.lightDirections[1] = 0.0f;
        this.lightDirections[2] = 1.0f;
        this.lightDirections[3] = 0.0f;
        this.lightDirections[4] = 0.0f;
        this.lightDirections[5] = 1.0f;
        this.lightDiffuse[0] = 1.0f;
        this.lightDiffuse[1] = 1.0f;
        this.lightDiffuse[2] = 1.0f;
        this.lightDiffuse[3] = 0.0f;
        this.lightDiffuse[4] = 0.0f;
        this.lightDiffuse[5] = 0.0f;
        this.lightAmbient[0] = 0.2f;
        this.lightAmbient[1] = 0.2f;
        this.lightAmbient[2] = 0.2f;
        this.fogEnabled = false;
        this.fogGlMode = GL_EXP;
        this.fogDensity = 1.0f;
        this.fogStart = 0.0f;
        this.fogEnd = 1.0f;
        this.fogRed = 0.0f;
        this.fogGreen = 0.0f;
        this.fogBlue = 0.0f;
        this.fogAlpha = 1.0f;
        this.fogRadialRequested = false;
        this.matrixMode = GL_MODELVIEW;
        this.modelviewDepth = 1;
        this.projectionDepth = 1;
        this.textureDepth0 = 1;
        this.textureDepth1 = 1;
        writeIdentity(this.modelviewStack, 0);
        writeIdentity(this.projectionStack, 0);
        writeIdentity(this.textureStack0, 0);
        writeIdentity(this.textureStack1, 0);
        this.dirtyMask = 0L;
    }

    /**
     * Adopts the legacy household's current values wholesale: the Lane 3 bridge. The converter
     * publishes an excursion's outcome into the household at {@code syncToRegister}; this pull
     * is how that outcome - and, in parity mode, the seed the next excursion starts from -
     * reaches this table, at exactly the dispatcher's two boundary points and nowhere else.
     * Canonical sources, one per field group, matching {@link StateParityAudit}'s legacy walk:
     * the register key for the key-carried fields (the one holder every route publishes), the
     * raster ledger for the blend factors and equations, the funnel's immediate state for the
     * depth function, the alpha pair, the lighting payload, shade model and texture tops, the
     * mirror for the current colour, the texture-2D flag and the projection top, the fog owner
     * for fog, the register for the bound texture and the modelview top.
     * Direct field writes, not the setters: an adoption is not a game state change, so it runs
     * no glyph flush; it does mark every group dirty, because from a consumer's seat the
     * table's values may all have moved.
     */
    public void syncFromHousehold() {
        Lane2StateMirror mirror = Lane2StateMirror.current();
        Lane2ImmediateState immediate = mirror.immediate();
        NativeRasterState raster = NativeRasterState.current();
        ImmediateFogState fog = ImmediateFogState.current();

        // Canonical sources, one per field group, matching StateParityAudit's legacy walk.
        // The blend factors and equations live in the raster ledger: every route writes them
        // there (the GSM route through the funnel, the raw route through the statics, an
        // excursion through syncToRegister's write-back), while the mirror's own factor fields
        // are a GSM-route-only copy the funnel never reads. The key-carried fields read from
        // the register key, the one holder every route publishes (the mirror's publishKey on
        // the GSM route, syncToRegister's whole-key publication at an excursion's exit). The
        // depth function and the alpha pair live in the funnel's immediate state for the same
        // reason: the excursion write-back lands them there, not in the mirror.
        this.blendEnabled = mirror.register().key().blendEnabled();
        this.blendSrcRgb = raster.blendSrcRgb();
        this.blendDstRgb = raster.blendDstRgb();
        this.blendSrcAlpha = raster.blendSrcAlpha();
        this.blendDstAlpha = raster.blendDstAlpha();
        this.blendEquationRgb = raster.blendEquationRgb();
        this.blendEquationAlpha = raster.blendEquationAlpha();
        this.depthTestEnabled = mirror.register().key().depthTestEnabled();
        this.depthWriteEnabled = mirror.register().key().depthWriteEnabled();
        this.depthFunc = immediate.depthFunc();
        this.alphaTestEnabled = immediate.alphaTestEnabled();
        this.alphaFunc = immediate.alphaFunc();
        this.alphaRef = immediate.alphaRef();
        this.colorWriteMask = mirror.register().key().colorWriteMask();
        this.colorRed = mirror.colorRed();
        this.colorGreen = mirror.colorGreen();
        this.colorBlue = mirror.colorBlue();
        this.colorAlpha = mirror.colorAlpha();
        if (org.soutalab.facet.vulkan.GuiTexTrace.ENABLED
                && this.texture2dEnabled[0] != mirror.texture2dEnabled()) {
            org.soutalab.facet.vulkan.GuiTexTrace.tex2dTransition(
                    "household-adoption", this.texture2dEnabled[0], mirror.texture2dEnabled());
        }
        // The mirror's one flag describes the base sampler: it is adopted into unit 0's
        // slot, and the other units' flags are the game's own per-unit state.
        this.texture2dEnabled[0] = mirror.texture2dEnabled();
        int registerTextureUnit = mirror.register().key().activeTextureUnit();
        if (SINGLE_TABLE) {
            // The active unit is game-owned state in single-table mode: the GlStateManager
            // route and the raw route both write it here directly, and the game's next bind
            // lands on it (TextureManager.bindTexture selects no unit of its own), while a
            // draw reads the name bound on unit 0. The register key's unit is the converter's
            // own tracking of the excursion, so adopting it would file the game's next
            // texture binds on the converter's last unit - the GUI's icons and widgets binds
            // went to a non-zero slot and the HUD drew the stale unit-0 name. The excursion's
            // bound name still reaches the table, on the unit the excursion bound it.
            this.boundTextureIds[registerTextureUnit] = mirror.register().boundTextureId();
        } else {
            this.activeTextureUnit = registerTextureUnit;
            this.boundTextureIds[this.activeTextureUnit] = mirror.register().boundTextureId();
        }
        this.shadeModel = glShadeModel(immediate.shadeModel());
        this.lightingEnabled = immediate.lightingEnabled();
        this.lightsEnabledMask = immediate.lightsEnabledMask();
        System.arraycopy(immediate.lightDirections(), 0, this.lightDirections, 0, 6);
        System.arraycopy(immediate.lightDiffuse(), 0, this.lightDiffuse, 0, 6);
        System.arraycopy(immediate.lightAmbient(), 0, this.lightAmbient, 0, 3);
        this.fogEnabled = fog.enabled();
        this.fogGlMode = fog.glMode();
        this.fogDensity = fog.getFogDensity();
        this.fogStart = fog.getFogStart();
        this.fogEnd = fog.getFogEnd();
        float[] fogColor = fog.getFogColor();
        this.fogRed = fogColor[0];
        this.fogGreen = fogColor[1];
        this.fogBlue = fogColor[2];
        this.fogAlpha = fog.colorAlpha();
        this.fogRadialRequested = fog.radialRequested();
        this.matrixMode = mirror.matrixMode();
        mirror.register().currentMatrix(this.scratchTop);
        System.arraycopy(this.scratchTop, 0, this.modelviewStack,
                (this.modelviewDepth - 1) * MATRIX_FLOATS, MATRIX_FLOATS);
        mirror.projectionMatrix(this.scratchTop);
        System.arraycopy(this.scratchTop, 0, this.projectionStack,
                (this.projectionDepth - 1) * MATRIX_FLOATS, MATRIX_FLOATS);
        float[] tex0 = immediate.peekTextureMatrix(0);
        System.arraycopy(tex0, 0, this.textureStack0,
                (this.textureDepth0 - 1) * MATRIX_FLOATS, MATRIX_FLOATS);
        float[] tex1 = immediate.peekTextureMatrix(1);
        System.arraycopy(tex1, 0, this.textureStack1,
                (this.textureDepth1 - 1) * MATRIX_FLOATS, MATRIX_FLOATS);
        this.dirtyMask = DIRTY_BLEND | DIRTY_DEPTH | DIRTY_ALPHA | DIRTY_COLOR | DIRTY_TEXTURE
                | DIRTY_MATRIX | DIRTY_LIGHT | DIRTY_FOG | DIRTY_KEY;
        // An adoption may have moved any group, so every version moves: a consumer holding
        // a pre-excursion version must re-resolve against the adopted values.
        this.keyVersion++;
        this.colorVersion++;
        this.lightMaskVersion++;
        this.projectionVersion++;
        this.textureVersion++;
        this.matrixVersion++;
        this.lightGeneration++;
    }

    /**
     * Publishes this table's current values into the legacy household: {@link
     * #syncFromHousehold()}'s inverse, and the Lane 3 entry bridge in single-table mode.
     * The converter seeds its tracker from the household (the register key, the raster
     * ledger, the funnel), so before an excursion starts the household must hold the
     * values the GlStateManager route has been writing here - the dispatcher's entry
     * transition calls this first, exactly where parity mode takes its seed snapshot.
     * The mirror's own setters are used for its fields, so the register key republishes
     * from the adopted values with its converter-owned bits preserved.
     * <p>
     * Two groups are deliberately not written. The funnel's own fields: in single-table
     * mode every funnel read delegates to this table, so its fields have no reader left
     * and writing them would only maintain a copy nothing consults. Fog: the fog setters'
     * write-through (see {@link #writeFogToOwner}) keeps the fog owner equal to this
     * table at every write, so there is nothing to adopt.
     */
    public void syncToHousehold() {
        Lane2StateMirror mirror = Lane2StateMirror.current();
        NativeRasterState raster = NativeRasterState.current();
        mirror.setBlendEnabled(this.blendEnabled);
        mirror.setBlendFuncSeparate(this.blendSrcRgb, this.blendDstRgb,
                this.blendSrcAlpha, this.blendDstAlpha);
        raster.blendEnabled(this.blendEnabled);
        raster.blendFunc(this.blendSrcRgb, this.blendDstRgb,
                this.blendSrcAlpha, this.blendDstAlpha);
        raster.blendEquation(this.blendEquationRgb, this.blendEquationAlpha);
        raster.colorMask(this.colorWriteMask);
        mirror.setDepthTestEnabled(this.depthTestEnabled);
        mirror.setDepthWriteEnabled(this.depthWriteEnabled);
        mirror.setDepthFunc(this.depthFunc);
        mirror.setAlphaFunc(this.alphaFunc, this.alphaRef);
        mirror.setColorMask((this.colorWriteMask & 1) != 0, (this.colorWriteMask & 2) != 0,
                (this.colorWriteMask & 4) != 0, (this.colorWriteMask & 8) != 0);
        mirror.setColor(this.colorRed, this.colorGreen, this.colorBlue, this.colorAlpha);
        mirror.setTexture2dEnabled(this.texture2dEnabled());
        mirror.setActiveTextureUnit(this.activeTextureUnit);
        mirror.bindTexture(this.boundTextureIds[this.activeTextureUnit]);
        // The texture-name registry the native route answers from: in single-table mode
        // a GlStateManager bind never moved the registry's own unit, so a name may sit on
        // the wrong unit's slot. Rewrite every unit's name from this table, then restore
        // the active unit and its texture-2D enable.
        NativeTextureBindings bindings = NativeTextureBindings.current();
        for (int unit = 0; unit < TEXTURE_UNITS; unit++) {
            bindings.activeUnit(unit);
            bindings.bindTexture2d(this.boundTextureIds[unit]);
        }
        bindings.activeUnit(this.activeTextureUnit);
        bindings.enabled2d(this.texture2dEnabled());
        // The matrices the household keeps outside the funnel: the register's modelview
        // top and the mirror's projection top. The texture tops and the matrix mode live
        // only in the funnel, whose reads delegate here, so they need no adoption.
        this.modelviewMatrix(this.scratchTop);
        mirror.register().setCurrentMatrix(this.scratchTop);
        this.projectionMatrix(this.scratchTop);
        mirror.setProjectionMatrix(this.scratchTop);
    }

    /** The funnel stores the shade model as its own ordinal; GL (and this table) keep the enum. */
    static int glShadeModel(int funnelOrdinal) {
        return funnelOrdinal == Lane2ImmediateState.SHADE_FLAT ? 7424 : GL_SMOOTH;
    }

    // -- parity hash -----------------------------------------------------------------------------------------

    /**
     * A deterministic hash over the whole table, in the canonical field order
     * {@link StateParityAudit} walks on the legacy side. Covers every value a draw can read:
     * the primitive groups, the four stack tops, the modelview depth and the key projection.
     */
    public long stateHash() {
        long h = 0xcbf29ce484222325L;
        h = mix(h, this.blendEnabled ? 1 : 0);
        h = mix(h, this.blendSrcRgb);
        h = mix(h, this.blendDstRgb);
        h = mix(h, this.blendSrcAlpha);
        h = mix(h, this.blendDstAlpha);
        h = mix(h, this.blendEquationRgb);
        h = mix(h, this.blendEquationAlpha);
        h = mix(h, this.depthTestEnabled ? 1 : 0);
        h = mix(h, this.depthWriteEnabled ? 1 : 0);
        h = mix(h, this.depthFunc);
        h = mix(h, this.alphaTestEnabled ? 1 : 0);
        h = mix(h, this.alphaFunc);
        h = mix(h, Float.floatToIntBits(this.alphaRef));
        h = mix(h, cullMode());
        h = mix(h, this.colorWriteMask);
        h = mix(h, Float.floatToIntBits(this.colorRed));
        h = mix(h, Float.floatToIntBits(this.colorGreen));
        h = mix(h, Float.floatToIntBits(this.colorBlue));
        h = mix(h, Float.floatToIntBits(this.colorAlpha));
        h = mix(h, this.texture2dEnabled() ? 1 : 0);
        h = mix(h, this.activeTextureUnit);
        h = mix(h, boundTextureId());
        h = mix(h, this.shadeModel);
        h = mix(h, this.lightingEnabled ? 1 : 0);
        h = mix(h, this.lightsEnabledMask);
        for (float v : this.lightDirections) {
            h = mix(h, Float.floatToIntBits(v));
        }
        for (float v : this.lightDiffuse) {
            h = mix(h, Float.floatToIntBits(v));
        }
        for (float v : this.lightAmbient) {
            h = mix(h, Float.floatToIntBits(v));
        }
        h = mix(h, this.fogEnabled ? 1 : 0);
        h = mix(h, this.fogGlMode);
        h = mix(h, Float.floatToIntBits(this.fogDensity));
        h = mix(h, Float.floatToIntBits(this.fogStart));
        h = mix(h, Float.floatToIntBits(this.fogEnd));
        h = mix(h, Float.floatToIntBits(this.fogRed));
        h = mix(h, Float.floatToIntBits(this.fogGreen));
        h = mix(h, Float.floatToIntBits(this.fogBlue));
        h = mix(h, Float.floatToIntBits(this.fogAlpha));
        h = mix(h, this.fogRadialRequested ? 1 : 0);
        h = mix(h, this.matrixMode);
        h = mix(h, this.modelviewDepth);
        h = mixStackTop(h, this.modelviewStack, this.modelviewDepth);
        h = mixStackTop(h, this.projectionStack, this.projectionDepth);
        h = mixStackTop(h, this.textureStack0, this.textureDepth0);
        h = mixStackTop(h, this.textureStack1, this.textureDepth1);
        h = mix(h, key().value());
        return h;
    }

    /** The parity hash's mixing step, shared with {@link StateParityAudit} so the two walks cannot diverge. */
    static long mix(long h, long value) {
        h ^= value;
        h *= 0x100000001b3L;
        return h;
    }

    static long mixStackTop(long h, float[] stack, int depth) {
        int top = (depth - 1) * MATRIX_FLOATS;
        for (int i = 0; i < MATRIX_FLOATS; i++) {
            h = mix(h, Float.floatToIntBits(stack[top + i]));
        }
        return h;
    }

    // -- matrix helpers -------------------------------------------------------------------------------------------

    private static void writeIdentity(float[] stack, int offset) {
        System.arraycopy(IDENTITY_16, 0, stack, offset, MATRIX_FLOATS);
    }

    /** Column-major {@code a * b} into {@code out}: the composite that applies {@code b} first, then {@code a}. */
    private static void multiplyInto(float[] a, float[] b, float[] out) {
        for (int col = 0; col < 4; col++) {
            int colBase = col * 4;
            float b0 = b[colBase];
            float b1 = b[colBase + 1];
            float b2 = b[colBase + 2];
            float b3 = b[colBase + 3];
            for (int row = 0; row < 4; row++) {
                out[colBase + row] = a[row] * b0 + a[4 + row] * b1 + a[8 + row] * b2 + a[12 + row] * b3;
            }
        }
    }

    /** The register's in-place rotation, carried onto a plain array top. */
    private static void rotateTopInPlace(float[] m, int top, float angleDegrees, float x, float y, float z) {
        int axis = x == 1.0f && y == 0.0f && z == 0.0f ? 0
                : x == 0.0f && y == 1.0f && z == 0.0f ? 1
                : x == 0.0f && y == 0.0f && z == 1.0f ? 2 : -1;
        if (axis >= 0) {
            double radians = Math.toRadians(angleDegrees);
            float c = (float) Math.cos(radians);
            float s = (float) Math.sin(radians);
            int a = top + (axis == 0 ? 4 : axis == 1 ? 8 : 0);
            int b = top + (axis == 0 ? 8 : axis == 1 ? 0 : 4);
            for (int row = 0; row < 4; row++) {
                float ma = m[a + row];
                float mb = m[b + row];
                m[a + row] = (ma * c) + (mb * s);
                m[b + row] = (mb * c) - (ma * s);
            }
            return;
        }
        double length = Math.sqrt((double) x * x + (double) y * y + (double) z * z);
        if (length == 0.0) {
            return;
        }
        double invLen = 1.0 / length;
        double nx = x * invLen;
        double ny = y * invLen;
        double nz = z * invLen;
        double radians = Math.toRadians(angleDegrees);
        double c = Math.cos(radians);
        double s = Math.sin(radians);
        double t = 1.0 - c;
        float r00 = (float) (t * nx * nx + c);
        float r01 = (float) (t * nx * ny + s * nz);
        float r02 = (float) (t * nx * nz - s * ny);
        float r10 = (float) (t * nx * ny - s * nz);
        float r11 = (float) (t * ny * ny + c);
        float r12 = (float) (t * ny * nz + s * nx);
        float r20 = (float) (t * nx * nz + s * ny);
        float r21 = (float) (t * ny * nz - s * nx);
        float r22 = (float) (t * nz * nz + c);
        for (int row = 0; row < 4; row++) {
            float x0 = m[top + row];
            float x1 = m[top + 4 + row];
            float x2 = m[top + 8 + row];
            m[top + row] = (x0 * r00) + (x1 * r01) + (x2 * r02);
            m[top + 4 + row] = (x0 * r10) + (x1 * r11) + (x2 * r12);
            m[top + 8 + row] = (x0 * r20) + (x1 * r21) + (x2 * r22);
        }
    }
}
