package org.soutalab.facet.forge.mixin.features.textures;

import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.Stitcher;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.resources.IResourceManager;
import org.soutalab.facet.forge.terrain.FacetTerrainDriver;
import org.soutalab.facet.forge.terrain.RenderGlobalDriverHolder;
import org.soutalab.facet.forge.util.QuadTree;
import org.soutalab.facet.forge.util.Rect2i;
import org.soutalab.facet.vulkan.PortalRingTrace;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.soutalab.facet.FacetMod;
import org.soutalab.facet.forge.terrain.AtlasPbrCompanionComposer;
import org.soutalab.facet.impl.extensions.SpriteExtension;
import org.soutalab.facet.impl.extensions.TextureMapExtension;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Mixin(TextureMap.class)
public class TextureAtlasMixin implements TextureMapExtension {
    @Shadow
    @Final
    private Map<String, TextureAtlasSprite> mapUploadedSprites;

    @Shadow
    @Final
    private List<TextureAtlasSprite> listAnimatedSprites;

    @Shadow
    @Final
    private String field_94254_c; // basePath

    @Shadow
    private int field_147636_j; // mipmapLevels

    @Shadow
    @Final
    private java.util.Map<String, TextureAtlasSprite> field_94252_e; // mapUploadedSprites

    private QuadTree<TextureAtlasSprite> celeritas$quadTree;

    private int celeritas$width, celeritas$height;

    @Inject(method = "loadTextureAtlas", at = @At("HEAD"))
    private void facet$registerCtmSprites(IResourceManager resources, CallbackInfo ci) {
        TextureMap atlas = (TextureMap) (Object) this;
        if (atlas == Minecraft.getMinecraft().getTextureMapBlocks()) {
            org.soutalab.facet.forge.terrain.CtmAtlas.register(atlas, resources, field_147636_j);
        }
    }

    @Inject(method = "loadTextureAtlas", at = @At("RETURN"))
    private void generateQuadTree(CallbackInfo ci, @Local(ordinal = 0) Stitcher stitcher) {
        this.celeritas$width = stitcher.getCurrentWidth();
        this.celeritas$height = stitcher.getCurrentHeight();
        Rect2i treeRect = new Rect2i(0, 0, celeritas$width, celeritas$height);
        int minSize = QuadTree.minSize(this.mapUploadedSprites.values(),
                sprite -> Math.max(sprite.getIconWidth(), sprite.getIconHeight()));
        this.celeritas$quadTree = new QuadTree<>(treeRect, minSize, this.mapUploadedSprites.values(), sprite -> new Rect2i(sprite.getOriginX(), sprite.getOriginY(), sprite.getIconWidth(), sprite.getIconHeight()));
    }

    /**
     * The PBR companion composition rides the stitch's return, beside the quad tree
     * above: the sprite rectangles are final here, the load's own resource manager is in
     * hand, and the atlas's GL name is already its own. Only the block atlas is composed
     * - the pack grammar's {@code normals} / {@code specular} names are its companions -
     * and a composition failure must never break resource loading: the offer simply never
     * lands, the backend keeps no companions for the atlas, and the executor's constant
     * defaults answer the two names exactly as they did before the supply existed.
     */
    @Inject(method = "loadTextureAtlas", at = @At("RETURN"), require = 0)
    private void facet$composePbrCompanions(IResourceManager resourceManager, CallbackInfo ci,
            @Local(ordinal = 0) Stitcher stitcher) {
        if ((Object) this != Minecraft.getMinecraft().getTextureMapBlocks()) {
            return;
        }
        try {
            AtlasPbrCompanionComposer.composeOrDefer(
                    ((TextureMap) (Object) this).getGlTextureId(),
                    this.field_94252_e.values(), resourceManager,
                    this.field_94254_c, stitcher.getCurrentWidth(), stitcher.getCurrentHeight(),
                    this.field_147636_j,
                    org.soutalab.facet.vulkan.pack.ShaderPackRuntime.builtInPackActive());
        } catch (Throwable failure) {
            facet$reportPbrCompanionFailure(failure);
        }
    }

    @Unique
    private static int facet$pbrCompanionFailures;

    @Unique
    private static void facet$reportPbrCompanionFailure(Throwable failure) {
        if (facet$pbrCompanionFailures++ < 4) {
            System.out.println("[Facet] FACET_PBR_COMPANION_FAILURE error=" + failure);
            failure.printStackTrace(System.out);
        }
    }

    @Override
    public QuadTree<TextureAtlasSprite> celeritas$getQuadTree() {
        return celeritas$quadTree;
    }

    @Override
    public TextureAtlasSprite celeritas$findFromUV(float u, float v) {
        int x = Math.round(u * this.celeritas$width), y = Math.round(v * this.celeritas$height);

        return this.celeritas$quadTree.find(x, y);
    }

    /**
     * One batch for the tick's animated sprites: each sprite's frame reaches the backend as its own patch upload, and
     * submitting them one by one put ~0.3 ms on every tick frame (r69prof). The end runs at RETURN; a throw in the
     * vanilla body leaves the batch to the staging ring's own submit-before-wrap and the next tick's begin, which does
     * not reopen it. A cancel reaches RETURN just as little as a throw does, so the visible-only gate below - the one
     * handler that cancels - runs its pass through an exception-safe helper that closes the bracket in a finally, even
     * when a sprite throws (R-125 audit, §7-1; issue #6656).
     */
    @Inject(method = "updateAnimations", at = @At("HEAD"))
    private void facet$beginAnimationUploads(CallbackInfo ci) {
        // The whole animated-sprite pass, opened before the batch so the batch's own submission is inside it. This is
        // the tick's texture work - `renderEngine.tick()` -> `TextureMap.tick()` -> here - and the paired KPI's client
        // tick is 131 us slower than the reference's with only 33 us of it named.
        org.soutalab.facet.vulkan.FramePassTimings.begin("anim");
        try {
            org.soutalab.facet.vulkan.FacetBackend backend =
                    org.soutalab.facet.vulkan.FacetBackends.current();
            if (backend != null) {
                backend.beginAnimationUploads(((TextureMap) (Object) this).getGlTextureId());
            }
        } catch (Throwable failure) {
            // A batching hint must never break the animation tick - but it must not fail silently either.
            facet$reportAnimationFailure("begin", failure);
        }
    }

    @Inject(method = "updateAnimations", at = @At("RETURN"))
    private void facet$endAnimationUploads(CallbackInfo ci) {
        facet$closeAnimationUploads();
    }

    /**
     * The close of the bracket the HEAD begin opened: end the backend's batch, then close the
     * {@code anim} span after its submission. Shared between the RETURN handler above and the
     * visible-only gate's finish helper, because a HEAD cancel reaches a RETURN handler no more
     * than a throw does - measured on the R-125 legs with the gate on, where this end never ran:
     * the batch stayed open across ticks, and a patch deferred outside the animation pass then
     * waited for the staging ring to wrap before it could land. The gate's finish helper calls
     * this from a finally, so a throwing sprite still closes the batch and span exactly once.
     * The recorder's end is a no-op when its bracket is not open, so a close that finds nothing
     * open - the begin failed, or the pairing ever changes - submits nothing twice.
     */
    @Unique
    private void facet$closeAnimationUploads() {
        try {
            org.soutalab.facet.vulkan.FacetBackend backend =
                    org.soutalab.facet.vulkan.FacetBackends.current();
            if (backend != null) {
                backend.endAnimationUploads();
            }
        } catch (Throwable failure) {
            // Same rule as the begin. Swallowed silently, an "Out of stack space" in the end's flush hid for days
            // while the half-recorded batch left the atlas in TRANSFER_DST (fix d8cb18595).
            facet$reportAnimationFailure("end", failure);
        } finally {
            // Closed after the batch's submission, so `anim` is the pass and `animBatchEnd` is the submit inside it.
            org.soutalab.facet.vulkan.FramePassTimings.end("anim");
        }
    }

    @Unique
    private static int facet$animationFailures;

    @Unique
    private static void facet$reportAnimationFailure(String half, Throwable failure) {
        if (facet$animationFailures++ < 4) {
            System.out.println("[Facet] FACET_ANIMATION_BATCH_FAILURE half=" + half + " error=" + failure);
            failure.printStackTrace(System.out);
        }
    }

    /**
     * Seat 3A's feed (NEON-PORTAL-B2-RULING-2026-11-30 section 4.1): the resident terrain
     * sprites' consume-once activity flags are re-marked here, at the head of every
     * animation pass, by the terrain driver that owns the residency ledger. The feed used
     * to ride the render frame ({@code setupTerrain}'s tick gate, once per frame at
     * most) while this pass consumes one flag per client tick, so a frame running
     * {@code m >= 2} catch-up ticks left {@code m - 1} of them with every resident sprite
     * unmarked - the tick drops behind R-161. Only the block atlas is fed (this mixin
     * serves every TextureMap a mod builds), and only through the game's own
     * RenderGlobal's driver - a mod's private RenderGlobal owns no residency ledger for
     * the game's terrain. {@code updateAnimations} and the driver's ledger are both
     * render-thread confined, so the hand-off keeps the thread contract.
     */
    @Unique
    private void facet$feedResidentTerrainSprites() {
        if ((Object) this != Minecraft.getMinecraft().getTextureMapBlocks()) {
            return;
        }
        Object renderGlobal = Minecraft.getMinecraft().renderGlobal;
        if (renderGlobal instanceof RenderGlobalDriverHolder) {
            FacetTerrainDriver driver = ((RenderGlobalDriverHolder) renderGlobal).facet$terrainDriver();
            if (driver != null) {
                driver.markAnimatedTexturesActive();
            }
        }
    }

    /**
     * The visible-only animation gate. When the option is on, this handler runs the animation pass
     * itself - bind the atlas, tick exactly the sprites the visibility predicate accepts, with the
     * FACET_ANIM_TICK counting inline - and cancels the method body, whoever wrote it. With the
     * option off it returns at once and the body runs untouched.
     *
     * <p>The gate lives at the method boundary because every expression-level aim inside
     * {@code updateAnimations} has failed in measurement against VanillaFix, whose
     * {@code MixinTextureMap} {@code @Overwrite}s that method. The {@code List.iterator()} call is
     * not unique in the overwritten body - its pass calls it twice, once over the render-info list
     * and once over the sprite list - and the injection failed prepare on leg run-compat445a. The
     * read of {@code listAnimatedSprites} is unique in both bodies, but in the overwritten body the
     * field reference's owner is VanillaFix's shadow rather than {@code TextureMap}, so a FIELD
     * target naming the field on {@code TextureMap} did not resolve there either (leg
     * run-compat445f: InvalidInjectionException in INJECT_PREPARE_LEGACY, a failure
     * {@code require = 0} does not cover). The HEAD/RETURN injectors on this same method - the
     * batch pair above - applied cleanly in both shapes on both legs, so the gate uses HEAD and
     * replaces the pass outright while enabled. That also replaces VanillaFix's own
     * visible-texture pass while the option is on; the outcome that pass exists for - only visible
     * sprites tick - is this gate's own contract, kept with facet's visibility predicate.
     * Cancelling also skips the RETURN handlers, the batch close among them, so the gate runs its
     * pass through {@code facet$runVisibleAnimationPass}, which closes the bracket the HEAD begin
     * opened and finishes the count in a finally - once on the normal path, and once when a sprite
     * or the pass setup throws (issue #6656).
     */
    @Inject(method = "updateAnimations", at = @At("HEAD"), cancellable = true)
    private void facet$animateOnlyVisible(CallbackInfo ci) {
        if (!FacetMod.options().performance.animateOnlyVisibleTextures) {
            return;
        }
        ci.cancel();
        facet$runVisibleAnimationPass(this.listAnimatedSprites, () -> {
            // The body's own bind is TextureUtil.bindTexture, a package-private one-liner over
            // GlStateManager.bindTexture (decompiled original) - call the public form directly.
            GlStateManager.bindTexture(((TextureMap) (Object) this).getGlTextureId());
            facet$feedResidentTerrainSprites();
            facet$beginAnimationCount(true);
        }, () -> facet$finishVisibleAnimationPass());
    }

    /**
     * The visible-only pass itself, in a try/finally so the batch bracket, the anim span and the
     * FACET_ANIM_TICK count close exactly once whether the setup or a sprite
     * ({@code celeritas$shouldUpdate}, {@code getIconName}, {@code updateAnimation}) throws
     * (issue #6656). Extracted with callbacks so the finally contract runs under a device-free
     * unit test; the gate above is its only production caller.
     */
    @Unique
    private static void facet$runVisibleAnimationPass(List<TextureAtlasSprite> sprites, Runnable setup,
            Runnable close) {
        boolean portalSeen = false;
        boolean portalTicked = false;
        try {
            setup.run();
            for (TextureAtlasSprite sprite : sprites) {
                facet$animTotal++;
                boolean shouldUpdate = ((SpriteExtension) sprite).celeritas$shouldUpdate();
                if (shouldUpdate) {
                    facet$animTicked++;
                    if (facet$animTickedNames.size() < 24) {
                        facet$animTickedNames.add(sprite.getIconName());
                    }
                    sprite.updateAnimation();
                }
                if (PortalRingTrace.ENABLED && "minecraft:blocks/portal".equals(sprite.getIconName())) {
                    portalSeen = true;
                    portalTicked = shouldUpdate;
                }
            }
            if (PortalRingTrace.ENABLED && portalSeen) {
                // The R-161 ring's tick-skip seat (NEON-PORTAL-B2-RULING section 3): whether the
                // portal's flag survived to this pass, per pass - the drop count seat 3A is
                // measured by, read on the consumption side where the drop happens.
                PortalRingTrace.noteAnimOutcome(portalTicked);
            }
        } finally {
            close.run();
        }
    }

    /**
     * The close the visible-only pass runs in its finally: its batch and anim span, then its
     * FACET_ANIM_TICK count, the count even if the batch close fails. The normal path reaches it
     * once because the cancelled body skips the RETURN close; a throw reaches it through the
     * finally (issue #6656).
     */
    @Unique
    private void facet$finishVisibleAnimationPass() {
        try {
            facet$closeAnimationUploads();
        } finally {
            facet$finishAnimationCount(true);
        }
    }

    // ------------------------------------------------------------------
    // FACET_ANIM_TICK: the tick-count instrument for the visible-only
    // animation gate above (absorption item 330, 2026-11-17). The gate
    // itself is the Celeritas-lineage mechanism - per-section animated
    // sprites marked from the render lists, plus UV-query and item-render
    // marking for entity/item sprites - and this counter is its ongoing
    // proof: per window of calls it prints how many animated sprites the
    // atlas holds against how many actually ticked. With the option off
    // the two numbers are equal by construction (the RETURN half counts
    // the whole list), so an A/B leg reads directly off the log.
    // ------------------------------------------------------------------

    @Unique
    private static long facet$animCalls;

    @Unique
    private static long facet$animTotal;

    @Unique
    private static long facet$animTicked;

    @Unique
    private static final Set<String> facet$animTickedNames = new LinkedHashSet<>();

    @Unique
    private static boolean facet$animCountGated;

    @Unique
    private static final int FACET_ANIM_TICK_WINDOW = 200;

    @Inject(method = "updateAnimations", at = @At("RETURN"))
    private void facet$countAnimationTicks(CallbackInfo ci) {
        if (FacetMod.options().performance.animateOnlyVisibleTextures) {
            return;
        }
        facet$beginAnimationCount(false);
        int all = this.listAnimatedSprites.size();
        facet$animTotal += all;
        facet$animTicked += all;
        facet$finishAnimationCount(false);
    }

    @Unique
    private static void facet$beginAnimationCount(boolean gated) {
        if (facet$animCountGated != gated) {
            facet$resetAnimationCount();
            facet$animCountGated = gated;
        }
    }

    @Unique
    private static void facet$finishAnimationCount(boolean gated) {
        if (++facet$animCalls == FACET_ANIM_TICK_WINDOW) {
            if (org.soutalab.facet.vulkan.PeriodicLog.enabled()) {
                org.soutalab.facet.vulkan.FacetLogLimiter.emit("[Facet] FACET_ANIM_TICK calls=" + FACET_ANIM_TICK_WINDOW
                        + " total=" + facet$animTotal
                        + " ticked=" + facet$animTicked
                        + " gated=" + gated
                        + " tickedNames=" + facet$animTickedNames);
            }
            facet$resetAnimationCount();
        }
    }

    @Unique
    private static void facet$resetAnimationCount() {
        facet$animCalls = 0;
        facet$animTotal = 0;
        facet$animTicked = 0;
        facet$animTickedNames.clear();
    }
}
