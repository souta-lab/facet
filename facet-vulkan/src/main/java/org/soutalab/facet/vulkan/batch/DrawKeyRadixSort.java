package org.soutalab.facet.vulkan.batch;

/**
 * The megabatch ordering of Lane 2 (design V040-FINAL-PLAN section 4.2, stage S3-a item 2):
 * a stable LSD radix sort over a two-part rank key per draw item, replacing the comparison
 * merge sort the batcher used before. No allocation per frame (caller-owned workspaces), and
 * the ordering is exactly the one the merge sort produced: (pass, opaque before ordered
 * within the pass, then the sort key for opaque items and the capture sequence for ordered
 * ones).
 *
 * <p>The rank does not fit one long - pass, the ordered bit, pipeline, state, layer and the
 * 24-bit sequence add up to 65 bits - so it is split where the comparison splits:
 * {@link #primaryKey} carries (pass, ordered, pipeline, state, layer) and
 * {@link #secondaryKey} carries the sequence. An ordered item's primary key zeroes the
 * pipeline/state/layer fields, because its rank ignores them (capture order is its whole
 * order within the pass). Sorting stably by the secondary key first and then by the primary
 * key gives the lexicographic rank order. Both keys are unsigned ranks: they are compared by
 * their bits, never as signed longs.
 *
 * <p>Stage 3 of the translucent sorting ruling (Candidate A) adds one field to the ordered
 * rank: a world-space ordered item's primary key carries its 16-bit quantized camera
 * distance below the ordered bit, inverted so the ascending rank order is back-to-front
 * (farthest first), with the capture sequence still the tiebreak for equal quantized
 * distances - the (quantizedDistanceDesc, slot) order stage 1 established on the terrain
 * side. An ordered item with {@link DrawSortKey#NO_DISTANCE} keeps the pre-stage-3 primary
 * key bit for bit, so a frame whose ordered items carry no distances ranks exactly as
 * before. A frame must not mix the two ordered populations (the recorder enforces this by
 * closing the capture segment at the switch): a distanceless item in a distanced frame
 * ranks as if at the greatest distance, tying with the farthest distanced items.
 */
public final class DrawKeyRadixSort {

    private DrawKeyRadixSort() {
    }

    /** The primary rank key one item sorts by; {@code sortKey} is its {@link DrawSortKey}. */
    public static long primaryKey(long sortKey, boolean ordered) {
        return primaryKey(sortKey, ordered, DrawSortKey.NO_DISTANCE);
    }

    /**
     * The primary rank key of an item that may carry a stage-3 distance key. For an opaque
     * item, or an ordered item whose {@code distanceKey} is {@link DrawSortKey#NO_DISTANCE},
     * the result is exactly {@link #primaryKey(long, boolean)}. For a distanced ordered
     * item the inverted distance occupies the sixteen bits below the ordered bit - the field
     * the plain ordered form leaves zero - so distanced items order farthest-first among
     * themselves and the sequence remains the tiebreak.
     */
    public static long primaryKey(long sortKey, boolean ordered, int distanceKey) {
        long packed = sortKey ^ Long.MIN_VALUE;
        long pass = packed & 0xFF00_0000_0000_0000L;
        if (ordered) {
            long primary = pass | (1L << 55);
            if (distanceKey >= 0) {
                primary |= (long) (0xFFFF - (distanceKey & 0xFFFF)) << 39;
            }
            return primary;
        }
        long pipeline = (packed >>> 40) & 0xFFFFL;
        long state = (packed >>> 32) & 0xFFL;
        long layer = (packed >>> 24) & 0xFFL;
        return pass | (pipeline << 39) | (state << 31) | (layer << 23);
    }

    /** The secondary rank key: the item's capture sequence (the sort key's low field). */
    public static long secondaryKey(long sortKey) {
        return (sortKey ^ Long.MIN_VALUE) & 0xFF_FFFFL;
    }

    /**
     * Sorts {@code order[0..size)} (item indices) ascending by (primary, secondary) rank.
     * The key arrays are indexed by item and are not modified. {@code scratchOrder} is a
     * workspace of at least {@code size} entries and {@code buckets} one of 256.
     */
    public static void sort(int[] order, long[] primaryKeys, long[] secondaryKeys, int size,
                            int[] scratchOrder, int[] buckets) {
        if (size <= 1) {
            return;
        }
        // Single O(size) pre-scan:
        // 1. If the input is already sorted in unsigned (primary, secondary) order (common for
        //    ordered GUI/HUD/font segments), return immediately with zero radix passes.
        // 2. If secondaryKeys is already non-decreasing (the normal case for ImmediateBatcher,
        //    where sequence numbers are assigned monotonically), skip all 3 secondary passes
        //    because the primary LSD radix passes are stable.
        // 3. Accumulate XOR difference masks across all items so any byte lane with zero
        //    variation across the slice is skipped in O(1) instead of an O(size) scan.
        int firstItem = order[0];
        long firstPrimary = primaryKeys[firstItem];
        long firstSecondary = secondaryKeys[firstItem];
        long prevPrimary = firstPrimary;
        long prevSecondary = firstSecondary;
        long primaryDiff = 0L;
        long secondaryDiff = 0L;
        boolean allSorted = true;
        boolean secondarySorted = true;
        for (int i = 1; i < size; i++) {
            int item = order[i];
            long p = primaryKeys[item];
            long s = secondaryKeys[item];
            primaryDiff |= (p ^ firstPrimary);
            secondaryDiff |= (s ^ firstSecondary);
            if (allSorted) {
                int cmpP = Long.compareUnsigned(prevPrimary, p);
                if (cmpP > 0 || (cmpP == 0 && Long.compareUnsigned(prevSecondary, s) > 0)) {
                    allSorted = false;
                }
            }
            if (secondarySorted && Long.compareUnsigned(prevSecondary, s) > 0) {
                secondarySorted = false;
            }
            prevPrimary = p;
            prevSecondary = s;
        }
        if (allSorted) {
            return;
        }
        int[] src = order;
        int[] dst = scratchOrder;
        if (!secondarySorted && secondaryDiff != 0L) {
            src = countingPasses(src, dst, secondaryKeys, secondaryDiff, size, 0, 3, buckets);
            dst = (src == order) ? scratchOrder : order;
        }
        if (primaryDiff != 0L) {
            src = countingPasses(src, dst, primaryKeys, primaryDiff, size, 0, 8, buckets);
        }
        if (src != order) {
            System.arraycopy(src, 0, order, 0, size);
        }
    }

    /**
     * Runs LSD counting passes {@code [startPass, endPass)} over {@code keys[item]} starting from
     * {@code order} and ping-ponging with {@code scratch}; returns the array holding the
     * result (either {@code order} or {@code scratch}). Passes whose byte lane has no differing
     * bits in {@code diffMask} are skipped in O(1).
     */
    private static int[] countingPasses(int[] order, int[] scratch, long[] keys, long diffMask,
                                        int size, int startPass, int endPass, int[] buckets) {
        int[] src = order;
        int[] dst = scratch;
        for (int pass = startPass; pass < endPass; pass++) {
            int shift = pass * 8;
            if (((diffMask >>> shift) & 0xFFL) == 0L) {
                continue;
            }
            java.util.Arrays.fill(buckets, 0);
            for (int i = 0; i < size; i++) {
                buckets[(int) ((keys[src[i]] >>> shift) & 0xFF)]++;
            }
            int sum = 0;
            for (int b = 0; b < 256; b++) {
                int count = buckets[b];
                buckets[b] = sum;
                sum += count;
            }
            for (int i = 0; i < size; i++) {
                int item = src[i];
                int bucket = (int) ((keys[item] >>> shift) & 0xFF);
                dst[buckets[bucket]++] = item;
            }
            int[] swap = src;
            src = dst;
            dst = swap;
        }
        return src;
    }
}
