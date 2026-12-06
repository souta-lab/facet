package org.soutalab.facet.forge.mixin.features.textures;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.resources.IResourceManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.soutalab.facet.impl.model.ModelPhaseTrace;

import java.util.Map;

/**
 * Item 338a instrument: the stitch bracket on {@code TextureMap.loadTextureAtlas} (the real
 * stitch, not {@code loadSprites}). Kept in its own file so the instrument can be removed
 * without touching the existing TextureMap mixins. The trace records whether the stitch ran
 * inside the ModelManager bracket, which settles the listener-order question empirically.
 */
@Mixin(TextureMap.class)
public class TextureMapStitchPhaseMixin {
    @Shadow
    @Final
    private Map<String, TextureAtlasSprite> mapUploadedSprites;

    @Inject(method = "loadTextureAtlas", at = @At("HEAD"), require = 0)
    private void facet$stitchBegin(IResourceManager resourceManager, CallbackInfo ci) {
        ModelPhaseTrace.stitchBegin();
        // Bracket the entire atlas stitch upload loop in a single Vulkan patch batch:
        // TextureMap.finishLoading uploads tens of thousands of sprites one by one through
        // TextureUtil.uploadTextureMipmap, and submitting each sprite individually creates
        // O(sprites) command buffers, barriers and fence waits (measured: 48,835 submits in
        // a 250-mod pack). Pending batching attaches automatically as soon as sprite #1 creates
        // the atlas mirror and flushes in a handful of batched multi-region transfers.
        try {
            org.soutalab.facet.vulkan.FacetBackend backend =
                    org.soutalab.facet.vulkan.FacetBackends.current();
            if (backend != null) {
                backend.beginAnimationUploads(((TextureMap) (Object) this).getGlTextureId());
            }
        } catch (Throwable ignored) {
            // A batching hint must never break atlas stitching.
        }
    }

    @Inject(method = "loadTextureAtlas", at = @At("RETURN"), require = 0)
    private void facet$stitchEnd(IResourceManager resourceManager, CallbackInfo ci) {
        try {
            org.soutalab.facet.vulkan.FacetBackend backend =
                    org.soutalab.facet.vulkan.FacetBackends.current();
            if (backend != null) {
                backend.endAnimationUploads();
            }
        } catch (Throwable ignored) {
            // A batching hint must never break atlas stitching.
        }
        if (!ModelPhaseTrace.ENABLED) {
            return;
        }
        ModelPhaseTrace.stitchEnd(this.mapUploadedSprites == null ? -1 : this.mapUploadedSprites.size());
    }
}
