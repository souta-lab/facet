package org.soutalab.facet.forge.mixin.core;

import net.minecraft.client.renderer.RenderItem;
import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The item bracket for the Lane 2 capture: while {@code RenderItem} renders
 * a stack, the batches it submits are item draws, and the pack gives them
 * their own program ({@code gbuffers_item}) that the capture seat classifies
 * them under instead of the entity program that surrounds them.
 * <p>
 * {@code renderItem(ItemStack, IBakedModel)} (SRG {@code func_180454_a}) is
 * the funnel every world item draw passes through: the two public world
 * overloads delegate to it through {@code renderItemModel}, and
 * {@code RenderEntityItem} drives it directly for each quad run of a dropped
 * stack. The GUI funnels ({@code renderItemModelIntoGUI} and friends) pass
 * the same method, but their batches never reach the world capture - the
 * capture seat is gated on the world pass, which a screen's draws lie
 * outside - so the bracket needs no GUI exclusion. Nested inside the hand
 * section, the seat keeps the first-person held item as HAND, the kind it
 * already classified as (OptiFine draws it through {@code gbuffers_hand}).
 * <p>
 * {@code renderEffect(IBakedModel)} (SRG {@code func_191966_a}) is the item
 * side of the enchantment glint: the foil overlay a stack with
 * {@code hasEffect()} draws after its model. It brackets as {@code armorGlint}
 * - the only glint program OptiFine names - which reads ahead of the item
 * section it nests inside, so the foil routes to the glint program and the
 * model under it stays an item draw.
 * <p>
 * {@code require = 0}, like every other capture in this package: a build
 * without the methods degrades to "no item kind", never to a client that
 * will not start.
 */
@Mixin(RenderItem.class)
public class RenderItemSectionMixin {

    @Inject(method = {"renderItem(Lnet/minecraft/item/ItemStack;Lnet/minecraft/client/renderer/block/model/IBakedModel;)V",
            "func_180454_a(Lnet/minecraft/item/ItemStack;Lnet/minecraft/client/renderer/block/model/IBakedModel;)V"},
            at = @At("HEAD"), require = 0)
    private void facet$itemBegin(ItemStack stack, IBakedModel model, CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("item");
    }

    @Inject(method = {"renderItem(Lnet/minecraft/item/ItemStack;Lnet/minecraft/client/renderer/block/model/IBakedModel;)V",
            "func_180454_a(Lnet/minecraft/item/ItemStack;Lnet/minecraft/client/renderer/block/model/IBakedModel;)V"},
            at = @At("RETURN"), require = 0)
    private void facet$itemEnd(ItemStack stack, IBakedModel model, CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("item");
    }

    @Inject(method = {"renderEffect(Lnet/minecraft/client/renderer/block/model/IBakedModel;)V",
            "func_191966_a(Lnet/minecraft/client/renderer/block/model/IBakedModel;)V"},
            at = @At("HEAD"), require = 0)
    private void facet$glintBegin(IBakedModel model, CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("armorGlint");
    }

    @Inject(method = {"renderEffect(Lnet/minecraft/client/renderer/block/model/IBakedModel;)V",
            "func_191966_a(Lnet/minecraft/client/renderer/block/model/IBakedModel;)V"},
            at = @At("RETURN"), require = 0)
    private void facet$glintEnd(IBakedModel model, CallbackInfo info) {
        org.soutalab.facet.vulkan.FramePassTimings.end("armorGlint");
    }
}
