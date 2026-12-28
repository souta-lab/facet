package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * A {@code heights=} end accumulates its magnitude in the digit scan
 * itself instead of a digit scan, a zero scan and
 * {@code Integer.parseInt} each re-reading the digits. The rulings
 * are the rescanning form's: plain ASCII digits land (leading zeros
 * included, both int bounds included), a negative end only as
 * {@code -N} or {@code (-N)}, and plus-signed, signed-zero,
 * parenthesised non-negative, garbled, non-ASCII-digit and
 * overflowing ends refuse the token whole.
 */
class CtmHeightSinglePassContractTest {

    private static CtmRule.HeightRange range(String token) {
        List<CtmRule.HeightRange> ranges = CtmRule.parseHeights(List.of(token));
        return ranges == null ? null : ranges.get(0);
    }

    @Test
    void plainEndsLand() {
        assertEquals(new CtmRule.HeightRange(64, 64), range("64"));
        assertEquals(new CtmRule.HeightRange(0, 0), range("0"));
        assertEquals(new CtmRule.HeightRange(7, 7), range("007"));
        assertEquals(new CtmRule.HeightRange(-64, -64), range("-64"));
        assertEquals(new CtmRule.HeightRange(-64, -1), range("(-64)-(-1)"));
        assertEquals(new CtmRule.HeightRange(0, 16), range("0-16"));
        assertEquals(new CtmRule.HeightRange(64, 64), range(" 64 "));
    }

    @Test
    void boundsAndLongLeadingZerosLand() {
        assertEquals(new CtmRule.HeightRange(Integer.MAX_VALUE, Integer.MAX_VALUE),
                range("2147483647"));
        assertEquals(new CtmRule.HeightRange(Integer.MIN_VALUE, Integer.MIN_VALUE),
                range("-2147483648"));
        assertEquals(new CtmRule.HeightRange(64, 64), range("00000000000000000064"));
        assertEquals(new CtmRule.HeightRange(-64, -64), range("-00000000000000000064"));
        assertEquals(new CtmRule.HeightRange(1, 1),
                range("00000000000000000000000000000000000000001"));
    }

    @Test
    void garbledEndsRefuse() {
        assertNull(range("+64"));
        assertNull(range("-0"));
        assertNull(range("-00"));
        assertNull(range("-00000000000000000000"));
        assertNull(range("(64)"));
        assertNull(range("(-0)"));
        assertNull(range("64a"));
        assertNull(range("99999999999999999999a"));
        assertNull(range("٦٤"));
        assertNull(range("６４"));
        assertNull(range("-"));
        assertNull(range(""));
        assertNull(range("2147483648"));
        assertNull(range("-2147483649"));
        assertNull(range("99999999999999999999999"));
        assertNull(range("-99999999999999999999999"));
        assertNull(range("0002147483648"));
    }
}
