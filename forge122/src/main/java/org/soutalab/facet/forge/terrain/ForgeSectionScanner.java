package org.soutalab.facet.forge.terrain;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.util.BitArray;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.biome.BiomeColorHelper;
import net.minecraft.world.chunk.BlockStateContainer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IBlockStatePalette;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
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
    // Adapted to exact MethodTypes so captureRaw can invokeExact without polymorphic adaptation.
    private static final MethodHandle BSC_STORAGE;
    private static final MethodHandle BSC_PALETTE;
    private static final MethodHandle BSC_BITS;
    private static final MethodHandle LINEAR_PALETTE_SIZE;
    static final boolean RAW_CAPTURE_AVAILABLE;

    // Render-thread direct-mapped identity cache for captureRaw palette validation:
    // avoids repeated IdentityHashMap lookups, ensurePopulated, and 6 per-state flag checks
    // across the 27-section neighbourhood (terrain states repeat heavily across adjacent sections).
    private static final int RAW_STATE_CACHE_MASK = 255;
    private static final byte RAW_FLAG_DYNAMIC = 1;
    private static final byte RAW_FLAG_FALLBACK = 2;
    private static final byte RAW_FLAG_LIVE = 4;
    private static final IBlockState[] RAW_CACHE_STATES = new IBlockState[RAW_STATE_CACHE_MASK + 1];
    private static final int[] RAW_CACHE_IDS = new int[RAW_STATE_CACHE_MASK + 1];
    private static final byte[] RAW_CACHE_FLAGS = new byte[RAW_STATE_CACHE_MASK + 1];
    private static ForgeBlockFaceData rawCacheTable;
    private static long rawCacheEpoch = Long.MIN_VALUE;

    // Trial-local warm-to-capture palette scratch (render thread only): within one
    // scheduleBuilds attempt, warmNeighbourhoodStates scans the palette of every
    // cache-miss section, and captureSectionInto immediately afterwards scanned the
    // same palettes a second time. The warm scan now records the states it read here,
    // and the capture reuses them only when the section's storage, container, palette
    // and bits are all identity-identical to the recorded ones; any mismatch falls
    // back to the capture's own full palette scan, exactly as before. The scratch is
    // cleared at the start of every warm scan and consumed at the end of captureRaw,
    // so it can never outlive the attempt that filled it. Nothing between the warm
    // scan and the capture writes to the world, chunks, storages or palettes, and the
    // capture's validation, fallback, light-clone and backing-clone work is unchanged:
    // only the duplicate palette.getBlockState walk is skipped.
    private static final int WARM_SCRATCH_CAPACITY = 27;
    private static final net.minecraft.world.chunk.storage.ExtendedBlockStorage[] WARM_SCRATCH_STORAGES =
            new net.minecraft.world.chunk.storage.ExtendedBlockStorage[WARM_SCRATCH_CAPACITY];
    private static final BlockStateContainer[] WARM_SCRATCH_DATA =
            new BlockStateContainer[WARM_SCRATCH_CAPACITY];
    private static final IBlockStatePalette[] WARM_SCRATCH_PALETTES =
            new IBlockStatePalette[WARM_SCRATCH_CAPACITY];
    private static final int[] WARM_SCRATCH_BITS = new int[WARM_SCRATCH_CAPACITY];
    private static final int[] WARM_SCRATCH_SCANS = new int[WARM_SCRATCH_CAPACITY];
    private static final IBlockState[][] WARM_SCRATCH_STATES =
            new IBlockState[WARM_SCRATCH_CAPACITY][];
    private static int warmScratchCount;

    /** Drops every recorded warm palette scan; the next capture scans its palettes itself. */
    static void clearWarmPaletteScratch() {
        for (int i = 0; i < warmScratchCount; i++) {
            WARM_SCRATCH_STORAGES[i] = null;
            WARM_SCRATCH_DATA[i] = null;
            WARM_SCRATCH_PALETTES[i] = null;
            WARM_SCRATCH_STATES[i] = null;
        }
        warmScratchCount = 0;
    }

    /**
     * Reads {@code paletteScan} states out of {@code palette} once, records them in the
     * trial-local scratch under the section's identity, and returns the recorded array
     * (the warm scan prices the rows off this same array, so the warm pass itself pays
     * no extra read). When the scratch is full the states are still read and returned,
     * just not recorded, and the later capture falls back to its own scan.
     */
    static IBlockState[] recordWarmPaletteScan(
            net.minecraft.world.chunk.storage.ExtendedBlockStorage storage,
            BlockStateContainer data, IBlockStatePalette palette, int bits, int paletteScan) {
        IBlockState[] states = new IBlockState[paletteScan];
        for (int i = 0; i < paletteScan; i++) {
            states[i] = palette.getBlockState(i);
        }
        if (storage != null && warmScratchCount < WARM_SCRATCH_CAPACITY) {
            int slot = warmScratchCount++;
            WARM_SCRATCH_STORAGES[slot] = storage;
            WARM_SCRATCH_DATA[slot] = data;
            WARM_SCRATCH_PALETTES[slot] = palette;
            WARM_SCRATCH_BITS[slot] = bits;
            WARM_SCRATCH_SCANS[slot] = paletteScan;
            WARM_SCRATCH_STATES[slot] = states;
        }
        return states;
    }

    /**
     * The states the warm scan recorded for this exact section, or {@code null} when the
     * storage, container, palette, bits or scan length differ in any way from what was
     * recorded - the caller then runs its own full palette scan unchanged.
     */
    static IBlockState[] warmPaletteScratchFor(
            net.minecraft.world.chunk.storage.ExtendedBlockStorage storage,
            BlockStateContainer data, IBlockStatePalette palette, int bits, int paletteScan) {
        for (int i = 0; i < warmScratchCount; i++) {
            if (WARM_SCRATCH_STORAGES[i] == storage
                    && WARM_SCRATCH_DATA[i] == data
                    && WARM_SCRATCH_PALETTES[i] == palette
                    && WARM_SCRATCH_BITS[i] == bits
                    && WARM_SCRATCH_SCANS[i] == paletteScan) {
                return WARM_SCRATCH_STATES[i];
            }
        }
        return null;
    }

    static {
        MethodHandle hStorage = null;
        MethodHandle hPalette = null;
        MethodHandle hBits = null;
        MethodHandle hLinearSize = null;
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
            // BlockStatePaletteLinear holds two int fields: bits (declared first) and arraySize (second).
            // Only bind when the class has exactly two non-static int fields so layout cannot be misread.
            int intCount = 0;
            Field secondInt = null;
            for (Field f : net.minecraft.world.chunk.BlockStatePaletteLinear.class.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType() != int.class) {
                    continue;
                }
                intCount++;
                if (intCount == 2) {
                    secondInt = f;
                }
            }
            if (intCount == 2 && secondInt != null) {
                secondInt.setAccessible(true);
                hLinearSize = lookup.unreflectGetter(secondInt).asType(
                        MethodType.methodType(int.class, net.minecraft.world.chunk.BlockStatePaletteLinear.class));
            }
        } catch (Throwable ignored) {
            hStorage = null;
            hPalette = null;
            hBits = null;
            hLinearSize = null;
        }
        BSC_STORAGE = hStorage;
        BSC_PALETTE = hPalette;
        BSC_BITS = hBits;
        LINEAR_PALETTE_SIZE = hLinearSize;
        RAW_CAPTURE_AVAILABLE = hStorage != null && hPalette != null && hBits != null;
    }

    /**
     * The pillar cells of one fill, recorded while the snapshot fills so their
     * same-state connection masks can be settled once every cell is known (#2006).
     * Only a cell whose stored or actual state shows a pillar texture is recorded,
     * strictly behind that check, and only a recorded ring cell reads past the
     * snapshot border: a fill with no pillar texture drawn does no extra work at
     * all, and a section with no pillar cell records nothing. The mask compares
     * stored states by identity, as the CTM mod's {@code Connections.forPos} does.
     */
    private static final class PillarRecorder {
        private int[] indices = new int[16];
        private IBlockState[] states = new IBlockState[16];
        private IBlockState[] byIndex;
        private int count;

        void record(int index, IBlockState stored) {
            if (byIndex == null) {
                byIndex = new IBlockState[WorldSectionSnapshot.VOLUME];
            }
            if (byIndex[index] != null) {
                return;
            }
            if (count == indices.length) {
                indices = Arrays.copyOf(indices, count * 2);
                states = Arrays.copyOf(states, count * 2);
            }
            indices[count] = index;
            states[count] = stored;
            count++;
            byIndex[index] = stored;
        }

        /** Drops any cells a thrown fill left behind, without writing their masks. */
        void clear() {
            for (int t = 0; t < count; t++) {
                byIndex[indices[t]] = null;
                states[t] = null;
            }
            count = 0;
        }

        /**
         * Writes every recorded cell's mask into the snapshot. A neighbour inside the
         * snapshot joins only when it was recorded with the identical stored state (a
         * same-state neighbour shows the same pillar texture, so it was recorded); a
         * ring cell's neighbour past the border is read from {@code access} - the live
         * world in {@link #fill}, the cloned neighbourhood in {@link #unpackRaw}, whose
         * 3x3x3 sections cover the one block past the ring.
         */
        void finish(WorldSectionSnapshot snapshot, IBlockAccess access, BlockPos.MutableBlockPos pos,
                    int baseX, int baseY, int baseZ) {
            int size = WorldSectionSnapshot.SIZE;
            for (int t = 0; t < count; t++) {
                int index = indices[t];
                IBlockState stored = states[t];
                int x = index % size;
                int z = index / size % size;
                int y = index / (size * size);
                int mask = 0;
                for (int dir = 0; dir < TerrainDirs.COUNT; dir++) {
                    int nx = x + TerrainDirs.dx(dir);
                    int ny = y + TerrainDirs.dy(dir);
                    int nz = z + TerrainDirs.dz(dir);
                    boolean joins;
                    if (nx >= 0 && nx < size && ny >= 0 && ny < size && nz >= 0 && nz < size) {
                        joins = byIndex[WorldSectionSnapshot.index(nx, ny, nz)] == stored;
                    } else {
                        pos.setPos(baseX + nx, baseY + ny, baseZ + nz);
                        joins = access.getBlockState(pos) == stored;
                    }
                    if (joins) {
                        mask |= 1 << dir;
                    }
                }
                snapshot.setPillarMask(index, mask);
            }
            clear();
        }
    }

    /** Whether the scanner records pillar masks for this table at all. */
    private static boolean recordPillars(ForgeBlockFaceData table) {
        TerrainCtm ctm = table.terrainCtm();
        return ctm != null && ctm.hasPillars;
    }

    /** Per-worker scratch for {@link #unpackRaw}: column tint cache + reusable MutableBlockPos. */
    private static final class WorkerUnpackScratch {
        static final int SLOTS = 1024;
        final long[] keys = new long[SLOTS];
        final int[] indices = new int[SLOTS];
        final int[] values = new int[SLOTS];
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        final TintStats tintStats = new TintStats();
        final PillarRecorder pillars = new PillarRecorder();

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
    private static final PillarRecorder FILL_PILLARS = new PillarRecorder();

    // CTM biome capture scratch: a section's inner 16x16 columns each hold one biome
    // across y, so the fill asks getBiome once per non-air inner column instead of once
    // per non-air inner cell, and resolves a biome identity's registry-name string once
    // per fill. The column ready flag separates an unread column from a cached null
    // registry name, since both air cells and a nameless biome store null in the
    // snapshot. Render-thread owned like the rest of the fill working set.
    private static final int BIOME_COLUMN_COUNT = WorldSectionSnapshot.INNER * WorldSectionSnapshot.INNER;
    private static final String[] BIOME_COLUMN_NAMES = new String[BIOME_COLUMN_COUNT];
    private static final boolean[] BIOME_COLUMN_READY = new boolean[BIOME_COLUMN_COUNT];
    private static final net.minecraft.world.biome.Biome[] BIOME_IDENTITIES =
            new net.minecraft.world.biome.Biome[BIOME_COLUMN_COUNT];
    private static final String[] BIOME_IDENTITY_NAMES = new String[BIOME_COLUMN_COUNT];
    private static int biomeIdentityCount;

    // Capture-scoped biome colour sample cache for the 3x3 blend inside biome tint
    // resolution (BiomeColorHelperMixin): within one captureLiveCells call the same
    // (x, y, z, resolver) sample is asked for by up to nine neighbouring cells. Open
    // addressed with linear probing (16 probes); a probe chain that is full resolves
    // directly instead of evicting. The key packs (x, y, z) exactly as 1.12.2
    // BlockPos.toLong (x and z 26-bit, y 12-bit) plus the resolver's object identity;
    // the stamp epoch scopes every slot to the active capture, and is cleared when the
    // int stamp wraps. Render-thread owned: only the thread that called
    // beginBiomeTintSampleCache sees the cache. No world, chunk or storage reference is
    // stored - the packed coordinates and the resolver are the whole key.
    private static final int BIOME_TINT_SAMPLE_CAPACITY = 1 << 15;
    private static final int BIOME_TINT_SAMPLE_MASK = BIOME_TINT_SAMPLE_CAPACITY - 1;
    private static final int BIOME_TINT_SAMPLE_PROBES = 16;
    private static final int[] BIOME_TINT_SAMPLE_STAMPS = new int[BIOME_TINT_SAMPLE_CAPACITY];
    private static final long[] BIOME_TINT_SAMPLE_KEYS = new long[BIOME_TINT_SAMPLE_CAPACITY];
    private static final BiomeColorHelper.ColorResolver[] BIOME_TINT_SAMPLE_RESOLVERS =
            new BiomeColorHelper.ColorResolver[BIOME_TINT_SAMPLE_CAPACITY];
    private static final int[] BIOME_TINT_SAMPLE_VALUES = new int[BIOME_TINT_SAMPLE_CAPACITY];
    private static int biomeTintSampleStamp;
    private static Thread biomeTintSampleOwner;

    /** Opens a biome tint sample cache scoped to this capture, starting a new epoch. */
    public static void beginBiomeTintSampleCache() {
        int next = biomeTintSampleStamp + 1;
        if (next <= 0) {
            // int overflow: invalidate every stale slot before reusing a positive epoch
            Arrays.fill(BIOME_TINT_SAMPLE_STAMPS, 0);
            next = 1;
        }
        biomeTintSampleStamp = next;
        biomeTintSampleOwner = Thread.currentThread();
    }

    /** Closes the capture's cache; the next begin advances the epoch, so no entry survives. */
    public static void endBiomeTintSampleCache() {
        biomeTintSampleOwner = null;
    }

    /** {@return whether a biome tint sample cache is open on the calling thread}. */
    public static boolean biomeTintSampleCacheActive() {
        return biomeTintSampleOwner == Thread.currentThread();
    }

    /** Packs (x, y, z) exactly as 1.12.2 BlockPos.toLong: x 26-bit, y 12-bit, z 26-bit. */
    private static long biomeTintSampleKey(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38)
                | ((long) (y & 0xFFF) << 26)
                | (long) (z & 0x3FFFFFF);
    }

    /**
     * One biome colour sample for the 3x3 blend, served from the active capture's cache
     * when this thread owns it. A hit returns the stored int; a miss resolves once through
     * {@code resolver.getColorAtPos(blockAccess.getBiome(pos), pos)} and stores it. Calls
     * off the owning thread and a full 16-slot probe chain resolve directly.
     */
    public static int biomeTintSample(IBlockAccess blockAccess, BlockPos.MutableBlockPos pos,
                                      BiomeColorHelper.ColorResolver resolver, int x, int y, int z) {
        if (biomeTintSampleOwner != Thread.currentThread()) {
            pos.setPos(x, y, z);
            return resolver.getColorAtPos(blockAccess.getBiome(pos), pos);
        }
        long key = biomeTintSampleKey(x, y, z);
        int hash = (int) (key ^ (key >>> 32));
        hash = hash * 0x9E3779B9 + System.identityHashCode(resolver);
        int slot = hash & BIOME_TINT_SAMPLE_MASK;
        int stamp = biomeTintSampleStamp;
        int probes = 0;
        while (true) {
            if (BIOME_TINT_SAMPLE_STAMPS[slot] != stamp) {
                break;
            }
            if (BIOME_TINT_SAMPLE_KEYS[slot] == key
                    && BIOME_TINT_SAMPLE_RESOLVERS[slot] == resolver) {
                return BIOME_TINT_SAMPLE_VALUES[slot];
            }
            if (++probes >= BIOME_TINT_SAMPLE_PROBES) {
                pos.setPos(x, y, z);
                return resolver.getColorAtPos(blockAccess.getBiome(pos), pos);
            }
            slot = (slot + 1) & BIOME_TINT_SAMPLE_MASK;
        }
        pos.setPos(x, y, z);
        int color = resolver.getColorAtPos(blockAccess.getBiome(pos), pos);
        BIOME_TINT_SAMPLE_STAMPS[slot] = stamp;
        BIOME_TINT_SAMPLE_KEYS[slot] = key;
        BIOME_TINT_SAMPLE_RESOLVERS[slot] = resolver;
        BIOME_TINT_SAMPLE_VALUES[slot] = color;
        return color;
    }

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
     * Render-thread fast capture of a section's 3&times;3&times;3 raw chunk arrays into a
     * pooled {@link RawSectionNeighborhood}, shifting the 5,832-cell unpacking,
     * {@code getActualState}, and standard biome-column tint resolution to the mesh
     * worker pool ({@link #unpackRaw}) - the shared-cache form (redesign PR-2, promoted
     * to the only form by final-form Step 1): the neighbourhood is assembled as a view
     * over the {@link ClonedSectionSlice}s the cache already holds, and only the slices
     * it misses are cloned from the live world (and installed for the next overlapping
     * build). The pre-PR-2 uncached capture, which cloned the whole neighbourhood per
     * build, is deleted. The holds the assembly took live on the neighbourhood until
     * the build completes and the caller returns them through
     * {@link RawSectionCache#releaseAll}; a capture that fails or throws releases them
     * here, so the fallback to the synchronous fill starts clean.
     * <p>
     * Cells whose model (R-143) or custom tint handler (R-112) needs the live world are read
     * here, one by one, for the built section only ({@link #captureLiveCells}); the mesher
     * never emits the neighbours' cells, so a neighbour with such a state costs nothing.
     * <p>
     * Falls back cleanly (returns {@code false}) whenever any state in the neighbourhood's
     * palettes needs live-world access that cannot run on a cloned snapshot:
     * TileEntity-bearing {@code getActualState} blocks, global registry palettes
     * (&gt;256 states in one section), CTM biome capture, or quickbench
     * corpus capture. The fallback
     * conditions are evaluated per section before its slice is installed - a section
     * that needs live-world access is never cached, and its presence fails the whole
     * capture exactly as before.
     */
    static boolean captureRaw(RawSectionCache cache, RawSectionNeighborhood raw,
                              WorldSectionSnapshot snapshot,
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
        table.refreshColumnTintCacheable();
        long epoch = table.columnTintCacheEpoch();
        if (rawCacheTable != table || rawCacheEpoch != epoch) {
            Arrays.fill(RAW_CACHE_STATES, null);
            rawCacheTable = table;
            rawCacheEpoch = epoch;
        }
        raw.sectionX = sectionX;
        raw.sectionY = sectionY;
        raw.sectionZ = sectionZ;
        raw.worldType = realWorld.getWorldType();
        raw.hasSkyLight = realWorld.provider == null || realWorld.provider.hasSkyLight();

        if (cache == null) {
            // The uncached capture form is deleted (final-form Step 1); the only caller
            // always passes the shared cache, so a null here is a programming error the
            // synchronous fill absorbs like any other declined capture.
            return false;
        }
        Chunk[][] chunks = CHUNKS;
        try {
            if (!captureNeighbourhoodCached(cache, raw, realWorld, table, epoch,
                    sectionX, sectionY, sectionZ, chunks)) {
                cache.releaseAll(raw);
                return false;
            }
            captureStaticBlockEntities(snapshot, table, world, chunks, sectionX, sectionY, sectionZ);
            captureLiveCells(raw, snapshot, table, world);
            captureFluids(snapshot, table, fluids, world, chunks, sectionX, sectionY, sectionZ);
            return true;
        } catch (RuntimeException | Error failure) {
            // A capture that throws midway must not strand the holds it already took:
            // the caller's failure path returns the neighbourhood to the pool, and
            // pooled reuse never looks at the held arrays again.
            cache.releaseAll(raw);
            throw failure;
        } finally {
            // The warm palette scratch is trial-local: whichever way this capture
            // ends, the next attempt's warm scan records a fresh one.
            clearWarmPaletteScratch();
        }
    }

    /** How many palette entries a capture scans: the linear palette's live size when readable. */
    private static int paletteScanLength(IBlockStatePalette palette, int bits) {
        int paletteCap = 1 << bits;
        if (LINEAR_PALETTE_SIZE != null
                && palette instanceof net.minecraft.world.chunk.BlockStatePaletteLinear linearPalette) {
            try {
                int linearLen = (int) LINEAR_PALETTE_SIZE.invokeExact(linearPalette);
                if (linearLen >= 0 && linearLen <= paletteCap) {
                    return linearLen;
                }
            } catch (Throwable ignored) {
                // keep paletteCap bound
            }
        }
        return paletteCap;
    }

    /**
     * The cold-fill warm split (item 21, q-facet-v040-1321; background form
     * q-facet-v040-1362): answers whether every lazy face-table row of this
     * section's 3x3x3 neighbourhood palettes is populated, queueing the cold
     * ones for the table's background row warmer. A false answer means the
     * caller defers the section to a later frame instead of letting
     * {@link #captureRaw} (or the synchronous {@link #fill} fallback) pay a
     * cold row inside one frame's stAsync span.
     * <p>
     * The first form populated rows on the render thread under a per-frame
     * warm budget, but the agera join leg measured a single cold row at
     * ~90 ms of render-thread CPU (stWarmRow p95 93.9 ms / worst 107.8 ms,
     * frames=200 window, capture p95 0.6 ms and fill 0 beside it): the
     * deadline check runs before the row, so the budget could never bound
     * the row itself, and stAsync p95 stayed at 95-99 ms after PR #1167.
     * Population therefore runs on the warmer thread and this scan only
     * prices rows (palette reads and dense-id lookups) and queues them; it
     * installs nothing and takes no cache hold, so a deferred section
     * leaves no state behind but the queued rows. Sections whose slice the
     * shared cache already holds are skipped: their palette rows were
     * populated when the slice was installed. When raw capture is
     * unavailable the palette internals cannot be read either, so this
     * answers true and the old unbounded fill behaviour stands.
     */
    static boolean warmNeighbourhoodStates(RawSectionCache cache, IBlockAccess world,
            ForgeBlockFaceData table, int sectionX, int sectionY, int sectionZ) {
        // A new attempt records a fresh palette scratch; a previous attempt's
        // recordings are never carried over.
        clearWarmPaletteScratch();
        if (!RAW_CAPTURE_AVAILABLE || !(world instanceof net.minecraft.world.World realWorld)) {
            return true;
        }
        table.refreshColumnTintCacheable();
        long epoch = table.columnTintCacheEpoch();
        boolean allWarm = true;
        for (int ci = 0; ci < 9; ci++) {
            int cx = CAPTURE_COLUMN_ORDER_CX[ci];
            int cz = CAPTURE_COLUMN_ORDER_CZ[ci];
            int worldCx = sectionX + cx - 1;
            int worldCz = sectionZ + cz - 1;
            Chunk chunk = realWorld.getChunk(worldCx, worldCz);
            net.minecraft.world.chunk.storage.ExtendedBlockStorage[] sections =
                    chunk == null ? null : chunk.getBlockStorageArray();
            if (sections == null) {
                continue;
            }
            for (int sy = 0; sy < 3; sy++) {
                int sectionIndex = sectionY + sy - 1;
                if (cache != null && cache.peekSection(
                        RawSectionCache.packSection(worldCx, sectionIndex, worldCz),
                        table, epoch)) {
                    continue;
                }
                net.minecraft.world.chunk.storage.ExtendedBlockStorage storage =
                        (sectionIndex >= 0 && sectionIndex < sections.length)
                                ? sections[sectionIndex] : null;
                if (storage == null || storage.isEmpty()) {
                    continue;
                }
                BlockStateContainer data = storage.getData();
                IBlockStatePalette palette;
                int bits;
                try {
                    palette = (IBlockStatePalette) BSC_PALETTE.invokeExact(data);
                    bits = (int) BSC_BITS.invokeExact(data);
                } catch (Throwable ignored) {
                    continue;
                }
                if (palette == null || bits < 1 || bits > 8) {
                    continue;
                }
                int paletteScan = paletteScanLength(palette, bits);
                // Record the states this scan reads so the capture that follows in
                // the same attempt does not walk the same palette a second time.
                IBlockState[] scanned = recordWarmPaletteScan(storage, data, palette, bits, paletteScan);
                for (int i = 0; i < paletteScan; i++) {
                    IBlockState state = scanned[i];
                    if (state == null) {
                        continue;
                    }
                    int id = table.denseIdOfState(state);
                    if (id < 0) {
                        id = table.denseIdOfState(state.getBlock().getDefaultState());
                    }
                    if (id < 0 || table.isRowPopulated(id)) {
                        continue;
                    }
                    table.requestPopulate(id);
                    allWarm = false;
                }
            }
        }
        return allWarm;
    }

    /**
     * Prepares the snapshot header and captures static block entities on the render thread
     * (chunks[1][1].getTileEntityMap() is render-thread owned; unpackRaw preserves these).
     */
    private static void captureStaticBlockEntities(WorldSectionSnapshot snapshot,
            ForgeBlockFaceData table, IBlockAccess world, Chunk[][] chunks,
            int sectionX, int sectionY, int sectionZ) {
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
    }

    /**
     * The neighbourhood walk's column order: the centre column - the build's
     * own section's column - first, the surrounding ring after. The walk
     * abandons the capture at the first section whose palette declines, and
     * the section a build was issued for is the one whose palette is new or
     * changed; visiting its column first means a capture doomed by its own
     * section is discovered after one column instead of five, and the
     * remaining columns' captures (and their installs) are not paid inside
     * this frame's stAsync span at all. Every write the walk makes is
     * position-indexed, so the order is invisible downstream.
     */
    private static final int[] CAPTURE_COLUMN_ORDER_CX = {1, 0, 0, 0, 1, 1, 2, 2, 2};
    private static final int[] CAPTURE_COLUMN_ORDER_CZ = {1, 0, 1, 2, 0, 2, 0, 1, 2};

    /**
     * The shared-cache neighbourhood capture: for each of the 9 columns and 27
     * sections, take the slice the cache holds or clone just that one piece from the
     * live world and install it, then point the neighbourhood's leaf arrays at the
     * slices (the scalar flags are copied; they are three values per section). The
     * neighbourhood's own pools stay untouched, and every consumer downstream reads
     * the same fields it always did. Returns {@code false} on the first section whose
     * palette needs live-world access - that section is not installed, and the caller
     * releases the holds taken so far before falling back to the synchronous fill.
     * The columns are visited in {@link #CAPTURE_COLUMN_ORDER_CX} order.
     */
    private static boolean captureNeighbourhoodCached(RawSectionCache cache, RawSectionNeighborhood raw,
            net.minecraft.world.World realWorld, ForgeBlockFaceData table, long epoch,
            int sectionX, int sectionY, int sectionZ, Chunk[][] chunks) {
        if (raw.heldSlices == null) {
            raw.heldSlices = new ClonedSectionSlice[27];
            raw.heldColumns = new ClonedColumnSlice[9];
        }
        for (int ci = 0; ci < 9; ci++) {
            int cx = CAPTURE_COLUMN_ORDER_CX[ci];
            int cz = CAPTURE_COLUMN_ORDER_CZ[ci];
            {
                int worldCx = sectionX + cx - 1;
                int worldCz = sectionZ + cz - 1;
                Chunk chunk = realWorld.getChunk(worldCx, worldCz);
                chunks[cx][cz] = chunk;
                long colKey = RawSectionCache.packColumn(worldCx, worldCz);
                ClonedColumnSlice column = cache.lookupColumn(colKey);
                if (column == null) {
                    column = new ClonedColumnSlice();
                    captureColumnInto(column, chunk);
                    cache.installColumn(colKey, column);
                }
                raw.heldColumns[cx * 3 + cz] = column;
                raw.chunkPresent[cx][cz] = column.present;
                raw.heightMaps[cx][cz] = column.heightMap;
                raw.biomeArrays[cx][cz] = column.biomeArray;

                net.minecraft.world.chunk.storage.ExtendedBlockStorage[] sections =
                        chunk == null ? null : chunk.getBlockStorageArray();
                for (int sy = 0; sy < 3; sy++) {
                    int sectionIndex = sectionY + sy - 1;
                    long key = RawSectionCache.packSection(worldCx, sectionIndex, worldCz);
                    ClonedSectionSlice slice = cache.lookupSection(key, table, epoch);
                    if (slice == null) {
                        net.minecraft.world.chunk.storage.ExtendedBlockStorage storage =
                                (sections != null && sectionIndex >= 0 && sectionIndex < sections.length)
                                        ? sections[sectionIndex] : null;
                        slice = cache.acquireSection();
                        if (!captureSectionInto(slice, storage, table)) {
                            cache.recycleUnusedSection(slice);
                            return false;
                        }
                        slice.table = table;
                        slice.epoch = epoch;
                        cache.installSection(key, slice);
                    }
                    raw.heldSlices[(cx * 3 + cz) * 3 + sy] = slice;
                    viewSlice(raw, slice, cx, cz, sy);
                }
            }
        }
        return true;
    }

    /** Points one section of the neighbourhood at a slice. */
    static void viewSlice(RawSectionNeighborhood raw, ClonedSectionSlice slice, int cx, int cz, int sy) {
        raw.storagePresent[cx][cz][sy] = slice.storagePresent;
        raw.storageNonEmpty[cx][cz][sy] = slice.storageNonEmpty;
        raw.bitsPerEntry[cx][cz][sy] = slice.bitsPerEntry;
        raw.backingLongs[cx][cz][sy] = slice.backingLongs;
        raw.backingLengths[cx][cz][sy] = slice.backingLength;
        raw.paletteStates[cx][cz][sy] = slice.paletteStates;
        raw.paletteDenseIds[cx][cz][sy] = slice.paletteDenseIds;
        raw.paletteDynamic[cx][cz][sy] = slice.paletteDynamic;
        raw.paletteLive[cx][cz][sy] = slice.paletteLive;
        raw.paletteLengths[cx][cz][sy] = slice.paletteLength;
        raw.skyLight[cx][cz][sy] = slice.skyLight;
        raw.blockLight[cx][cz][sy] = slice.blockLight;
        if (cx == 1 && cz == 1 && sy == 1) {
            raw.hasLive = slice.hasLive;
        }
    }

    /** The per-column half of the direct capture, written into a {@link ClonedColumnSlice}. */
    private static void captureColumnInto(ClonedColumnSlice column, Chunk chunk) {
        column.present = chunk != null;
        if (chunk == null) {
            Arrays.fill(column.heightMap, 0);
            Arrays.fill(column.biomeArray, (byte) -1);
            return;
        }
        int[] hm = chunk.getHeightMap();
        if (hm != null && hm.length >= 256) {
            System.arraycopy(hm, 0, column.heightMap, 0, 256);
        } else {
            Arrays.fill(column.heightMap, 0);
        }
        byte[] biomes = chunk.getBiomeArray();
        if (biomes != null && biomes.length >= 256) {
            System.arraycopy(biomes, 0, column.biomeArray, 0, 256);
        } else {
            Arrays.fill(column.biomeArray, (byte) -1);
        }
    }

    /**
     * The per-section half of the direct capture, written into a {@link ClonedSectionSlice}:
     * the same reads, the same palette validation, the same fallback answers - a
     * {@code false} return is the direct form's per-section fallback (storage internals
     * unreadable, palette out of range, a state that needs live-world access), and the
     * caller drops the half-filled slice instead of installing it.
     */
    static boolean captureSectionInto(ClonedSectionSlice slice,
            net.minecraft.world.chunk.storage.ExtendedBlockStorage storage,
            ForgeBlockFaceData table) {
        // A pooled slice (or one reused directly) starts from fresh-instance
        // fields/arrays; capture always marks it dirty so the next recycle resets
        // every field it wrote.
        slice.reset();
        slice.markDirty();
        if (storage == null) {
            slice.storagePresent = false;
            slice.storageNonEmpty = false;
            slice.skyLight = null;
            slice.blockLight = null;
            return true;
        }
        slice.storagePresent = true;
        if (storage.isEmpty()) {
            // The light arrays are cloned even for an empty section: the
            // neighbourhood's consumers read border light out of them whatever
            // the section itself holds. The palette is never touched here -
            // an empty section's container is not read.
            cloneLightArrays(slice, storage);
            slice.storageNonEmpty = false;
            return true;
        }
        BlockStateContainer data = storage.getData();
        BitArray bitArray;
        IBlockStatePalette palette;
        int bits;
        try {
            bitArray = (BitArray) BSC_STORAGE.invokeExact(data);
            palette = (IBlockStatePalette) BSC_PALETTE.invokeExact(data);
            bits = (int) BSC_BITS.invokeExact(data);
        } catch (Throwable ignored) {
            return false;
        }
        if (bitArray == null || palette == null || bits < 1 || bits > 8) {
            return false;
        }
        int paletteScan = paletteScanLength(palette, bits);
        // The warm scan of this same attempt already walked this palette: reuse its
        // recorded states when the section's identity matches exactly, and run the
        // full scan below unchanged when it does not. Every validation, fallback and
        // flag decision after this read is the capture's own, as before.
        IBlockState[] warmStates = warmPaletteScratchFor(storage, data, palette, bits, paletteScan);
        IBlockState[] pStates = slice.paletteStates;
        int[] pIds = slice.paletteDenseIds;
        boolean[] pDyn = slice.paletteDynamic;
        for (int p = 0; p < paletteScan; p++) {
            IBlockState s = warmStates != null ? warmStates[p] : palette.getBlockState(p);
            if (s == null) {
                pStates[p] = null;
                pIds[p] = 0;
                pDyn[p] = false;
                slice.paletteLive[p] = false;
                continue;
            }
            int slot = (System.identityHashCode(s) * 0x9E3779B9) >>> 24;
            int id;
            byte flags;
            if (RAW_CACHE_STATES[slot] == s) {
                id = RAW_CACHE_IDS[slot];
                flags = RAW_CACHE_FLAGS[slot];
            } else {
                id = table.idOfState(s);
                if (id < 0) {
                    id = fallbackStateId(table, s);
                }
                boolean dyn = table.stateResolvesActualState(id);
                boolean fallback = dyn && s.getBlock().hasTileEntity(s);
                boolean live = table.isDynamicModel(id) || !table.isLiquid(id)
                        && table.stateTintIndices(id) != null && !table.stateUsesColumnTintCache(id);
                flags = (byte) ((dyn ? RAW_FLAG_DYNAMIC : 0) | (fallback ? RAW_FLAG_FALLBACK : 0)
                        | (live ? RAW_FLAG_LIVE : 0));
                RAW_CACHE_STATES[slot] = s;
                RAW_CACHE_IDS[slot] = id;
                RAW_CACHE_FLAGS[slot] = flags;
            }
            if ((flags & RAW_FLAG_FALLBACK) != 0) {
                return false;
            }
            pStates[p] = s;
            pIds[p] = id;
            pDyn[p] = (flags & RAW_FLAG_DYNAMIC) != 0;
            slice.paletteLive[p] = (flags & RAW_FLAG_LIVE) != 0;
            slice.hasLive |= slice.paletteLive[p];
        }
        if (paletteScan == 0 || pStates[0] == null) {
            pStates[0] = Blocks.AIR.getDefaultState();
            pIds[0] = 0;
            pDyn[0] = false;
            slice.paletteLive[0] = false;
            if (paletteScan == 0) {
                paletteScan = 1;
            }
        }
        // The palette proved capturable; only now are the arrays cloned. A
        // section that declines (the returns above) pays the palette scan
        // alone: the light clones (2x2048B, freshly allocated) and the
        // backing clone used to run before validation, so a declined slice
        // paid them and threw them away - and because a declined section is
        // never installed, every rebuild of it paid them again before the
        // caller fell back to the synchronous fill.
        cloneLightArrays(slice, storage);
        slice.paletteLength = paletteScan;
        slice.bitsPerEntry = bits;
        long[] srcLongs = bitArray.getBackingLongArray();
        long[] dstLongs = slice.ensureBacking(srcLongs.length);
        System.arraycopy(srcLongs, 0, dstLongs, 0, srcLongs.length);
        slice.storageNonEmpty = true;
        return true;
    }

    /**
     * Clones a section's sky/block light arrays into the slice. The live world's
     * arrays keep mutating, so the data is copied; a pooled slice reuses its own
     * 2048-byte capacity buffer in place, while an absent source clears the field
     * to null exactly as a fresh slice would answer.
     */
    private static void cloneLightArrays(ClonedSectionSlice slice,
            net.minecraft.world.chunk.storage.ExtendedBlockStorage storage) {
        int lightBytes = ClonedSectionSlice.LIGHT_BYTES;
        net.minecraft.world.chunk.NibbleArray sky = storage.getSkyLight();
        byte[] skySrc = sky == null ? null : sky.getData();
        if (skySrc != null && skySrc.length >= lightBytes) {
            byte[] dst = slice.skyLightBuffer();
            System.arraycopy(skySrc, 0, dst, 0, lightBytes);
        } else {
            slice.skyLight = null;
        }
        net.minecraft.world.chunk.NibbleArray blk = storage.getBlockLight();
        byte[] blkSrc = blk == null ? null : blk.getData();
        if (blkSrc != null && blkSrc.length >= lightBytes) {
            byte[] dst = slice.blockLightBuffer();
            System.arraycopy(blkSrc, 0, dst, 0, lightBytes);
        } else {
            slice.blockLight = null;
        }
    }

    /**
     * Worker-thread light fingerprint over a cloned {@link RawSectionNeighborhood},
     * shifting the 27-section light-array hash walk off the render thread's {@code stAsync} span.
     */
    static int computeRawFingerprint(RawSectionNeighborhood raw) {
        return fingerprintFromGathered(raw.chunkPresent[1][1], raw.chunkPresent,
                raw.storagePresent, raw.skyLight, raw.blockLight,
                raw::heightAt);
    }

    /**
     * Worker-thread counterpart to {@link #captureRaw}: unpacks the cloned 3&times;3&times;3
     * raw neighbourhood into {@code snapshot}'s 5,832 flat cells using direct bit extraction,
     * pre-mapped palette dense ids, cloned light nibbles, and {@link RawSectionNeighborhood.ClonedBlockAccess}
     * for {@code getActualState} and biome-column tint resolution.
     */
    static void unpackRaw(RawSectionNeighborhood raw, WorldSectionSnapshot snapshot,
                          ForgeBlockFaceData table) {
        // The fill path sets this from the provider; the worker path must
        // carry the captured fact over, or fill()'s reset leaves it true
        // in dimensions without sky light.
        snapshot.setHasSkyLight(raw.hasSkyLight);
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
        boolean recordPillars = recordPillars(table);
        if (recordPillars) {
            scratch.pillars.clear();
        }

        for (int y = 0; y < WorldSectionSnapshot.SIZE; y++) {
            int wy = baseY + y;
            if (wy < 0 || wy > 255) {
                int yBase = WorldSectionSnapshot.index(0, y, 0);
                int yEnd = yBase + WorldSectionSnapshot.SIZE * WorldSectionSnapshot.SIZE;
                for (int idx = yBase; idx < yEnd; idx++) {
                    snapshot.setCell(idx, 0, 0, 15, WorldSectionSnapshot.NO_TINT);
                    snapshot.setNeighborBrightness(idx, false);
                }
                continue;
            }
            int sy = (wy >> 4) - sectionY + 1;
            int ly = wy & 15;
            int lyShift = ly << 8;
            for (int z = 0; z < WorldSectionSnapshot.SIZE; z++) {
                int wz = baseZ + z;
                int cz = (wz >> 4) - sectionZ + 1;
                int lz = wz & 15;
                int lzShift = lyShift | (lz << 4);
                int rowBase = WorldSectionSnapshot.index(0, y, z);

                // Left apron cell (x = 0, cx = 0, lx = 15)
                unpackSingleCell(raw, snapshot, table, scratch, pos, access, recordPillars,
                        rowBase, baseX, wy, wz, 0, cz, sy, 15, lz, lzShift);

                // Center 16 cells (x = 1..16, cx = 1, lx = 0..15): hoist all 9 per-section
                // 3D array lookups and bit-unpack constants out of the X loop.
                if (!raw.storagePresent[1][cz][sy]) {
                    boolean chunkPresent = raw.chunkPresent[1][cz];
                    for (int lx = 0; lx < 16; lx++) {
                        int index = rowBase + 1 + lx;
                        int sky = chunkPresent && wy >= raw.heightAt(1, cz, lx, lz) ? 15 : 0;
                        snapshot.setCell(index, 0, 0, sky, WorldSectionSnapshot.NO_TINT);
                        snapshot.setNeighborBrightness(index, false);
                    }
                } else {
                    byte[] blockData = raw.blockLight[1][cz][sy];
                    byte[] skyData = raw.skyLight[1][cz][sy];
                    if (!raw.storageNonEmpty[1][cz][sy]) {
                        for (int lx = 0; lx < 16; lx++) {
                            int nibbleIdx = lzShift | lx;
                            int blockLight = blockData == null ? 0 : lightNibbleAt(blockData, nibbleIdx);
                            int skyLight = skyData == null ? 0 : lightNibbleAt(skyData, nibbleIdx);
                            int index = rowBase + 1 + lx;
                            snapshot.setCell(index, 0, blockLight, skyLight, WorldSectionSnapshot.NO_TINT);
                            snapshot.setNeighborBrightness(index, false);
                        }
                    } else {
                        int bits = raw.bitsPerEntry[1][cz][sy];
                        long entryMask = (1L << bits) - 1L;
                        long[] backingLongs = raw.backingLongs[1][cz][sy];
                        int[] paletteDenseIds = raw.paletteDenseIds[1][cz][sy];
                        boolean[] paletteDynamic = raw.paletteDynamic[1][cz][sy];
                        boolean[] paletteLive = raw.paletteLive[1][cz][sy];
                        IBlockState[] paletteStates = raw.paletteStates[1][cz][sy];
                        int wxBase = baseX + 1;
                        for (int lx = 0; lx < 16; lx++) {
                            int index = rowBase + 1 + lx;
                            int nibbleIdx = lzShift | lx;
                            int blockLight = blockData == null ? 0 : lightNibbleAt(blockData, nibbleIdx);
                            int skyLight = skyData == null ? 0 : lightNibbleAt(skyData, nibbleIdx);
                            int pIdx = RawSectionNeighborhood.getBitAt(backingLongs, bits, entryMask, nibbleIdx);
                            int id = paletteDenseIds[pIdx];
                            boolean isDyn = paletteDynamic[pIdx];
                            if (id == 0 && !isDyn) {
                                snapshot.setCell(index, 0, blockLight, skyLight, WorldSectionSnapshot.NO_TINT);
                                snapshot.setNeighborBrightness(index, false);
                                continue;
                            }
                            int wx = wxBase + lx;
                            IBlockState state = paletteStates[pIdx];
                            IBlockState stored = state;
                            int storedId = id;
                            if (isDyn && state != null) {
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
                                if (recordPillars && stored != null && table.isPillarState(storedId)) {
                                    scratch.pillars.record(index, stored);
                                }
                                snapshot.setCell(index, 0, blockLight, skyLight, WorldSectionSnapshot.NO_TINT);
                                snapshot.setNeighborBrightness(index, false);
                                continue;
                            }
                            finishUnpackedCell(snapshot, table, scratch, pos, access,
                                    index, wx, wy, wz, id, state, paletteLive[pIdx], blockLight, skyLight);
                            if (recordPillars && stored != null
                                    && (table.isPillarState(storedId) || table.isPillarState(id))) {
                                scratch.pillars.record(index, stored);
                            }
                        }
                    }
                }

                // Right apron cell (x = 17, cx = 2, lx = 0)
                unpackSingleCell(raw, snapshot, table, scratch, pos, access, recordPillars,
                        rowBase + 17, baseX + 17, wy, wz, 2, cz, sy, 0, lz, lzShift);
            }
        }
        if (recordPillars) {
            scratch.pillars.finish(snapshot, access, pos, baseX, baseY, baseZ);
        }
        tintNanosTotal.addAndGet(scratch.tintStats.tintNanos);
        tintCellsTotal.addAndGet(scratch.tintStats.tintCells);
    }

    private static void unpackSingleCell(RawSectionNeighborhood raw, WorldSectionSnapshot snapshot,
                                         ForgeBlockFaceData table, WorkerUnpackScratch scratch,
                                         BlockPos.MutableBlockPos pos, IBlockAccess access,
                                         boolean recordPillars,
                                         int index, int wx, int wy, int wz,
                                         int cx, int cz, int sy, int lx, int lz, int lzShift) {
        if (!raw.storagePresent[cx][cz][sy]) {
            int sky = raw.chunkPresent[cx][cz] && wy >= raw.heightAt(cx, cz, lx, lz) ? 15 : 0;
            snapshot.setCell(index, 0, 0, sky, WorldSectionSnapshot.NO_TINT);
            snapshot.setNeighborBrightness(index, false);
            return;
        }
        int nibbleIdx = lzShift | lx;
        byte[] blockData = raw.blockLight[cx][cz][sy];
        int blockLight = blockData == null ? 0 : lightNibbleAt(blockData, nibbleIdx);
        byte[] skyData = raw.skyLight[cx][cz][sy];
        int skyLight = skyData == null ? 0 : lightNibbleAt(skyData, nibbleIdx);
        if (!raw.storageNonEmpty[cx][cz][sy]) {
            snapshot.setCell(index, 0, blockLight, skyLight, WorldSectionSnapshot.NO_TINT);
            snapshot.setNeighborBrightness(index, false);
            return;
        }
        int bits = raw.bitsPerEntry[cx][cz][sy];
        int pIdx = RawSectionNeighborhood.getBitAt(
                raw.backingLongs[cx][cz][sy], bits, (1L << bits) - 1L, nibbleIdx);
        int id = raw.paletteDenseIds[cx][cz][sy][pIdx];
        boolean isDyn = raw.paletteDynamic[cx][cz][sy][pIdx];
        if (id == 0 && !isDyn) {
            snapshot.setCell(index, 0, blockLight, skyLight, WorldSectionSnapshot.NO_TINT);
            snapshot.setNeighborBrightness(index, false);
            return;
        }
        IBlockState state = raw.paletteStates[cx][cz][sy][pIdx];
        IBlockState stored = state;
        int storedId = id;
        if (isDyn && state != null) {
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
            if (recordPillars && stored != null && table.isPillarState(storedId)) {
                scratch.pillars.record(index, stored);
            }
            snapshot.setCell(index, 0, blockLight, skyLight, WorldSectionSnapshot.NO_TINT);
            snapshot.setNeighborBrightness(index, false);
            return;
        }
        finishUnpackedCell(snapshot, table, scratch, pos, access,
                index, wx, wy, wz, id, state, raw.paletteLive[cx][cz][sy][pIdx], blockLight, skyLight);
        if (recordPillars && stored != null
                && (table.isPillarState(storedId) || table.isPillarState(id))) {
            scratch.pillars.record(index, stored);
        }
    }

    /**
     * Reads the built section's live cells from the world, on the render thread: the quads of a
     * dynamic model and the colours of a custom tint handler, exactly as {@link #fill} reads
     * them. {@link #unpackRaw} does every other cell on a worker and takes these tints from the
     * snapshot.
     */
    static void captureLiveCells(RawSectionNeighborhood raw, WorldSectionSnapshot snapshot,
                                 ForgeBlockFaceData table, IBlockAccess world) {
        if (!raw.hasLive) {
            return;
        }
        int bits = raw.bitsPerEntry[1][1][1];
        long entryMask = (1L << bits) - 1L;
        long[] longs = raw.backingLongs[1][1][1];
        boolean[] live = raw.paletteLive[1][1][1];
        BlockPos.MutableBlockPos pos = POS;
        beginBiomeTintSampleCache();
        try {
            for (int cell = 0; cell < 4096; cell++) {
                int p = RawSectionNeighborhood.getBitAt(longs, bits, entryMask, cell);
                if (!live[p]) {
                    continue;
                }
                int x = cell & 15;
                int y = cell >> 8;
                int z = (cell >> 4) & 15;
                pos.setPos((raw.sectionX << 4) + x, (raw.sectionY << 4) + y, (raw.sectionZ << 4) + z);
                IBlockState state = raw.paletteStates[1][1][1][p];
                int id = raw.paletteDenseIds[1][1][1][p];
                if (raw.paletteDynamic[1][1][1][p]) {
                    IBlockState actual = resolveActualState(state, world, pos);
                    int actualId = actual == state ? id : table.idOfState(actual);
                    if (actualId >= 0) {
                        state = actual;
                        id = actualId;
                    }
                }
                int index = WorldSectionSnapshot.index(x + 1, y + 1, z + 1);
                if (table.isDynamicModel(id)) {
                    // Before the tints: the capture is where the state's tint indices are found.
                    table.captureDynamicCell(snapshot, index, id, state, world, pos);
                }
                int[] tintIndices = table.isLiquid(id) ? null : table.stateTintIndices(id);
                if (tintIndices != null) {
                    for (int tintIndex : tintIndices) {
                        snapshot.setExtraTint(index, tintIndex, resolveTint(world, pos, state, tintIndex));
                    }
                }
            }
        } finally {
            endBiomeTintSampleCache();
        }
    }

    /**
     * Reads the fluids the Fluidlogged API keeps inside blocks, on the render thread. The apron is
     * read too: a fluid on the section's border joins the one next door. Both capture forms end
     * here, and {@link #unpackRaw} leaves the snapshot's fluids alone.
     */
    static void captureFluids(WorldSectionSnapshot snapshot, ForgeBlockFaceData table,
                                      FluidloggedProbe fluids, IBlockAccess world, Chunk[][] chunks,
                                      int sectionX, int sectionY, int sectionZ) {
        if (fluids == null || !fluids.present()) {
            return;
        }
        for (int cx = 0; cx < 3; cx++) {
            for (int cz = 0; cz < 3; cz++) {
                int baseX = (cx - 1) * 16 + 1;
                int baseZ = (cz - 1) * 16 + 1;
                FluidloggedProbe.Sink sink = (lx, wy, lz, fluid) -> {
                    int x = baseX + lx;
                    int y = wy - (sectionY << 4) + 1;
                    int z = baseZ + lz;
                    int id = table.idOfState(fluid);
                    if (id <= 0 || x < 0 || x >= WorldSectionSnapshot.SIZE || y < 0
                            || y >= WorldSectionSnapshot.SIZE || z < 0 || z >= WorldSectionSnapshot.SIZE) {
                        return;
                    }
                    int tint = WorldSectionSnapshot.NO_TINT;
                    if (WorldSectionSnapshot.isInner(x, y, z)) {
                        POS.setPos((sectionX << 4) + x - 1, wy, (sectionZ << 4) + z - 1);
                        tint = resolveTint(world, POS, fluid, 0);
                    }
                    snapshot.setFluid(WorldSectionSnapshot.index(x, y, z), id, tint);
                };
                fluids.forEachFluid(chunks[cx][cz], Math.max(sectionY - 1, 0), Math.min(sectionY + 1, 15), sink);
            }
        }
    }

    private static void finishUnpackedCell(WorldSectionSnapshot snapshot, ForgeBlockFaceData table,
                                           WorkerUnpackScratch scratch, BlockPos.MutableBlockPos pos,
                                           IBlockAccess access, int index, int wx, int wy, int wz,
                                           int id, IBlockState state, boolean live,
                                           int blockLight, int skyLight) {
        int tint = WorldSectionSnapshot.NO_TINT;
        if (table.isLiquid(id)) {
            pos.setPos(wx, wy, wz);
            if (table.stateUsesColumnTintCache(id)) {
                long column = ((long) (wx & 0xFFFF) << 16) | (wz & 0xFFFFL);
                tint = scratch.resolveColumnCached(column, id, 0, access, state);
            } else {
                tint = resolveTint(access, pos, state, 0);
            }
        } else {
            int[] tintIndices = table.stateTintIndices(id);
            if (tintIndices != null && state != null) {
                pos.setPos(wx, wy, wz);
                long column = ((long) (wx & 0xFFFF) << 16) | (wz & 0xFFFFL);
                for (int tintIndex : tintIndices) {
                    int resolved = live ? snapshot.liveTintAt(index, tintIndex)
                            : scratch.resolveColumnCached(column, id, tintIndex, access, state);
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

    private static int lightNibbleAt(byte[] data, int index) {
        int b = data[index >> 1];
        return (index & 1) == 0 ? b & 15 : (b >> 4) & 15;
    }

    public static void fill(WorldSectionSnapshot snapshot, IBlockAccess world,
                            ForgeBlockFaceData table, FluidloggedProbe fluids,
                            int sectionX, int sectionY, int sectionZ) {
        snapshot.fill(sectionX, sectionY, sectionZ);
        TerrainCtm ctm = table.terrainCtm();
        boolean captureBiomes = ctm != null && ctm.usesBiomes;
        boolean recordPillars = ctm != null && ctm.hasPillars;
        if (recordPillars) {
            FILL_PILLARS.clear();
        }
        if (captureBiomes) {
            snapshot.enableCtmBiomes();
            Arrays.fill(BIOME_COLUMN_READY, false);
            biomeIdentityCount = 0;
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
                    IBlockState stored = state;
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
                    int storedId = id;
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
                    if (recordPillars
                            && (table.isPillarState(storedId) || table.isPillarState(id))) {
                        FILL_PILLARS.record(index, stored);
                    }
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
                        // Liquids resolve tint index 0; reuse the column cache whenever the
                        // block's colour handler is Y-independent (e.g. vanilla water).
                        pos.setPos(wx, wy, wz);
                        boolean columnCacheable = table.stateUsesColumnTintCache(id);
                        long column = ((long) (wx & 0xFFFF) << 16) | (wz & 0xFFFFL);
                        tint = resolveTintedCell(columnCacheable, column, id, 0,
                                world, pos, state, ForgeSectionScanner::resolveTint, tintStats);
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
                        int column = (z - 1) * WorldSectionSnapshot.INNER + (x - 1);
                        String biomeName;
                        if (BIOME_COLUMN_READY[column]) {
                            biomeName = BIOME_COLUMN_NAMES[column];
                        } else {
                            pos.setPos(wx, wy, wz);
                            biomeName = ctmBiomeName(world.getBiome(pos));
                            BIOME_COLUMN_NAMES[column] = biomeName;
                            BIOME_COLUMN_READY[column] = true;
                        }
                        snapshot.setCtmBiome(index, biomeName);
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
        if (recordPillars) {
            FILL_PILLARS.finish(snapshot, world, pos,
                    sectionX * 16 - 1, sectionY * 16 - 1, sectionZ * 16 - 1);
        }
        captureFluids(snapshot, table, fluids, world, chunks, sectionX, sectionY, sectionZ);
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
     * The registry-name string of one biome identity for the current fill: the first
     * column asking for an identity resolves its name once, and later columns (or other
     * y cells) reuse the cached value, including a null registry name. The identity
     * table holds at most one entry per inner column, so a fill cannot overflow it.
     */
    private static String ctmBiomeName(net.minecraft.world.biome.Biome biome) {
        for (int i = 0; i < biomeIdentityCount; i++) {
            if (BIOME_IDENTITIES[i] == biome) {
                return BIOME_IDENTITY_NAMES[i];
            }
        }
        var location = biome.getRegistryName();
        String name = location == null ? null : location.toString();
        if (biomeIdentityCount < BIOME_IDENTITIES.length) {
            BIOME_IDENTITIES[biomeIdentityCount] = biome;
            BIOME_IDENTITY_NAMES[biomeIdentityCount] = name;
            biomeIdentityCount++;
        }
        return name;
    }

    private static void clearBiomeScratch() {
        Arrays.fill(BIOME_COLUMN_READY, false);
        Arrays.fill(BIOME_COLUMN_NAMES, null);
        Arrays.fill(BIOME_IDENTITIES, null);
        Arrays.fill(BIOME_IDENTITY_NAMES, null);
        biomeIdentityCount = 0;
    }

    /**
     * Releases every world- or chunk-derived reference held by the scanner's reusable
     * working set: the gathered neighbourhood ({@link #CHUNKS}, {@link #STORAGES},
     * {@link #SKY_LIGHT_DATA}, {@link #BLOCK_LIGHT_DATA} and their presence flags), the
     * column tint cache and its world/table/tick key, the fill's last-cell state and
     * fingerprint scratch, and the warm-capture palette scratch. The driver's fill and
     * raw-capture passes otherwise leave these populated until the next fill, which
     * would pin an unloaded world's chunks through {@code Chunk.world}.
     * <p>
     * The working set is render-thread owned: fills and raw captures run only from the
     * driver's render-thread setup pass. The worker-side unpack path uses only
     * {@link #WORKER_SCRATCH} (per-thread primitive tint keys/values and a mutable
     * position, none retaining a world, chunk, or storage), so this boundary reset does
     * not race worker builds still draining for the retired world.
     */
    public static void resetWorldState() {
        clearWarmPaletteScratch();
        clearTintCache();
        clearBiomeScratch();
        lastTintCacheWorld = null;
        lastTintCacheTable = null;
        lastTintCacheTick = Long.MIN_VALUE;
        lastFillFingerprint = 0;
        lastState = null;
        lastStateId = 0;
        lastStateDynamic = false;
        FILL_PILLARS.clear();
        for (int cx = 0; cx < 3; cx++) {
            for (int cz = 0; cz < 3; cz++) {
                CHUNKS[cx][cz] = null;
                CHUNK_PRESENT[cx][cz] = false;
                for (int sy = 0; sy < 3; sy++) {
                    STORAGES[cx][cz][sy] = null;
                    STORAGE_EMPTY[cx][cz][sy] = true;
                    SKY_LIGHT_DATA[cx][cz][sy] = null;
                    BLOCK_LIGHT_DATA[cx][cz][sy] = null;
                    STORAGE_PRESENT[cx][cz][sy] = false;
                }
            }
        }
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
