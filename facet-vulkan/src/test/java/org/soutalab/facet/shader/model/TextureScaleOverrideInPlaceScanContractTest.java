package org.soutalab.facet.shader.model;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A padded relative {@code size.buffer} value is scanned on its
 * ASCII-trimmed bounds in place, with the same rulings the trimmed
 * substring copy gave: ASCII pads land with the exact float bits,
 * control and em-space pads refuse, and non-plain-decimal spellings
 * refuse.
 */
class TextureScaleOverrideInPlaceScanContractTest {

    @Test
    void asciiPaddedRelativeSizesLandExactly() {
        assertRelative(" 0.5 ", 0.5f);
        assertRelative("\t1.0\r\n", 1.0f);
        assertRelative("\u000b2.5\f", 2.5f);
        assertRelative(" .5", 0.5f);
        assertRelative("5. ", 5.0f);
        assertRelative(" 1.0e1 ", 10.0f);
        assertRelative("\t2.5E-1\n", 0.25f);
        assertRelative("0.1", 0.1f);
        assertRelative(" 0.1 ", 0.1f);
    }

    @Test
    void nonAsciiPadsAndGarbledSpellingsStillRefuse() {
        for (String value : new String[] {"\u001c0.5", "0.5\u001f", "\u20030.5",
                "0.5\u2003", " \u001c0.5", "0.5 \u001c", "0x1.0p1", "0.5f",
                "+0.5", "-0.5", "0 .5", "0.5 x", ".", "1.0e", "1.0e+",
                "1.0.0", "0.0", " 0.0 "}) {
            assertThrows(IllegalArgumentException.class,
                    () -> new TextureScaleOverride(value, "1.0"), value);
            assertThrows(IllegalArgumentException.class,
                    () -> new TextureScaleOverride("1.0", value), value);
        }
    }

    @Test
    void matchesCopyingOracleOnRandomizedSpellings() {
        char[] pads = {' ', '\t', '\n', '\r', 0x0b, '\f',
                0x1c, '\u2003', '\u00a0'};
        char[] body = {'0', '1', '5', '9', '.', 'e', 'E', '+', '-',
                'f', 'x', ' ', 0x1c};
        Random random = new Random(352L);
        for (int run = 0; run < 800; run++) {
            StringBuilder token = new StringBuilder();
            int lead = random.nextInt(3);
            for (int i = 0; i < lead; i++) {
                token.append(pads[random.nextInt(pads.length)]);
            }
            int length = 1 + random.nextInt(7);
            for (int i = 0; i < length; i++) {
                token.append(body[random.nextInt(body.length)]);
            }
            int trail = random.nextInt(3);
            for (int i = 0; i < trail; i++) {
                token.append(pads[random.nextInt(pads.length)]);
            }
            String spelling = token.toString();
            assertEquals(oracle(spelling), outcome(spelling),
                    () -> "spelling [" + spelling + "]");
        }
    }

    private static void assertRelative(String value, float expected) {
        TextureScaleOverride override = new TextureScaleOverride(value, "1.0");
        assertTrue(override.isXRelative, value);
        assertEquals(Float.floatToRawIntBits(expected),
                Float.floatToRawIntBits(override.relativeX), value);
    }

    /** Outcome of the x seat: exact bits, or the refusal type. */
    private static String outcome(String value) {
        try {
            TextureScaleOverride override = new TextureScaleOverride(value, "1.0");
            return override.isXRelative
                    ? "relative:" + Float.floatToRawIntBits(override.relativeX)
                    : "absolute:" + override.sizeX;
        } catch (RuntimeException e) {
            return "refused:" + e.getClass().getSimpleName();
        }
    }

    /** The pre-change form: trimmed copy, plain-decimal scan, parse. */
    private static String oracle(String value) {
        try {
            if (value.contains(".")) {
                float relative = oracleParseRelative(value);
                if (!(relative > 0.0f && Float.isFinite(relative))) {
                    throw new IllegalArgumentException(
                            "Buffer size must be positive and finite: " + value);
                }
                return "relative:" + Float.floatToRawIntBits(relative);
            }
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c < '0' || c > '9') {
                    throw new NumberFormatException(
                            "not a plain absolute size: " + value);
                }
            }
            int size = Integer.parseInt(value);
            if (!(size > 0)) {
                throw new IllegalArgumentException(
                        "Buffer size must be positive and finite: " + value);
            }
            return "absolute:" + size;
        } catch (RuntimeException e) {
            return "refused:" + e.getClass().getSimpleName();
        }
    }

    private static float oracleParseRelative(String value) {
        String trimmed = oracleAsciiTrim(value);
        if (!trimmed.isEmpty()
                && (oracleIsPad(trimmed.charAt(0))
                        || oracleIsPad(trimmed.charAt(trimmed.length() - 1)))) {
            throw new NumberFormatException("padded relative size: " + value);
        }
        if (!oracleIsPlainDecimal(trimmed)) {
            throw new NumberFormatException("not a plain relative size: " + value);
        }
        return Float.parseFloat(trimmed);
    }

    private static boolean oracleIsPlainDecimal(String value) {
        int i = 0;
        boolean digits = false;
        while (i < value.length() && value.charAt(i) >= '0' && value.charAt(i) <= '9') {
            i++;
            digits = true;
        }
        if (i >= value.length() || value.charAt(i) != '.') {
            return false;
        }
        i++;
        while (i < value.length() && value.charAt(i) >= '0' && value.charAt(i) <= '9') {
            i++;
            digits = true;
        }
        if (!digits) {
            return false;
        }
        if (i < value.length() && (value.charAt(i) == 'e' || value.charAt(i) == 'E')) {
            i++;
            if (i < value.length() && (value.charAt(i) == '+' || value.charAt(i) == '-')) {
                i++;
            }
            boolean exponentDigits = false;
            while (i < value.length() && value.charAt(i) >= '0' && value.charAt(i) <= '9') {
                i++;
                exponentDigits = true;
            }
            if (!exponentDigits) {
                return false;
            }
        }
        return i == value.length();
    }

    private static String oracleAsciiTrim(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isAsciiWhitespace(value.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
    }

    private static boolean oracleIsPad(char c) {
        return c <= ' ' || Character.isWhitespace(c);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n'
                || c == 0x0b || c == '\f';
    }
}
