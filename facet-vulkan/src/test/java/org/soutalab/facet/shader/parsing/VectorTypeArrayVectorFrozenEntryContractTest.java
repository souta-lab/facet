package org.soutalab.facet.shader.parsing;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.stareval.function.Type;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code VectorType.of} already refuses a float size outside 2-4, but
 * the array-backed form froze anything: a null inner type or a size
 * outside 2-4 constructed fine and only failed later, unnamed, in
 * {@code equals}/{@code toString}/{@code createObject}. Every producer
 * (the frozen tables, {@code VectorConstructor}'s Boolean/Int loop,
 * {@code of()} for the non-float primitives) builds sizes 2-4 over a
 * real inner type, so the refused shapes never described a vector.
 */
class VectorTypeArrayVectorFrozenEntryContractTest {

    @Test
    void refusesNullInnerAndOutOfRangeSizeByName() {
        NullPointerException nullInner = assertThrows(
                NullPointerException.class,
                () -> new VectorType.ArrayVector(null, 3));
        assertTrue(nullInner.getMessage().contains("inner"),
                nullInner.getMessage());
        for (int size : new int[]{-1, 0, 1, 5}) {
            IllegalArgumentException badSize = assertThrows(
                    IllegalArgumentException.class,
                    () -> new VectorType.ArrayVector(Type.Int, size));
            assertTrue(badSize.getMessage().contains("2-4"),
                    badSize.getMessage());
            assertThrows(IllegalArgumentException.class,
                    () -> VectorType.of(Type.Boolean, size));
        }
    }

    @Test
    void legalSizesAndInnersStayLegal() {
        for (Type inner : new Type[]{Type.Boolean, Type.Int, Type.Float}) {
            for (int size = 2; size <= 4; size++) {
                assertEquals(new VectorType.ArrayVector(inner, size),
                        new VectorType.ArrayVector(inner, size));
            }
        }
        assertEquals("__ivec3",
                new VectorType.ArrayVector(Type.Int, 3).toString());
        assertEquals(VectorType.B_VEC4, VectorType.of(Type.Boolean, 4));
    }
}
