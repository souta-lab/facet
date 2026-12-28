package org.soutalab.facet.forge.splash.cls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * A plain integer or hex literal accumulates its magnitude in the
 * digit scan that already walks it, instead of a shape scan plus a
 * bounds parse (or a substring copy, underscore strip and parse)
 * rescanning the same digits. Every ruling of the rescan parse is
 * kept: underscore forms land, floating forms still land as doubles
 * even past the long bound, and overflow/empty refusals keep their
 * exact messages, stripped of underscores where the old parse
 * stripped them.
 */
class ClsExpressionIntegerSinglePassContractTest {

    private static Object evaluate(String source) {
        return ClsExpression.compile(source).evaluate(Map.of(), Map.of(),
                (name, arguments) -> List.copyOf(arguments));
    }

    @Test
    void plainIntegersAccumulate() {
        assertEquals(0L, evaluate("0"));
        assertEquals(42L, evaluate("42"));
        assertEquals(7L, evaluate("007"));
        assertEquals(1000L, evaluate("1_000"));
        assertEquals(1000L, evaluate("1000_"));
        assertEquals(Long.MAX_VALUE, evaluate("9223372036854775807"));
        assertEquals(Long.MAX_VALUE, evaluate("9_223_372_036_854_775_807"));
        assertEquals(43L, evaluate("42+1"));
    }

    @Test
    void hexLiteralsAccumulate() {
        assertEquals(0L, evaluate("0x0"));
        assertEquals(255L, evaluate("0xFF"));
        assertEquals(255L, evaluate("0x_FF"));
        assertEquals(255L, evaluate("0xF_F"));
        assertEquals(-1L, evaluate("0xFFFFFFFFFFFFFFFF"));
        assertEquals(255L, evaluate("0x000000000000000000FF"));
        assertEquals(256L, evaluate("0xFF+1"));
    }

    @Test
    void floatingFormsStillLandAsDoubles() {
        assertEquals(5.5, evaluate("5.5"));
        assertEquals(0.5, evaluate(".5"));
        assertEquals(1000.0, evaluate("1_000.0"));
        assertEquals(1000.0, evaluate("1_0e2"));
        // Past the long bound a floating tail still rules the shape:
        // the discarded magnitude must not refuse the literal.
        assertEquals(1.0e20, evaluate("99999999999999999999.5"));
        assertEquals(1.0e20, evaluate("99999999999999999999e0"));
    }

    @Test
    void overflowRefusalsKeepTheirMessages() {
        NumberFormatException decimal = assertThrows(NumberFormatException.class,
                () -> evaluate("9223372036854775808"));
        assertEquals("For input string: \"9223372036854775808\"", decimal.getMessage());
        NumberFormatException decimalUnderscore = assertThrows(NumberFormatException.class,
                () -> evaluate("9_223_372_036_854_775_808"));
        assertEquals("For input string: \"9223372036854775808\"",
                decimalUnderscore.getMessage());
        NumberFormatException hex = assertThrows(NumberFormatException.class,
                () -> evaluate("0x10000000000000000"));
        assertEquals("String value 10000000000000000 exceeds range of unsigned long.",
                hex.getMessage());
        NumberFormatException hexUnderscore = assertThrows(NumberFormatException.class,
                () -> evaluate("0x1_0000000000000000"));
        assertEquals("String value 10000000000000000 exceeds range of unsigned long.",
                hexUnderscore.getMessage());
    }

    @Test
    void emptyFormsStillRefuse() {
        NumberFormatException emptyHex = assertThrows(NumberFormatException.class,
                () -> evaluate("0x"));
        assertEquals("For input string: \"\" under radix 16", emptyHex.getMessage());
        NumberFormatException underscoreHex = assertThrows(NumberFormatException.class,
                () -> evaluate("0x_"));
        assertEquals("For input string: \"\" under radix 16", underscoreHex.getMessage());
        assertThrows(NumberFormatException.class, () -> evaluate("."));
    }
}
