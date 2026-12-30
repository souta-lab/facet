package org.soutalab.facet.core.cem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@link CemProgram#shadowSizeConsumable()} matrix (issue #2774): the era range
 * is 0.0-1.0 inclusive; the parser records any finite value, and only the
 * predicate decides whether the shadow consumer seat may apply it.
 */
class CemShadowSizeConsumableContractTest {

    private static CemProgram programWith(String shadowSizeJson) {
        String jem = shadowSizeJson == null
                ? "{ \"models\": [] }"
                : "{ \"shadowSize\": " + shadowSizeJson + ", \"models\": [] }";
        return CemModelParser.parse("wolf", jem);
    }

    @Test
    void inRangeValuesAreConsumable() {
        assertTrue(programWith(null).shadowSizeConsumable(), "absent defaults to 1");
        assertEquals(1.0f, programWith(null).shadowSize());
        assertTrue(programWith("0").shadowSizeConsumable());
        assertTrue(programWith("0.5").shadowSizeConsumable());
        assertTrue(programWith("1").shadowSizeConsumable());
    }

    @Test
    void outOfRangeValuesAreNotConsumable() {
        assertFalse(programWith("2.5").shadowSizeConsumable());
        assertFalse(programWith("-0.5").shadowSizeConsumable());
    }
}
