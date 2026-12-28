package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Second-round perf seat 347 (under #1822): expand keeps each parsed
 * token as one pair in a single int[2 * count] -- a range's two ends,
 * a single index repeated, the SKIP pair for skip/null/unparseable/
 * too-wide -- and the index/weight parses report refusal in a packed
 * return instead of throwing. The pair encoding's edge is that equal
 * ends must emit exactly one slot whether they came from a single
 * index, a degenerate range, or the SKIP pair, and a literal -1
 * index must stay indistinguishable from SKIP. Weights keep the
 * Integer.parseInt rulings (leading +, Unicode digits, -2147483648)
 * with ASCII digits read directly.
 */
class TileRangePackedPairContractTest {

    @Test
    void pairEncodingEmitsEachTokenShapeOnce() {
        assertEquals(List.of(5), TileRange.expand(List.of("5")));
        assertEquals(List.of(5), TileRange.expand(List.of("5-5")));
        assertEquals(List.of(-1), TileRange.expand(List.of("-1")));
        assertEquals(List.of(-1), TileRange.expand(List.of("-1--1")));
        assertEquals(List.of(-1), TileRange.expand(List.of("<skip>")));
        assertEquals(List.of(-1), TileRange.expand(List.of("bogus")));
        assertEquals(List.of(-1), TileRange.expand(List.of("0-65537")));
        assertEquals(List.of(3, 2, 1, 0, -1), TileRange.expand(List.of("3--1")));
        assertEquals(List.of(-1, 0, 1, 2), TileRange.expand(List.of("-1-2")));
        assertEquals(List.of(0, 1, 2, -1, 7, -1, 4),
                TileRange.expand(List.of("0-2", "<NULL>", "7", "+5", "4-4")));
        assertEquals(List.of(Integer.MAX_VALUE),
                TileRange.expand(List.of("2147483647")));
        assertEquals(List.of(Integer.MIN_VALUE),
                TileRange.expand(List.of("-2147483648")));
        assertEquals(List.of(-1), TileRange.expand(List.of("2147483648")));
        assertEquals(List.of(-1), TileRange.expand(List.of("-0")));
        assertEquals(List.of(), TileRange.expand(List.of()));
        assertEquals(4, TileRange.expandedSlotCount(List.of("0-2", "bogus")));
        assertEquals(1, TileRange.expandedSlotCount(List.of("0-65537")));
        assertEquals(1, TileRange.expandedSlotCount(List.of("bogus-3")));
    }

    @Test
    void weightsKeepParseIntRulings() {
        assertArrayEquals(new int[] {5, 3, 4, 4},
                TileRange.weights(List.of("5", "+3"), 4));
        assertArrayEquals(new int[] {5, 3},
                TileRange.weights(List.of("٥", "٣"), 2));
        assertArrayEquals(new int[] {0, 0, 1, 1},
                TileRange.weights(List.of("-2147483648", "-7", "bogus", "2147483648"), 4));
        assertArrayEquals(new int[] {1, 1},
                TileRange.weights(List.of("99999999999999999999", ""), 2));
        assertArrayEquals(new int[] {0},
                TileRange.weights(List.of("-0"), 1));
        assertArrayEquals(new int[] {},
                TileRange.weights(List.of("5"), 0));
        assertArrayEquals(new int[] {1, 1, 1},
                TileRange.weights(List.of(), 3));
    }

    @Test
    void budgetAndNullRefusalsUnchanged() {
        List<String> over = List.of("0-65536", "0-65536", "0-65536", "0-65536",
                "0-65536", "0-65536", "0-65536", "0-65536", "0-65536", "0-65536",
                "0-65536", "0-65536", "0-65536", "0-65536", "0-65536", "0-65536",
                "0");
        IllegalArgumentException refusal = assertThrows(IllegalArgumentException.class,
                () -> TileRange.expand(over));
        assertEquals(TileRange.budgetRefusal("tiles", over), refusal.getMessage());
        assertThrows(NullPointerException.class, () -> TileRange.expand(null));
        assertThrows(NullPointerException.class,
                () -> TileRange.expand(java.util.Arrays.asList("5", null)));
        assertThrows(NullPointerException.class, () -> TileRange.weights(null, 1));
    }
}
