package org.soutalab.facet.forge.mixin.features.render.entity;

import net.minecraft.client.renderer.entity.layers.LayerEndermanEyes;
import net.minecraft.entity.monster.EntityEnderman;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The enderman-eyes bracket for the Lane 2 capture, the twin of
 * {@link SpiderEyesLayerMixin}: {@code LayerEndermanEyes.doRenderLayer}
 * (SRG {@code func_177141_a}, the concrete {@code EntityEnderman} overload)
 * replays the model with the eyes texture bound, and the draws inside route
 * to the same {@code gbuffers_spidereyes} program OptiFine assigns the eyes
 * layers.
 * <p>
 * {@code require = 0}, like every other capture in this package: a build
 * without the method degrades to "no eyes kind", never to a client that
 * will not start.
 */
@Mixin(LayerEndermanEyes.class)
public class EndermanEyesLayerMixin {

    @Inject(method = {"doRenderLayer(Lnet/minecraft/entity/monster/EntityEnderman;FFFFFFF)V",
            "func_177141_a(Lnet/minecraft/entity/monster/EntityEnderman;FFFFFFF)V"},
            at = @At("HEAD"), require = 0)
    private void facet$eyesBegin(EntityEnderman entity, float limbSwing, float limbSwingAmount,
            float partialTicks, float ageInTicks, float netHeadYaw, float headPitch, float scale,
            CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("spiderEyes");
    }

    @Inject(method = {"doRenderLayer(Lnet/minecraft/entity/monster/EntityEnderman;FFFFFFF)V",
            "func_177141_a(Lnet/minecraft/entity/monster/EntityEnderman;FFFFFFF)V"},
            at = @At("RETURN"), require = 0)
    private void facet$eyesEnd(EntityEnderman entity, float limbSwing, float limbSwingAmount,
            float partialTicks, float ageInTicks, float netHeadYaw, float headPitch, float scale,
            CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("spiderEyes");
    }
}
