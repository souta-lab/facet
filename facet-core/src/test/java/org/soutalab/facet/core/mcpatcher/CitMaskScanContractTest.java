package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * {@link CitRule}'s {@code damageMask=} scan runs on trimmed bounds in
 * place instead of a trimmed copy (two in {@code parseMask}: blank
 * check, then trim), a plain-spelling scan of the copy, a substring
 * copy of the hex digits, and a second digit walk in
 * {@code Integer.parseInt} / {@code Integer.parseUnsignedInt}. The
 * rulings are the pre-change ones exactly - the copying form below is
 * the oracle - including plus-signed and signed-zero refusal,
 * unsigned 32-bit hex with leading zeros landing and one past
 * refusing, decimal overflow refusal with {@code -2147483648}
 * landing, and ASCII-only pads and digits. Load-time rule parsing,
 * below per-PR percentile resolution; no frame-time claim.
 */
class CitMaskScanContractTest {

    @Test
    void pinnedFormsKeepTheirRulings() {
        assertEquals(0, CitRule.parseMask("0"));
        assertEquals(5, CitRule.parseMask("005"));
        assertEquals(-1, CitRule.parseMask("-1"));
        assertEquals(-5, CitRule.parseMask("-0005"));
        assertEquals(Integer.MAX_VALUE, CitRule.parseMask("2147483647"));
        assertEquals(Integer.MIN_VALUE, CitRule.parseMask("-2147483648"));
        assertEquals(255, CitRule.parseMask("0xFF"));
        assertEquals(255, CitRule.parseMask("0Xff"));
        assertEquals(-1, CitRule.parseMask("0xFFFFFFFF"));
        assertEquals(-1, CitRule.parseMask("0x00000000FFFFFFFF"));
        assertEquals(Integer.MIN_VALUE, CitRule.parseMask("0x80000000"));
        assertEquals(5, CitRule.parseMask(" \t5\f"));
        assertEquals(255, CitRule.parseMask("\u000B0xFF\r\n"));
        assertNull(CitRule.parseMask(null));
        assertNull(CitRule.parseMask(""));
        assertNull(CitRule.parseMask("  \t"));
        assertNull(CitRule.parseMask("+5"));
        assertNull(CitRule.parseMask("-0"));
        assertNull(CitRule.parseMask("-00"));
        assertNull(CitRule.parseMask("2147483648"));
        assertNull(CitRule.parseMask("-2147483649"));
        assertNull(CitRule.parseMask("99999999999999999999"));
        assertNull(CitRule.parseMask("-"));
        assertNull(CitRule.parseMask("0x"));
        assertNull(CitRule.parseMask("0x+5"));
        assertNull(CitRule.parseMask("0x-1"));
        assertNull(CitRule.parseMask("0x100000000"));
        assertNull(CitRule.parseMask("0xFFFFFFFFF"));
        assertNull(CitRule.parseMask("0xFG"));
        assertNull(CitRule.parseMask("5x"));
        assertNull(CitRule.parseMask(" 5 5 "));
        // A control pad, a non-breaking space and a Unicode digit are
        // not ASCII padding or digits, so they still refuse.
        assertNull(CitRule.parseMask("\u001c5"));
        assertNull(CitRule.parseMask("\u00A05"));
        assertNull(CitRule.parseMask("\u0665"));
        assertNull(CitRule.parseMask("0x\u0665"));
    }

    @Test
    void randomizedTokensMatchCopyingOracle() {
        String[] pieces = {"0", "1", "5", "9", "00", "2147483647",
                "2147483648", "-2147483648", "0x", "0X", "FF", "ff",
                "FFFFFFFF", "100000000", "-", "+", " ", "\t", "\u000B",
                "\u001c", "\u00A0", "a", "G", "x", ".", "\u0665", "e"};
        Random random = new Random(1822L);
        for (int run = 0; run < 800; run++) {
            StringBuilder token = new StringBuilder();
            int count = random.nextInt(5);
            for (int i = 0; i < count; i++) {
                token.append(pieces[random.nextInt(pieces.length)]);
            }
            String s = token.toString();
            assertEquals(oracleParseMask(s), CitRule.parseMask(s),
                    () -> "mask <" + s + ">");
        }
        // Boundary runs: digit strings around both int ends and the
        // unsigned hex end, with and without sign/prefix/padding.
        for (int run = 0; run < 200; run++) {
            long base = switch (random.nextInt(3)) {
                case 0 -> Integer.MAX_VALUE;
                case 1 -> -(long) Integer.MIN_VALUE;
                default -> 0xFFFF_FFFFL;
            };
            long value = base + random.nextInt(7) - 3;
            String s = switch (random.nextInt(4)) {
                case 0 -> Long.toString(value);
                case 1 -> "-" + value;
                case 2 -> "0x" + Long.toHexString(value);
                default -> " 0X" + Long.toHexString(value).toUpperCase() + "\t";
            };
            assertEquals(oracleParseMask(s), CitRule.parseMask(s),
                    () -> "mask <" + s + ">");
        }
    }

    // The pre-change copying form, kept as the oracle.
    private static Integer oracleParseMask(String s) {
        if (s == null || oracleAsciiTrim(s).isEmpty()) {
            return null;
        }
        String t = oracleAsciiTrim(s);
        if (!oraclePlainMask(t)) {
            return null;
        }
        try {
            return t.startsWith("0x") || t.startsWith("0X")
                    ? Integer.parseUnsignedInt(t.substring(2), 16)
                    : Integer.parseInt(t);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean oraclePlainMask(String t) {
        if (t.startsWith("0x") || t.startsWith("0X")) {
            if (t.length() == 2) {
                return false;
            }
            for (int i = 2; i < t.length(); i++) {
                char c = t.charAt(i);
                boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f')
                        || (c >= 'A' && c <= 'F');
                if (!hex) {
                    return false;
                }
            }
            return true;
        }
        int start = t.startsWith("-") ? 1 : 0;
        if (start == t.length()) {
            return false;
        }
        boolean nonZero = false;
        for (int i = start; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
            nonZero |= c != '0';
        }
        return start == 0 || nonZero;
    }

    private static String oracleAsciiTrim(String s) {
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
        return c == ' ' || c == '\t' || c == '\n' || c == '\r'
                || c == 0x0B || c == '\f';
    }
}
