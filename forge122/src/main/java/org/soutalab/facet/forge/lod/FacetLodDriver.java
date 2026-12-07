package org.soutalab.facet.forge.lod;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import org.soutalab.facet.core.lod.LodBudgetLimits;
import org.soutalab.facet.vulkan.FacetBackend;
import org.soutalab.facet.vulkan.terrain.lane4.LodTileGeometryRaw;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Forge-side Lane 4 LOD orchestrator (DESIGN-LANE4 §2.2, §2.4, §2.5, §3.1):
 * manages clipmap rings (L1..L3/L4) with 1.5&times;W<sub>L</sub> hysteresis quantization,
 * LRU CPU columnar cache capped by {@link LodBudgetLimits}, live chunk ingestion with 250 ms
 * edit debounce, {@link LodDiskStore} persistence, {@link LodBuildScheduler} meshing, and
 * per-frame GPU uploads + {@code nearOverlapMask16} synchronization.
 */
public final class FacetLodDriver implements AutoCloseable {

    private static final long EDIT_DEBOUNCE_MS = 250L;
    private static final int MAX_LOD_LEVEL = 3; // L1 (RD 32), L2 (RD 64), L3 (RD 128)
    // Incomplete-tile rebuild retry (q-facet-v040-0218): a tile meshed while some of its
    // chunks were unavailable (not yet ingested, LRU-evicted with the async .flod write
    // still in flight) is fixed with empty columns, and no ChunkEvent.Load ever fires
    // again for those chunks, so the dirty path can never repair it. Resident incomplete
    // tiles are therefore re-scheduled on an interval until complete or evicted.
    private static final long INCOMPLETE_RETRY_MS = 500L;
    private static final int INCOMPLETE_MAX_ATTEMPTS = 60;

    private static volatile FacetLodDriver activeInstance;
    private static volatile boolean configuredEnabled = false; // Default OFF per §6
    private static volatile int configuredDistanceChunks = 32;
    private static volatile int configuredCacheLimitMiB = 96;

    private final LodPalette palette = new LodPalette();
    private final LodColumnIngester ingester = new LodColumnIngester();
    private final LodBuildScheduler scheduler;
    private LodDiskStore diskStore;
    private LodBudgetLimits budget;

    // LRU CPU columnar cache (chunkKey -> 8x8 L1 ColumnGrid), hard-capped by budget.cpuColumnarCacheBytes()
    private final Long2ObjectLinkedOpenHashMap<ColumnarSpan.ColumnGrid> chunkCache =
            new Long2ObjectLinkedOpenHashMap<>(1024);
    private long chunkCacheBytes;

    // Resident / in-flight tile tracking: key = LodTileGeometryRaw.tileKey(level, tx, tz)
    private final LongOpenHashSet residentOrQueuedTiles = new LongOpenHashSet();
    private final Long2LongOpenHashMap dirtyL1Debounce = new Long2LongOpenHashMap();
    // Enclosing L2/L3 tiles of a changed L1 tile, rebuilt on the same debounce (seat #3b)
    private final Long2LongOpenHashMap dirtyHigherDebounce = new Long2LongOpenHashMap();
    // Tiles last assembled with missing chunks: tileKey -> {nextRetryMillis, attempts}.
    // Written on mesh worker threads (from assembleTileGrid), consumed on the frame thread.
    private final ConcurrentHashMap<Long, long[]> incompleteTiles = new ConcurrentHashMap<>();

    // Hysteresis-quantized ring centers (in tile coordinates) per level 1..MAX_LOD_LEVEL
    private final int[] ringCenterX = new int[MAX_LOD_LEVEL + 1];
    private final int[] ringCenterZ = new int[MAX_LOD_LEVEL + 1];
    private final boolean[] ringInitialized = new boolean[MAX_LOD_LEVEL + 1];

    // Supply-side discrimination counters (q-facet-v040-0627, VISSEAT-2026-12-07 section 4):
    // ring tiles that were never scheduled because no cached chunk exists for them
    // (supply stop), and ring tiles skipped by the inner-hole exclusion. Cumulative per
    // level; printed by the FACET_LOD_RING_CENSUS line so a leg can separate "the far
    // inventory starved" from "the cull dropped everything".
    private final long[] supplyMissByLevel = new long[MAX_LOD_LEVEL + 1];
    private final long[] innerHoleSkipByLevel = new long[MAX_LOD_LEVEL + 1];
    private long ringCensusFrames;

    private int currentDimension = Integer.MIN_VALUE;
    private int lastNearRenderDistance = 12;

    // Singleplayer .mca supply route: region directory of the current world, resolved on
    // the frame thread whenever the client world instance changes (null in multiplayer,
    // where no region files exist on this machine). Read by mesh worker threads through
    // getOrLoadChunk, hence volatile.
    private volatile Path mcaRegionDir;
    private World mcaRegionWorld;

    public FacetLodDriver(Path cacheDir) {
        int cores = Runtime.getRuntime().availableProcessors();
        this.budget = LodBudgetLimits.forDevice(true, configuredDistanceChunks, cores);
        this.scheduler = new LodBuildScheduler(budget.maxMeshThreads());
        this.diskStore = cacheDir != null ? new LodDiskStore(cacheDir) : null;
        this.dirtyL1Debounce.defaultReturnValue(-1L);
        this.dirtyHigherDebounce.defaultReturnValue(-1L);
        activeInstance = this;
    }

    public static FacetLodDriver activeInstance() {
        return activeInstance;
    }

    public static void configure(boolean enabled, int lodDistanceChunks, int cacheLimitMiB) {
        configuredEnabled = enabled;
        configuredDistanceChunks = Math.max(16, Math.min(256, lodDistanceChunks));
        configuredCacheLimitMiB = Math.max(24, Math.min(256, cacheLimitMiB));
        FacetLodDriver inst = activeInstance;
        if (inst != null) {
            inst.budget = LodBudgetLimits.forDevice(true, configuredDistanceChunks,
                    Runtime.getRuntime().availableProcessors());
        }
    }

    public static boolean isConfiguredEnabled() {
        return configuredEnabled;
    }

    public static int configuredDistanceChunks() {
        return configuredDistanceChunks;
    }

    public static long clearDiskCacheNow() {
        FacetLodDriver inst = activeInstance;
        if (inst == null || inst.diskStore == null) {
            return 0L;
        }
        try {
            return inst.diskStore.clearAll();
        } catch (IOException e) {
            return 0L;
        }
    }

    /**
     * Ingests a loaded Minecraft chunk at L1 (8×8 columns) into the CPU LRU cache, schedules async
     * {@code .flod} persistence on a Virtual Thread, and marks its enclosing L1 tile dirty.
     */
    public void onChunkLoaded(World world, Chunk chunk) {
        if (!configuredEnabled || world == null || chunk == null) {
            return;
        }
        int dim = world.provider.getDimension();
        ColumnarSpan.ColumnGrid grid = ingester.ingestChunkL1(world, chunk, palette);
        long cKey = chunkKey(chunk.x, chunk.z);
        putChunkCache(cKey, grid);

        if (diskStore != null) {
            final int cx = chunk.x;
            final int cz = chunk.z;
            scheduler.submitIo(() -> {
                try {
                    diskStore.writeChunk(dim, cx, cz, grid, palette);
                } catch (IOException ignored) {
                }
            });
        }

        // Mark enclosing L1 tile (4x4 chunks) for rebuild (debounced 250 ms)
        int tx = Math.floorDiv(chunk.x, 4);
        int tz = Math.floorDiv(chunk.z, 4);
        long l1Key = LodTileGeometryRaw.tileKey(1, tx, tz);
        dirtyL1Debounce.put(l1Key, System.currentTimeMillis() + EDIT_DEBOUNCE_MS);
        markEnclosingHigherTilesDirty(tx, tz);
    }

    /** Marks the enclosing L1 tile dirty after a block edit (debounced 250 ms, §2.4). */
    public void onBlockChanged(int blockX, int blockZ) {
        if (!configuredEnabled) {
            return;
        }
        int cx = blockX >> 4;
        int cz = blockZ >> 4;
        int tx = Math.floorDiv(cx, 4);
        int tz = Math.floorDiv(cz, 4);
        long l1Key = LodTileGeometryRaw.tileKey(1, tx, tz);
        dirtyL1Debounce.put(l1Key, System.currentTimeMillis() + EDIT_DEBOUNCE_MS);
        markEnclosingHigherTilesDirty(tx, tz);
    }

    /** Marks the L2/L3 tiles enclosing L1 tile {@code (l1Tx, l1Tz)} for debounced rebuild. */
    private void markEnclosingHigherTilesDirty(int l1Tx, int l1Tz) {
        long due = System.currentTimeMillis() + EDIT_DEBOUNCE_MS;
        dirtyHigherDebounce.put(
                LodTileGeometryRaw.tileKey(2, Math.floorDiv(l1Tx, 2), Math.floorDiv(l1Tz, 2)), due);
        dirtyHigherDebounce.put(
                LodTileGeometryRaw.tileKey(3, Math.floorDiv(l1Tx, 4), Math.floorDiv(l1Tz, 4)), due);
    }

    /**
     * Per-frame driver update called from {@code FacetTerrainDriver.setupTerrain} / frame start:
     * updates backend configuration, underground occlusion gate, hysteresis clipmap rings,
     * debounced L1 rebuilds, GPU tile uploads (clamped to per-frame budget), and L1 near-overlap masks.
     */
    public void updateFrame(World world, double camX, double camY, double camZ,
                            int nearRenderDistanceChunks, FacetBackend backend) {
        if (backend == null) {
            return;
        }
        this.lastNearRenderDistance = Math.max(2, nearRenderDistanceChunks);
        backend.facet$lane4Configure(configuredEnabled, configuredDistanceChunks, this.lastNearRenderDistance);
        if (!configuredEnabled || world == null) {
            return;
        }

        int dim = world.provider.getDimension();
        if (dim != currentDimension) {
            onWorldUnload(backend);
            currentDimension = dim;
        }
        if (world != mcaRegionWorld) {
            mcaRegionWorld = world;
            mcaRegionDir = resolveMcaRegionDir(dim);
        }

        // Underground complete-occlusion gate (§3.1): skyLight == 0 and covered above -> skip Lane 4
        BlockPos camBlock = new BlockPos((int) Math.floor(camX), Math.max(0, Math.min(255, (int) Math.floor(camY))),
                (int) Math.floor(camZ));
        boolean underground = false;
        try {
            int sky = world.getLightFor(EnumSkyBlock.SKY, camBlock);
            underground = (sky == 0 && !world.canSeeSky(camBlock));
        } catch (Throwable ignored) {
        }
        backend.facet$lane4SetUndergroundOccluded(underground);

        // Drain completed background meshes within per-frame upload budget
        scheduler.drainCompleted(budget, backend::facet$lane4UploadTile);

        // Process debounced L1 dirty tiles (only those currently tracked in the active ring)
        long now = System.currentTimeMillis();
        if (!dirtyL1Debounce.isEmpty()) {
            long[] keys = dirtyL1Debounce.keySet().toLongArray();
            for (long key : keys) {
                long due = dirtyL1Debounce.get(key);
                if (due >= 0L && now >= due) {
                    dirtyL1Debounce.remove(key);
                    if (residentOrQueuedTiles.contains(key)) {
                        int tx = unpackTileX(key);
                        int tz = unpackTileZ(key);
                        scheduleTileBuild(dim, 1, tx, tz, camX, camZ, backend);
                    }
                }
            }
        }
        // Process debounced enclosing L2/L3 rebuilds (seat #3b)
        if (!dirtyHigherDebounce.isEmpty()) {
            long[] keys = dirtyHigherDebounce.keySet().toLongArray();
            for (long key : keys) {
                long due = dirtyHigherDebounce.get(key);
                if (due >= 0L && now >= due) {
                    dirtyHigherDebounce.remove(key);
                    int level = (int) ((key >>> 56) & 0x7L);
                    int tx = unpackTileX(key);
                    int tz = unpackTileZ(key);
                    if (residentOrQueuedTiles.contains(key)) {
                        scheduleTileBuild(dim, level, tx, tz, camX, camZ, backend);
                    }
                }
            }
        }

        // Retry tiles that were meshed from incomplete chunk data (q-facet-v040-0218).
        // Their missing chunks produce no further dirty events, so without this loop a
        // partial tile built during fast streaming stays holed permanently.
        if (!incompleteTiles.isEmpty()) {
            for (var entry : incompleteTiles.entrySet()) {
                long key = entry.getKey();
                long[] state = entry.getValue();
                if (now < state[0]) {
                    continue;
                }
                if (!residentOrQueuedTiles.contains(key) || state[1] > INCOMPLETE_MAX_ATTEMPTS) {
                    // Evicted, or retries exhausted (chunks genuinely unavailable, e.g.
                    // ungenerated territory): stop tracking; the partial tile remains
                    // as-is, which is no worse than the pre-fix behaviour.
                    incompleteTiles.remove(key, state);
                    continue;
                }
                // Push the next retry out; assembleTileGrid re-arms or clears the entry.
                state[0] = now + INCOMPLETE_RETRY_MS;
                int level = (int) ((key >>> 56) & 0x7L);
                scheduleTileBuild(dim, level, unpackTileX(key), unpackTileZ(key), camX, camZ, backend);
            }
        }

        // Update hysteresis clipmap rings for active LOD levels
        int maxActiveLevel = configuredDistanceChunks <= 32 ? 1
                : (configuredDistanceChunks <= 64 ? 2 : MAX_LOD_LEVEL);
        for (int level = 1; level <= maxActiveLevel; level++) {
            updateClipmapRing(dim, level, camX, camZ, backend);
        }

        long frame = ++ringCensusFrames;
        if (frame == 1L || frame % RING_CENSUS_INTERVAL_FRAMES == 0L) {
            System.out.println(ringCensusLine(camX, camZ));
        }
    }

    /** Frames between FACET_LOD_RING_CENSUS prints after the first one. */
    static final long RING_CENSUS_INTERVAL_FRAMES = 600L;

    /**
     * The supply-side census line (q-facet-v040-0627): per-level ring centers next to the
     * camera chunk, resident/queued inventory per level, and the cumulative supply-miss /
     * inner-hole skip counters. Static-format helper so the shape is pinnable without a
     * device; the per-level resident counts are recomputed only on print frames.
     */
    String ringCensusLine(double camX, double camZ) {
        int[] resident = new int[MAX_LOD_LEVEL + 1];
        for (long key : residentOrQueuedTiles.toLongArray()) {
            int lvl = (int) ((key >>> 56) & 0x7L);
            if (lvl >= 1 && lvl <= MAX_LOD_LEVEL) {
                resident[lvl]++;
            }
        }
        return String.format(java.util.Locale.ROOT,
                "[Facet] FACET_LOD_RING_CENSUS camChunkX=%d camChunkZ=%d"
                        + " ringL1=%d,%d ringL2=%d,%d ringL3=%d,%d"
                        + " residentL1=%d residentL2=%d residentL3=%d"
                        + " supplyMissL1=%d supplyMissL2=%d supplyMissL3=%d"
                        + " innerHoleSkipL2=%d innerHoleSkipL3=%d",
                (int) Math.floor(camX / 16.0), (int) Math.floor(camZ / 16.0),
                ringCenterX[1], ringCenterZ[1], ringCenterX[2], ringCenterZ[2],
                ringCenterX[3], ringCenterZ[3],
                resident[1], resident[2], resident[3],
                supplyMissByLevel[1], supplyMissByLevel[2], supplyMissByLevel[3],
                innerHoleSkipByLevel[2], innerHoleSkipByLevel[3]);
    }

    void updateClipmapRing(int dim, int level, double camX, double camZ, FacetBackend backend) {
        int tileWidthBlocks = 32 << level; // L1=64, L2=128, L3=256
        int targetTx = (int) Math.floor(camX / tileWidthBlocks);
        int targetTz = (int) Math.floor(camZ / tileWidthBlocks);

        if (!ringInitialized[level]) {
            ringCenterX[level] = targetTx;
            ringCenterZ[level] = targetTz;
            ringInitialized[level] = true;
        } else {
            // 1.5 * W_L hysteresis threshold (§2.5)
            double centerWorldX = (ringCenterX[level] + 0.5) * tileWidthBlocks;
            double centerWorldZ = (ringCenterZ[level] + 0.5) * tileWidthBlocks;
            double threshold = 1.5 * tileWidthBlocks;
            boolean shifted = false;
            if (Math.abs(camX - centerWorldX) >= threshold) {
                ringCenterX[level] += (camX > centerWorldX) ? 1 : -1;
                shifted = true;
            }
            if (Math.abs(camZ - centerWorldZ) >= threshold) {
                ringCenterZ[level] += (camZ > centerWorldZ) ? 1 : -1;
                shifted = true;
            }
            if (shifted) {
                evictOutOfRing(level, backend);
            }
        }

        int radiusTiles = ringRadiusTiles(level);
        int cx = ringCenterX[level];
        int cz = ringCenterZ[level];

        for (int dz = -radiusTiles; dz <= radiusTiles; dz++) {
            for (int dx = -radiusTiles; dx <= radiusTiles; dx++) {
                // Inner-hole exclusion (seat #3a): tiles fully covered by the inner level's
                // ring are not generated or drawn again at this coarser level.
                if (level >= 2 && isCoveredByInnerRing(level, dx, dz)) {
                    innerHoleSkipByLevel[level]++;
                    continue;
                }
                int tx = cx + dx;
                int tz = cz + dz;
                long key = LodTileGeometryRaw.tileKey(level, tx, tz);
                if (level == 1 && residentOrQueuedTiles.contains(key)) {
                    // Refresh nearOverlapMask16 for resident L1 tiles
                    int mask = computeNearOverlapMask16(dim, tx, tz, backend);
                    backend.facet$lane4UpdateNearOverlapMask(1, tx, tz, mask);
                    continue;
                }
                if (!residentOrQueuedTiles.contains(key)) {
                    if (hasAnyCachedChunkForTile(dim, level, tx, tz)) {
                        residentOrQueuedTiles.add(key);
                        scheduleTileBuild(dim, level, tx, tz, camX, camZ, backend);
                    } else {
                        supplyMissByLevel[level]++;
                    }
                }
            }
        }
    }

    private void evictOutOfRing(int level, FacetBackend backend) {
        int evictRadius = ringRadiusTiles(level) + 1; // +1 tile hysteresis margin (§2.5)
        int cx = ringCenterX[level];
        int cz = ringCenterZ[level];
        long[] all = residentOrQueuedTiles.toLongArray();
        for (long key : all) {
            int lvl = (int) ((key >>> 56) & 0x7L);
            if (lvl != level) continue;
            int tx = unpackTileX(key);
            int tz = unpackTileZ(key);
            int dx = tx - cx;
            int dz = tz - cz;
            if (Math.abs(dx) > evictRadius || Math.abs(dz) > evictRadius
                    || (level >= 2 && isCoveredByInnerRing(level, dx, dz))) {
                residentOrQueuedTiles.remove(key);
                incompleteTiles.remove(key);
                backend.facet$lane4RemoveTile(level, tx, tz);
            }
        }
    }

    private void scheduleTileBuild(int dim, int level, int tx, int tz,
                                   double camX, double camZ, FacetBackend backend) {
        int tileWidthBlocks = 32 << level;
        int originX = tx * tileWidthBlocks;
        int originZ = tz * tileWidthBlocks;
        int distTiles = (int) Math.hypot(
                (originX + tileWidthBlocks * 0.5 - camX) / tileWidthBlocks,
                (originZ + tileWidthBlocks * 0.5 - camZ) / tileWidthBlocks);
        int overlapMask = level == 1 ? computeNearOverlapMask16(dim, tx, tz, backend) : 0;

        scheduler.submitMesh(level, tx, tz, originX, originZ, overlapMask, true, distTiles, palette,
                () -> assembleTileGrid(dim, level, tx, tz));
    }

    /** Records (or clears) the incomplete-tile retry state for one assembled tile. */
    private void noteTileCompleteness(int level, int tx, int tz, int missingChunks) {
        long key = LodTileGeometryRaw.tileKey(level, tx, tz);
        if (missingChunks <= 0) {
            incompleteTiles.remove(key);
            return;
        }
        incompleteTiles.compute(key, (k, prev) -> new long[]{
                System.currentTimeMillis() + INCOMPLETE_RETRY_MS,
                prev == null ? 1L : prev[1] + 1L});
    }

    private ColumnarSpan.ColumnGrid assembleTileGrid(int dim, int level, int tx, int tz) {
        if (level == 1) {
            ColumnarSpan.ColumnGrid[] chunks = new ColumnarSpan.ColumnGrid[16];
            int baseCx = tx * 4;
            int baseCz = tz * 4;
            boolean any = false;
            int missing = 0;
            for (int dz = 0; dz < 4; dz++) {
                for (int dx = 0; dx < 4; dx++) {
                    ColumnarSpan.ColumnGrid g = getOrLoadChunk(dim, baseCx + dx, baseCz + dz);
                    chunks[dz * 4 + dx] = g;
                    if (g != null) {
                        any = true;
                    } else {
                        missing++;
                    }
                }
            }
            if (!any) {
                return null;
            }
            noteTileCompleteness(1, tx, tz, missing);
            return LodColumnIngester.stitch4x4Chunks(chunks);
        }
        // Recursive 2x2 downsample from level-1 children
        ColumnarSpan.DownsampleScratch ds = scheduler.workerDownsampleScratch();
        int minThick = level == 2 ? 2 : 4;
        ColumnarSpan.ColumnGrid c00 = assembleTileGrid(dim, level - 1, tx * 2, tz * 2);
        ColumnarSpan.ColumnGrid c10 = assembleTileGrid(dim, level - 1, tx * 2 + 1, tz * 2);
        ColumnarSpan.ColumnGrid c01 = assembleTileGrid(dim, level - 1, tx * 2, tz * 2 + 1);
        ColumnarSpan.ColumnGrid c11 = assembleTileGrid(dim, level - 1, tx * 2 + 1, tz * 2 + 1);
        if (c00 == null && c10 == null && c01 == null && c11 == null) {
            return null;
        }
        int missingChildren = (c00 == null ? 1 : 0) + (c10 == null ? 1 : 0)
                + (c01 == null ? 1 : 0) + (c11 == null ? 1 : 0);
        noteTileCompleteness(level, tx, tz, missingChildren);
        ColumnarSpan.ColumnGrid[] quads = {
                c00 != null ? c00.downsample(minThick, ds) : null,
                c10 != null ? c10.downsample(minThick, ds) : null,
                c01 != null ? c01.downsample(minThick, ds) : null,
                c11 != null ? c11.downsample(minThick, ds) : null
        };
        return stitch2x2Halves(quads);
    }

    private static ColumnarSpan.ColumnGrid stitch2x2Halves(ColumnarSpan.ColumnGrid[] q2x2) {
        int tileW = 32;
        int[] offsets = new int[tileW * tileW];
        int[] lengths = new int[tileW * tileW];
        int totalSpans = 0;
        for (ColumnarSpan.ColumnGrid g : q2x2) {
            if (g != null) totalSpans += g.spans.length;
        }
        long[] spans = new long[totalSpans];
        int cursor = 0;
        for (int qz = 0; qz < 2; qz++) {
            for (int lz = 0; lz < 16; lz++) {
                int tz = qz * 16 + lz;
                for (int qx = 0; qx < 2; qx++) {
                    ColumnarSpan.ColumnGrid g = q2x2[qz * 2 + qx];
                    for (int lx = 0; lx < 16; lx++) {
                        int tx = qx * 16 + lx;
                        int tIdx = tz * tileW + tx;
                        if (g == null) {
                            offsets[tIdx] = cursor;
                            lengths[tIdx] = 0;
                        } else {
                            int cIdx = lz * 16 + lx;
                            int len = g.lengths[cIdx];
                            offsets[tIdx] = cursor;
                            lengths[tIdx] = len;
                            if (len > 0) {
                                System.arraycopy(g.spans, g.offsets[cIdx], spans, cursor, len);
                                cursor += len;
                            }
                        }
                    }
                }
            }
        }
        return new ColumnarSpan.ColumnGrid(tileW, spans, offsets, lengths);
    }

    // Mask census (LANE4-RESIDUAL-FIX §5 item 2): lets a leg count how many L1 sub-chunks
    // the near-overlap mask discards, so candidate A's contribution is measured, not guessed.
    private static long maskCensusEvaluatedSubChunks;
    private static long maskCensusDiscardedSubChunks;
    private static long maskCensusLastPrintAt;

    static long maskCensusEvaluatedSubChunks() {
        return maskCensusEvaluatedSubChunks;
    }

    static long maskCensusDiscardedSubChunks() {
        return maskCensusDiscardedSubChunks;
    }

    /**
     * Near-overlap mask, strict form (LANE4-RESIDUAL-FIX §5 item 1): a sub-chunk bit is set
     * only when Lane 1 actually covers that chunk's terrain surface — for a majority of the
     * chunk's non-empty columns, the section containing the column's topmost span must be
     * resident in Lane 1. The previous form set the bit when ANY section (including purely
     * underground / cave sections) was resident, which discarded the whole chunk's LOD
     * surface and produced the mid-band dark-slab holes on look-back after fly-through.
     * When no columnar grid exists for the chunk the LOD tile has no geometry there either,
     * so the legacy any-section fallback is harmless and kept for that case only.
     */
    int computeNearOverlapMask16(int dim, int l1TileX, int l1TileZ, FacetBackend backend) {
        int baseCx = l1TileX * 4;
        int baseCz = l1TileZ * 4;
        int mask = 0;
        for (int dz = 0; dz < 4; dz++) {
            for (int dx = 0; dx < 4; dx++) {
                int cx = baseCx + dx;
                int cz = baseCz + dz;
                if (chunkSurfaceCoveredByNear(dim, cx, cz, backend)) {
                    mask |= (1 << (dz * 4 + dx));
                }
            }
        }
        maskCensusEvaluatedSubChunks += 16;
        maskCensusDiscardedSubChunks += Integer.bitCount(mask);
        if (maskCensusEvaluatedSubChunks - maskCensusLastPrintAt >= 16384) {
            maskCensusLastPrintAt = maskCensusEvaluatedSubChunks;
            System.out.println("[Facet] FACET_LANE4_MASK_CENSUS evaluatedSubChunks="
                    + maskCensusEvaluatedSubChunks
                    + " discardedSubChunks=" + maskCensusDiscardedSubChunks);
        }
        return mask;
    }

    private boolean chunkSurfaceCoveredByNear(int dim, int cx, int cz, FacetBackend backend) {
        ColumnarSpan.ColumnGrid grid = getOrLoadChunk(dim, cx, cz);
        if (grid == null) {
            for (int sy = 0; sy < 16; sy++) {
                if (backend.facet$lane1HasSection(cx, sy, cz)) {
                    return true;
                }
            }
            return false;
        }
        int coveredColumns = 0;
        int surfaceColumns = 0;
        int w = grid.width;
        for (int z = 0; z < w; z++) {
            for (int x = 0; x < w; x++) {
                int idx = grid.columnIndex(x, z);
                int len = grid.lengths[idx];
                if (len <= 0) {
                    continue;
                }
                int topY = Integer.MIN_VALUE;
                int off = grid.offsets[idx];
                for (int i = 0; i < len; i++) {
                    int y = ColumnarSpan.yMax(grid.spans[off + i]);
                    if (y > topY) {
                        topY = y;
                    }
                }
                if (topY == Integer.MIN_VALUE) {
                    continue;
                }
                surfaceColumns++;
                if (backend.facet$lane1HasSection(cx, topY >> 4, cz)) {
                    coveredColumns++;
                }
            }
        }
        return surfaceColumns > 0 && coveredColumns * 2 >= surfaceColumns;
    }

    /**
     * Inner-hole exclusion radius, in this level's tiles, for clipmap rings at
     * {@code level >= 2}: the inner level's ring radius converted to this level's tile
     * units, shrunk by one tile as a safety margin for the per-level hysteresis centers
     * drifting apart (DIAG-LANE4 seat #3a).
     */
    int innerExcludeRadiusTiles(int level) {
        if (level < 2) {
            return 0;
        }
        return Math.max(0, ringRadiusTiles(level - 1) / 2 - 1);
    }

    /** True when ring offset {@code (dx, dz)} at {@code level} lies fully inside the inner ring. */
    boolean isCoveredByInnerRing(int level, int dx, int dz) {
        int exclude = innerExcludeRadiusTiles(level);
        return exclude > 0 && Math.abs(dx) < exclude && Math.abs(dz) < exclude;
    }

    boolean isTileResidentOrQueued(int level, int tx, int tz) {
        return residentOrQueuedTiles.contains(LodTileGeometryRaw.tileKey(level, tx, tz));
    }

    boolean hasAnyCachedChunkForTile(int dim, int level, int tx, int tz) {
        int chunksPerTile = 4 << (level - 1);
        int baseCx = tx * chunksPerTile;
        int baseCz = tz * chunksPerTile;
        synchronized (chunkCache) {
            for (int dz = 0; dz < chunksPerTile; dz++) {
                for (int dx = 0; dx < chunksPerTile; dx++) {
                    if (chunkCache.containsKey(chunkKey(baseCx + dx, baseCz + dz))) {
                        return true;
                    }
                }
            }
        }
        // RAM miss: fall back to the .flod headers so tiles persisted by an earlier run
        // schedule immediately instead of waiting for a live chunk load (seat #3b).
        if (diskStore != null && diskStore.hasAnyChunkInRegionRange(dim,
                baseCx, baseCz,
                baseCx + chunksPerTile - 1, baseCz + chunksPerTile - 1)) {
            return true;
        }
        // .flod miss: in singleplayer the integrated server's region files are the last
        // supply route — without it, no tile beyond renderDistanceChunks can ever be
        // scheduled on a fresh world (the LOD ingest seat). The probe is a cached
        // location-table lookup, cheap enough for this per-frame ring scan.
        Path regionDir = mcaRegionDir;
        if (regionDir != null) {
            for (int dz = 0; dz < chunksPerTile; dz++) {
                for (int dx = 0; dx < chunksPerTile; dx++) {
                    if (LodMcaDecoder.hasChunk(regionDir, baseCx + dx, baseCz + dz)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Resolves the Anvil region directory of the integrated server's world for
     * {@code dim} ({@code <save>/region} for the overworld, {@code <save>/DIM<dim>/region}
     * otherwise — the layout {@code AnvilSaveHandler.getChunkLoader} itself uses).
     *
     * @return the directory, or {@code null} when not in singleplayer or not yet available
     */
    private static Path resolveMcaRegionDir(int dim) {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getMinecraft();
            if (mc == null || mc.getIntegratedServer() == null) {
                return null;
            }
            net.minecraft.world.WorldServer worldServer =
                    net.minecraftforge.common.DimensionManager.getWorld(dim);
            if (worldServer == null) {
                return null;
            }
            java.io.File worldDir = worldServer.getSaveHandler().getWorldDirectory();
            if (worldDir == null) {
                return null;
            }
            Path base = worldDir.toPath();
            Path region = (dim == 0 ? base : base.resolve("DIM" + dim)).resolve("region");
            return java.nio.file.Files.isDirectory(region) ? region : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private ColumnarSpan.ColumnGrid getOrLoadChunk(int dim, int cx, int cz) {
        long key = chunkKey(cx, cz);
        synchronized (chunkCache) {
            ColumnarSpan.ColumnGrid cached = chunkCache.getAndMoveToLast(key);
            if (cached != null) {
                return cached;
            }
        }
        if (diskStore != null) {
            try {
                ColumnarSpan.ColumnGrid loaded = diskStore.readChunk(dim, cx, cz, palette);
                if (loaded != null) {
                    putChunkCache(key, loaded);
                    return loaded;
                }
            } catch (IOException ignored) {
            }
        }
        // Last supply route (singleplayer only): decode the chunk from the integrated
        // server's .mca region file. Runs on mesh worker threads, so the file I/O and
        // NBT decode stay off the frame thread. A successful decode is persisted to
        // .flod through the same async I/O path onChunkLoaded uses, so the decode is
        // paid once per chunk, not once per tile build.
        Path regionDir = mcaRegionDir;
        if (regionDir != null) {
            ColumnarSpan.ColumnGrid decoded = LodMcaDecoder.decodeChunkL1(regionDir, cx, cz, palette);
            if (decoded != null) {
                putChunkCache(key, decoded);
                if (diskStore != null) {
                    scheduler.submitIo(() -> {
                        try {
                            diskStore.writeChunk(dim, cx, cz, decoded, palette);
                        } catch (IOException ignored) {
                        }
                    });
                }
                return decoded;
            }
        }
        return null;
    }

    private void putChunkCache(long key, ColumnarSpan.ColumnGrid grid) {
        long maxBytes = Math.min(budget.cpuColumnarCacheBytes(), (long) configuredCacheLimitMiB * 1024L * 1024L);
        synchronized (chunkCache) {
            ColumnarSpan.ColumnGrid prev = chunkCache.putAndMoveToLast(key, grid);
            if (prev != null) {
                chunkCacheBytes -= prev.estimatedBytes();
            }
            chunkCacheBytes += grid.estimatedBytes();
            while (chunkCacheBytes > maxBytes && !chunkCache.isEmpty()) {
                ColumnarSpan.ColumnGrid evicted = chunkCache.removeFirst();
                if (evicted != null) {
                    chunkCacheBytes -= evicted.estimatedBytes();
                }
            }
        }
    }

    private int ringRadiusTiles(int level) {
        int chunksPerTile = 4 << (level - 1);
        int maxDistChunks = switch (level) {
            case 1 -> Math.min(32, configuredDistanceChunks);
            case 2 -> Math.min(64, configuredDistanceChunks);
            default -> configuredDistanceChunks;
        };
        return Math.max(2, (maxDistChunks + chunksPerTile - 1) / chunksPerTile);
    }

    public void onWorldUnload(FacetBackend backend) {
        scheduler.cancelAll();
        mcaRegionDir = null;
        mcaRegionWorld = null;
        LodMcaDecoder.clearCache();
        dirtyL1Debounce.clear();
        dirtyHigherDebounce.clear();
        incompleteTiles.clear();
        residentOrQueuedTiles.clear();
        for (int i = 0; i < ringInitialized.length; i++) {
            ringInitialized[i] = false;
        }
        synchronized (chunkCache) {
            chunkCache.clear();
            chunkCacheBytes = 0L;
        }
        if (backend != null) {
            backend.facet$lane4ClearWorld();
        }
    }

    public LodPalette palette() {
        return palette;
    }

    public LodBuildScheduler scheduler() {
        return scheduler;
    }

    public long chunkCacheBytes() {
        synchronized (chunkCache) {
            return chunkCacheBytes;
        }
    }

    private static long chunkKey(int cx, int cz) {
        return (((long) cx) << 32) | (cz & 0xFFFFFFFFL);
    }

    private static int unpackTileX(long tileKey) {
        int raw = (int) ((tileKey >>> 28) & 0xFFFFFFFL);
        return (raw << 4) >> 4; // sign-extend 28-bit signed int
    }

    private static int unpackTileZ(long tileKey) {
        int raw = (int) (tileKey & 0xFFFFFFFL);
        return (raw << 4) >> 4; // sign-extend 28-bit signed int
    }

    @Override
    public void close() {
        scheduler.close();
    }
}
