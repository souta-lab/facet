package org.soutalab.facet.forge.mixin.core.terrain;

import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.biome.BiomeColorHelper;
import org.soutalab.facet.core.FacetDebugFlags;
import org.soutalab.facet.forge.terrain.ForgeSectionScanner;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Eliminates the 5 per-call heap allocations in vanilla 1.12.2
 * {@code BiomeColorHelper.getColorAtPos} ({@code pos.add(-1,0,-1)}, {@code pos.add(1,0,1)},
 * {@code BlockPos.getAllInBoxMutable}, its {@code AbstractIterator}, and its
 * {@code MutableBlockPos}) using a thread-local {@link BlockPos.MutableBlockPos} and a plain
 * 3x3 integer loop. Bit-identical output to vanilla.
 */
@Mixin(BiomeColorHelper.class)
public abstract class BiomeColorHelperMixin {

    @Unique
    private static final boolean FAST_BLEND_ENABLED =
            !FacetDebugFlags.probeBool("facet.biome.noFastBlend");

    @Unique
    private static final ThreadLocal<BlockPos.MutableBlockPos> FACET_MUTABLE_POS =
            ThreadLocal.withInitial(BlockPos.MutableBlockPos::new);

    @Inject(method = {"getColorAtPos", "func_180285_a"}, at = @At("HEAD"), cancellable = true, require = 0)
    private static void facet$zeroAllocBlend(IBlockAccess blockAccess, BlockPos pos,
                                             BiomeColorHelper.ColorResolver colorResolver,
                                             CallbackInfoReturnable<Integer> cir) {
        if (!FAST_BLEND_ENABLED) {
            return;
        }
        int bx = pos.getX();
        int by = pos.getY();
        int bz = pos.getZ();
        int r = 0;
        int g = 0;
        int b = 0;
        BlockPos.MutableBlockPos cursor = FACET_MUTABLE_POS.get();
        for (int dz = -1; dz <= 1; dz++) {
            int pz = bz + dz;
            for (int dx = -1; dx <= 1; dx++) {
                int px = bx + dx;
                cursor.setPos(px, by, pz);
                int color = ForgeSectionScanner.biomeTintSampleCacheActive()
                        ? ForgeSectionScanner.biomeTintSample(
                                blockAccess, cursor, colorResolver, px, by, pz)
                        : colorResolver.getColorAtPos(blockAccess.getBiome(cursor), cursor);
                r += (color & 0xFF0000) >> 16;
                g += (color & 0x00FF00) >> 8;
                b += color & 0x0000FF;
            }
        }
        cir.setReturnValue(((r / 9 & 255) << 16) | ((g / 9 & 255) << 8) | (b / 9 & 255));
    }
}
