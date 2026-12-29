package org.soutalab.facet.vulkan.terrain.lane1;

import it.unimi.dsi.fastutil.longs.Long2LongRBTreeMap;
import it.unimi.dsi.fastutil.longs.Long2LongSortedMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectRBTreeMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongRBTreeSet;

/**
 * A first-fit sub-allocator over one fixed byte range of a resident slab (design V040-FINAL-PLAN
 * section 2.1, Lane 1): the terrain store carves its axis, general and auxiliary regions out of
 * slab memory with this ledger, so a {@code SectionDesc}'s offsets are stable for the section's
 * whole residency. Frees are timeline-deferred - a range handed back while a submission may still
 * read it becomes reusable only once {@link #collectCompleted(long)} proves the GPU passed the
 * release's timeline value, the same rule the HAL slab allocator lives by.
 * <p>
 * The free runs live in an offset-ordered map (offset to size): first fit is a scan in offset
 * order exactly as the run list before it, but insertion, removal and neighbour coalescing are
 * logarithmic instead of a linear scan plus an array shift per operation (earlyS7 rank 4).
 * <p>
 * D-8 (q-facet-v040-0166): the offset-ordered scan re-examined every small head run for every
 * allocation too large to fit it, so a slab whose head had accumulated H unusable fragments
 * paid H fit checks per successful allocation even with a large run waiting at the tail. A
 * size-ordered index (run size to the offsets holding that size) now prunes the scan: a run
 * shorter than the request can never fit it (alignment padding only shrinks the usable part),
 * so allocation consults only buckets at or above the request size and takes the lowest
 * offset that fits - the identical placement first fit would have chosen.
 * <p>
 * Both tables are primitive (#1822 seat 96): every allocation removes one run and reinserts up
 * to two remainders, and every collected or immediate release coalesces through both tables, so
 * the boxed {@code TreeMap<Long, Long>} / {@code TreeMap<Long, TreeSet<Long>>} pair allocated a
 * {@code Long} per offset and size on the LOD tile residency path ({@code LodTileStore} carves
 * and returns two ranges per tile) - offsets and sizes are slab-scale byte counts far outside
 * the {@code Long} cache. Run sizes are always positive (the region starts whole, splits keep
 * only positive remainders, releases are validated positive), so the run map's 0 default return
 * is an exact absent answer in {@link #removeRun}. fastutil 7.1's sorted maps have no
 * {@code ceilingEntry}/{@code lowerEntry}, so the neighbour probes read the tail/head maps'
 * first/last keys.
 * <p>
 * Pure ledger: no memory, no Vulkan. Thread confinement is the caller's (the store synchronizes).
 */
public final class SlabRegion implements SlabAllocator {

    private final long capacity;
    private final Long2LongRBTreeMap freeRuns = new Long2LongRBTreeMap(); // offset -> size, ordered by offset
    private final Long2ObjectRBTreeMap<LongRBTreeSet> runsBySize =
            new Long2ObjectRBTreeMap<LongRBTreeSet>(); // size -> offsets, both ordered
    // Deferred releases as primitive parallel arrays (offset / size / timelineValue),
    // grown geometrically: the release path runs per slab range of every section
    // residency teardown, so it must not allocate a long[3] per release.
    private long[] pendingOffsets = new long[8];
    private long[] pendingSizes = new long[8];
    private long[] pendingTimelines = new long[8];
    private int pendingCount;
    private long usedBytes;

    public SlabRegion(long capacityBytes) {
        if (capacityBytes <= 0L) {
            throw new IllegalArgumentException("capacity must be positive, was " + capacityBytes);
        }
        this.capacity = capacityBytes;
        insertRun(0L, capacityBytes);
    }

    public long capacity() {
        return capacity;
    }

    public long usedBytes() {
        return usedBytes;
    }

    public long freeBytes() {
        long free = 0L;
        LongIterator sizes = freeRuns.values().iterator();
        while (sizes.hasNext()) {
            free += sizes.nextLong();
        }
        return free;
    }

    /**
     * Allocates {@code sizeBytes} aligned to {@code alignment}; returns the offset, or -1 when
     * no run fits. The alignment need not be a power of two: the general slab's record stride is
     * 84 since the GeneralQuad shade word, and section ranges must start on a record boundary.
     */
    public long allocate(long sizeBytes, long alignment) {
        if (sizeBytes <= 0L) {
            throw new IllegalArgumentException("sizeBytes must be positive, was " + sizeBytes);
        }
        if (alignment < 1L) {
            throw new IllegalArgumentException("alignment must be positive, was " + alignment);
        }
        // First fit in offset order, pruned by the size index: only runs at least
        // sizeBytes long can fit (padding only shrinks them), so the buckets below
        // the request are skipped in one tail-map step instead of being re-scanned
        // per allocation (D-8). Within a bucket the offsets ascend, so the first
        // fitting offset is that bucket's candidate; the winner is the lowest
        // candidate offset overall - exactly the run the unpruned scan would take.
        // The scan never mutates the maps: the winning run is taken out only after
        // the scan has settled on it.
        long fitOffset = -1L;
        long fitStart = 0L;
        long fitEnd = 0L;
        long fitRunEnd = 0L;
        for (Long2ObjectMap.Entry<LongRBTreeSet> bucket
                : runsBySize.tailMap(sizeBytes).long2ObjectEntrySet()) {
            long runSize = bucket.getLongKey();
            LongIterator offsets = bucket.getValue().iterator();
            while (offsets.hasNext()) {
                long runOffset = offsets.nextLong();
                if (fitOffset >= 0L && runOffset >= fitOffset) {
                    break;
                }
                long start = alignUp(runOffset, alignment);
                long end = start + sizeBytes;
                if (end > runOffset + runSize) {
                    continue;
                }
                fitOffset = runOffset;
                fitStart = start;
                fitEnd = end;
                fitRunEnd = runOffset + runSize;
                break;
            }
        }
        if (fitOffset < 0L) {
            return -1L;
        }
        removeRun(fitOffset);
        if (fitStart > fitOffset) {
            insertRun(fitOffset, fitStart - fitOffset);
        }
        if (fitEnd < fitRunEnd) {
            insertRun(fitEnd, fitRunEnd - fitEnd);
        }
        usedBytes += sizeBytes;
        return fitStart;
    }

    /** Defers the return of a range until the completion currency passes {@code timelineValue}. */
    public void releaseDeferred(long offset, long sizeBytes, long timelineValue) {
        if (offset < 0L || sizeBytes <= 0L || offset + sizeBytes > capacity) {
            throw new IllegalArgumentException("release range [" + offset + ", +" + sizeBytes
                    + ") is outside the region of " + capacity + " bytes");
        }
        if (pendingCount == pendingOffsets.length) {
            int grown = pendingOffsets.length * 2;
            pendingOffsets = java.util.Arrays.copyOf(pendingOffsets, grown);
            pendingSizes = java.util.Arrays.copyOf(pendingSizes, grown);
            pendingTimelines = java.util.Arrays.copyOf(pendingTimelines, grown);
        }
        pendingOffsets[pendingCount] = offset;
        pendingSizes[pendingCount] = sizeBytes;
        pendingTimelines[pendingCount] = timelineValue;
        pendingCount++;
    }

    /**
     * Returns a never-published range to the free runs at once (see
     * {@link SlabAllocator#releaseImmediate}): usedBytes drops now instead of
     * at collection, so a refused upload's partial allocations cannot park
     * and amplify the slab fill that refused them.
     */
    public void releaseImmediate(long offset, long sizeBytes) {
        if (offset < 0L || sizeBytes <= 0L || offset + sizeBytes > capacity) {
            throw new IllegalArgumentException("release range [" + offset + ", +" + sizeBytes
                    + ") is outside the region of " + capacity + " bytes");
        }
        usedBytes -= sizeBytes;
        insertRun(offset, sizeBytes);
    }

    /** Makes every deferred release whose timeline value has completed reusable, coalescing neighbours. */
    public void collectCompleted(long completedTimelineValue) {
        // The pending set is a bag (its order carries no meaning - each release is
        // independent and insertRun coalesces by offset), so a completed entry is
        // removed by swapping the tail into its slot instead of shifting the array.
        for (int i = pendingCount - 1; i >= 0; i--) {
            if (pendingTimelines[i] <= completedTimelineValue) {
                long offset = pendingOffsets[i];
                long size = pendingSizes[i];
                int last = --pendingCount;
                pendingOffsets[i] = pendingOffsets[last];
                pendingSizes[i] = pendingSizes[last];
                pendingTimelines[i] = pendingTimelines[last];
                usedBytes -= size;
                insertRun(offset, size);
            }
        }
    }

    public int pendingFreeCount() {
        return pendingCount;
    }

    private void insertRun(long offset, long size) {
        // Coalesce with the following run: the ceiling run is the tail map's first key.
        Long2LongSortedMap following = freeRuns.tailMap(offset);
        if (!following.isEmpty()) {
            long followingOffset = following.firstLongKey();
            if (offset + size == followingOffset) {
                size += freeRuns.get(followingOffset);
                removeRun(followingOffset);
            }
        }
        // Coalesce with the preceding run: the lower run is the head map's last key.
        Long2LongSortedMap preceding = freeRuns.headMap(offset);
        if (!preceding.isEmpty()) {
            long precedingOffset = preceding.lastLongKey();
            long precedingSize = freeRuns.get(precedingOffset);
            if (precedingOffset + precedingSize == offset) {
                offset = precedingOffset;
                size += precedingSize;
                removeRun(offset);
            }
        }
        freeRuns.put(offset, size);
        LongRBTreeSet bucket = runsBySize.get(size);
        if (bucket == null) {
            bucket = new LongRBTreeSet();
            runsBySize.put(size, bucket);
        }
        bucket.add(offset);
    }

    private void removeRun(long offset) {
        // Run sizes are always positive, so the 0 default return is an exact absent answer.
        long size = freeRuns.remove(offset);
        if (size == 0L) {
            return;
        }
        LongRBTreeSet bucket = runsBySize.get(size);
        if (bucket != null) {
            bucket.remove(offset);
            if (bucket.isEmpty()) {
                runsBySize.remove(size);
            }
        }
    }

    /** Rounds {@code value} up to a multiple of {@code alignment} (the division form: any positive alignment). */
    private static long alignUp(long value, long alignment) {
        return ((value + alignment - 1L) / alignment) * alignment;
    }
}
