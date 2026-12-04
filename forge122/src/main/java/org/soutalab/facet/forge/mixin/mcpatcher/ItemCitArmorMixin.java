package org.soutalab.facet.forge.mixin.mcpatcher;

import net.minecraft.entity.Entity;
import net.minecraft.inventory.EntityEquipmentSlot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import org.soutalab.facet.forge.mcpatcher.McPatcherRuntime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * CIT armor seat (q-facet-v041-0055): when the active pack carries a
 * matching {@code type=armor} CIT rule, its sheet replaces the vanilla
 * armor texture {@code LayerArmorBase} asks the item for. No rule (or
 * no pack) leaves the vanilla answer untouched.
 */
@Mixin(Item.class)
public abstract class ItemCitArmorMixin {

    @Inject(method = {"getArmorTexture", "func_82814_b"}, at = @At("HEAD"), cancellable = true, require = 1)
    private void facet$citArmorTexture(ItemStack stack, Entity entity, EntityEquipmentSlot slot,
                                       String type, CallbackInfoReturnable<String> cir) {
        String texture = McPatcherRuntime.citArmorTexture(stack, entity, slot, type);
        if (texture != null) {
            cir.setReturnValue(texture);
        }
    }
}
