package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * A present-but-empty {@code enchantmentIDs=}, {@code enchantmentLevels=} or
 * {@code damageMask=} used to install as no restriction at all: the token
 * loops saw nothing to refuse and a blank mask parsed to null, so the rule
 * widened to unenchanted items / any level / unmasked damage. The alias
 * {@code enchantments=} already refused empty; these three now refuse whole
 * too, while absent keys and real values (including a duplicate whose last
 * value wins) still install.
 */
class CitEmptyConditionRefusalContractTest {

    private static final String ARMOR = "type=armor\nitems=minecraft:diamond_chestplate\ntexture=diamond\n";

    private static String refusal(String extra) {
        return CitRule.refusal(McPatcherProperties.parse(ARMOR + extra + "\n"));
    }

    @Test
    void presentButEmptyConditionsAreRefused() {
        for (String bad : new String[] {
                "enchantmentIDs=", "enchantmentIDs=   ", "enchantmentIDs",
                "enchantmentLevels=", "enchantmentLevels=   ", "enchantmentLevels",
                "damageMask=", "damageMask=   ", "damageMask",
                // Last duplicate wins, so a trailing empty value is the rule.
                "enchantmentIDs=16\nenchantmentIDs=",
                "enchantmentLevels=2\nenchantmentLevels=",
                "damageMask=0xff\ndamageMask="}) {
            String reason = refusal(bad);
            assertNotNull(reason, bad);
            assertTrue(reason.contains("enchantmentIDs=")
                    || reason.contains("enchantmentLevels=")
                    || reason.contains("damageMask="), reason);
        }
    }

    @Test
    void absentAndRealValuesStillInstall() {
        assertNull(refusal(""));
        assertNull(refusal("enchantmentIDs=16"));
        assertNull(refusal("enchantmentIDs=flame"));
        assertNull(refusal("enchantmentLevels=2"));
        assertNull(refusal("enchantmentIDs=16\nenchantmentLevels=2"));
        assertNull(refusal("damageMask=0"));
        assertNull(refusal("damageMask=0xff"));
        // Last duplicate wins the other way too: a trailing real value is the rule.
        assertNull(refusal("enchantmentIDs=\nenchantmentIDs=16"));
        assertNull(refusal("enchantmentLevels=\nenchantmentLevels=2"));
        assertNull(refusal("damageMask=\ndamageMask=0xff"));
        // Neighbours that already refused empty keep refusing.
        assertNotNull(refusal("enchantments="));
        assertNotNull(refusal("damage="));
        assertNotNull(refusal("stackSize="));
    }

    @Test
    void theScannerSkipsTheEmptyRulesAndKeepsTheGoodOne() throws IOException {
        var pack = new HashMap<String, byte[]>();
        pack.put("assets/minecraft/mcpatcher/cit/empty-ids.properties",
                (ARMOR + "enchantmentIDs=\n").getBytes(StandardCharsets.UTF_8));
        pack.put("assets/minecraft/mcpatcher/cit/empty-levels.properties",
                (ARMOR + "enchantmentLevels=\n").getBytes(StandardCharsets.UTF_8));
        pack.put("assets/minecraft/mcpatcher/cit/empty-mask.properties",
                (ARMOR + "damageMask=\n").getBytes(StandardCharsets.UTF_8));
        pack.put("assets/minecraft/mcpatcher/cit/ok.properties",
                (ARMOR + "enchantmentIDs=16\nenchantmentLevels=2\ndamageMask=0xff\n")
                        .getBytes(StandardCharsets.UTF_8));
        var result = McPatcherPackScanner.scan(PackResourceSource.ofMap(pack));
        assertEquals(3, result.skipped().size());
        assertEquals(3, result.refusals().size());
        assertEquals(1, result.index().citRules().size());
        CitRule rule = result.index().citRules().get(0);
        assertEquals(List.of(16), rule.enchantmentIds());
        assertEquals(List.of(2), rule.enchantmentLevels());
        assertEquals(0xff, rule.damageMask());
    }
}
