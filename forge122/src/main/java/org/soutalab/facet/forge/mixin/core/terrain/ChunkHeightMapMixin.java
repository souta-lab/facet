package org.soutalab.facet.forge.mixin.core.terrain;

import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The height-map half of the chunk-read recomputation pair (see
 * {@link ExtendedBlockStorageRefCountMixin} for the other half and the attribution).
 * <p>
 * Vanilla {@code Chunk.generateHeightMap()} descends every column through
 * {@code Chunk.getBlockState(x, y, z)}, which re-derives the section from {@code y} on every step,
 * re-checks the section's emptiness and wraps the read in a try/catch. This fast path walks the
 * same columns in the same order and writes the same three things - {@code precipitationHeightMap}
 * reset to {@code -999}, {@code heightMap} set to the first (highest) y whose light opacity is
 * non-zero, {@code heightMapMinimum} tracking the smallest such y - but resolves the section once
 * per 16-step band and reads it directly. A null section is a fully transparent band, exactly what
 * the vanilla read answers for it (air, opacity 0), and a column with no opaque cell keeps its
 * previous {@code heightMap} entry, as vanilla leaves it. Any shape this code does not recognise
 * (short arrays) declines and the vanilla body runs.
 */
@Mixin(Chunk.class)
public abstract class ChunkHeightMapMixin {

    @Shadow @Final private ExtendedBlockStorage[] storageArrays;
    @Shadow @Final private int[] heightMap;
    @Shadow @Final private int[] precipitationHeightMap;
    @Shadow private int heightMapMinimum;

    @Inject(method = {"generateHeightMap", "func_76587_i"}, at = @At("HEAD"), cancellable = true, require = 0)
    private void facet$generateHeightMapDirect(CallbackInfo info) {
        ExtendedBlockStorage[] sections = this.storageArrays;
        if (sections == null || this.heightMap.length < 256 || this.precipitationHeightMap.length < 256) {
            return;
        }
        int top = ((Chunk) (Object) this).getTopFilledSegment();
        this.heightMapMinimum = Integer.MAX_VALUE;
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                this.precipitationHeightMap[x + (z << 4)] = -999;
                for (int l = top + 16 - 1; l > 0; l--) {
                    int y = l - 1;
                    ExtendedBlockStorage section = (y >> 4) < sections.length ? sections[y >> 4] : null;
                    if (section == null) {
                        continue;
                    }
                    if (section.get(x, y & 15, z).getLightOpacity() != 0) {
                        this.heightMap[(z << 4) | x] = l;
                        if (l < this.heightMapMinimum) {
                            this.heightMapMinimum = l;
                        }
                        break;
                    }
                }
            }
        }
        info.cancel();
    }
}
