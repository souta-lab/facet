package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * A plain {@code raw:} NBT condition is SNBT-parsed once per
 * evaluation: the refusal check's canonical parse is handed to the
 * matcher instead of the matcher reparsing the same body for every
 * collected value. Every ruling is the one the double parse gave:
 * typed forms stay exact, compounds canonicalise key order, invalid
 * bodies refuse (negated or not), and the combinable
 * {@code raw:pattern:}/{@code raw:regex:} forms, which parse no
 * SNBT, are unchanged.
 */
class CitMatcherRawSingleParseContractTest {

    @Test
    void plainRawScalarAndCompoundMatchOnTheOneParse() {
        assertTrue(CitMatcher.nbtConditionMatches(Map.of("n", (short) 64), "n", "raw:64s"));
        assertFalse(CitMatcher.nbtConditionMatches(Map.of("n", 64), "n", "raw:64s"),
                "an int tag is not a short");
        assertTrue(CitMatcher.nbtConditionMatches(
                Map.of("tag", Map.of("a", 1, "b", (short) 2)), "tag", "raw:{b:2s,a:1}"),
                "compound key order canonicalises as before");
        assertTrue(CitMatcher.nbtConditionMatches(
                Map.of("tag", List.of(1, 2)), "tag", "raw:[1,2]"));
        assertTrue(CitMatcher.nbtConditionMatches(Map.of("n", 64), "n", "RAW:64"),
                "the prefix keeps its any-case ruling");
        assertTrue(CitMatcher.nbtConditionMatches(Map.of("n", 64), "n", "!raw:64s"));
        assertFalse(CitMatcher.nbtConditionMatches(Map.of("n", (short) 64), "n", "!raw:64s"));
    }

    @Test
    void starSegmentComparesEveryValueAgainstTheOneParse() {
        Map<String, Object> nbt = Map.of("items", List.of(
                Map.of("n", 1), Map.of("n", (short) 64), Map.of("n", 3)));
        assertTrue(CitMatcher.nbtConditionMatches(nbt, "items.*.n", "raw:64s"));
        assertFalse(CitMatcher.nbtConditionMatches(nbt, "items.*.n", "raw:64"),
                "no element is the int 64");
    }

    @Test
    void invalidAndCombinableFormsKeepTheirRulings() {
        assertFalse(CitMatcher.nbtConditionMatches(Map.of("n", 64), "n", "raw:{"));
        assertFalse(CitMatcher.nbtConditionMatches(Map.of("n", 64), "n", "!raw:{"),
                "an invalid body refuses even negated");
        assertEquals("invalid raw ({)", CitMatcher.nbtValueRefusal("raw:{"));
        assertNull(CitMatcher.nbtValueRefusal("raw:64s"));
        assertTrue(CitMatcher.nbtConditionMatches(
                Map.of("n", (short) 64), "n", "raw:pattern:*s"));
        assertTrue(CitMatcher.nbtConditionMatches(
                Map.of("n", 10.0f), "n", "raw:regex:10\\.0f"));
        assertFalse(CitMatcher.nbtConditionMatches(Map.of("n", 64), "n", "raw:range:1-9"));
        assertFalse(CitMatcher.nbtConditionMatches(Map.of("n", 64), "n", "64s"),
                "a plain value is not the raw form");
        assertTrue(CitMatcher.nbtConditionMatches(Map.of("n", 64), "n", "64"));
    }
}
