package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * CIT values trim ASCII whitespace only: a control pad that survives
 * the properties layer as a unicode escape ({@code type=<FS>armor})
 * is not padding, so the value does not land as canonical and the
 * rule refuses whole, like an em-space pad already does.
 */
class CitRuleControlPaddedValuesContractTest {

    private static final String ARMOR =
            "type=armor\nitems=minecraft:iron_helmet\ntexture=iron\n";

    private static McPatcherProperties props(String text) {
        return McPatcherProperties.parse(text);
    }

    @Test
    void controlPaddedConditionValuesRefuseWhole() {
        String[] forms = {
            "type=\\u001carmor\nitems=minecraft:iron_helmet\ntexture=iron\n",
            "type=armor\nitems=\\u001cminecraft:iron_helmet\ntexture=iron\n",
            ARMOR + "weight=\\u00015\n",
            ARMOR + "damage=\\u001c0-50%\n",
            ARMOR + "stackSize=\\u001d1-3\n",
            ARMOR + "damageMask=\\u001c5\n",
            ARMOR + "damagePercentage=\\u001ctrue\n",
            ARMOR + "hand=\\u001cany\n",
            ARMOR + "enchantments=\\u001cflame\n",
            ARMOR + "nbt.c=\\u001c!plain\n",
        };
        for (String form : forms) {
            assertNotNull(CitRule.refusal(props(form)), form);
        }
        assertEquals(CitRule.Type.UNKNOWN,
                CitRule.parse(props(forms[0]), "test").type());
        assertEquals(List.of("\u001cminecraft:iron_helmet"),
                CitRule.parse(props(forms[1]), "test").items());
        assertEquals(0, CitRule.parse(props(forms[2]), "test").weight());
    }

    @Test
    void controlPaddedTextureValuesRefuseWhole() {
        assertNotNull(CitRule.refusal(props(
                "type=armor\nitems=minecraft:iron_helmet\n"
                        + "texture=\\u001ciron\n")));
        assertNotNull(CitRule.refusal(props(
                "type=armor\nitems=minecraft:iron_helmet\n"
                        + "texture.iron_layer_1=\\u001ciron\n")));
        assertNotNull(CitRule.refusal(props(
                "type=armor\nitems=minecraft:iron_helmet\n"
                        + "texture=\\u001c\n")));
    }

    @Test
    void canonicalAsciiPaddingAndCaseFoldUnchanged() {
        String text = "type=\t\u000BARMOR\f\n"
                + "items= minecraft:iron_helmet \n"
                + "texture=iron\nweight=\t5\ndamage= 0-50% \n"
                + "hand= ANY\nenchantments=flame\nnbt.c=!plain\n";
        assertNull(CitRule.refusal(props(text)));
        CitRule rule = CitRule.parse(props(text), "test");
        assertEquals(CitRule.Type.ARMOR, rule.type());
        assertEquals(List.of("minecraft:iron_helmet"), rule.items());
        assertEquals(5, rule.weight());
        assertEquals(true, rule.damagePercent());
        assertNull(CitRule.refusal(props(
                "type=armor\nitems=minecraft:iron_helmet\n"
                        + "texture.iron_layer_1= iron \n")));
        assertNotNull(CitRule.refusal(props(
                "type=\u2003armor\nitems=minecraft:iron_helmet\n"
                        + "texture=iron\n")));
    }
}
