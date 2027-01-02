package org.soutalab.facet.forge.terrain;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Blocks;
import net.minecraft.util.BitArray;
import net.minecraft.world.chunk.BlockStateContainer;
import net.minecraft.world.chunk.IBlockStatePalette;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/**
 * Fast paths for the two per-chunk recomputations vanilla runs on every chunk read
 * ({@code Chunk.fillChunk} -&gt; {@code ExtendedBlockStorage.recalculateRefCounts()} per section and
 * {@code Chunk.generateHeightMap()}), which the gate-leg attribution (Neon, second round) priced at
 * 0.8-1.1 ms per chunk combined. That figure is Neon's estimate from the leg logs; this class does
 * not re-measure it, and no saving is claimed here beyond the algorithmic one described below.
 * <p>
 * The recount answers the same two numbers vanilla's triple loop answers - how many cells are not
 * air, and how many of those tick randomly - without paying a palette resolution per cell. Vanilla
 * resolves all 4096 cells through {@code BlockStateContainer.get(x, y, z)} (a {@code BitArray.getAt}
 * division/modulo plus a palette lookup each). Here the packed backing longs are walked once and
 * occurrences are counted per palette id (at most {@code 2^bits} ids), then each <em>distinct</em>
 * id is resolved through the palette exactly once and multiplied by its occurrence count. The
 * result is identical for every container whose palette ids stay inside the backing array; any
 * shape this code cannot read exactly (missing handles, a null palette entry with a non-zero
 * count, an out-of-range id) returns {@code -1} and the caller lets the vanilla body run.
 * <p>
 * The container internals are reached the same way {@link ForgeSectionScanner} reaches them:
 * type-matched {@link MethodHandle} getters bound once at class load, never by field name.
 */
public final class ChunkReadFastPaths {

    private static final MethodHandle BSC_STORAGE;
    private static final MethodHandle BSC_PALETTE;
    private static final MethodHandle BSC_BITS;

    static {
        MethodHandle hStorage = null;
        MethodHandle hPalette = null;
        MethodHandle hBits = null;
        try {
            MethodHandles.Lookup lookup = MethodHandles.lookup();
            for (Field f : BlockStateContainer.class.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Class<?> t = f.getType();
                if (t == BitArray.class && hStorage == null) {
                    f.setAccessible(true);
                    hStorage = lookup.unreflectGetter(f).asType(
                            MethodType.methodType(BitArray.class, BlockStateContainer.class));
                } else if (t == IBlockStatePalette.class && hPalette == null) {
                    f.setAccessible(true);
                    hPalette = lookup.unreflectGetter(f).asType(
                            MethodType.methodType(IBlockStatePalette.class, BlockStateContainer.class));
                } else if (t == int.class && hBits == null) {
                    f.setAccessible(true);
                    hBits = lookup.unreflectGetter(f).asType(
                            MethodType.methodType(int.class, BlockStateContainer.class));
                }
            }
        } catch (Throwable ignored) {
            hStorage = null;
            hPalette = null;
            hBits = null;
        }
        BSC_STORAGE = hStorage;
        BSC_PALETTE = hPalette;
        BSC_BITS = hBits;
    }

    private ChunkReadFastPaths() {
    }

    /** Whether the container internals are readable at all in this environment. */
    public static boolean available() {
        return BSC_STORAGE != null && BSC_PALETTE != null && BSC_BITS != null;
    }

    /**
     * Counts palette-id occurrences in a vanilla {@code BitArray} backing store: 4096 entries of
     * {@code bits} bits each, packed {@code 64 / bits} per long with no entry crossing a long
     * boundary (the layout {@code BitArray} itself writes). Pure arithmetic, kept separate from
     * the Minecraft-facing code so it can be unit-tested without a container.
     *
     * @return {@code false} if a counted id falls outside {@code counts} (the caller must fall
     * back); {@code counts} is then partially written and must be discarded
     */
    public static boolean countPaletteIds(long[] backing, int bits, int entries, int[] counts) {
        if (backing == null || bits < 1 || bits > 16 || entries < 0) {
            return false;
        }
        int valuesPerLong = 64 / bits;
        long mask = (1L << bits) - 1L;
        int seen = 0;
        for (long word : backing) {
            for (int k = 0; k < valuesPerLong && seen < entries; k++, seen++) {
                int id = (int) ((word >>> (k * bits)) & mask);
                if (id >= counts.length) {
                    return false;
                }
                counts[id]++;
            }
            if (seen >= entries) {
                return true;
            }
        }
        return seen >= entries;
    }

    /**
     * The recount behind the mixin fast path.
     *
     * @return {@code blockRefCount} in the high 32 bits and {@code tickRefCount} in the low 32
     * bits, or {@code -1} when this container's shape is not readable exactly and vanilla must run
     */
    public static long recount(ExtendedBlockStorage storage) {
        if (!available() || storage == null) {
            return -1L;
        }
        BlockStateContainer data = storage.getData();
        if (data == null) {
            return -1L;
        }
        BitArray bitArray;
        IBlockStatePalette palette;
        int bits;
        try {
            bitArray = (BitArray) BSC_STORAGE.invokeExact(data);
            palette = (IBlockStatePalette) BSC_PALETTE.invokeExact(data);
            bits = (int) BSC_BITS.invokeExact(data);
        } catch (Throwable ignored) {
            return -1L;
        }
        if (bitArray == null || palette == null || bits < 1 || bits > 16) {
            return -1L;
        }
        int[] counts = new int[1 << bits];
        if (!countPaletteIds(bitArray.getBackingLongArray(), bits, 4096, counts)) {
            return -1L;
        }
        long blockRefCount = 0L;
        long tickRefCount = 0L;
        for (int id = 0; id < counts.length; id++) {
            int n = counts[id];
            if (n == 0) {
                continue;
            }
            IBlockState state = palette.getBlockState(id);
            if (state == null) {
                return -1L;
            }
            Block block = state.getBlock();
            if (block != Blocks.AIR) {
                blockRefCount += n;
                if (block.getTickRandomly()) {
                    tickRefCount += n;
                }
            }
        }
        return (blockRefCount << 32) | (tickRefCount & 0xFFFFFFFFL);
    }
}
