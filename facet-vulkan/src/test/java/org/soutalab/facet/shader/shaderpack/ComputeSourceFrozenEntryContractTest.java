package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * A null compute program name must be refused by name at construction:
 * the name keys the {@code indirect.<pass>} lookup in the constructor,
 * so a frozen null name silently missed the pointer the pack declared
 * (the qualified key spelled {@code folder/null} and the bare lookup
 * read a null key) or froze into the entry when no properties were
 * present. Null source, parent and properties stay legal: a missing
 * source is the {@code isValid()} spelling and the parent/properties
 * pair is how tests build a bare compute program.
 */
class ComputeSourceFrozenEntryContractTest {

    @Test
    void nullNameRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new ComputeSource(null, "void main() {}", null));
        assertEquals("name", e.getMessage());
    }

    @Test
    void nullNameWithPropertiesRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new ComputeSource(null, "void main() {}", null, null));
        assertEquals("name", e.getMessage());
    }

    @Test
    void nullSourceParentAndPropertiesStayLegal() {
        ComputeSource source = new ComputeSource("composite", null, null, null);
        assertEquals("composite", source.getName());
        assertNull(source.getParent());
        assertNull(source.getIndirectPointer());
        assertFalse(source.isValid());
        assertTrue(source.requireValid().isEmpty());
        assertTrue(source.getSource().isEmpty());
    }

    @Test
    void validEntryIsExact() {
        ComputeSource source = new ComputeSource("composite1", "void main() {}", null);
        assertEquals("composite1", source.getName());
        assertTrue(source.isValid());
        assertSame(source, source.requireValid().orElseThrow());
        assertEquals("void main() {}", source.getSource().orElseThrow());
        assertNull(source.getIndirectPointer());
    }
}
