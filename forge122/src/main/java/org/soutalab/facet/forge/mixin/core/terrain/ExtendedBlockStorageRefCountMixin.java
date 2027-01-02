package org.soutalab.facet.forge.mixin.core.terrain;

import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.soutalab.facet.forge.terrain.ChunkReadFastPaths;

/**
 * Replaces the per-cell recount {@code Chunk.fillChunk} triggers for every section of every chunk
 * read with the palette-id count in {@link ChunkReadFastPaths}: one pass over the packed backing
 * longs plus one palette resolution per distinct id, instead of 4096 palette resolutions. The two
 * fields written are exactly the two the vanilla body writes, with the same values; when the
 * container's shape is not readable exactly the fast path declines ({@code recount} returns
 * {@code -1}) and the vanilla body runs unchanged.
 * <p>
 * Both the MCP and the SRG name are listed, as in the dual-form sweep, and {@code require = 0}
 * keeps a name mismatch from ever taking the game down - the worst case is vanilla speed.
 */
@Mixin(ExtendedBlockStorage.class)
public abstract class ExtendedBlockStorageRefCountMixin {

    @Shadow private int blockRefCount;
    @Shadow private int tickRefCount;

    @Inject(method = {"recalculateRefCounts", "func_76672_e"}, at = @At("HEAD"), cancellable = true, require = 0)
    private void facet$recountByPalette(CallbackInfo info) {
        long packed = ChunkReadFastPaths.recount((ExtendedBlockStorage) (Object) this);
        if (packed < 0L) {
            return;
        }
        this.blockRefCount = (int) (packed >>> 32);
        this.tickRefCount = (int) packed;
        info.cancel();
    }
}
