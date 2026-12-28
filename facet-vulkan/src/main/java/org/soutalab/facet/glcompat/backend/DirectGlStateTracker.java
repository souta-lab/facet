package org.soutalab.facet.glcompat.backend;

import static org.soutalab.facet.glcompat.backend.DirectGlRefusalCensus.Reason.*;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.soutalab.facet.core.glcompat.ComputeProgramHandle;
import org.soutalab.facet.core.glcompat.DirectGlDrawState;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.BlitRegion;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.ClearSpec;
import org.soutalab.facet.core.glcompat.DrawCommand;
import org.soutalab.facet.core.glcompat.IndexSpan;
import org.soutalab.facet.core.glcompat.PrimitiveTopology;
import org.soutalab.facet.core.glcompat.VertexBindingSpan;
import org.soutalab.facet.core.state.LightStateRegister;
import org.soutalab.facet.core.state.RenderStateKey;
import org.soutalab.facet.glcompat.GLSMMatrices;
import org.soutalab.facet.glcompat.GLStateManager;
import org.soutalab.facet.glcompat.stacks.AlphaStateStack;
import org.soutalab.facet.glcompat.stacks.BooleanStateStack;
import org.soutalab.facet.glcompat.stacks.FogStateStack;
import org.soutalab.facet.glcompat.stacks.TextureBindingStack;
import org.soutalab.facet.glcompat.states.FogState;
import org.soutalab.facet.glcompat.states.PixelStoreState;
import org.soutalab.facet.glcompat.states.TexEnvState;
import org.soutalab.facet.glcompat.states.TextureUnitArray;
import org.soutalab.facet.vulkan.FramebufferBindings;
import org.soutalab.facet.vulkan.FramebufferViewportState;
import org.soutalab.facet.vulkan.GlsmImmediateState;
import org.soutalab.facet.vulkan.ImmediateFogState;
import org.soutalab.facet.vulkan.NativeRasterState;
import org.soutalab.facet.vulkan.NativeTextureEnvironment;
import org.soutalab.facet.vulkan.lane2.Lane2ImmediateState;
import org.soutalab.facet.vulkan.lane2.Lane2StateMirror;
import static org.soutalab.facet.glcompat.backend.DirectGlRuntime.*;

/**
 * The fixed-function state domain of the direct-GL converter: the register-sync contract
 * exchange, the fixed-function setters, the generic state queries and the sync objects.
 * Extracted from DirectGlRuntime (split stage 4); the draw assembly and the framebuffer
 * domain read the tracked values through the shell's reference to this tracker.
 */
public final class DirectGlStateTracker {

    private final DirectGlRuntime shell;
    private static long lightingSyncCount;

    public static long lightingSyncCount() {
        return lightingSyncCount;
    }

    // Excursion-exit matrix scratch for syncToRegister: every consumer of these
    // arrays copies out of them (the register's MemorySegment copy, the mirror's
    // and the immediate state's arraycopy), so one pair per tracker replaces a
    // fresh pair per excursion exit.
    private final float[] excursionModelView = new float[16];
    private final float[] excursionProjection = new float[16];

    // Excursion seed / write-back matrix scratch (#1822 next79): syncFromRegister
    // hands matrices to GLSMMatrices, whose setters copy into the context's own
    // matrices before returning, and syncToRegister's texture write-back hands a
    // float[16] to Lane2ImmediateState.setTextureMatrix, which arraycopies it
    // into the unit stack (directly or through RenderStateTable). No consumer
    // retains either scratch, so one pair per tracker replaces the per-entry
    // Matrix4f / float[16] temporaries both sync directions used to allocate.
    private final float[] syncMatrixScratch = new float[16];
    private final Matrix4f syncMatrix4Scratch = new Matrix4f();

    /**
     * Refills the shared seed {@link Matrix4f} from sixteen values, the shape
     * every {@code GLSMMatrices} seed in {@code syncFromRegister} takes: the
     * caller hands the result straight to a setter that copies out of it before
     * the next refill. Package-visible so the contract test can execute the
     * production refill instead of re-implementing it.
     */
    static Matrix4f facet$refillSeedMatrix(Matrix4f scratch, float[] values) {
        return scratch.set(values);
    }

    // Primitive enable sets: stateKey() and pushExtendedState() probe enabledCaps
    // on every direct-GL draw, and the GL capability constants sit outside the
    // Integer cache, so the boxed HashSet these replaced allocated a key object
    // per probe (boxedmap2 census, 2026-12-15; the bound-FBO seat went primitive
    // the same way in PR #1777).
    final IntOpenHashSet enabledCaps = new IntOpenHashSet();
    final Int2ObjectOpenHashMap<IntOpenHashSet> enabledCapsIndexed = new Int2ObjectOpenHashMap<>();
    // Indexed-enable exceptions/default (q-1164): enabledCaps is the index-0 seat,
    // indexedCapDefault is the broadcast a scalar enable/disable leaves for other
    // indices, and the two maps hold per-index exceptions recorded after it.
    final Int2ObjectOpenHashMap<IntOpenHashSet> disabledCapsIndexed = new Int2ObjectOpenHashMap<>();
    final IntOpenHashSet indexedCapDefault = new IntOpenHashSet();
    int blendSrcRgb = 1, blendDstRgb = 0, blendSrcAlpha = 1, blendDstAlpha = 0; // GL_ONE, GL_ZERO
    int blendEquationRgb = 0x8006, blendEquationAlpha = 0x8006; // GL_FUNC_ADD
    final float[] blendColor = {0f, 0f, 0f, 0f};
    int depthFunc = 0x0201; // GL_LESS
    boolean depthMask = true;
    final boolean[] colorMask = {true, true, true, true};
    int cullFaceMode = 0x0405; // GL_BACK
    int frontFaceMode = 0x0901; // GL_CCW
    int polygonMode = 0x1B02; // GL_FILL
    // The back face's polygon mode, tracked apart from the front's: glPolygonMode takes a
    // face argument the single field used to drop. Vulkan pipelines carry one mode, so the
    // state key keeps the front's (front faces stay exactly as the guest set them) and the
    // back's value is retained here rather than silently discarded.
    int polygonModeBack = 0x1B02; // GL_FILL
    float polygonOffsetFactor, polygonOffsetUnits;
    int stencilFunc = 0x0207, stencilRef, stencilFuncMask = 0xFFFFFFFF; // GL_ALWAYS
    int stencilWriteMask = 0xFFFFFFFF;
    int stencilFail = 0x1E00, stencilDepthFail = 0x1E00, stencilPass = 0x1E00; // GL_KEEP
    // The back face's stencil state, tracked apart from the front's: the *Separate setters
    // take a face argument that used to be dropped, so a guest's back-face stencil program
    // silently rewrote the front's. The common (non-Separate) setters set both faces, as GL
    // specifies; GL_FRONT_AND_BACK Separate calls do the same.
    int stencilBackFunc = 0x0207, stencilBackRef, stencilBackFuncMask = 0xFFFFFFFF; // GL_ALWAYS
    int stencilBackWriteMask = 0xFFFFFFFF;
    int stencilBackFail = 0x1E00, stencilBackDepthFail = 0x1E00, stencilBackPass = 0x1E00; // GL_KEEP
    // Per-draw-buffer blend factors for buffers beyond 0. pushExtendedState folds these
    // (with the indexed GL_BLEND exceptions) into the sink's per-attachment blend form,
    // so a mod blending its MRT attachments differently reaches the pipeline instead of
    // being silently dropped the way blendFuncSeparatei used to drop every buf != 0.
    final Int2ObjectOpenHashMap<int[]> blendFuncPerBuffer = new Int2ObjectOpenHashMap<>();
    // Same record for the per-buffer blend equations (glBlendEquationi family).
    final Int2ObjectOpenHashMap<int[]> blendEquationPerBuffer = new Int2ObjectOpenHashMap<>();
    // Shared refill scratches for the per-attachment blend resolution: the only
    // production reader (perAttachmentBlend) consumes the values synchronously by
    // index and never retains the array, so the copying getters' per-draw
    // allocations (one int[4] plus one int[2] per slot, clones included) are
    // replaced by refills of these two arrays on that path alone.
    private final int[] blendFuncScratch = new int[4];
    private final int[] blendEquationScratch = new int[2];
    // Same record for the per-buffer colour masks (glColorMaski, q-1224): the RGBA
    // write bits per draw buffer beyond 0, folded into the sink form's colorWriteMask.
    // The absent answer is -1, set as the map's default return value below:
    // every recorded mask is the 4 RGBA write bits (0..15), so -1 can only
    // mean "nothing recorded", and a recorded 0 stays a real record.
    final Int2IntOpenHashMap colorMaskPerBuffer = new Int2IntOpenHashMap();
    // The draw-buffer slots the per-attachment form resolves (the renderer's attachment
    // ceiling). An indexed buffer-0 write pins the unrecorded slots in this range.
    static final int DRAW_BUFFER_SLOTS = 8;
    final int[] viewport = {0, 0, 0, 0};
    final int[] scissor = {0, 0, 0, 0};
    final double[] depthRange = {0.0, 1.0};
    final float[] clearColor = {0f, 0f, 0f, 0f};
    double clearDepth = 1.0;
    int clearStencil;
    float lineWidth = 1.0f;
    // Whether the tracked scissor rectangle was ever explicitly set - by the
    // household seed in syncFromRegister or by a GLSM-face call during the
    // excursion. syncToRegister writes the scissor back only when this holds,
    // because the tracker's all-zero initial rectangle cannot be told apart from
    // a guest-set one (seam census C-7).
    private boolean scissorSet;
    float pointSize = 1.0f;
    // glSampleCoverage's pair, mirrored from the GLSM seat (which clamps the
    // value into [0,1] and refuses NaN before calling the executor): the
    // bypass-cache query route answers GL_SAMPLE_COVERAGE_VALUE /
    // GL_SAMPLE_COVERAGE_INVERT from here, so without this record it answered
    // the blanket 0/false. GL initial values are 1.0 and false.
    float sampleCoverageValue = 1.0f;
    boolean sampleCoverageInvert;
    // glLineStipple's pair, mirrored from the GLSM seat (which refuses a
    // factor outside [1,256] before calling the executor): the bypass-cache
    // query route answers GL_LINE_STIPPLE_REPEAT / GL_LINE_STIPPLE_PATTERN
    // from here, so without this record it answered the blanket 0. GL
    // initial values are factor 1 and pattern 0xFFFF.
    int lineStippleFactor = 1;
    int lineStipplePattern = 0xFFFF;
    int logicOp = 0x1503; // GL_COPY
    // Default return value Integer.MIN_VALUE (set in the constructor): the
    // sentinel pixelStoreAnswer tells absence by. No valid family value is
    // negative (alignments 1/2/4/8, lengths and skips non-negative, booleans
    // normalized to 0/1, illegal values refused in pixelStorei), so the
    // sentinel can only mean "nothing recorded"; the containsKey check on
    // that one answer keeps it exact even if a future writer records it.
    final Int2IntOpenHashMap pixelStore = new Int2IntOpenHashMap();
    private DirectGlVulkanSink.ExtendedFixedState lastPushedExtendedState;

    DirectGlStateTracker(DirectGlRuntime shell) {
        this.shell = shell;
        // fastutil 7.1 has no primitive getOrDefault override, so the merged
        // seat's getOrDefault(buf, -1) was Map's boxed default method
        // (containsKey + get, both boxed) - slower than the containsKey + get
        // it replaced (all-seats audit, seat 61: 0.554x). The default return
        // value carries the same -1 absent answer in one primitive get.
        // clear() keeps the default, and no other reader asks this map for a
        // default-valued get, so nothing else moves.
        this.colorMaskPerBuffer.defaultReturnValue(-1);
        // Same shape for pixelStoreAnswer: fastutil 7.1 has no primitive
        // getOrDefault override, so that seat's getOrDefault was Map's boxed
        // default method and measured slower than the containsKey + get it
        // replaced (all-seats audit, seat 69: 0.523x). The sentinel default
        // makes the recorded-hit path one primitive get. The upload readers
        // of this ledger (unpackRows / unpackVolume) ask getOrDefault, whose
        // boxed containsKey + get never reads the default return value, so
        // their answers do not move.
        this.pixelStore.defaultReturnValue(Integer.MIN_VALUE);
    }

    // -- register sync (the interface-3 contract exchange) ----------------------

    /** Register -> converter: the excursion starts from Lane 2's truth. */
    public void syncFromRegister(LightStateRegister register) {
        // The excursion starts from Lane 2's scalar truth: indexed enable exceptions
        // and per-buffer blend/mask records belong to the previous excursion alone, so
        // no stale per-buffer entry can leak into this one. The scalar enables seeded
        // below are then broadcast to every indexed slot at the end of the seed.
        this.enabledCapsIndexed.clear();
        this.disabledCapsIndexed.clear();
        this.indexedCapDefault.clear();
        this.blendFuncPerBuffer.clear();
        this.blendEquationPerBuffer.clear();
        this.colorMaskPerBuffer.clear();
        // The guest's program selection enters with the register's value; only the
        // guest's own glUseProgram moves it during the excursion (see guestProgram).
        this.shell.programStore.guestProgram = register.activeProgramId();
        RenderStateKey key = register.key();
        setCap(GL_BLEND, key.blendEnabled());
        setCap(GL_DEPTH_TEST, key.depthTestEnabled());
        this.depthMask = key.depthWriteEnabled();
        setCap(GL_STENCIL_TEST, key.stencilTestEnabled());
        setCap(GL_SCISSOR_TEST, key.scissorTestEnabled());
        setCap(GL_COLOR_LOGIC_OP, key.logicOpEnabled());
        setCap(GL_CULL_FACE, key.cullMode() != RenderStateKey.CULL_OFF);
        this.cullFaceMode = switch (key.cullMode()) {
            case RenderStateKey.CULL_FRONT -> 0x0404;
            case RenderStateKey.CULL_FRONT_AND_BACK -> 0x0408;
            default -> 0x0405;
        };
        this.polygonMode = switch (key.polygonMode()) {
            case RenderStateKey.POLYGON_LINE -> 0x1B01;
            case RenderStateKey.POLYGON_POINT -> 0x1B00;
            default -> 0x1B02;
        };
        // The key carries one polygon mode for both faces; the back's copy starts there.
        this.polygonModeBack = this.polygonMode;
        int mask = key.colorWriteMask();
        for (int i = 0; i < 4; i++) {
            this.colorMask[i] = (mask & (1 << i)) != 0;
        }
        // The unit the seed files the binding under is the game's own active unit, read
        // from the dual-route ledger (NativeTextureBindings), not from the key: the
        // key's unit is written only by the GlStateManager-route mirror, so a game that
        // switches units through the raw route (OpenGlHelper.setActiveTexture - the
        // light-map bracket every frame) leaves the key's unit stale, and the seed
        // filed the register's bound name on the stale unit while the excursion's
        // draws resolved the sampler under the game's unit - a recorded display
        // list's VAO draw then sampled whatever the store's stale slot held (the
        // white texture) instead of the texture the game had bound (q-0957: Flan's
        // Colt replayed as a white silhouette). The native ledger is written by both
        // routes - the manager route reaches it through the GL body the mixin
        // mirrors, the raw route through the stub directly - so it is the one
        // ledger whose unit is the game's unit at this moment.
        // (The native ledger counts 32 units; the register key's space is 0..15, so
        // an out-of-key-range unit falls back to the key's unit rather than seeding
        // a unit the excursion's own key cannot publish back.)
        int gameUnit =
                org.soutalab.facet.vulkan.NativeTextureBindings.current().activeUnit();
        this.shell.resourceStore.activeTextureUnit =
                gameUnit <= 15 ? gameUnit : key.activeTextureUnit();
        // The all-unit seed (q-0990, WHITEN0980B-SEAT §5): the filing below
        // this block covers one slot only - the active unit's - but a draw's
        // diffuse sampler reads a fixed unit (unit 0 for the FFP generated
        // programs), not the active one. When the excursion is entered with
        // a non-zero unit active (a lightmap bracket leaves one behind), the
        // single-slot seed never filed unit 0, and the sampler resolved
        // whatever an earlier excursion had left in that slot of the
        // persistent store - a white leftover reads as a flat white shape
        // (q-0633/q-0970: the Colt). The correct names were already in the
        // dual-route ledger's per-unit slots at that moment (unit 0 held the
        // Colt's texture 116 in the q-0633 reading); they simply never
        // reached the store. Seed every unit the register key can publish
        // (0..15) from that ledger, exactly: a unit whose ledger name is 0
        // has its slot removed, extending the C-3 exact-seed discipline from
        // the active slot to all units, so no unit keeps a leftover either.
        org.soutalab.facet.vulkan.NativeTextureBindings bindings =
                org.soutalab.facet.vulkan.NativeTextureBindings.current();
        for (int unit = 0; unit < 16; unit++) {
            int name = bindings.texture2d(unit);
            long unitKey = DirectGlStateTracker.textureKey(unit, GL_TEXTURE_2D);
            if (name != 0) {
                this.shell.resourceStore.boundTextures.put(unitKey, name);
            } else {
                this.shell.resourceStore.boundTextures.remove(unitKey);
            }
        }
        int bound = register.boundTextureId();
        long boundKey = DirectGlStateTracker.textureKey(this.shell.resourceStore.activeTextureUnit, GL_TEXTURE_2D);
        if (bound != 0) {
            this.shell.resourceStore.boundTextures.put(boundKey, bound);
        } else {
            // The seed is exact, not additive: Lane 2's truth here is "nothing bound", so a
            // leftover from an earlier excursion must not survive in the map - syncToRegister
            // publishes this slot back at the end of the excursion, and the leftover would
            // resurrect a binding Lane 2 already dropped (seam census C-3).
            this.shell.resourceStore.boundTextures.remove(boundKey);
        }
        // The variant-gate half of the texture seed (q-0980): the filing above
        // feeds the sampler-resolution store, but the FFP variant gate reads a
        // different store - the GLSM texture-unit state, whose per-unit
        // (enabled, binding) pairs FragmentKey.packFromState turns into the
        // generated program's sampler set. That store's only writers are the
        // GLSM-face raw calls and recorded-command replay; nothing seeded it
        // at the excursion entrance. A game whose binds and GL_TEXTURE_2D
        // enables travel the manager route alone (the Flan's gun: texture 116
        // bound and 2D enabled on unit 0) therefore reached the excursion
        // with the GLSM units holding whatever an unrelated raw history left
        // there - unit 0 not (enabled, bound), the generated program built
        // without a sampler, and the replayed list drawn textureless white
        // even though the filing above held the right name (q-0970: the
        // q-0957 seed repaired the resolution store and the presentation did
        // not move, because sampler resolution only runs for a sampler the
        // variant has). Seed the gate's store in the GLSM's own write idiom
        // (the binding stack's COW beforeModify, the boolean stack's
        // setEnabled - ffpStateOnly, so the seed moves no executor traffic),
        // for the units the fragment key can publish (FragmentKey.MAX_UNITS).
        // The two halves read different ledgers, because different writers
        // keep them: the bound names sit in the dual-route ledger, whose
        // per-unit slots the entry adoption has just republished from the
        // table (both routes' binds land in both stores), while the enables
        // are the household's own per-unit flags - the read Lane 2's draws
        // themselves use. The dual-route ledger cannot answer for the
        // enable: the entry adoption republishes its active unit's slot
        // from unit 0's flag, so on any other active unit it would seed the
        // base sampler's enable onto the lightmap's gate.
        org.soutalab.facet.vulkan.NativeTextureBindings ledger =
                org.soutalab.facet.vulkan.NativeTextureBindings.current();
        Lane2ImmediateState household = Lane2StateMirror.current().immediate();
        TextureUnitArray glsmTextures = GLStateManager.getTextures();
        for (int unit = 0; unit < 4; unit++) {
            TextureBindingStack unitBinding = glsmTextures.getTextureUnitBindings(unit);
            int name = ledger.texture2d(unit);
            if (unitBinding.getBinding() != name || unitBinding.getTarget() != GL_TEXTURE_2D) {
                unitBinding.beforeModify();
                unitBinding.setBinding(name, GL_TEXTURE_2D);
            }
            // Item 29(b): unit 1's enable is the EntityRenderer lightmap bracket's, not the
            // household per-unit flag's - at the hand excursion's entry the household flag
            // reads disabled (the bracket's enableTexture2D lands through routes the table
            // does not keep for unit 1), so the FFP variant was built without a lightmap
            // sampler and the gun shaded full-bright at night. The bracket flag is the
            // state real GL modulates by.
            glsmTextures.getTextureUnitStates(unit).setEnabled(unit == 1
                    ? Lane2StateMirror.current().lightmapUnitEnabled()
                    : household.texture2dEnabled(unit));
        }
        // The tex-env half of the excursion entrance (#3655's reverse direction): the game's
        // combine, scale and env-colour state lives in NativeTextureEnvironment, while the FFP
        // fragment key and uniforms read the GLSM per-unit TexEnvState. Seed all units, not
        // just the active one: RenderLivingBase.setBrightness writes its hurt tint to unit 1
        // and then restores unit 0 before the excursion opens.
        syncTexEnvFromNative();
        Lane2StateMirror mirror = Lane2StateMirror.current();
        if (register == mirror.register()) {
            // Seed from the mirror household's immediate state, not from the
            // register's own matrix stack: that stack is only the GlStateManager
            // half of Lane 2's matrix truth. The mixin dual-writes it, but the
            // raw GL routes (a mod's own GL11 matrix calls) and gluPerspective
            // write only the funnel's immediate state - the store Lane 2's own
            // draws upload - so a seed read from the register arrives with the
            // raw caller's transforms missing and, for the projection, with
            // identity where the game set its perspective (the glprobe seat-C
            // legs measured both tracked stacks identity on all 64 dump lines).
            Lane2ImmediateState immediate = mirror.immediate();
            GLSMMatrices.setModelViewMatrix(facet$refillSeedMatrix(this.syncMatrix4Scratch,
                    immediate.matrix(Lane2ImmediateState.MATRIX_MODE_MODELVIEW)));
            GLSMMatrices.setProjectionMatrix(facet$refillSeedMatrix(this.syncMatrix4Scratch,
                    immediate.matrix(Lane2ImmediateState.MATRIX_MODE_PROJECTION)));
            // The texture matrices cross the same bridge (item 29(b)): vanilla
            // enableLightmap writes unit 1's matrix through raw GL11 every frame
            // (scale 1/256, translate 8), and that write lands only in the
            // household's per-unit stacks - the GLSM units' matrices are written
            // by GLSM-face calls alone. Without this seed an FFP draw inside the
            // excursion shaded under an identity lightmap matrix: the hand pin's
            // pair (0,240) read as a raw UV outside the 16x16 lightmap, clamped
            // to a constant texel, and Flan's gun stayed day-bright at night
            // (FACET_FFP_LIGHTMAP read mat=1.0,1.0,0.0,0.0 on every line). The
            // household tracks units 0 and 1 (other units clamp to 0 there);
            // units 2/3 stay guest-owned. Value-guarded: an unchanged matrix
            // must not bump the texture-matrix generation or trip the
            // uncaptured-state flush on every excursion entry.
            for (int unit = 0; unit < 2; unit++) {
                float[] householdMatrix = immediate.peekTextureMatrix(unit);
                if (!textureMatrixEquals(unit, householdMatrix)) {
                    GLSMMatrices.setTextureMatrix(unit,
                            facet$refillSeedMatrix(this.syncMatrix4Scratch, householdMatrix));
                }
            }
            // The extended fixed state the key cannot carry (seam census C-7). The
            // raw-GL routes write these five groups to the household holders and
            // never to this tracker - blend factors and equations and the scissor
            // rectangle to NativeRasterState, the depth function to the funnel's
            // immediate state, the viewport to FramebufferViewportState, the line
            // width to GlsmImmediateState - so a converter draw after a mod
            // assembled its state through raw GL11 read whatever the GLSM face last
            // left in this tracker, usually the defaults. Seed from the household,
            // the same bridge the matrices above cross: the household stays the
            // single ledger for Lane 2's truth and this tracker is the excursion's
            // working copy, not a second ledger. The two rectangles seed only when
            // the game actually set them (the viewport's seen flag, the scissor's
            // called flag): their holders' initial rectangles are window-size
            // placeholders, and seeding one would replace the draw's whole-target
            // fallback with a rectangle nobody chose.
            NativeRasterState raster = NativeRasterState.current();
            this.blendSrcRgb = raster.blendSrcRgb();
            this.blendDstRgb = raster.blendDstRgb();
            this.blendSrcAlpha = raster.blendSrcAlpha();
            this.blendDstAlpha = raster.blendDstAlpha();
            this.blendEquationRgb = raster.blendEquationRgb();
            this.blendEquationAlpha = raster.blendEquationAlpha();
            this.depthFunc = immediate.depthFunc();
            FramebufferViewportState viewportState = FramebufferViewportState.current();
            if (viewportState.seen()) {
                this.viewport[0] = viewportState.x();
                this.viewport[1] = viewportState.y();
                this.viewport[2] = viewportState.width();
                this.viewport[3] = viewportState.height();
            }
            setCap(GL_SCISSOR_TEST, raster.scissorTest());
            // The refill scratch, not the copying getter: the four values are
            // arraycopied into this tracker's own scissor field on the next
            // lines and the scratch is neither retained nor re-read (#1822).
            int[] scissorBox = raster.scissorBoxScratch();
            this.scissorSet = scissorBox != null;
            if (this.scissorSet) {
                System.arraycopy(scissorBox, 0, this.scissor, 0, 4);
            }
            setCap(GL_POLYGON_OFFSET_FILL, raster.polygonOffsetFillEnabled());
            // #1822: the line/point enables seed beside fill; the sink picks one by polygon mode.
            setCap(GL_POLYGON_OFFSET_LINE, raster.polygonOffsetLineEnabled());
            setCap(GL_POLYGON_OFFSET_POINT, raster.polygonOffsetPointEnabled());
            this.polygonOffsetFactor = raster.polygonOffsetFactor();
            this.polygonOffsetUnits = raster.polygonOffsetUnits();
            this.lineWidth = GlsmImmediateState.current().lineWidth();
            // Two more groups the key cannot carry, seeded from the same household
            // ledger: the front-face winding and the polygon offset live in
            // NativeRasterState, and without a seed a converter draw after a raw-GL
            // excursion read this tracker's construction defaults (CCW, offset 0/0)
            // whatever the game had set (state census C-2/C-3). Both seed
            // unconditionally: unlike the two rectangles, their defaults are GL's own
            // defaults, so a never-set household value seeds exactly what GL promises.
            this.frontFaceMode = raster.frontFace();
            this.polygonOffsetFactor = raster.polygonOffsetFactor();
            this.polygonOffsetUnits = raster.polygonOffsetUnits();
            // The depth range (#1822). Every scalar route writes this tracker and the ledger
            // together through DirectGlExecutor.depthRange, so the two differ only where the
            // ledger clamped a guest value to [0,1] - and seeding then would change the raw
            // range Lane 3 has always issued. Seed only when the ledger disagrees with this
            // tracker's clamped form: a real divergence, where the ledger is Lane 2's truth.
            if (NativeRasterState.clampDepthRangeEnd(this.depthRange[0], 0.0f) != raster.depthRangeNear()
                    || NativeRasterState.clampDepthRangeEnd(this.depthRange[1], 1.0f) != raster.depthRangeFar()) {
                this.depthRange[0] = raster.depthRangeNear();
                this.depthRange[1] = raster.depthRangeFar();
            }
            // #1541 / #1130: Seed GLSM fixed-function lighting from Lane 2's immediate state.
            // In SINGLE_TABLE mode, GlStateManagerMixin writes enableLighting/enableLight/glLight/
            // glLightModel/enableColorMaterial only to RenderStateTable and cancels the GL call,
            // so GLSM never sees RenderHelper.enableStandardItemLighting() or RenderExhaust's
            // disableLighting(). Without this seed, Lane 3 FFP guns shade dark/flicker black and
            // aircraft glow parts stay lit instead of unlit.
            syncLightingFromImmediate(immediate);
            syncFog(ImmediateFogState.current());
            syncAlphaTest(immediate);
            GLStateManager.seedCurrentColor(
                    immediate.colorRed(), immediate.colorGreen(),
                    immediate.colorBlue(), immediate.colorAlpha());
        } else {
            float[] matrix = this.syncMatrixScratch;
            register.currentMatrix(matrix);
            GLSMMatrices.setModelViewMatrix(facet$refillSeedMatrix(this.syncMatrix4Scratch, matrix));
        }
        // Lane 2 carries only scalar capability state, and a scalar enable covers
        // every indexed slot. Rebuild the broadcast from the final seeded scalars so
        // any index without an excursion exception answers the seeded scalar state.
        this.indexedCapDefault.addAll(this.enabledCaps);
    }

    /**
     * Seeds GLSM fixed-function lighting state from Lane 2's {@link Lane2ImmediateState} at
     * excursion entry (#1541 / #1130), value-guarded so unchanged lighting causes zero stack churn.
     */
    private static void syncLightingFromImmediate(Lane2ImmediateState immediate) {
        boolean changed = false;
        boolean lightingEnabled = immediate.lightingEnabled();
        if (GLStateManager.getLightingState().isEnabled() != lightingEnabled) {
            GLStateManager.getLightingState().setEnabled(lightingEnabled);
            changed = true;
        }
        if (lightingEnabled && !GLStateManager.getColorMaterial().isEnabled()) {
            GLStateManager.getColorMaterial().setEnabled(true);
            changed = true;
        }
        org.soutalab.facet.glcompat.stacks.BooleanStateStack[] lightStates = GLStateManager.getLightStates();
        org.soutalab.facet.glcompat.stacks.LightStateStack[] lightData = GLStateManager.getLightDataStates();
        float[] dirs = immediate.lightDirections();
        float[] diffuse = immediate.lightDiffuse();
        for (int i = 0; i < 2 && i < lightStates.length && i < lightData.length; i++) {
            boolean wantLight = immediate.lightEnabled(i);
            if (lightStates[i].isEnabled() != wantLight) {
                lightStates[i].setEnabled(wantLight);
                changed = true;
            }
            int base = i * 3;
            org.soutalab.facet.glcompat.stacks.LightStateStack ls = lightData[i];
            float dx = dirs[base], dy = dirs[base + 1], dz = dirs[base + 2];
            float dr = diffuse[base], dg = diffuse[base + 1], db = diffuse[base + 2];
            if (ls.position.x != dx || ls.position.y != dy || ls.position.z != dz || ls.position.w != 0.0f
                    || ls.diffuse.x != dr || ls.diffuse.y != dg || ls.diffuse.z != db || ls.diffuse.w != 1.0f
                    || ls.ambient.x != 0.0f || ls.ambient.y != 0.0f || ls.ambient.z != 0.0f || ls.ambient.w != 1.0f) {
                ls.beforeModify();
                ls.position.set(dx, dy, dz, 0.0f);
                ls.diffuse.set(dr, dg, db, 1.0f);
                ls.ambient.set(0.0f, 0.0f, 0.0f, 1.0f);
                changed = true;
            }
        }
        float[] ambient = immediate.lightAmbient();
        org.soutalab.facet.glcompat.stacks.LightModelStateStack lms = GLStateManager.getLightModel();
        if (lms.ambient.x != ambient[0] || lms.ambient.y != ambient[1]
                || lms.ambient.z != ambient[2] || lms.ambient.w != 1.0f) {
            lms.beforeModify();
            lms.ambient.set(ambient[0], ambient[1], ambient[2], 1.0f);
            changed = true;
        }
        if (changed) {
            GLStateManager.bumpLightingGeneration();
        }
        lightingSyncCount++;
    }

    /**
     * Seeds the GLSM fog from the game's. Every {@code GlStateManager} and {@code glFog} call lands in the game's
     * fog owner only, so a generated program never had fog: Advanced Rocketry's sky dome, a display list drawn
     * with fog on, ended in a hard edge at the horizon. Value-guarded like the lighting seed.
     */
    private static void syncFog(ImmediateFogState game) {
        GLStateManager.getFogMode().setEnabled(game.enabled());
        if (!game.enabled()) {
            return;
        }
        float[] color = game.getFogColor();
        int distance = game.planarDistance() ? FogState.DISTANCE_EYE_PLANE_ABS : FogState.DISTANCE_EYE_RADIAL;
        FogStateStack fog = GLStateManager.getFogState();
        if (fog.getFogMode() == game.glMode() && fog.getFogDistanceMode() == distance
                && fog.getDensity() == game.getFogDensity() && fog.getStart() == game.getFogStart()
                && fog.getEnd() == game.getFogEnd() && fog.getFogAlpha() == game.colorAlpha()
                && fog.getFogColor().equals(color[0], color[1], color[2])) {
            return;
        }
        // Written directly: the glFog entrances would record the values into a display list being compiled.
        fog.beforeModify();
        fog.setFogMode(game.glMode());
        fog.setFogDistanceMode(distance);
        fog.setDensity(game.getFogDensity());
        fog.setStart(game.getFogStart());
        fog.setEnd(game.getFogEnd());
        fog.setFogAlpha(game.colorAlpha());
        fog.getFogColor().set(color[0], color[1], color[2]);
        fog.getFogColorBuffer().put(0, color[0]).put(1, color[1]).put(2, color[2]).put(3, game.colorAlpha());
        GLStateManager.ctx().fragmentGeneration++;
    }

    /**
     * Seeds the GLSM alpha test from Lane 2's table at excursion entry: the GlStateManager and
     * raw alpha routes write the table, while FragmentKey and CompatUniformManager read GLSM's
     * alphaState and alphaTest. Value-guarded like the lighting and fog seeds, without
     * recording display-list traffic or forwarding executor traffic.
     */
    private static void syncAlphaTest(Lane2ImmediateState game) {
        boolean changed = false;
        BooleanStateStack alphaTest = GLStateManager.getAlphaTest();
        final boolean enabled = game.alphaTestEnabled();
        if (alphaTest.isEnabled() != enabled) {
            alphaTest.setEnabled(enabled);
            changed = true;
        }
        final int function = game.alphaFunc();
        final float reference = game.alphaFuncReference();
        AlphaStateStack alphaState = GLStateManager.getAlphaState();
        if (alphaState.getFunction() != function || Float.compare(alphaState.getReference(), reference) != 0) {
            alphaState.beforeModify();
            alphaState.setFunction(function);
            alphaState.setReference(reference);
            changed = true;
        }
        if (changed) {
            GLStateManager.ctx().fragmentGeneration++;
        }
    }

    /**
     * Seeds the GLSM per-unit texture environment from {@link NativeTextureEnvironment}, the store every raw and
     * manager texEnv route writes. The GLSM stub mirrors its own writes into that store, but the reverse never
     * happened: the mixin and hint entries cancel the GL call after writing the native store, so generated FFP
     * programs and display-list excursions read whatever GLSM held from an earlier excursion instead of the game's
     * combine, scale and env-colour state. Value-guarded like the lighting and fog seeds: an unchanged environment
     * writes nothing and bumps no generation. Runs for every register, not only the mirror's, because the native
     * environment is a process-global owner independent of the register's identity.
     */
    private static void syncTexEnvFromNative() {
        NativeTextureEnvironment game = NativeTextureEnvironment.current();
        TextureUnitArray textures = GLStateManager.getTextures();
        boolean changed = false;
        final int units = Math.min(GLStateManager.MAX_TEXTURE_UNITS, NativeTextureEnvironment.UNITS);
        for (int unit = 0; unit < units; unit++) {
            TexEnvState state = textures.getTexEnvState(unit);
            // Native stores only the pnames a writer sent; its unset defaults are partial (most combine args and
            // scales read as 0). A zero answer therefore maps to the GL default TexEnvState.reset() starts from, so
            // a unit nobody wrote keeps its defaults and a fresh environment produces no changes.
            final int mode = texEnvEnumOrDefault(game.unitParameter(unit, NativeTextureEnvironment.MODE),
                    GL11.GL_MODULATE);
            final int combineRgb = texEnvEnumOrDefault(game.unitParameter(unit, NativeTextureEnvironment.RGB),
                    GL11.GL_MODULATE);
            final int combineAlpha = texEnvEnumOrDefault(game.unitParameter(unit, NativeTextureEnvironment.ALPHA),
                    GL11.GL_MODULATE);
            final int sourceRgb0 = texEnvEnumOrDefault(game.unitParameter(unit, GL13.GL_SOURCE0_RGB),
                    GL11.GL_TEXTURE);
            final int sourceRgb1 = texEnvEnumOrDefault(game.unitParameter(unit, GL13.GL_SOURCE1_RGB),
                    GL13.GL_PREVIOUS);
            final int sourceRgb2 = texEnvEnumOrDefault(game.unitParameter(unit, GL13.GL_SOURCE2_RGB),
                    GL13.GL_CONSTANT);
            final int sourceAlpha0 = texEnvEnumOrDefault(game.unitParameter(unit, GL13.GL_SOURCE0_ALPHA),
                    GL11.GL_TEXTURE);
            final int sourceAlpha1 = texEnvEnumOrDefault(game.unitParameter(unit, GL13.GL_SOURCE1_ALPHA),
                    GL13.GL_PREVIOUS);
            final int sourceAlpha2 = texEnvEnumOrDefault(game.unitParameter(unit, GL13.GL_SOURCE2_ALPHA),
                    GL13.GL_CONSTANT);
            final int operandRgb0 = texEnvEnumOrDefault(game.unitParameter(unit, GL13.GL_OPERAND0_RGB),
                    GL11.GL_SRC_COLOR);
            final int operandRgb1 = texEnvEnumOrDefault(game.unitParameter(unit, GL13.GL_OPERAND1_RGB),
                    GL11.GL_SRC_COLOR);
            final int operandRgb2 = texEnvEnumOrDefault(game.unitParameter(unit, GL13.GL_OPERAND2_RGB),
                    GL11.GL_SRC_ALPHA);
            final int operandAlpha0 = texEnvEnumOrDefault(game.unitParameter(unit, GL13.GL_OPERAND0_ALPHA),
                    GL11.GL_SRC_ALPHA);
            final int operandAlpha1 = texEnvEnumOrDefault(game.unitParameter(unit, GL13.GL_OPERAND1_ALPHA),
                    GL11.GL_SRC_ALPHA);
            final int operandAlpha2 = texEnvEnumOrDefault(game.unitParameter(unit, GL13.GL_OPERAND2_ALPHA),
                    GL11.GL_SRC_ALPHA);
            final float scaleRgb = texEnvScaleOrDefault(game.unitParameter(unit, GL13.GL_RGB_SCALE));
            final float scaleAlpha = texEnvScaleOrDefault(game.unitParameter(unit, GL11.GL_ALPHA_SCALE));
            final float colorR = game.unitColorComponent(unit, 0);
            final float colorG = game.unitColorComponent(unit, 1);
            final float colorB = game.unitColorComponent(unit, 2);
            final float colorA = game.unitColorComponent(unit, 3);
            if (state.mode == mode && state.combineRgb == combineRgb && state.combineAlpha == combineAlpha
                    && state.sourceRgb[0] == sourceRgb0 && state.sourceRgb[1] == sourceRgb1
                    && state.sourceRgb[2] == sourceRgb2 && state.sourceAlpha[0] == sourceAlpha0
                    && state.sourceAlpha[1] == sourceAlpha1 && state.sourceAlpha[2] == sourceAlpha2
                    && state.operandRgb[0] == operandRgb0 && state.operandRgb[1] == operandRgb1
                    && state.operandRgb[2] == operandRgb2 && state.operandAlpha[0] == operandAlpha0
                    && state.operandAlpha[1] == operandAlpha1 && state.operandAlpha[2] == operandAlpha2
                    && Float.compare(state.scaleRgb, scaleRgb) == 0
                    && Float.compare(state.scaleAlpha, scaleAlpha) == 0
                    && Float.compare(state.envColorR, colorR) == 0 && Float.compare(state.envColorG, colorG) == 0
                    && Float.compare(state.envColorB, colorB) == 0 && Float.compare(state.envColorA, colorA) == 0) {
                continue;
            }
            state.beforeModify();
            state.mode = mode;
            state.combineRgb = combineRgb;
            state.combineAlpha = combineAlpha;
            state.sourceRgb[0] = sourceRgb0;
            state.sourceRgb[1] = sourceRgb1;
            state.sourceRgb[2] = sourceRgb2;
            state.sourceAlpha[0] = sourceAlpha0;
            state.sourceAlpha[1] = sourceAlpha1;
            state.sourceAlpha[2] = sourceAlpha2;
            state.operandRgb[0] = operandRgb0;
            state.operandRgb[1] = operandRgb1;
            state.operandRgb[2] = operandRgb2;
            state.operandAlpha[0] = operandAlpha0;
            state.operandAlpha[1] = operandAlpha1;
            state.operandAlpha[2] = operandAlpha2;
            state.scaleRgb = scaleRgb;
            state.scaleAlpha = scaleAlpha;
            state.envColorR = colorR;
            state.envColorG = colorG;
            state.envColorB = colorB;
            state.envColorA = colorA;
            changed = true;
        }
        if (changed) {
            GLStateManager.ctx().fragmentGeneration++;
        }
    }

    /** Native's unset value for an enum pname is 0; valid GL tex-env enums and scales are never 0. */
    private static int texEnvEnumOrDefault(int value, int glDefault) {
        return value == 0 ? glDefault : value;
    }

    /** Native carries a scale as its rounded int (1, 2 or 4); unset reads 0 and means GL's default 1. */
    private static float texEnvScaleOrDefault(int value) {
        return value == 0 ? 1.0F : (float) value;
    }

    /** Converter -> register: Lane 2 re-reads the state the excursion leaves behind. */
    public void syncToRegister(LightStateRegister register) {
        Lane2StateMirror mirror = Lane2StateMirror.current();
        if (register == mirror.register()) {
            // The cull write-back (C-4 single-ledger ruling): the excursion's cull
            // outcome lands in the one ledger Lane 2's draws and the mirror's key both
            // read, so a guest that changed culling mid-excursion leaves Lane 2 in that
            // state instead of the pre-excursion one (the syncToRegister freeze: the
            // register said CULL_OFF while the household still believed CULL_BACK, and
            // the next enableCull published nothing). The ledger setters are
            // value-guarded, so an unchanged outcome fires neither the glyph flush nor
            // the version bump. This runs BEFORE the key publication below on purpose:
            // a ledger change notifies the mirror, whose publishKey rebuilds the key
            // from the mirror's own fields - the excursion key must be the last write.
            NativeRasterState.current().cullEnabled(this.enabledCaps.contains(GL_CULL_FACE));
            NativeRasterState.current().cullFace(this.cullFaceMode);
            // The extended-state write-back (seam census C-7), the cull write-back's
            // sibling: an excursion that moved the blend factors, the depth function
            // or the line width through the GLSM face leaves its outcome in the
            // household holders Lane 2's draws read, so the state the guest left is
            // the state Lane 2 continues with. The household setters are
            // value-guarded, so an unchanged outcome fires neither the flush hook
            // nor a version bump. The two rectangles carry the seed's caveat in
            // reverse: the scissor goes back only where it was explicitly set
            // (seeded or guest-set - an untouched all-zero tracker scissor must
            // not mark a rectangle as game-set in the ledger), and the viewport
            // only when it names a real area - the all-zero rectangle is this
            // tracker's "never set" form, whose draw-time meaning is the whole
            // target.
            NativeRasterState raster = NativeRasterState.current();
            raster.blendFunc(this.blendSrcRgb, this.blendDstRgb, this.blendSrcAlpha, this.blendDstAlpha);
            raster.blendEquation(this.blendEquationRgb, this.blendEquationAlpha);
            // The blend colour's write-back sibling (#1822): an excursion that moved
            // glBlendColor through the GLSM face leaves its outcome in the ledger Lane 2
            // captures from, like the factors above. Value-guarded in the ledger.
            raster.blendColor(this.blendColor[0], this.blendColor[1],
                    this.blendColor[2], this.blendColor[3]);
            // The stencil write-back (#1822), the blend colour's sibling: func/op/masks per
            // face, value-guarded in the ledger. The ENABLE is deliberately not written back:
            // this tracker's enable is seeded from the register key at entry, and the key is
            // not written by a GLSM-route enable outside an excursion (the executor mirror
            // writes the ledger directly), so a write-back here could replace a fresh ledger
            // enable with a stale key bit. Every enable this excursion makes reaches the
            // ledger through DirectGlExecutor.enable/disable already.
            raster.stencilFunc(0x0404, this.stencilFunc, this.stencilRef, this.stencilFuncMask);
            raster.stencilFunc(0x0405, this.stencilBackFunc, this.stencilBackRef, this.stencilBackFuncMask);
            raster.stencilOp(0x0404, this.stencilFail, this.stencilDepthFail, this.stencilPass);
            raster.stencilOp(0x0405, this.stencilBackFail, this.stencilBackDepthFail, this.stencilBackPass);
            raster.stencilWriteMask(0x0404, this.stencilWriteMask);
            raster.stencilWriteMask(0x0405, this.stencilBackWriteMask);
            raster.scissorTest(this.enabledCaps.contains(GL_SCISSOR_TEST));
            raster.polygonOffsetFillEnabled(this.enabledCaps.contains(GL_POLYGON_OFFSET_FILL));
            raster.polygonOffsetLineEnabled(this.enabledCaps.contains(GL_POLYGON_OFFSET_LINE));
            raster.polygonOffsetPointEnabled(this.enabledCaps.contains(GL_POLYGON_OFFSET_POINT));
            if (raster.polygonOffsetFactor() != this.polygonOffsetFactor
                    || raster.polygonOffsetUnits() != this.polygonOffsetUnits) {
                raster.polygonOffset(this.polygonOffsetFactor, this.polygonOffsetUnits);
            }
            if (this.scissorSet) {
                // The refill scratch, not the copying getter: the box is only
                // compared against this tracker's own field here, synchronously,
                // and the possible raster.scissor(...) write below runs after
                // the last read (#1822).
                int[] box = raster.scissorBoxScratch();
                if (box == null || box[0] != this.scissor[0] || box[1] != this.scissor[1]
                        || box[2] != this.scissor[2] || box[3] != this.scissor[3]) {
                    raster.scissor(this.scissor[0], this.scissor[1], this.scissor[2], this.scissor[3]);
                }
            }
            mirror.immediate().depthFunc(this.depthFunc);
            if (this.viewport[2] > 0 && this.viewport[3] > 0) {
                FramebufferViewportState.current().set(
                        this.viewport[0], this.viewport[1], this.viewport[2], this.viewport[3]);
            }
            GlsmImmediateState glsmState = GlsmImmediateState.current();
            if (glsmState.lineWidth() != this.lineWidth) {
                glsmState.lineWidth(this.lineWidth);
            }
            // The C-2/C-3 seeds' write-back siblings: an excursion that moved the
            // winding or the polygon offset through the GLSM face leaves its outcome
            // in the household ledger, like the blend and cull outcomes above.
            raster.frontFace(this.frontFaceMode);
            raster.polygonOffset(this.polygonOffsetFactor, this.polygonOffsetUnits);
            // The polygon mode's write-back sibling (#1822): an excursion that moved
            // glPolygonMode through the GLSM face leaves its outcome in the ledger Lane 2
            // captures from, front and back apart. Value-guarded in the ledger.
            raster.polygonMode(0x0404, this.polygonMode);
            raster.polygonMode(0x0405, this.polygonModeBack);
            // The depth range's write-back sibling (#1822): an excursion that moved glDepthRange
            // through the GLSM face leaves its outcome in the ledger Lane 2 captures from. The
            // ledger clamps (an out-of-range raw value stays raw here) and is value-guarded.
            raster.depthRange(this.depthRange[0], this.depthRange[1]);
            // The logic opcode's write-back sibling (#1822). Every glLogicOp already reaches the
            // ledger through DirectGlExecutor.logicOp, so this is the idempotent repair the stencil
            // func above makes, value-guarded in the ledger. The ENABLE is not written back, the
            // stencil enable's reasoning: this tracker seeds it from the register key at entry,
            // and a GLSM-route enable outside an excursion writes the ledger, not the key, so a
            // write-back here could replace a fresh ledger enable with a stale key bit.
            raster.logicOp(this.logicOp);
            // #1541 / #1130: Write back lighting enable toggles left by a Lane 3 excursion so
            // subsequent Lane 2 draws see the exact lighting state the mod left behind.
            Lane2ImmediateState immediateOut = mirror.immediate();
            immediateOut.lightingEnabled(GLStateManager.getLightingState().isEnabled());
            org.soutalab.facet.glcompat.stacks.BooleanStateStack[] lightStatesOut = GLStateManager.getLightStates();
            for (int i = 0; i < 2 && i < lightStatesOut.length; i++) {
                immediateOut.lightEnabled(i, lightStatesOut[i].isEnabled());
            }
        }
        register.setKey(stateKey());
        // The register contract is the guest's program, not the converter's current one:
        // an excursion that ends with an FFP generated program bound internally must
        // publish the guest's selection (0 when the guest selected the fixed pipeline),
        // or the Lane 2 boundary gate reads a program the guest never bound and refuses
        // every batch (the self-sustaining refusal cascade of the Colored Lux hunt).
        register.setActiveProgramId(this.shell.programStore.guestProgram);
        register.setBoundTextureId(this.shell.resourceStore.boundTextures.getOrDefault(DirectGlStateTracker.textureKey(this.shell.resourceStore.activeTextureUnit, GL_TEXTURE_2D), 0));
        float[] matrix = this.excursionModelView;
        GLSMMatrices.getModelViewMatrix().get(matrix);
        register.setCurrentMatrix(matrix);
        // The matrix write-back, when the register is the mirror's own: an
        // excursion that changed the tracked matrices (a replayed list's
        // recorded matrix ops are the common case) changed the current GL
        // matrices, so every Lane 2 store the next draw can read has to end
        // holding the excursion's outcome - the register (above), the mirror's
        // own projection stack, and the funnel's immediate state the seed read
        // from. The immediate writes are value-guarded: an unchanged matrix
        // must not note a mutation, or every excursion exit would bump the
        // projection version the replay path's tuple guard reads.
        if (register == mirror.register()) {
            float[] projection = this.excursionProjection;
            GLSMMatrices.getProjectionMatrix().get(projection);
            mirror.setProjectionMatrix(projection);
            Lane2ImmediateState immediate = mirror.immediate();
            writeBackIfChanged(immediate, Lane2ImmediateState.MATRIX_MODE_MODELVIEW, matrix);
            writeBackIfChanged(immediate, Lane2ImmediateState.MATRIX_MODE_PROJECTION, projection);
            // The texture matrices' write-back sibling of the seed above: a guest
            // that moved a unit's texture matrix through the GLSM face leaves the
            // outcome in the household stacks Lane 2 reads, value-guarded the
            // same way so an untouched excursion bumps no version.
            for (int unit = 0; unit < 2; unit++) {
                float[] householdMatrix = immediate.peekTextureMatrix(unit);
                if (!textureMatrixEquals(unit, householdMatrix)) {
                    float[] outcome = this.syncMatrixScratch;
                    GLStateManager.getTextures().getTextureUnitMatrix(unit).get(outcome);
                    immediate.setTextureMatrix(unit, outcome);
                }
            }
        }
    }

    /** Whether the GLSM unit's texture matrix already holds the household's sixteen values. */
    private static boolean textureMatrixEquals(int unit, float[] householdMatrix) {
        org.joml.Matrix4f glsm = GLStateManager.getTextures().getTextureUnitMatrix(unit);
        return glsm.m00() == householdMatrix[0] && glsm.m01() == householdMatrix[1]
                && glsm.m02() == householdMatrix[2] && glsm.m03() == householdMatrix[3]
                && glsm.m10() == householdMatrix[4] && glsm.m11() == householdMatrix[5]
                && glsm.m12() == householdMatrix[6] && glsm.m13() == householdMatrix[7]
                && glsm.m20() == householdMatrix[8] && glsm.m21() == householdMatrix[9]
                && glsm.m22() == householdMatrix[10] && glsm.m23() == householdMatrix[11]
                && glsm.m30() == householdMatrix[12] && glsm.m31() == householdMatrix[13]
                && glsm.m32() == householdMatrix[14] && glsm.m33() == householdMatrix[15];
    }

    /** Writes an excursion's matrix outcome into the immediate state only where it differs. */
    private static void writeBackIfChanged(Lane2ImmediateState immediate, int mode, float[] values) {
        float[] current = immediate.peekMatrix(mode);
        for (int i = 0; i < 16; i++) {
            if (current[i] != values[i]) {
                immediate.setMatrix(mode, values);
                return;
            }
        }
    }

    private void setCap(int cap, boolean enabled) {
        if (enabled) {
            this.enabledCaps.add(cap);
        } else {
            this.enabledCaps.remove(cap);
        }
    }

    /** The packed half of the draw state, from the tracked fixed-function values. */
    RenderStateKey stateKey() {
        int mask = 0;
        for (int i = 0; i < 4; i++) {
            if (this.colorMask[i]) {
                mask |= 1 << i;
            }
        }
        int cull = !this.enabledCaps.contains(GL_CULL_FACE) ? RenderStateKey.CULL_OFF
                : switch (this.cullFaceMode) {
                    case 0x0404 -> RenderStateKey.CULL_FRONT;
                    case 0x0408 -> RenderStateKey.CULL_FRONT_AND_BACK;
                    default -> RenderStateKey.CULL_BACK;
                };
        int polygon = switch (this.polygonMode) {
            case 0x1B01 -> RenderStateKey.POLYGON_LINE;
            case 0x1B00 -> RenderStateKey.POLYGON_POINT;
            default -> RenderStateKey.POLYGON_FILL;
        };
        // The key assembled directly in RenderStateKey's documented bit layout
        // (bit 0 blend, 1 depth test, 2 depth write, 3 stencil, 4 scissor, 5 logic
        // op, 6..7 cull, 8..9 polygon, 10..13 colour mask, 14..17 texture unit):
        // the builder's defaults are all overridden by the explicit fields here, so
        // the packed value is the builder's exact output without its two
        // allocations. The unit range check is the builder setter's own.
        int unit = this.shell.resourceStore.activeTextureUnit;
        if (unit < 0 || unit > 15) {
            throw new IllegalArgumentException("activeTextureUnit must be 0..15");
        }
        int value = (this.enabledCaps.contains(GL_BLEND) ? 1 : 0)
                | (this.enabledCaps.contains(GL_DEPTH_TEST) ? 1 : 0) << 1
                | (this.depthMask ? 1 : 0) << 2
                | (this.enabledCaps.contains(GL_STENCIL_TEST) ? 1 : 0) << 3
                | (this.enabledCaps.contains(GL_SCISSOR_TEST) ? 1 : 0) << 4
                | (this.enabledCaps.contains(GL_COLOR_LOGIC_OP) ? 1 : 0) << 5
                | cull << 6
                | polygon << 8
                | mask << 10
                | unit << 14;
        return new RenderStateKey(value);
    }

    void invalidatePushedExtendedState() {
        this.lastPushedExtendedState = null;
    }

    /** Pushes the extended fixed state to the sink when it (or the dynamic rects) changed. */
    void pushExtendedState() {
        if (this.shell.sink() == null) {
            return;
        }
        boolean polygonOffsetFill = this.enabledCaps.contains(GL_POLYGON_OFFSET_FILL);
        boolean polygonOffsetLine = this.enabledCaps.contains(GL_POLYGON_OFFSET_LINE);
        boolean polygonOffsetPoint = this.enabledCaps.contains(GL_POLYGON_OFFSET_POINT);
        // #1822: the factor/units ride whenever any of the three enables is on - the sink picks
        // the enable by the key's polygon mode, and a line-mode draw under GL_POLYGON_OFFSET_LINE
        // alone needs the values the fill-only gate used to zero.
        boolean polygonOffsetAny = polygonOffsetFill || polygonOffsetLine || polygonOffsetPoint;
        DirectGlVulkanSink.ExtendedFixedState state = DirectGlVulkanSink.ExtendedFixedState.of(
                blendFactor(this.blendSrcRgb), blendFactor(this.blendDstRgb),
                blendFactor(this.blendSrcAlpha), blendFactor(this.blendDstAlpha),
                blendOp(this.blendEquationRgb), blendOp(this.blendEquationAlpha),
                this.blendColor[0], this.blendColor[1], this.blendColor[2], this.blendColor[3],
                compareOp(this.depthFunc), logicOpVk(this.logicOp),
                compareOp(this.stencilFunc), this.stencilRef, this.stencilFuncMask, this.stencilWriteMask,
                stencilOp(this.stencilFail), stencilOp(this.stencilDepthFail), stencilOp(this.stencilPass),
                compareOp(this.stencilBackFunc), this.stencilBackRef, this.stencilBackFuncMask,
                this.stencilBackWriteMask,
                stencilOp(this.stencilBackFail), stencilOp(this.stencilBackDepthFail),
                stencilOp(this.stencilBackPass),
                this.frontFaceMode == 0x0901, polygonOffsetFill, polygonOffsetLine, polygonOffsetPoint,
                polygonOffsetAny ? this.polygonOffsetFactor : 0.0f,
                polygonOffsetAny ? this.polygonOffsetUnits : 0.0f,
                this.viewport[0], this.viewport[1], this.viewport[2], this.viewport[3],
                this.enabledCaps.contains(GL_SCISSOR_TEST),
                this.scissor[0], this.scissor[1],
                this.scissorSet ? this.scissor[2] : -1, this.scissorSet ? this.scissor[3] : -1,
                this.lineWidth, (float) this.depthRange[0], (float) this.depthRange[1],
                this.pointSize, perAttachmentBlend());
        if (!state.equals(this.lastPushedExtendedState)) {
            this.shell.sink().setExtendedFixedState(state);
            this.lastPushedExtendedState = state;
        }
    }

    /**
     * The per-attachment blend form for the sink: empty while no indexed blend state
     * deviates (the uniform fields then govern every buffer, and the push allocates
     * nothing), otherwise one resolved entry per attachment slot. A deviation is any
     * recorded per-buffer factor/equation set or any indexed GL_BLEND exception; slots
     * the guest never wrote resolve through the same fallbacks the per-buffer queries
     * answer with, so the pipeline and the readback cannot disagree.
     */
    java.util.List<DirectGlVulkanSink.ExtendedFixedState.AttachmentBlend> perAttachmentBlend() {
        // pushExtendedState asks this on every direct-GL draw, so the uniform
        // answer must not allocate: the stream pipelines this used to build
        // (two per draw, even over the empty exception sets) cost ~416 bytes
        // per draw in a 100k-call allocation probe. The empty-map fast path
        // covers the uniform case; the plain scan covers recorded exceptions.
        boolean deviates = !this.blendFuncPerBuffer.isEmpty()
                || !this.blendEquationPerBuffer.isEmpty()
                || !this.colorMaskPerBuffer.isEmpty()
                || hasBlendExceptionAboveBufferZero(this.enabledCapsIndexed)
                || hasBlendExceptionAboveBufferZero(this.disabledCapsIndexed);
        if (!deviates) {
            return java.util.List.of();
        }
        java.util.List<DirectGlVulkanSink.ExtendedFixedState.AttachmentBlend> attachments =
                new java.util.ArrayList<>(8);
        for (int buf = 0; buf < DRAW_BUFFER_SLOTS; buf++) {
            int[] factors = blendFuncScratchForBuffer(buf);
            int[] equations = blendEquationScratchForBuffer(buf);
            attachments.add(new DirectGlVulkanSink.ExtendedFixedState.AttachmentBlend(
                    isEnabledIndexed(GL_BLEND, buf),
                    blendFactor(factors[0]), blendFactor(factors[1]),
                    blendFactor(factors[2]), blendFactor(factors[3]),
                    blendOp(equations[0]), blendOp(equations[1]),
                    colorMaskForBuffer(buf)));
        }
        return attachments;
    }

    private static boolean hasBlendExceptionAboveBufferZero(
            Int2ObjectOpenHashMap<IntOpenHashSet> exceptions) {
        if (exceptions.isEmpty()) {
            return false;
        }
        IntOpenHashSet blend = exceptions.get(GL_BLEND);
        if (blend == null) {
            return false;
        }
        for (int index : blend) {
            if (index > 0) {
                return true;
            }
        }
        return false;
    }

    // GL -> Vulkan enum translations.
    static int blendFactor(int gl) {
        return switch (gl) {
            case 0 -> org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ZERO;
            case 1 -> org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE;
            case 0x0300 -> org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_SRC_COLOR;
            case 0x0301 -> org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_COLOR;
            case 0x0302 -> org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_SRC_ALPHA;
            case 0x0303 -> org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
            case 0x0304 -> org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_DST_ALPHA;
            case 0x0305 -> org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_DST_ALPHA;
            case 0x0306 -> org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_DST_COLOR;
            case 0x0307 -> org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_DST_COLOR;
            case 0x0308 -> org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_SRC_ALPHA_SATURATE;
            case 0x8001 -> org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_CONSTANT_COLOR;
            case 0x8002 -> org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_CONSTANT_COLOR;
            case 0x8003 -> org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_CONSTANT_ALPHA;
            case 0x8004 -> org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_CONSTANT_ALPHA;
            case 0x88F9 -> org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_SRC1_COLOR;
            case 0x88FA -> org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC1_COLOR;
            case 0x8589 -> org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_SRC1_ALPHA;
            case 0x88FB -> org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC1_ALPHA;
            default -> org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE;
        };
    }

    static int blendOp(int gl) {
        return switch (gl) {
            case 0x800A -> org.lwjgl.vulkan.VK10.VK_BLEND_OP_SUBTRACT;
            case 0x800B -> org.lwjgl.vulkan.VK10.VK_BLEND_OP_REVERSE_SUBTRACT;
            case 0x8007 -> org.lwjgl.vulkan.VK10.VK_BLEND_OP_MIN;
            case 0x8008 -> org.lwjgl.vulkan.VK10.VK_BLEND_OP_MAX;
            default -> org.lwjgl.vulkan.VK10.VK_BLEND_OP_ADD;
        };
    }

    /** GL compare func -> Vulkan; public because Lane 2's stencil snapshot (#1822) maps through this one table. */
    public static int compareOp(int gl) {
        return switch (gl) {
            case 0x0200 -> org.lwjgl.vulkan.VK10.VK_COMPARE_OP_NEVER;
            case 0x0201 -> org.lwjgl.vulkan.VK10.VK_COMPARE_OP_LESS;
            case 0x0202 -> org.lwjgl.vulkan.VK10.VK_COMPARE_OP_EQUAL;
            case 0x0203 -> org.lwjgl.vulkan.VK10.VK_COMPARE_OP_LESS_OR_EQUAL;
            case 0x0204 -> org.lwjgl.vulkan.VK10.VK_COMPARE_OP_GREATER;
            case 0x0205 -> org.lwjgl.vulkan.VK10.VK_COMPARE_OP_NOT_EQUAL;
            case 0x0206 -> org.lwjgl.vulkan.VK10.VK_COMPARE_OP_GREATER_OR_EQUAL;
            case 0x0207 -> org.lwjgl.vulkan.VK10.VK_COMPARE_OP_ALWAYS;
            default -> org.lwjgl.vulkan.VK10.VK_COMPARE_OP_LESS_OR_EQUAL;
        };
    }

    /** GL stencil op -> Vulkan; public for the same reason as {@link #compareOp} (#1822). */
    public static int stencilOp(int gl) {
        return switch (gl) {
            case 0 -> org.lwjgl.vulkan.VK10.VK_STENCIL_OP_ZERO;
            case 0x1E01 -> org.lwjgl.vulkan.VK10.VK_STENCIL_OP_REPLACE;
            case 0x1E02 -> org.lwjgl.vulkan.VK10.VK_STENCIL_OP_INCREMENT_AND_CLAMP;
            case 0x1E03 -> org.lwjgl.vulkan.VK10.VK_STENCIL_OP_DECREMENT_AND_CLAMP;
            // GL_INVERT is 0x150A - the one token GL shares between glStencilOp and
            // glLogicOp (logicOpVk below maps the same value); 0x1E04 is no GL token.
            case 0x150A -> org.lwjgl.vulkan.VK10.VK_STENCIL_OP_INVERT;
            case 0x8507 -> org.lwjgl.vulkan.VK10.VK_STENCIL_OP_INCREMENT_AND_WRAP;
            case 0x8508 -> org.lwjgl.vulkan.VK10.VK_STENCIL_OP_DECREMENT_AND_WRAP;
            default -> org.lwjgl.vulkan.VK10.VK_STENCIL_OP_KEEP;
        };
    }

    /** GL logic op -> Vulkan; public because Lane 2's logic-op slot (#1822) maps through this one table. */
    public static int logicOpVk(int gl) {
        return switch (gl) {
            case 0x1500 -> org.lwjgl.vulkan.VK10.VK_LOGIC_OP_CLEAR;
            case 0x1501 -> org.lwjgl.vulkan.VK10.VK_LOGIC_OP_AND;
            case 0x1502 -> org.lwjgl.vulkan.VK10.VK_LOGIC_OP_AND_REVERSE;
            case 0x1504 -> org.lwjgl.vulkan.VK10.VK_LOGIC_OP_AND_INVERTED;
            case 0x1505 -> org.lwjgl.vulkan.VK10.VK_LOGIC_OP_NO_OP;
            case 0x1506 -> org.lwjgl.vulkan.VK10.VK_LOGIC_OP_XOR;
            case 0x1507 -> org.lwjgl.vulkan.VK10.VK_LOGIC_OP_OR;
            case 0x1508 -> org.lwjgl.vulkan.VK10.VK_LOGIC_OP_NOR;
            case 0x1509 -> org.lwjgl.vulkan.VK10.VK_LOGIC_OP_EQUIVALENT;
            case 0x150A -> org.lwjgl.vulkan.VK10.VK_LOGIC_OP_INVERT;
            case 0x150B -> org.lwjgl.vulkan.VK10.VK_LOGIC_OP_OR_REVERSE;
            case 0x150C -> org.lwjgl.vulkan.VK10.VK_LOGIC_OP_COPY_INVERTED;
            case 0x150D -> org.lwjgl.vulkan.VK10.VK_LOGIC_OP_OR_INVERTED;
            case 0x150E -> org.lwjgl.vulkan.VK10.VK_LOGIC_OP_NAND;
            case 0x150F -> org.lwjgl.vulkan.VK10.VK_LOGIC_OP_SET;
            default -> org.lwjgl.vulkan.VK10.VK_LOGIC_OP_COPY;
        };
    }

    static long textureKey(int unit, int target) {
        return ((long) unit << 32) | (target & 0xFFFFFFFFL);
    }

    // -- fixed-function state setters ------------------------------------------------

    public void enable(int cap) {
        this.enabledCaps.add(cap);
        this.indexedCapDefault.add(cap);
        this.enabledCapsIndexed.remove(cap);
        this.disabledCapsIndexed.remove(cap);
    }

    public void disable(int cap) {
        this.enabledCaps.remove(cap);
        this.indexedCapDefault.remove(cap);
        this.enabledCapsIndexed.remove(cap);
        this.disabledCapsIndexed.remove(cap);
    }

    public void enablei(int cap, int index) {
        if (index < 0) return;
        IntOpenHashSet on = this.enabledCapsIndexed.get(cap);
        if (on == null) {
            on = new IntOpenHashSet();
            this.enabledCapsIndexed.put(cap, on);
        }
        on.add(index);
        IntOpenHashSet off = this.disabledCapsIndexed.get(cap);
        if (off != null) off.remove(index);
        if (index == 0) this.enabledCaps.add(cap);
    }

    public void disablei(int cap, int index) {
        if (index < 0) return;
        IntOpenHashSet off = this.disabledCapsIndexed.get(cap);
        if (off == null) {
            off = new IntOpenHashSet();
            this.disabledCapsIndexed.put(cap, off);
        }
        off.add(index);
        IntOpenHashSet on = this.enabledCapsIndexed.get(cap);
        if (on != null) on.remove(index);
        if (index == 0) this.enabledCaps.remove(cap);
    }

    public boolean isEnabledIndexed(int cap, int index) {
        if (index < 0) return false;
        if (index == 0) return this.enabledCaps.contains(cap);
        IntOpenHashSet on = this.enabledCapsIndexed.get(cap);
        if (on != null && on.contains(index)) return true;
        IntOpenHashSet off = this.disabledCapsIndexed.get(cap);
        if (off != null && off.contains(index)) return false;
        return this.indexedCapDefault.contains(cap);
    }

    public void blendFunc(int sfactor, int dfactor) {
        if (!isBlendFactor(sfactor) || !isBlendFactor(dfactor)) {
            recordError(0x0500); // GL_INVALID_ENUM
            return;
        }
        // The unindexed form sets every draw buffer, so any per-buffer deviation ends here.
        this.blendFuncPerBuffer.clear();
        this.blendSrcRgb = sfactor;
        this.blendDstRgb = dfactor;
        this.blendSrcAlpha = sfactor;
        this.blendDstAlpha = dfactor;
    }

    public void blendFuncSeparate(int srcRGB, int dstRGB, int srcAlpha, int dstAlpha) {
        if (!isBlendFactor(srcRGB) || !isBlendFactor(dstRGB)
                || !isBlendFactor(srcAlpha) || !isBlendFactor(dstAlpha)) {
            recordError(0x0500); // GL_INVALID_ENUM
            return;
        }
        this.blendFuncPerBuffer.clear();
        setBlendFuncSeparate(srcRGB, dstRGB, srcAlpha, dstAlpha);
    }

    public static boolean isBlendFactor(int factor) {
        // The fifteen classic factors plus the four SRC1 dual-source
        // factors only; anything else is GL_INVALID_ENUM and leaves
        // every recorded factor unchanged.
        return switch (factor) {
            case 0, 1, 0x0300, 0x0301, 0x0302, 0x0303, 0x0304, 0x0305,
                    0x0306, 0x0307, 0x0308, 0x8001, 0x8002, 0x8003, 0x8004,
                    0x88F9, 0x88FA, 0x8589, 0x88FB -> true;
            default -> false;
        };
    }

    private void setBlendFuncSeparate(int srcRGB, int dstRGB, int srcAlpha, int dstAlpha) {
        this.blendSrcRgb = srcRGB;
        this.blendDstRgb = dstRGB;
        this.blendSrcAlpha = srcAlpha;
        this.blendDstAlpha = dstAlpha;
    }

    public void blendFuncSeparatei(int buf, int srcRGB, int dstRGB, int srcAlpha, int dstAlpha) {
        if (!isBlendFactor(srcRGB) || !isBlendFactor(dstRGB)
                || !isBlendFactor(srcAlpha) || !isBlendFactor(dstAlpha)) {
            recordError(0x0500); // GL_INVALID_ENUM
            return;
        }
        if (buf == 0) {
            // Buffer 0 alone: the other buffers' recorded sets must survive this call, and
            // so must the unrecorded ones - they follow the live fields this call moves, so
            // they are pinned to the factors they hold before the move.
            if (srcRGB != this.blendSrcRgb || dstRGB != this.blendDstRgb
                    || srcAlpha != this.blendSrcAlpha || dstAlpha != this.blendDstAlpha) {
                int[] held = {this.blendSrcRgb, this.blendDstRgb, this.blendSrcAlpha, this.blendDstAlpha};
                for (int b = 1; b < DRAW_BUFFER_SLOTS; b++) {
                    if (!this.blendFuncPerBuffer.containsKey(b)) {
                        this.blendFuncPerBuffer.put(b, held.clone());
                    }
                }
            }
            setBlendFuncSeparate(srcRGB, dstRGB, srcAlpha, dstAlpha);
        } else if (buf > 0) {
            this.blendFuncPerBuffer.put(buf, new int[]{srcRGB, dstRGB, srcAlpha, dstAlpha});
        }
    }

    /** {@return the tracked blend factors for one draw buffer} - buffer 0's live factors,
     * a recorded per-buffer set, or buffer 0's factors where none was recorded (GL's
     * initial per-buffer state follows the common factors). */
    int[] blendFuncForBuffer(int buf) {
        if (buf == 0) {
            return new int[]{this.blendSrcRgb, this.blendDstRgb, this.blendSrcAlpha, this.blendDstAlpha};
        }
        int[] recorded = this.blendFuncPerBuffer.get(buf);
        return recorded != null ? recorded.clone()
                : new int[]{this.blendSrcRgb, this.blendDstRgb, this.blendSrcAlpha, this.blendDstAlpha};
    }

    /** {@return the shared scratch refilled with the factors {@link #blendFuncForBuffer}
     * would copy out for {@code buf}} - the same resolution (recorded set, else the
     * live factors), but the returned array is the tracker's own scratch: the caller
     * must consume it synchronously and must not retain it, and the recorded set is
     * copied in, never handed out, so scratch writes cannot corrupt the record. */
    int[] blendFuncScratchForBuffer(int buf) {
        int[] recorded = buf == 0 ? null : this.blendFuncPerBuffer.get(buf);
        if (recorded != null) {
            System.arraycopy(recorded, 0, this.blendFuncScratch, 0, 4);
        } else {
            this.blendFuncScratch[0] = this.blendSrcRgb;
            this.blendFuncScratch[1] = this.blendDstRgb;
            this.blendFuncScratch[2] = this.blendSrcAlpha;
            this.blendFuncScratch[3] = this.blendDstAlpha;
        }
        return this.blendFuncScratch;
    }

    public void blendEquation(int mode) {
        if (!isBlendEquation(mode)) {
            recordError(0x0500); // GL_INVALID_ENUM
            return;
        }
        this.blendEquationPerBuffer.clear();
        this.blendEquationRgb = mode;
        this.blendEquationAlpha = mode;
    }

    public void blendEquationSeparate(int modeRGB, int modeAlpha) {
        if (!isBlendEquation(modeRGB) || !isBlendEquation(modeAlpha)) {
            recordError(0x0500); // GL_INVALID_ENUM
            return;
        }
        this.blendEquationPerBuffer.clear();
        setBlendEquationSeparate(modeRGB, modeAlpha);
    }

    public static boolean isBlendEquation(int mode) {
        // GL_FUNC_ADD/GL_FUNC_SUBTRACT/GL_FUNC_REVERSE_SUBTRACT/
        // GL_MIN/GL_MAX only; anything else is GL_INVALID_ENUM and
        // leaves every recorded equation unchanged.
        return switch (mode) {
            case 0x8006, 0x800A, 0x800B, 0x8007, 0x8008 -> true;
            default -> false;
        };
    }

    private void setBlendEquationSeparate(int modeRGB, int modeAlpha) {
        this.blendEquationRgb = modeRGB;
        this.blendEquationAlpha = modeAlpha;
    }

    public void blendEquationSeparatei(int buf, int modeRGB, int modeAlpha) {
        if (!isBlendEquation(modeRGB) || !isBlendEquation(modeAlpha)) {
            recordError(0x0500); // GL_INVALID_ENUM
            return;
        }
        if (buf == 0) {
            // Buffer 0 alone: unrecorded buffers are pinned before the live pair moves,
            // as in blendFuncSeparatei.
            if (modeRGB != this.blendEquationRgb || modeAlpha != this.blendEquationAlpha) {
                for (int b = 1; b < DRAW_BUFFER_SLOTS; b++) {
                    if (!this.blendEquationPerBuffer.containsKey(b)) {
                        this.blendEquationPerBuffer.put(b,
                                new int[]{this.blendEquationRgb, this.blendEquationAlpha});
                    }
                }
            }
            setBlendEquationSeparate(modeRGB, modeAlpha);
        } else if (buf > 0) {
            this.blendEquationPerBuffer.put(buf, new int[]{modeRGB, modeAlpha});
        }
    }

    /** {@return the tracked blend equations for one draw buffer} - buffer 0's live pair,
     * a recorded per-buffer pair, or buffer 0's pair where none was recorded. */
    int[] blendEquationForBuffer(int buf) {
        if (buf == 0) {
            return new int[]{this.blendEquationRgb, this.blendEquationAlpha};
        }
        int[] recorded = this.blendEquationPerBuffer.get(buf);
        return recorded != null ? recorded.clone()
                : new int[]{this.blendEquationRgb, this.blendEquationAlpha};
    }

    /** {@return the shared scratch refilled with the equations
     * {@link #blendEquationForBuffer} would copy out for {@code buf}} - under the
     * same consume-synchronously, never-retain discipline as
     * {@link #blendFuncScratchForBuffer}. */
    int[] blendEquationScratchForBuffer(int buf) {
        int[] recorded = buf == 0 ? null : this.blendEquationPerBuffer.get(buf);
        if (recorded != null) {
            System.arraycopy(recorded, 0, this.blendEquationScratch, 0, 2);
        } else {
            this.blendEquationScratch[0] = this.blendEquationRgb;
            this.blendEquationScratch[1] = this.blendEquationAlpha;
        }
        return this.blendEquationScratch;
    }

    public void blendColor(float red, float green, float blue, float alpha) {
        this.blendColor[0] = red;
        this.blendColor[1] = green;
        this.blendColor[2] = blue;
        this.blendColor[3] = alpha;
    }

    public void depthFunc(int func) {
        // GL_NEVER..GL_ALWAYS (0x0200-0x0207) only; anything else is
        // GL_INVALID_ENUM and leaves the recorded func unchanged.
        if (!isCompareFunc(func)) {
            recordError(0x0500); // GL_INVALID_ENUM
            return;
        }
        this.depthFunc = func;
    }

    private static boolean isCompareFunc(int func) {
        return func >= 0x0200 && func <= 0x0207;
    }

    public void depthMask(boolean flag) {
        this.depthMask = flag;
    }

    public void colorMask(boolean red, boolean green, boolean blue, boolean alpha) {
        // The unindexed form sets every draw buffer, so per-buffer deviations end here.
        this.colorMaskPerBuffer.clear();
        setColorMask(red, green, blue, alpha);
    }

    private void setColorMask(boolean red, boolean green, boolean blue, boolean alpha) {
        this.colorMask[0] = red;
        this.colorMask[1] = green;
        this.colorMask[2] = blue;
        this.colorMask[3] = alpha;
    }

    /** Indexed colour mask (q-1224): buffer 0 alone, or a recorded per-buffer mask. */
    public void colorMaski(int index, boolean red, boolean green, boolean blue, boolean alpha) {
        if (index == 0) {
            // Buffer 0 alone: the other buffers' recorded masks must survive this call,
            // and unrecorded buffers are pinned before the live mask moves, as in
            // blendFuncSeparatei.
            int held = colorMaskForBuffer(0);
            int next = (red ? 0x1 : 0) | (green ? 0x2 : 0) | (blue ? 0x4 : 0) | (alpha ? 0x8 : 0);
            if (next != held) {
                for (int b = 1; b < DRAW_BUFFER_SLOTS; b++) {
                    if (!this.colorMaskPerBuffer.containsKey(b)) {
                        this.colorMaskPerBuffer.put(b, held);
                    }
                }
            }
            setColorMask(red, green, blue, alpha);
        } else if (index > 0) {
            this.colorMaskPerBuffer.put(index, (red ? 0x1 : 0) | (green ? 0x2 : 0)
                    | (blue ? 0x4 : 0) | (alpha ? 0x8 : 0));
        }
    }

    /** {@return the RGBA write bits for one draw buffer} - buffer 0's live mask, a
     * recorded per-buffer mask, or buffer 0's where none was recorded. */
    int colorMaskForBuffer(int buf) {
        if (buf > 0) {
            // One primitive probe: the map's default return value is -1 and
            // every recorded mask lies in 0..15 (both writers build it from
            // the channel booleans, directly or via the pinned buffer-0
            // mask), so a negative answer is exactly "nothing recorded" and
            // a recorded 0 (all channels off) stays a real record.
            int recorded = this.colorMaskPerBuffer.get(buf);
            if (recorded >= 0) {
                return recorded;
            }
        }
        int mask = 0;
        for (int i = 0; i < 4; i++) {
            if (this.colorMask[i]) {
                mask |= 1 << i;
            }
        }
        return mask;
    }

    public void cullFace(int mode) {
        // GL_FRONT / GL_BACK / GL_FRONT_AND_BACK only; anything else is
        // GL_INVALID_ENUM and leaves the recorded mode unchanged.
        if (mode != 0x0404 && mode != 0x0405 && mode != 0x0408) {
            recordError(0x0500); // GL_INVALID_ENUM
            return;
        }
        this.cullFaceMode = mode;
    }

    public void frontFace(int mode) {
        // GL_CW / GL_CCW only; anything else is GL_INVALID_ENUM and leaves
        // the recorded winding unchanged.
        if (mode != 0x0900 && mode != 0x0901) {
            recordError(0x0500); // GL_INVALID_ENUM
            return;
        }
        this.frontFaceMode = mode;
    }

    public void polygonMode(int face, int mode) {
        if (face != 0x0404 && face != 0x0405 && face != 0x0408) {
            // GL_INVALID_ENUM: face must be GL_FRONT, GL_BACK or
            // GL_FRONT_AND_BACK; anything else is an error and leaves
            // both faces' recorded state unchanged (it used to fall
            // into the GL_FRONT_AND_BACK branch and move both).
            recordError(0x0500); // GL_INVALID_ENUM
            return;
        }
        // Only GL_POINT/GL_LINE/GL_FILL (0x1B00-0x1B02) are modes;
        // anything else is GL_INVALID_ENUM and leaves both faces'
        // recorded modes untouched, rather than being answered back
        // by GL_POLYGON_MODE and consumed by the raster sync. The
        // face argument itself is guarded separately.
        if (mode < 0x1B00 || mode > 0x1B02) {
            recordError(0x0500); // GL_INVALID_ENUM
            return;
        }
        // The face argument routes the value: GL_FRONT (0x0404) moves only the front's
        // mode, GL_BACK (0x0405) only the back's, GL_FRONT_AND_BACK (0x0408) both. The
        // state key consumes the front's (see the field's note).
        if (face == 0x0404) {
            this.polygonMode = mode;
        } else if (face == 0x0405) {
            this.polygonModeBack = mode;
        } else {
            this.polygonMode = mode;
            this.polygonModeBack = mode;
        }
    }

    public void polygonOffset(float factor, float units) {
        this.polygonOffsetFactor = factor;
        this.polygonOffsetUnits = units;
    }

    public void stencilFunc(int func, int ref, int mask) {
        if (!isCompareFunc(func)) {
            recordError(0x0500); // GL_INVALID_ENUM
            return;
        }
        // The common form addresses both faces (GL_FRONT_AND_BACK semantics).
        this.stencilFunc = func;
        this.stencilRef = ref;
        this.stencilFuncMask = mask;
        this.stencilBackFunc = func;
        this.stencilBackRef = ref;
        this.stencilBackFuncMask = mask;
    }

    public void stencilFuncSeparate(int face, int func, int ref, int mask) {
        if (face != 0x0404 && face != 0x0405 && face != 0x0408) {
            // GL_INVALID_ENUM: face must be GL_FRONT, GL_BACK or
            // GL_FRONT_AND_BACK; anything else is an error and leaves
            // both faces' recorded state unchanged (it used to fall
            // into the GL_FRONT_AND_BACK branch and move both).
            recordError(0x0500); // GL_INVALID_ENUM
            return;
        }
        if (!isCompareFunc(func)) {
            recordError(0x0500); // GL_INVALID_ENUM
            return;
        }
        if (face == 0x0405) { // GL_BACK
            this.stencilBackFunc = func;
            this.stencilBackRef = ref;
            this.stencilBackFuncMask = mask;
        } else if (face == 0x0404) { // GL_FRONT
            this.stencilFunc = func;
            this.stencilRef = ref;
            this.stencilFuncMask = mask;
        } else { // GL_FRONT_AND_BACK
            stencilFunc(func, ref, mask);
        }
    }

    public void stencilOp(int sfail, int dpfail, int dppass) {
        if (!isStencilAction(sfail) || !isStencilAction(dpfail) || !isStencilAction(dppass)) {
            recordError(0x0500); // GL_INVALID_ENUM
            return;
        }
        this.stencilFail = sfail;
        this.stencilDepthFail = dpfail;
        this.stencilPass = dppass;
        this.stencilBackFail = sfail;
        this.stencilBackDepthFail = dpfail;
        this.stencilBackPass = dppass;
    }

    public void stencilOpSeparate(int face, int sfail, int dpfail, int dppass) {
        if (face != 0x0404 && face != 0x0405 && face != 0x0408) {
            // GL_INVALID_ENUM: face must be GL_FRONT, GL_BACK or
            // GL_FRONT_AND_BACK; anything else is an error and leaves
            // both faces' recorded state unchanged (it used to fall
            // into the GL_FRONT_AND_BACK branch and move both).
            recordError(0x0500); // GL_INVALID_ENUM
            return;
        }
        // GL_KEEP/GL_ZERO/GL_REPLACE/GL_INCR/GL_INCR_WRAP/GL_DECR/
        // GL_DECR_WRAP/GL_INVERT only; anything else is GL_INVALID_ENUM
        // and leaves every recorded action unchanged.
        if (!isStencilAction(sfail) || !isStencilAction(dpfail) || !isStencilAction(dppass)) {
            recordError(0x0500); // GL_INVALID_ENUM
            return;
        }
        if (face == 0x0405) { // GL_BACK
            this.stencilBackFail = sfail;
            this.stencilBackDepthFail = dpfail;
            this.stencilBackPass = dppass;
        } else if (face == 0x0404) { // GL_FRONT
            this.stencilFail = sfail;
            this.stencilDepthFail = dpfail;
            this.stencilPass = dppass;
        } else { // GL_FRONT_AND_BACK
            stencilOp(sfail, dpfail, dppass);
        }
    }

    private static boolean isStencilAction(int action) {
        return switch (action) {
            case 0, 0x1E00, 0x1E01, 0x1E02, 0x1E03, 0x150A, 0x8507, 0x8508 -> true;
            default -> false;
        };
    }

    public void stencilMask(int mask) {
        this.stencilWriteMask = mask;
        this.stencilBackWriteMask = mask;
    }

    public void stencilMaskSeparate(int face, int mask) {
        if (face != 0x0404 && face != 0x0405 && face != 0x0408) {
            // GL_INVALID_ENUM: face must be GL_FRONT, GL_BACK or
            // GL_FRONT_AND_BACK; anything else is an error and leaves
            // both faces' recorded state unchanged (it used to fall
            // into the GL_FRONT_AND_BACK branch and move both).
            recordError(0x0500);
            return;
        }
        if (face == 0x0405) { // GL_BACK
            this.stencilBackWriteMask = mask;
        } else if (face == 0x0404) { // GL_FRONT
            this.stencilWriteMask = mask;
        } else { // GL_FRONT_AND_BACK
            stencilMask(mask);
        }
    }

    public void viewport(int x, int y, int width, int height) {
        if (width < 0 || height < 0) {
            // GL_INVALID_VALUE: a negative viewport dimension is an error and
            // leaves the recorded viewport unchanged.
            recordError(0x0501);
            return;
        }
        this.viewport[0] = x;
        this.viewport[1] = y;
        this.viewport[2] = width;
        this.viewport[3] = height;
    }

    public void depthRange(double nearVal, double farVal) {
        this.depthRange[0] = nearVal;
        this.depthRange[1] = farVal;
    }

    public void scissor(int x, int y, int width, int height) {
        if (width < 0 || height < 0) {
            // GL_INVALID_VALUE: a negative scissor dimension is an error and
            // leaves the recorded box (and its explicitly-set flag) unchanged.
            recordError(0x0501);
            return;
        }
        this.scissor[0] = x;
        this.scissor[1] = y;
        this.scissor[2] = width;
        this.scissor[3] = height;
        this.scissorSet = true;
    }

    public void clearColor(float red, float green, float blue, float alpha) {
        this.clearColor[0] = red;
        this.clearColor[1] = green;
        this.clearColor[2] = blue;
        this.clearColor[3] = alpha;
    }

    public void clearDepth(double depth) {
        this.clearDepth = depth;
    }

    public void clearStencil(int s) {
        this.clearStencil = s;
    }

    public void sampleCoverage(float value, boolean invert) {
        this.sampleCoverageValue = value;
        this.sampleCoverageInvert = invert;
    }

    public void lineStipple(int factor, short pattern) {
        this.lineStippleFactor = factor;
        this.lineStipplePattern = pattern & 0xFFFF;
    }

    // -- generic state queries ---------------------------------------------------------

    public int getInteger(int pname) {
        // The compute-limit family answers from the published device limits, the same supply
        // the capture router reads; the general limit family below reads the same way.
        int compute = org.soutalab.facet.vulkan.GlComputeLimits.answer(pname, 0);
        if (compute != Integer.MIN_VALUE) {
            return compute;
        }
        Integer pixelStore = pixelStoreAnswer(pname);
        if (pixelStore != null) {
            return pixelStore.intValue();
        }
        return switch (pname) {
            // The device-limit family answers from the published device limits
            // (GlDeviceLimits), replacing this tracker's former fixed claims.
            case GL_MAX_TEXTURE_SIZE -> org.soutalab.facet.vulkan.GlDeviceLimits.maxImageDimension2D();
            case GL_MAX_TEXTURE_IMAGE_UNITS -> org.soutalab.facet.vulkan.GlDeviceLimits.maxTextureImageUnits();
            case GL_MAX_VERTEX_ATTRIBS -> org.soutalab.facet.vulkan.GlDeviceLimits.maxVertexInputAttributes();
            case 0x935C -> org.soutalab.facet.vulkan.ClipControlState.current().origin(); // GL_CLIP_ORIGIN
            case 0x935D -> org.soutalab.facet.vulkan.ClipControlState.current().depthMode(); // GL_CLIP_DEPTH_MODE
            case 0x0D3A -> org.soutalab.facet.vulkan.GlDeviceLimits.maxViewportWidth(); // GL_MAX_VIEWPORT_DIMS, buffer form writes both
            case 0x80E8, 0x80E9 -> 4096; // GL_MAX_ELEMENTS_VERTICES / GL_MAX_ELEMENTS_INDICES - the recommended
            // draw-range hint, aligned with the hint layer's named answer; the decode passes count through
            // The state this tracker itself records: its fields carry GL's initial values,
            // so an unmodified record answers the spec default rather than the former
            // blanket 0 (C-10: the capture entrance already answered several of these
            // from its own holders while this entrance answered 0 for all of them).
            case 0x0B74 -> this.depthFunc; // GL_DEPTH_FUNC
            case 0x80C9 -> this.blendSrcRgb; // GL_BLEND_SRC_RGB
            case 0x80C8 -> this.blendDstRgb; // GL_BLEND_DST_RGB
            case 0x80CB -> this.blendSrcAlpha; // GL_BLEND_SRC_ALPHA
            case 0x80CA -> this.blendDstAlpha; // GL_BLEND_DST_ALPHA
            case 0x8009 -> this.blendEquationRgb; // GL_BLEND_EQUATION_RGB
            case 0x883D -> this.blendEquationAlpha; // GL_BLEND_EQUATION_ALPHA
            case 0x0B45 -> this.cullFaceMode; // GL_CULL_FACE_MODE
            case 0x0B46 -> this.frontFaceMode; // GL_FRONT_FACE
            case 0x0B40 -> this.polygonMode; // GL_POLYGON_MODE - the front face's mode, as the scalar query reports it
            case 0x0B92 -> this.stencilFunc; // GL_STENCIL_FUNC
            case 0x0B93 -> this.stencilFuncMask; // GL_STENCIL_VALUE_MASK
            case 0x0B94 -> this.stencilFail; // GL_STENCIL_FAIL
            case 0x0B95 -> this.stencilDepthFail; // GL_STENCIL_PASS_DEPTH_FAIL
            case 0x0B96 -> this.stencilPass; // GL_STENCIL_PASS_DEPTH_PASS
            case 0x0B97 -> this.stencilRef; // GL_STENCIL_REF
            case 0x0B98 -> this.stencilWriteMask; // GL_STENCIL_WRITEMASK
            case 0x8800 -> this.stencilBackFunc; // GL_STENCIL_BACK_FUNC
            case 0x8801 -> this.stencilBackFail; // GL_STENCIL_BACK_FAIL
            case 0x8802 -> this.stencilBackDepthFail; // GL_STENCIL_BACK_PASS_DEPTH_FAIL
            case 0x8803 -> this.stencilBackPass; // GL_STENCIL_BACK_PASS_DEPTH_PASS
            case 0x8CA3 -> this.stencilBackRef; // GL_STENCIL_BACK_REF
            case 0x8CA4 -> this.stencilBackFuncMask; // GL_STENCIL_BACK_VALUE_MASK
            case 0x8CA5 -> this.stencilBackWriteMask; // GL_STENCIL_BACK_WRITEMASK
            case 0x0BF0 -> this.logicOp; // GL_LOGIC_OP_MODE
            case 0x0B91 -> this.clearStencil; // GL_STENCIL_CLEAR_VALUE
            case 0x0B72 -> this.depthMask ? 1 : 0; // GL_DEPTH_WRITEMASK
            case 0x80AB -> this.sampleCoverageInvert ? 1 : 0; // GL_SAMPLE_COVERAGE_INVERT
            case 0x0B26 -> this.lineStippleFactor; // GL_LINE_STIPPLE_REPEAT
            case 0x0B25 -> this.lineStipplePattern; // GL_LINE_STIPPLE_PATTERN
            case 0x0BC2 -> (int) (GLStateManager.ctx().alphaState.getReference() * (double) Integer.MAX_VALUE); // GL_ALPHA_TEST_REF, fixed point
            case 0x0C01 -> this.shell.framebufferController.drawBuffer(); // GL_DRAW_BUFFER
            case 0x0C02 -> this.shell.framebufferController.readBuffer(); // GL_READ_BUFFER
            case 0x8919 -> this.shell.resourceStore.boundSampler(this.shell.resourceStore.activeTextureUnit); // GL_SAMPLER_BINDING
            case 0x84E0 -> 0x84C0 + this.shell.resourceStore.activeTextureUnit; // GL_ACTIVE_TEXTURE
            case 0x85B5 -> { // GL_VERTEX_ARRAY_BINDING: the default VAO reports GL name 0
                int bound = this.shell.drawAssembler.boundVertexArray;
                yield bound == GLStateManager.ctx().defaultVAO ? 0 : bound;
            }
            case 0x8CA6 -> this.shell.framebufferController.boundFramebufferId(0x8D40); // GL_FRAMEBUFFER_BINDING / GL_DRAW_FRAMEBUFFER_BINDING
            case 0x8CAA -> this.shell.framebufferController.boundFramebufferId(0x8CA8); // GL_READ_FRAMEBUFFER_BINDING
            case 0x8CA7 -> this.shell.framebufferController.boundRenderbuffer; // GL_RENDERBUFFER_BINDING
            case 0x8894 -> org.soutalab.facet.vulkan.NativeGeometryBuffer.boundId(); // GL_ARRAY_BUFFER_BINDING
            case 0x8895 -> this.shell.resourceStore.boundBuffers.getOrDefault(0x8893, 0); // GL_ELEMENT_ARRAY_BUFFER_BINDING
            case 0x88ED -> this.shell.resourceStore.boundBuffers.getOrDefault(0x88EB, 0); // GL_PIXEL_PACK_BUFFER_BINDING
            case 0x88EF -> this.shell.resourceStore.boundBuffers.getOrDefault(0x88EC, 0); // GL_PIXEL_UNPACK_BUFFER_BINDING
            case 0x8F36 -> this.shell.resourceStore.boundBuffers.getOrDefault(0x8F36, 0); // GL_COPY_READ_BUFFER_BINDING
            case 0x8F37 -> this.shell.resourceStore.boundBuffers.getOrDefault(0x8F37, 0); // GL_COPY_WRITE_BUFFER_BINDING
            case 0x8A28 -> this.shell.resourceStore.boundBuffers.getOrDefault(0x8A11, 0); // GL_UNIFORM_BUFFER_BINDING
            case 0x90D6 -> this.shell.resourceStore.boundBuffers.getOrDefault(0x90D2, 0); // GL_SHADER_STORAGE_BUFFER_BINDING
            case 0x0BA2 -> this.viewport[0]; // GL_VIEWPORT
            case 0x0C10 -> this.scissor[0]; // GL_SCISSOR_BOX
            case 0x0C23 -> this.colorMask[0] ? 1 : 0; // GL_COLOR_WRITEMASK
            case 0x0B22, 0x846E -> roundToInt(org.soutalab.facet.vulkan.GlDeviceLimits.lineWidthMin()); // GL_LINE_WIDTH_RANGE
            case 0x0B12, 0x846D -> roundToInt(org.soutalab.facet.vulkan.GlDeviceLimits.pointSizeRangeMin()); // GL_POINT_SIZE_RANGE
            case 0x0B70 -> roundToInt((float) this.depthRange[0]); // GL_DEPTH_RANGE
            case 0x8005 -> colorToInt(this.blendColor[0]); // GL_BLEND_COLOR
            case 0x0C22 -> colorToInt(this.clearColor[0]); // GL_COLOR_CLEAR_VALUE
            // The texture binding family answers from the resource store's per-(unit, target)
            // binding record: a texture bound to a non-2D target stays bound to that target
            // while the unit's other targets are rebound, so each pname reads its own target's
            // slot. Until this family landed here, the GLSM fallback for every non-2D target
            // (and this entrance's own 2D answer) read the blanket 0 below even though the
            // bind had been recorded (S7 glGet inventory, 2026-12-09; the F1 residual of q-0959).
            case 0x8068 -> textureBinding(0x0DE0); // GL_TEXTURE_BINDING_1D <- GL_TEXTURE_1D
            case 0x8069 -> textureBinding(0x0DE1); // GL_TEXTURE_BINDING_2D <- GL_TEXTURE_2D
            case 0x806A -> textureBinding(0x806F); // GL_TEXTURE_BINDING_3D <- GL_TEXTURE_3D
            case 0x8514 -> textureBinding(0x8513); // GL_TEXTURE_BINDING_CUBE_MAP <- GL_TEXTURE_CUBE_MAP
            case 0x8C1C -> textureBinding(0x8C18); // GL_TEXTURE_BINDING_1D_ARRAY <- GL_TEXTURE_1D_ARRAY
            case 0x8C1D -> textureBinding(0x8C1A); // GL_TEXTURE_BINDING_2D_ARRAY <- GL_TEXTURE_2D_ARRAY
            case 0x84F6 -> textureBinding(0x84F5); // GL_TEXTURE_BINDING_RECTANGLE <- GL_TEXTURE_RECTANGLE
            case 0x8C2C -> textureBinding(0x8C2A); // GL_TEXTURE_BINDING_BUFFER <- GL_TEXTURE_BUFFER
            case 0x9101 -> textureBinding(0x9100); // GL_TEXTURE_BINDING_2D_MULTISAMPLE
            case 0x9105 -> textureBinding(0x9102); // GL_TEXTURE_BINDING_2D_MULTISAMPLE_ARRAY
            case 0x900A -> textureBinding(0x9009); // GL_TEXTURE_BINDING_CUBE_MAP_ARRAY
            default -> 0;
        };
    }

    /**
     * The pixel-store family answers from this tracker's own record, with GL's initial
     * values where nothing was recorded (the two alignments start at 4, the rest at 0).
     * Null for a pname outside the family.
     */
    private Integer pixelStoreAnswer(int pname) {
        switch (pname) {
            case 0x0CF0, 0x0CF1, 0x0CF2, 0x0CF3, 0x0CF4, 0x0CF5, 0x806D, 0x806E,
                 0x0D00, 0x0D01, 0x0D02, 0x0D03, 0x0D04, 0x0D05, 0x806B, 0x806C:
                // One primitive probe on a recorded hit: the ledger's
                // default return value is Integer.MIN_VALUE, which no valid
                // family value can be (see the field), so only that one
                // answer needs containsKey to tell absence - which answers
                // GL's initial, 4 for the alignments, 0 otherwise - from a
                // recorded sentinel if a future writer ever stores one. A
                // recorded value equal to the initial answers the same
                // either way.
                int recorded = this.pixelStore.get(pname);
                if (recorded != Integer.MIN_VALUE || this.pixelStore.containsKey(pname)) {
                    return Integer.valueOf(recorded);
                }
                return Integer.valueOf(pname == 0x0CF5 || pname == 0x0D05 ? 4 : 0);
            default:
                return null;
        }
    }

    /** The texture bound to {@code target} on the active unit, from the resource store's binding record. */
    private int textureBinding(int target) {
        return this.shell.resourceStore.boundTextures.getOrDefault(
                textureKey(this.shell.resourceStore.activeTextureUnit, target), 0);
    }

    public void getInteger(int pname, IntBuffer params) {
        final int pos = params.position();
        final int remaining = params.remaining();
        switch (pname) {
            case GL_VIEWPORT:
                for (int i = 0; i < 4 && i < remaining; i++) params.put(pos + i, this.viewport[i]);
                return;
            case 0x0C10: // GL_SCISSOR_BOX
                for (int i = 0; i < 4 && i < remaining; i++) params.put(pos + i, this.scissor[i]);
                return;
            case 0x0C23: // GL_COLOR_WRITEMASK
                for (int i = 0; i < 4 && i < remaining; i++) params.put(pos + i, this.colorMask[i] ? 1 : 0);
                return;
            case 0x0B40: // GL_POLYGON_MODE: both faces
                if (remaining >= 1) params.put(pos, this.polygonMode);
                if (remaining >= 2) params.put(pos + 1, this.polygonModeBack);
                return;
            case 0x0D3A: // GL_MAX_VIEWPORT_DIMS
                if (remaining >= 1) params.put(pos, org.soutalab.facet.vulkan.GlDeviceLimits.maxViewportWidth());
                if (remaining >= 2) params.put(pos + 1, org.soutalab.facet.vulkan.GlDeviceLimits.maxViewportHeight());
                return;
            case 0x0B12, 0x846D: // GL_POINT_SIZE_RANGE / GL_ALIASED_POINT_SIZE_RANGE
                if (remaining >= 1) params.put(pos, roundToInt(org.soutalab.facet.vulkan.GlDeviceLimits.pointSizeRangeMin()));
                if (remaining >= 2) params.put(pos + 1, roundToInt(org.soutalab.facet.vulkan.GlDeviceLimits.pointSizeRangeMax()));
                return;
            case 0x0B22, 0x846E: // GL_LINE_WIDTH_RANGE / GL_ALIASED_LINE_WIDTH_RANGE
                if (remaining >= 1) params.put(pos, roundToInt(org.soutalab.facet.vulkan.GlDeviceLimits.lineWidthMin()));
                if (remaining >= 2) params.put(pos + 1, roundToInt(org.soutalab.facet.vulkan.GlDeviceLimits.lineWidthMax()));
                return;
            case 0x0B70: // GL_DEPTH_RANGE
                if (remaining >= 1) params.put(pos, roundToInt((float) this.depthRange[0]));
                if (remaining >= 2) params.put(pos + 1, roundToInt((float) this.depthRange[1]));
                return;
            case 0x8005: // GL_BLEND_COLOR
                for (int i = 0; i < 4 && i < remaining; i++) params.put(pos + i, colorToInt(this.blendColor[i]));
                return;
            case 0x0C22: // GL_COLOR_CLEAR_VALUE
                for (int i = 0; i < 4 && i < remaining; i++) params.put(pos + i, colorToInt(this.clearColor[i]));
                return;
            default:
                if (remaining >= 1) params.put(pos, getInteger(pname));
        }
    }

    private static int roundToInt(float value) {
        if (Float.isNaN(value)) return 0;
        final int magnitude = (int) Math.floor(Math.abs(value) + 0.5f);
        return value < 0.0f ? -magnitude : magnitude;
    }

    private static int colorToInt(float value) {
        return (int) (value * (double) Integer.MAX_VALUE);
    }

    public int getIntegerIndexed(int pname, int index) {
        int compute = org.soutalab.facet.vulkan.GlComputeLimits.answer(pname, index);
        if (compute != Integer.MIN_VALUE) return compute;
        if (pname == GL_BLEND || pname == GL_SCISSOR_TEST) {
            return isEnabledIndexed(pname, index) ? 1 : 0;
        }
        if (pname == 0x8A28) { // GL_UNIFORM_BUFFER_BINDING
            return this.shell.resourceStore.getIndexedBufferBinding(0x8A11, index);
        }
        if (pname == 0x90D6) { // GL_SHADER_STORAGE_BUFFER_BINDING
            return this.shell.resourceStore.getIndexedBufferBinding(0x90D2, index);
        }
        return getInteger(pname);
    }

    public long getInteger64Indexed(int pname, int index) {
        return getIntegerIndexed(pname, index);
    }

    public float getFloat(int pname) {
        // The state-backed scalar answers read the tracked values; the point-size and
        // line-width range families answer from the published device limits (GlDeviceLimits),
        // the same supply the capture router reads - the scalar form of a range answers its
        // first component. A pname this tracker does not hold still answers 0.0f rather than
        // inventing a value.
        Integer pixelStore = pixelStoreAnswer(pname);
        if (pixelStore != null) {
            return pixelStore.floatValue();
        }
        return switch (pname) {
            case 0x0B21 -> this.lineWidth; // GL_LINE_WIDTH
            case 0x0B11 -> this.pointSize; // GL_POINT_SIZE
            case 0x0B12, 0x846D -> org.soutalab.facet.vulkan.GlDeviceLimits.pointSizeRangeMin();
            case 0x0B13 -> org.soutalab.facet.vulkan.GlDeviceLimits.pointSizeGranularity();
            case 0x0B22, 0x846E -> org.soutalab.facet.vulkan.GlDeviceLimits.lineWidthMin();
            case 0x0B72 -> this.depthMask ? 1.0f : 0.0f; // GL_DEPTH_WRITEMASK
            case 0x0B91 -> (float) this.clearStencil; // GL_STENCIL_CLEAR_VALUE
            case 0x0BC2 -> GLStateManager.ctx().alphaState.getReference(); // GL_ALPHA_TEST_REF
            case 0x8038 -> this.polygonOffsetFactor; // GL_POLYGON_OFFSET_FACTOR
            case 0x2A00 -> this.polygonOffsetUnits; // GL_POLYGON_OFFSET_UNITS
            case 0x0B73 -> (float) this.clearDepth; // GL_DEPTH_CLEAR_VALUE
            case 0x80AA -> this.sampleCoverageValue; // GL_SAMPLE_COVERAGE_VALUE
            case 0x0B26 -> (float) this.lineStippleFactor; // GL_LINE_STIPPLE_REPEAT
            case 0x0B25 -> (float) this.lineStipplePattern; // GL_LINE_STIPPLE_PATTERN
            default -> 0.0f;
        };
    }

    public void getFloat(int pname, FloatBuffer params) {
        if (pname == 0x0D3A) { // GL_MAX_VIEWPORT_DIMS: a two-component answer.
            if (params.remaining() >= 1) {
                params.put(params.position(), org.soutalab.facet.vulkan.GlDeviceLimits.maxViewportWidth());
            }
            if (params.remaining() >= 2) {
                params.put(params.position() + 1, org.soutalab.facet.vulkan.GlDeviceLimits.maxViewportHeight());
            }
            return;
        }
        if (pname == 0x0B12 || pname == 0x846D) { // GL_POINT_SIZE_RANGE / GL_ALIASED_POINT_SIZE_RANGE: a two-component answer.
            if (params.remaining() >= 1) {
                params.put(params.position(), org.soutalab.facet.vulkan.GlDeviceLimits.pointSizeRangeMin());
            }
            if (params.remaining() >= 2) {
                params.put(params.position() + 1, org.soutalab.facet.vulkan.GlDeviceLimits.pointSizeRangeMax());
            }
            return;
        }
        if (pname == 0x0B22 || pname == 0x846E) { // GL_LINE_WIDTH_RANGE / GL_ALIASED_LINE_WIDTH_RANGE: a two-component answer.
            if (params.remaining() >= 1) {
                params.put(params.position(), org.soutalab.facet.vulkan.GlDeviceLimits.lineWidthMin());
            }
            if (params.remaining() >= 2) {
                params.put(params.position() + 1, org.soutalab.facet.vulkan.GlDeviceLimits.lineWidthMax());
            }
            return;
        }
        if (pname == 0x0B70) { // GL_DEPTH_RANGE: a two-component answer.
            if (params.remaining() >= 1) {
                params.put(params.position(), (float) this.depthRange[0]);
            }
            if (params.remaining() >= 2) {
                params.put(params.position() + 1, (float) this.depthRange[1]);
            }
            return;
        }
        if (pname == 0x8005) { // GL_BLEND_COLOR: a four-component answer.
            for (int i = 0; i < 4 && i < params.remaining(); i++) {
                params.put(params.position() + i, this.blendColor[i]);
            }
            return;
        }
        if (pname == 0x0C22) { // GL_COLOR_CLEAR_VALUE: a four-component answer.
            for (int i = 0; i < 4 && i < params.remaining(); i++) {
                params.put(params.position() + i, this.clearColor[i]);
            }
            return;
        }
        if (params.hasRemaining()) {
            params.put(params.position(), getFloat(pname));
        }
    }

    public boolean getBoolean(int pname) {
        // Capability pnames answer from the tracked enables; the one boolean state
        // value this tracker holds answers from its field. Pixel-store pnames answer
        // from their ledger. Everything else keeps the capability answer rather than
        // inventing one.
        Integer pixelStore = pixelStoreAnswer(pname);
        if (pixelStore != null) {
            return pixelStore != 0;
        }
        if (pname == 0x0B72) { // GL_DEPTH_WRITEMASK
            return this.depthMask;
        }
        if (pname == 0x80AB) { // GL_SAMPLE_COVERAGE_INVERT
            return this.sampleCoverageInvert;
        }
        if (pname == 0x0B26) { // GL_LINE_STIPPLE_REPEAT
            return this.lineStippleFactor != 0;
        }
        if (pname == 0x0B25) { // GL_LINE_STIPPLE_PATTERN
            return this.lineStipplePattern != 0;
        }
        return this.enabledCaps.contains(pname);
    }

    public void getBoolean(int pname, ByteBuffer params) {
        if (params.hasRemaining()) {
            params.put(params.position(), (byte) (getBoolean(pname) ? 1 : 0));
        }
    }

    public String getString(int pname) {
        // The version answers read the one context terms, like every other surface: this
        // tracker used to tell its own story here ("4.6 (Compatibility Profile)
        // Mesa-compatible" / "4.60") beside the terms' version string, which was the last
        // surface still disagreeing with the single source (GL45 advertising disposition,
        // 2026-11-30). Its measured consumers tolerate the one story: RenderSystem's
        // maxGlslVersion only gates a >= 130 check, its GLES and clip-distance probes read
        // only the "OpenGL ES " prefix, and the program binary cache keys simply re-key.
        return switch (pname) {
            case GL_VENDOR -> "Facet";
            case GL_RENDERER -> "Facet Vulkan (direct-GL converter)";
            case GL_VERSION -> org.soutalab.facet.glcompat.capture.GlContextTerms.versionString();
            case GL_SHADING_LANGUAGE_VERSION ->
                    org.soutalab.facet.glcompat.capture.GlContextTerms.current().glslVersionString();
            case GL_EXTENSIONS ->
                    org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.advertisedExtensionsString();
            default -> "";
        };
    }

    public String getStringi(int name, int index) {
        if (name != GL_EXTENSIONS) {
            return "";
        }
        java.util.List<String> extensions =
                org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.advertisedExtensions();
        return index >= 0 && index < extensions.size() ? extensions.get(index) : "";
    }

    private int errorFlag = GL_NO_ERROR;

    /**
     * Records an error the way GL keeps one: the first unread error is the one
     * glGetError reports, and an error recorded while one is pending does not
     * replace it. Until this slot existed the entrance answered GL_NO_ERROR
     * unconditionally, so a recorded error had nowhere to live (C-10).
     */
    public void recordError(int error) {
        if (this.errorFlag == GL_NO_ERROR) {
            this.errorFlag = error;
        }
    }

    public int getError() {
        // GL's read-and-clear: reporting the recorded error consumes it, which is
        // what the drain loops that poll glGetError until GL_NO_ERROR rely on.
        int error = this.errorFlag;
        this.errorFlag = GL_NO_ERROR;
        return error;
    }

    // -- sync objects ---------------------------------------------------------------------

    public long fenceSync(int condition, int flags) {
        // GL accepts exactly one condition, GL_SYNC_GPU_COMMANDS_COMPLETE, and no
        // flags: anything else generates GL_INVALID_ENUM (condition) or
        // GL_INVALID_VALUE (flags) and returns NULL, minting no sync object.
        // This seat minted a live sync for any garbage, which glIsSync then
        // answered true for and waits reported signaled.
        if (condition != GL_SYNC_GPU_COMMANDS_COMPLETE) {
            recordError(0x0500); // GL_INVALID_ENUM
            return 0L;
        }
        if (flags != 0) {
            recordError(0x0501); // GL_INVALID_VALUE
            return 0L;
        }
        // Sync ids come from the one shared window (GlsmNameLedger): this tracker used to
        // run a private counter from 1, so its fences shared numbers with the capture
        // entry's syncs while the existence answers (glIsSync, SEM_IS_OBJECT) consulted
        // only the ledger's set - a fence could be deleted by another path's glDeleteSync
        // and its own glIsSync answer depended on another path's traffic.
        return org.soutalab.facet.vulkan.GlsmNameLedger.current().newSync();
    }

    public int clientWaitSync(long sync, int flags, long timeout) {
        // The converter's submissions are frame-ordered on one queue; a fence a mod waits on is
        // reported signaled rather than stalling the render thread on a proxy object.
        return GL_ALREADY_SIGNALED;
    }

    public void deleteSync(long sync) {
        org.soutalab.facet.vulkan.GlsmNameLedger.current().removeSync(sync);
    }

    public void waitSync(long sync, int flags, long timeout) {
    }

    public int getSynci(long sync, int pname, IntBuffer length) {
        // Answered from the same model as the rest of the sync family: fences are minted
        // names (GlsmNameLedger) whose waits report GL_ALREADY_SIGNALED, so a status
        // query reads GL_SIGNALED and the condition is the only one fenceSync accepts.
        // This seat used to throw UnsupportedOperationException at the caller (#439).
        if (length != null && length.remaining() > 0) {
            length.put(length.position(), 1);
        }
        return switch (pname) {
            case GL_OBJECT_TYPE -> GL_SYNC_FENCE;
            case GL_SYNC_CONDITION -> GL_SYNC_GPU_COMMANDS_COMPLETE;
            case GL_SYNC_STATUS -> GL_SIGNALED;
            default -> 0; // GL_SYNC_FLAGS (no flags were set) and unknown pnames
        };
    }

    // -- query objects ------------------------------------------------------------------
    // Query objects are named and answered here but never executed: the converter has
    // no occlusion/timer query path to the sink. Begin/end and counter calls are counted
    // refusals (UNSUPPORTED_FEATURE, #439) where this family used to throw at the mod.
    // The value answers follow the sync objects' precedent above (a fence with no GPU
    // backing reports itself signaled): a result is always available - nothing is ever
    // in flight - and a samples-passed result is the minimal positive value, because
    // the draws between begin and end really were submitted; a zero would tell a
    // culling caller that everything it drew was invisible. Timer results read 0,
    // the no-measurement answer a profiler degrades on gracefully.

    private static final int GL_QUERY_RESULT = 0x8866;
    private static final int GL_QUERY_RESULT_AVAILABLE = 0x8867;
    private static final int GL_QUERY_RESULT_NO_WAIT = 0x9194;
    private static final int GL_SAMPLES_PASSED = 0x8914;
    private static final int GL_ANY_SAMPLES_PASSED = 0x8C2F;
    private static final int GL_ANY_SAMPLES_PASSED_CONSERVATIVE = 0x8D6A;

    private static final int GL_OBJECT_TYPE = 0x9112;
    private static final int GL_SYNC_CONDITION = 0x9113;
    private static final int GL_SYNC_STATUS = 0x9114;
    private static final int GL_SYNC_FENCE = 0x9116;
    private static final int GL_SYNC_GPU_COMMANDS_COMPLETE = 0x9117;
    private static final int GL_SIGNALED = 0x9119;

    private int nextQuery = 1;
    /** Live query ids -> the target recorded at beginQuery/queryCounter (0 = never begun). */
    // Primitive ledger, same shape as pixelStore above: query ids grow past the
    // Integer cache, so every boxed put/get paid two allocations per query-object
    // dispatch. Absence and a recorded 0 answer identically in queryObjectValue
    // (getOrDefault(id, 0)), so no sentinel work is needed; isQuery keeps its
    // containsKey read, which is what distinguishes a live id holding 0.
    private final Int2IntOpenHashMap queryTargets = new Int2IntOpenHashMap();

    public int genQuery() {
        int id = this.nextQuery++;
        this.queryTargets.put(id, 0);
        return id;
    }

    public void genQueries(IntBuffer ids) {
        int position = ids.position();
        int remaining = ids.remaining();
        for (int i = 0; i < remaining; i++) {
            ids.put(position + i, genQuery());
        }
    }

    public void deleteQuery(int id) {
        this.queryTargets.remove(id);
    }

    public boolean isQuery(int id) {
        return this.queryTargets.containsKey(id);
    }

    public void beginQuery(int target, int id) {
        // Lenient about a name this tracker never minted (the backend records no GL
        // errors): the begin still gives the id its target, as a generated name's would.
        this.queryTargets.put(id, target);
        DirectGlRefusalCensus.note(UNSUPPORTED_FEATURE,
                "beginQuery target=0x" + Integer.toHexString(target) + " id=" + id
                        + " (query objects are not executed)");
    }

    public void endQuery(int target) {
        DirectGlRefusalCensus.note(UNSUPPORTED_FEATURE,
                "endQuery target=0x" + Integer.toHexString(target)
                        + " (query objects are not executed)");
    }

    public void queryCounter(int id, int target) {
        this.queryTargets.put(id, target);
        DirectGlRefusalCensus.note(UNSUPPORTED_FEATURE,
                "queryCounter target=0x" + Integer.toHexString(target) + " id=" + id
                        + " (query objects are not executed)");
    }

    /** The one value source behind every glGetQueryObject* form. */
    public long queryObjectValue(int id, int pname) {
        if (pname == GL_QUERY_RESULT_AVAILABLE) {
            return 1;
        }
        if (pname == GL_QUERY_RESULT || pname == GL_QUERY_RESULT_NO_WAIT) {
            int target = this.queryTargets.getOrDefault(id, 0);
            return target == GL_SAMPLES_PASSED || target == GL_ANY_SAMPLES_PASSED
                    || target == GL_ANY_SAMPLES_PASSED_CONSERVATIVE ? 1 : 0;
        }
        return 0;
    }

    public void memoryBarrier(int barriers) {
        // The barrier is the guest's own ordering request, not a draw: it goes to the sink,
        // which records the translated memory barrier into the frame's command buffer.
        // Draw-to-draw ordering the guest never asked for stays the sink's own business
        // (its transitions), exactly as before.
        DirectGlVulkanSink sink = this.shell.sink();
        if (sink != null) {
            sink.memoryBarrier(barriers);
        }
    }

    public void lineWidth(float width) {
        if (!(width > 0.0f)) {
            // GL_INVALID_VALUE: a non-positive line width is an error and
            // leaves the recorded width unchanged.
            recordError(0x0501);
            return;
        }
        this.lineWidth = width;
    }

    public void pointSize(float size) {
        if (!(size > 0.0f)) {
            // GL_INVALID_VALUE: a non-positive point size is an error and
            // leaves the recorded size unchanged.
            recordError(0x0501);
            return;
        }
        this.pointSize = size;
    }

    public void logicOp(int opcode) {
        // The sixteen logic ops are the contiguous GL_CLEAR..GL_SET block;
        // anything else is GL_INVALID_ENUM and leaves the recorded op
        // untouched, rather than being answered back by GL_LOGIC_OP_MODE
        // and silently mapped to COPY by logicOpVk.
        if (opcode < 0x1500 || opcode > 0x150F) {
            recordError(0x0500); // GL_INVALID_ENUM
            return;
        }
        this.logicOp = opcode;
    }

    public void pixelStorei(int pname, int param) {
        if (PixelStoreState.isKnownPname(pname) && !PixelStoreState.isValidParam(pname, param)) {
            // GL_INVALID_VALUE: an illegal pixel-store value leaves the recorded state unchanged.
            recordError(0x0501);
            return;
        }
        this.pixelStore.put(pname, PixelStoreState.isBooleanPname(pname) ? (param != 0 ? 1 : 0) : param);
    }
}
