package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Perf seat 158 (under #1822): the three {@code String.matches}
 * shape checks in {@link CitMatcher} — the raw compound key and
 * unquoted raw token shape {@code [A-Za-z0-9._+-]+} and the plain
 * range integer shape {@code -?\d+} — compiled their regex on
 * every condition evaluation. They now scan in place. Every case
 * runs the production matcher, refusal check or range parser and
 * pins the exact old shapes: ASCII only, so a Unicode letter or
 * digit still refuses, a leading {@code +} range bound still
 * refuses, and signed zero still refuses whole.
 */
class CitMatcherRawRangeShapeScanContractTest {

    private static boolean matches(Object value, String condition) {
        return CitMatcher.nbtConditionMatches(Map.of("n", value), "n", condition);
    }

    @Test
    void unquotedRawTokenShapeIsExact() {
        assertTrue(matches("Excalibur", "raw:Excalibur"));
        assertTrue(matches("a.b-c+d_e9", "raw:a.b-c+d_e9"));
        assertTrue(matches("+", "raw:+"), "a lone + is a token, not a number");
        assertTrue(matches("-", "raw:-"), "a lone - is a token, not a number");
        assertTrue(matches(".", "raw:."));
        assertFalse(matches("Excalibur", "raw:excalibur"), "case stays exact");
        assertNotNull(CitMatcher.nbtValueRefusal("raw:a/b"));
        assertNotNull(CitMatcher.nbtValueRefusal("raw:caf\u00e9"),
                "a Unicode letter is outside the ASCII token shape");
        assertNotNull(CitMatcher.nbtValueRefusal("raw:a:b"));
        assertNull(CitMatcher.nbtValueRefusal("raw:a.b-c+d_e9"));
    }

    @Test
    void rawCompoundKeyShapeIsExact() {
        Map<String, Object> nbt = Map.of("a.b-c+d_e9", "x");
        assertTrue(matches(nbt, "raw:{a.b-c+d_e9:x}"));
        assertFalse(matches(nbt, "raw:{a.b-c+d_e9:y}"));
        assertNull(CitMatcher.nbtValueRefusal("raw:{a:1}"));
        assertNotNull(CitMatcher.nbtValueRefusal("raw:{a/b:1}"));
        assertNotNull(CitMatcher.nbtValueRefusal("raw:{caf\u00e9:1}"),
                "a Unicode letter key still refuses");
        assertNotNull(CitMatcher.nbtValueRefusal("raw:{:1}"),
                "an empty key still refuses");
    }

    @Test
    void plainRangeIntegerShapeIsExact() {
        assertTrue(matches(5, "range:5"));
        assertTrue(matches(-5, "range:-5"));
        assertTrue(matches(7, "range:007"), "leading zeros still read as the value");
        assertTrue(matches(0, "range:0"));
        assertFalse(matches(6, "range:5"));
        List<long[]> single = CitMatcher.parseRange("-12");
        assertEquals(1, single.size());
        assertEquals(-12L, single.get(0)[0]);
        assertEquals(-12L, single.get(0)[1]);
        assertNull(CitMatcher.parseRange("+5"), "a leading + still refuses");
        assertNull(CitMatcher.parseRange("-"), "a lone - is not a plain integer");
        assertNull(CitMatcher.parseRange("-0"), "signed zero still refuses");
        assertNull(CitMatcher.parseRange("-00"), "signed zero still refuses");
        assertNull(CitMatcher.parseRange("\u0665"),
                "an Arabic-Indic digit is outside ASCII \\d and still refuses");
        assertNull(CitMatcher.parseRange("5\u0665"));
        assertNull(CitMatcher.parseRange("99999999999999999999"),
                "overflow still refuses whole");
        assertNotNull(CitMatcher.parseRange("5-9"), "the range form is untouched");
        assertNotNull(CitMatcher.parseRange("(-9)-(-5)"),
                "the parenthesised form is untouched");
    }
}
