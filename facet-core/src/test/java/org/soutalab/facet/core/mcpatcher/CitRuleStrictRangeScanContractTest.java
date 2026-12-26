package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import java.lang.reflect.Method;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * The {@code a}/{@code a-b}/{@code a-} range grammar is scanned in
 * place instead of copying the trimmed token, copying each end out
 * with substring, re-trimming each copy, and letting
 * {@code Integer.parseInt} walk the digits a second time. The
 * pre-change form is the oracle: every pinned and randomized token
 * must parse (or refuse) exactly as it did, including signed zero,
 * a leading {@code +}, overflow at either int end, ASCII padding
 * around the separator, and Unicode digits, which the ASCII digit
 * scan never claimed.
 */
class CitRuleStrictRangeScanContractTest {

    private static int[] production(String token) throws Exception {
        Method m = CitRule.class.getDeclaredMethod("strictRange", String.class);
        m.setAccessible(true);
        return (int[]) m.invoke(null, token);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r'
                || c == 0x0B || c == '\f';
    }

    private static String asciiTrim(String s) {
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

    private static int oracleEnd(String s) {
        String t = asciiTrim(s);
        int start = t.startsWith("-") ? 1 : 0;
        if (start == t.length()) {
            throw new NumberFormatException(s);
        }
        boolean nonZero = false;
        for (int i = start; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c < '0' || c > '9') {
                throw new NumberFormatException(s);
            }
            nonZero |= c != '0';
        }
        if (start == 1 && !nonZero) {
            throw new NumberFormatException(s);
        }
        return Integer.parseInt(t);
    }

    private static int[] oracle(String s) {
        String t = asciiTrim(s);
        try {
            if (t.endsWith("-")) {
                return new int[]{oracleEnd(t.substring(0, t.length() - 1)),
                        Integer.MIN_VALUE};
            }
            int dash = t.indexOf('-', 1);
            if (dash > 0) {
                return new int[]{oracleEnd(t.substring(0, dash)),
                        oracleEnd(t.substring(dash + 1))};
            }
            int v = oracleEnd(t);
            return new int[]{v, v};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Test
    void pinnedTokensMatchThePreChangeOracle() throws Exception {
        String[] tokens = {
            "0", "5", "007", "-5", "-007", "5-7", "7-5", "-5--3",
            "-5-3", "5--3", "10-", "-10-", "0-", " 5 ", "\t5-7\r\n",
            "5 - 3", "5- 3", "5 -3", "2147483647", "-2147483648",
            "2147483647-", "-2147483648-2147483647", "0002147483647",
            // Refusals: signed zero, plus signs, overflow, garble.
            "-0", "-00", "-0-", "0--0", "+5", "5-+3", "+5-7",
            "2147483648", "-2147483649", "99999999999999999999",
            "0002147483648", "", " ", "-", "--", "5--", "- 5",
            "5 -", "5-3-2", "5.0", "5%", "abc", "5a", "a5", "1_0",
            "٥", "5-٧", "５", "\u00A05", "5\u00A0", "\u00015", "5\u0001",
        };
        for (String token : tokens) {
            assertArrayEquals(oracle(token), production(token), token);
        }
    }

    @Test
    void randomizedTokensMatchThePreChangeOracle() throws Exception {
        String alphabet = "+-0123456789 \t.x%";
        Random random = new Random(20261226L);
        for (int n = 0; n < 800; n++) {
            int length = random.nextInt(10);
            StringBuilder token = new StringBuilder(length);
            for (int i = 0; i < length; i++) {
                token.append(alphabet.charAt(random.nextInt(alphabet.length())));
            }
            String text = token.toString();
            assertArrayEquals(oracle(text), production(text), text);
        }
        // Long digit runs around the int boundary.
        for (int n = 0; n < 200; n++) {
            StringBuilder token = new StringBuilder();
            if (random.nextBoolean()) {
                token.append('-');
            }
            int digits = 8 + random.nextInt(5);
            for (int i = 0; i < digits; i++) {
                token.append((char) ('0' + random.nextInt(10)));
            }
            if (random.nextBoolean()) {
                token.append('-');
                int tail = 1 + random.nextInt(4);
                for (int i = 0; i < tail; i++) {
                    token.append((char) ('0' + random.nextInt(10)));
                }
            }
            String text = token.toString();
            assertArrayEquals(oracle(text), production(text), text);
        }
    }
}
