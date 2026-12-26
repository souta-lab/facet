package org.soutalab.facet.vulkan.pack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@code SpirvReflection.DescriptorVariable} is a public record with no
 * compact constructor. Its only producer, {@code SpirvReflection.reflect},
 * always builds it with a non-null name (empty when the module carries no
 * OpName), a set clamped to at least 0, a binding of at least 0 and a
 * non-null kind, but a directly built entry froze anything unchecked: a
 * null name or kind, or a negative set or binding no descriptor layout can
 * bind. The entry now refuses those shapes by name where it freezes; an
 * empty name and an unresolved pointee type id stay legal, matching the
 * producer.
 */
class SpirvReflectionDescriptorVariableFrozenEntryContractTest {

    @Test
    void reflectedShapesStillFreeze() {
        SpirvReflection.DescriptorVariable named = new SpirvReflection.DescriptorVariable(
                "ubo", 0, 3, SpirvReflection.DescriptorKind.UNIFORM_BUFFER, 40);
        assertEquals("ubo", named.name());
        assertEquals(0, named.set());
        assertEquals(3, named.binding());
        assertEquals(SpirvReflection.DescriptorKind.UNIFORM_BUFFER, named.kind());
        assertEquals(40, named.pointeeTypeId());
        SpirvReflection.DescriptorVariable unnamed = new SpirvReflection.DescriptorVariable(
                "", 1, 0, SpirvReflection.DescriptorKind.COMBINED_IMAGE_SAMPLER, -1);
        assertEquals("", unnamed.name());
        assertEquals(-1, unnamed.pointeeTypeId());
    }

    @Test
    void nullNameIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new SpirvReflection.DescriptorVariable(
                        null, 0, 0, SpirvReflection.DescriptorKind.SAMPLER, 7));
        assertTrue(e.getMessage().contains("name"), e.getMessage());
    }

    @Test
    void negativeSetIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new SpirvReflection.DescriptorVariable(
                        "ubo", -1, 0, SpirvReflection.DescriptorKind.UNIFORM_BUFFER, 7));
        assertTrue(e.getMessage().contains("set"), e.getMessage());
    }

    @Test
    void negativeBindingIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new SpirvReflection.DescriptorVariable(
                        "ubo", 0, -1, SpirvReflection.DescriptorKind.UNIFORM_BUFFER, 7));
        assertTrue(e.getMessage().contains("binding"), e.getMessage());
    }

    @Test
    void nullKindIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new SpirvReflection.DescriptorVariable("ubo", 0, 0, null, 7));
        assertTrue(e.getMessage().contains("kind"), e.getMessage());
    }
}
