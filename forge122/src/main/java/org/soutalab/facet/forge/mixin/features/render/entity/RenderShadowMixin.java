package org.soutalab.facet.forge.mixin.features.render.entity;

import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.entity.Render;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.entity.Entity;
import org.soutalab.facet.impl.render.entity.EntityShadowBatch;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Routes top-level entity drop shadows into {@link EntityShadowBatch} so all entity
 * shadows in a frame are drawn in one batched draw call.
 */
@Mixin(Render.class)
public abstract class RenderShadowMixin {
    @Shadow
    @Final
    protected RenderManager renderManager;

    @Shadow
    protected float shadowSize;

    @Inject(method = {"renderShadow(Lnet/minecraft/entity/Entity;DDDFF)V",
            "func_76975_c(Lnet/minecraft/entity/Entity;DDDFF)V"},
            at = @At("HEAD"), cancellable = true, require = 0)
    private void facet$batchShadow(Entity entity, double x, double y, double z,
                                   float shadowAlpha, float partialTicks, CallbackInfo ci) {
        if (EntityShadowBatch.instance().record(this.renderManager.world, entity,
                x, y, z, shadowAlpha, partialTicks, this.shadowSize)) {
            GlStateManager.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA,
                    GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
            GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
            GlStateManager.disableBlend();
            GlStateManager.depthMask(true);
            ci.cancel();
        }
    }
}
