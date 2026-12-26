package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * A null program name or directive override must be refused by name at
 * construction: the name keys the per-program directive lookups in
 * ProgramDirectives, so a frozen null name died unnamed inside those
 * lookups (or froze into the entry when no properties were present),
 * and a null override froze a null directives table every consumer
 * dereferences. Null stage sources, parent and properties stay legal:
 * a missing stage is the {@code isValid()} spelling and the
 * parent/properties pair is how tests build a bare program.
 */
class ProgramSourceFrozenEntryContractTest {

    @Test
    void nullNameRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new ProgramSource(null, null, null, null, null, null, null, null, null));
        assertEquals("name", e.getMessage());
    }

    @Test
    void nullDirectiveOverrideRefusedByName() {
        ProgramSource source = new ProgramSource("composite", "v", null, null, null, "f",
                null, null, null);
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> source.withDirectiveOverride(null));
        assertEquals("directives", e.getMessage());
    }

    @Test
    void nullSourcesParentAndPropertiesStayLegal() {
        ProgramSource source = new ProgramSource("composite", null, null, null, null, null,
                null, null, null);
        assertEquals("composite", source.getName());
        assertFalse(source.isValid());
        assertTrue(source.requireValid().isEmpty());
        assertTrue(source.getVertexSource().isEmpty());
        assertTrue(source.getFragmentSource().isEmpty());
        assertNotNull(source.getDirectives());
    }

    @Test
    void validEntryAndOverrideAreExact() {
        ProgramSource source = new ProgramSource("composite", "v", "g", null, null, "f",
                null, null, null);
        assertTrue(source.isValid());
        assertSame(source, source.requireValid().orElseThrow());
        assertEquals("v", source.getVertexSource().orElseThrow());
        assertEquals("g", source.getGeometrySource().orElseThrow());
        assertEquals("f", source.getFragmentSource().orElseThrow());

        ProgramSource overridden = source.withDirectiveOverride(source.getDirectives());
        assertEquals("composite", overridden.getName());
        assertEquals("v", overridden.getVertexSource().orElseThrow());
        assertEquals("f", overridden.getFragmentSource().orElseThrow());
        assertSame(source.getDirectives(), overridden.getDirectives());
    }
}
