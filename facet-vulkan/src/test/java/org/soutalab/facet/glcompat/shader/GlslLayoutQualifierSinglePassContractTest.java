package org.soutalab.facet.glcompat.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * A {@code layout(location = ...)} / {@code layout(binding = ...)}
 * constant used to be read several times at shader compile: up to
 * three substring copies (sign, {@code u} suffix, radix prefix), a
 * {@code Character.digit} validation scan, then
 * {@code Long.parseLong} rescanning the same digits. The sign,
 * suffix and prefix are now bounds in place and the magnitude
 * accumulates in the validation scan itself. Rulings are unchanged:
 * hex/octal/decimal with an optional sign and {@code u} suffix land,
 * everything else refuses with -1.
 */
class GlslLayoutQualifierSinglePassContractTest {

    private static int value(String text) {
        return GlslVulkanPreprocess.layoutQualifierValue(text);
    }

    @Test
    void plainSpellingsLandInTheirRadix() {
        assertEquals(0, value("0"));
        assertEquals(2, value("2"));
        assertEquals(15, value("15"));
        assertEquals(2, value("0x2"));
        assertEquals(31, value("0X1f"));
        assertEquals(255, value("0xff"));
        assertEquals(8, value("010"));
        assertEquals(511, value("0777"));
        assertEquals(2, value("2u"));
        assertEquals(2, value("2U"));
        assertEquals(2, value("0x2u"));
        assertEquals(8, value("010u"));
        assertEquals(2, value("+2"));
        assertEquals(2, value("+0x2"));
        assertEquals(0, value("-0"));
        assertEquals(0, value("-00"));
        assertEquals(0, value("00"));
        assertEquals(0, value("0u"));
        assertEquals(2, value("0x00000002"));
        assertEquals(8, value("000000010"));
    }

    @Test
    void boundariesLandAndOnePastRefuses() {
        assertEquals(Integer.MAX_VALUE, value("2147483647"));
        assertEquals(Integer.MAX_VALUE, value("0x7fffffff"));
        assertEquals(Integer.MAX_VALUE, value("017777777777"));
        assertEquals(-1, value("2147483648"));
        assertEquals(-1, value("0x80000000"));
        assertEquals(-1, value("020000000000"));
        assertEquals(-1, value("99999999999999999999"));
        assertEquals(-1, value("0xffffffff"));
        assertEquals(-1, value("-1"));
        assertEquals(-1, value("-0x1"));
        assertEquals(-1, value("-2147483648"));
    }

    @Test
    void garbleRefuses() {
        assertEquals(-1, value(""));
        assertEquals(-1, value("+"));
        assertEquals(-1, value("-"));
        assertEquals(-1, value("u"));
        assertEquals(-1, value("+u"));
        assertEquals(-1, value("0x"));
        assertEquals(-1, value("0xu"));
        assertEquals(-1, value("0xg"));
        assertEquals(-1, value("08"));
        assertEquals(-1, value("09"));
        assertEquals(-1, value("0b10"));
        assertEquals(-1, value("1_0"));
        assertEquals(-1, value("2l"));
        assertEquals(-1, value("1uu"));
        assertEquals(-1, value("LOC"));
        assertEquals(-1, value("1+1"));
        assertEquals(-1, value("(2)"));
        assertEquals(-1, value(" 1"));
        assertEquals(-1, value("1 "));
        assertEquals(-1, value("++1"));
        // Non-ASCII digits refuse instead of landing as canonical.
        assertEquals(-1, value("١٢"));
        assertEquals(-1, value("２"));
        assertEquals(-1, value("0x２"));
    }
}
