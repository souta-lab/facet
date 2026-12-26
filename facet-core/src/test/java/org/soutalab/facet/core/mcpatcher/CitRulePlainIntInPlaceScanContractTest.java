package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/**
 * {@code weight=} is asked twice per CIT rule parse: the refusal
 * scan validates it and the rule parse reads it. Both used to copy
 * the trimmed token, scan the copy for the plain spelling, then let
 * {@code Integer.parseInt} walk the digits again. The trimmed
 * bounds are now scanned in place, accumulating the value, with
 * the pre-change copying implementation as oracle: ASCII
 * whitespace is the only padding, a leading {@code +} and signed
 * zero still garble, and one past either int end still refuses.
 */
class CitRulePlainIntInPlaceScanContractTest {

    /** The pre-change shape: asciiTrim copy, spelling scan, parseInt. */
    private static int oracle(String s) {
        int lo = 0;
        int hi = s.length();
        while (lo < hi && isAsciiWhitespace(s.charAt(lo))) {
            lo++;
        }
        while (hi > lo && isAsciiWhitespace(s.charAt(hi - 1))) {
            hi--;
        }
        String t = s.substring(lo, hi);
        int start = t.startsWith("-") ? 1 : 0;
        if (start == t.length()) {
            throw new NumberFormatException(t);
        }
        boolean nonZero = false;
        for (int i = start; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c < '0' || c > '9') {
                throw new NumberFormatException(t);
            }
            nonZero |= c != '0';
        }
        if (start == 1 && !nonZero) {
            throw new NumberFormatException(t);
        }
        return Integer.parseInt(t);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r'
                || c == 0x0B || c == '\f';
    }

    private static void assertSameRuling(String s) {
        Integer expected;
        try {
            expected = oracle(s);
        } catch (NumberFormatException e) {
            expected = null;
        }
        if (expected == null) {
            assertThrows(NumberFormatException.class,
                    () -> CitRule.parsePlainInt(s), s);
        } else {
            assertEquals(expected.intValue(), CitRule.parsePlainInt(s), s);
        }
    }

    @Test
    void pinnedWeightsKeepTheirRulings() {
        assertEquals(5, CitRule.parsePlainInt("5"));
        assertEquals(5, CitRule.parsePlainInt(" 005 "));
        assertEquals(0, CitRule.parsePlainInt("\t0\n"));
        assertEquals(-5, CitRule.parsePlainInt("-5"));
        assertEquals(Integer.MAX_VALUE, CitRule.parsePlainInt("2147483647"));
        assertEquals(Integer.MIN_VALUE, CitRule.parsePlainInt(" -2147483648 "));
        for (String s : new String[] {"+5", "+0", "-0", "-00", "", " ", "-",
                "--5", "5%", "0x10", "2147483648", "-2147483649",
                "99999999999999999999", "garbage", "5 5", "- 5",
                "\u00015", "5\u0001", "\u00A05", "\uFF15", "\u0665"}) {
            assertSameRuling(s);
        }
    }

    @Test
    void generatedSpellingsMatchTheCopyingOracle() {
        String[] pads = {"", " ", "  ", "\t", "\n", "\r\n", "\u000B", "\f",
                "\u0001", "\u00A0", "\u3000", " \t "};
        String[] bodies = {"0", "00", "5", "005", "-5", "-005", "+5", "-0",
                "-00", "", "-", "--5", "5%", "0x10", "2147483647",
                "2147483648", "-2147483648", "-2147483649",
                "0002147483647", "0002147483648", "-0002147483648",
                "9999999999", "123456789", "-123456789", "5a", "a5",
                "\uFF15", "\u0665", "5.0", "1_000"};
        int checked = 0;
        for (String left : pads) {
            for (String body : bodies) {
                for (String right : pads) {
                    assertSameRuling(left + body + right);
                    checked++;
                }
            }
        }
        assertEquals(pads.length * bodies.length * pads.length, checked);
    }
}
