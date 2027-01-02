package org.soutalab.facet.forge.terrain;

import org.soutalab.facet.core.geometry.GeneralQuad;
import org.soutalab.facet.core.geometry.PackedAxisQuad;
import org.soutalab.facet.vulkan.terrain.lane1.StagedSectionUpload;
import org.soutalab.facet.vulkan.terrain.lane1.StagingChunk;
import org.soutalab.facet.vulkan.terrain.lane1.StagingChunkPool;
import org.soutalab.facet.vulkan.terrain.lane1.TerrainSectionStore;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The worker-side serializer of the zero-copy staging path (final-form Step 5,
 * probe {@code facet.terrain.zeroCopyStaging}): after a build's face buckets and
 * translucent metadata are prepared, the build's slab payload is written straight
 * into a {@link StagingChunk} - a slice of the pool's persistently mapped buffer -
 * in exactly the run layout the section store's copies will read back out:
 * axis layers, general layers, the six light runs (axis layers then general
 * layers), then the auxiliary, mid-texcoord and mid-block columns, and - when
 * cluster culling is enabled - the pre-packed cluster bounds as the last run. The drain
 * then hands the chunk to the store, which records buffer-to-buffer copies into
 * the slab; the render thread never copies the payload and no intermediate
 * {@code SectionGeometryRaw} is materialised.
 * <p>
 * The translucent ordering data (contract TP-2) is reduced on the worker as
 * before - {@link MeshBuffers#prepareTranslucentMeta()} runs ahead of this
 * serializer - and the face counts the store would otherwise compute by
 * permuting slab bytes come from {@link MeshBuffers#prepareFaceBuckets()},
 * also ahead of it. A build that cannot be staged (pool exhausted, payload
 * larger than one chunk, preparations missing) simply stays unstaged and the
 * drain takes the legacy raw path for it: staging is an optimisation of the
 * byte path, never a new refusal reason (contract UO-2's no-deadlock rule -
 * {@link StagingChunkPool#acquire()} never blocks).
 * <p>
 * Every array handed to the {@link StagedSectionUpload} is freshly built here:
 * the descriptor outlives the pooled {@link MeshBuffers}, whose internal arrays
 * the next build reuses.
 */
final class ZeroCopyStaging {

    private static final AtomicLong STAGED = new AtomicLong();
    private static final AtomicLong POOL_EXHAUSTED = new AtomicLong();
    private static final AtomicLong OVERSIZED = new AtomicLong();
    private static final AtomicLong UNPREPARED = new AtomicLong();

    private ZeroCopyStaging() {
    }

    /**
     * Stages {@code buffers} into a chunk from {@code pool} and attaches the
     * descriptor to the buffers. Returns false - leaving the buffers unstaged -
     * when the build cannot or should not travel the staged path.
     */
    private static long axisRunLength(int layer, int[] axisCounts) {
        return (long) axisCounts[layer] * PackedAxisQuad.BYTE_SIZE;
    }

    private static long generalRunLength(int layer, int[] generalCounts) {
        return (long) generalCounts[layer] * GeneralQuad.BYTE_SIZE;
    }

    private static long axisLightRunLength(int layer, int[] axisCounts) {
        return (long) axisCounts[layer] * 8L;
    }

    private static long generalLightRunLength(int layer, int[] generalCounts) {
        return (long) generalCounts[layer] * 8L;
    }

    static boolean tryStage(MeshBuffers buffers, StagingChunkPool pool) {
        if (!buffers.faceBucketsPrepared() || buffers.translucentMeta() == null) {
            UNPREPARED.incrementAndGet();
            return false;
        }
        int[] axisCounts = new int[TerrainSectionStore.LAYER_COUNT];
        int[] generalCounts = new int[TerrainSectionStore.LAYER_COUNT];
        int axisTotal = 0;
        int generalTotal = 0;
        for (int layer = 0; layer < TerrainSectionStore.LAYER_COUNT; layer++) {
            axisCounts[layer] = buffers.axisCount(layer);
            generalCounts[layer] = buffers.generalCount(layer);
            axisTotal += axisCounts[layer];
            generalTotal += generalCounts[layer];
        }
        int quadTotal = axisTotal + generalTotal;
        short[] auxColumn = buffers.auxColumn();
        float[] midColumn = buffers.midTexCoordColumn();
        int[] midBlockColumn = buffers.midBlockColumn();
        // Cluster bounds ride as the chunk's last run when culling is enabled, so
        // the staged descriptor never needs a per-build heap array for them.
        int clusterBoundsCount = org.soutalab.facet.vulkan.terrain.lane1.ClusterBoundsPacker
                .CLUSTER_CULL_ENABLED
                ? org.soutalab.facet.vulkan.terrain.lane1.ClusterBoundsPacker.clusterCount(axisTotal)
                : 0;
        long clusterBoundsBytes = (long) clusterBoundsCount * Integer.BYTES;
        long auxBytes = (long) auxColumn.length * Short.BYTES;
        long auxPaddedBytes = (auxBytes + 3L) & ~3L;
        long midBytes = (long) midColumn.length * Float.BYTES;
        long midBlockBytes = (long) midBlockColumn.length * Integer.BYTES;

        // Run lengths are pure scratch: they only feed the total and the
        // cursor advances below, and never escape into StagedSectionUpload
        // (only the run offsets do). Compute them inline instead of
        // allocating three long[] arrays per staged section.
        long total = 0L;
        for (int layer = 0; layer < TerrainSectionStore.LAYER_COUNT; layer++) {
            total += axisRunLength(layer, axisCounts) + generalRunLength(layer, generalCounts)
                    + axisLightRunLength(layer, axisCounts)
                    + generalLightRunLength(layer, generalCounts);
        }
        total += auxPaddedBytes + midBytes + midBlockBytes + clusterBoundsBytes;

        StagingChunk chunk = pool.acquire();
        if (chunk == null) {
            POOL_EXHAUSTED.incrementAndGet();
            return false;
        }
        if (total > chunk.capacity()) {
            pool.releaseUnused(chunk);
            OVERSIZED.incrementAndGet();
            return false;
        }
        if (!pool.beginWrite(chunk)) {
            // Close won the race between acquire and the write: leave the closed
            // mapping alone and let the build take the legacy raw path.
            pool.releaseUnused(chunk);
            return false;
        }

        StagedSectionUpload staged;
        try {
            MemorySegment segment = chunk.segment();
            long[] axisRunOffsets = new long[TerrainSectionStore.LAYER_COUNT];
            long[] generalRunOffsets = new long[TerrainSectionStore.LAYER_COUNT];
            long[] lightRunOffsets = new long[TerrainSectionStore.LAYER_COUNT * 2];
            // Writes address the chunk's own segment (local, from 0); the descriptor
            // records absolute VkBuffer offsets (the chunk's base plus the local run).
            long base = chunk.offset();
            long cursor = 0L;
            for (int layer = 0; layer < TerrainSectionStore.LAYER_COUNT; layer++) {
                axisRunOffsets[layer] = base + cursor;
                if (axisCounts[layer] > 0) {
                    MemorySegment.copy(buffers.axisWords(layer), 0, segment, ValueLayout.JAVA_INT,
                            cursor, axisCounts[layer] * 4);
                }
                cursor += axisRunLength(layer, axisCounts);
            }
            for (int layer = 0; layer < TerrainSectionStore.LAYER_COUNT; layer++) {
                generalRunOffsets[layer] = base + cursor;
                if (generalCounts[layer] > 0) {
                    MemorySegment.copy(buffers.generalWords(layer), 0, segment, ValueLayout.JAVA_INT,
                            cursor, generalCounts[layer] * GeneralQuad.WORD_COUNT);
                }
                cursor += generalRunLength(layer, generalCounts);
            }
            for (int layer = 0; layer < TerrainSectionStore.LAYER_COUNT; layer++) {
                lightRunOffsets[layer] = base + cursor;
                if (axisCounts[layer] > 0) {
                    MemorySegment.copy(buffers.axisLightArray(layer), 0, segment, ValueLayout.JAVA_INT,
                            cursor, axisCounts[layer] * 2);
                }
                cursor += axisLightRunLength(layer, axisCounts);
            }
            for (int layer = 0; layer < TerrainSectionStore.LAYER_COUNT; layer++) {
                int run = TerrainSectionStore.LAYER_COUNT + layer;
                lightRunOffsets[run] = base + cursor;
                if (generalCounts[layer] > 0) {
                    MemorySegment.copy(buffers.generalLightArray(layer), 0, segment, ValueLayout.JAVA_INT,
                            cursor, generalCounts[layer] * 2);
                }
                cursor += generalLightRunLength(layer, generalCounts);
            }
            long auxRunOffset = -1L;
            if (auxBytes > 0L) {
                auxRunOffset = base + cursor;
                MemorySegment.copy(auxColumn, 0, segment, ValueLayout.JAVA_SHORT, cursor, auxColumn.length);
                // The store's copies move the padded length; the pad tail is zeroes,
                // where the legacy path's tail was whatever its staging chunk held.
                for (long pad = auxBytes; pad < auxPaddedBytes; pad++) {
                    segment.set(ValueLayout.JAVA_BYTE, cursor + pad, (byte) 0);
                }
                cursor += auxPaddedBytes;
            }
            long midRunOffset = -1L;
            if (midBytes > 0L) {
                midRunOffset = base + cursor;
                MemorySegment.copy(midColumn, 0, segment, ValueLayout.JAVA_FLOAT, cursor, midColumn.length);
                cursor += midBytes;
            }
            long midBlockRunOffset = -1L;
            if (midBlockBytes > 0L) {
                midBlockRunOffset = base + cursor;
                MemorySegment.copy(midBlockColumn, 0, segment, ValueLayout.JAVA_INT, cursor,
                        midBlockColumn.length);
                cursor += midBlockBytes;
            }

            long clusterBoundsRunOffset = -1L;
            if (clusterBoundsCount > 0) {
                int packed = org.soutalab.facet.vulkan.terrain.lane1.ClusterBoundsPacker
                        .packSectionInto(buffers.axisWordsByLayer(), buffers.axisCounts(),
                                segment, cursor);
                if (packed > 0) {
                    clusterBoundsRunOffset = base + cursor;
                    clusterBoundsCount = packed;
                } else {
                    clusterBoundsCount = 0;
                }
                cursor += clusterBoundsBytes;
            }

            staged = new StagedSectionUpload(chunk, axisCounts, generalCounts,
                    axisRunOffsets, generalRunOffsets, lightRunOffsets,
                    auxRunOffset, auxBytes > 0L ? (int) auxPaddedBytes : 0,
                    midRunOffset, midBlockRunOffset,
                    auxColumn, midColumn, midBlockColumn,
                    buffers.translucentMeta(), buffers.preparedFaceCounts().clone(),
                    buffers.sectionFlags(), clusterBoundsRunOffset, clusterBoundsCount);
        } catch (RuntimeException | Error failure) {
            pool.endWrite(chunk);
            pool.releaseUnused(chunk);
            throw failure;
        }
        if (!pool.endWrite(chunk)) {
            // The pool closed while this writer was active; its backing buffer is
            // gone as soon as endWrite returns, so the build stays unstaged.
            pool.releaseUnused(chunk);
            return false;
        }
        buffers.setStagedUpload(staged);
        STAGED.incrementAndGet();
        return true;
    }

    /** One-line accounting of the staging path's outcomes, for diagnostics summaries. */
    static String summary() {
        return "zeroCopyStaging staged=" + STAGED.get()
                + " poolExhausted=" + POOL_EXHAUSTED.get()
                + " oversized=" + OVERSIZED.get()
                + " unprepared=" + UNPREPARED.get();
    }
}
