package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Perf seat 342 (under #1822): {@code CitMatcher.parseRange}
 * trimmed a copy of the spec, regex-split it into a token array,
 * and ran a {@code Matcher} plus group substrings per range token
 * on the {@code rangeMatches} evaluation path. Tokens and bounds
 * are now scanned in place on the spec. Every case pins the exact
 * old rulings against a pre-change oracle: the {@code \s} token
 * separator set, open upper bound 65535, parenthesised negative
 * bounds, reversed and signed-zero bounds refusing whole,
 * ASCII-only digits, and {@code long} overflow refusing whole
 * while {@code Long.MIN_VALUE}/{@code MAX_VALUE} still parse.
 */
class CitMatcherRangeScanContractTest {

    private static final Pattern ORACLE_SPLIT = Pattern.compile("\\s+");
    private static final Pattern ORACLE_TOKEN =
            Pattern.compile("(\\(-\\d+\\)|\\d+)-(\\(-\\d+\\)|\\d+)?");

    private static boolean isRawSpace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n'
                || c == '\u000B' || c == '\f';
    }

    private static boolean oracleSignedZero(String bound) {
        String t = bound.startsWith("(")
                ? bound.substring(1, bound.length() - 1) : bound;
        return t.startsWith("-") && t.length() > 1
                && t.substring(1).chars().allMatch(c -> c == '0');
    }

    private static List<long[]> oracle(String spec) {
        if (spec == null || spec.chars().allMatch(c -> isRawSpace((char) c))) {
            return null;
        }
        int start = 0;
        int end = spec.length();
        while (start < end && isRawSpace(spec.charAt(start))) {
            start++;
        }
        while (end > start && isRawSpace(spec.charAt(end - 1))) {
            end--;
        }
        List<long[]> ranges = new ArrayList<>();
        for (String token : ORACLE_SPLIT.split(spec.substring(start, end))) {
            try {
                if (token.matches("-?\\d+")) {
                    if (oracleSignedZero(token)) {
                        return null;
                    }
                    long value = Long.parseLong(token);
                    ranges.add(new long[]{value, value});
                    continue;
                }
                Matcher m = ORACLE_TOKEN.matcher(token);
                if (!m.matches()) {
                    return null;
                }
                if (oracleSignedZero(m.group(1))
                        || (m.group(2) != null && oracleSignedZero(m.group(2)))) {
                    return null;
                }
                long lo = Long.parseLong(m.group(1).startsWith("(")
                        ? m.group(1).substring(1, m.group(1).length() - 1)
                        : m.group(1));
                long hi = m.group(2) == null ? 65535L
                        : Long.parseLong(m.group(2).startsWith("(")
                                ? m.group(2).substring(1, m.group(2).length() - 1)
                                : m.group(2));
                if (lo > hi) {
                    return null;
                }
                ranges.add(new long[]{lo, hi});
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return ranges.isEmpty() ? null : ranges;
    }

    private static void assertSameAsOracle(String spec) {
        List<long[]> expected = oracle(spec);
        List<long[]> actual = CitMatcher.parseRange(spec);
        if (expected == null) {
            assertNull(actual, String.valueOf(spec));
            return;
        }
        assertEquals(expected.size(), actual.size(), String.valueOf(spec));
        for (int i = 0; i < expected.size(); i++) {
            assertEquals(expected.get(i)[0], actual.get(i)[0], String.valueOf(spec));
            assertEquals(expected.get(i)[1], actual.get(i)[1], String.valueOf(spec));
        }
    }

    @Test
    void pinnedRulingsAreExact() {
        String[] specs = {
            "5-9", "5-", "(-9)-(-5)", "(-9)-", "007-009", "9-5",
            "(-0)-5", "5-(-00)", "-0", "-00", "0", "-5", "+5-9",
            "5-+9", "5-9-12", "-5-9", "(-9)5", "(-)-5", "(--5)-9",
            "(-9)-(-5)extra", "5\u00A09", "\u0665-\u0669", "  \t ",
            "  1-2\t3\n4-5\r\n6  ", "1\u000B2\f3", "5-9 20-30 x",
            "9223372036854775807", "9223372036854775808",
            "-9223372036854775808", "-9223372036854775809",
            "(-9223372036854775808)-9223372036854775807",
            "99999999999999999999-9", "5-99999999999999999999",
            "00000000000000000000000005-00000000000000000000000009",
            "-", "(", ")", "(-", "5--9", "5-(-9", "5-9)", "",
        };
        for (String spec : specs) {
            assertSameAsOracle(spec);
        }
        assertSameAsOracle(null);
        List<long[]> open = CitMatcher.parseRange("5-");
        assertTrue(open.get(0)[1] == 65535L);
    }

    @Test
    void randomizedSpecsMatchThePreChangeOracle() {
        String[] pieces = {
            "5", "-5", "(-9)", "-", " ", "\t", "0", "-0", "(-0)",
            "+5", "9", "65535", "99999999999999999999", "\u00A0",
            "\u0665", "(", ")", "007", "-9223372036854775808",
            "9223372036854775807", "\n", "\u000B", "\f", "\r", "x", "",
        };
        Random random = new Random(342L);
        for (int i = 0; i < 400; i++) {
            StringBuilder spec = new StringBuilder();
            int count = 1 + random.nextInt(5);
            for (int j = 0; j < count; j++) {
                spec.append(pieces[random.nextInt(pieces.length)]);
            }
            assertSameAsOracle(spec.toString());
        }
    }
}
