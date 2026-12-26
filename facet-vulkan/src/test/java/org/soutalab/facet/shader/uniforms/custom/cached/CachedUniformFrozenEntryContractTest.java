package org.soutalab.facet.shader.uniforms.custom.cached;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.model.UniformUpdateFrequency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A cached uniform's name is its registration key: both holders store
 * entries under {@code getName()}, so a null or blank name silently
 * registers (and collides with the next nameless entry) instead of
 * being refused. A null update frequency likewise froze into the
 * entry. The base constructor now refuses both by name, for every
 * subclass.
 */
class CachedUniformFrozenEntryContractTest {

    @Test
    void refusesANullOrBlankNameByName() {
        for (String name : new String[]{null, "", "  "}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> new IntCachedUniform(name, UniformUpdateFrequency.CUSTOM, () -> 1),
                    "name " + name);
            assertTrue(e.getMessage().contains("name"), e.getMessage());
        }
    }

    @Test
    void refusesANullUpdateFrequencyByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new IntCachedUniform("answer", null, () -> 1));
        assertTrue(e.getMessage().contains("updateFrequency"), e.getMessage());
        assertTrue(e.getMessage().contains("answer"), e.getMessage());
    }

    @Test
    void validEntryKeepsItsNameAndFrequency() {
        IntCachedUniform cached = new IntCachedUniform(
                "answer", UniformUpdateFrequency.PER_FRAME, () -> 42);
        assertEquals("answer", cached.getName());
        assertEquals(UniformUpdateFrequency.PER_FRAME, cached.getUpdateFrequency());
        cached.update();
    }
}
