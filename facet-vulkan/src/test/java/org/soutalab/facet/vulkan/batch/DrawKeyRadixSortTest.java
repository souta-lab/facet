package org.soutalab.facet.vulkan.batch;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DrawKeyRadixSortTest {

    /** The pre-S3-a merge sort's rank, reimplemented as the reference order. */
    private static int referenceRank(DrawItemStore items, int a, int b) {
        long keyA = items.sortKey(a);
        long keyB = items.sortKey(b);
        int byPass = Integer.compare(DrawSortKey.passId(keyA), DrawSortKey.passId(keyB));
        if (byPass != 0) {
            return byPass;
        }
        boolean aOrdered = (items.flags(a) & DrawItemStore.FLAG_ORDERED) != 0;
        boolean bOrdered = (items.flags(b) & DrawItemStore.FLAG_ORDERED) != 0;
        if (aOrdered != bOrdered) {
            return aOrdered ? 1 : -1;
        }
        if (aOrdered) {
            return Integer.compare(DrawSortKey.sequence(keyA), DrawSortKey.sequence(keyB));
        }
        return Long.compare(keyA, keyB);
    }

    @Test
    void radixOrderMatchesTheReferenceRankOnRandomFrames() {
        Random random = new Random(0xCE17_1A2B_3C4DL);
        for (int trial = 0; trial < 40; trial++) {
            int size = 1 + random.nextInt(300);
            DrawItemStore items = new DrawItemStore(size);
            long[] primary = new long[size];
            long[] secondary = new long[size];
            for (int i = 0; i < size; i++) {
                int pass = random.nextInt(6);
                int pipeline = random.nextInt(40);
                int state = random.nextInt(4);
                int layer = random.nextInt(3);
                boolean ordered = random.nextInt(4) == 0;
                long key = DrawSortKey.encode(pass, pipeline, state, layer, i);
                items.append(key, 0, 0, 1, 0, 0, ordered ? DrawItemStore.FLAG_ORDERED : 0);
                primary[i] = DrawKeyRadixSort.primaryKey(key, ordered);
                secondary[i] = DrawKeyRadixSort.secondaryKey(key);
            }
            Integer[] reference = new Integer[size];
            int[] order = new int[size];
            for (int i = 0; i < size; i++) {
                reference[i] = i;
                order[i] = i;
            }
            // The reference rank is a total order (the sequence field is the item index),
            // so the comparison sort's stability is not what is being compared - the
            // order itself is.
            Arrays.sort(reference, (a, b) -> referenceRank(items, a, b));
            DrawKeyRadixSort.sort(order, primary, secondary, size,
                    new int[size], new int[256]);
            int[] expected = new int[size];
            for (int i = 0; i < size; i++) {
                expected[i] = reference[i];
            }
            assertArrayEquals(expected, order, "trial " + trial + " size " + size);
        }
    }

    @Test
    void orderedPrimaryKeyIgnoresPipelineStateAndLayer() {
        long key = DrawSortKey.encode(2, 0x1234, 0x56, 7, 99);
        long orderedPrimary = DrawKeyRadixSort.primaryKey(key, true);
        long otherOrdered = DrawKeyRadixSort.primaryKey(
                DrawSortKey.encode(2, 0x7FFF, 0xFF, 0xFF, 3), true);
        assertEquals(orderedPrimary, otherOrdered);
        assertEquals(99, DrawKeyRadixSort.secondaryKey(key));
    }

    @Test
    void distancedOrderedItemsRankBackToFront() {
        long key = DrawSortKey.encode(1, 10, 0, 0, 0);
        long near = DrawKeyRadixSort.primaryKey(key, true, 0);
        long mid = DrawKeyRadixSort.primaryKey(key, true, 1000);
        long far = DrawKeyRadixSort.primaryKey(key, true, 0xFFFF);
        // The rank sorts ascending, so back-to-front means the farthest item ranks first.
        assertTrue(Long.compareUnsigned(far, mid) < 0);
        assertTrue(Long.compareUnsigned(mid, near) < 0);
        // The distance field sits below the ordered bit: a distanced item still ranks
        // after the pass's opaque items and inside its own pass.
        long opaque = DrawKeyRadixSort.primaryKey(key, false);
        assertTrue(Long.compareUnsigned(opaque, far) < 0);
        long nextPass = DrawKeyRadixSort.primaryKey(DrawSortKey.encode(2, 10, 0, 0, 0), true, 0);
        assertTrue(Long.compareUnsigned(near, nextPass) < 0);
    }

    @Test
    void distancelessAndOpaqueRanksAreThePreStage3FormBitForBit() {
        long key = DrawSortKey.encode(3, 0x1234, 0x56, 7, 99);
        assertEquals(DrawKeyRadixSort.primaryKey(key, true),
                DrawKeyRadixSort.primaryKey(key, true, DrawSortKey.NO_DISTANCE));
        // A distance value on an opaque item is not part of its rank at all.
        assertEquals(DrawKeyRadixSort.primaryKey(key, false),
                DrawKeyRadixSort.primaryKey(key, false, 4242));
    }

    @Test
    void distancedOrderMatchesTheReferenceRankOnRandomFrames() {
        // The reference rank for a frame of distanced ordered items in one pass:
        // quantized distance descending, capture sequence as the tiebreak - the
        // (quantizedDistanceDesc, slot) order stage 1 established.
        Random random = new Random(0x57A6_E3L);
        for (int trial = 0; trial < 20; trial++) {
            int size = 1 + random.nextInt(120);
            DrawItemStore items = new DrawItemStore(size);
            long[] primary = new long[size];
            long[] secondary = new long[size];
            int[] distances = new int[size];
            for (int i = 0; i < size; i++) {
                // Few distinct distances, so ties are common and the tiebreak is exercised.
                distances[i] = random.nextInt(8) * 512;
                long key = DrawSortKey.encode(1, random.nextInt(40), 0, 0, i);
                items.append(key, 0, 6, 1, 0, 0, DrawItemStore.FLAG_ORDERED, distances[i]);
                primary[i] = DrawKeyRadixSort.primaryKey(key, true, distances[i]);
                secondary[i] = DrawKeyRadixSort.secondaryKey(key);
            }
            Integer[] reference = new Integer[size];
            int[] order = new int[size];
            for (int i = 0; i < size; i++) {
                reference[i] = i;
                order[i] = i;
            }
            Arrays.sort(reference, (a, b) -> {
                int byDistance = Integer.compare(distances[b], distances[a]);
                return byDistance != 0 ? byDistance : Integer.compare(a, b);
            });
            DrawKeyRadixSort.sort(order, primary, secondary, size,
                    new int[size], new int[256]);
            int[] expected = new int[size];
            for (int i = 0; i < size; i++) {
                expected[i] = reference[i];
            }
            assertArrayEquals(expected, order, "trial " + trial + " size " + size);
        }
    }

    @Test
    void opaquePrimaryKeyKeepsPipelineStateLayerOrder() {
        long low = DrawKeyRadixSort.primaryKey(DrawSortKey.encode(1, 10, 0, 0, 0), false);
        long byPipeline = DrawKeyRadixSort.primaryKey(DrawSortKey.encode(1, 11, 0, 0, 0), false);
        long byState = DrawKeyRadixSort.primaryKey(DrawSortKey.encode(1, 10, 1, 0, 0), false);
        long byLayer = DrawKeyRadixSort.primaryKey(DrawSortKey.encode(1, 10, 0, 1, 0), false);
        assertTrue(Long.compareUnsigned(low, byPipeline) < 0);
        assertTrue(Long.compareUnsigned(low, byState) < 0);
        assertTrue(Long.compareUnsigned(low, byLayer) < 0);
        assertTrue(Long.compareUnsigned(byState, byPipeline) < 0);
        assertTrue(Long.compareUnsigned(byLayer, byState) < 0);
    }

    @Test
    void preScanFastPathsPreserveUnsignedLexicographicOrder() {
        // 1. Already sorted in unsigned (primary, secondary) order including high-bit unsigned keys.
        long[] pSorted = {0L, 1L, 0x7FFF_FFFF_FFFF_FFFFL, Long.MIN_VALUE, Long.MIN_VALUE, -1L};
        long[] sSorted = {10L, 5L, 0L, 1L, 2L, 0L};
        int[] order1 = {0, 1, 2, 3, 4, 5};
        DrawKeyRadixSort.sort(order1, pSorted, sSorted, order1.length, new int[order1.length], new int[256]);
        assertArrayEquals(new int[]{0, 1, 2, 3, 4, 5}, order1);

        // 2. Monotonic secondary with unsorted primary (typical ImmediateBatcher frame).
        long[] pUnsorted = {Long.MIN_VALUE, 5L, Long.MIN_VALUE, 5L, -1L};
        long[] sMono = {0L, 1L, 2L, 3L, 4L};
        int[] order2 = {0, 1, 2, 3, 4};
        DrawKeyRadixSort.sort(order2, pUnsorted, sMono, order2.length, new int[order2.length], new int[256]);
        assertArrayEquals(new int[]{1, 3, 0, 2, 4}, order2);

        // 3. Equal primary with unsorted secondary (exercises secondary-only pass + primaryDiff == 0).
        long[] pEqual = {42L, 42L, 42L, 42L};
        long[] sUnsorted = {300L, 10L, 50000L, 10L};
        int[] order3 = {0, 1, 2, 3};
        DrawKeyRadixSort.sort(order3, pEqual, sUnsorted, order3.length, new int[order3.length], new int[256]);
        assertArrayEquals(new int[]{1, 3, 0, 2}, order3);
    }
}
