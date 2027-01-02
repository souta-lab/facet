package org.soutalab.facet.vulkan.terrain.lane1;

import java.lang.foreign.MemorySegment;
import java.util.Objects;

/**
 * One section's slab payload, staged by the mesh worker into a {@link StagingChunk}
 * (final-form Step 5, probe {@code facet.terrain.zeroCopyStaging}): the exact byte
 * runs {@link TerrainSectionStore} would have written into the slabs, laid out
 * back-to-back in the chunk in the store's own order - axis words per layer, general
 * words per layer, the six corner-light runs (axis layers, then general layers), the
 * auxiliary column, the mid-texcoord column, the mid-block column - each run padded
 * to a multiple of 4 (only the 2-byte-per-quad auxiliary column can need padding;
 * its pad bytes are zeroed by the producer), so every run is a legal
 * {@code vkCmdCopyBuffer} source.
 * <p>
 * The store allocates the slab ranges exactly as it does for
 * {@link SectionGeometryRaw} and records buffer-to-buffer copies out of
 * the chunk instead of writing segments - one copy per column while the runs
 * sit back-to-back as laid out above, one per run otherwise: the render thread copies nothing, and the
 * per-upload {@code nmemAlignedAlloc}/{@code Free} + upload-ring {@code memCopy} of
 * the transient-staging path never happen. The retained columns ride along in heap
 * shape because residency keeps them (a later requirements change re-materialises a
 * column from them, contract G-5) - the same arrays the raw path's accessors build,
 * built here on the worker instead of the drain.
 * <p>
 * <b>Ownership:</b> the descriptor owns its chunk from production until the frontend
 * consumes it. {@link #markConsumed()} is the frontend's receipt: from then on the
 * frontend retires or releases the chunk itself. Any path that drops the descriptor
 * unconsumed (a stale build, a vanished section, a backend that is gone) calls
 * {@link #discard()}, which returns the chunk unused - safe at any point before
 * consumption, because no copy out of it has been recorded yet.
 */
public final class StagedSectionUpload {

    private final StagingChunk chunk;
    private final int[] axisCounts;
    private final int[] generalCounts;
    private final long[] axisRunOffsets;
    private final long[] generalRunOffsets;
    private final long[] lightRunOffsets;
    private final long auxRunOffset;
    private final long auxRunPaddedLength;
    private final long midRunOffset;
    private final long midBlockRunOffset;
    private final short[] mcEntityIds;
    private final float[] midTexCoords;
    private final int[] midBlock;
    private final TerrainSectionStore.TranslucentMeta translucentMeta;
    private final int[] faceCounts;
    private final int sectionFlags;
    private final long clusterBoundsRunOffset;
    private final int clusterBoundsCount;
    private boolean consumed;

    public StagedSectionUpload(StagingChunk chunk, int[] axisCounts, int[] generalCounts,
                               long[] axisRunOffsets, long[] generalRunOffsets, long[] lightRunOffsets,
                               long auxRunOffset, long auxRunPaddedLength,
                               long midRunOffset, long midBlockRunOffset,
                               short[] mcEntityIds, float[] midTexCoords, int[] midBlock,
                               TerrainSectionStore.TranslucentMeta translucentMeta,
                               int[] faceCounts, int sectionFlags,
                               long clusterBoundsRunOffset, int clusterBoundsCount) {
        this.chunk = Objects.requireNonNull(chunk, "chunk");
        this.axisCounts = Objects.requireNonNull(axisCounts, "axisCounts");
        this.generalCounts = Objects.requireNonNull(generalCounts, "generalCounts");
        this.axisRunOffsets = Objects.requireNonNull(axisRunOffsets, "axisRunOffsets");
        this.generalRunOffsets = Objects.requireNonNull(generalRunOffsets, "generalRunOffsets");
        this.lightRunOffsets = Objects.requireNonNull(lightRunOffsets, "lightRunOffsets");
        if (axisCounts.length != TerrainSectionStore.LAYER_COUNT
                || generalCounts.length != TerrainSectionStore.LAYER_COUNT
                || axisRunOffsets.length != TerrainSectionStore.LAYER_COUNT
                || generalRunOffsets.length != TerrainSectionStore.LAYER_COUNT
                || lightRunOffsets.length != TerrainSectionStore.LAYER_COUNT * 2) {
            throw new IllegalArgumentException("staged runs must be per-layer (3 axis, 3 general, 6 light)");
        }
        this.auxRunOffset = auxRunOffset;
        this.auxRunPaddedLength = auxRunPaddedLength;
        this.midRunOffset = midRunOffset;
        this.midBlockRunOffset = midBlockRunOffset;
        this.mcEntityIds = mcEntityIds == null ? EmptyColumns.SHORTS : mcEntityIds;
        this.midTexCoords = midTexCoords == null ? EmptyColumns.FLOATS : midTexCoords;
        this.midBlock = midBlock == null ? EmptyColumns.INTS : midBlock;
        this.translucentMeta = Objects.requireNonNull(translucentMeta, "translucentMeta");
        this.faceCounts = Objects.requireNonNull(faceCounts, "faceCounts");
        this.sectionFlags = sectionFlags;
        // The worker packed the cluster bounds into the chunk itself (the run after
        // the mid-block column): this descriptor outlives the pooled mesh buffers,
        // so the bounds cannot ride in a worker scratch the next build overwrites.
        // Offset -1 / count 0 means none were packed; the store then falls back to
        // packing from the axis segment at publish time.
        this.clusterBoundsRunOffset = clusterBoundsRunOffset;
        this.clusterBoundsCount = clusterBoundsCount;
    }

    /** The chunk holding the payload; disposition goes through its pool. */
    public StagingChunk chunk() {
        return chunk;
    }

    public int[] axisCounts() {
        return axisCounts;
    }

    public int[] generalCounts() {
        return generalCounts;
    }

    /** Absolute {@code VkBuffer} offset of one layer's axis run. */
    public long axisRunOffset(int layer) {
        return axisRunOffsets[layer];
    }

    /** Absolute {@code VkBuffer} offset of one layer's general run. */
    public long generalRunOffset(int layer) {
        return generalRunOffsets[layer];
    }

    /**
     * Absolute {@code VkBuffer} offset of one corner-light run: runs 0..2 are the
     * axis layers in order, runs 3..5 the general layers - the store's light-column
     * layout order.
     */
    public long lightRunOffset(int run) {
        return lightRunOffsets[run];
    }

    /** Raw per-layer axis run offsets for the store's copy merge; do not mutate. */
    long[] axisRunOffsets() {
        return axisRunOffsets;
    }

    /** Raw per-layer general run offsets for the store's copy merge; do not mutate. */
    long[] generalRunOffsets() {
        return generalRunOffsets;
    }

    /** Raw corner-light run offsets for the store's copy merge; do not mutate. */
    long[] lightRunOffsets() {
        return lightRunOffsets;
    }

    /** Absolute offset of the auxiliary column run, or -1 when the mesh produced none. */
    public long auxRunOffset() {
        return auxRunOffset;
    }

    /** The auxiliary run's copy length: the column's bytes padded up to a multiple of 4. */
    public long auxRunPaddedLength() {
        return auxRunPaddedLength;
    }

    /** Absolute offset of the mid-texcoord run, or -1 when the mesh produced none. */
    public long midRunOffset() {
        return midRunOffset;
    }

    /** Absolute offset of the mid-block run, or -1 when the mesh produced none. */
    public long midBlockRunOffset() {
        return midBlockRunOffset;
    }

    /** The retained auxiliary column in the store's concatenated shape (empty when none). */
    public short[] mcEntityIds() {
        return mcEntityIds;
    }

    /** The retained mid-texcoord column in the store's concatenated shape (empty when none). */
    public float[] midTexCoords() {
        return midTexCoords;
    }

    /** The retained mid-block column in the store's concatenated shape (empty when none). */
    public int[] midBlock() {
        return midBlock;
    }

    /** The worker-reduced translucent ordering data (never read back out of the slab, TP-2). */
    public TerrainSectionStore.TranslucentMeta translucentMeta() {
        return translucentMeta;
    }

    /** The worker-prepared 6-direction face counts (12: SOLID then CUTOUT, 6 faces each). */
    public int[] faceCounts() {
        return faceCounts;
    }

    public int sectionFlags() {
        return sectionFlags;
    }

    /**
     * Wave 16: the chunk slice holding the worker-precomputed 64-quad cluster
     * AABBs, or null when none were packed (cluster culling off, or no axis quads).
     */
    public MemorySegment precomputedClusterBoundsSegment() {
        if (clusterBoundsCount <= 0 || clusterBoundsRunOffset < 0L) {
            return null;
        }
        return chunk.segment().asSlice(clusterBoundsRunOffset - chunk.offset(),
                (long) clusterBoundsCount * Integer.BYTES);
    }

    /** How many cluster words {@link #precomputedClusterBoundsSegment()} holds. */
    public int precomputedClusterBoundsCount() {
        return clusterBoundsCount;
    }

    /**
     * The chunk segment slice holding the whole axis column (the three layer runs are
     * laid out back-to-back), for the watched-section census readback - the staged
     * counterpart of reading the just-written axis slab segment.
     */
    public MemorySegment axisReadbackSegment() {
        long axisBytes = 0L;
        for (int layer = 0; layer < TerrainSectionStore.LAYER_COUNT; layer++) {
            axisBytes += (long) axisCounts[layer] * org.soutalab.facet.core.geometry.PackedAxisQuad.BYTE_SIZE;
        }
        if (axisBytes == 0L) {
            return null;
        }
        return chunk.segment().asSlice(axisRunOffsets[0] - chunk.offset(), axisBytes);
    }

    /** Whether the frontend has taken disposition of the chunk into its own hands. */
    public synchronized boolean consumed() {
        return consumed;
    }

    /** The frontend's receipt: it retires or releases the chunk itself from here on. */
    public synchronized void markConsumed() {
        consumed = true;
    }

    /**
     * Returns the chunk to its pool unused, unless the frontend already consumed the
     * descriptor. Idempotent, and the only disposition a dropping path may take.
     */
    public synchronized void discard() {
        if (consumed) {
            return;
        }
        consumed = true;
        chunk.pool().releaseUnused(chunk);
    }

    @Override
    public String toString() {
        int axis = 0;
        int general = 0;
        for (int layer = 0; layer < TerrainSectionStore.LAYER_COUNT; layer++) {
            axis += axisCounts[layer];
            general += generalCounts[layer];
        }
        return "StagedSectionUpload[chunk=" + chunk.index() + ", axis=" + axis
                + ", general=" + general + ", aux=" + mcEntityIds.length
                + ", mid=" + (midTexCoords.length / 2) + ", midBlock=" + (midBlock.length / 4) + "]";
    }
}
