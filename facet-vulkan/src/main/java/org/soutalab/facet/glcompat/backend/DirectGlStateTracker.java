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
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.joml.Matrix4f;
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
import org.soutalab.facet.glcompat.stacks.TextureBindingStack;
import org.soutalab.facet.glcompat.states.TextureUnitArray;
import org.soutalab.facet.vulkan.FramebufferBindings;
import org.soutalab.facet.vulkan.FramebufferViewportState;
import org.soutalab.facet.vulkan.GlsmImmediateState;
import org.soutalab.facet.vulkan.NativeRasterState;
import org.soutalab.facet.vulkan.lane2.Lane2ImmediateState;
import org.soutalab.facet.vulkan.lane2.Lane2StateMirror;
import static org.soutalab.facet.glcompat.backend.DirectGlRuntime.*;

/**
 * The fixed-function state domain of the direct-GL converter: the register-sync contract
 * exchange, the fixed-function setters, the generic state queries and the sync objects.
 * Extracted from DirectGlRuntime (split stage 4); the draw assembly and the framebuffer
 * domain read the tracked values through the shell's reference to this tracker.
 */
final class DirectGlStateTracker {

    private final DirectGlRuntime shell;

    // Excursion-exit matrix scratch for syncToRegister: every consumer of these
    // arrays copies out of them (the register's MemorySegment copy, the mirror's
    // and the immediate state's arraycopy), so one pair per tracker replaces a
    // fresh pair per excursion exit.
    private final float[] excursionModelView = new float[16];
    private final float[] excursionProjection = new float[16];

    final Set<Integer> enabledCaps = new HashSet<>();
    final Map<Integer, Set<Integer>> enabledCapsIndexed = new HashMap<>();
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
    // Per-draw-buffer blend factors for buffers beyond 0: the sink builds a single color
    // attachment, so these cannot reach a pipeline yet, but the guest's calls are recorded
    // (and answerable) instead of being silently dropped the way blendFuncSeparatei used
    // to drop every buf != 0.
    final Map<Integer, int[]> blendFuncPerBuffer = new HashMap<>();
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
    int logicOp = 0x1503; // GL_COPY
    final Map<Integer, Integer> pixelStore = new HashMap<>();
    private DirectGlVulkanSink.ExtendedFixedState lastPushedExtendedState;

    DirectGlStateTracker(DirectGlRuntime shell) {
        this.shell = shell;
    }

    // -- register sync (the interface-3 contract exchange) ----------------------

    /** Register -> converter: the excursion starts from Lane 2's truth. */
    public void syncFromRegister(LightStateRegister register) {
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
            glsmTextures.getTextureUnitStates(unit).setEnabled(household.texture2dEnabled(unit));
        }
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
            GLSMMatrices.setModelViewMatrix(new Matrix4f().set(
                    immediate.matrix(Lane2ImmediateState.MATRIX_MODE_MODELVIEW)));
            GLSMMatrices.setProjectionMatrix(new Matrix4f().set(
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
                    GLSMMatrices.setTextureMatrix(unit, new Matrix4f().set(householdMatrix));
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
            int[] scissorBox = raster.scissorBox();
            this.scissorSet = scissorBox != null;
            if (this.scissorSet) {
                System.arraycopy(scissorBox, 0, this.scissor, 0, 4);
            }
            setCap(GL_POLYGON_OFFSET_FILL, raster.polygonOffsetFillEnabled());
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
        } else {
            float[] matrix = new float[16];
            register.currentMatrix(matrix);
            GLSMMatrices.setModelViewMatrix(new Matrix4f().set(matrix));
        }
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
            raster.scissorTest(this.enabledCaps.contains(GL_SCISSOR_TEST));
            raster.polygonOffsetFillEnabled(this.enabledCaps.contains(GL_POLYGON_OFFSET_FILL));
            if (raster.polygonOffsetFactor() != this.polygonOffsetFactor
                    || raster.polygonOffsetUnits() != this.polygonOffsetUnits) {
                raster.polygonOffset(this.polygonOffsetFactor, this.polygonOffsetUnits);
            }
            if (this.scissorSet) {
                int[] box = raster.scissorBox();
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
        }
        register.setKey(stateKey());
        // The register contract is the guest's program, not the converter's current one:
        // an excursion that ends with an FFP generated program bound internally must
        // publish the guest's selection (0 when the guest selected the fixed pipeline),
        // or the Lane 2 boundary gate reads a program the guest never bound and refuses
        // every batch (the self-sustaining refusal cascade of the Colored Lux hunt).
        register.setActiveProgramId(this.shell.programStore.guestProgram);
        Integer bound = this.shell.resourceStore.boundTextures.get(DirectGlStateTracker.textureKey(this.shell.resourceStore.activeTextureUnit, GL_TEXTURE_2D));
        register.setBoundTextureId(bound == null ? 0 : bound);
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
                    float[] outcome = new float[16];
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
                this.frontFaceMode == 0x0901, polygonOffsetFill,
                polygonOffsetFill ? this.polygonOffsetFactor : 0.0f,
                polygonOffsetFill ? this.polygonOffsetUnits : 0.0f,
                this.viewport[0], this.viewport[1], this.viewport[2], this.viewport[3],
                this.enabledCaps.contains(GL_SCISSOR_TEST),
                this.scissor[0], this.scissor[1],
                this.scissorSet ? this.scissor[2] : -1, this.scissorSet ? this.scissor[3] : -1,
                this.lineWidth, (float) this.depthRange[0], (float) this.depthRange[1],
                this.pointSize);
        if (!state.equals(this.lastPushedExtendedState)) {
            this.shell.sink().setExtendedFixedState(state);
            this.lastPushedExtendedState = state;
        }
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

    static int compareOp(int gl) {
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

    static int stencilOp(int gl) {
        return switch (gl) {
            case 0 -> org.lwjgl.vulkan.VK10.VK_STENCIL_OP_ZERO;
            case 0x1E01 -> org.lwjgl.vulkan.VK10.VK_STENCIL_OP_REPLACE;
            case 0x1E02 -> org.lwjgl.vulkan.VK10.VK_STENCIL_OP_INCREMENT_AND_CLAMP;
            case 0x1E03 -> org.lwjgl.vulkan.VK10.VK_STENCIL_OP_DECREMENT_AND_CLAMP;
            case 0x1E04 -> org.lwjgl.vulkan.VK10.VK_STENCIL_OP_INVERT;
            case 0x8507 -> org.lwjgl.vulkan.VK10.VK_STENCIL_OP_INCREMENT_AND_WRAP;
            case 0x8508 -> org.lwjgl.vulkan.VK10.VK_STENCIL_OP_DECREMENT_AND_WRAP;
            default -> org.lwjgl.vulkan.VK10.VK_STENCIL_OP_KEEP;
        };
    }

    static int logicOpVk(int gl) {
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
    }

    public void disable(int cap) {
        this.enabledCaps.remove(cap);
    }

    public void enablei(int cap, int index) {
        this.enabledCapsIndexed.computeIfAbsent(cap, key -> new HashSet<>()).add(index);
        if (index == 0) {
            // Buffer 0 is the one attachment the sink draws: an indexed enable of it
            // is the scalar enable, or the call records a state no draw ever reads
            // (the blendFuncSeparatei buf==0 shape). Index > 0 stays recorded only.
            this.enabledCaps.add(cap);
        }
    }

    public void disablei(int cap, int index) {
        Set<Integer> set = this.enabledCapsIndexed.get(cap);
        if (set != null) {
            set.remove(index);
        }
        if (index == 0) {
            this.enabledCaps.remove(cap);
        }
    }

    public boolean isEnabledIndexed(int cap, int index) {
        Set<Integer> set = this.enabledCapsIndexed.get(cap);
        if (set != null && set.contains(index)) {
            return true;
        }
        // A scalar glEnable seats buffer 0 too, so its indexed query answers from
        // the scalar record; buffers past 0 answer from their own record only.
        return index == 0 && this.enabledCaps.contains(cap);
    }

    public void blendFunc(int sfactor, int dfactor) {
        this.blendSrcRgb = sfactor;
        this.blendDstRgb = dfactor;
        this.blendSrcAlpha = sfactor;
        this.blendDstAlpha = dfactor;
    }

    public void blendFuncSeparate(int srcRGB, int dstRGB, int srcAlpha, int dstAlpha) {
        this.blendSrcRgb = srcRGB;
        this.blendDstRgb = dstRGB;
        this.blendSrcAlpha = srcAlpha;
        this.blendDstAlpha = dstAlpha;
    }

    public void blendFuncSeparatei(int buf, int srcRGB, int dstRGB, int srcAlpha, int dstAlpha) {
        if (buf == 0) {
            blendFuncSeparate(srcRGB, dstRGB, srcAlpha, dstAlpha);
        } else if (buf > 0) {
            // Recorded, not dropped: the sink's single attachment cannot consume a
            // per-buffer factor set yet, but the guest's state survives in the tracker
            // (and answers through blendFuncForBuffer) instead of vanishing.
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

    public void blendEquation(int mode) {
        this.blendEquationRgb = mode;
        this.blendEquationAlpha = mode;
    }

    public void blendEquationSeparate(int modeRGB, int modeAlpha) {
        this.blendEquationRgb = modeRGB;
        this.blendEquationAlpha = modeAlpha;
    }

    public void blendColor(float red, float green, float blue, float alpha) {
        this.blendColor[0] = red;
        this.blendColor[1] = green;
        this.blendColor[2] = blue;
        this.blendColor[3] = alpha;
    }

    public void depthFunc(int func) {
        this.depthFunc = func;
    }

    public void depthMask(boolean flag) {
        this.depthMask = flag;
    }

    public void colorMask(boolean red, boolean green, boolean blue, boolean alpha) {
        this.colorMask[0] = red;
        this.colorMask[1] = green;
        this.colorMask[2] = blue;
        this.colorMask[3] = alpha;
    }

    public void cullFace(int mode) {
        this.cullFaceMode = mode;
    }

    public void frontFace(int mode) {
        this.frontFaceMode = mode;
    }

    public void polygonMode(int face, int mode) {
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
        // The common form addresses both faces (GL_FRONT_AND_BACK semantics).
        this.stencilFunc = func;
        this.stencilRef = ref;
        this.stencilFuncMask = mask;
        this.stencilBackFunc = func;
        this.stencilBackRef = ref;
        this.stencilBackFuncMask = mask;
    }

    public void stencilFuncSeparate(int face, int func, int ref, int mask) {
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
        this.stencilFail = sfail;
        this.stencilDepthFail = dpfail;
        this.stencilPass = dppass;
        this.stencilBackFail = sfail;
        this.stencilBackDepthFail = dpfail;
        this.stencilBackPass = dppass;
    }

    public void stencilOpSeparate(int face, int sfail, int dpfail, int dppass) {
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

    public void stencilMask(int mask) {
        this.stencilWriteMask = mask;
        this.stencilBackWriteMask = mask;
    }

    public void stencilMaskSeparate(int face, int mask) {
        if (face == 0x0405) { // GL_BACK
            this.stencilBackWriteMask = mask;
        } else if (face == 0x0404) { // GL_FRONT
            this.stencilWriteMask = mask;
        } else { // GL_FRONT_AND_BACK
            stencilMask(mask);
        }
    }

    public void viewport(int x, int y, int width, int height) {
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
                Integer recorded = this.pixelStore.get(pname);
                if (recorded != null) {
                    return recorded;
                }
                return Integer.valueOf(pname == 0x0CF5 || pname == 0x0D05 ? 4 : 0);
            default:
                return null;
        }
    }

    /** The texture bound to {@code target} on the active unit, from the resource store's binding record. */
    private int textureBinding(int target) {
        Integer id = this.shell.resourceStore.boundTextures.get(
                textureKey(this.shell.resourceStore.activeTextureUnit, target));
        return id == null ? 0 : id.intValue();
    }

    public void getInteger(int pname, IntBuffer params) {
        if (pname == GL_VIEWPORT) {
            for (int i = 0; i < 4 && params.hasRemaining(); i++) {
                params.put(params.position() + i, this.viewport[i]);
            }
            return;
        }
        if (pname == 0x0D3A) { // GL_MAX_VIEWPORT_DIMS: a two-component answer.
            if (params.remaining() >= 1) {
                params.put(params.position(), org.soutalab.facet.vulkan.GlDeviceLimits.maxViewportWidth());
            }
            if (params.remaining() >= 2) {
                params.put(params.position() + 1, org.soutalab.facet.vulkan.GlDeviceLimits.maxViewportHeight());
            }
            return;
        }
        if (params.hasRemaining()) {
            params.put(params.position(), getInteger(pname));
        }
    }

    public int getIntegerIndexed(int pname, int index) {
        int compute = org.soutalab.facet.vulkan.GlComputeLimits.answer(pname, index);
        return compute != Integer.MIN_VALUE ? compute : getInteger(pname);
    }

    public long getInteger64Indexed(int pname, int index) {
        return getIntegerIndexed(pname, index);
    }

    public float getFloat(int pname) {
        // The state-backed scalar answers read the tracked values; the point-size range
        // family answers from the published device limits (GlDeviceLimits), the same supply
        // the capture router reads - the scalar form of a range answers its first component.
        // A pname this tracker does not hold still answers 0.0f rather than inventing a value.
        return switch (pname) {
            case 0x0B21 -> this.lineWidth; // GL_LINE_WIDTH
            case 0x0B11 -> this.pointSize; // GL_POINT_SIZE
            case 0x0B12, 0x846D -> org.soutalab.facet.vulkan.GlDeviceLimits.pointSizeRangeMin();
            case 0x0B13 -> org.soutalab.facet.vulkan.GlDeviceLimits.pointSizeGranularity();
            case 0x8038 -> this.polygonOffsetFactor; // GL_POLYGON_OFFSET_FACTOR
            case 0x2A00 -> this.polygonOffsetUnits; // GL_POLYGON_OFFSET_UNITS
            case 0x0B73 -> (float) this.clearDepth; // GL_DEPTH_CLEAR_VALUE
            default -> 0.0f;
        };
    }

    public void getFloat(int pname, FloatBuffer params) {
        if (pname == 0x0B12 || pname == 0x846D) { // GL_POINT_SIZE_RANGE / GL_ALIASED_POINT_SIZE_RANGE: a two-component answer.
            if (params.remaining() >= 1) {
                params.put(params.position(), org.soutalab.facet.vulkan.GlDeviceLimits.pointSizeRangeMin());
            }
            if (params.remaining() >= 2) {
                params.put(params.position() + 1, org.soutalab.facet.vulkan.GlDeviceLimits.pointSizeRangeMax());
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
        // value this tracker holds answers from its field. Everything else keeps the
        // capability answer rather than inventing one.
        if (pname == 0x0B72) { // GL_DEPTH_WRITEMASK
            return this.depthMask;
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
            case GL_EXTENSIONS -> "";
            default -> "";
        };
    }

    public String getStringi(int name, int index) {
        return "";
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
    private final Map<Integer, Integer> queryTargets = new HashMap<>();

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
        this.lineWidth = width;
    }

    public void pointSize(float size) {
        this.pointSize = size;
    }

    public void logicOp(int opcode) {
        this.logicOp = opcode;
    }

    public void pixelStorei(int pname, int param) {
        this.pixelStore.put(pname, param);
    }
}
