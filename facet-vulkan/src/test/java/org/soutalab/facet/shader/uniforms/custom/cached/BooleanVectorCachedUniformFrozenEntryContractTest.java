package org.soutalab.facet.shader.uniforms.custom.cached;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.PackExecutionPlan;
import org.soutalab.facet.shader.model.UniformUpdateFrequency;
import org.soutalab.facet.shader.parsing.VectorType;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A boolean-vector cached uniform is a bvec2, bvec3 or bvec4: its
 * declared type, its core layout type and the number of ints it writes
 * into the std140 block must agree. A size outside 2..4 used to freeze
 * anyway, with getType()/coreUniformType() resolving it as the 4-wide
 * form while writeStd140 wrote {@code size} ints.
 */
class BooleanVectorCachedUniformFrozenEntryContractTest {

    @Test
    void refusesASizeOutsideTwoToFourByName() {
        for (int size : new int[]{-1, 0, 1, 5}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> new BooleanVectorCachedUniform("b", UniformUpdateFrequency.CUSTOM,
                            size, () -> new boolean[size]),
                    "size " + size);
            assertTrue(e.getMessage().contains("size"), e.getMessage());
        }
    }

    @Test
    void refusesANullSupplierByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new BooleanVectorCachedUniform("b", UniformUpdateFrequency.CUSTOM, 3, null));
        assertTrue(e.getMessage().contains("supplier"), e.getMessage());
    }

    @Test
    void validSizesKeepTypeCoreTypeAndStd140FootprintInAgreement() {
        assertEntry(2, VectorType.B_VEC2,
                PackExecutionPlan.PackUniformLayout.UniformType.IVEC2);
        assertEntry(3, VectorType.B_VEC3,
                PackExecutionPlan.PackUniformLayout.UniformType.IVEC3);
        assertEntry(4, VectorType.B_VEC4,
                PackExecutionPlan.PackUniformLayout.UniformType.IVEC4);
    }

    private static void assertEntry(int size, Object expectedType,
                                    PackExecutionPlan.PackUniformLayout.UniformType expectedCore) {
        boolean[] value = new boolean[size];
        value[0] = true;
        value[size - 1] = true;
        BooleanVectorCachedUniform cached = new BooleanVectorCachedUniform(
                "b", UniformUpdateFrequency.CUSTOM, size, () -> value);
        assertEquals(expectedType, cached.getType());
        assertEquals(expectedCore, cached.coreUniformType());
        cached.update();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment segment = arena.allocate(64);
            cached.writeStd140(segment, 16);
            for (int i = 0; i < size; i++) {
                assertEquals(value[i] ? 1 : 0,
                        segment.get(ValueLayout.JAVA_INT_UNALIGNED, 16 + i * 4),
                        "size " + size + " component " + i);
            }
        }
    }
}
