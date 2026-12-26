package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@code MobRuleList.normalizedBiomeKey} runs in {@code matchesBiome}
 * on every mob check and on every {@code biomes=} token at pack load.
 * It used to normalize the whole id and then cut the namespace off,
 * so a namespaced id whose tail needed work paid a StringBuilder
 * copy of namespace and tail together plus a substring copy of the
 * tail, and a namespace needing work forced the builder even when
 * the tail was already canonical. Normalization never creates or
 * removes a colon, so cutting at the first colon first and
 * normalizing only the tail lands the same key; the oracle below is
 * the old composition, spelled out.
 */
class MobRuleListBiomeTailContractTest {

    /** The old ruling: normalize the whole id, then strip the namespace. */
    private static String oldKey(String biomeId) {
        String normalized = MobRuleList.normalizeBiome(biomeId);
        int colon = normalized.indexOf(':');
        return colon >= 0 ? normalized.substring(colon + 1) : normalized;
    }

    @Test
    void tailOnlyKeyMatchesTheOldComposition() {
        String[] ids = {
                null, "", "plains", "PLAINS", "dark_forest", "Dark Forest",
                "minecraft:plains", "minecraft:extreme_hills",
                "Mine_Craft:plains", "minecraft:Extreme-Hills",
                "a:b:c", ":plains", "minecraft:", ":", "::",
                " _- : _- ", "minecraft:dar\u212Aforest",
                "\u00A0:plains", "minecraft:\u00A0plains",
                "extreme hills", "minecraft:extreme hills",
        };
        for (String id : ids) {
            assertEquals(oldKey(id), MobRuleList.normalizedBiomeKey(id),
                    () -> "id=" + id);
        }
    }

    @Test
    void canonicalNameWithoutNamespaceIsReturnedUnchanged() {
        String plains = "plains";
        assertSame(plains, MobRuleList.normalizedBiomeKey(plains));
    }

    @Test
    void biomeMatchingIsUnchanged() {
        MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=1 2\nbiomes.1=extreme_hills\n"));
        MobRuleList.Entry entry = rules.entries().get(0);
        assertTrue(entry.matchesBiome("minecraft:extreme_hills"));
        assertTrue(entry.matchesBiome("ExtremeHills"));
        assertFalse(entry.matchesBiome("minecraft:desert"));
        assertFalse(entry.matchesBiome(null));
    }
}
