package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * TileRange scans tiles=/weights= tokens in place instead of copying
 * the trimmed token, each range end, and the re-trimmed ends, then
 * walking the digits twice. Every ruling of the copying form is
 * pinned against it as oracle: plus-signed and signed-zero tile
 * indices refuse, weights keep accepting what Integer.parseInt
 * accepted (leading +, Unicode digits), control padding degrades,
 * overflow refuses, and -2147483648 lands.
 */
class TileRangeScanContractTest {

    @Test
    void pinnedFormsMatchCopyingForm() {
        List<List<String>> cases = List.of(
                List.of("0-3"), List.of("3-0"), List.of(" 0 - 3 "), List.of("-5"),
                List.of("-5--1"), List.of("-1--5"), List.of("+5"), List.of("-0"),
                List.of("-00-5"), List.of("0-+3"), List.of("<skip>", "<NULL>", "Skip", "null"),
                List.of("<ſkip>"), List.of(""), List.of("   "), List.of("-"),
                List.of("--5"), List.of("5-"), List.of("-5-"), List.of("0-65536"),
                List.of("0-65537"), List.of("2147483647"), List.of("2147483648"),
                List.of("-2147483648"), List.of("-2147483649"),
                List.of("0000000000000005"), List.of("99999999999999999999"),
                List.of("\u001c5"), List.of("0-\u001d3"), List.of("\t7\r\n"),
                List.of("5", "bogus", "2-4", "<skip>"));
        for (List<String> tokens : cases) {
            assertEquals(oracleSlotCount(tokens), TileRange.expandedSlotCount(tokens), tokens.toString());
            if (oracleSlotCount(tokens) <= 70_000) {
                assertEquals(oracleExpand(tokens), TileRange.expand(tokens), tokens.toString());
            }
        }
        List<List<String>> weightCases = List.of(
                List.of("5", "1"), List.of(" 5 ", "+3"), List.of("-0", "-7"),
                List.of("٥", "٣"), List.of("2147483647"), List.of("2147483648"),
                List.of("-2147483648"), List.of(""), List.of("  "), List.of("+"),
                List.of("\u001c5"), List.of("0000000005"), List.of("9999999999999"));
        for (List<String> tokens : weightCases) {
            assertArrayEquals(oracleWeights(tokens, 4), TileRange.weights(tokens, 4),
                    tokens.toString());
            assertArrayEquals(oracleWeights(tokens, 1), TileRange.weights(tokens, 1),
                    tokens.toString());
        }
    }

    @Test
    void randomizedTokensMatchCopyingForm() {
        String alphabet = "01239-+ \t<>skipnulſ٥\u001c.ab";
        Random random = new Random(0x71E5L);
        for (int run = 0; run < 800; run++) {
            int count = 1 + random.nextInt(4);
            List<String> tokens = new ArrayList<>();
            for (int t = 0; t < count; t++) {
                int length = random.nextInt(9);
                StringBuilder token = new StringBuilder();
                for (int i = 0; i < length; i++) {
                    token.append(alphabet.charAt(random.nextInt(alphabet.length())));
                }
                tokens.add(token.toString());
            }
            assertEquals(oracleSlotCount(tokens), TileRange.expandedSlotCount(tokens),
                    tokens.toString());
            assertEquals(oracleExpand(tokens), TileRange.expand(tokens), tokens.toString());
            assertArrayEquals(oracleWeights(tokens, 5), TileRange.weights(tokens, 5),
                    tokens.toString());
        }
    }

    // Pre-change copying form, verbatim rulings, as oracle.

    private static long oracleSlotCount(List<String> tokens) {
        long total = 0;
        for (String token : tokens) {
            String s = oracleTrim(token);
            int dash = s.indexOf('-', 1);
            long contribution = 1;
            if (dash > 0) {
                try {
                    int a = oracleParseTileIndex(oracleTrim(s.substring(0, dash)));
                    int b = oracleParseTileIndex(oracleTrim(s.substring(dash + 1)));
                    long span = Math.abs((long) b - (long) a);
                    contribution = span > TileRange.MAX_RANGE_SPAN ? 1 : span + 1;
                } catch (NumberFormatException ignored) {
                    contribution = 1;
                }
            }
            total += contribution;
        }
        return total;
    }

    private static List<Integer> oracleExpand(List<String> tokens) {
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

    private static int oracleParseTileIndex(String s) {
        int start = s.startsWith("-") ? 1 : 0;
        if (start == s.length()) {
            throw new NumberFormatException(s);
        }
        boolean nonZero = false;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                throw new NumberFormatException(s);
            }
            nonZero |= c != '0';
        }
        if (start == 1 && !nonZero) {
            throw new NumberFormatException(s);
        }
        return Integer.parseInt(s);
    }

    private static int[] oracleWeights(List<String> tokens, int slots) {
        int[] w = new int[Math.max(slots, 0)];
        java.util.Arrays.fill(w, 1);
        int defined = Math.min(tokens.size(), w.length);
        long sum = 0;
        for (int i = 0; i < defined; i++) {
            try {
                w[i] = Math.max(0, Integer.parseInt(oracleTrim(tokens.get(i))));
            } catch (NumberFormatException e) {
                w[i] = 1;
            }
            sum += w[i];
        }
        if (defined > 0 && defined < w.length) {
            java.util.Arrays.fill(w, defined, w.length, (int) (sum / defined));
        }
        return w;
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
}
