package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Repeat dimensions are pattern extents. The pack scanner clamps its
 * width/height to at least 1 and {@code ModCtmTexture} passes 0 for the
 * joined/pillar forms whose method never reads them, so zero stays legal.
 * A negative extent froze unchecked, and the tile selector's
 * {@code floorMod(pu, w) + w * floorMod(pv, h)} would silently compute a
 * wrong or negative slot instead of refusing the entry by name.
 */
class ScannedCtmRuleRepeatDimensionContractTest {

    private static CtmRule grammar() {
        return new CtmRule(CtmRule.Method.REPEAT, List.of(0, 1, 2, 3), CtmRule.Connect.NONE,
                List.of(), List.of(), List.of(), List.of(), List.of(),
                Integer.MIN_VALUE, Integer.MAX_VALUE, new int[] {1, 1, 1, 1},
                "ctm/rule.properties", true, 1, false, 0, List.of(), 0);
    }

    private static ScannedCtmRule rule(int repeatWidth, int repeatHeight) {
        return new ScannedCtmRule(grammar(), List.of(), repeatWidth, repeatHeight, List.of(),
                "assets/minecraft/mcpatcher/ctm/rule.properties",
                List.of(), false, false);
    }

    @Test
    void negativeRepeatWidthIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> rule(-2, 2));
        assertTrue(e.getMessage().contains("repeatWidth"), e.getMessage());
        assertTrue(e.getMessage().contains("-2"), e.getMessage());
    }

    @Test
    void negativeRepeatHeightIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> rule(2, -1));
        assertTrue(e.getMessage().contains("repeatHeight"), e.getMessage());
        assertTrue(e.getMessage().contains("-1"), e.getMessage());
    }

    @Test
    void zeroAndPositiveDimensionsStayExact() {
        ScannedCtmRule joined = rule(0, 0);
        assertEquals(0, joined.repeatWidth());
        assertEquals(0, joined.repeatHeight());
        ScannedCtmRule repeat = rule(2, 2);
        assertEquals(2, repeat.repeatWidth());
        assertEquals(2, repeat.repeatHeight());
    }
}
