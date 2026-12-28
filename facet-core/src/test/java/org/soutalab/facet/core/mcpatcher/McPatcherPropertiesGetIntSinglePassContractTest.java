package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * {@code getInt} runs for every integer-valued MCPatcher property
 * read at pack load. It validated the ASCII digits in one scan,
 * then {@code Integer.parseInt} rescanned the same digits, throwing
 * on overflow. The scan now accumulates the magnitude as it
 * validates; the rulings are unchanged: an optional {@code -} then
 * ASCII digits only, plain forms ({@code 5}, {@code 05}, {@code -3},
 * {@code -0}) and both int bounds land, long leading zeros land,
 * and a leading {@code +}, non-ASCII digits, a garbled tail (even
 * after overflowing digits) or an all-digit overflow fall back.
 */
class McPatcherPropertiesGetIntSinglePassContractTest {

    private static final int FALLBACK = -777;

    private static int getInt(String core) {
        return McPatcherProperties.parse("k=" + core + "\n").getInt("k", FALLBACK);
    }

    /** The pre-change implementation, as oracle (unpadded cores). */
    private static int oracle(String v) {
        int digits = !v.isEmpty() && v.charAt(0) == '-' ? 1 : 0;
        if (digits >= v.length()) {
            return FALLBACK;
        }
        for (int i = digits; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c < '0' || c > '9') {
                return FALLBACK;
            }
        }
        try {
            return Integer.parseInt(v, 0, v.length(), 10);
        } catch (NumberFormatException e) {
            return FALLBACK;
        }
    }

    @Test
    void fixedSpellingsKeepTheirRulings() {
        String[] cores = {
                "", "-", "+", "0", "00", "+0", "-0", "-00", "5", "007", "-5", "-007",
                "+5", "2147483647", "-2147483648", "2147483648", "-2147483649",
                "9999999999", "99999999999999999999", "0002147483648", "21474836470",
                "4294967296", "5a", "a5", "1.5", "0x10", "--1", "+-1", "1-1",
                "2147483648a", "99999999999999999999a", "-0a",
                "00000000000000000005", "-00000000002147483648",
                "-00000000002147483649", "\u0665", "\uFF11\uFF12\uFF13", "1_000",
        };
        for (String core : cores) {
            assertEquals(oracle(core), getInt(core), "value: '" + core + "'");
        }
        // Escaped padding trims by the same bounds as before, and a
        // missing key still falls back.
        McPatcherProperties p = McPatcherProperties.parse(
                "a=\\ 42\\ \nb=\\ -2147483648\\ \nc=\\ +5\\ \n");
        assertEquals(42, p.getInt("a", FALLBACK));
        assertEquals(Integer.MIN_VALUE, p.getInt("b", FALLBACK));
        assertEquals(FALLBACK, p.getInt("c", FALLBACK));
        assertEquals(FALLBACK, p.getInt("missing", FALLBACK));
    }

    @Test
    void randomizedSpellingsMatchTheOracle() {
        Random random = new Random(535);
        String alphabet = "0123456789-+xa.eE\u0665\uFF15";
        for (int i = 0; i < 20_000; i++) {
            int length = random.nextInt(16);
            StringBuilder core = new StringBuilder();
            for (int j = 0; j < length; j++) {
                core.append(alphabet.charAt(random.nextInt(alphabet.length())));
            }
            String v = core.toString();
            assertEquals(oracle(v), getInt(v), "value: '" + v + "'");
        }
        for (int i = 0; i < 5_000; i++) {
            StringBuilder core = new StringBuilder();
            if (random.nextInt(3) == 0) {
                core.append('-');
            } else if (random.nextInt(5) == 0) {
                core.append('+');
            }
            int zeros = random.nextInt(25);
            for (int j = 0; j < zeros; j++) {
                core.append('0');
            }
            core.append(random.nextLong(5_000_000_000L));
            if (random.nextInt(4) == 0) {
                core.append('x');
            }
            String v = core.toString();
            assertEquals(oracle(v), getInt(v), "value: '" + v + "'");
        }
    }
}
