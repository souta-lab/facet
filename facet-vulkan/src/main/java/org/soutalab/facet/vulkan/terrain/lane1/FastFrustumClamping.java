package org.soutalab.facet.vulkan.terrain.lane1;

/**
 * SWAR 6-lane angular aperture frustum clamping for section-graph occlusion BFS
 * (adapted from Celeritas {@code FastFrustumClamping}).
 * <p>
 * Stores the conservative {@code xy}, {@code xz}, and {@code yz} first-quadrant angular
 * intervals in six 10-bit lanes of a single {@code long} (9-bit quantized rank + 1 spare
 * borrow bit). Lanes 0..2 hold complemented lower ranks ({@code RANK_MASK - lower}) and
 * lanes 3..5 hold upper ranks, so intersection ({@link #clip}) is a lane-wise minimum and
 * multi-path merge ({@link #hull}) is a lane-wise maximum across all six lanes at once.
 * Zero floating-point math, zero trigonometry, zero allocations on the hot BFS path.
 */
final class FastFrustumClamping {

    private static final int TABLE_SHIFT = 5;
    private static final int TABLE_SIZE = 1 << TABLE_SHIFT;
    private static final int RANK_BITS = 9;
    private static final int RANK_MASK = (1 << RANK_BITS) - 1;
    private static final int LANE_BITS = 10;
    private static final int LANES = 6;
    private static final int LOW_LANES = 3;

    private static final long LANE_ONES = laneOnes(LANES);
    private static final long SPARE = LANE_ONES << RANK_BITS;
    private static final long RANKS = LANE_ONES * RANK_MASK;

    private static final long LOW_LANE_ONES = laneOnes(LOW_LANES);
    private static final long LOW_SPARE = LOW_LANE_ONES << RANK_BITS;
    private static final long LOW_MASK = (1L << (LOW_LANES * LANE_BITS)) - 1;

    private static final double HALF_PI = Math.PI / 2.0;

    private static final long[] BOUNDS = new long[TABLE_SIZE * TABLE_SIZE];

    static final long EMPTY = -1L;
    static final long FULL = RANKS;

    static {
        for (int x = 0; x < TABLE_SIZE; x++) {
            for (int y = 0; y < TABLE_SIZE; y++) {
                int lower = rankDown(angle(x + 1, y - 1));
                int upper = rankUp(angle(x - 1, y + 1));
                BOUNDS[index(x, y)] = (RANK_MASK - lower) | ((long) upper << (LOW_LANES * LANE_BITS));
            }
        }
    }

    private FastFrustumClamping() {
    }

    static int normalizationShift(int maxCoordinate) {
        return Math.max(0, (Integer.SIZE - Integer.numberOfLeadingZeros(maxCoordinate)) - TABLE_SHIFT);
    }

    static long clip(long aperture, int x, int y, int z) {
        long bounds = BOUNDS[index(x, y)]
                | (BOUNDS[index(x, z)] << LANE_BITS)
                | (BOUNDS[index(y, z)] << (2 * LANE_BITS));
        long result = min(aperture, bounds);
        return (overlap(result) & LOW_SPARE) == LOW_SPARE ? result : EMPTY;
    }

    static long hull(long left, long right) {
        long m = geMask(left, right);
        return (left & m) | (right & ~m);
    }

    private static long min(long left, long right) {
        long m = geMask(left, right);
        return (right & m) | (left & ~m);
    }

    private static long geMask(long left, long right) {
        long flags = ((left | SPARE) - right) & SPARE;
        return (SPARE - (flags >>> RANK_BITS)) & RANKS;
    }

    private static long overlap(long aperture) {
        long lowers = aperture & LOW_MASK;
        long uppers = (aperture >>> (LOW_LANES * LANE_BITS)) & LOW_MASK;
        return lowers + uppers + LOW_LANE_ONES;
    }

    private static long laneOnes(int count) {
        long ones = 0L;
        for (int i = 0; i < count; i++) {
            ones |= 1L << (i * LANE_BITS);
        }
        return ones;
    }

    private static double angle(int run, int rise) {
        return Math.max(0.0, Math.min(HALF_PI, Math.atan2(rise, run)));
    }

    private static int rankDown(double angle) {
        return Math.max(0, Math.min(RANK_MASK, (int) Math.floor(angle * RANK_MASK / HALF_PI)));
    }

    private static int rankUp(double angle) {
        return Math.max(0, Math.min(RANK_MASK, (int) Math.ceil(angle * RANK_MASK / HALF_PI)));
    }

    private static int index(int x, int y) {
        return ((x << TABLE_SHIFT) | y) & (TABLE_SIZE * TABLE_SIZE - 1);
    }
}
