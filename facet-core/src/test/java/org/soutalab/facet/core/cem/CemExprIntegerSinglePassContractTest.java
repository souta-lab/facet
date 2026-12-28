package org.soutalab.facet.core.cem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/**
 * A plain integer literal in a CEM expression is accumulated in the
 * tokenizer's digit scan and carried on the token instead of being
 * rescanned by {@code Float.parseFloat} in the parser. The value must
 * stay the one {@code parseFloat} produced, bit for bit: integers past
 * the exact-float range (which round), the nine-digit accumulation
 * bound and its longer fallback, fraction spellings on the unchanged
 * path, and the literal-integer {@code smooth()} ID read from the same
 * constant.
 */
class CemExprIntegerSinglePassContractTest {

    private static float number(String expr) {
        CemExpr parsed = CemExprParser.parseFloat(expr, null);
        return ((CemExpr.FloatConst) parsed).value();
    }

    private static void assertBits(String expr, float expected) {
        assertEquals(Float.floatToRawIntBits(expected),
                Float.floatToRawIntBits(number(expr)), expr);
    }

    @Test
    void plainIntegersKeepTheirExactValue() {
        assertBits("0", 0.0f);
        assertBits("1", 1.0f);
        assertBits("2", 2.0f);
        assertBits("90", 90.0f);
        assertBits("180", 180.0f);
        assertBits("0000123", 123.0f);
        assertBits("214748364", 214748364.0f);
        // Nine digits: the widest accumulated form.
        assertBits("999999999", 999999999.0f);
        assertBits("123456789", 123456789.0f);
    }

    @Test
    void integersPastTheExactFloatRangeRoundAsParseFloatDid() {
        // 2^24 + 1 rounds down to 2^24; the accumulated int converts
        // with the same rounding parseFloat applied to the digits.
        assertBits("16777216", 16777216.0f);
        assertBits("16777217", 16777216.0f);
        assertBits("16777219", 16777220.0f);
    }

    @Test
    void longerIntegersAndFractionsKeepTheParseFloatPath() {
        // 10+ digits pass the accumulation bound and fall back.
        assertBits("1234567890", 1234567890.0f);
        assertBits("12345678901234567890", 12345678901234567890.0f);
        assertBits("0000000000000000000000123", 123.0f);
        // Fraction spellings are unchanged, trailing dot included.
        assertBits("0.5", 0.5f);
        assertBits("1.5", 1.5f);
        assertBits("3.14159265", 3.14159265f);
        assertBits("1.", 1.0f);
        assertBits("0.", 0.0f);
    }

    @Test
    void malformedAndNonFiniteLiteralsStillRefuse() {
        for (String expr : new String[] {
                "1.2.3", "1..2",
                // Finite digits, non-finite float: the fallback path's
                // refusal, for a plain integer and a fraction alike.
                "999999999999999999999999999999999999999",
                "999999999999999999999999999999999999999.5"}) {
            assertThrows(CemParseException.class, () -> number(expr), expr);
        }
    }

    @Test
    void smoothLiteralIdReadsTheAccumulatedConstant() {
        CemExpr parsed = CemExprParser.parseFloat("smooth(7, 90)", null);
        assertEquals(7, ((CemExpr.SmoothExpr) parsed).id());
        assertThrows(CemParseException.class,
                () -> CemExprParser.parseFloat("smooth(1.5, 90)", null));
    }
}
