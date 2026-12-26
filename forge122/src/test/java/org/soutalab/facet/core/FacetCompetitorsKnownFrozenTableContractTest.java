package org.soutalab.facet.core;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The known-competitor table is frozen, outer and inner.
 *
 * <p>The startup refusal is only as good as this table: each entry is a
 * marker class resource, the mod's name and what it replaces. As a bare
 * {@code String[][]} any holder of the table — or of one entry — could
 * rewrite a marker, name or reason in place and silently un-refuse a
 * competitor, and the failure would return as an opaque crash in the
 * renderer instead of a named refusal. The table is now
 * {@code List.of(List.of(...))}: same sixteen entries in the same order,
 * with add, set and remove refused on the table and on every entry.
 */
class FacetCompetitorsKnownFrozenTableContractTest {

    @SuppressWarnings("unchecked")
    private static List<List<String>> knownTable() throws Exception {
        Field field = FacetCompetitors.class.getDeclaredField("KNOWN");
        field.setAccessible(true);
        return (List<List<String>>) field.get(null);
    }

    @Test
    void sixteenCompleteEntriesWithDistinctMarkers() throws Exception {
        List<List<String>> known = knownTable();
        assertEquals(16, known.size(), "the table carries sixteen competitor entries");
        Set<String> markers = new HashSet<>();
        for (List<String> entry : known) {
            assertEquals(3, entry.size(), "each entry is marker, name and reason");
            for (String part : entry) {
                assertFalse(part.isBlank(), "no entry part is blank");
            }
            assertTrue(markers.add(entry.get(0)), "markers are distinct: " + entry.get(0));
        }
    }

    @Test
    void theTableAndItsEntriesRefuseMutation() throws Exception {
        List<List<String>> known = knownTable();
        List<String> first = known.get(0);
        assertThrows(UnsupportedOperationException.class,
                () -> known.add(List.of("x.class", "X", "y")));
        assertThrows(UnsupportedOperationException.class,
                () -> known.set(0, List.of("x.class", "X", "y")));
        assertThrows(UnsupportedOperationException.class, () -> known.remove(0));
        assertThrows(UnsupportedOperationException.class, () -> first.set(0, "x.class"));
        assertThrows(UnsupportedOperationException.class, () -> first.add("extra"));
        assertThrows(UnsupportedOperationException.class, () -> first.remove(0));
        assertEquals(16, known.size(), "the table is intact after refused mutations");
        assertEquals(first, known.get(0), "the first entry is intact after refused mutations");
    }
}
