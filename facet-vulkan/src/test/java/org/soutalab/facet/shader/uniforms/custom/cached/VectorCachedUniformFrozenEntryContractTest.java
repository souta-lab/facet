package org.soutalab.facet.shader.uniforms.custom.cached;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.PackExecutionPlan;
import org.soutalab.facet.shader.model.UniformUpdateFrequency;
import org.soutalab.facet.shader.stareval.function.Type;

import java.lang.foreign.MemorySegment;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A vector/matrix cached uniform reads its value only through the
 * supplier frozen at construction: {@code doUpdate} calls
 * {@code supplier.get()} on every update. A null supplier therefore
 * registered cleanly under its name and only failed later, unnamed,
 * on the first update. The base constructor now refuses it by name,
 * for every vector and matrix subclass. A supplier that returns null
 * stays tolerated, as before.
 */
class VectorCachedUniformFrozenEntryContractTest {

    private static VectorCachedUniform<String> entry(Supplier<String> supplier) {
        return new VectorCachedUniform<>("wind", UniformUpdateFrequency.PER_FRAME, supplier) {
            @Override
            protected void setFrom(String other, String target) {
            }

            @Override
            protected String create() {
                return "";
            }

            @Override
            public void writeStd140(MemorySegment segment, int offsetBytes) {
            }

            @Override
            public PackExecutionPlan.PackUniformLayout.UniformType coreUniformType() {
                return PackExecutionPlan.PackUniformLayout.UniformType.VEC2;
            }

            @Override
            public Type getType() {
                return Type.Float;
            }
        };
    }

    @Test
    void refusesANullSupplierByName() {
        NullPointerException e = assertThrows(NullPointerException.class, () -> entry(null));
        assertTrue(e.getMessage().contains("supplier"), e.getMessage());
        assertTrue(e.getMessage().contains("wind"), e.getMessage());
    }

    @Test
    void validSupplierStillUpdatesAndNullValueStaysTolerated() {
        VectorCachedUniform<String> cached = entry(() -> "north");
        assertEquals("wind", cached.getName());
        cached.update();
        entry(() -> null).update();
    }
}
