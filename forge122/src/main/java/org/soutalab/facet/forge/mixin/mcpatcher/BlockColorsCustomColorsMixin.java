package org.soutalab.facet.forge.mixin.mcpatcher;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.renderer.color.BlockColors;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import org.soutalab.facet.forge.mcpatcher.McPatcherRuntime;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Custom Colors seat (q-facet-v041-0055): every IBlockColor answer —
 * vanilla's own rendering and Facet's terrain scanner alike — passes
 * through {@code BlockColors.colorMultiplier}; when the active pack
 * declares Custom Colors for the block's channel, the pack colour
 * overrides the handler's answer here.
 */
@Mixin(BlockColors.class)
public abstract class BlockColorsCustomColorsMixin {

    @WrapMethod(method = {"colorMultiplier", "func_186720_a"}, require = 1)
    private int facet$customColors(IBlockState state, IBlockAccess world, BlockPos pos,
                                   int tintIndex, Operation<Integer> original) {
        int vanilla = original.call(state, world, pos, tintIndex);
        if (!McPatcherRuntime.hasCustomColors()) {
            return vanilla;
        }
        return McPatcherRuntime.customColor(state, world, pos, vanilla);
    }
}
