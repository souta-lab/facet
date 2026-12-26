package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/**
 * DescriptorVariable and InterfaceVariable already refuse a negative
 * set/binding/location where they freeze, but ClipCullUsage froze
 * anything: clipCullUsage() folds each declared size up from 0 with
 * Math.max, so a negative clip/cull size never described a reflected
 * module - it only froze in, then read as "not used" in
 * usesClipDistance()/usesCullDistance() and passed every device-limit
 * comparison in the pipeline factory's gate. The record now refuses
 * that shape by name. A size of 0 (no variable declares the built-in)
 * stays legal, with or without the capability flag.
 */
class SpirvReflectionClipCullFrozenEntryContractTest {

    @Test
    void negativeDeclaredSizesRefusedByName() {
        IllegalArgumentException clip = assertThrows(IllegalArgumentException.class,
                () -> new SpirvReflection.ClipCullUsage(true, false, -1, 0));
        assertTrue(clip.getMessage().contains("clip distances"), clip.getMessage());

        IllegalArgumentException cull = assertThrows(IllegalArgumentException.class,
                () -> new SpirvReflection.ClipCullUsage(false, true, 0, -1));
        assertTrue(cull.getMessage().contains("cull distances"), cull.getMessage());
    }

    @Test
    void reflectedShapesStillFreeze() {
        // No declaration at all, capability without a declared size, and
        // declared sizes all stay legal and read back as built.
        SpirvReflection.ClipCullUsage none =
                new SpirvReflection.ClipCullUsage(false, false, 0, 0);
        assertFalse(none.usesClipDistance());
        assertFalse(none.usesCullDistance());

        SpirvReflection.ClipCullUsage declared =
                new SpirvReflection.ClipCullUsage(true, true, 8, 1);
        assertTrue(declared.usesClipDistance());
        assertTrue(declared.usesCullDistance());
        assertEquals(8, declared.clipDistances());
        assertEquals(1, declared.cullDistances());
    }
}
