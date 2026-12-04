package org.soutalab.facet.core.mcpatcher;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the MCPatcher {@code damageMask} grammar (q-facet-v041-0055):
 * the mask is ANDed with the stack damage before the range comparison,
 * and before the percent conversion when {@code damagePercentage} is
 * set. Absent or garbled masks mean no masking.
 */
class McPatcherDamageMaskContractTest {

    private static CitRule rule(String properties) {
        return CitRule.parse(McPatcherProperties.parse(properties), "test.properties");
    }

    private static CitItemView stack(int damage, int maxDamage) {
        return new CitItemView("minecraft:bow", damage, maxDamage, 1, Map.of(), Map.of());
    }

    @Test
    void maskIsParsedAndAppliedBeforeRangeComparison() {
        CitRule masked = rule("type=item\nitems=bow\ndamage=2\ndamageMask=3\n");
        assertEquals(3, masked.damageMask());
        // 6 & 3 == 2 matches; 5 & 3 == 1 does not.
        assertTrue(CitMatcher.matches(masked, stack(6, 10)));
        assertFalse(CitMatcher.matches(masked, stack(5, 10)));
    }

    @Test
    void hexMaskParses() {
        assertEquals(0xFF, rule("type=item\ndamageMask=0xFF\n").damageMask());
    }

    @Test
    void absentOrGarbledMaskMeansNoMasking() {
        assertEquals(0, rule("type=item\ndamage=6\n").damageMask());
        assertEquals(0, rule("type=item\ndamageMask=abc\n").damageMask());
        CitRule plain = rule("type=item\nitems=bow\ndamage=6\n");
        assertTrue(CitMatcher.matches(plain, stack(6, 10)));
        assertFalse(CitMatcher.matches(plain, stack(2, 10)));
    }

    @Test
    void maskAppliesBeforePercentConversion() {
        CitRule percent = rule("type=item\nitems=bow\ndamage=50\ndamagePercentage=true\ndamageMask=6\n");
        // damage 7 & 6 == 6 -> 60% (no match); damage 5 & 6 == 4 -> 40% (no match);
        // damage 13 & 6 == 4 -> 40%; a stack whose masked damage is exactly half matches:
        // damage 15 & 6 == 6 -> 60%, damage 7 -> 60%: use maxDamage 12: 6/12 == 50%.
        assertTrue(CitMatcher.matches(percent, new CitItemView("minecraft:bow", 7, 12, 1, Map.of(), Map.of())));
        assertFalse(CitMatcher.matches(percent, stack(7, 10)));
    }

    @Test
    void resolveHonoursMask() {
        CitRule masked = rule("type=armor\nitems=bow\ndamage=2\ndamageMask=3\ntexture=custom\n");
        assertEquals(masked, CitMatcher.resolve(List.of(masked), CitRule.Type.ARMOR, stack(6, 10)));
    }
}
