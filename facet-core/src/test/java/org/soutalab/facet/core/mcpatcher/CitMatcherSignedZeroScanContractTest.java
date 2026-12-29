package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * {@code CitMatcher.isSignedZero} scanned each {@code range:} bound
 * through substring copies plus a {@code chars()} stream on the
 * evaluation path. The in-place offset scan must rule identically:
 * a signed-zero bound ({@code -0}, {@code (-00)}) refuses the range
 * whole, while plain zero, negative and positive bounds parse as
 * before. The old substring/stream form is the oracle below.
 */
class CitMatcherSignedZeroScanContractTest {

    /** The pre-change ruling, verbatim. */
    private static boolean oracleSignedZero(String bound) {
        String t = bound.startsWith("(") ? bound.substring(1, bound.length() - 1) : bound;
        return t.startsWith("-") && t.length() > 1
                && t.substring(1).chars().allMatch(c -> c == '0');
    }

    private static void assertBound(String bound, long value) {
        List<long[]> parsed = CitMatcher.parseRange(bound);
        if (oracleSignedZero(bound)) {
            assertNull(parsed, bound);
        } else {
            assertNotNull(parsed, bound);
            assertEquals(1, parsed.size(), bound);
            assertEquals(value, parsed.get(0)[0], bound);
            assertEquals(value, parsed.get(0)[1], bound);
        }
    }

    @Test
    void signedZeroBoundsRefusePlainAndParenthesised() {
        for (String bound : new String[]{"-0", "-00", "-000"}) {
            assertNull(CitMatcher.parseRange(bound), bound);
            assertNull(CitMatcher.parseRange("(" + bound + ")-5"), bound);
            assertNull(CitMatcher.parseRange("(-5)-(" + bound + ")"), bound);
            assertNull(CitMatcher.parseRange("1 " + bound), bound);
        }
    }

    @Test
    void zeroNegativeAndPositiveBoundsParseUnchanged() {
        assertBound("0", 0);
        assertBound("00", 0);
        assertBound("-1", -1);
        assertBound("-10", -10);
        assertBound("-101", -101);
        assertBound("5", 5);
        List<long[]> range = CitMatcher.parseRange("(-9)-0");
        assertNotNull(range);
        assertEquals(-9, range.get(0)[0]);
        assertEquals(0, range.get(0)[1]);
        List<long[]> open = CitMatcher.parseRange("3-");
        assertNotNull(open);
        assertEquals(3, open.get(0)[0]);
        assertEquals(65535L, open.get(0)[1]);
    }

    @Test
    void randomizedBoundsMatchStreamOracle() {
        Random random = new Random(0xC17L);
        for (int i = 0; i < 400; i++) {
            StringBuilder digits = new StringBuilder();
            int length = 1 + random.nextInt(6);
            for (int j = 0; j < length; j++) {
                // Bias toward zeros so signed-zero shapes occur often.
                digits.append(random.nextInt(3) == 0
                        ? (char) ('0' + random.nextInt(10)) : '0');
            }
            boolean negative = random.nextBoolean();
            String bound = (negative ? "-" : "") + digits;
            long value = Long.parseLong(bound);
            assertBound(bound, value);
            // Parenthesised form only exists for negative bounds in
            // an X-Y token; pair it with a fixed upper bound.
            if (negative) {
                List<long[]> parsed = CitMatcher.parseRange("(" + bound + ")-5");
                if (oracleSignedZero("(" + bound + ")")) {
                    assertNull(parsed, bound);
                } else {
                    assertNotNull(parsed, bound);
                    assertEquals(value, parsed.get(0)[0], bound);
                    assertEquals(5, parsed.get(0)[1], bound);
                }
            }
        }
    }

    @Test
    void malformedBoundsStillRefuse() {
        for (String spec : new String[]{"", " ", "abc", "5-3", "(-0)", "1-2-3"}) {
            assertNull(CitMatcher.parseRange(spec), spec);
        }
    }
}
