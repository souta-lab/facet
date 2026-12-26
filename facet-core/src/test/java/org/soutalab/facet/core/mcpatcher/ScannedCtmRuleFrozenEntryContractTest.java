package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A scanned rule froze its tables as snapshots, but a null grammar
 * {@code rule} or {@code propertiesPath} froze too and only died
 * unnamed at the first match check ({@code effectiveMatchBlocks} /
 * {@code matchesTile} dereference both). Both are now refused by name
 * at construction; a null table stays null, as the frozen-tables
 * contract pins.
 */
class ScannedCtmRuleFrozenEntryContractTest {

    private static CtmRule grammar() {
        return new CtmRule(CtmRule.Method.FIXED, List.of(0), CtmRule.Connect.NONE,
                List.of(), List.of(), List.of(), List.of(), List.of(),
                Integer.MIN_VALUE, Integer.MAX_VALUE, new int[] {1},
                "ctm/rule.properties", true, 1, false, 0, List.of(), 0);
    }

    @Test
    void nullRuleIsRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new ScannedCtmRule(null, List.of(), 1, 1, List.of(),
                        "assets/minecraft/mcpatcher/ctm/rule.properties",
                        List.of(), false, false));
        assertTrue(e.getMessage().contains("rule"), e.getMessage());
    }

    @Test
    void nullPropertiesPathIsRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new ScannedCtmRule(grammar(), List.of(), 1, 1, List.of(),
                        null, List.of(), false, false));
        assertTrue(e.getMessage().contains("propertiesPath"), e.getMessage());
    }

    @Test
    void validEntryAndNullTablesStayExact() {
        ScannedCtmRule rule = new ScannedCtmRule(grammar(), null, 1, 1,
                List.of("minecraft:glass"),
                "assets/minecraft/mcpatcher/ctm/block_glass.properties",
                null, false, false);

        assertNull(rule.tiles());
        assertNull(rule.metadata());
        assertEquals(List.of("minecraft:glass"), rule.effectiveMatchBlocks());
        assertEquals("assets/minecraft/mcpatcher/ctm/block_glass.properties",
                rule.propertiesPath());
    }
}
