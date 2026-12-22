package org.soutalab.facet.forge.terrain;

import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Biomes;
import net.minecraft.init.Blocks;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.WorldType;
import net.minecraft.world.biome.Biome;

import javax.annotation.Nullable;

/**
 * Immutable-after-capture raw snapshot of a 3&times;3&times;3 section neighbourhood, cloned on the
 * render thread via bulk {@code System.arraycopy} (~15&ndash;30 &mu;s) so that the 5,832-cell
 * unpacking, {@code getActualState}, and biome-column tint resolution run off the render thread
 * on the terrain mesh worker pool.
 * <p>
 * Instances circulate through a pool on {@link TerrainBuildScheduler}: once warm, capturing and
 * unpacking allocate nothing.
 */
final class RawSectionNeighborhood {
    int sectionX;
    int sectionY;
    int sectionZ;
    WorldType worldType = WorldType.DEFAULT;
    /** Whether the captured world's provider has sky light (false in the nether/end). */
    boolean hasSkyLight = true;

    final boolean[][] chunkPresent = new boolean[3][3];
    final int[][][] heightMaps = new int[3][3][256];
    final byte[][][] biomeArrays = new byte[3][3][256];

    final boolean[][][] storagePresent = new boolean[3][3][3];
    final boolean[][][] storageNonEmpty = new boolean[3][3][3];
    final int[][][] bitsPerEntry = new int[3][3][3];
    final long[][][][] backingLongs = new long[3][3][3][];
    final int[][][] backingLengths = new int[3][3][3];

    final IBlockState[][][][] paletteStates = new IBlockState[3][3][3][256];
    final int[][][][] paletteDenseIds = new int[3][3][3][256];
    final boolean[][][][] paletteDynamic = new boolean[3][3][3][256];
    final boolean[][][][] paletteLive = new boolean[3][3][3][256];
    final int[][][] paletteLengths = new int[3][3][3];
    /** Whether the built section itself has a live palette entry. */
    boolean hasLive;

    final byte[][][][] skyLight = new byte[3][3][3][];
    final byte[][][][] blockLight = new byte[3][3][3][];
    final byte[][][][] skyLightPool = new byte[3][3][3][2048];
    final byte[][][][] blockLightPool = new byte[3][3][3][2048];

    final ClonedBlockAccess blockAccess = new ClonedBlockAccess();

    /**
     * The shared-cache holds this neighbourhood was assembled from (redesign PR-2,
     * probe {@code facet.terrain.sharedSectionCache}): when the capture ran against
     * {@link RawSectionCache}, the leaf arrays above point into these slices instead
     * of the neighbourhood's own pools, and the holds keep the slices out of eviction
     * until the build completes and {@link RawSectionCache#releaseAll} returns them.
     * Null on the uncached path, where the capture fills the neighbourhood's own
     * arrays exactly as before.
     */
    ClonedSectionSlice[] heldSlices;
    ClonedColumnSlice[] heldColumns;

    long[] ensureBacking(int cx, int cz, int sy, int len) {
        long[] buf = backingLongs[cx][cz][sy];
        if (buf == null || buf.length < len) {
            buf = new long[len];
            backingLongs[cx][cz][sy] = buf;
        }
        backingLengths[cx][cz][sy] = len;
        return buf;
    }

    /** Exact bit-extraction equivalent of {@code net.minecraft.util.BitArray#getAt(int)}. */
    static int getBitAt(long[] longArray, int bits, long maxEntryValue, int index) {
        int bitIdx = index * bits;
        int startLong = bitIdx >>> 6;
        int endLong = ((index + 1) * bits - 1) >>> 6;
        int bitOffset = bitIdx & 63;
        if (startLong == endLong) {
            return (int) ((longArray[startLong] >>> bitOffset) & maxEntryValue);
        }
        int endOffset = 64 - bitOffset;
        return (int) (((longArray[startLong] >>> bitOffset) | (longArray[endLong] << endOffset)) & maxEntryValue);
    }

    int heightAt(int cx, int cz, int lx, int lz) {
        return heightMaps[cx][cz][(lz << 4) | lx];
    }

    /**
     * Thread-safe read-only {@link IBlockAccess} view backed strictly by this cloned 3&times;3&times;3
     * neighbourhood. Used on mesh worker threads for {@code Block.getActualState} and standard
     * biome-column {@code BlockColors.colorMultiplier} calls.
     */
    final class ClonedBlockAccess implements IBlockAccess {
        private final IBlockState air = Blocks.AIR.getDefaultState();

        @Nullable
        @Override
        public TileEntity getTileEntity(BlockPos pos) {
            return null;
        }

        @Override
        public int getCombinedLight(BlockPos pos, int lightValue) {
            int wy = pos.getY();
            // No provider sky light: vanilla answers sky 0, never the
            // height/out-of-world 15 the sky dimension reads.
            int sky = hasSkyLight ? 15 : 0;
            int block = 0;
            if (wy >= 0 && wy <= 255) {
                int wx = pos.getX();
                int wz = pos.getZ();
                int cx = (wx >> 4) - sectionX + 1;
                int cz = (wz >> 4) - sectionZ + 1;
                int sy = (wy >> 4) - sectionY + 1;
                if (cx >= 0 && cx < 3 && cz >= 0 && cz < 3 && sy >= 0 && sy < 3) {
                    int lx = wx & 15;
                    int ly = wy & 15;
                    int lz = wz & 15;
                    if (!storagePresent[cx][cz][sy]) {
                        sky = hasSkyLight && chunkPresent[cx][cz]
                                && wy >= heightAt(cx, cz, lx, lz) ? 15 : 0;
                    } else {
                        byte[] sData = skyLight[cx][cz][sy];
                        byte[] bData = blockLight[cx][cz][sy];
                        sky = sData == null ? 0 : ForgeSectionScanner.lightNibble(sData, lx, ly, lz);
                        block = bData == null ? 0 : ForgeSectionScanner.lightNibble(bData, lx, ly, lz);
                    }
                }
            }
            if (block < lightValue) {
                block = lightValue;
            }
            return (sky << 20) | (block << 4);
        }

        @Override
        public IBlockState getBlockState(BlockPos pos) {
            int wy = pos.getY();
            if (wy < 0 || wy > 255) {
                return air;
            }
            int wx = pos.getX();
            int wz = pos.getZ();
            int cx = (wx >> 4) - sectionX + 1;
            int cz = (wz >> 4) - sectionZ + 1;
            int sy = (wy >> 4) - sectionY + 1;
            if (cx < 0 || cx > 2 || cz < 0 || cz > 2 || sy < 0 || sy > 2) {
                return air;
            }
            if (!storageNonEmpty[cx][cz][sy]) {
                return air;
            }
            int bits = bitsPerEntry[cx][cz][sy];
            int cellIdx = ((wy & 15) << 8) | ((wz & 15) << 4) | (wx & 15);
            int pIdx = getBitAt(backingLongs[cx][cz][sy], bits, (1L << bits) - 1L, cellIdx);
            IBlockState s = pIdx < paletteLengths[cx][cz][sy] ? paletteStates[cx][cz][sy][pIdx] : null;
            return s != null ? s : air;
        }

        @Override
        public boolean isAirBlock(BlockPos pos) {
            IBlockState state = getBlockState(pos);
            return state.getBlock().isAir(state, this, pos);
        }

        @Override
        public Biome getBiome(BlockPos pos) {
            int wx = pos.getX();
            int wz = pos.getZ();
            int cx = (wx >> 4) - sectionX + 1;
            int cz = (wz >> 4) - sectionZ + 1;
            if (cx < 0 || cx > 2 || cz < 0 || cz > 2 || !chunkPresent[cx][cz]) {
                return Biomes.PLAINS;
            }
            int id = biomeArrays[cx][cz][((wz & 15) << 4) | (wx & 15)] & 0xFF;
            if (id == 255) {
                return Biomes.PLAINS;
            }
            Biome b = Biome.getBiome(id);
            return b != null ? b : Biomes.PLAINS;
        }

        @Override
        public int getStrongPower(BlockPos pos, EnumFacing direction) {
            return getBlockState(pos).getStrongPower(this, pos, direction);
        }

        @Override
        public WorldType getWorldType() {
            return worldType != null ? worldType : WorldType.DEFAULT;
        }

        @Override
        public boolean isSideSolid(BlockPos pos, EnumFacing side, boolean _default) {
            return getBlockState(pos).isSideSolid(this, pos, side);
        }
    }
}
