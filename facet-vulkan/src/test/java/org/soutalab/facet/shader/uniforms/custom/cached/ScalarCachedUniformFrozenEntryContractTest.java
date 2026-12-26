package org.soutalab.facet.shader.uniforms.custom.cached;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.model.UniformUpdateFrequency;
import org.soutalab.facet.shader.stareval.function.FunctionReturn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A scalar cached uniform reads its value only through the supplier
 * frozen at construction: each {@code doUpdate} calls the supplier on
 * every update. A null supplier therefore registered cleanly under
 * its name and only failed later, unnamed, on the first update. Each
 * scalar constructor now refuses it by name.
 */
class ScalarCachedUniformFrozenEntryContractTest {

    @Test
    void refusesANullBooleanSupplierByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new BooleanCachedUniform("raining", UniformUpdateFrequency.PER_FRAME, null));
        assertTrue(e.getMessage().contains("supplier"), e.getMessage());
        assertTrue(e.getMessage().contains("raining"), e.getMessage());
    }

    @Test
    void refusesANullIntSupplierByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new IntCachedUniform("biomeId", UniformUpdateFrequency.PER_FRAME, null));
        assertTrue(e.getMessage().contains("supplier"), e.getMessage());
        assertTrue(e.getMessage().contains("biomeId"), e.getMessage());
    }

    @Test
    void refusesANullFloatSupplierByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new FloatCachedUniform("wetness", UniformUpdateFrequency.PER_FRAME, null));
        assertTrue(e.getMessage().contains("supplier"), e.getMessage());
        assertTrue(e.getMessage().contains("wetness"), e.getMessage());
    }

    @Test
    void validSuppliersStillUpdate() {
        BooleanCachedUniform bool = new BooleanCachedUniform("raining", UniformUpdateFrequency.PER_FRAME, () -> true);
        IntCachedUniform integer = new IntCachedUniform("biomeId", UniformUpdateFrequency.PER_FRAME, () -> 7);
        FloatCachedUniform floating = new FloatCachedUniform("wetness", UniformUpdateFrequency.PER_FRAME, () -> 0.5f);
        bool.update();
        integer.update();
        floating.update();
        FunctionReturn out = new FunctionReturn();
        bool.writeTo(out);
        assertEquals(true, out.booleanReturn);
        integer.writeTo(out);
        assertEquals(7, out.intReturn);
        floating.writeTo(out);
        assertEquals(0.5f, out.floatReturn);
    }
}
