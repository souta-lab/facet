package org.soutalab.facet.forge.lod;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Offline Anvil {@code .mca} decoder for Lane 4 (DESIGN-LANE4 §1.2, §2.4).
 * <p>
 * The live ingest path ({@link FacetLodDriver#onChunkLoaded}) only ever sees chunks inside
 * the client's {@code renderDistanceChunks}, so on a fresh singleplayer world no LOD tile can
 * exist beyond the near ring until the player physically flies out and back. This decoder is
 * the missing supply route: it reads already-generated chunks straight from the integrated
 * server's region files (via the {@link LodDiskStore} stream helpers), decodes the Anvil NBT
 * section arrays, and produces the same L1 (8×8, 2×2 subsampled) {@link ColumnarSpan.ColumnGrid}
 * the live path caches, through {@link LodColumnIngester#ingestDenseGrid}.
 * <p>
 * Differences from the live path, by construction: biome tints are left white (no live
 * {@code World} to sample; a later live load of the same chunk replaces the grid through
 * {@code onChunkLoaded}), and span light is the sampled column's own nibble values without
 * the live path's 2×2 footprint max-propagation for emissive decorations.
 */
public final class LodMcaDecoder {

    private static final int WORLD_HEIGHT = 256;
    private static final int MAX_CACHED_REGIONS = 64;

    /**
     * Parsed 4 KiB location tables of region files, keyed by file path and invalidated by
     * (mtime, length). {@link FacetLodDriver#hasAnyCachedChunkForTile} runs on the frame
     * thread once per unscheduled ring tile per frame, so the existence probe must be a
     * memory lookup after the first read of a region file, not a file open per chunk.
     */
    private static final ConcurrentHashMap<Path, RegionIndex> REGION_INDEX = new ConcurrentHashMap<>();

    private LodMcaDecoder() {
    }

    private static final class RegionIndex {
        final long lastModifiedMillis;
        final long length;
        final int[] locations;

        RegionIndex(long lastModifiedMillis, long length, int[] locations) {
            this.lastModifiedMillis = lastModifiedMillis;
            this.length = length;
            this.locations = locations;
        }
    }

    /** True when the region file at {@code regionDir} already holds a generated chunk. */
    public static boolean hasChunk(Path regionDir, int chunkX, int chunkZ) {
        if (regionDir == null) {
            return false;
        }
        int[] locations = locationTable(regionDir, chunkX >> 5, chunkZ >> 5);
        if (locations == null) {
            return false;
        }
        return locations[(chunkZ & 31) * 32 + (chunkX & 31)] != 0;
    }

    private static int[] locationTable(Path regionDir, int regionX, int regionZ) {
        Path mca = regionDir.resolve("r." + regionX + "." + regionZ + ".mca");
        try {
            if (!Files.isRegularFile(mca)) {
                return null;
            }
            long length = Files.size(mca);
            if (length < 4096L) {
                return null;
            }
            long mtime = Files.getLastModifiedTime(mca).toMillis();
            RegionIndex cached = REGION_INDEX.get(mca);
            if (cached != null && cached.lastModifiedMillis == mtime && cached.length == length) {
                return cached.locations;
            }
            int[] table = new int[1024];
            try (DataInputStream in = new DataInputStream(Files.newInputStream(mca))) {
                for (int i = 0; i < table.length; i++) {
                    table[i] = in.readInt();
                }
            }
            if (REGION_INDEX.size() >= MAX_CACHED_REGIONS) {
                REGION_INDEX.clear();
            }
            REGION_INDEX.put(mca, new RegionIndex(mtime, length, table));
            return table;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Drops every cached region location table (world unload / save switch). */
    public static void clearCache() {
        REGION_INDEX.clear();
    }

    /**
     * Decodes the L1 grid of one generated chunk from its {@code .mca} region file.
     *
     * @return the grid (possibly {@link ColumnarSpan.ColumnGrid#empty} for a saved but
     *         section-less chunk), or {@code null} when the chunk is not generated or its
     *         NBT cannot be decoded
     */
    public static ColumnarSpan.ColumnGrid decodeChunkL1(Path regionDir, int chunkX, int chunkZ,
                                                        LodPalette palette) {
        if (regionDir == null || palette == null) {
            return null;
        }
        DataInputStream stream;
        try {
            stream = LodDiskStore.openMcaChunkNbtStream(regionDir, chunkX, chunkZ);
        } catch (IOException | RuntimeException e) {
            return null;
        }
        if (stream == null) {
            return null;
        }
        try (stream) {
            NBTTagCompound root = CompressedStreamTools.read(stream);
            if (root == null || !root.hasKey("Level", 10)) {
                return null;
            }
            NBTTagCompound level = root.getCompoundTag("Level");
            NBTTagList sections = level.getTagList("Sections", 10);

            byte[][] blocks = new byte[16][];
            byte[][] add = new byte[16][];
            byte[][] data = new byte[16][];
            byte[][] skyLight = new byte[16][];
            byte[][] blockLight = new byte[16][];
            boolean anySection = false;
            for (int i = 0; i < sections.tagCount(); i++) {
                NBTTagCompound section = sections.getCompoundTagAt(i);
                int y = section.getByte("Y") & 0xFF;
                if (y >= 16) {
                    continue;
                }
                byte[] sectionBlocks = section.getByteArray("Blocks");
                if (sectionBlocks.length != 4096) {
                    continue;
                }
                blocks[y] = sectionBlocks;
                add[y] = section.hasKey("Add", 7) ? section.getByteArray("Add") : null;
                data[y] = section.hasKey("Data", 7) ? section.getByteArray("Data") : null;
                skyLight[y] = section.hasKey("SkyLight", 7) ? section.getByteArray("SkyLight") : null;
                blockLight[y] = section.hasKey("BlockLight", 7) ? section.getByteArray("BlockLight") : null;
                anySection = true;
            }
            if (!anySection) {
                // Saved chunk with no block sections: known-empty territory, not a miss.
                return ColumnarSpan.ColumnGrid.empty(LodColumnIngester.L1_CHUNK_COLS);
            }

            int width = LodColumnIngester.L1_CHUNK_COLS;
            int cells = width * WORLD_HEIGHT * width;
            int[] materialIds = new int[cells];
            int[] skyLights = new int[cells];
            int[] blockLights = new int[cells];
            int[] materialCache = new int[65536];
            Arrays.fill(materialCache, Integer.MIN_VALUE);

            for (int lz = 0; lz < width; lz++) {
                int bz = lz << 1;
                for (int lx = 0; lx < width; lx++) {
                    int bx = lx << 1;
                    for (int y = 0; y < WORLD_HEIGHT; y++) {
                        int sec = y >> 4;
                        byte[] sectionBlocks = blocks[sec];
                        if (sectionBlocks == null) {
                            continue;
                        }
                        int idx = ((y & 15) << 8) | (bz << 4) | bx;
                        int blockId = (sectionBlocks[idx] & 0xFF) | (nibble(add[sec], idx) << 8);
                        if (blockId == 0) {
                            continue;
                        }
                        int dense = (y * width + lz) * width + lx;
                        materialIds[dense] = resolveMaterial(blockId, nibble(data[sec], idx),
                                palette, materialCache);
                        skyLights[dense] = nibble(skyLight[sec], idx);
                        blockLights[dense] = nibble(blockLight[sec], idx);
                    }
                }
            }
            return LodColumnIngester.ingestDenseGrid(width, WORLD_HEIGHT,
                    materialIds, skyLights, blockLights, null, palette);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static int nibble(byte[] array, int index) {
        if (array == null || array.length <= (index >> 1)) {
            return 0;
        }
        int b = array[index >> 1] & 0xFF;
        return (index & 1) == 0 ? (b & 0x0F) : (b >>> 4);
    }

    private static int resolveMaterial(int blockId, int meta, LodPalette palette, int[] cache) {
        int key = (blockId << 4) | (meta & 0xF);
        int cached = cache[key];
        if (cached != Integer.MIN_VALUE) {
            return cached;
        }
        int material = LodPalette.AIR_ID;
        try {
            Block block = Block.getBlockById(blockId);
            if (block != null) {
                IBlockState state = block.getStateFromMeta(meta & 0xF);
                material = palette.idForState(state, null, null);
            }
        } catch (Throwable ignored) {
            material = LodPalette.AIR_ID;
        }
        cache[key] = material;
        return material;
    }
}
