package org.soutalab.facet.forge.mixin.core.terrain;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.client.renderer.chunk.ChunkRenderDispatcher;
import net.minecraft.client.renderer.culling.ICamera;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.util.ResourceLocation;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.RayTraceResult;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.soutalab.facet.forge.ShadowFrustumCamera;
import org.soutalab.facet.forge.terrain.FacetTerrainDriver;
import org.soutalab.facet.forge.terrain.RenderGlobalDriverHolder;
import org.soutalab.facet.impl.render.entity.EntityGatherer;
import org.soutalab.facet.vulkan.SelectionMatrixDump;

import java.util.List;
import java.util.Set;

// Priority far above the default 1000, as in every mixin class whose body anchors sit in a
// method other mods overwrite: a foreign @Overwrite only spares a body-anchor injection when
// the injector's priority is strictly greater than the priority the overwrite merged with
// (Mixin's merged-priority gate), so the anchors into loadRenderers, renderEntities and
// updateClouds sit high - the mirror image of the low seat the overwriting mixins take.
//
// The anchors live in their own class, apart from RenderGlobalMixin, because priority is a
// class property: RenderGlobalMixin carries RenderGlobal's @Overwrite set and must stay at
// 100, so its anchors were the lowest gate position in the tree. The boundary injections
// (HEAD/RETURN points) stayed with RenderGlobalMixin - the gate exempts them, so moving
// them would have bought nothing but a changed callback order against other mods. The
// shape is pinned by InjectorPriorityContractTest; the per-case reasoning is in
// COMPAT-FP2-INJECTOR-TRIAGE-2026-11-30.
@Mixin(value = RenderGlobal.class, priority = 2000)
public abstract class RenderGlobalAnchorMixin {

    /** How often the renderEntities injection ran; see the note in sodium$renderTileEntities. */
    private int facet$renderEntitiesInjections;

    @Shadow
    @Final
    private Minecraft mc;

    @Shadow
    @Final
    private RenderManager renderManager;

    @WrapMethod(method = {"drawSelectionBox", "func_72731_b"}, require = 1)
    private void facet$observeSelection(EntityPlayer player, RayTraceResult hit, int mode, float partialTicks,
                                        Operation<Void> original) {
        if (!SelectionMatrixDump.enabled() || mode != 0 || hit == null
                || hit.typeOfHit != RayTraceResult.Type.BLOCK) {
            original.call(player, hit, mode, partialTicks);
            return;
        }
        BlockPos pos = hit.getBlockPos();
        if (pos == null) {
            original.call(player, hit, mode, partialTicks);
            return;
        }
        // RenderGlobal offsets the line by the interpolated player position at feet height.
        double x = player.lastTickPosX + (player.posX - player.lastTickPosX) * partialTicks;
        double y = player.lastTickPosY + (player.posY - player.lastTickPosY) * partialTicks;
        double z = player.lastTickPosZ + (player.posZ - player.lastTickPosZ) * partialTicks;
        SelectionMatrixDump.aroundSelection(pos.getX(), pos.getY(), pos.getZ(), x, y, z,
                () -> original.call(player, hit, mode, partialTicks));
    }

    @Shadow
    protected abstract boolean isOutlineActive(Entity entityIn, Entity viewer, ICamera camera);

    @Shadow
    private WorldClient world;

    @Shadow
    @Final
    private Set<TileEntity> setTileEntities;

    /** This RenderGlobal's terrain driver, owned by RenderGlobalMixin; see RenderGlobalDriverHolder. */
    private FacetTerrainDriver facet$driver() {
        return ((RenderGlobalDriverHolder) (Object) this).facet$terrainDriver();
    }

    @Redirect(method = {"loadRenderers", "func_72712_a"}, at = @At(value = "FIELD", target = "Lnet/minecraft/client/settings/GameSettings;field_151451_c:I", ordinal = 1))
    private int nullifyBuiltChunkStorage(GameSettings settings) {
        // Do not allow any resources to be allocated
        return 0;
    }

    /**
     * Vanilla's chunk dispatcher with one render builder instead of ten per core.
     * <p>
     * This renderer builds chunks with its own builder, but {@code RenderGlobal} still constructs and polls the vanilla
     * dispatcher, and its default sizing allocates a {@code RegionRenderCacheBuilder} - about 10 MB of direct buffers -
     * per builder: 61 of them on a six-core machine with a 2 GB heap, ~610 MB allocated and zeroed on the client
     * thread while the world is being joined (JFR, world leg: 137 ms in {@code Unsafe.setMemory} under
     * {@code ChunkRenderDispatcher.<init>}). Nothing ever takes a builder from it here, so one is enough.
     */
    @Redirect(method = {"loadRenderers", "func_72712_a"}, at = @At(value = "NEW",
            target = "()Lnet/minecraft/client/renderer/chunk/ChunkRenderDispatcher;"), require = 1)
    private ChunkRenderDispatcher facet$smallDispatcher() {
        return new ChunkRenderDispatcher(1);
    }

    @Inject(method = {"renderEntities", "func_180446_a"}, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/RenderHelper;func_74519_b()V", shift = At.Shift.AFTER, ordinal = 1), cancellable = true, require = 0)
    public void sodium$renderTileEntities(Entity entity, ICamera camera, float partialTicks, CallbackInfo ci, @Local(ordinal = 0) int pass) {
        // Whether this injection runs at all is an open question in the runtime we target: Cleanroom's Kirino
        // replaces EntityRenderer.renderWorld and calls its own renderEntities, and the only callers of
        // RenderGlobal.renderEntities in the sources are inside the replaced method. One bounded line decides it,
        // because removing a hook on the strength of "it cannot run" is how coverage quietly disappears.
        facet$renderEntitiesInjections++;
        if (facet$renderEntitiesInjections <= 3) {
            System.out.println("[Facet] FACET_RENDERENTITIES pass=" + pass
                    + " calls=" + facet$renderEntitiesInjections);
        }
        // RenderGlobalMixin's facet$isGameRenderGlobal, inlined: only the game's own
        // RenderGlobal drives the renderer (a mod may build one of its own).
        if ((Object) this != Minecraft.getMinecraft().renderGlobal) {
            return;
        }
        org.soutalab.facet.vulkan.FramePassTimings.begin("entBlockEntities");
        facet$driver().renderBlockEntities(camera, partialTicks);
        org.soutalab.facet.vulkan.FramePassTimings.end("entBlockEntities");

        /*
         * Normally, setTileEntities will be empty because we suppress vanilla chunk rendering. However, some mods
         * inject a custom renderer into the set. So we render any TE we find in it.
         * https://github.com/pau101/Fairy-Lights/blob/8a92f770d69be6fa164d24d7a023d828249423bb/src/main/java/com/pau101/fairylights/client/ClientProxy.java#L203
         */
        org.soutalab.facet.vulkan.FramePassTimings.begin("entSetTile");
        synchronized(this.setTileEntities) {
            if (!this.setTileEntities.isEmpty()) {
                TileEntityRendererDispatcher.instance.preDrawBatch();
                for (var te : this.setTileEntities) {
                    if (te.shouldRenderInPass(pass)) {
                        TileEntityRendererDispatcher.instance.render(te, partialTicks, -1);
                        facet$driver().noteMainPassBlockEntityDriven(te);
                    }
                }
                TileEntityRendererDispatcher.instance.drawBatch(pass);
            }
        }
        org.soutalab.facet.vulkan.FramePassTimings.end("entSetTile");

        facet$shadowSupplySweep(partialTicks, pass);

        this.mc.entityRenderer.disableLightmap();
        this.mc.profiler.endSection();
        // Cancelling returns before the method's own RETURN, so the "entities" bracket opened at HEAD would never close
        // and the entity pass would land in the world pass's unnamed remainder.
        org.soutalab.facet.vulkan.FramePassTimings.end("entities");
        ci.cancel();
    }

    /**
     * The shadow supply sweep (R-176 Slice 2, ruling (a)): at the end of the
     * block-entity drive, while the lightmap and both dispatchers' state are
     * still this frame's, drive the block entities inside the shadow frustum
     * that the main drive did not drive, so the pack's shadow window receives
     * their casters. The gate is the ruling's three conditions - an open Lane 2
     * capture (the coordinator's read plus the seated session the windows will
     * consume), a plan whose shadow pass asks for casters, and the frame state
     * fed - and every condition failing is an immediate return, so a pack-less
     * or capture-less pass pays one null check. The drive runs inside the
     * session's sweep bracket (its captures register shadow-only and
     * short-circuit out of the fixed path) and under a matrix push/pop, even
     * though the sweep deliberately rewrites no matrix: the bracket is the
     * ruling's protection against a renderer that does.
     */
    private void facet$shadowSupplySweep(float partialTicks, int pass) {
        org.soutalab.facet.vulkan.pack.Lane2CaptureSession session =
                org.soutalab.facet.vulkan.pack.ShaderPackRuntime.seatCaptureSession();
        if (session == null || !org.soutalab.facet.vulkan.FrameCoordinator.captureActiveAny()) {
            return;
        }
        ShadowFrustumCamera shadowCamera = org.soutalab.facet.forge.ui.ShaderPackAccess.shadowSupplyCameraOrNull();
        if (shadowCamera == null) {
            return;
        }
        session.beginShadowSupplySweep();
        net.minecraft.client.renderer.GlStateManager.pushMatrix();
        try {
            facet$driver().renderShadowSupplyBlockEntities(
                    shadowCamera, partialTicks, pass, this.setTileEntities, session);
        } finally {
            net.minecraft.client.renderer.GlStateManager.popMatrix();
            session.endShadowSupplySweep();
        }
    }

    private final EntityGatherer celeritas$entityGatherer = new EntityGatherer();

    private List<Entity>[] celeritas$collectedEntities;

    /**
     * @author embeddedt
     * @reason reimplement entity render loop because vanilla's relies on the renderInfos list
     */
    @Inject(method = {"renderEntities", "func_180446_a"}, at = @At(value = "FIELD", target = "Lnet/minecraft/client/renderer/RenderGlobal;field_72755_R:Ljava/util/List;", ordinal = 0))
    private void renderEntities(Entity renderViewEntity, ICamera camera, float partialTicks, CallbackInfo ci,
                                @Local(ordinal = 1) List<Entity> outlineEntityList,
                                @Local(ordinal = 2) List<Entity> multipassEntityList,
                                @Local(ordinal = 0) double renderViewX,
                                @Local(ordinal = 1) double renderViewY,
                                @Local(ordinal = 2) double renderViewZ) {
        int pass = net.minecraftforge.client.MinecraftForgeClient.getRenderPass();
        // Cache the expensive chunk-membership walk, not a mod's pass predicate: it is evaluated
        // with Forge's actual pass active, and chunk mutation can invalidate membership within the same tick.
        org.soutalab.facet.vulkan.FramePassTimings.begin("entGather");
        celeritas$collectedEntities = celeritas$entityGatherer.getLoadedEntityList(world, pass);
        org.soutalab.facet.vulkan.FramePassTimings.end("entGather");
        EntityPlayerSP player = this.mc.player;
        BlockPos.MutableBlockPos entityBlockPos = new BlockPos.MutableBlockPos();
        // Apply entity distance scaling
        Entity.setRenderDistanceWeight(MathHelper.clamp((double)this.mc.gameSettings.renderDistanceChunks / 8.0D, 1.0D, 2.5D) * 1);

        // The entity pass' own split, because `entities` is 54-56 % of the p99 frame's excess and the bracket
        // cannot say which of its four parts owns it: the membership gather (tick-gated), the per-entity cull
        // (every entity, every pass), the draw itself (the model replays), and the block entities that the
        // second injection renders inside the same bracket. Each is a different owner and a different fix.
        // The upstream arrival census (item 727) counts the item frames this pass carries before any culling,
        // pass 0 only, so its gathered number is the total every later stage is compared against.
        if (org.soutalab.facet.vulkan.UpstreamArrivalCensus.ENABLED && pass == 0) {
            int facet$gatheredFrames = 0;
            for (Entity facet$listed : celeritas$collectedEntities[pass]) {
                if (facet$listed instanceof net.minecraft.entity.item.EntityItemFrame) {
                    facet$gatheredFrames++;
                }
            }
            org.soutalab.facet.vulkan.UpstreamArrivalCensus.noteGathered(facet$gatheredFrames,
                    this.world == null ? 0L : this.world.getTotalWorldTime());
        }
        FacetTerrainDriver renderer = facet$driver();
        // A new pass' entity drive begins here: the entity shadow supply
        // sweep's driven set starts empty, and this loop's drives fill it
        // before the sweep reads it at the end of the same call.
        renderer.clearMainDrivenEntities();
        org.soutalab.facet.impl.render.entity.EntityShadowBatch facet$shadowBatch =
                org.soutalab.facet.impl.render.entity.EntityShadowBatch.instance();
        facet$shadowBatch.begin();
        org.soutalab.facet.vulkan.FramePassTimings.begin("entCull");
        try {
        for(Entity entity : celeritas$collectedEntities[pass]) {
            boolean facet$isItemFrame = org.soutalab.facet.vulkan.UpstreamArrivalCensus.ENABLED
                    && entity instanceof net.minecraft.entity.item.EntityItemFrame;
            // Do regular vanilla checks for visibility
            if(!this.renderManager.shouldRender(entity, camera, renderViewX, renderViewY, renderViewZ) && !entity.isRidingOrBeingRiddenBy(player)) {
                if (facet$isItemFrame) {
                    org.soutalab.facet.vulkan.UpstreamArrivalCensus.noteCullShould();
                }
                continue;
            }

            // Check if any corners of the bounding box are in a visible subchunk
            if(!renderer.isEntityVisible(entity)) {
                if (facet$isItemFrame) {
                    org.soutalab.facet.vulkan.UpstreamArrivalCensus.noteCullVisible();
                }
                continue;
            }

            boolean isSleeping = renderViewEntity instanceof EntityLivingBase && ((EntityLivingBase) renderViewEntity).isPlayerSleeping();

            if ((entity != renderViewEntity || this.mc.gameSettings.thirdPersonView != 0 || isSleeping)
                    && (entity.posY < 0.0D || entity.posY >= 256.0D || this.world.isBlockLoaded(entityBlockPos.setPos(entity))))
            {
                if (facet$isItemFrame) {
                    org.soutalab.facet.vulkan.UpstreamArrivalCensus.noteDispatch();
                }
                org.soutalab.facet.vulkan.FramePassTimings.beginUnclassified("entDraw");
                facet$shadowBatch.setTopLevelEntity(entity);
                try {
                    this.renderManager.renderEntityStatic(entity, partialTicks, false);
                } finally {
                    facet$shadowBatch.setTopLevelEntity(null);
                }
                renderer.noteMainPassEntityDriven(entity);
                org.soutalab.facet.vulkan.FramePassTimings.endUnclassified("entDraw");

                if (this.isOutlineActive(entity, renderViewEntity, camera))
                {
                    outlineEntityList.add(entity);
                }

                if (this.renderManager.isRenderMultipass(entity)) {
                    multipassEntityList.add(entity);
                }
            } else if (facet$isItemFrame) {
                org.soutalab.facet.vulkan.UpstreamArrivalCensus.noteCullGate();
            }
        }
        } finally {
            facet$shadowBatch.flush();
        }
        org.soutalab.facet.vulkan.FramePassTimings.end("entCull");
        facet$shadowSupplyEntitySweep(partialTicks, pass, renderViewX, renderViewY, renderViewZ);
    }

    /**
     * The entity shadow supply sweep (R-176 Slice 3, ruling (f)): at the end
     * of the entity drive, while both dispatchers' state is still this
     * frame's, drive the entities the shadow camera finds renderable that
     * the main drive did not drive, so the pack's shadow window receives
     * their casters. The gate is the block-entity sweep's own three
     * conditions, with the plan condition narrowed to the shadow pass'
     * entity directive, and every condition failing is an immediate return.
     * The verdict the sweep re-checks is the main drive's own, re-based on
     * the shadow camera: the subchunk visibility walk (which only knows the
     * main frustum) is replaced by the render manager's shouldRender against
     * the shadow frustum, the riding bypass and the world-bounds sanity are
     * kept, and the first-person exclusion is lifted - the view entity casts
     * a shadow too, and the main drive never drove it in first person, so
     * driving it here is a supply, not a second drive. The drive appends
     * nothing to the outline or multipass lists. The whole drive runs inside
     * the session's sweep bracket and under a matrix push/pop, exactly as
     * the block-entity sweep's seat does.
     */
    private void facet$shadowSupplyEntitySweep(float partialTicks, int pass,
                                               double renderViewX, double renderViewY,
                                               double renderViewZ) {
        org.soutalab.facet.vulkan.pack.Lane2CaptureSession session =
                org.soutalab.facet.vulkan.pack.ShaderPackRuntime.seatCaptureSession();
        if (session == null || !org.soutalab.facet.vulkan.FrameCoordinator.captureActiveAny()) {
            return;
        }
        ShadowFrustumCamera shadowCamera = org.soutalab.facet.forge.ui.ShaderPackAccess.shadowEntitySupplyCameraOrNull();
        if (shadowCamera == null) {
            return;
        }
        if (celeritas$collectedEntities == null || celeritas$collectedEntities[pass] == null) {
            return;
        }
        EntityPlayerSP player = this.mc.player;
        BlockPos.MutableBlockPos entityBlockPos = new BlockPos.MutableBlockPos();
        session.beginShadowSupplySweep();
        net.minecraft.client.renderer.GlStateManager.pushMatrix();
        try {
            facet$driver().renderShadowSupplyEntities(celeritas$collectedEntities[pass], session,
                    entity -> shadowCamera.isEntityWithinSupplyDistance(entity, partialTicks)
                            && (this.renderManager.shouldRender(entity, shadowCamera,
                                renderViewX, renderViewY, renderViewZ)
                                || entity.isRidingOrBeingRiddenBy(player))
                            && (entity.posY >= 0.0D && entity.posY < 256.0D
                            && this.world.isBlockLoaded(entityBlockPos.setPos(entity))),
                    entity -> this.renderManager.renderEntityStatic(entity, partialTicks, false));
        } finally {
            net.minecraft.client.renderer.GlStateManager.popMatrix();
            session.endShadowSupplySweep();
        }
    }

    // The following two redirects force light updates to trigger chunk updates and not check vanilla's chunk renderer
    // flags
    @Redirect(method = {"updateClouds", "func_72734_e"}, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/chunk/ChunkRenderDispatcher;hasNoFreeRenderBuilders()Z"))
    private boolean alwaysHaveBuilders(ChunkRenderDispatcher instance) {
        return false;
    }

    @Redirect(method = {"updateClouds", "func_72734_e"}, at = @At(value = "INVOKE", target = "Ljava/util/Set;isEmpty()Z", ordinal = 1))
    private boolean alwaysHaveNoTasks(Set instance) {
        return true;
    }

    // -- renderSky sub-stage brackets (render-stage subdivision, EXE-08) ---------
    // The sky section bracket (RenderGlobalMixin, HEAD/RETURN) classifies every
    // sky draw as SKY, but pack sky programs branch on the sub-stage through the
    // renderStage uniform - the sunset glow, the sun, the moon, the stars and the
    // void are separate MC_RENDER_STAGE_* values the compiler's define table
    // already carries. These brackets open the matching FramePassTimings
    // sub-section around each vanilla sub-draw, so the Lane 2 capture seat reads
    // the sub-stage of the draw being submitted. The anchors are the sub-draws
    // themselves, counted in the order vanilla's renderSky (func_174976_a) body
    // issues them - read from the decompiled body, not from the MCP names:
    //   Tessellator draw (func_78381_a): 0 = sunset fan, 1 = sun, 2 = moon,
    //     3 = the void's black box;
    //   GlStateManager callList (func_179148_o): 0 = dome, 1 = stars,
    //     2 = the void's below-horizon list, 3 = the horizon plane (tail);
    //   VertexBuffer drawArrays (func_177358_a, the useVBOs path): 0 = dome,
    //     1 = stars, 2 = the void's below-horizon buffer (the tail has no VBO
    //     form - vanilla always calls the list there);
    //   TextureManager bindTexture (func_110577_a): 0 = sun, 1 = moon phases;
    //   GlStateManager shadeModel (func_179103_j): 0 = the GL_SMOOTH (7425) the
    //     sunset fan block opens with - the fan's own draw closes the bracket,
    //     so the bracket opens only inside the sunrise/sunset-colours block.
    // Each pair wraps exactly one draw call (or, for the textured quads, the
    // bind-to-draw span, inside which nothing else submits), so a sub-draw that
    // does not happen - no sunset colours, no star brightness - opens nothing
    // and can leak nothing. The dome and the horizon plane deliberately carry
    // no bracket: they are the plain SKY stage. All require = 0, like the sky
    // bracket itself: a foreign renderSky replacement that moves the anchors
    // loses the subdivision, never the frame.

    @Inject(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GlStateManager;func_179103_j(I)V", ordinal = 0), require = 0)
    private void facet$skySunsetBegin(float partialTicks, int pass, CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("skySunset");
    }

    @Inject(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/Tessellator;func_78381_a()V", ordinal = 0, shift = At.Shift.AFTER), require = 0)
    private void facet$skySunsetEnd(float partialTicks, int pass, CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("skySunset");
    }

    @Inject(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/texture/TextureManager;func_110577_a(Lnet/minecraft/util/ResourceLocation;)V", ordinal = 0, shift = At.Shift.AFTER), require = 0)
    private void facet$skySunBegin(float partialTicks, int pass, CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("skySun");
    }

    @Inject(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/Tessellator;func_78381_a()V", ordinal = 1, shift = At.Shift.AFTER), require = 0)
    private void facet$skySunEnd(float partialTicks, int pass, CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("skySun");
    }

    // -- Custom Sky celestial bind substitution (issue #429 §7 / D5) ----------
    // The two bindTexture anchors above are the sun (ordinal 0) and moon
    // phases (ordinal 1) binds themselves - the skySun/skyMoon brackets open
    // on these exact calls, so substituting the bind argument here keeps the
    // substitution inside the sub-stage bracket (timing and actual bind stay
    // aligned). Only the bind argument changes: draw shape, rotation and
    // blending are untouched, and dimensions without a pack override bind the
    // vanilla texture unchanged. require = 0, like the brackets: a foreign
    // renderSky replacement that moves the anchors loses the substitution,
    // never the frame.

    @WrapOperation(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/texture/TextureManager;func_110577_a(Lnet/minecraft/util/ResourceLocation;)V", ordinal = 0), require = 0)
    private void facet$skySunTexture(TextureManager instance, ResourceLocation location, Operation<Void> original) {
        original.call(instance,
                org.soutalab.facet.forge.mcpatcher.FacetCustomSky.sunTexture(this.world, location));
    }

    @WrapOperation(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/texture/TextureManager;func_110577_a(Lnet/minecraft/util/ResourceLocation;)V", ordinal = 1), require = 0)
    private void facet$skyMoonTexture(TextureManager instance, ResourceLocation location, Operation<Void> original) {
        original.call(instance,
                org.soutalab.facet.forge.mcpatcher.FacetCustomSky.moonTexture(this.world, location));
    }

    @Inject(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/texture/TextureManager;func_110577_a(Lnet/minecraft/util/ResourceLocation;)V", ordinal = 1, shift = At.Shift.AFTER), require = 0)
    private void facet$skyMoonBegin(float partialTicks, int pass, CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("skyMoon");
    }

    @Inject(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/Tessellator;func_78381_a()V", ordinal = 2, shift = At.Shift.AFTER), require = 0)
    private void facet$skyMoonEnd(float partialTicks, int pass, CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("skyMoon");
    }

    @Inject(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GlStateManager;func_179148_o(I)V", ordinal = 1), require = 0)
    private void facet$skyStarsListBegin(float partialTicks, int pass, CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("skyStars");
    }

    @Inject(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GlStateManager;func_179148_o(I)V", ordinal = 1, shift = At.Shift.AFTER), require = 0)
    private void facet$skyStarsListEnd(float partialTicks, int pass, CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("skyStars");
    }

    @Inject(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/vertex/VertexBuffer;func_177358_a(I)V", ordinal = 1), require = 0)
    private void facet$skyStarsVboBegin(float partialTicks, int pass, CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("skyStars");
    }

    @Inject(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/vertex/VertexBuffer;func_177358_a(I)V", ordinal = 1, shift = At.Shift.AFTER), require = 0)
    private void facet$skyStarsVboEnd(float partialTicks, int pass, CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("skyStars");
    }

    @Inject(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GlStateManager;func_179148_o(I)V", ordinal = 2), require = 0)
    private void facet$skyVoidListBegin(float partialTicks, int pass, CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("skyVoid");
    }

    @Inject(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GlStateManager;func_179148_o(I)V", ordinal = 2, shift = At.Shift.AFTER), require = 0)
    private void facet$skyVoidListEnd(float partialTicks, int pass, CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("skyVoid");
    }

    @Inject(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/vertex/VertexBuffer;func_177358_a(I)V", ordinal = 2), require = 0)
    private void facet$skyVoidVboBegin(float partialTicks, int pass, CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("skyVoid");
    }

    @Inject(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/vertex/VertexBuffer;func_177358_a(I)V", ordinal = 2, shift = At.Shift.AFTER), require = 0)
    private void facet$skyVoidVboEnd(float partialTicks, int pass, CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("skyVoid");
    }

    @Inject(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/Tessellator;func_78381_a()V", ordinal = 3), require = 0)
    private void facet$skyVoidBoxBegin(float partialTicks, int pass, CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("skyVoid");
    }

    @Inject(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/Tessellator;func_78381_a()V", ordinal = 3, shift = At.Shift.AFTER), require = 0)
    private void facet$skyVoidBoxEnd(float partialTicks, int pass, CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("skyVoid");
    }

    // -- Custom Sky (issue #429 §7 / D5) --------------------------------------
    // Drawn right after vanilla's sky dome, sunset fan, and the -90 deg Y rotation
    // (GlStateManager.rotate ordinal 3), immediately before the celestial body
    // rotation for sun/moon. Vanilla stars are suppressed in dimensions that have
    // active custom sky layers by zeroing the star brightness read in renderSky.

    @Inject(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GlStateManager;func_179114_b(FFFF)V", ordinal = 3, shift = At.Shift.AFTER), require = 0)
    private void facet$renderCustomSky(float partialTicks, int pass, CallbackInfo info) {
        org.soutalab.facet.forge.mcpatcher.FacetCustomSky.renderSky(this.mc, this.world, partialTicks);
    }

    @Redirect(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/WorldClient;func_72880_h(F)F"), require = 0)
    private float facet$suppressStarsWhenCustomSkyActive(WorldClient worldClient, float partialTicks) {
        if (org.soutalab.facet.forge.mcpatcher.FacetCustomSky.hasSkyLayers(worldClient)) {
            return 0.0F;
        }
        return worldClient.getStarBrightness(partialTicks);
    }

    // -- Pack gbuffers_skybasic horizon/lower sky enclosure --------------------
    // Vanilla 1.12.2 renderSky draws only the upper sky plane (glSkyList / skyVBO at y=+16)
    // when playerY >= world.getHorizon() (and the tail glSkyList2 call is a no-op when useVBOs
    // is enabled, leaving the horizon band between y=+16 and distant terrain uncovered).
    // Shader packs that shade the sky in gbuffers_skybasic rather than deferred (e.g. BSL with
    // SKY_DEFERRED off and ALPHA_BLEND=0) encode sqrt(GetSkyColor) into colortex0 and square it
    // in deferred1; uncovered horizon pixels retain the raw vanilla fogColor clear and blow out
    // into a stark white horizon band. Emitting the four horizon walls and lower cap right before
    // the upper sky dome (under the exact same GL state, depthMask=false, sky colour, and plain
    // SKY stage) ensures gbuffers_skybasic covers the full horizon and below-horizon sky without
    // affecting vanilla rendering or terrain depth prepass.

    @Inject(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GlStateManager;func_179148_o(I)V", ordinal = 0), require = 0)
    private void facet$packSkyHorizonListBackdrop(float partialTicks, int pass, CallbackInfo info) {
        facet$drawPackSkyHorizonEnclosure();
    }

    @Inject(method = "func_174976_a(FI)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/vertex/VertexBuffer;func_177358_a(I)V", ordinal = 0), require = 0)
    private void facet$packSkyHorizonVboBackdrop(float partialTicks, int pass, CallbackInfo info) {
        facet$drawPackSkyHorizonEnclosure();
    }

    private static void facet$drawPackSkyHorizonEnclosure() {
        if (!org.soutalab.facet.vulkan.pack.ShaderPackRuntime.builtInPackActive()) {
            return;
        }
        final double s = 24.0D;
        net.minecraft.client.renderer.GlStateManager.disableCull();
        net.minecraft.client.renderer.Tessellator tessellator =
                net.minecraft.client.renderer.Tessellator.getInstance();
        net.minecraft.client.renderer.BufferBuilder buffer = tessellator.getBuffer();
        buffer.begin(org.lwjgl.opengl.GL11.GL_QUADS,
                net.minecraft.client.renderer.vertex.DefaultVertexFormats.POSITION);
        // +X wall
        buffer.pos(s, s, -s).endVertex();
        buffer.pos(s, -s, -s).endVertex();
        buffer.pos(s, -s, s).endVertex();
        buffer.pos(s, s, s).endVertex();
        // -X wall
        buffer.pos(-s, s, s).endVertex();
        buffer.pos(-s, -s, s).endVertex();
        buffer.pos(-s, -s, -s).endVertex();
        buffer.pos(-s, s, -s).endVertex();
        // +Z wall
        buffer.pos(s, s, s).endVertex();
        buffer.pos(s, -s, s).endVertex();
        buffer.pos(-s, -s, s).endVertex();
        buffer.pos(-s, s, s).endVertex();
        // -Z wall
        buffer.pos(-s, s, -s).endVertex();
        buffer.pos(-s, -s, -s).endVertex();
        buffer.pos(s, -s, -s).endVertex();
        buffer.pos(s, s, -s).endVertex();
        // Bottom cap (-Y)
        buffer.pos(-s, -s, -s).endVertex();
        buffer.pos(-s, -s, s).endVertex();
        buffer.pos(s, -s, s).endVertex();
        buffer.pos(s, -s, -s).endVertex();
        tessellator.draw();
        net.minecraft.client.renderer.GlStateManager.enableCull();
    }
}
