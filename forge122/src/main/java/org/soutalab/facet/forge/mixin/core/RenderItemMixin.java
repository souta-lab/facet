package org.soutalab.facet.forge.mixin.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.RenderItem;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.WorldVertexBufferUploader;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.renderer.vertex.VertexFormat;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumFacing;
import net.minecraftforge.common.ForgeModContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Item mesh cache, ported from Angelica's RenderItem optimization (PR1034, LGPL-3.0): a finished
 * {@code func_191967_a(model, color, stack)} draw is, for almost every item, the identical sequence
 * of {@code begin(QUADS, ITEM)} -> {@code renderQuads(...)} -> {@code draw()} calls on the shared
 * tessellator. That work depends on (model geometry, color) - not on the frame - so the per-segment
 * vertex bytes are emitted once through the genuine code path into a scratch builder, stored, and
 * replayed later as {@code begin/addVertexData/draw} calls. Draw order, applied state, and every
 * refusal path stay byte-identical to the uncached path; only the quad-emitting loop is skipped.
 * <p>
 * Not cached, the inputs that genuinely vary per call: a stack-tinted render ({@code color == -1 &&
 * !stack.isEmpty()}) on a model with tinted quads (the bytes are then per-stack), an empty/null-stack
 * render at {@code color == -1} (its tint resolution is not a real stack's, so caching it would poison
 * the model for every later real stack), and a model whose quads carry lighting data outside the ITEM
 * format - Forge's light-gatherer path handles those and keeps handling them here.
 * <p>
 * Audit fixes:
 * <ul>
 * <li>B01: the scratch {@code BufferBuilder} is closed with {@code finishDrawing()} before upload,
 * exactly as {@code Tessellator.draw()} does it, and the stored bytes are read from the resulting
 * [0, used) range. Previously {@code WorldVertexBufferUploader.draw()} was invoked without
 * {@code finishDrawing()} and {@code reset()} restored only {@code vertexCount}, so the saved array
 * was the whole scratch capacity (32768 ints for a 168-int cube) and a hit re-emitted thousands of
 * garbage vertices.</li>
 * <li>B02: the replay applies {@code renderLitItem}'s post-loop cleanup ({@code hasLighting} ->
 * lightmap restore + {@code enableLighting}) in a {@code finally}, so a hit leaves the same outgoing
 * lighting state as a miss - including on an exception.</li>
 * <li>#3313: a replay never reaches {@code renderQuads}, the only per-draw path that marks a sprite
 * active for the {@code animateOnlyVisibleTextures} gate, so item-only animated sprites ticked once
 * and froze. Each plan now remembers its model's distinct animated sprites and marks them active on
 * every replay; static plans store the shared empty array and pay nothing.</li>
 * <li>B14: the negative set and the tint memo are bounded like the positive cache; all three plus the
 * plans are cleared from RenderItem's own reload callback (a reload replaces every model instance they
 * key on; the resource manager's identity never changes across one, so no per-call check can see it). A cached plan also
 * re-verifies all seven of the model's quad lists (size + first/last-quad identity) on every hit, so a model
 * whose {@code getQuads} output mutates invalidates instead of replaying stale bytes; repeated
 * invalidation demotes the key to uncacheable.</li>
 * </ul>
 */
@Mixin(RenderItem.class)
public abstract class RenderItemMixin {
    /**
     * {@code EnumFacing.values()} returns a fresh clone of the six-element array on every call, and this mixin walks
     * all six faces in three hot paths (the item plan builder, the tint probe and the plan cache's fallback). The JFR
     * allocation pass measured {@code EnumFacing.values} as 13% of the sampled allocation pressure. The clone buys
     * nothing here: the array is only iterated so its elements are copied out, and the six constants are immutable.
     */
    private static final net.minecraft.util.EnumFacing[] FACET_FACINGS =
            net.minecraft.util.EnumFacing.values();

    /**
     * {@code -Dfacet.itemMeshCache=false} disables the interception entirely - the control leg for picture
     * comparisons.
     */
    private static final boolean ITEM_MESH_CACHE = facet$itemMeshCacheEnabled(
            System.getProperty("facet.itemMeshCache"),
            org.soutalab.facet.core.FacetDebugFlags.probeString("facet.itemMeshCache"));

    /**
     * Pure parse for {@link #ITEM_MESH_CACHE}: the direct {@code -Dfacet.itemMeshCache}
     * property wins over the {@code -Dfacet.debug.probes} token. This key was previously
     * read only through {@code FacetDebugFlags.probeString}, which searches the probes
     * token list and never the direct property, so the documented
     * {@code -Dfacet.itemMeshCache=false} kill switch was silently ignored and the
     * item mesh cache interception could not be turned off for a control leg. The key
     * is now registered in {@code FacetDebugFlags.REGISTERED_PROPERTIES} and read
     * directly here, following the particleCache precedent; the probes-token spelling
     * stays as a fallback so existing leg args keep working. The value resolves
     * through the shared {@code DebugProps} grammar with an on default: {@code false}
     * (any case, ASCII-padded) and {@code 0} disable, while absent,
     * {@code true}/{@code 1} and unrecognised values leave the cache on exactly as
     * before. Pure; {@code @Unique} and private per the mixin visibility contract,
     * so the contract test drives it by reflection.
     */
    @Unique
    private static boolean facet$itemMeshCacheEnabled(String directValue, String probeValue) {
        return org.soutalab.facet.core.DebugProps.parse(directValue != null ? directValue : probeValue, true);
    }

    private static final int ITEM_MESH_CACHE_CAP = 256;
    /**
     * Probe failures tolerated before the key is demoted to uncacheable: a model mutating its quads
     * per draw would otherwise rebuild its plan every frame.
     */
    private static final int ITEM_MESH_INVALIDATIONS = 4;

    /** Fast path for untinted (color == -1) models, avoiding ItemMeshKey allocation on 99% of item draws. */
    private final java.util.IdentityHashMap<IBakedModel, Plan> facet$untintedItemMeshes =
            new java.util.IdentityHashMap<>(64);
    private static BufferBuilder facet$scratchBuffer;
    private static final WorldVertexBufferUploader FACET_UPLOADER = new WorldVertexBufferUploader();
    /** model+color-keyed plans; render-thread confined, like every other per-draw structure here. */
    private final Map<ItemMeshKey, Plan> facet$itemMeshes =
            new java.util.LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<ItemMeshKey, Plan> eldest) {
                    return size() > ITEM_MESH_CACHE_CAP;
                }
            };
    /**
     * (model,color) pairs the plan cannot cover - equality semantics, like the cache itself, and the
     * same bound. LinkedHashMap-as-set so the eldest unprofitable key evicts instead of growing
     * without limit.
     */
    private final Map<ItemMeshKey, Boolean> facet$uncacheableMeshes =
            new java.util.LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<ItemMeshKey, Boolean> eldest) {
                    return size() > ITEM_MESH_CACHE_CAP;
                }
            };
    /**
     * Per-model tinted check memo: the quad scan is identical work for every draw of the model.
     * Bounded with the rest and dies with the same epoch - a resource reload replaces the models it
     * keyes on.
     */
    private final Map<IBakedModel, Boolean> facet$tintedModels =
            new java.util.LinkedHashMap<IBakedModel, Boolean>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<IBakedModel, Boolean> eldest) {
                    return size() > ITEM_MESH_CACHE_CAP;
                }
            };
    /**
     * Reusable lookup probe for the tinted path: set to the draw's (model, color) before the
     * map lookups so a hit allocates no key at all. It is never stored in a map - insertions
     * allocate their own key through {@link #facet$storedItemMeshKey}. Render-thread confined,
     * like the caches it probes.
     */
    private final ItemMeshKey facet$itemMeshProbe = new ItemMeshKey(null, 0);
    /** Probe failures per key, for demotion; bounded with the rest. */
    private final Map<ItemMeshKey, Integer> facet$probeFailures =
            new java.util.LinkedHashMap<ItemMeshKey, Integer>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<ItemMeshKey, Integer> eldest) {
                    return size() > ITEM_MESH_CACHE_CAP;
                }
            };
    /**
     * The resource-manager instance the caches were last cleared for. This identity check fires exactly
     * once - the first draw - and cannot see a reload: vanilla creates the resource manager once, in
     * Minecraft's constructor, and {@code refreshResources} reloads through that same instance. The
     * reload clearing lives in {@link #facet$clearItemMeshCachesOnReload} instead: RenderItem is itself
     * a registered reload listener, and its callback runs at the point where the models these caches key
     * on have just been replaced.
     */
    private Object facet$resourceEpoch;
    private long facet$itemMeshHits, facet$itemMeshMisses, facet$itemMeshInvalidations;
    /** Empty answers reported, bounded: see {@link #facet$buildPlan}. */
    private int facet$itemMeshEmpty;
    /** Whether the plan just built was empty because the model answered no quads; see the miss branch. */
    private boolean facet$planWasEmpty;

    /** Drops every entry of the five item-mesh caches: their keys name model instances a reload replaced. */
    private void facet$clearItemMeshCaches() {
        this.facet$untintedItemMeshes.clear();
        this.facet$itemMeshes.clear();
        this.facet$uncacheableMeshes.clear();
        this.facet$tintedModels.clear();
        this.facet$probeFailures.clear();
    }

    /**
     * A resource reload replaces every model instance these caches key on (ModelManager rebuilds its
     * registry in its own callback, which is registered before RenderItem's), so the caches empty here -
     * the one point guaranteed to run on every reload, on the client thread, before the next draw. The
     * entries would not draw wrong without this - the keys are model identities and a hit re-probes the
     * model - but they would sit as stale geometry until each cache's cap evicted them, which is the leak
     * the epoch comment once claimed this check prevented.
     */
    @Inject(method = "func_110549_a", at = @At("RETURN"), require = 0)
    private void facet$clearItemMeshCachesOnReload(net.minecraft.client.resources.IResourceManager manager,
                                                     CallbackInfo info) {
        facet$clearItemMeshCaches();
        org.soutalab.facet.forge.gui.GuiItemBakeController.INSTANCE.onResourceReload();
    }

    /**
     * Issue #429 (Polydium Candidate 1): per-item GUI bake cache entry at
     * {@code RenderItem.renderItemModelIntoGUI} ({@code func_191962_a}). Default OFF; when OFF
     * or when no GPU {@code BakeSeat} is wired, returns immediately on the first branch with zero
     * overhead. On HIT, blits the baked 2D atlas cell, marks animated sprites active, and cancels
     * the vanilla GUI draw.
     */
    @Inject(method = { "func_191962_a", "renderItemModelIntoGUI" }, at = @At("HEAD"), cancellable = true, require = 0)
    private void facet$guiItemBakeHead(ItemStack stack, int x, int y, IBakedModel bakedmodel, CallbackInfo info) {
        // #2844 seat 1: piggyback animated/glint detection on the actual GUI item
        // draw. HudCacheController ignores this outside an active HOTBAR element,
        // so inventory/screen draws cannot change HUD classification.
        org.soutalab.facet.forge.hud.HudCacheController.INSTANCE.noteGuiItemDraw(stack, bakedmodel);
        if (org.soutalab.facet.forge.gui.GuiItemBakeController.INSTANCE
                .onRenderItemModelIntoGuiHead(stack, x, y, bakedmodel)) {
            info.cancel();
        }
    }

    @Inject(method = { "func_191962_a", "renderItemModelIntoGUI" }, at = @At("RETURN"), require = 0)
    private void facet$guiItemBakeReturn(ItemStack stack, int x, int y, IBakedModel bakedmodel, CallbackInfo info) {
        org.soutalab.facet.forge.gui.GuiItemBakeController.INSTANCE
                .onRenderItemModelIntoGuiReturn(x, y);
    }

    @Shadow
    public abstract void renderQuads(BufferBuilder renderer, List<BakedQuad> quads, int color, ItemStack stack);

    @Inject(method = "func_191967_a", at = @At("HEAD"), cancellable = true, require = 0)
    private void facet$cachedItemModel(IBakedModel model, int color, ItemStack stack, CallbackInfo info) {
        if (!ITEM_MESH_CACHE || model == null) {
            return;
        }
        if (color == -1 && (stack == null || stack.isEmpty())) {
            // Direct-caller empty/null draw: plans key on (model, colour) only and the tint refusal
            // below is gated on a non-empty stack, so building here would cache the empty stack's
            // tint resolution and replay it for every later real stack (and a null stack NPEd in
            // facet$buildPlan). Take the vanilla path before touching any cache state, so nothing
            // is built, replayed or demoted and a following real stack keeps its tint refusal.
            return;
        }
        Object manager = Minecraft.getMinecraft().getResourceManager();
        if (manager != this.facet$resourceEpoch) {
            this.facet$resourceEpoch = manager;
            facet$clearItemMeshCaches();
        }
        if (color == -1) {
            Plan untinted = this.facet$untintedItemMeshes.get(model);
            if (untinted != null) {
                if (facet$probe(model, untinted)) {
                    if (!facet$stillEmits(untinted, color, stack)) {
                        facet$dropPlan(model, color);
                        return;
                    }
                    facet$replay(untinted, stack, color);
                    this.facet$itemMeshHits++;
                    info.cancel();
                    return;
                }
                this.facet$untintedItemMeshes.remove(model);
            }
        }
        ItemMeshKey key = this.facet$itemMeshProbe.facet$set(model, color);
        Plan plan = this.facet$itemMeshes.get(key);
        if (plan != null) {
            if (facet$probe(model, plan)) {
                if (!facet$stillEmits(plan, color, stack)) {
                    facet$dropPlan(model, color);
                    return;
                }
                facet$replay(plan, stack, color);
                this.facet$itemMeshHits++;
                info.cancel();
                return;
            }
            // Geometry changed under the same model instance: drop the plan and demote when it
            // keeps happening, rather than replaying bytes built from quads that no longer exist.
            this.facet$itemMeshes.remove(key);
            this.facet$itemMeshInvalidations++;
            Integer failures = this.facet$probeFailures.get(key);
            int count = failures == null ? 1 : failures.intValue() + 1;
            if (count >= ITEM_MESH_INVALIDATIONS) {
                this.facet$probeFailures.remove(key);
                this.facet$uncacheableMeshes.put(facet$storedItemMeshKey(model, color), Boolean.TRUE);
            } else {
                this.facet$probeFailures.put(facet$storedItemMeshKey(model, color), Integer.valueOf(count));
            }
        }
        if (this.facet$uncacheableMeshes.containsKey(key)) {
            return;
        }
        this.facet$planWasEmpty = false;
        plan = this.facet$buildPlan(model, color, stack);
        if (plan == null) {
            if (!this.facet$planWasEmpty) {
                // A reason that is a property of the model (a light-carrying format, a stack-tinted quad) stays
                // uncacheable, because it will be the same reason next frame.
                this.facet$uncacheableMeshes.put(facet$storedItemMeshKey(model, color), Boolean.TRUE);
            }
            return;
        }
        if (color == -1) {
            if (this.facet$untintedItemMeshes.size() >= ITEM_MESH_CACHE_CAP) {
                this.facet$untintedItemMeshes.clear();
            }
            this.facet$untintedItemMeshes.put(model, plan);
        }
        this.facet$itemMeshes.put(facet$storedItemMeshKey(model, color), plan);
        this.facet$itemMeshMisses++;
        if ((this.facet$itemMeshMisses == 1 || this.facet$itemMeshMisses % 200 == 0
                || this.facet$itemMeshInvalidations > 0) && org.soutalab.facet.vulkan.PeriodicLog.enabled()) {
            System.out.println("[Facet] FACET_ITEM_MESH misses=" + this.facet$itemMeshMisses
                    + " hits=" + this.facet$itemMeshHits + " entries=" + this.facet$itemMeshes.size()
                    + " uncacheable=" + this.facet$uncacheableMeshes.size()
                    + " invalidations=" + this.facet$itemMeshInvalidations);
        }
        info.cancel();
    }

    /**
     * The mutation probe: on a hit, every quad list the plan was built from is re-read and compared with the
     * stamp the build recorded - size plus first- and last-quad identity, for the six faces and the null
     * face. That is seven {@code getQuads} calls, exactly the seven the uncached path runs on every draw;
     * what the cache still saves is the emission, not the asking.
     * <p>
     * The probe used to cover two of the seven lists - the null face and UP (DP-28). That was a hole by
     * construction, not by bad luck: per-face answers are independent in the {@code IBakedModel} contract,
     * so a model whose external state changes only another face's answer kept matching on both probed lists
     * and replayed the first stack's bytes for every later one. The CreativeCore models in the creative
     * inventory were the earlier, null/UP-shaped instance of the same hole: {@code
     * CreativeBakedModel.getBlockQuads} returns an empty list for every null-face query by construction (it
     * answers per {@code EnumFacing}), so the null-face half of the old probe matched on every stack. A
     * dynamic model that rotates or rebuilds its quads changes a size or an end identity almost always,
     * and a false negative only costs a rebuilt plan.
     */
    private static boolean facet$probe(IBakedModel model, Plan plan) {
        if (model.getClass() == net.minecraft.client.renderer.block.model.SimpleBakedModel.class) {
            return true;
        }
        for (int i = 0; i < 7; i++) {
            List<BakedQuad> quads = model.getQuads((IBlockState) null,
                    i < FACET_FACINGS.length ? FACET_FACINGS[i] : null, 0L);
            if (quads.size() != plan.probeCounts[i]) {
                return false;
            }
            if ((quads.isEmpty() ? null : quads.get(0)) != plan.probeFirst[i]) {
                return false;
            }
            if ((quads.isEmpty() ? null : quads.get(quads.size() - 1)) != plan.probeLast[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether the genuine path would still write the plan's colours: its first quad is emitted again and compared
     * (see {@link org.soutalab.facet.forge.gui.ItemMeshEmissionCheck}).
     */
    private boolean facet$stillEmits(Plan plan, int color, ItemStack stack) {
        BufferBuilder scratch = facet$scratch();
        this.renderQuads(scratch, plan.firstQuad, color, stack);
        scratch.finishDrawing();
        return org.soutalab.facet.forge.gui.ItemMeshEmissionCheck.matches(scratch, plan.segments[0].verts);
    }

    /** Forgets a plan whose colours no longer hold; the current draw takes the original path and a later one rebuilds. */
    private void facet$dropPlan(IBakedModel model, int color) {
        if (color == -1) {
            this.facet$untintedItemMeshes.remove(model);
        }
        this.facet$itemMeshes.remove(this.facet$itemMeshProbe.facet$set(model, color));
    }

    /** Records the seven lists' probe stamps: indices 0-5 are {@code FACET_FACINGS} in order, 6 is the null face. */
    private static void facet$captureProbe(IBakedModel model, BakedQuad[] first, BakedQuad[] last,
            int[] counts) {
        for (int i = 0; i < 7; i++) {
            List<BakedQuad> quads = model.getQuads((IBlockState) null,
                    i < FACET_FACINGS.length ? FACET_FACINGS[i] : null, 0L);
            counts[i] = quads.size();
            first[i] = quads.isEmpty() ? null : quads.get(0);
            last[i] = quads.isEmpty() ? null : quads.get(quads.size() - 1);
        }
    }

    /**
     * Records an empty answer - the model answered no quads on any face for this draw - and returns the
     * {@code null} both build branches answer with. An empty answer is a property of the stack that was
     * drawn, not of the model (a shared model whose quads follow the stack it last saw answers empty for
     * one stack and full for the next), so the caller leaves the key uncached and does not demote it:
     * the next draw asks the model again, through the original code.
     *
     * @return always {@code null}, so a call site can {@code return} it directly
     */
    private Plan facet$emptyAnswer(IBakedModel model, int color) {
        this.facet$planWasEmpty = true;
        if (this.facet$itemMeshEmpty < 16) {
            this.facet$itemMeshEmpty++;
            System.out.println("[Facet] FACET_ITEM_MESH_EMPTY colour=0x" + Integer.toHexString(color)
                    + " model=" + model + " (no quads on any face: not cached, the next draw asks again)");
        }
        return null;
    }

    /**
     * Builds the plan by emitting the first draw through the exact code the original would have run - the vanilla
     * loop when emissive items are off, a faithful copy of {@code ForgeHooksClient.renderLitItem}'s segmentation
     * when they are on - while emitting into a scratch builder per segment so the bytes can be stored.
     *
     * @return {@code null} when the draw cannot be cached (stack-tinted quads, lighting-carrying formats, or a model
     *         that answers no quads at all right now) - the caller then marks the key uncacheable and leaves the draw to
     *         the original code, which is the only path that can see a model change its mind later
     */
    private Plan facet$buildPlan(IBakedModel model, int color, ItemStack stack) {
        boolean stackColored = color == -1 && !stack.isEmpty();
        if (stackColored && facet$modelHasTintedQuads(model)) {
            return null;
        }
        // #3313: the animated sprites this plan must keep ticking on replay, collected from the
        // same seven lists the plan is built from. Miss path only; hits just mark them.
        net.minecraft.client.renderer.texture.TextureAtlasSprite[] animatedSprites =
                org.soutalab.facet.forge.gui.ItemMeshAnimatedSprites.collect(model);
        // The probe records what the hit path re-verifies: every list the plan is built from, all seven.
        BakedQuad[] probeFirst = new BakedQuad[7];
        BakedQuad[] probeLast = new BakedQuad[7];
        int[] probeCounts = new int[7];
        facet$captureProbe(model, probeFirst, probeLast, probeCounts);
        if (!ForgeModContainer.allowEmissiveItems) {
            BufferBuilder scratch = facet$scratch();
            for (EnumFacing enumfacing : FACET_FACINGS) {
                this.renderQuads(scratch, model.getQuads((IBlockState) null, enumfacing, 0L), color, stack);
            }
            this.renderQuads(scratch, model.getQuads((IBlockState) null, (EnumFacing) null, 0L), color, stack);
            // Tessellator.draw()'s contract, applied to the scratch builder: finishDrawing freezes the
            // used range before the uploader runs and before the bytes are read out of the same range.
            scratch.finishDrawing();
            int[] data = facet$bytes(scratch);
            FACET_UPLOADER.draw(scratch);
            if (data.length == 0) {
                // No quads on any face: the same empty answer the emissive branch below refuses to
                // cache. Caching it here made one stack's empty answer "this model draws nothing"
                // for every later draw of the model - the CreativeCore shape, whose quads are a
                // function of the stack it last saw - and the probe cannot clear it, because the
                // probe reads the same stack-less answer the build did.
                return facet$emptyAnswer(model, color);
            }
            return new Plan(new Segment[] {
                    new Segment(data, false, 0, 0, false, false) }, false, probeFirst, probeLast, probeCounts,
                    animatedSprites);
        }
        List<BakedQuad> allquads = new ArrayList<>();
        for (EnumFacing enumfacing : FACET_FACINGS) {
            allquads.addAll(model.getQuads((IBlockState) null, enumfacing, 0L));
        }
        allquads.addAll(model.getQuads((IBlockState) null, (EnumFacing) null, 0L));
        if (allquads.isEmpty()) {
            return facet$emptyAnswer(model, color);
        }
        VertexFormat itemFormat = DefaultVertexFormats.ITEM;
        for (BakedQuad quad : allquads) {
            if (quad.getFormat() != itemFormat && facet$quadHasLightElement(quad)) {
                return null;
            }
        }
        List<Segment> segments = new ArrayList<>();
        List<BakedQuad> run = new ArrayList<>();
        int runBl = 0, runSl = 0;
        boolean runShade = true;
        boolean runLightingDirty = false, runShadingDirty = false, hasLighting = false;
        WorldVertexBufferUploader uploader = FACET_UPLOADER;
        for (int i = 0; i < allquads.size(); i++) {
            BakedQuad quad = allquads.get(i);
            boolean shade = quad.shouldApplyDiffuseLighting();
            // ITEM-format quads gather no lighting - established by the format loop above, so bl/sl stay zero here
            // exactly as they stay zero in the original for this case.
            boolean lightingDirty = runBl != 0 || runSl != 0;
            boolean shadeDirty = shade != runShade;
            if (lightingDirty || shadeDirty) {
                if (i > 0) {
                    segments.add(facet$emitSegment(run, color, stack, runBl, runSl, runShade,
                            runLightingDirty && (hasLighting || run.size() < i), runShadingDirty, uploader));
                }
                runBl = 0;
                runSl = 0;
                runShade = shade;
                runLightingDirty = lightingDirty;
                runShadingDirty = shadeDirty;
                hasLighting = runBl > 0 || runSl > 0 || !runShade;
            }
            run.add(quad);
        }
        segments.add(facet$emitSegment(run, color, stack, runBl, runSl, runShade,
                runLightingDirty && (hasLighting || run.size() < allquads.size()), runShadingDirty, uploader));
        if (hasLighting) {
            OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit,
                    OpenGlHelper.lastBrightnessX, OpenGlHelper.lastBrightnessY);
            GlStateManager.enableLighting();
        }
        return new Plan(segments.toArray(new Segment[0]), hasLighting, probeFirst, probeLast, probeCounts,
                animatedSprites);
    }

    /**
     * One segment's emission for the miss path: the same {@code begin/renderQuads/draw} the original's
     * {@code drawSegment} performs, plus the shade and lighting state changes, recorded for the replay.
     */
    private Segment facet$emitSegment(List<BakedQuad> run, int color, ItemStack stack, int bl, int sl,
                                        boolean shade, boolean updateLighting, boolean updateShading,
                                        WorldVertexBufferUploader uploader) {
        BufferBuilder scratch = facet$scratch();
        float lastBl = OpenGlHelper.lastBrightnessX;
        float lastSl = OpenGlHelper.lastBrightnessY;
        if (updateShading) {
            if (shade) {
                GlStateManager.enableLighting();
            } else {
                GlStateManager.disableLighting();
            }
        }
        if (updateLighting) {
            OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, Math.max(bl, lastBl), Math.max(sl, lastSl));
        }
        this.renderQuads(scratch, run, color, stack);
        // B01: finishDrawing before the uploader is the contract Tessellator.draw() applies to the shared
        // builder - without it the stored range was the buffer's capacity instead of its used range.
        scratch.finishDrawing();
        int[] data = facet$bytes(scratch);
        uploader.draw(scratch);
        // #1545: restore through setLightmapTextureCoords, not a direct field write. A direct write
        // updates only the vanilla static pair, so the max pair supplied above stays resident in the
        // backend funnel pair and the GLSM mirror (the LightmapCoordsMixin dual forward is the only
        // synchronisation between the three stores), and a later hand group is stamped from that live
        // residue via CopyReadSide.facet$lightmapForGroup(). Routing the restore through the same call
        // as facet$replay's finally returns all three stores to the entry pair.
        OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, lastBl, lastSl);
        run.clear();
        return new Segment(data, shade, bl, sl, updateShading, updateLighting);
    }

    /**
     * Replays a plan: the identical state calls and bytes for every segment, with the lightmap read live per draw -
     * the part of {@code drawSegment} that genuinely depends on the frame. The post-loop cleanup mirrors
     * {@code renderLitItem}: when the plan recorded lighting, the lightmap coordinates captured at entry are
     * restored and lighting is re-enabled - in a {@code finally}, so a hit (or a throw) leaves the same outgoing
     * state a miss would.
     */
    private void facet$replay(Plan plan, ItemStack stack, int color) {
        // #3313: replay skips renderQuads, so mark the plan's animated sprites active here or
        // the visible-only animation gate never ticks them again after the first draw.
        org.soutalab.facet.forge.gui.ItemMeshAnimatedSprites.markActive(plan.animatedSprites);
        BufferBuilder shared = Tessellator.getInstance().getBuffer();
        float entryBl = OpenGlHelper.lastBrightnessX;
        float entrySl = OpenGlHelper.lastBrightnessY;
        try {
            for (Segment segment : plan.segments) {
                shared.begin(org.lwjgl.opengl.GL11.GL_QUADS, DefaultVertexFormats.ITEM);
                float lastBl = OpenGlHelper.lastBrightnessX;
                float lastSl = OpenGlHelper.lastBrightnessY;
                if (segment.updateShading) {
                    if (segment.shade) {
                        GlStateManager.enableLighting();
                    } else {
                        GlStateManager.disableLighting();
                    }
                }
                if (segment.updateLighting) {
                    OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit,
                            Math.max(segment.blockLight, lastBl), Math.max(segment.skyLight, lastSl));
                }
                shared.addVertexData(segment.verts);
                Tessellator.getInstance().draw();
                if (segment.updateLighting) {
                    OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, lastBl, lastSl);
                }
            }
        } finally {
            if (plan.hasLighting) {
                OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, entryBl, entrySl);
                GlStateManager.enableLighting();
            }
        }
    }

    private static BufferBuilder facet$scratch() {
        BufferBuilder scratch = facet$scratchBuffer;
        if (scratch == null) {
            scratch = new BufferBuilder(1 << 17);
            facet$scratchBuffer = scratch;
        } else {
            scratch.reset();
        }
        scratch.begin(org.lwjgl.opengl.GL11.GL_QUADS, DefaultVertexFormats.ITEM);
        return scratch;
    }

    /**
     * Reads the builder's used vertex range. Correct only after {@code finishDrawing()} has run: it
     * rewinds the position to 0 and sets the limit to the used size - the contract
     * {@code Tessellator.draw()} hands the uploader, and the one this method assumes.
     */
    private static int[] facet$bytes(BufferBuilder scratch) {
        java.nio.IntBuffer ints = scratch.getByteBuffer().asIntBuffer();
        ints.rewind();
        int[] data = new int[ints.remaining()];
        ints.get(data);
        return data;
    }

    /** The element-presence test {@code renderLitItem} runs on a quad's format - uv id 1, the light map channel. */
    private static boolean facet$quadHasLightElement(BakedQuad quad) {
        try {
            return quad.getFormat().hasUvOffset(1);
        } catch (RuntimeException error) {
            return true; // Unanswerable means "maybe lit" - hand it back to the original path.
        }
    }

    private boolean facet$modelHasTintedQuads(IBakedModel model) {
        Boolean tinted = this.facet$tintedModels.get(model);
        if (tinted != null) {
            return tinted.booleanValue();
        }
        boolean found = false;
        outer:
        for (EnumFacing enumfacing : FACET_FACINGS) {
            for (BakedQuad quad : model.getQuads((IBlockState) null, enumfacing, 0L)) {
                if (quad.hasTintIndex()) {
                    found = true;
                    break outer;
                }
            }
        }
        if (!found) {
            for (BakedQuad quad : model.getQuads((IBlockState) null, (EnumFacing) null, 0L)) {
                if (quad.hasTintIndex()) {
                    found = true;
                    break;
                }
            }
        }
        this.facet$tintedModels.put(model, Boolean.valueOf(found));
        return found;
    }

    /**
     * A plan: the segments plus the plan-level facts the replay cannot recompute - {@code hasLighting}
     * for {@code renderLitItem}'s post-loop cleanup, the probe stamps (first quad, last quad and size
     * for each of the seven quad lists, indices 0-5 the faces in {@code FACET_FACINGS} order and 6 the
     * null face) the hit path re-verifies before trusting the bytes, and the model's distinct animated
     * sprites (#3313), which the replay marks active because it never reaches {@code renderQuads}.
     */
    private static final class Plan {
        final Segment[] segments;
        final boolean hasLighting;
        final BakedQuad[] probeFirst;
        final BakedQuad[] probeLast;
        final int[] probeCounts;
        final net.minecraft.client.renderer.texture.TextureAtlasSprite[] animatedSprites;
        /** The first quad of the first segment, as the list {@code renderQuads} takes. */
        final List<BakedQuad> firstQuad;

        Plan(Segment[] segments, boolean hasLighting, BakedQuad[] probeFirst, BakedQuad[] probeLast,
                int[] probeCounts,
                net.minecraft.client.renderer.texture.TextureAtlasSprite[] animatedSprites) {
            this.segments = segments;
            this.hasLighting = hasLighting;
            this.probeFirst = probeFirst;
            this.probeLast = probeLast;
            this.probeCounts = probeCounts;
            this.animatedSprites = animatedSprites;
            List<BakedQuad> first = List.of();
            for (BakedQuad quad : probeFirst) {
                if (quad != null) {
                    first = List.of(quad);
                    break;
                }
            }
            this.firstQuad = first;
        }
    }

    /** One segment of a plan: the emitted bytes plus the light/shade state {@code drawSegment} applies around them. */
    private static final class Segment {
        final int[] verts;
        final boolean shade;
        final int blockLight, skyLight;
        final boolean updateShading, updateLighting;

        Segment(int[] verts, boolean shade, int bl, int sl, boolean updateShading, boolean updateLighting) {
            this.verts = verts;
            this.shade = shade;
            this.blockLight = bl;
            this.skyLight = sl;
            this.updateShading = updateShading;
            this.updateLighting = updateLighting;
        }
    }

    /**
     * The cache key: model instance identity plus the literal color the caller passed. Identity (not equals) is what
     * matches the emit path's own comparison - two model instances emitting identical bytes stay separate, which is
     * safe if slightly redundant.
     */
    /** The key instance a map insertion stores; lookups go through the reusable probe instead. */
    private ItemMeshKey facet$storedItemMeshKey(IBakedModel model, int color) {
        return new ItemMeshKey(model, color);
    }

    private static final class ItemMeshKey {
        // Non-final only so the single reusable probe instance can be re-set per draw; keys
        // actually stored in the maps are never mutated after insertion.
        private IBakedModel model;
        private int color;

        ItemMeshKey(IBakedModel model, int color) {
            this.model = model;
            this.color = color;
        }

        ItemMeshKey facet$set(IBakedModel model, int color) {
            this.model = model;
            this.color = color;
            return this;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof ItemMeshKey)) {
                return false;
            }
            ItemMeshKey that = (ItemMeshKey) other;
            return this.model == that.model && this.color == that.color;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(this.model) * 31 + this.color;
        }
    }
}
