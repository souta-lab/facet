package org.soutalab.facet.core.cem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/**
 * A plain integer in a {@code .jem}/{@code .jpm} file is accumulated in
 * the grammar scan instead of being copied out with {@code substring}
 * and rescanned by {@code Double.parseDouble}. The value must stay the
 * one {@code parseDouble} produced, bit for bit: signed zero, integers
 * past the exact-double range (which round), the 18-digit accumulation
 * bound and its longer fallback, and fraction/exponent spellings on
 * the unchanged path.
 */
class CemJsonIntegerSinglePassContractTest {

    private static double number(String token) {
        CemJson.Arr arr = (CemJson.Arr) CemJson.parse("[" + token + "]");
        return ((CemJson.Num) arr.elements().get(0)).value();
    }

    private static void assertBits(String token, double expected) {
        assertEquals(Double.doubleToRawLongBits(expected),
                Double.doubleToRawLongBits(number(token)), token);
    }

    @Test
    void plainIntegersKeepTheirExactValue() {
        assertBits("0", 0.0);
        assertBits("-0", -0.0);
        assertBits("1", 1.0);
        assertBits("-1", -1.0);
        assertBits("16", 16.0);
        assertBits("1024", 1024.0);
        assertBits("-256", -256.0);
        assertBits("2147483647", 2147483647.0);
        assertBits("-2147483648", -2147483648.0);
    }

    @Test
    void integersPastTheExactDoubleRangeRoundAsParseDoubleDid() {
        // 2^53 + 1 rounds down to 2^53; the accumulated long converts
        // with the same rounding parseDouble applied to the digits.
        assertBits("9007199254740992", 9007199254740992.0);
        assertBits("9007199254740993", 9007199254740992.0);
        assertBits("-9007199254740993", -9007199254740992.0);
        // 18 digits: the widest accumulated form.
        assertBits("123456789012345678", 123456789012345678.0);
        assertBits("-123456789012345678", -123456789012345678.0);
        assertBits("999999999999999999", 999999999999999999.0);
    }

    @Test
    void longerIntegersAndOtherSpellingsKeepTheParseDoublePath() {
        // 19+ digits overflow the accumulation bound and fall back.
        assertBits("1234567890123456789", 1234567890123456789.0);
        assertBits("12345678901234567890", 12345678901234567890.0);
        assertBits("-12345678901234567890", -12345678901234567890.0);
        assertBits("999999999999999999999999999999", 999999999999999999999999999999.0);
        // Fraction and exponent spellings are unchanged.
        assertBits("1.5", 1.5);
        assertBits("-0.25", -0.25);
        assertBits("-0.0", -0.0);
        assertBits("1e3", 1000.0);
        assertBits("1.5E-3", 0.0015);
        assertBits("3.141592653589793", 3.141592653589793);
        assertBits("5e-324", 5e-324);
    }

    @Test
    void malformedAndNonFiniteNumbersStillRefuse() {
        for (String token : new String[] {
                "-", "+1", "01", "1.", "1e", "1e+", ".5", "1a", "--1", "1e999", "-1e999"}) {
            assertThrows(CemParseException.class, () -> number(token), token);
        }
    }
}
