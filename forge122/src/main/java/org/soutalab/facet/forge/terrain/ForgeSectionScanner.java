package org.soutalab.facet.forge.terrain;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.util.BitArray;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.chunk.BlockStateContainer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IBlockStatePalette;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Fills a {@link WorldSectionSnapshot} from the live world: block states as table ids, block
 * and sky light, resolved tint colours, and - when the Fluidlogged API is present - the logged
 * fluids of the section's own cells. This is the only terrain-lane class that reads the world;
 * everything downstream works on the snapshot's flat arrays.
 * <p>
 * Tint resolution: when the face table says a state takes a tint, the colour is resolved here,
 * once per (column, state, tint index) per fill and cached for the column's other cells - the client's block
 * colour handlers first (they cover biome grass/foliage/water and every modded handler), with
 * the biome's grass colour as the fallback when a handler answers "no tint" for a state the
 * model marks as tinted. Liquid states resolve through {@link #resolveLiquidTint} instead:
 * vanilla's fluid renderer applies the handlers to fluids unconditionally (keyed by block,
 * never by model tint index - a liquid's model quads carry none), so a liquid is resolved
 * whether or not its model marks it, and a handler answering "no tint" means no tint, not
 * the grass fallback. Liquid resolutions stay outside the (column, state) cache: the cache
 * holds only resolutions established as pure functions of (column, state). The one bound
 * on that sharing is R-112 (Neon ruling Q11): a state whose colour handler is custom - or
 * the flower pot, whose handler reads the tile entity at the cell - may colour each cell
 * differently, so it resolves per cell and is never cached.
 */
public final class ForgeSectionScanner {
    private ForgeSectionScanner() {
    }

    // The resolveTint share of the scan (G2-30's added instruments): fill accumulates the
    // tint resolutions of one section into locals and publishes them here at the end, so
    // the cell loop pays two clock reads per actual resolution (a P1-1 cache miss) and
    // no bracket calls at all. The driver drains both totals when it prints its
    // setup-statistics window.
    private static final AtomicLong tintNanosTotal = new AtomicLong();
    private static final AtomicLong tintCellsTotal = new AtomicLong();

    /** {@return the tint-resolution nanoseconds accumulated since the last drain}, resetting the total. */
    static long drainTintNanos() {
        return tintNanosTotal.getAndSet(0L);
    }

    /** {@return the tinted cells resolved since the last drain}, resetting the total. */
    static long drainTintCells() {
        return tintCellsTotal.getAndSet(0L);
    }

    // One-time type-based lookup of BlockStateContainer's storage, palette, and bits fields
    // (works identically under MCP dev names and SRG obfuscated runtimes without hardcoded strings).
    private static final MethodHandle BSC_STORAGE;
    private static final MethodHandle BSC_PALETTE;
    private static final MethodHandle BSC_BITS;
    static final boolean RAW_CAPTURE_AVAILABLE;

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
                    hStorage = lookup.unreflectGetter(f);
                } else if (t == IBlockStatePalette.class && hPalette == null) {
                    f.setAccessible(true);
                    hPalette = lookup.unreflectGetter(f);
                } else if (t == int.class && hBits == null) {
                    f.setAccessible(true);
                    hBits = lookup.unreflectGetter(f);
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
        RAW_CAPTURE_AVAILABLE = hStorage != null && hPalette != null && hBits != null;
    }

    /** Per-worker scratch for {@link #unpackRaw}: column tint cache + reusable MutableBlockPos. */
    private static final class WorkerUnpackScratch {
        static final int SLOTS = 1024;
        final long[] keys = new long[SLOTS];
        final int[] indices = new int[SLOTS];
        final int[] values = new int[SLOTS];
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        final TintStats tintStats = new TintStats();

        void resetTintCache() {
            Arrays.fill(keys, TINT_CACHE_EMPTY);
            tintStats.tintNanos = 0L;
            tintStats.tintCells = 0L;
        }

        int resolveColumnCached(long columnIndex, int stateId, int tintIndex,
                                IBlockAccess access, IBlockState state) {
            long key = (columnIndex << 32) | (stateId & 0xFFFFFFFFL);
            int slot = (int) ((key ^ (key >>> 33) ^ (tintIndex * 0x9E3779B9)) & (SLOTS - 1));
            int probes = 0;
            while ((keys[slot] != key || indices[slot] != tintIndex)
                    && keys[slot] != TINT_CACHE_EMPTY
                    && ++probes < 8) {
                slot = (slot + 1) & (SLOTS - 1);
            }
            if (keys[slot] == key && indices[slot] == tintIndex) {
                return values[slot];
            }
            long start = System.nanoTime();
            int tint = resolveTint(access, pos, state, tintIndex);
            tintStats.tintNanos += System.nanoTime() - start;
            tintStats.tintCells++;
            if (keys[slot] == TINT_CACHE_EMPTY) {
                keys[slot] = key;
                indices[slot] = tintIndex;
                values[slot] = tint;
            }
            return tint;
        }
    }

    private static final ThreadLocal<WorkerUnpackScratch> WORKER_SCRATCH =
            ThreadLocal.withInitial(WorkerUnpackScratch::new);

    // D11-b P1-4: the fill's working set, reused across fills instead of allocated per
    // section. Fills run on the render thread only (the driver's setup pass), so the
    // statics are single-owner; the chunk-shaped arrays are re-nulled at the head of
    // every fill before they are repopulated for the new section's neighbourhood.
    private static final net.minecraft.world.chunk.storage.ExtendedBlockStorage[][][] STORAGES =
            new net.minecraft.world.chunk.storage.ExtendedBlockStorage[3][3][3];
    private static final boolean[][][] STORAGE_EMPTY = new boolean[3][3][3];
    private static final byte[][][][] SKY_LIGHT_DATA = new byte[3][3][3][];
    private static final byte[][][][] BLOCK_LIGHT_DATA = new byte[3][3][3][];
    private static final Chunk[][] CHUNKS = new Chunk[3][3];
    private static final BlockPos.MutableBlockPos POS = new BlockPos.MutableBlockPos();

    // The fill's light fingerprint (earlyS7): computed at the end of every fill over
    // the neighbourhood the fill itself gathered, in FacetTerrainDriver's chain, so
    // the driver's build seat records the fingerprint of the data the build was
    // issued from instead of re-walking the same light arrays out of the world.
    // The presence scratch is part of the P1-4 working set: rebuilt per fill from
    // the gathered storages and chunks.
    private static final boolean[][][] STORAGE_PRESENT = new boolean[3][3][3];
    private static final boolean[][] CHUNK_PRESENT = new boolean[3][3];
    private static int lastFillFingerprint;

    /**
     * {@return the light fingerprint of the section the most recent {@link #fill}
     * scanned, over that fill's gathered light arrays}. The chain and the values
     * are FacetTerrainDriver's fingerprint contract exactly (see {@link
     * #fingerprintFromGathered}); only the data source differs - the fill's own
     * neighbourhood instead of a second world read.
     */
    static int lastFillFingerprint() {
        return lastFillFingerprint;
    }

    // D11-b P1-1: the tint column cache. Biome colours (grass, foliage, water) are a
    // function of the world column (wx, wz), so a section's 18x18 columns resolve each
    // tinted state at most once instead of once per cell; the entry key carries the
    // state id alongside the column, so a state-dependent handler (redstone's power
    // colour, say) still resolves once per distinct state in the column. The table is
    // a small open-addressed scratch, cleared per fill; tintCells/tintNanos count the
    // resolutions actually performed (the cache misses), which is the resolveTint share
    // the instruments exist to attribute. R-112 bounds the sharing: only states the
    // face table classifies as column-cacheable enter this scratch (see
    // {@link ForgeBlockFaceData#stateUsesColumnTintCache}); custom-handler states
    // resolve per cell instead.
    private static final int TINT_CACHE_SLOTS = 4096;
    private static final long TINT_CACHE_EMPTY = Long.MIN_VALUE;
    private static final long[] TINT_CACHE_KEYS = new long[TINT_CACHE_SLOTS];
    private static final int[] TINT_CACHE_INDICES = new int[TINT_CACHE_SLOTS];
    private static final int[] TINT_CACHE_VALUES = new int[TINT_CACHE_SLOTS];
    private static net.minecraft.world.World lastTintCacheWorld;
    private static ForgeBlockFaceData lastTintCacheTable;
    private static long lastTintCacheTick = Long.MIN_VALUE;

    // D11-b P1-3: the previous cell's state and its table id. Block states are
    // singletons and terrain is long runs of one state (air, stone), so the identity
    // check retires nearly every dense-id lookup in the 5,832-cell loop. The cached
    // id is the stored state's row; a state the face table flags as dynamic
    // (R-184) still resolves its actual state per cell below - only the lookup
    // and the flag read are shared by the run.
    private static IBlockState lastState;
    private static int lastStateId;
    private static boolean lastStateDynamic;

    /**
     * Render-thread fast capture of a section's 3&times;3&times;3 raw chunk arrays into a pooled
     * {@link RawSectionNeighborhood}, shifting the 5,832-cell unpacking, {@code getActualState},
     * and standard biome-column tint resolution to the mesh worker pool ({@link #unpackRaw}).
     * <p>
     * Falls back cleanly (returns {@code false}) whenever any state in the neighbourhood's
     * palettes needs live-world access that cannot run on a cloned snapshot: modded dynamic
     * models (R-143), TileEntity-bearing {@code getActualState} blocks, non-column-cacheable
     * custom tint handlers (R-112), global registry palettes (&gt;256 states in one section),
     * CTM biome capture, Fluidlogged API, or quickbench corpus capture.
     */
    static boolean captureRaw(RawSectionNeighborhood raw, WorldSectionSnapshot snapshot,
                              IBlockAccess world, ForgeBlockFaceData table,
                              FluidloggedProbe fluids,
                              int sectionX, int sectionY, int sectionZ) {
        if (!RAW_CAPTURE_AVAILABLE || !(world instanceof net.minecraft.world.World realWorld)) {
            return false;
        }
        if (QuickBenchCapture.isEnabled()) {
            return false;
        }
        TerrainCtm ctm = table.terrainCtm();
        if (ctm != null && ctm.usesBiomes) {
            return false;
        }
        if (fluids != null && fluids.present()) {
            return false;
        }
        table.refreshColumnTintCacheable();
        raw.sectionX = sectionX;
        raw.sectionY = sectionY;
        raw.sectionZ = sectionZ;
        raw.worldType = realWorld.getWorldType();

        Chunk[][] chunks = CHUNKS;
        for (int cx = 0; cx < 3; cx++) {
            for (int cz = 0; cz < 3; cz++) {
                Chunk chunk = realWorld.getChunk(sectionX + cx - 1, sectionZ + cz - 1);
                chunks[cx][cz] = chunk;
                boolean present = chunk != null;
                raw.chunkPresent[cx][cz] = present;
                if (!present) {
                    for (int sy = 0; sy < 3; sy++) {
                        raw.storagePresent[cx][cz][sy] = false;
                        raw.storageNonEmpty[cx][cz][sy] = false;
                        raw.skyLight[cx][cz][sy] = null;
                        raw.blockLight[cx][cz][sy] = null;
                    }
                    continue;
                }
                int[] hm = chunk.getHeightMap();
                if (hm != null && hm.length >= 256) {
                    System.arraycopy(hm, 0, raw.heightMaps[cx][cz], 0, 256);
                } else {
                    Arrays.fill(raw.heightMaps[cx][cz], 0);
                }
                byte[] biomes = chunk.getBiomeArray();
                if (biomes != null && biomes.length >= 256) {
                    System.arraycopy(biomes, 0, raw.biomeArrays[cx][cz], 0, 256);
                } else {
                    Arrays.fill(raw.biomeArrays[cx][cz], (byte) -1);
                }

                net.minecraft.world.chunk.storage.ExtendedBlockStorage[] sections =
                        chunk.getBlockStorageArray();
                for (int sy = 0; sy < 3; sy++) {
                    int sectionIndex = sectionY + sy - 1;
                    net.minecraft.world.chunk.storage.ExtendedBlockStorage storage =
                            (sectionIndex >= 0 && sectionIndex < sections.length)
                                    ? sections[sectionIndex] : null;
                    if (storage == null) {
                        raw.storagePresent[cx][cz][sy] = false;
                        raw.storageNonEmpty[cx][cz][sy] = false;
                        raw.skyLight[cx][cz][sy] = null;
                        raw.blockLight[cx][cz][sy] = null;
                        continue;
                    }
                    raw.storagePresent[cx][cz][sy] = true;
                    net.minecraft.world.chunk.NibbleArray sky = storage.getSkyLight();
                    byte[] skySrc = sky == null ? null : sky.getData();
                    if (skySrc != null && skySrc.length >= 2048) {
                        byte[] dst = raw.skyLightPool[cx][cz][sy];
                        System.arraycopy(skySrc, 0, dst, 0, 2048);
                        raw.skyLight[cx][cz][sy] = dst;
                    } else {
                        raw.skyLight[cx][cz][sy] = null;
                    }
                    net.minecraft.world.chunk.NibbleArray blk = storage.getBlockLight();
                    byte[] blkSrc = blk == null ? null : blk.getData();
                    if (blkSrc != null && blkSrc.length >= 2048) {
                        byte[] dst = raw.blockLightPool[cx][cz][sy];
                        System.arraycopy(blkSrc, 0, dst, 0, 2048);
                        raw.blockLight[cx][cz][sy] = dst;
                    } else {
                        raw.blockLight[cx][cz][sy] = null;
                    }

                    if (storage.isEmpty()) {
                        raw.storageNonEmpty[cx][cz][sy] = false;
                        continue;
                    }
                    BlockStateContainer data = storage.getData();
                    BitArray bitArray;
                    IBlockStatePalette palette;
                    int bits;
                    try {
                        bitArray = (BitArray) BSC_STORAGE.invoke(data);
                        palette = (IBlockStatePalette) BSC_PALETTE.invoke(data);
                        bits = (int) BSC_BITS.invoke(data);
                    } catch (Throwable ignored) {
                        return false;
                    }
                    if (bitArray == null || palette == null || bits < 1 || bits > 8) {
                        return false;
                    }
                    int paletteCap = 1 << bits;
                    IBlockState[] pStates = raw.paletteStates[cx][cz][sy];
                    int[] pIds = raw.paletteDenseIds[cx][cz][sy];
                    boolean[] pDyn = raw.paletteDynamic[cx][cz][sy];
                    for (int p = 0; p < paletteCap; p++) {
                        IBlockState s = palette.getBlockState(p);
                        if (s == null) {
                            pStates[p] = null;
                            pIds[p] = 0;
                            pDyn[p] = false;
                            continue;
                        }
                        int id = table.idOfState(s);
                        if (id < 0) {
                            id = fallbackStateId(table, s);
                        }
                        if (table.isDynamicModel(id)) {
                            return false;
                        }
                        boolean dyn = table.stateResolvesActualState(id);
                        if (dyn && s.getBlock().hasTileEntity(s)) {
                            return false;
                        }
                        if (!table.isLiquid(id)) {
                            int[] tintIndices = table.stateTintIndices(id);
                            if (tintIndices != null && !table.stateUsesColumnTintCache(id)) {
                                return false;
                            }
                        }
                        pStates[p] = s;
                        pIds[p] = id;
                        pDyn[p] = dyn;
                    }
                    if (pStates[0] == null) {
                        pStates[0] = Blocks.AIR.getDefaultState();
                    }
                    raw.paletteLengths[cx][cz][sy] = paletteCap;
                    raw.bitsPerEntry[cx][cz][sy] = bits;
                    long[] srcLongs = bitArray.getBackingLongArray();
                    long[] dstLongs = raw.ensureBacking(cx, cz, sy, srcLongs.length);
                    System.arraycopy(srcLongs, 0, dstLongs, 0, srcLongs.length);
                    raw.storageNonEmpty[cx][cz][sy] = true;
                }
            }
        }

        // Prepare snapshot header and capture static block entities on the render thread
        // (chunks[1][1].getTileEntityMap() is render-thread owned; unpackRaw preserves these).
        snapshot.fill(sectionX, sectionY, sectionZ);
        if (chunks[1][1] != null && !chunks[1][1].getTileEntityMap().isEmpty()) {
            StaticBeBaker.STORE.clearSection(sectionX, sectionY, sectionZ);
            for (net.minecraft.tileentity.TileEntity tileEntity
                    : chunks[1][1].getTileEntityMap().values()) {
                BlockPos tePos = tileEntity.getPos();
                if (tePos == null
                        || (tePos.getX() >> 4) != sectionX
                        || (tePos.getY() >> 4) != sectionY
                        || (tePos.getZ() >> 4) != sectionZ) {
                    continue;
                }
                int index = WorldSectionSnapshot.index(
                        (tePos.getX() & 15) + 1, (tePos.getY() & 15) + 1, (tePos.getZ() & 15) + 1);
                table.captureStaticBlockEntity(snapshot, index, tileEntity, world, tePos);
            }
        } else if (chunks[1][1] != null) {
            StaticBeBaker.STORE.clearSection(sectionX, sectionY, sectionZ);
        }

        lastFillFingerprint = fingerprintFromGathered(raw.chunkPresent[1][1], raw.chunkPresent,
                raw.storagePresent, raw.skyLight, raw.blockLight,
                raw::heightAt);
        return true;
    }

    /**
     * Worker-thread counterpart to {@link #captureRaw}: unpacks the cloned 3&times;3&times;3
     * raw neighbourhood into {@code snapshot}'s 5,832 flat cells using direct bit extraction,
     * pre-mapped palette dense ids, cloned light nibbles, and {@link RawSectionNeighborhood.ClonedBlockAccess}
     * for {@code getActualState} and biome-column tint resolution.
     */
    static void unpackRaw(RawSectionNeighborhood raw, WorldSectionSnapshot snapshot,
                          ForgeBlockFaceData table) {
        WorkerUnpackScratch scratch = WORKER_SCRATCH.get();
        scratch.resetTintCache();
        BlockPos.MutableBlockPos pos = scratch.pos;
        IBlockAccess access = raw.blockAccess;
        int sectionX = raw.sectionX;
        int sectionY = raw.sectionY;
        int sectionZ = raw.sectionZ;
        int baseX = sectionX * 16 - 1;
        int baseY = sectionY * 16 - 1;
        int baseZ = sectionZ * 16 - 1;

        for (int y = 0; y < WorldSectionSnapshot.SIZE; y++) {
            int wy = baseY + y;
            boolean yOutOfWorld = wy < 0 || wy > 255;
            int sy = yOutOfWorld ? 0 : (wy >> 4) - sectionY + 1;
            int ly = wy & 15;
            int lyShift = ly << 8;
            for (int z = 0; z < WorldSectionSnapshot.SIZE; z++) {
                int wz = baseZ + z;
                int cz = yOutOfWorld ? 0 : (wz >> 4) - sectionZ + 1;
                int lz = wz & 15;
                int lzShift = lyShift | (lz << 4);
                for (int x = 0; x < WorldSectionSnapshot.SIZE; x++) {
                    int wx = baseX + x;
                    int index = WorldSectionSnapshot.index(x, y, z);
                    if (yOutOfWorld) {
                        snapshot.setCell(index, 0, 0, 15, WorldSectionSnapshot.NO_TINT);
                        snapshot.setNeighborBrightness(index, false);
                        continue;
                    }
                    int cx = (wx >> 4) - sectionX + 1;
                    int lx = wx & 15;
                    if (!raw.storagePresent[cx][cz][sy]) {
                        int sky = raw.chunkPresent[cx][cz] && wy >= raw.heightAt(cx, cz, lx, lz) ? 15 : 0;
                        snapshot.setCell(index, 0, 0, sky, WorldSectionSnapshot.NO_TINT);
                        snapshot.setNeighborBrightness(index, false);
                        continue;
                    }
                    byte[] blockData = raw.blockLight[cx][cz][sy];
                    int blockLight = blockData == null ? 0 : lightNibble(blockData, lx, ly, lz);
                    byte[] skyData = raw.skyLight[cx][cz][sy];
                    int skyLight = skyData == null ? 0 : lightNibble(skyData, lx, ly, lz);
                    if (!raw.storageNonEmpty[cx][cz][sy]) {
                        snapshot.setCell(index, 0, blockLight, skyLight, WorldSectionSnapshot.NO_TINT);
                        snapshot.setNeighborBrightness(index, false);
                        continue;
                    }
                    int bits = raw.bitsPerEntry[cx][cz][sy];
                    int pIdx = RawSectionNeighborhood.getBitAt(
                            raw.backingLongs[cx][cz][sy], bits, (1L << bits) - 1L, lzShift | lx);
                    int id = raw.paletteDenseIds[cx][cz][sy][pIdx];
                    if (id == 0 && !raw.paletteDynamic[cx][cz][sy][pIdx]) {
                        snapshot.setCell(index, 0, blockLight, skyLight, WorldSectionSnapshot.NO_TINT);
                        snapshot.setNeighborBrightness(index, false);
                        continue;
                    }
                    IBlockState state = raw.paletteStates[cx][cz][sy][pIdx];
                    if (raw.paletteDynamic[cx][cz][sy][pIdx] && state != null) {
                        pos.setPos(wx, wy, wz);
                        IBlockState actual = resolveActualState(state, access, pos);
                        if (actual != state) {
                            int actualId = table.idOfState(actual);
                            if (actualId >= 0) {
                                state = actual;
                                id = actualId;
                            }
                        }
                    }
                    if (id == 0) {
                        snapshot.setCell(index, 0, blockLight, skyLight, WorldSectionSnapshot.NO_TINT);
                        snapshot.setNeighborBrightness(index, false);
                        continue;
                    }
                    int tint = WorldSectionSnapshot.NO_TINT;
                    if (table.isLiquid(id)) {
                        pos.setPos(wx, wy, wz);
                        tint = resolveTint(access, pos, state, 0);
                    } else {
                        int[] tintIndices = table.stateTintIndices(id);
                        if (tintIndices != null && state != null) {
                            pos.setPos(wx, wy, wz);
                            long column = ((long) (wx & 0xFFFF) << 16) | (wz & 0xFFFFL);
                            for (int tintIndex : tintIndices) {
                                int resolved = scratch.resolveColumnCached(column, id, tintIndex, access, state);
                                if (tintIndex == 0) {
                                    tint = resolved;
                                } else if (resolved != WorldSectionSnapshot.NO_TINT) {
                                    snapshot.setExtraTint(index, tintIndex, resolved);
                                }
                            }
                        }
                    }
                    snapshot.setCell(index, id, blockLight, skyLight, tint);
                    snapshot.setNeighborBrightness(index, table.stateUseNeighborBrightness(id));
                }
            }
        }
        tintNanosTotal.addAndGet(scratch.tintStats.tintNanos);
        tintCellsTotal.addAndGet(scratch.tintStats.tintCells);
    }

    public static void fill(WorldSectionSnapshot snapshot, IBlockAccess world,
                            ForgeBlockFaceData table, FluidloggedProbe fluids,
                            int sectionX, int sectionY, int sectionZ) {
        snapshot.fill(sectionX, sectionY, sectionZ);
        TerrainCtm ctm = table.terrainCtm();
        boolean captureBiomes = ctm != null && ctm.usesBiomes;
        if (captureBiomes) {
            snapshot.enableCtmBiomes();
        }
        // R-112 safety valve (ruling Q11-3): pick up colour handlers registered
        // after the table was built, including replacements that preserve map size.
        table.refreshColumnTintCacheable();
        // Direct chunk-storage reads. The first version of this scanner asked the world for
        // every one of the 18^3 cells (getBlockState + getCombinedLight per cell, each a
        // chunk-map lookup): ~2 ms per section on the render thread, which capped the build
        // pipeline at ~96 sections per 200 ms frame in the Gate G1 flight scene and kept the
        // warm window at ~171 ms. Reading the 3x3x3 chunk storages directly is the same
        // information the world getters return (the light rules below replicate
        // Chunk.getLightFor, including the null-storage canSeeSky rule), at array-read cost.
        net.minecraft.world.World realWorld = world instanceof net.minecraft.world.World w ? w : null;
        snapshot.setHasSkyLight(realWorld == null || realWorld.provider == null || realWorld.provider.hasSkyLight());
        // The reused working set (P1-4): the previous fill's neighbourhood is dropped
        // before this section's is gathered.
        net.minecraft.world.chunk.storage.ExtendedBlockStorage[][][] storages = STORAGES;
        // The storages' raw light bytes, in the same [cx][cz][sy] shape: the cell loop reads
        // light straight from these instead of two Chunk.getLightFor calls per cell (11,664
        // virtual calls per section). A null entry means "no array": for block light that
        // cannot happen on a live storage, and for sky light it is exactly the dimensions
        // whose provider has no sky light - the case getLightFor answers 0 for.
        byte[][][][] skyLightData = SKY_LIGHT_DATA;
        byte[][][][] blockLightData = BLOCK_LIGHT_DATA;
        Chunk[][] chunks = CHUNKS;
        for (int cx = 0; cx < 3; cx++) {
            for (int cz = 0; cz < 3; cz++) {
                chunks[cx][cz] = null;
                for (int sy = 0; sy < 3; sy++) {
                    storages[cx][cz][sy] = null;
                    STORAGE_EMPTY[cx][cz][sy] = true;
                    skyLightData[cx][cz][sy] = null;
                    blockLightData[cx][cz][sy] = null;
                }
            }
        }
        // Reuse the world-column tint cache across stacked/adjacent sections within the same
        // client tick and face table; clear whenever the world, tick, or table changes.
        long worldTick = realWorld == null ? Long.MIN_VALUE : realWorld.getTotalWorldTime();
        if (realWorld == null || realWorld != lastTintCacheWorld
                || table != lastTintCacheTable || worldTick != lastTintCacheTick) {
            clearTintCache();
            lastTintCacheWorld = realWorld;
            lastTintCacheTable = table;
            lastTintCacheTick = worldTick;
        }
        if (realWorld != null) {
            for (int cx = 0; cx < 3; cx++) {
                for (int cz = 0; cz < 3; cz++) {
                    Chunk chunk = realWorld.getChunk(sectionX + cx - 1, sectionZ + cz - 1);
                    chunks[cx][cz] = chunk;
                    if (chunk == null) {
                        continue;
                    }
                    net.minecraft.world.chunk.storage.ExtendedBlockStorage[] sections =
                            chunk.getBlockStorageArray();
                    for (int sy = 0; sy < 3; sy++) {
                        int sectionIndex = sectionY + sy - 1;
                        if (sectionIndex >= 0 && sectionIndex < sections.length) {
                            net.minecraft.world.chunk.storage.ExtendedBlockStorage storage =
                                    sections[sectionIndex];
                            storages[cx][cz][sy] = storage;
                            if (storage != null) {
                                STORAGE_EMPTY[cx][cz][sy] = storage.isEmpty();
                                net.minecraft.world.chunk.NibbleArray sky = storage.getSkyLight();
                                skyLightData[cx][cz][sy] = sky == null ? null : sky.getData();
                                net.minecraft.world.chunk.NibbleArray block = storage.getBlockLight();
                                blockLightData[cx][cz][sy] = block == null ? null : block.getData();
                            }
                        }
                    }
                }
            }
        }
        BlockPos.MutableBlockPos pos = POS;
        TintStats tintStats = new TintStats();
        int baseX = sectionX * 16 - 1;
        int baseY = sectionY * 16 - 1;
        int baseZ = sectionZ * 16 - 1;
        for (int y = 0; y < WorldSectionSnapshot.SIZE; y++) {
            int wy = baseY + y;
            boolean yOutOfWorld = realWorld == null || wy < 0 || wy > 255;
            int sy = yOutOfWorld ? 0 : (wy >> 4) - sectionY + 1;
            int ly = wy & 15;
            for (int z = 0; z < WorldSectionSnapshot.SIZE; z++) {
                int wz = baseZ + z;
                int cz = yOutOfWorld ? 0 : (wz >> 4) - sectionZ + 1;
                int lz = wz & 15;
                for (int x = 0; x < WorldSectionSnapshot.SIZE; x++) {
                    int wx = baseX + x;
                    int index = WorldSectionSnapshot.index(x, y, z);
                    if (yOutOfWorld) {
                        // Off the world (or no world handle): air, with the light the
                        // world's own out-of-range rule answers (sky full, block none).
                        snapshot.setCell(index, 0, 0, 15, WorldSectionSnapshot.NO_TINT);
                        snapshot.setNeighborBrightness(index, false);
                        continue;
                    }
                    int cx = (wx >> 4) - sectionX + 1;
                    net.minecraft.world.chunk.storage.ExtendedBlockStorage storage =
                            storages[cx][cz][sy];
                    int lx = wx & 15;
                    if (storage == null) {
                        // No storage: air. Light follows Chunk.getLightFor's null-storage
                        // rule - sky is full where the column can see the sky, else dark.
                        Chunk chunk = chunks[cx][cz];
                        int sky = chunk != null && wy >= chunk.getHeightValue(lx, lz) ? 15 : 0;
                        snapshot.setCell(index, 0, 0, sky, WorldSectionSnapshot.NO_TINT);
                        snapshot.setNeighborBrightness(index, false);
                        continue;
                    }
                    if (STORAGE_EMPTY[cx][cz][sy]) {
                        byte[] blockData = blockLightData[cx][cz][sy];
                        int blockLight = blockData == null ? 0 : lightNibble(blockData, lx, ly, lz);
                        byte[] skyData = skyLightData[cx][cz][sy];
                        int skyLight = skyData == null ? 0 : lightNibble(skyData, lx, ly, lz);
                        snapshot.setCell(index, 0, blockLight, skyLight, WorldSectionSnapshot.NO_TINT);
                        snapshot.setNeighborBrightness(index, false);
                        continue;
                    }
                    IBlockState state = storage.get(lx, ly, lz);
                    int id;
                    boolean dynamic;
                    if (state == lastState) {
                        id = lastStateId;
                        dynamic = lastStateDynamic;
                    } else {
                        id = table.idOfState(state);
                        if (id < 0) {
                            id = fallbackStateId(table, state);
                        }
                        dynamic = table.stateResolvesActualState(id);
                        lastState = state;
                        lastStateId = id;
                        lastStateDynamic = dynamic;
                    }
                    if (dynamic) {
                        // R-184: the stored state of a connection-shaped block is its
                        // metadata projection - the connections (and the stair shape,
                        // the snowy flag, ...) live only in the actual state, which
                        // owns a different row of the now-dense face table. An actual
                        // state the table does not know (a mod state carrying unlisted
                        // properties) keeps the stored state's row and state, exactly
                        // the pre-fix behaviour for that cell.
                        pos.setPos(wx, wy, wz);
                        IBlockState actual = resolveActualState(state, world, pos);
                        if (actual != state) {
                            int actualId = table.idOfState(actual);
                            if (actualId >= 0) {
                                state = actual;
                                id = actualId;
                            }
                        }
                    }
                    // The chunk's own light read, from the storage's raw NibbleArray bytes:
                    // Chunk.getLightFor's storage-present branches are exactly these reads -
                    // BLOCK is the block array's nibble, SKY is 0 when the sky array is null
                    // (a provider without sky light) and its nibble otherwise (verified
                    // against the decompiled Chunk / ExtendedBlockStorage / NibbleArray).
                    byte[] blockData = blockLightData[cx][cz][sy];
                    int blockLight = blockData == null ? 0 : lightNibble(blockData, lx, ly, lz);
                    byte[] skyData = skyLightData[cx][cz][sy];
                    int skyLight = skyData == null ? 0 : lightNibble(skyData, lx, ly, lz);
                    if (id == 0) {
                        snapshot.setCell(index, 0, blockLight, skyLight, WorldSectionSnapshot.NO_TINT);
                        snapshot.setNeighborBrightness(index, false);
                        continue;
                    }
                    if (table.isDynamicModel(id) && WorldSectionSnapshot.isInner(x, y, z)) {
                        // R-143: a dynamic model's quads depend on the extended
                        // state, which exists only here, against the live world -
                        // capture this cell's quads into the snapshot now, BEFORE
                        // the tint resolution below: the capture is also where
                        // the state's tint-index set is discovered (the table
                        // build must not query the model at all), and this
                        // cell's own tints resolve from that set. Apron cells
                        // are never emitted by the mesher, so they are not
                        // captured; their tint sets arrive via the sections they
                        // are inner to. (The R-184 flag above is a different
                        // sense of "dynamic" - actual-state resolution - and
                        // the two do not interact: the capture reads the state
                        // as resolved.)
                        pos.setPos(wx, wy, wz);
                        table.captureDynamicCell(snapshot, index, id, state, world, pos);
                    }
                    int tint = WorldSectionSnapshot.NO_TINT;
                    if (table.isLiquid(id)) {
                        // R-106: liquids resolve index zero per cell outside the column cache.
                        pos.setPos(wx, wy, wz);
                        tint = resolveTint(world, pos, state, 0);
                    } else {
                        int[] tintIndices = table.stateTintIndices(id);
                        if (tintIndices != null) {
                            pos.setPos(wx, wy, wz);
                            boolean columnCacheable = table.stateUsesColumnTintCache(id);
                            long column = ((long) (wx & 0xFFFF) << 16) | (wz & 0xFFFFL);
                            for (int tintIndex : tintIndices) {
                                int resolved = resolveTintedCell(columnCacheable, column, id, tintIndex,
                                        world, pos, state, ForgeSectionScanner::resolveTint, tintStats);
                                if (tintIndex == 0) {
                                    tint = resolved;
                                } else if (resolved != WorldSectionSnapshot.NO_TINT) {
                                    snapshot.setExtraTint(index, tintIndex, resolved);
                                }
                            }
                        }
                    }
                    if (captureBiomes && WorldSectionSnapshot.isInner(x, y, z) && !table.isAir(id)) {
                        pos.setPos(wx, wy, wz);
                        var biome = world.getBiome(pos).getRegistryName();
                        snapshot.setCtmBiome(index, biome == null ? null : biome.toString());
                    }
                    snapshot.setCell(index, id, blockLight, skyLight, tint);
                    snapshot.setNeighborBrightness(index, table.stateUseNeighborBrightness(id));
                }
            }
        }
        // The snapshot's light must become render light (what World.getCombinedLight
        // returns per cell), not the raw stored values: states that use neighbour
        // brightness take the maximum over their neighbours. That pass is pure
        // snapshot-array work, so it no longer runs here on the render thread - the
        // build worker applies it at the head of TerrainBuildScheduler.build
        // (S2-b-perf CPU-3). The fluid pass below does not touch the light arrays,
        // so moving the rule past it changes nothing.
        if (fluids != null && fluids.present() && world instanceof net.minecraft.world.World realWorld2) {
            Chunk chunk = realWorld2.getChunk(sectionX, sectionZ);
            int[] sectionFluids = fluids.sectionFluids(chunk, sectionY);
            if (sectionFluids.length == 4096) {
                for (int y = 0; y < 16; y++) {
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            int fluid = sectionFluids[x + 16 * (z + 16 * y)];
                            if (fluid != 0) {
                                IBlockState fluidState = Block.BLOCK_STATE_IDS.getByValue(fluid);
                                // The probe encodes in BLOCK_STATE_IDS space (the
                                // Fluidlogged API's own currency); the snapshot's fluid
                                // column holds face-table ids like every other cell
                                // value - the mesher reads it through BlockFaceData -
                                // so translate here, at the boundary. An undecodable or
                                // unknown fluid state records no fluid, not a wrong row.
                                int fluidId = fluidState == null ? 0 : table.idOfState(fluidState);
                                pos.setPos(baseX + x + 1, baseY + y + 1, baseZ + z + 1);
                                int fluidTint = fluidState == null ? WorldSectionSnapshot.NO_TINT
                                        : resolveTint(world, pos, fluidState, 0);
                                snapshot.setFluid(WorldSectionSnapshot.index(x + 1, y + 1, z + 1),
                                        Math.max(fluidId, 0), fluidTint);
                            }
                        }
                    }
                }
            }
        }
        // #429 section 2 producer (PERF-BUG-HUNT C-3): the section's static block
        // entities are captured after the cell loop, from the centre chunk's tile
        // entity map (the loop's own cells carry no tile-entity column). The store
        // section is cleared first so block entities removed since the previous
        // fill leave no phantom geometry claims; every tile entity the producer
        // visits then records a fresh bake or decline.
        if (realWorld != null && chunks[1][1] != null) {
            StaticBeBaker.STORE.clearSection(sectionX, sectionY, sectionZ);
            for (net.minecraft.tileentity.TileEntity tileEntity
                    : chunks[1][1].getTileEntityMap().values()) {
                BlockPos tePos = tileEntity.getPos();
                if (tePos == null
                        || (tePos.getX() >> 4) != sectionX
                        || (tePos.getY() >> 4) != sectionY
                        || (tePos.getZ() >> 4) != sectionZ) {
                    continue;
                }
                int index = WorldSectionSnapshot.index(
                        (tePos.getX() & 15) + 1, (tePos.getY() & 15) + 1, (tePos.getZ() & 15) + 1);
                table.captureStaticBlockEntity(snapshot, index, tileEntity, world, tePos);
            }
        }
        tintNanosTotal.addAndGet(tintStats.tintNanos);
        tintCellsTotal.addAndGet(tintStats.tintCells);
        for (int cx = 0; cx < 3; cx++) {
            for (int cz = 0; cz < 3; cz++) {
                CHUNK_PRESENT[cx][cz] = chunks[cx][cz] != null;
                for (int sy = 0; sy < 3; sy++) {
                    STORAGE_PRESENT[cx][cz][sy] = storages[cx][cz][sy] != null;
                }
            }
        }
        lastFillFingerprint = fingerprintFromGathered(CHUNK_PRESENT[1][1], CHUNK_PRESENT,
                STORAGE_PRESENT, skyLightData, blockLightData,
                (gx, gz, lx, lz) -> chunks[gx][gz].getHeightValue(lx, lz));
    }

    /** One chunk's height value at a local column, for {@link #fingerprintFromGathered}. */
    interface HeightAt {
        int height(int gridX, int gridZ, int localX, int localZ);
    }

    /**
     * The driver's light fingerprint computed over a gathered neighbourhood instead
     * of the live world: the same {@code hash * 31 + part} chain, the same part
     * values ({@link FacetTerrainDriver#fingerprintWords} over a present array, 3
     * for an absent one, the boundary strips through {@link
     * FacetTerrainDriver#stripHash}, 7 per absent level, 11 for an absent neighbour
     * chunk, the height strip once when any level beside the section is absent),
     * and 0 when the centre chunk itself is absent. {@code skyLight}/{@code
     * blockLight} are the gathered raw bytes in [cx][cz][sy] shape (null where the
     * storage or its array is absent); {@code storagePresent} separates an absent
     * storage (the 7 sentinel) from a present storage whose sky array is absent
     * (the 3 part), which the byte arrays alone cannot express.
     */
    static int fingerprintFromGathered(boolean centerChunkPresent, boolean[][] chunkPresent,
                                       boolean[][][] storagePresent, byte[][][][] skyLight,
                                       byte[][][][] blockLight, HeightAt heights) {
        if (!centerChunkPresent) {
            return 0;
        }
        int hash = 1;
        for (int sy = 0; sy < 3; sy++) {
            if (!storagePresent[1][1][sy]) {
                hash = hash * 31 + 7;
                continue;
            }
            hash = hash * 31 + arrayPart(skyLight[1][1][sy]);
            hash = hash * 31 + arrayPart(blockLight[1][1][sy]);
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                hash = hash * 31 + neighborFromGathered(chunkPresent, storagePresent,
                        skyLight, blockLight, heights, dx, dz);
            }
        }
        return hash;
    }

    private static int neighborFromGathered(boolean[][] chunkPresent,
                                            boolean[][][] storagePresent,
                                            byte[][][][] skyLight, byte[][][][] blockLight,
                                            HeightAt heights, int dx, int dz) {
        int cx = dx + 1;
        int cz = dz + 1;
        if (!chunkPresent[cx][cz]) {
            return 11;
        }
        int x0 = dx < 0 ? 15 : 0;
        int x1 = dx > 0 ? 0 : 15;
        int z0 = dz < 0 ? 15 : 0;
        int z1 = dz > 0 ? 0 : 15;
        int hash = 1;
        boolean anyAbsent = false;
        for (int sy = 0; sy < 3; sy++) {
            if (!storagePresent[cx][cz][sy]) {
                hash = hash * 31 + 7;
                anyAbsent = true;
                continue;
            }
            hash = hash * 31 + stripPart(skyLight[cx][cz][sy], x0, x1, z0, z1);
            hash = hash * 31 + stripPart(blockLight[cx][cz][sy], x0, x1, z0, z1);
        }
        if (anyAbsent) {
            hash = hash * 31 + heightStripFromGathered(heights, cx, cz, x0, x1, z0, z1);
        }
        return hash;
    }

    /** A whole light array's part: 3 when the array is absent, its word fingerprint otherwise. */
    private static int arrayPart(byte[] data) {
        return data == null ? 3 : FacetTerrainDriver.fingerprintWords(data);
    }

    /** A boundary strip's part: 3 when the array is absent, its strip hash otherwise. */
    private static int stripPart(byte[] data, int x0, int x1, int z0, int z1) {
        return data == null ? 3 : FacetTerrainDriver.stripHash(data, x0, x1, z0, z1);
    }

    /** The height strip's chain, over the gathered chunks' height values. */
    private static int heightStripFromGathered(HeightAt heights, int gridX, int gridZ,
                                               int x0, int x1, int z0, int z1) {
        int hash = 1;
        for (int z = z0; z <= z1; z++) {
            for (int x = x0; x <= x1; x++) {
                hash = hash * 31 + heights.height(gridX, gridZ, x, z);
            }
        }
        return hash;
    }

    /**
     * The fill-local tint accounting {@link #resolveTintedCell} accumulates into:
     * the nanoseconds spent resolving and the resolutions actually performed (the
     * P1-1 reading of the tint instruments). One instance per fill, published into
     * the drain totals at the end.
     */
    static final class TintStats {
        long tintNanos;
        long tintCells;
    }

    /** One cell's tint colour source; production passes {@link #resolveTint}. */
    interface TintSource {
        int resolve(IBlockAccess world, BlockPos pos, IBlockState state, int tintIndex);
    }

    /** Drops every cached column tint (the head of every fill, and the tests). */
    static void clearTintCache() {
        Arrays.fill(TINT_CACHE_KEYS, TINT_CACHE_EMPTY);
    }

    /**
     * One tinted cell's colour. A column-cacheable state resolves at most once per
     * (column, state, tint index) per fill through the open-addressed scratch: the probe walks
     * from the key's home slot, a full walk without a hit or an empty slot resolves
     * directly and is not cached. A state that is not column-cacheable (R-112: a
     * custom colour handler, or the flower pot) resolves on its own for every cell
     * and never touches the scratch, because its colour may depend on the cell's
     * own position. Every resolution actually performed is timed and counted into
     * {@code tintStats} - the P1-1 reading of the tint instruments, unchanged for
     * both paths.
     */
    static int resolveTintedCell(boolean columnCacheable, long columnIndex, int stateId, int tintIndex,
                                 IBlockAccess world, BlockPos pos, IBlockState state,
                                 TintSource source, TintStats tintStats) {
        if (!columnCacheable) {
            long tintStart = System.nanoTime();
            int tint = source.resolve(world, pos, state, tintIndex);
            tintStats.tintNanos += System.nanoTime() - tintStart;
            tintStats.tintCells++;
            return tint;
        }
        long key = (columnIndex << 32) | (stateId & 0xFFFFFFFFL);
        int slot = (int) ((key ^ (key >>> 33) ^ (tintIndex * 0x9E3779B9)) & (TINT_CACHE_SLOTS - 1));
        int probes = 0;
        while ((TINT_CACHE_KEYS[slot] != key || TINT_CACHE_INDICES[slot] != tintIndex)
                && TINT_CACHE_KEYS[slot] != TINT_CACHE_EMPTY
                && ++probes < 8) {
            slot = (slot + 1) & (TINT_CACHE_SLOTS - 1);
        }
        if (TINT_CACHE_KEYS[slot] == key && TINT_CACHE_INDICES[slot] == tintIndex) {
            return TINT_CACHE_VALUES[slot];
        }
        long tintStart = System.nanoTime();
        int tint = source.resolve(world, pos, state, tintIndex);
        tintStats.tintNanos += System.nanoTime() - tintStart;
        tintStats.tintCells++;
        if (TINT_CACHE_KEYS[slot] == TINT_CACHE_EMPTY) {
            TINT_CACHE_KEYS[slot] = key;
            TINT_CACHE_INDICES[slot] = tintIndex;
            TINT_CACHE_VALUES[slot] = tint;
        }
        return tint;
    }

    /**
     * One cell's light value from a {@code NibbleArray}'s raw bytes, in the array's own
     * arithmetic (decompiled {@code NibbleArray.get}): the coordinate index is
     * {@code y << 8 | z << 4 | x}, an even index is the byte's low nibble, an odd index the
     * high nibble. Package-private so the equivalence with {@code NibbleArray.get} is
     * unit-testable without a world.
     */
    static int lightNibble(byte[] data, int x, int y, int z) {
        int index = (y << 8) | (z << 4) | x;
        int b = data[index >> 1];
        return (index & 1) == 0 ? b & 15 : (b >> 4) & 15;
    }

    /**
     * The table id of a state the dense table does not contain. Chunk-stored states
     * are always valid states, so this is a mod-assembled state (an actual state
     * carrying unlisted properties, say); it degrades to its block's default-state
     * row rather than to air, and only to air when even that is unknown.
     */
    private static int fallbackStateId(ForgeBlockFaceData table, IBlockState state) {
        int id = table.idOfState(state.getBlock().getDefaultState());
        return id >= 0 ? id : 0;
    }

    /**
     * One stored cell state's actual state (R-184), as vanilla's own renderer would
     * resolve it before asking for the model. A block that throws against the live
     * world - or answers null - keeps its stored state: the cell meshes as it did
     * before actual-state resolution existed, never as air. Package-private so the
     * contract test drives it against a stub access.
     */
    static IBlockState resolveActualState(IBlockState state, IBlockAccess world, BlockPos pos) {
        try {
            IBlockState actual = state.getActualState(world, pos);
            return actual == null ? state : actual;
        } catch (Throwable ignored) {
            return state;
        }
    }

    private static int resolveTint(IBlockAccess world, BlockPos pos, IBlockState state, int tintIndex) {
        try {
            return tintFromColor(Minecraft.getMinecraft().getBlockColors()
                    .colorMultiplier(state, world, pos, tintIndex));
        } catch (Throwable ignored) {
            return WorldSectionSnapshot.NO_TINT;
        }
    }

    /** A missing or declining handler returns -1, which vanilla multiplies as white. */
    static int tintFromColor(int color) {
        return color == -1 ? WorldSectionSnapshot.NO_TINT : color & 0xFFFFFF;
    }
}
