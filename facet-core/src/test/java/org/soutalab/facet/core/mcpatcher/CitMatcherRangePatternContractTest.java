package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Perf seat 162 (under #1822): {@code CitMatcher.parseRange}
 * recompiled its two constant patterns on every call — the
 * {@code \s+} token separator via {@code String.split} and the
 * {@code X-Y} token shape via {@code Pattern.compile} per
 * non-plain token — on the {@code rangeMatches} evaluation path.
 * They are now shared {@code static final} patterns compiled from
 * exactly the same text. Every case runs the production range
 * parser or matcher and pins the exact old rulings: open upper
 * bound 65535, parenthesised negative bounds, reversed and
 * signed-zero bounds refusing whole, ASCII-only digits and
 * whitespace, and repeats on the shared-pattern path answering
 * identically.
 */
class CitMatcherRangePatternContractTest {

    private static boolean matches(Object value, String condition) {
        return CitMatcher.nbtConditionMatches(Map.of("n", value), "n", condition);
    }

    private static void assertRange(String spec, long lo, long hi) {
        List<long[]> ranges = CitMatcher.parseRange(spec);
        assertEquals(1, ranges.size(), spec);
        assertEquals(lo, ranges.get(0)[0], spec);
        assertEquals(hi, ranges.get(0)[1], spec);
    }

    @Test
    void rangeTokenShapeIsExact() {
        assertRange("5-9", 5L, 9L);
        assertRange("5-", 5L, 65535L);
        assertRange("(-9)-(-5)", -9L, -5L);
        assertRange("(-9)-5", -9L, 5L);
        assertRange("007-009", 7L, 9L);
        assertNull(CitMatcher.parseRange("9-5"), "reversed still refuses");
        assertNull(CitMatcher.parseRange("5-(-3)"), "reversed still refuses");
        assertNull(CitMatcher.parseRange("(-0)-5"), "signed zero still refuses");
        assertNull(CitMatcher.parseRange("5-(-00)"), "signed zero still refuses");
        assertNull(CitMatcher.parseRange("+5-9"), "a leading + still refuses");
        assertNull(CitMatcher.parseRange("5-+9"), "a leading + still refuses");
        assertNull(CitMatcher.parseRange("5-9-12"));
        assertNull(CitMatcher.parseRange("-5-9"),
                "an unparenthesised negative bound still refuses");
        assertNull(CitMatcher.parseRange("\u0665-\u0669"),
                "Arabic-Indic digits are outside ASCII \\d and still refuse");
        assertNull(CitMatcher.parseRange("99999999999999999999-9"),
                "overflow still refuses whole");
    }

    @Test
    void tokenSplitIsExact() {
        List<long[]> ranges = CitMatcher.parseRange("  1-2\t3\n4-5\r\n6  ");
        assertEquals(4, ranges.size());
        assertEquals(1L, ranges.get(0)[0]);
        assertEquals(2L, ranges.get(0)[1]);
        assertEquals(3L, ranges.get(1)[0]);
        assertEquals(4L, ranges.get(2)[0]);
        assertEquals(5L, ranges.get(2)[1]);
        assertEquals(6L, ranges.get(3)[0]);
        assertNull(CitMatcher.parseRange("5\u00A09"),
                "a non-breaking space is not \\s and does not split");
        assertNull(CitMatcher.parseRange(null));
        assertNull(CitMatcher.parseRange("  \t "));
    }

    @Test
    void repeatedEvaluationsAnswerIdentically() {
        for (int i = 0; i < 3; i++) {
            assertTrue(matches(7, "range:5-9"));
            assertFalse(matches(10, "range:5-9"));
            assertTrue(matches(60000, "range:5-"));
            assertFalse(matches(4, "range:5-"));
            assertTrue(matches(-7, "range:(-9)-(-5)"));
            assertFalse(matches(-4, "range:(-9)-(-5)"));
            List<long[]> two = CitMatcher.parseRange("5-9 20-30");
            assertEquals(2, two.size());
            assertEquals(20L, two.get(1)[0]);
            assertEquals(30L, two.get(1)[1]);
        }
    }
}
