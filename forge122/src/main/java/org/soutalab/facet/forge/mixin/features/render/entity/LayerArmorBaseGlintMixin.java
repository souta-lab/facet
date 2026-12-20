package org.soutalab.facet.forge.mixin.features.render.entity;

import net.minecraft.client.model.ModelBase;
import net.minecraft.client.renderer.entity.RenderLivingBase;
import net.minecraft.client.renderer.entity.layers.LayerArmorBase;
import net.minecraft.entity.EntityLivingBase;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The enchantment-glint bracket for the Lane 2 capture: while the glint
 * overlay draws, its batches are glint draws, and the pack gives them their
 * own program ({@code gbuffers_armor_glint}) that the capture seat
 * classifies them under instead of the entity program that surrounds them.
 * <p>
 * {@code LayerArmorBase.renderEnchantedGlint} (SRG {@code func_188364_a},
 * a static seat) is the single method every armor glint draw passes
 * through: each worn armor piece calls it once per model pass when the
 * stack has an enchantment effect. The item-side glint
 * ({@code RenderItem.renderEffect}) carries its own bracket in
 * {@code RenderItemSectionMixin}; both land in the same {@code armorGlint}
 * section, which is the only glint program OptiFine names.
 * <p>
 * {@code require = 0}, like every other capture in this package: a build
 * without the method degrades to "no glint kind", never to a client that
 * will not start.
 */
@Mixin(LayerArmorBase.class)
public class LayerArmorBaseGlintMixin {

    @Inject(method = {"renderEnchantedGlint(Lnet/minecraft/client/renderer/entity/RenderLivingBase;Lnet/minecraft/entity/EntityLivingBase;Lnet/minecraft/client/model/ModelBase;FFFFFFF)V",
            "func_188364_a(Lnet/minecraft/client/renderer/entity/RenderLivingBase;Lnet/minecraft/entity/EntityLivingBase;Lnet/minecraft/client/model/ModelBase;FFFFFFF)V"},
            at = @At("HEAD"), require = 0)
    private static void facet$glintBegin(RenderLivingBase<?> renderer, EntityLivingBase entity,
            ModelBase model, float limbSwing, float limbSwingAmount, float partialTicks,
            float ageInTicks, float netHeadYaw, float headPitch, float scale,
            CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("armorGlint");
    }

    @Inject(method = {"renderEnchantedGlint(Lnet/minecraft/client/renderer/entity/RenderLivingBase;Lnet/minecraft/entity/EntityLivingBase;Lnet/minecraft/client/model/ModelBase;FFFFFFF)V",
            "func_188364_a(Lnet/minecraft/client/renderer/entity/RenderLivingBase;Lnet/minecraft/entity/EntityLivingBase;Lnet/minecraft/client/model/ModelBase;FFFFFFF)V"},
            at = @At("RETURN"), require = 0)
    private static void facet$glintEnd(RenderLivingBase<?> renderer, EntityLivingBase entity,
            ModelBase model, float limbSwing, float limbSwingAmount, float partialTicks,
            float ageInTicks, float netHeadYaw, float headPitch, float scale,
            CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("armorGlint");
    }
}
