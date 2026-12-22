package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * Random-mob values trim ASCII whitespace only: a control pad that
 * survives the properties layer as a unicode escape
 * ({@code baby.1=<FS>true}) is not padding, so the entry refuses
 * whole through the existing never-matching path, like an em-space
 * pad already does. Biome names likewise drop ASCII whitespace
 * only, so a Unicode-space interior no longer canonicalises.
 */
class MobRuleListControlPaddedValuesContractTest {

    private static MobRuleList parse(String text) {
        return MobRuleList.parse(McPatcherProperties.parse(text));
    }

    @Test
    void controlPaddedValuesRefuseWhole() {
        String[] forms = {
            "skins.1=2\nbaby.1=\\u001ctrue\n",
            "skins.1=2\nminHeight.1=\\u001c0\nmaxHeight.1=64\n",
            "skins.1=2\nmaxHeight.1=\\u001d64\n",
            "skins.\\u001c1=2\n",
        };
        for (String form : forms) {
            MobRuleList rules = parse(form);
            assertEquals(1, rules.entries().size(), form);
            assertTrue(rules.entries().get(0).neverMatches(), form);
            assertFalse(rules.diagnostics().isEmpty(), form);
        }
        assertEquals("extreme\u2003hills",
                MobRuleList.normalizeBiome("Extreme\u2003Hills"));
        MobRuleList biome = parse("skins.1=2\nbiomes.1=extreme\\u2003hills\n");
        assertEquals(Set.of("extreme\u2003hills"),
                biome.entries().get(0).biomes());
        assertFalse(biome.entries().get(0).matchesBiome("minecraft:extreme_hills"));
    }

    @Test
    void canonicalAndAsciiPaddedFormsUnchanged() {
        MobRuleList rules = parse(
                "skins.1=2\nweights.1=5\nbiomes.1=Extreme_Hills\n"
                        + "heights.1=0-64\nbaby.1=true\nprofessions.1=farmer\n");
        MobRuleList.Entry entry = rules.entries().get(0);
        assertFalse(entry.neverMatches());
        assertEquals(List.of(2), entry.skins());
        assertEquals(List.of(5), entry.weights());
        assertEquals(Set.of("extremehills"), entry.biomes());
        assertTrue(entry.matchesBiome("minecraft:extreme_hills"));
        assertEquals(Boolean.TRUE, entry.baby());
        assertEquals(Set.of(0), entry.professions());

        MobRuleList padded = parse(
                "skins.1=\t2 \nbaby.1=\tTRUE\nminHeight.1= 0\nmaxHeight.1=\u000B64\f\n");
        assertFalse(padded.entries().get(0).neverMatches());
        assertEquals(Boolean.TRUE, padded.entries().get(0).baby());
        assertEquals("extremehills", MobRuleList.normalizeBiome("Extreme Hills"));
        assertEquals("extremehills", MobRuleList.normalizeBiome("extreme-hills"));
    }

    @Test
    void garbageAndEmSpacePadsStillRefuse() {
        for (String form : new String[] {
                "skins.1=2\nbaby.1=yes\n",
                "skins.1=2\nbaby.1=\u2003true\n",
                "skins.1=2\nminHeight.1=64\nmaxHeight.1=0\n"}) {
            MobRuleList rules = parse(form);
            assertTrue(rules.entries().get(0).neverMatches(), form);
        }
    }
}
