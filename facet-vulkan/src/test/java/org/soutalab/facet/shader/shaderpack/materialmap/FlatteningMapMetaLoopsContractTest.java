package org.soutalab.facet.shader.shaderpack.materialmap;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@code FlatteningMap.entryMetas} built every state row's metadata
 * set with an {@code IntStream} boxed-collect, and
 * {@code metasMatching} built its candidate arrays with a stream
 * range/filter -- the last stream pipelines in the file, allocated
 * per row at class load for a handful of metadata values. Plain
 * loops now do both: duplicates still collapse into an unmodifiable
 * set, and the matching values are still every value below the
 * bound whose bits under the mask equal the target, ascending.
 * The rows below pin both shapes through the frozen tables.
 */
class FlatteningMapMetaLoopsContractTest {

    private static Set<Integer> stateMetas(String key) {
        List<BlockEntry> row = FlatteningMap.BY_STATE.get(key);
        assertEquals(1, row.size(), key);
        return row.get(0).getMetas();
    }

    @Test
    void literalMetaRowsUnchanged() {
        assertEquals(Set.of(0, 2, 3, 4, 5), stateMetas("hopper|enabled=true"));
        assertEquals(Set.of(8, 10, 11, 12, 13), stateMetas("hopper|enabled=false"));
        assertEquals(Set.of(1, 6, 0, 9, 14, 8), stateMetas("lever|facing=east"));
        assertEquals(Set.of(0), stateMetas("jukebox|has_record=false"));
        assertEquals(Set.of(1), stateMetas("jukebox|has_record=true"));
    }

    @Test
    void maskedMetaRowsUnchanged() {
        // cocoa facing: low two bits select facing, bound 12.
        assertEquals(Set.of(0, 4, 8), stateMetas("cocoa|facing=south"));
        assertEquals(Set.of(1, 5, 9), stateMetas("cocoa|facing=west"));
        assertEquals(Set.of(3, 7, 11), stateMetas("cocoa|facing=east"));
        // cocoa age: high two bits, default bound 16.
        assertEquals(Set.of(0, 1, 2, 3), stateMetas("cocoa|age=0"));
        assertEquals(Set.of(8, 9, 10, 11), stateMetas("cocoa|age=2"));
        // hopper facing: low three bits.
        assertEquals(Set.of(0, 8), stateMetas("hopper|facing=down"));
        assertEquals(Set.of(5, 13), stateMetas("hopper|facing=east"));
        // brewing stand bottles: one bit each, bound 8.
        assertEquals(Set.of(1, 3, 5, 7), stateMetas("brewing_stand|has_bottle_0=true"));
        assertEquals(Set.of(0, 1, 2, 3), stateMetas("brewing_stand|has_bottle_2=false"));
        // vine sides: one bit each, default bound 16.
        assertEquals(Set.of(1, 3, 5, 7, 9, 11, 13, 15), stateMetas("vine|south=true"));
        assertEquals(Set.of(0, 1, 2, 3, 4, 5, 6, 7), stateMetas("vine|east=false"));
    }

    @Test
    void metaSetsStayUnmodifiable() {
        assertThrows(UnsupportedOperationException.class,
                () -> stateMetas("cocoa|facing=south").add(15));
        assertThrows(UnsupportedOperationException.class,
                () -> stateMetas("hopper|enabled=true").remove(0));
    }

    @Test
    void tableSizesUnchanged() {
        assertEquals(399, FlatteningMap.BY_MODERN_NAME.size());
        assertEquals(1139, FlatteningMap.BY_STATE.size());
    }
}
