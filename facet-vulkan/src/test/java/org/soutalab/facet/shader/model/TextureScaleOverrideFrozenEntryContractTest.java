package org.soutalab.facet.shader.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Modifier;

import org.junit.jupiter.api.Test;

/**
 * A validated buffer size must stay the size that was parsed: the
 * size fields were public and mutable, so any holder could rewrite
 * an absolute size to zero/negative (returned verbatim by
 * getX/getY, failing only at allocation) or a relative scale to
 * NaN/negative (silently clamped to a 1px buffer), desyncing the
 * entry from its directive. A null value likewise died unnamed in
 * the dot scan instead of being refused by name.
 */
class TextureScaleOverrideFrozenEntryContractTest {

    @Test
    void sizeFieldsAreFrozen() throws Exception {
        for (String field : new String[] {"relativeX", "relativeY", "sizeX", "sizeY"}) {
            assertTrue(Modifier.isFinal(
                    TextureScaleOverride.class.getField(field).getModifiers()), field);
        }
    }

    @Test
    void nullValuesRefusedByName() {
        NullPointerException x = assertThrows(NullPointerException.class,
                () -> new TextureScaleOverride(null, "512"));
        assertEquals("xValue", x.getMessage());
        NullPointerException y = assertThrows(NullPointerException.class,
                () -> new TextureScaleOverride("512", null));
        assertEquals("yValue", y.getMessage());
    }

    @Test
    void validEntriesAreExact() {
        TextureScaleOverride relative = new TextureScaleOverride("0.5", "2.0");
        assertTrue(relative.isXRelative && relative.isYRelative);
        assertEquals(0.5f, relative.relativeX);
        assertEquals(2.0f, relative.relativeY);
        assertEquals(0, relative.sizeX);
        assertEquals(0, relative.sizeY);
        assertEquals(256, relative.getX(512));
        assertEquals(1024, relative.getY(512));

        TextureScaleOverride absolute = new TextureScaleOverride("512", "256");
        assertTrue(!absolute.isXRelative && !absolute.isYRelative);
        assertEquals(512, absolute.sizeX);
        assertEquals(256, absolute.sizeY);
        assertEquals(0.0f, absolute.relativeX);
        assertEquals(0.0f, absolute.relativeY);
        assertEquals(512, absolute.getX(1024));
        assertEquals(256, absolute.getY(1024));
    }
}
