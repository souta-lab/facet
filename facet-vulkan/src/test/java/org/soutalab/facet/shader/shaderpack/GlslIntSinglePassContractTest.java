package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/**
 * {@code parseGlslInt} accumulates the magnitude in its ASCII-digit
 * validation scan instead of rescanning the same digits with
 * {@code Long.parseLong} after it. Rulings are unchanged: decimal,
 * octal and hex spellings land (padded, signed, long leading zeros,
 * both int bounds in every radix), and empty, double-sign,
 * non-ASCII-digit, invalid-octal and out-of-range spellings refuse
 * with the same messages, including a garbled tail after digits
 * that already overflow and an all-digit long overflow.
 */
class GlslIntSinglePassContractTest {

    @Test
    void decimalOctalAndHexSpellingsLandAsBefore() {
        assertEquals(2048, ConstDirectiveParser.parseGlslInt("2048"));
        assertEquals(0, ConstDirectiveParser.parseGlslInt("0"));
        assertEquals(0, ConstDirectiveParser.parseGlslInt("-0"));
        assertEquals(7, ConstDirectiveParser.parseGlslInt(" +7 "));
        assertEquals(8, ConstDirectiveParser.parseGlslInt("010"));
        assertEquals(-8, ConstDirectiveParser.parseGlslInt("-010"));
        assertEquals(2048, ConstDirectiveParser.parseGlslInt("0x800"));
        assertEquals(-2048, ConstDirectiveParser.parseGlslInt(" -0X800 "));
        assertEquals(255, ConstDirectiveParser.parseGlslInt("+0xff"));
        assertEquals(10, ConstDirectiveParser.parseGlslInt("000000000000000000012"));
        assertEquals(2048, ConstDirectiveParser.parseGlslInt("0x000000000000000000800"));
        assertEquals(Integer.MAX_VALUE, ConstDirectiveParser.parseGlslInt("2147483647"));
        assertEquals(Integer.MIN_VALUE, ConstDirectiveParser.parseGlslInt("-2147483648"));
        assertEquals(Integer.MAX_VALUE, ConstDirectiveParser.parseGlslInt("017777777777"));
        assertEquals(Integer.MIN_VALUE, ConstDirectiveParser.parseGlslInt("-020000000000"));
        assertEquals(Integer.MAX_VALUE, ConstDirectiveParser.parseGlslInt("0x7fffffff"));
        assertEquals(Integer.MIN_VALUE, ConstDirectiveParser.parseGlslInt("-0x80000000"));
    }

    @Test
    void emptyAndInvalidSpellingsKeepTheirMessages() {
        assertEquals("empty integer literal: ",
                assertThrows(NumberFormatException.class,
                        () -> ConstDirectiveParser.parseGlslInt("")).getMessage());
        assertEquals("empty integer literal: 0x",
                assertThrows(NumberFormatException.class,
                        () -> ConstDirectiveParser.parseGlslInt("0x")).getMessage());
        for (String text : new String[] {
                "08", "09", "++1", "+-1", "--1", "0x+1", "0x-1", "12u",
                "0x1g", "1.0", "\u0661\u0662", "\uFF11\uFF12",
                "99999999999999999999u", "0xfffffffffffffffffg" }) {
            assertEquals("invalid integer literal: " + text,
                    assertThrows(NumberFormatException.class,
                            () -> ConstDirectiveParser.parseGlslInt(text), text).getMessage(),
                    text);
        }
    }

    @Test
    void outOfIntRangeKeepsItsMessageAndLongOverflowStillRefuses() {
        for (String text : new String[] {
                "2147483648", "-2147483649", "020000000000", "-020000000001",
                "0x80000000", "-0x80000001", "9999999999",
                "9223372036854775807", "0x7fffffffffffffff",
                "0777777777777777777777" }) {
            assertEquals("integer literal out of range: " + text,
                    assertThrows(NumberFormatException.class,
                            () -> ConstDirectiveParser.parseGlslInt(text), text).getMessage(),
                    text);
        }
        for (String text : new String[] {
                "9223372036854775808", "99999999999999999999",
                "0x8000000000000000", "0xfffffffffffffffff",
                "01000000000000000000000" }) {
            assertThrows(NumberFormatException.class,
                    () -> ConstDirectiveParser.parseGlslInt(text), text);
        }
    }
}
