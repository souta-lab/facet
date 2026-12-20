package org.soutalab.facet.forge.mixin.features.render.entity;

import net.minecraft.client.renderer.entity.layers.LayerSpiderEyes;
import net.minecraft.entity.monster.EntitySpider;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The spider-eyes bracket for the Lane 2 capture: while the eyes layer runs,
 * the model it replays is an eyes draw, and the pack gives it its own program
 * ({@code gbuffers_spidereyes}) that the capture seat classifies it under
 * instead of the entity program the spider's body drew with.
 * <p>
 * {@code LayerSpiderEyes.doRenderLayer} (SRG {@code func_177141_a}, the
 * concrete {@code EntitySpider} overload) is the layer's whole render body:
 * it binds the eyes texture and replays the same model additive-lit. The
 * erasure bridge ({@code EntityLivingBase} overload) delegates to it, so the
 * concrete descriptor is the one seat to bracket. {@code LayerEndermanEyes}
 * carries its own bracket ({@link EndermanEyesLayerMixin}); OptiFine routes
 * both eyes layers through {@code gbuffers_spidereyes}.
 * <p>
 * {@code require = 0}, like every other capture in this package: a build
 * without the method degrades to "no eyes kind", never to a client that
 * will not start.
 */
@Mixin(LayerSpiderEyes.class)
public class SpiderEyesLayerMixin {

    @Inject(method = {"doRenderLayer(Lnet/minecraft/entity/monster/EntitySpider;FFFFFFF)V",
            "func_177141_a(Lnet/minecraft/entity/monster/EntitySpider;FFFFFFF)V"},
            at = @At("HEAD"), require = 0)
    private void facet$eyesBegin(EntitySpider entity, float limbSwing, float limbSwingAmount,
            float partialTicks, float ageInTicks, float netHeadYaw, float headPitch, float scale,
            CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("spiderEyes");
    }

    @Inject(method = {"doRenderLayer(Lnet/minecraft/entity/monster/EntitySpider;FFFFFFF)V",
            "func_177141_a(Lnet/minecraft/entity/monster/EntitySpider;FFFFFFF)V"},
            at = @At("RETURN"), require = 0)
    private void facet$eyesEnd(EntitySpider entity, float limbSwing, float limbSwingAmount,
            float partialTicks, float ageInTicks, float netHeadYaw, float headPitch, float scale,
            CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("spiderEyes");
    }
}
