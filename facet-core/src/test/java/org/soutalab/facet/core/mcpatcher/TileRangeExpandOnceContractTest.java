package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * Perf seat 380 (under #1822): {@code TileRange.expand} parsed every
 * range token twice -- once for the budget slot count and again to
 * emit it -- and let the output list grow by doubling. Each token is
 * now parsed once while the same total is counted and the output is
 * presized to it. Every ruling is pinned against the two-pass form
 * as oracle: special tokens keep their SKIP slot in any case, ranges
 * run both directions, a range wider than the per-token cap or an
 * unparseable token collapses to one SKIP, and an over-budget list
 * refuses whole with the same named wording before emitting.
 */
class TileRangeExpandOnceContractTest {

    @Test
    void pinnedFormsMatchTwoPassForm() {
        List<List<String>> cases = List.of(
                List.of(), List.of("0-3"), List.of("3-0"), List.of(" 0 - 3 "),
                List.of("-5"), List.of("-5--1"), List.of("-1--5"),
                List.of("<skip>", "<NULL>", "Skip", "null", "5", "bogus", "2-4"),
                List.of("+5", "-0", "", "   ", "-", "--5", "5-", "0-+3"),
                List.of("0-65537"), List.of("2147483647"), List.of("-2147483648"),
                List.of("5", "5", "0-0", "0-0", "<skip>"));
        for (List<String> tokens : cases) {
            assertEquals(oracleExpand(tokens), TileRange.expand(tokens), tokens.toString());
            assertEquals(TileRange.expandedSlotCount(tokens),
                    TileRange.expand(tokens).size(), tokens.toString());
        }
    }

    @Test
    void overBudgetRefusesWithSameWordingAndNullsRefuse() {
        List<String> over = Stream.generate(() -> "0-65536").limit(17).toList();
        IllegalArgumentException refusal = assertThrows(IllegalArgumentException.class,
                () -> TileRange.expand(over));
        assertEquals(TileRange.budgetRefusal("tiles", over), refusal.getMessage());
        // A null token refuses during the scan, ahead of the budget
        // refusal, exactly as the counting pass ruled.
        List<String> overWithNull = new ArrayList<>(over);
        overWithNull.add(null);
        assertThrows(NullPointerException.class, () -> TileRange.expand(overWithNull));
        assertThrows(NullPointerException.class, () -> TileRange.expand(null));
        assertThrows(NullPointerException.class,
                () -> TileRange.expand(Arrays.asList("1", null)));
    }

    @Test
    void randomizedTokensMatchTwoPassForm() {
        String alphabet = "01239-+ \t<>skipnul.ab";
        Random random = new Random(0x380L);
        for (int run = 0; run < 800; run++) {
            int count = random.nextInt(6);
            List<String> tokens = new ArrayList<>();
            for (int t = 0; t < count; t++) {
                int length = random.nextInt(9);
                StringBuilder token = new StringBuilder();
                for (int i = 0; i < length; i++) {
                    token.append(alphabet.charAt(random.nextInt(alphabet.length())));
                }
                tokens.add(token.toString());
            }
            assertEquals(oracleExpand(tokens), TileRange.expand(tokens), tokens.toString());
            assertEquals(TileRange.expandedSlotCount(tokens),
                    TileRange.expand(tokens).size(), tokens.toString());
        }
    }

    // Pre-change two-pass form, verbatim rulings, as oracle. The
    // budget count is TileRange.expandedSlotCount, which this seat
    // did not change.

    private static List<Integer> oracleExpand(List<String> tokens) {
        String refusal = TileRange.budgetRefusal("tiles", tokens);
        if (refusal != null) {
            throw new IllegalArgumentException(refusal);
        }
        List<Integer> out = new ArrayList<>();
        for (String token : tokens) {
            String t = oracleTrim(token);
            if (t.equalsIgnoreCase("<skip>") || t.equalsIgnoreCase("<null>")
                    || t.equalsIgnoreCase("skip") || t.equalsIgnoreCase("null")) {
                out.add(TileRange.SKIP);
                continue;
            }
            int dash = t.indexOf('-', 1);
            if (dash > 0) {
                try {
                    int a = oracleParseTileIndex(oracleTrim(t.substring(0, dash)));
                    int b = oracleParseTileIndex(oracleTrim(t.substring(dash + 1)));
                    long span = Math.abs((long) b - (long) a);
                    if (span > TileRange.MAX_RANGE_SPAN) {
                        out.add(TileRange.SKIP);
                        continue;
                    }
                    if (b >= a) {
                        for (long i = a; i <= b; i++) {
                            out.add((int) i);
                        }
                    } else {
                        for (long i = a; i >= b; i--) {
                            out.add((int) i);
                        }
                    }
                    continue;
                } catch (NumberFormatException e) {
                    out.add(TileRange.SKIP);
                    continue;
                }
            }
            try {
                out.add(oracleParseTileIndex(t));
            } catch (NumberFormatException e) {
                out.add(TileRange.SKIP);
            }
        }
        return out;
    }

    private static String oracleTrim(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && isAsciiWhitespace(s.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(start, end);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0x0B || c == '\f';
    }

    private static int oracleParseTileIndex(String s) {
        boolean negative = s.startsWith("-");
        String digits = negative ? s.substring(1) : s;
        if (digits.isEmpty() || !digits.chars().allMatch(c -> c >= '0' && c <= '9')) {
            throw new NumberFormatException(s);
        }
        long value = Long.parseLong(s);
        if (value > Integer.MAX_VALUE || value < Integer.MIN_VALUE
                || (negative && value == 0)) {
            throw new NumberFormatException(s);
        }
        return (int) value;
    }
}
