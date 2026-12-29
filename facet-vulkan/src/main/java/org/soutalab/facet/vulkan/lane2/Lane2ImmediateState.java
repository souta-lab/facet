package org.soutalab.facet.vulkan.lane2;

import java.util.ArrayDeque;

import org.soutalab.facet.vulkan.NativeRasterState;
import org.soutalab.facet.vulkan.NativeTextureBindings;
import org.soutalab.facet.vulkan.PipelineStateKey;
import org.soutalab.facet.vulkan.VulkanCullState;
import org.soutalab.facet.vulkan.VulkanDiagnostics;

/**
 * The renderer state that Minecraft's and Forge's {@code GlStateManager} calls are translated into.
 * <p>
 * This is the state half of the Forge API swap. A mod calls
 * {@code GlStateManager.func_179147_l()} (blend on) or pushes a matrix; those calls must not reach OpenGL. They land
 * here instead, and the draw entry turns the accumulated state plus the batch's vertex format into a pipeline key,
 * so a pipeline is only created when a draw actually needs it - the deferred selection the policy asks for.
 * <p>
 * Seated in the Lane 2 mirror household since the E5 seat A move (Neon E4 ruling 2026-11-28; this class is the
 * former {@code VulkanGlState} of the backend package): the single production instance is owned by
 * {@link Lane2StateMirror} and reached through {@link Lane2StateMirror#immediate()}, so the immediate funnel's
 * working state and the mirror the converter syncs against share one owner. The matrix mode lives here in GL
 * enum terms, with the mirror's accessors delegating to it.
 * <p>
 * Matrices are kept as {@code float[16]} column-major arrays, matching what the terrain path already uploads into its
 * push-constant block, so no conversion is needed at draw time and this class carries no matrix library dependency
 * that the shadow step would have to relocate.
 * <p>
 * Threading: render thread only, like the rest of the backend.
 */
public final class Lane2ImmediateState {
    private static final int MATRIX_FLOATS = 16;

    /** The default state Minecraft starts a frame with, as far as this renderer tracks it. */
    private final ArrayDeque<float[]> modelViewStack = new ArrayDeque<float[]>();
    private final ArrayDeque<float[]> projectionStack = new ArrayDeque<float[]>();
    // Texture matrices are per texture unit in the fixed pipeline: glMatrixMode(GL_TEXTURE) addresses the matrix of
    // whichever unit setActiveTexture last selected. A single shared stack let the lightmap's unit-1 transform
    // (scale 1/256, translate 8, written every frame by enableLightmap) leak onto unit 0, where a texture-matrix
    // read for the item glint would then report the lightmap's matrix instead. Vanilla uses units 0 and 1; other
    // units clamp to 0, which is what an out-of-range setActiveTexture would hit anyway.
    private final ArrayDeque<float[]> textureStack0 = new ArrayDeque<float[]>();
    private final ArrayDeque<float[]> textureStack1 = new ArrayDeque<float[]>();

    // The matrix mode's single owner for both routes, held here in GL enum values since the E5
    // seat A move (Neon E4 ruling 2026-11-28): the Lane 2 mirror delegates its mode accessors to
    // this field, the immediate funnel converts to and from its ordinals in matrixMode() /
    // matrixMode(int), and the capture entry writes the mirror directly since the old GLSM
    // forwarding record was deleted in E4-b2-tail. A direct GL11.glMatrixMode call that reaches
    // only one route therefore still moves the mode the other route's stack machinery selects
    // by - the disagreement the former double ownership allowed stays gone (the M-3 property).
    private static final int GL_MODELVIEW_VALUE = 0x1700;
    private static final int GL_PROJECTION_VALUE = 0x1701;
    private static final int GL_TEXTURE_VALUE = 0x1702;
    private volatile int matrixModeGl = GL_MODELVIEW_VALUE;
    /** GL's two blend equations; {@code GL_FUNC_ADD} is GL's initial state and what the pipelines baked alone. */
    /** Which channels a write may touch: bit 0 red, 1 green, 2 blue, 3 alpha (Vulkan's own component bits). */
    private boolean depthTestEnabled = true;
    /**
     * The OpenGL depth-function constant (GL_LESS &c.), not an ordinal: the pipeline maps it to a compare op.
     * The initial value is GL's own initial state (GL_LESS, 513): a frame in which the game never calls
     * depthFunc draws with LESS, and the values a game does set arrive through {@link #depthFunc(int)}.
     * (R-136: this field used to initialise to 515 / GL_LEQUAL, so such frames drew LEQUAL where GL drew LESS.)
     */
    private int depthFunc = 513;
    private boolean depthMask = true;
    private boolean alphaTestEnabled;
    // GL's initial alpha function and reference (GL_ALWAYS, 0), the values GlStateManager's
    // own AlphaState starts from. The recorder writes GL enums into this field verbatim
    // (facet$alphaTestFuncGl answers it as a GL enum), so its initial must be a GL enum too:
    // the ordinal-era ALPHA_GREATER (4) it used to start from was neither a valid enum nor
    // the game's own default, and the parity audit's zero-drift gate reads exactly that
    // divergence at the first capture of every run. The value is inert while the alpha test
    // is disabled, which is the only state it can be observed in before the game's first
    // alphaFunc call, so aligning it changes no drawn frame.
    private int alphaFunc = 519;
    private float alphaRef = 0.0f;
    private boolean lightingEnabled;
    /**
     * Eye-space direction each enabled light points, captured the way GL stores it: modelview times the position.
     * The initial values are GL's own defaults, not zero: every light's position starts at (0, 0, 1, 0), a
     * directional light down +z, which is what a caller that enables GL_LIGHTING without setting positions
     * is promised - and what the GLSM household's LightState starts from (seam T-5: these arrays used to
     * start all-zero, so such a caller lit nothing and drew black on this lane while GLSM agreed with GL).
     */
    private final float[] lightDirections = {0.0f, 0.0f, 1.0f, 0.0f, 0.0f, 1.0f};
    /**
     * Per-light diffuse colour; GL_DIFFUSE at call time, RGB triples for lights 0 and 1. GL's defaults:
     * light 0 is (1, 1, 1, 1), every other light is (0, 0, 0, 1) - the same split LightState applies.
     */
    private final float[] lightDiffuse = {1.0f, 1.0f, 1.0f, 0.0f, 0.0f, 0.0f};
    /** The scene ambient term GL_LIGHT_MODEL_AMBIENT carries; GL's default is (0.2, 0.2, 0.2, 1). */
    private final float[] lightAmbient = {0.2f, 0.2f, 0.2f};
    /** Bit i set when light i is enabled; vanilla item lighting enables exactly lights 0 and 1. */
    private int lightsEnabledMask;
    /** Bumped by every lighting setter; see {@link #lightGeneration()}. */
    private long lightGeneration;
    /**
     * Bumped by every setter that can change a value a model replay's tuple carries, except the matrices.
     * <p>
     * The replay path keeps the tuple it resolved (the state signature, the colour, the texture affine, the projection)
     * and has to prove that a later replay of the same list would resolve the same bytes. Comparing those bytes costs a
     * capture of nineteen inputs plus dozens of compares per replay; comparing one version per group is one read and one
     * compare and is exactly as strong <em>provided</em> every mutator bumps its group. That is the contract this field
     * exists to make checkable: the setters in this class are the only writers of the fields the signature reads (the
     * raster mirror, depth, the alpha test, cull, colorMask, the lighting enable and the current colour), so nothing can
     * move one of them without moving this number.
     * <p>
     * Deliberately not bumped by a modelview change: the modelview is the one input a repeated replay is allowed to
     * change, and bumping here would refuse every replay. The projection and the texture matrices have their own
     * versions for the same reason, and the light state has {@link #lightGeneration()}.
     */
    private long stateVersion;
    /** Bumped only by a projection-stack mutation: see {@link #projectionVersion()}. */
    private long projectionVersion;
    /** Bumped only by a texture-matrix mutation, on either unit: see {@link #textureMatrixVersion()}. */
    private long textureMatrixVersion;
    /** The GL name of the bound texture; 0 means none, which is what the immediate path refuses to draw with. */
    private float alphaFuncReference = 0.0f;
    private int shadeModel = SHADE_SMOOTH;
    private float colorRed = 1.0f;
    private float colorGreen = 1.0f;
    private float colorBlue = 1.0f;
    private float colorAlpha = 1.0f;
    private long boundTexture;
    /**
     * The first caller this state model saw each texture name bound through. The stub's bind-site map covers the two
     * routes its own records know (the {@code GlStateManager.bindTexture} hook and the function-table dispatch), but
     * the state model is also written through {@code immediateState.bindTexture} directly - the E2E pack's texture
     * 506 reached the "no mirror" refusal with no bind site anywhere, and this map is the layer that cannot be
     * bypassed. One stack walk per new name; repeat binds cost a map lookup.
     */
    private final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<String> firstBindSites =
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<String>();
    private static final int MAX_BIND_SITES = 4096;

    /** Matrix mode identifiers, matching the values Minecraft passes around. */
    public static final int MATRIX_MODE_MODELVIEW = 0;
    public static final int MATRIX_MODE_PROJECTION = 1;
    public static final int MATRIX_MODE_TEXTURE = 2;

    /**
     * Blend factor identifiers, in GL's own encoding.
     * <p>
     * The raw GL setters ({@code glBlendFunc} and friends) store their arguments unchanged in
     * {@link NativeRasterState}, {@code GL_BLEND_SRC_RGB} and its siblings must answer the same
     * enums, and both blend translators (the recorder's {@code glBlendFactorToVk} and the
     * converter tracker's {@code blendFactor}) switch on GL's values - so this owner keeps one
     * encoding rather than translating at each end. These constants used to be an internal
     * ordinal numbering (SRC_ALPHA as 2, ONE_MINUS_SRC_ALPHA as 3) that only the
     * {@code NativeRasterState} initialisers ever wrote: until a caller set a blend function,
     * the state read back as enums no translator knows - the tracker's switch fell to its
     * default factor and the recorder's to -1 (the cull constants below carry the same history,
     * and the seam census C-13 family is this shape).
     */
    public static final int BLEND_ZERO = 0;
    public static final int BLEND_ONE = 1;
    public static final int BLEND_SRC_COLOR = 0x0300;
    public static final int BLEND_ONE_MINUS_SRC_COLOR = 0x0301;
    public static final int BLEND_SRC_ALPHA = 0x0302;
    public static final int BLEND_ONE_MINUS_SRC_ALPHA = 0x0303;
    public static final int BLEND_DST_ALPHA = 0x0304;
    public static final int BLEND_ONE_MINUS_DST_ALPHA = 0x0305;
    public static final int BLEND_DST_COLOR = 0x0306;
    public static final int BLEND_ONE_MINUS_DST_COLOR = 0x0307;

    /**
     * GL's blend equations, as the constants GL itself defines them (these are not ordinals: the backend maps each
     * one to its Vulkan counterpart). {@code BLEND_FUNC_ADD} is GL's initial state.
     */
    public static final int BLEND_FUNC_ADD = 0x8006;
    public static final int BLEND_FUNC_SUBTRACT = 0x800A;
    public static final int BLEND_FUNC_REVERSE_SUBTRACT = 0x800B;
    public static final int BLEND_MIN = 0x8007;
    public static final int BLEND_MAX = 0x8008;

    /** Every colour channel writable: bit 0 red, 1 green, 2 blue, 3 alpha - Vulkan's own component bits. */
    public static final int COLOR_CHANNEL_ALL = 0xF;

    /** Depth and alpha function identifiers, matching the values Minecraft passes around. */
    public static final int DEPTH_NEVER = 0;
    public static final int DEPTH_LESS = 1;
    public static final int DEPTH_EQUAL = 2;
    public static final int DEPTH_LEQUAL = 3;
    public static final int DEPTH_GREATER = 4;
    public static final int DEPTH_NOTEQUAL = 5;
    public static final int DEPTH_GEQUAL = 6;
    public static final int DEPTH_ALWAYS = 7;
    public static final int ALPHA_NEVER = 0;
    public static final int ALPHA_LESS = 1;
    public static final int ALPHA_EQUAL = 2;
    public static final int ALPHA_LEQUAL = 3;
    public static final int ALPHA_GREATER = 4;
    public static final int ALPHA_NOTEQUAL = 5;
    public static final int ALPHA_GEQUAL = 6;
    public static final int ALPHA_ALWAYS = 7;

    /**
     * Cull face identifiers, in GL's own encoding.
     * <p>
     * The raw GL setter ({@code glCullFace}) stores its argument unchanged, and {@code GL_CULL_FACE_MODE} must answer
     * the same enum, so this owner keeps one encoding rather than translating at each end. The constants used to be an
     * internal 0/1/2 that only the {@code NativeRasterState.cullFace} initialiser ever wrote: until a caller set a face
     * the query answered 1 - not a GL enum and not {@code GL_BACK} - which the display-list leg measured as
     * {@code cf=1} against a Celeritas reference answering 1029 (one value, two encodings, the state-model shape
     * that keeps producing these holes).
     */
    public static final int CULL_FRONT = 0x0404;
    public static final int CULL_BACK = 0x0405;
    public static final int CULL_BOTH = 0x0408;

    /** Shade model identifiers. */
    public static final int SHADE_FLAT = 0;
    public static final int SHADE_SMOOTH = 1;

    private final NativeRasterState raster;
    private final NativeTextureBindings textures;

    /**
     * The single state table this funnel delegates to, or {@code null} on the legacy route.
     * <p>
     * The consumer cutover (final-form Step 2, completed after the table's own landing):
     * with {@code facet.state.singleTable} on, the GlStateManager mixin writes only {@link
     * RenderStateTable} and cancels the original bodies, so every value this class's
     * consumers read - the state signature, the replay versions, the matrices, the light
     * payload - must be sourced from that table or the draws render from the frozen
     * initial state this class starts in (the all-black presentation the cutover's first
     * landing produced). The delegation lives here, at the one seam every consumer
     * already reads through, rather than at the dozens of call sites: each accessor below
     * forwards to the table when this field is set, translating the two encodings that
     * differ (the shade model's ordinal, the matrix mode's) at this one place. With the
     * field null - the legacy and parity routes - every method is exactly the pre-cutover
     * behaviour, which is what lets the parity audit keep comparing the two households.
     * The cull pair and the front-face winding are not delegated: they live in the raster
     * ledger in every mode, and this class and the table both read them there.
     */
    private final RenderStateTable table;

    public Lane2ImmediateState() {
        this(new NativeRasterState());
    }

    public Lane2ImmediateState(NativeRasterState raster) {
        this(raster, new NativeTextureBindings(raster));
    }

    public Lane2ImmediateState(NativeRasterState raster, NativeTextureBindings textures) {
        this(raster, textures, null);
    }

    public Lane2ImmediateState(NativeRasterState raster, NativeTextureBindings textures,
                               RenderStateTable table) {
        this.raster = raster;
        this.textures = textures;
        this.table = table;
        // A fresh state starts in MODELVIEW, as GL does: the mode field's initial value carries
        // that meaning (before the E5 move the constructor wrote it into the shared GLSM record).
        // In production this runs once, when the Lane 2 mirror is created.
        this.modelViewStack.push(newIdentity());
        this.projectionStack.push(newIdentity());
        this.textureStack0.push(newIdentity());
        this.textureStack1.push(newIdentity());
    }

    /**
     * Pushes the current matrix of the active mode; paired with {@link #popMatrix()}.
     * <p>
     * The pushed slot comes from a small pool that {@link #popMatrix()} refills, because this runs for every glPushMatrix the game makes -
     * an entity or item draw pushes and pops several times - and a fresh float[16] each time was 977 MB of allocation in one JFR of the
     * world window, the largest single site in this class. Reuse is safe under the same rule that already applied to the stack: a matrix
     * belongs to whoever holds the top, and nothing may keep a reference to it after popping.
     */
    public void pushMatrix() {
        if (this.table != null) {
            // The funnel's stacks are unbounded and its pop at the base is silent; the
            // table's fixed stacks throw at both rails. GL itself answers an overflow
            // with an error and no state change, so the delegation skips at the rails
            // instead of throwing into a draw.
            if (activeTableDepth() < RenderStateTable.MAX_MATRIX_DEPTH) {
                this.table.pushMatrix();
            }
            return;
        }
        ArrayDeque<float[]> stack = stack(matrixMode());
        float[] pushed;
        if (this.matrixScratchPoolSize > 0) {
            int idx = --this.matrixScratchPoolSize;
            pushed = this.matrixScratchPool[idx];
            this.matrixScratchPool[idx] = null;
        } else {
            pushed = new float[MATRIX_FLOATS];
        }
        System.arraycopy(stack.peek(), 0, pushed, 0, MATRIX_FLOATS);
        stack.push(pushed);
        noteMatrixMutation();
    }

    public void popMatrix() {
        if (this.table != null) {
            if (activeTableDepth() > 1) {
                this.table.popMatrix();
            }
            return;
        }
        ArrayDeque<float[]> stack = stack(matrixMode());
        if (stack.size() > 1) {
            float[] popped = stack.pop();
            if (popped != null && this.matrixScratchPoolSize < MATRIX_POOL_LIMIT) {
                this.matrixScratchPool[this.matrixScratchPoolSize++] = popped;
            }
            noteMatrixMutation();
        }
    }

    /** Replaces the active matrix with the identity, the {@code glLoadIdentity} case. */
    public void loadIdentity() {
        if (this.table != null) {
            this.table.loadIdentity();
            return;
        }
        System.arraycopy(IDENTITY, 0, top(matrixMode()), 0, MATRIX_FLOATS);
        noteMatrixMutation();
    }

    /** The depth of the stack the table's current mode addresses (the push/pop rail guard). */
    private int activeTableDepth() {
        int mode = this.table.matrixMode();
        if (mode == RenderStateTable.GL_PROJECTION) {
            return this.table.projectionDepth();
        }
        if (mode == RenderStateTable.GL_TEXTURE) {
            return this.table.textureDepth(this.table.activeTextureUnit());
        }
        return this.table.modelviewDepth();
    }

    /** The table's named-stack setters take exactly sixteen floats; longer inputs are trimmed through the scratch. */
    private float[] exact16(float[] values) {
        if (values.length == MATRIX_FLOATS) {
            return values;
        }
        System.arraycopy(values, 0, this.matrixScratch, 0, MATRIX_FLOATS);
        return this.matrixScratch;
    }

    /**
     * Applies the same transform {@code glTranslate}/{@code glRotate}/{@code glScale} would, by multiplying the
     * active matrix in place. The argument order and the sign of the rotation follow OpenGL so a mirrored matrix is
     * numerically what the GL call would have produced.
     */
    public void translate(double x, double y, double z) {
        if (this.table != null) {
            this.table.translate((float) x, (float) y, (float) z);
            return;
        }
        // Applied directly rather than by building a translation matrix and running the 4x4 multiply: in column-major
        // order a translation only rewrites column 3, and the three columns before it are unchanged. This is the call a
        // tile entity renderer makes per part, so the 64 multiply-adds it used to spend are worth not spending.
        float[] m = top(matrixMode());
        float tx = (float) x;
        float ty = (float) y;
        float tz = (float) z;
        float m12 = (m[0] * tx) + (m[4] * ty) + (m[8] * tz) + m[12];
        float m13 = (m[1] * tx) + (m[5] * ty) + (m[9] * tz) + m[13];
        float m14 = (m[2] * tx) + (m[6] * ty) + (m[10] * tz) + m[14];
        float m15 = (m[3] * tx) + (m[7] * ty) + (m[11] * tz) + m[15];
        m[12] = m12;
        m[13] = m13;
        m[14] = m14;
        m[15] = m15;
        noteMatrixMutation();
    }

    public void scale(double x, double y, double z) {
        if (this.table != null) {
            this.table.scale((float) x, (float) y, (float) z);
            return;
        }
        // Same argument as translate: M * S with a diagonal S scales each of the first three columns and leaves the
        // fourth alone, so the product is three column writes per column rather than a full multiply.
        float[] m = top(matrixMode());
        float sx = (float) x;
        float sy = (float) y;
        float sz = (float) z;
        for (int row = 0; row < 4; row++) {
            m[row] *= sx;
            m[4 + row] *= sy;
            m[8 + row] *= sz;
        }
        noteMatrixMutation();
    }

    public void rotate(double angleDegrees, double x, double y, double z) {
        // Non-finite angle/axis: no-op, as in LightStateRegister.rotateCurrentMatrix -
        // NaN would poison the stack top (and the table cast of it) for later draws.
        if (!Double.isFinite(angleDegrees) || !Double.isFinite(x) || !Double.isFinite(y)
                || !Double.isFinite(z)) {
            return;
        }
        if (this.table != null) {
            // The legacy body below returns without a mutation for a zero axis; the
            // table's rotate would still mark the group dirty, so the guard lives here.
            if (x == 0.0 && y == 0.0 && z == 0.0) {
                return;
            }
            this.table.rotate((float) angleDegrees, (float) x, (float) y, (float) z);
            return;
        }
        // A rotation about a positive unit axis - nearly every vanilla model part's call - changes only the two columns
        // that axis does not own, and needs no normalisation: the general path below gives the same matrix with c, s
        // folded into the identity's zeros, at three times the work.
        int axis = x == 1.0 && y == 0.0 && z == 0.0 ? 0 : x == 0.0 && y == 1.0 && z == 0.0 ? 1
                : x == 0.0 && y == 0.0 && z == 1.0 ? 2 : -1;
        if (axis >= 0) {
            double axisRadians = Math.toRadians(angleDegrees);
            float c = (float) Math.cos(axisRadians);
            float s = (float) Math.sin(axisRadians);
            // Columns a and b of the product are m*(c*ea + s*eb) and m*(-s*ea + c*eb) for the axis's right-handed pair.
            int a = axis == 0 ? 4 : axis == 1 ? 8 : 0;
            int b = axis == 0 ? 8 : axis == 1 ? 0 : 4;
            float[] m = top(matrixMode());
            for (int row = 0; row < 4; row++) {
                float ma = m[a + row];
                float mb = m[b + row];
                m[a + row] = (ma * c) + (mb * s);
                m[b + row] = (mb * c) - (ma * s);
            }
            noteMatrixMutation();
            return;
        }
        double radians = Math.toRadians(angleDegrees);
        double length = Math.sqrt((x * x) + (y * y) + (z * z));
        // A finite axis large enough to overflow the squared length has no usable
        // normalisation here either (invLen 0, components NaN); refuse it too.
        if (!(length > 0.0) || !Double.isFinite(length)) {
            return;
        }
        double invLen = 1.0 / length;
        double nx = x * invLen;
        double ny = y * invLen;
        double nz = z * invLen;
        float c = (float) Math.cos(radians);
        float s = (float) Math.sin(radians);
        float t = 1.0f - c;
        // Column-major rotation matrix around the normalised axis, as glRotatef builds it.
        float r00 = (float) ((nx * nx * t) + c);
        float r01 = (float) ((ny * nx * t) + (nz * s));
        float r02 = (float) ((nz * nx * t) - (ny * s));
        float r10 = (float) ((nx * ny * t) - (nz * s));
        float r11 = (float) ((ny * ny * t) + c);
        float r12 = (float) ((nz * ny * t) + (nx * s));
        float r20 = (float) ((nx * nz * t) + (ny * s));
        float r21 = (float) ((ny * nz * t) - (nx * s));
        float r22 = (float) ((nz * nz * t) + c);
        // Applied in place rather than through the general 4x4 product, for the same reason translate and scale are:
        // a rotation's fourth column is exactly (0,0,0,1), so only the first three columns of the product can differ
        // from the matrix's own. That is 36 multiply-adds instead of 64, on a call a tile entity renderer makes per
        // part - rotate is 1.1% of the frame's samples in the warm profile.
        float[] m = top(matrixMode());
        for (int row = 0; row < 4; row++) {
            float x0 = m[row];
            float x1 = m[4 + row];
            float x2 = m[8 + row];
            // Column j of the product takes the coefficients of column j of the rotation: r0j, r1j, r2j in this
            // naming, because the rotation's own array is column-major and rIJ is element (row I + 1, column J + 1).
            m[row] = (x0 * r00) + (x1 * r01) + (x2 * r02);
            m[4 + row] = (x0 * r10) + (x1 * r11) + (x2 * r12);
            m[8 + row] = (x0 * r20) + (x1 * r21) + (x2 * r22);
        }
        noteMatrixMutation();
    }

    /**
     * The per-call scratch for the buffer forms and the multiply's result: the callers each used to allocate a fresh
     * {@code float[16]} per call, on a path the matrix census measures at hundreds of calls per frame. The scratch is
     * an instance field because this class already documents the render-thread confinement its stacks rely on; a
     * shared array is safe because every consumer below copies the values out before returning (loadMatrix's
     * arraycopy, multiply's read into {@link #multiplyResult}), and no caller may hold the reference.
     */
    private final float[] matrixScratch = new float[MATRIX_FLOATS];
    private final float[] multiplyResult = new float[MATRIX_FLOATS];

    /**
     * Per-stack peeks for the table delegation: {@link #peekMatrix} must not copy, so each
     * stack the table can address gets its own scratch - a caller may hold a projection
     * peek and a modelview peek at the same time, and the two must not alias.
     */
    private final float[] tableModelviewPeek = new float[MATRIX_FLOATS];
    private final float[] tableProjectionPeek = new float[MATRIX_FLOATS];
    private final float[] tableTexturePeek0 = new float[MATRIX_FLOATS];
    private final float[] tableTexturePeek1 = new float[MATRIX_FLOATS];

    /** Replaces the active matrix from a column-major buffer, the {@code glLoadMatrix} case. */
    public void loadMatrixBuffer(java.nio.FloatBuffer buffer) {
        if (buffer == null || buffer.remaining() < MATRIX_FLOATS) {
            return;
        }
        float[] matrix = this.matrixScratch;
        buffer.get(buffer.position(), matrix, 0, MATRIX_FLOATS);
        loadMatrix(matrix);
    }

    /** Multiplies the active matrix by a column-major buffer, the {@code glMultMatrix} case. */
    public void multiplyMatrixBuffer(java.nio.FloatBuffer buffer) {
        if (buffer == null || buffer.remaining() < MATRIX_FLOATS) {
            return;
        }
        float[] matrix = this.matrixScratch;
        buffer.get(buffer.position(), matrix, 0, MATRIX_FLOATS);
        multiplyMatrix(matrix);
    }

    /** Replaces the active matrix; Minecraft uses this for {@code glLoadIdentity} and ortho/projection setup. */
    public void loadMatrix(float[] matrix) {
        if (matrix == null || matrix.length < MATRIX_FLOATS) {
            throw new IllegalArgumentException("a matrix must have at least " + MATRIX_FLOATS + " floats");
        }
        if (this.table != null) {
            this.table.setCurrentMatrix(exact16(matrix));
            return;
        }
        System.arraycopy(matrix, 0, top(matrixMode()), 0, MATRIX_FLOATS);
        noteMatrixMutation();
    }

    /** Multiplies the active matrix in place, the {@code glMultMatrixf} case. */
    public void multiplyMatrix(float[] matrix) {
        if (matrix == null || matrix.length < MATRIX_FLOATS) {
            throw new IllegalArgumentException("a matrix must have at least " + MATRIX_FLOATS + " floats");
        }
        if (this.table != null) {
            this.table.multMatrix(exact16(matrix));
            return;
        }
        float[] top = top(matrixMode());
        multiply(top, matrix, this.multiplyResult);
        System.arraycopy(this.multiplyResult, 0, top, 0, MATRIX_FLOATS);
        noteMatrixMutation();
    }

    /** {@return a copy of the active matrix}, for the push-constant block a draw uploads. */
    public float[] matrix(int mode) {
        if (this.table != null) {
            return copy(peekMatrix(mode));
        }
        return copy(top(mode));
    }

    /**
     * {@return the active matrix's elements without copying}, for a caller that copies them out or reads a few and does
     * not need the sixteen-float snapshot {@link #matrix(int)} allocates. The batch-accept path reads the projection
     * and modelview tops into {@code glProjection}/{@code glModelView} per batch - a copy fed straight to
     * {@code arraycopy} was a wasted allocation on a ~3600-batch frame. The returned array is the stack's own - do not
     * write into it.
     */
    public float[] peekMatrix(int mode) {
        if (this.table != null) {
            switch (mode) {
                case MATRIX_MODE_PROJECTION:
                    this.table.projectionMatrix(this.tableProjectionPeek);
                    return this.tableProjectionPeek;
                case MATRIX_MODE_TEXTURE: {
                    int unit = this.table.activeTextureUnit();
                    float[] peek = unit == 1 ? this.tableTexturePeek1 : this.tableTexturePeek0;
                    this.table.textureMatrix(unit, peek);
                    return peek;
                }
                case MATRIX_MODE_MODELVIEW:
                default:
                    this.table.modelviewMatrix(this.tableModelviewPeek);
                    return this.tableModelviewPeek;
            }
        }
        return top(mode);
    }

    /**
     * {@return a copy of the named texture unit's matrix}, regardless of which unit is active: the immediate path's
     * draws all sample unit 0, so the unit-1 lightmap matrix - which the game rewrites every frame - must not read
     * as theirs.
     */
    public float[] textureMatrix(int unit) {
        if (this.table != null) {
            float[] peek = unit == 1 ? this.tableTexturePeek1 : this.tableTexturePeek0;
            this.table.textureMatrix(unit, peek);
            return copy(peek);
        }
        return copy((unit == 1 ? this.textureStack1 : this.textureStack0).peek());
    }

    /**
     * {@return the named texture unit's matrix elements without copying}, for a caller that reads a few elements and
     * does not need the sixteen-float snapshot {@link #textureMatrix(int)} allocates. The immediate path's
     * {@code textureAffine} reads six elements once per closed group (~3600/frame); the copy was pure allocation on
     * the 99%-identity path. The returned array is the stack's own - do not write into it.
     */
    public float[] peekTextureMatrix(int unit) {
        if (this.table != null) {
            float[] peek = unit == 1 ? this.tableTexturePeek1 : this.tableTexturePeek0;
            this.table.textureMatrix(unit, peek);
            return peek;
        }
        return (unit == 1 ? this.textureStack1 : this.textureStack0).peek();
    }

    /**
     * Writes sixteen values into the named texture unit's stack top, regardless of which unit is
     * active: the converter excursion's write-back seat for the texture matrices, mirroring
     * {@link #textureMatrix(int)} on the read side.
     */
    public void setTextureMatrix(int unit, float[] values) {
        if (this.table != null) {
            this.table.setTextureMatrix(unit, exact16(values));
            return;
        }
        System.arraycopy(values, 0, (unit == 1 ? this.textureStack1 : this.textureStack0).peek(), 0, 16);
        noteMatrixMutation(MATRIX_MODE_TEXTURE);
    }

    /**
     * Writes sixteen values into the current top of a stack.
     * <p>
     * {@link #matrix(int)} returns a **copy**, so writing into what it returns - which two earlier changes did - silently
     * discarded the values. The counters caught it: the array written to and the array read back had different identities
     * while nothing reset either of them. Anything that means to change the mirrored state has to go through here.
     */
    public void setMatrix(int mode, float[] values) {
        if (this.table != null) {
            switch (mode) {
                case MATRIX_MODE_PROJECTION:
                    this.table.setProjectionMatrix(exact16(values));
                    break;
                case MATRIX_MODE_TEXTURE:
                    this.table.setTextureMatrix(this.table.activeTextureUnit(), exact16(values));
                    break;
                case MATRIX_MODE_MODELVIEW:
                default:
                    this.table.setModelviewMatrix(exact16(values));
                    break;
            }
            return;
        }
        System.arraycopy(values, 0, top(mode), 0, 16);
        noteMatrixMutation(mode);
    }

    /**
     * {@return the active matrix mode as this class's ordinal} ({@link #MATRIX_MODE_MODELVIEW} and
     * friends). The owner is this class's GL-enum field (see {@link #matrixModeGl()}); the conversion
     * lives here so that owner stays in GL terms. An unrecognised GL value reads as MODELVIEW, the
     * same fall-through the backend's GL-to-ordinal mapping and {@code stack(int)}'s default use.
     */
    public int matrixMode() {
        int glMode = matrixModeGl();
        if (glMode == GL_PROJECTION_VALUE) {
            return MATRIX_MODE_PROJECTION;
        }
        if (glMode == GL_TEXTURE_VALUE) {
            return MATRIX_MODE_TEXTURE;
        }
        return MATRIX_MODE_MODELVIEW;
    }

    /** {@return the active matrix mode in GL enum terms} - the owner's own encoding. */
    public int matrixModeGl() {
        return this.table != null ? this.table.matrixMode() : this.matrixModeGl;
    }

    /** Sets the active matrix mode from a GL enum value, as the mirror and the legacy record do. */
    public void matrixModeGl(int glMode) {
        if (this.table != null) {
            this.table.setMatrixMode(glMode);
            return;
        }
        this.matrixModeGl = glMode;
    }

    /**
     * Seeds the projection and modelview stacks from OpenGL once, at installation.
     * <p>
     * The mirrored stack starts empty, so everything Minecraft set up before the hooks were installed is missing from it -
     * the first dump showed exactly that as a modelview without its translation. This is a single read used as a
     * bootstrap, not a per-batch one, and it happens before any mirror comparison is recorded.
     */
    public void copyMatricesFrom(float[] projection, float[] modelView) {
        setMatrix(MATRIX_MODE_PROJECTION, projection);
        setMatrix(MATRIX_MODE_MODELVIEW, modelView);
    }

    /**
     * Sets the active matrix mode from this class's ordinal, writing through to the owner's
     * GL-enum field, so a mode set here is the mode the stub route's redundant-call skip sees
     * (and vice versa, through the legacy record's forwarding). An unrecognised ordinal writes
     * MODELVIEW, matching the getter's fall-through.
     */
    public void matrixMode(int mode) {
        if (this.table != null) {
            this.table.setMatrixMode(mode == MATRIX_MODE_PROJECTION ? GL_PROJECTION_VALUE
                    : mode == MATRIX_MODE_TEXTURE ? GL_TEXTURE_VALUE : GL_MODELVIEW_VALUE);
            return;
        }
        if (mode == MATRIX_MODE_PROJECTION) {
            this.matrixModeGl = GL_PROJECTION_VALUE;
        } else if (mode == MATRIX_MODE_TEXTURE) {
            this.matrixModeGl = GL_TEXTURE_VALUE;
        } else {
            this.matrixModeGl = GL_MODELVIEW_VALUE;
        }
    }

    /**
     * {@return the version of every replay-visible value this class holds outside the matrices and the light state}.
     * <p>
     * A model replay's tuple may be served from a cached one only while this number, {@link #projectionVersion()},
     * {@link #textureMatrixVersion()}, {@link #lightGeneration()} and the caller's own identities are unchanged: each
     * version moving means the bytes that depend on its group have to be compared again. The three are separate on
     * purpose - a texture-matrix edit must not refuse the state half, and a modelview edit must refuse none of them.
     */
    public long stateVersion() {
        if (this.table != null) {
            return this.table.stateVersion() + this.coverageVersion;
        }
        // The raster mirror owns its own version because the raw-GL adapter writes it without going through this class.
        // Both counters only increase, so their sum changes whenever either does: a false equality cannot come from one
        // moving and the other moving back.
        return this.stateVersion + this.raster.version() + this.colorVersion + this.lightMaskVersion
                + this.coverageVersion;
    }

    /**
     * {@return the version of the values the immediate path's state key is built from}: {@link #stateVersion()}
     * without the current colour and the per-light enables, which the key does not carry (the colour reaches the draw
     * as a push value). The GUI changes the colour around nearly every text run, and the offer-key census
     * (l19miss-amd) had 67% of the misses recomputing an identical key - a stateVersion moved by the colour.
     */
    public long keyStateVersion() {
        if (this.table != null) {
            return this.table.keyStateVersion() + this.coverageVersion;
        }
        return this.stateVersion + this.raster.version() + this.coverageVersion;
    }

    /**
     * {@return a collision-free 64-bit bitmask of all key-relevant GLSM raster/blend/depth/alpha/lighting
     * state, or {@code -1L} when an uncommon enum or legacy fallback is active}.
     */
    public long packedKeyState() {
        if (this.table == null) {
            return -1L;
        }
        long bits = this.table.packedKeyState();
        if (bits < 0L) {
            return -1L;
        }
        return this.accumulateCoverage ? (bits | (1L << 45)) : bits;
    }

    /** Versions of the two replay-visible values the state key does not carry; see {@link #keyStateVersion()}. */
    private long colorVersion;
    private long lightMaskVersion;

    /** {@return the version of the projection stack; see {@link #stateVersion()}. */
    public long projectionVersion() {
        return this.table != null ? this.table.projectionVersion() : this.projectionVersion;
    }

    /** {@return the version of the texture-matrix stacks, both units; see {@link #stateVersion()}. */
    public long textureMatrixVersion() {
        return this.table != null ? this.table.textureMatrixVersion() : this.textureMatrixVersion;
    }

    /**
     * {@return the version of every matrix stack together}, for the recorder's
     * captured-matrix freshness check. On the legacy route every matrix write also
     * reaches the backend and sets its dirty flag, so a constant is exact there;
     * under the single-table cutover the table is the only writer and its version
     * is the only witness that the tops moved (issue #955).
     */
    public long matrixVersion() {
        return this.table != null ? this.table.matrixVersion() : 0L;
    }

    /** Records that a matrix on the active stack moved: the mode decides which version that is. */
    private void noteMatrixMutation() {
        noteMatrixMutation(matrixMode());
    }

    /** Records that a matrix on the named stack moved. */
    private void noteMatrixMutation(int mode) {
        if (mode == MATRIX_MODE_PROJECTION) {
            this.projectionVersion++;
        } else if (mode == MATRIX_MODE_TEXTURE) {
            this.textureMatrixVersion++;
        }
    }

    /** Records that a setter changed a replay-visible value outside the matrices; see {@link #stateVersion()}. */
    private void noteStateMutation() {
        this.stateVersion++;
    }

    public boolean blendEnabled() {
        return this.table != null ? this.table.blendEnabled() : this.raster.blendEnabled();
    }

    public void blendEnabled(boolean enabled) {
        if (this.table != null) {
            this.table.setBlendEnabled(enabled);
            return;
        }
        if (this.raster.blendEnabled() == enabled) {
            return;
        }
        this.raster.blendEnabled(enabled);
        noteStateMutation();
    }

    /**
     * {@return whether the current factors actually mix anything}
     * <p>
     * Minecraft 1.12.2 leaves blending enabled and expresses "no blending" as the {@code ONE, ZERO} function rather than by
     * disabling it - which is why counting the enable bit reported every batch as translucent. The function is the honest
     * question to ask.
     */
    public boolean blendMixes() {
        return blendSrcRgb() != BLEND_ONE || blendDstRgb() != BLEND_ZERO;
    }

    public void blendFunc(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        if (this.table != null) {
            this.table.setBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
            return;
        }
        this.raster.blendFunc(srcRgb, dstRgb, srcAlpha, dstAlpha);
        // No bump of our own: stateVersion() adds raster.version(), which moves exactly when the raster value changes.
    }

    public int blendSrcRgb() {
        return this.table != null ? this.table.blendSrcRgb() : this.raster.blendSrcRgb();
    }

    public int blendDstRgb() {
        return this.table != null ? this.table.blendDstRgb() : this.raster.blendDstRgb();
    }

    /**
     * Makes draws accumulate alpha as coverage instead of using the game's alpha factors, for a target that is
     * laid over the frame afterwards (the HUD cache's faces). The screen's own alpha is never looked at, so the
     * game is free to overwrite it; the layer's alpha decides how much of the world shows through it. The game's
     * factors stay stored and readable, and apply again once this is off.
     */
    public void accumulateCoverage(boolean accumulate) {
        if (this.accumulateCoverage != accumulate) {
            this.accumulateCoverage = accumulate;
            this.coverageVersion++;
        }
    }

    private boolean accumulateCoverage;
    private long coverageVersion;

    public int blendSrcAlpha() {
        if (this.accumulateCoverage) {
            return BLEND_ONE;
        }
        return this.table != null ? this.table.blendSrcAlpha() : this.raster.blendSrcAlpha();
    }

    public int blendDstAlpha() {
        if (this.accumulateCoverage) {
            return BLEND_ONE_MINUS_SRC_ALPHA;
        }
        return this.table != null ? this.table.blendDstAlpha() : this.raster.blendDstAlpha();
    }

    /**
     * {@return the RGB blend equation}, as GL's own constant.
     * <p>
     * BH-07: the equation bakes into the pipeline's colour-blend attachment beside the factors, so it belongs in the
     * same mirror and the same key. {@code JsonBlendingMode} is the caller that can ask for a non-ADD equation
     * ({@code GlStateManager.glBlendEquation} -> {@code GL14.glBlendEquation} -> this process's GL entry, which used
     * to drop the call); ADD is GL's initial state and what every pipeline baked alone before this field existed.
     */
    public int blendEquationRgb() {
        return this.table != null ? this.table.blendEquationRgb() : this.raster.blendEquationRgb();
    }

    public int blendEquationAlpha() {
        return this.table != null ? this.table.blendEquationAlpha() : this.raster.blendEquationAlpha();
    }

    public void blendEquation(int rgb, int alpha) {
        if (this.table != null) {
            this.table.setBlendEquation(rgb, alpha);
            return;
        }
        this.raster.blendEquation(rgb, alpha);
        // No bump of our own: stateVersion() adds raster.version(), which moves exactly when the raster value changes.
    }

    /**
     * {@return which channels a write may touch}, as the {@code VK_COLOR_COMPONENT_*} nibble (R=1, G=2, B=4, A=8).
     * <p>
     * BH-10: all four by default - GL's own initial state and what every pipeline baked before this field existed.
     * The Fancy-cloud depth-only pass clears all four ({@code RenderGlobal:1655
     * colorMask(false,false,false,false)}); without the mask in the key the depth-only batch and the visible batch
     * that follows it are the same pipeline, and the depth pass paints colour.
     */
    public int colorMask() {
        return this.table != null ? this.table.colorWriteMask() : this.raster.colorMask();
    }

    public void colorMask(int mask) {
        if (this.table != null) {
            this.table.setColorMask(mask);
            return;
        }
        this.raster.colorMask(mask);
        // No bump of our own: stateVersion() adds raster.version(), which moves exactly when the raster value changes.
    }

    /** {@return the live blend state and colour mask}, packed for a captured draw. */
    public int packedBlendState() {
        return org.soutalab.facet.core.shader.GameBlendState.pack(blendEnabled(),
                blendSrcRgb(), blendDstRgb(), blendSrcAlpha(), blendDstAlpha(),
                blendEquationRgb(), blendEquationAlpha(), colorMask());
    }

    public boolean depthTestEnabled() {
        return this.table != null ? this.table.depthTestEnabled() : this.depthTestEnabled;
    }

    public void depthTestEnabled(boolean enabled) {
        if (this.table != null) {
            this.table.setDepthTestEnabled(enabled);
            return;
        }
        if (this.depthTestEnabled == enabled) {
            return;
        }
        this.depthTestEnabled = enabled;
        noteStateMutation();
    }

    public int depthFunc() {
        return this.table != null ? this.table.depthFunc() : this.depthFunc;
    }

    public void depthFunc(int func) {
        if (this.table != null) {
            this.table.setDepthFunc(func);
            return;
        }
        if (this.depthFunc == func) {
            return;
        }
        this.depthFunc = func;
        noteStateMutation();
    }

    public boolean depthMask() {
        return this.table != null ? this.table.depthWriteEnabled() : this.depthMask;
    }

    public void depthMask(boolean mask) {
        if (this.table != null) {
            this.table.setDepthWriteEnabled(mask);
            return;
        }
        if (this.depthMask == mask) {
            return;
        }
        this.depthMask = mask;
        noteStateMutation();
    }

    /** The reference value of the alpha test, as the fragment shader compares against it. */
    public void alphaFuncReference(float reference) {
        if (Float.isNaN(reference)) {
            return;
        }
        reference = Math.max(0.0f, Math.min(1.0f, reference));
        if (this.table != null) {
            // The table keeps one alpha reference; BH-03's two spellings both land there.
            this.table.setAlphaFunc(this.table.alphaFunc(), reference);
            return;
        }
        if (this.alphaFuncReference == reference) {
            return;
        }
        this.alphaFuncReference = reference;
        noteStateMutation();
    }

    public float alphaFuncReference() {
        return this.table != null ? this.table.alphaRef() : this.alphaFuncReference;
    }

    public boolean cullEnabled() {
        return this.raster.cullEnabled();
    }

    public void cullEnabled(boolean enabled) {
        if (this.raster.cullEnabled() == enabled) {
            return;
        }
        this.raster.cullEnabled(enabled);
        noteStateMutation();
    }

    public int cullFace() {
        return this.raster.cullFace();
    }

    public void cullFace(int face) {
        this.raster.cullFace(face);
        // No bump of our own: stateVersion() adds raster.version(), which moves exactly when the raster value changes.
    }

    public int frontFace() {
        return this.raster.frontFace();
    }

    public void frontFace(int face) {
        this.raster.frontFace(face);
        // No bump of our own: stateVersion() adds raster.version(), which moves exactly when the raster value changes.
    }

    /**
     * {@return the cull enable, face and winding in the one int the immediate state array carries}.
     * <p>
     * The pipelines bake all three (see {@link VulkanCullState}), so this is the value their cache is keyed by rather
     * than the enable alone.
     */
    public int cullState() {
        return VulkanCullState.encode(this.raster.cullEnabled(), this.raster.cullFace(), this.raster.frontFace());
    }

    /** {@return {@code glPolygonMode}'s front mode}, the value the state's polygon slot encodes. */
    public int polygonModeFront() {
        return this.raster.polygonModeFront();
    }

    public void polygonMode(int face, int mode) {
        this.raster.polygonMode(face, mode);
        // No bump of our own: stateVersion() adds raster.version(), which moves exactly when the raster value changes.
    }

    /** {@return the {@code GL_COLOR_LOGIC_OP} enable}, one of the two values the state's logic-op slot encodes. */
    public boolean logicOpEnabled() {
        return this.raster.logicOpEnabled();
    }

    public void logicOpEnabled(boolean enabled) {
        this.raster.logicOpEnabled(enabled);
        // No bump of our own, the polygon mode's reasoning above.
    }

    /** {@return the {@code glLogicOp} opcode}, the other value the logic-op slot encodes. */
    public int logicOp() {
        return this.raster.logicOp();
    }

    public void logicOp(int opcode) {
        this.raster.logicOp(opcode);
    }

    public boolean alphaTestEnabled() {
        return this.table != null ? this.table.alphaTestEnabled() : this.alphaTestEnabled;
    }

    public void alphaTestEnabled(boolean enabled) {
        if (this.table != null) {
            this.table.setAlphaTestEnabled(enabled);
            return;
        }
        if (this.alphaTestEnabled == enabled) {
            return;
        }
        this.alphaTestEnabled = enabled;
        noteStateMutation();
    }

    public int alphaFunc() {
        return this.table != null ? this.table.alphaFunc() : this.alphaFunc;
    }

    public float alphaRef() {
        return this.table != null ? this.table.alphaRef() : this.alphaRef;
    }

    /**
     * {@code GlStateManager.alphaFunc}: the comparison function and the reference value of the alpha test.
     * <p>
     * BH-03: this setter used to write {@code alphaRef} while the capture read {@code alphaFuncReference}, a second
     * field nothing on the game path ever wrote - it started at 0.1 and stayed there unless the font path's temporary
     * override touched it. Every {@code alphaFunc} the game made was therefore invisible: the batch was tested against
     * 0.1 whatever reference the caller asked for, and cutout content whose alpha sits between the two kept or lost
     * fragments against the wrong threshold. Both fields are written here so the two spellings of the same state cannot
     * diverge again while the callers of the older accessor still work.
     */
    public void alphaFunc(int func, float reference) {
        if (Float.isNaN(reference)) {
            return;
        }
        reference = Math.max(0.0f, Math.min(1.0f, reference));
        if (this.table != null) {
            this.table.setAlphaFunc(func, reference);
            return;
        }
        if (this.alphaFunc == func && this.alphaRef == reference && this.alphaFuncReference == reference) {
            return;
        }
        this.alphaFunc = func;
        this.alphaRef = reference;
        this.alphaFuncReference = reference;
        noteStateMutation();
    }

    public boolean lightingEnabled() {
        return this.table != null ? this.table.lightingEnabled() : this.lightingEnabled;
    }

    public void lightingEnabled(boolean enabled) {
        if (this.table != null) {
            this.table.setLightingEnabled(enabled);
            return;
        }
        // Unchanged is not a mutation (the offer-key census, l18miss-amd: every miss was a stateVersion move and 67%
        // recomputed the same key). The payload the light generation guards does not change with a repeated enable.
        if (this.lightingEnabled == enabled) {
            return;
        }
        this.lightingEnabled = enabled;
        this.lightGeneration++;
        noteStateMutation();
    }

    /**
     * {@return a counter that changes whenever any value of the fixed-function lighting payload changes}.
     * <p>
     * The payload is five vec4 of light directions, ambient and diffuse, captured once when an immediate group opens
     * (BH-05). The enable bit rides the state key, so toggling lighting closes a group - but a caller that changes a
     * light's direction or colour <em>without</em> toggling the enable used to leave the group open, and every batch
     * appended after the change was drawn with the earlier payload. Comparing a counter is the cheap form of the same
     * "state must reach the group" rule the blend factors, the write mask and the clip rectangle now follow: no
     * twenty-float array is built per batch just to notice that nothing moved.
     */
    public long lightGeneration() {
        return this.table != null ? this.table.lightGeneration() : this.lightGeneration;
    }

    public void lightEnabled(int index, boolean enabled) {
        if (this.table != null) {
            this.table.setLightEnabled(index, enabled);
            return;
        }
        // Only lights 0 and 1 are kept, so only a change of their mask is a mutation; a repeated enable, or a light
        // this mirror does not hold, moves no version.
        if (index < 0 || index >= 2) {
            return;
        }
        int previous = this.lightsEnabledMask;
        if (enabled) {
            this.lightsEnabledMask |= 1 << index;
        } else {
            this.lightsEnabledMask &= ~(1 << index);
        }
        if (this.lightsEnabledMask != previous) {
            this.lightGeneration++;
            this.lightMaskVersion++;
        }
    }

    public boolean lightEnabled(int index) {
        if (this.table != null) {
            return this.table.lightEnabled(index);
        }
        return index >= 0 && index < 2 && (this.lightsEnabledMask & (1 << index)) != 0;
    }

    /**
     * Stores a light direction exactly as the fixed pipeline keeps it: the position the caller passed, multiplied by
     * the modelview in force at the call. A {@code w} of zero marks a directional light - which is all vanilla's item
     * lighting uses - so only the three direction components of the transform are needed and no translation applies.
     */
    public void setLightPosition(int index, float x, float y, float z) {
        if (this.table != null) {
            // The table folds its own modelview top in, which is the same matrix this
            // funnel's peek reads under the delegation.
            this.table.setLightPosition(index, x, y, z);
            return;
        }
        if (index < 0 || index >= 2) {
            return;
        }
        float[] m = peekMatrix(MATRIX_MODE_MODELVIEW);
        int base = index * 3;
        float nx = m[0] * x + m[4] * y + m[8] * z;
        float ny = m[1] * x + m[5] * y + m[9] * z;
        float nz = m[2] * x + m[6] * y + m[10] * z;
        // Bumped only when the stored value really moves: the generation closes an immediate group, and vanilla
        // re-sets the same two lights every time enableStandardItemLighting runs, so a bump per call would split
        // groups that are identical - a cost with no correctness behind it.
        if (nx != this.lightDirections[base] || ny != this.lightDirections[base + 1]
                || nz != this.lightDirections[base + 2]) {
            this.lightDirections[base] = nx;
            this.lightDirections[base + 1] = ny;
            this.lightDirections[base + 2] = nz;
            this.lightGeneration++;
        }
    }

    public void setLightDiffuse(int index, float r, float g, float b) {
        if (this.table != null) {
            this.table.setLightDiffuse(index, r, g, b);
            return;
        }
        if (index < 0 || index >= 2) {
            return;
        }
        int base = index * 3;
        if (r != this.lightDiffuse[base] || g != this.lightDiffuse[base + 1] || b != this.lightDiffuse[base + 2]) {
            this.lightDiffuse[base] = r;
            this.lightDiffuse[base + 1] = g;
            this.lightDiffuse[base + 2] = b;
            this.lightGeneration++;
        }
    }

    public void setLightAmbient(float r, float g, float b) {
        if (this.table != null) {
            this.table.setLightAmbient(r, g, b);
            return;
        }
        if (r != this.lightAmbient[0] || g != this.lightAmbient[1] || b != this.lightAmbient[2]) {
            this.lightAmbient[0] = r;
            this.lightAmbient[1] = g;
            this.lightAmbient[2] = b;
            this.lightGeneration++;
        }
    }

    /**
     * Puts the fixed-function lighting payload back to a snapshot taken at a {@code glPushAttrib(GL_LIGHTING_BIT)}.
     *
     * <p>This is deliberately <em>not</em> {@link #setLightPosition}: that setter folds the modelview in force at the
     * call into the value, which is what the driver does when a caller sets a light. A restore is the opposite
     * operation - the snapshot already holds eye-space values, and the modelview at pop time is the pushed block's,
     * not the one the saved values were captured under. Multiplying again would rotate the restored direction by the
     * block's transform, which is the one thing a pop must not do.
     *
     * <p>{@code lightGeneration} moves once when anything really changed, so an immediate group opened before the pop
     * cannot be reused for a batch drawn after it with the earlier payload. A pop that restores the values already in
     * force (the common case: vanilla's {@code enableStandardItemLighting} writes the same two lights every time)
     * leaves the generation alone, so the group is not split for nothing.
     *
     * @param directions six floats, light 0 then light 1, eye-space
     * @param diffuse    six floats, light 0 then light 1
     * @param ambient    three floats, {@code GL_LIGHT_MODEL_AMBIENT}
     * @param shadeModel {@code GL_SHADE_MODEL}
     * @return whether any value moved, which is what the attribute census counts
     */
    public boolean restoreLightState(float[] directions, float[] diffuse, float[] ambient, int shadeModel) {
        // Validate every array before delegating or copying in place: a short or null array
        // used to throw mid-loop, after the earlier values had already moved but before the
        // generation bump - a partial restore no replay cache could see.
        if (directions == null || directions.length < 6
                || diffuse == null || diffuse.length < 6
                || ambient == null || ambient.length < 3) {
            throw new IllegalArgumentException(
                    "a light restore needs six direction floats, six diffuse floats and three ambient floats");
        }
        if (this.table != null) {
            return this.table.restoreLightState(directions, diffuse, ambient,
                    RenderStateTable.glShadeModel(shadeModel));
        }
        boolean changed = false;
        for (int i = 0; i < 6; i++) {
            if (directions[i] != this.lightDirections[i]) {
                this.lightDirections[i] = directions[i];
                changed = true;
            }
            if (diffuse[i] != this.lightDiffuse[i]) {
                this.lightDiffuse[i] = diffuse[i];
                changed = true;
            }
        }
        for (int i = 0; i < 3; i++) {
            if (ambient[i] != this.lightAmbient[i]) {
                this.lightAmbient[i] = ambient[i];
                changed = true;
            }
        }
        if (shadeModel != this.shadeModel) {
            this.shadeModel = shadeModel;
            changed = true;
        }
        if (changed) {
            this.lightGeneration++;
        }
        return changed;
    }

    /** {@return the eye-space direction of light index}, three floats starting at index*3. */
    public float[] lightDirections() {
        return this.table != null ? this.table.lightDirections() : this.lightDirections;
    }

    public float[] lightDiffuse() {
        return this.table != null ? this.table.lightDiffuse() : this.lightDiffuse;
    }

    public float[] lightAmbient() {
        return this.table != null ? this.table.lightAmbient() : this.lightAmbient;
    }

    public int lightsEnabledMask() {
        return this.table != null ? this.table.lightsEnabledMask() : this.lightsEnabledMask;
    }

    /**
     * Per-texture-unit binding and {@code TEXTURE_2D} enable.
     * <p>
     * BH-06: one field for both meant that a bind on unit 1 or 2 (the light map unit, a mod's own unit) replaced the
     * name the immediate path reads for its base sampler, and a {@code disableTexture2D} on one unit disabled it for
     * every unit. GL keeps both per unit, and vanilla's entity brightness path binds another unit and then returns to
     * unit 0 without re-binding - which is exactly the sequence that made unit 0 read the wrong texture. The arrays
     * are indexed by the unit number {@code activeTextureUnit} already tracks; unit 0 is the base sampler the
     * immediate path and {@code invalidateBoundTexture} read, and it keeps the old no-argument accessors' meaning.
     */


    /** Binds seen on a unit other than 0, and binds seen on unit 0 - the BH-06 observable in a leg. */
    private static long bindsOnOtherUnits;
    private static long bindsOnUnitZero;

    /** Bounded log of the first unit switches and the first binds that carry their unit, so BH-06's half is named. */
    private static int unitLogs;
    /** Its own budget: the bind log filled the shared one first, which suppressed every switch line (BH-06 re-take). */
    private static int unitSwitchLogs;
    private static final int UNIT_LOG_LIMIT = 24;
    /**
     * The panorama-id bind log gets its own smaller budget: ids in the 40-60 range were named unconditionally, but
     * textures 43 and 45 are real content textures that bind ~4 times a frame, and the unbounded line cost 3,402
     * printlns in a 400-tick leg - several times the cost of the bind it describes.
     */
    private static int unitRangeLogs;
    private static final int UNIT_RANGE_LOG_LIMIT = 40;

    /** {@return how many binds arrived on a unit other than 0, against how many on unit 0}. */
    public static String perUnitBindCensus() {
        return "bindsOnUnit0=" + bindsOnUnitZero + " bindsOnOtherUnits=" + bindsOnOtherUnits
                + " (before BH-06 the second kind overwrote the name unit 0 reads; the entity brightness path is the"
                + " caller that binds the light map unit and returns to unit 0 without re-binding)";
    }

    /** Records the GL name of the bound texture on the <em>active</em> unit, as {@code GlStateManager.func_179144_i} does. */
    public void bindTexture(int glTextureId) {
        // Under the delegation the active unit is the table's: the registry's own unit is
        // only moved by the explicit syncs (here, the unit setter and the Lane 3 entry
        // adoption), because the GlStateManager route no longer calls this class at all.
        int unit = this.table != null ? this.table.activeTextureUnit() : this.textures.activeUnit();
        if (org.soutalab.facet.vulkan.GuiTexTrace.ENABLED) {
            // The GUI texture trace's funnel seat: the unit this state model resolved for
            // the name, beside the registry's own unit at the same moment.
            org.soutalab.facet.vulkan.GuiTexTrace.funnelBind(glTextureId, unit, this.textures.activeUnit());
        }
        if (unit == 0) {
            bindsOnUnitZero++;
        } else {
            bindsOnOtherUnits++;
        }
        // Raised bound plus a separately bounded line for the panorama ids (45-49): the first ~22 binds never
        // reached them, which is the one measurement left between the panorama's mirror and the faces' group.
        boolean panoramaRange = glTextureId >= 40 && glTextureId <= 60;
        if ((panoramaRange && unitRangeLogs < UNIT_RANGE_LOG_LIMIT)
                || (!panoramaRange && unitLogs < 96)) {
            if (panoramaRange) {
                unitRangeLogs++;
            } else {
                unitLogs++;
            }
            org.soutalab.facet.vulkan.FacetLogLimiter.emit("[Facet] FACET_UNIT_BIND bind texture=" + glTextureId
                    + " activeUnit=" + unit + " bindsOnUnit0=" + bindsOnUnitZero
                    + " bindsOnOtherUnits=" + bindsOnOtherUnits);
        }
        if (this.table != null) {
            this.table.bindTexture(glTextureId);
            // The name registry the native route answers from keeps its own contract in
            // every mode (the mixin registers binds there too), so the name lands there
            // as well, on the table's unit.
            this.textures.activeUnit(unit);
        }
        this.textures.bindTexture2d(glTextureId);
        // A diagnostic, and not a free one: for a name it has not seen, this walks the stack. It used to run on every
        // bind - including the ones the font path issues per glyph - and the size check came *after* the lookup, so the
        // cost stayed after the table was full. Off unless diagnostics are asked for, and the size check first.
        if (glTextureId != 0 && VulkanDiagnostics.enabled() && this.firstBindSites.size() < MAX_BIND_SITES
                && !this.firstBindSites.containsKey(glTextureId)) {
            this.firstBindSites.put(glTextureId, bindSite());
        }
    }

    /**
     * {@return the caller that first bound this texture name through the state model, or {@code "none"} when it never
     * saw one}. Read by the "no mirror" refusal's {@code stateBoundBy} - the producer for a name the stub's own bind
     * records never saw.
     */
    public String firstBindSite(int glTextureId) {
        String site = this.firstBindSites.get(glTextureId);
        return site == null ? "none" : site;
    }

    /** {@return how many distinct texture names the state model has seen bound} - a full map explains a "none". */
    public int bindSiteCount() {
        return this.firstBindSites.size();
    }

    /** {@return the first few frames above the state-model writer}, so the bind's producer is named. */
    private static String bindSite() {
        StackTraceElement[] stack = new Throwable().getStackTrace();
        StringBuilder frames = new StringBuilder();
        int shown = 0;
        for (int i = 2; i < stack.length && shown < 5; i++) {
            String className = stack[i].getClassName();
            // The state model's own frames and the backend's forwarding say nothing about the game/mod caller.
            if (className.startsWith("org.soutalab.facet.vulkan.")) {
                continue;
            }
            if (shown++ > 0) {
                frames.append(" <- ");
            }
            frames.append(className).append('.').append(stack[i].getMethodName())
                    .append(':').append(stack[i].getLineNumber());
        }
        return frames.length() == 0 ? "(no frame above the state model)" : frames.toString();
    }

    /** {@return the GL name bound on {@code unit}}, or 0 when nothing is bound there. */
    public int boundTextureName(int unit) {
        return this.table != null ? this.table.boundTextureId(unit) : this.textures.texture2d(unit);
    }

    /** {@return the GL name bound on unit 0}, the base sampler the immediate path reads. */
    public int boundTextureName() {
        return this.table != null ? this.table.boundTextureId(0) : this.textures.texture2d(0);
    }

    /**
     * {@return whether binding {@code glTextureId} on the active unit would leave the mirror exactly as it is}.
     * <p>
     * This is what lets the {@code GlStateManager.bindTexture} hook skip a bind the mirror already holds. The game's own
     * per-unit cache ({@code GlStateManager.java:481-488}) skips the {@code GL11.glBindTexture} call for a repeated
     * name, but the hook is injected at the method's HEAD, so a cache hit still runs it - measured on an F3 leg:
     * 1,628,711 arrivals at this mirror for 1,280,000 glyphs, i.e. once per glyph, of which the overwhelming majority
     * bind the same font sheet again. Comparing per unit is what makes the skip exact: the value the mirror would be
     * set to is the value it already holds, so the call is a no-op and vanilla's filter - which sits upstream of the
     * hook - is not duplicated by it.
     */
    public boolean bindWouldChangeNothing(int glTextureId) {
        return this.table != null
                ? this.table.boundTextureId(this.table.activeTextureUnit()) == glTextureId
                : this.textures.unchanged(glTextureId);
    }

    /** {@return whether {@code TEXTURE_2D} is enabled on unit 0}, the base sampler's unit. */
    public boolean texture2dEnabled() {
        return this.table != null ? this.table.texture2dEnabled() : this.textures.enabled2d(0);
    }

    /** {@return whether {@code TEXTURE_2D} is enabled on {@code unit}}. */
    public boolean texture2dEnabled(int unit) {
        // The table keeps the enable per unit, as GL does (it kept one flag until the
        // final-form HUD defect measured the reduction wrong: the lightmap pair toggles
        // unit 1, and the single flag then answered "disabled" for unit 0's consumers,
        // the GUI among them - FF-FINAL-JAR section 12).
        return this.table != null ? this.table.texture2dEnabled(unit) : this.textures.enabled2d(unit);
    }

    /** Enables or disables {@code TEXTURE_2D} on the <em>active</em> unit, as {@code GlStateManager} does. */
    public void texture2dEnabled(boolean enabled) {
        if (this.table != null) {
            this.table.setTexture2dEnabled(enabled);
            this.textures.activeUnit(this.table.activeTextureUnit());
        }
        this.textures.enabled2d(enabled);
    }

    public int shadeModel() {
        return this.table != null
                ? (this.table.shadeModel() == 7424 ? SHADE_FLAT : SHADE_SMOOTH)
                : this.shadeModel;
    }

    public void shadeModel(int model) {
        if (this.table != null) {
            this.table.setShadeModel(RenderStateTable.glShadeModel(model));
            return;
        }
        this.shadeModel = model;
    }

    public void color(float red, float green, float blue, float alpha) {
        if (this.table != null) {
            this.table.setColor(red, green, blue, alpha);
            return;
        }
        // An unchanged value is not a mutation: stateVersion gates the offer-key and replay caches, and the GUI sets
        // the same colour around nearly every draw (the warm-window profile, l6prof).
        if (this.colorRed == red && this.colorGreen == green && this.colorBlue == blue && this.colorAlpha == alpha) {
            return;
        }
        this.colorRed = red;
        this.colorGreen = green;
        this.colorBlue = blue;
        this.colorAlpha = alpha;
        this.colorVersion++;
    }

    public float colorRed() {
        return this.table != null ? this.table.colorRed() : this.colorRed;
    }

    public float colorGreen() {
        return this.table != null ? this.table.colorGreen() : this.colorGreen;
    }

    public float colorBlue() {
        return this.table != null ? this.table.colorBlue() : this.colorBlue;
    }

    public float colorAlpha() {
        return this.table != null ? this.table.colorAlpha() : this.colorAlpha;
    }

    public long boundTexture() {
        return this.boundTexture;
    }

    public void boundTexture(long texture) {
        this.boundTexture = texture;
    }

    public int activeTextureUnit() {
        return this.table != null ? this.table.activeTextureUnit() : this.textures.activeUnit();
    }

    public void activeTextureUnit(int unit) {
        if (org.soutalab.facet.vulkan.GuiTexTrace.ENABLED) {
            org.soutalab.facet.vulkan.GuiTexTrace.funnelUnit(unit);
        }
        if (this.table != null) {
            this.table.setActiveTextureUnit(unit);
        }
        this.textures.activeUnit(unit);
        if (unitSwitchLogs < UNIT_LOG_LIMIT) {
            unitSwitchLogs++;
            System.out.println("[Facet] FACET_UNIT_SWITCH unit=" + unit
                    + " (the mirror's active unit; a switch the game makes that is absent here is a hook the"
                    + " mirror does not see)");
        }
    }

    /**
     * {@return a key that changes exactly when a different pipeline is required}.
     * <p>
     * Blend factors, depth state, culling, alpha test, lighting and the shade model all bake into the pipeline
     * object, while matrices, colour and texture bindings do not (they are push constants and descriptors), so they
     * are deliberately left out of the key.
     * <p>
     * Stage 5 stage 7 (S5-5): the encoding is {@link PipelineStateKey}'s packed form, not the
     * {@code *31} mix this method used to run. The mix discriminated the same fields and
     * decoded none of them; the packing discriminates them exactly in its low 48 bits and
     * folds the format hash above, under the same erasure rules (a disabled blend or test
     * contributes nothing). BH-07, BH-10: the equations and the colour write mask bake into
     * the same attachment and must therefore close a pipeline the way the factors do.
     */
    public long pipelineKey(int vertexFormatHash) {
        return PipelineStateKey.of(this, vertexFormatHash).value();
    }

    /** {@return a one-line description of the state that affects pipeline selection}, for diagnostics */
    public String describe() {
        // Through the accessors, not the fields, so the line describes the store the
        // draws actually read in every mode.
        return "blend=" + blendEnabled() + "(" + blendSrcRgb() + "," + blendDstRgb() + ","
                + blendSrcAlpha() + "," + blendDstAlpha() + ") eq=" + blendEquationRgb() + "/"
                + blendEquationAlpha() + " writeMask=0x" + Integer.toHexString(colorMask())
                + " depthTest=" + depthTestEnabled()
                + " depthFunc=" + depthFunc() + " depthMask=" + depthMask() + " cull=" + this.raster.cullEnabled()
                + "(" + this.raster.cullFace() + ") alphaTest=" + alphaTestEnabled() + "(" + alphaFunc() + ","
                + alphaRef() + ") lighting=" + lightingEnabled() + " shade=" + shadeModel();
    }

    private ArrayDeque<float[]> stack(int mode) {
        switch (mode) {
            case MATRIX_MODE_PROJECTION:
                return this.projectionStack;
            case MATRIX_MODE_TEXTURE:
                return this.textures.activeUnit() == 1 ? this.textureStack1 : this.textureStack0;
            case MATRIX_MODE_MODELVIEW:
            default:
                return this.modelViewStack;
        }
    }

    /** Recycled matrix slots for {@link #pushMatrix()}, bounded so a deep stack cannot pin memory. */
    private static final int MATRIX_POOL_LIMIT = 64;
    private final float[][] matrixScratchPool = new float[MATRIX_POOL_LIMIT][];
    private int matrixScratchPoolSize;

    private float[] top(int mode) {
        return stack(mode).peek();
    }

    /**
     * The identity, column-major, never written to.
     * <p>
     * {@code identity()} used to build a fresh sixteen-float array on every call, and it is called by
     * {@code glLoadIdentity} and by every translate, scale and rotate - the calls a tile entity renderer makes per
     * part. On the warm profile the method itself was 3.4% of the frame's samples, all of it allocation. Anything that
     * needs to modify a matrix copies from here into its own array.
     */
    private static final float[] IDENTITY = {
        1.0f, 0.0f, 0.0f, 0.0f,
        0.0f, 1.0f, 0.0f, 0.0f,
        0.0f, 0.0f, 1.0f, 0.0f,
        0.0f, 0.0f, 0.0f, 1.0f,
    };

    /**
     * Scratch for building one transform. Only ever filled, mutated and handed straight to
     * {@link #multiplyMatrix}, which reads it - nothing retains it, which is why it can be reused across calls.
     */

    /** {@return a fresh identity matrix}, for the stack entries, which are written to and so cannot share one. */
    private static float[] newIdentity() {
        float[] matrix = new float[MATRIX_FLOATS];
        System.arraycopy(IDENTITY, 0, matrix, 0, MATRIX_FLOATS);
        return matrix;
    }

    private static float[] copy(float[] source) {
        float[] copy = new float[MATRIX_FLOATS];
        System.arraycopy(source, 0, copy, 0, MATRIX_FLOATS);
        return copy;
    }

    /** Column-major {@code result = left * right}, the order Minecraft's matrix stack implies. */
    private static void multiply(float[] left, float[] right, float[] result) {
        float l0 = left[0], l1 = left[1], l2 = left[2], l3 = left[3];
        float l4 = left[4], l5 = left[5], l6 = left[6], l7 = left[7];
        float l8 = left[8], l9 = left[9], l10 = left[10], l11 = left[11];
        float l12 = left[12], l13 = left[13], l14 = left[14], l15 = left[15];
        for (int col = 0; col < 16; col += 4) {
            float r0 = right[col];
            float r1 = right[col + 1];
            float r2 = right[col + 2];
            float r3 = right[col + 3];
            result[col] = l0 * r0 + l4 * r1 + l8 * r2 + l12 * r3;
            result[col + 1] = l1 * r0 + l5 * r1 + l9 * r2 + l13 * r3;
            result[col + 2] = l2 * r0 + l6 * r1 + l10 * r2 + l14 * r3;
            result[col + 3] = l3 * r0 + l7 * r1 + l11 * r2 + l15 * r3;
        }
    }
}
