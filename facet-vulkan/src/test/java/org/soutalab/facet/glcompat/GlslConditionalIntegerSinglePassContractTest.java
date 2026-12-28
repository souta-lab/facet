package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * A {@code #if} integer literal's magnitude accumulates in its scan
 * instead of copying the token, digit string and magnitude for
 * {@code Long.parseLong} to rescan. The rulings are the old reading's
 * exactly: suffix run first, separators out before the radix is read,
 * overflow past {@code Long.MAX_VALUE} refuses with the token named.
 */
class GlslConditionalIntegerSinglePassContractTest {

    private static long value(String expression) {
        return CompatShaderTransformer.conditionalExpressionValue(expression, Map.of(), 330);
    }

    @Test
    void literalsEvaluateInTheirRadix() {
        assertEquals(130, value("130"));
        assertEquals(16, value("0x10"));
        assertEquals(8, value("010"));
        assertEquals(1000, value("1'000u"));
        assertEquals(31, value("0x1'full"));
        assertEquals(1, value("0'x1"));
        assertEquals(0, value("0'"));
        assertEquals(0, value("0'u"));
    }

    @Test
    void longBoundariesLandAndOnePastRefuses() {
        assertEquals(Long.MAX_VALUE, value("9223372036854775807"));
        assertEquals(Long.MAX_VALUE, value("0x7fffffffffffffff"));
        assertEquals(Long.MAX_VALUE, value("0777777777777777777777"));
        assertThrows(IllegalArgumentException.class, () -> value("9223372036854775808"));
        assertThrows(IllegalArgumentException.class, () -> value("0x8000000000000000"));
        assertThrows(IllegalArgumentException.class, () -> value("01000000000000000000000"));
    }

    @Test
    void leadingZeroRunsDoNotOverflow() {
        assertEquals(1, value("00000000000000000000000001"));
        assertEquals(1, value("0x00000000000000000001"));
        assertEquals(0, value("00000000000000000000000000"));
    }

    @Test
    void malformedLiteralsRefuseNamingTheToken() {
        for (String bad : new String[] {"08", "0x", "0xg", "1u'", "1a", "0b101"}) {
            IllegalArgumentException e =
                    assertThrows(IllegalArgumentException.class, () -> value(bad));
            assertTrue(e.getMessage().contains("'" + bad + "'"), e.getMessage());
        }
    }
}
