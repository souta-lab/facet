package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * Perf seat 359 under #1822: every {@code texture.<name>} key was cut
 * out of its key with {@code substring} once per scan (parse,
 * layerTextures, layerTextureRefusal and the supported-key sweep)
 * only for the fixed four-seat layer test, and every
 * {@code nbt.<path>} key was cut out twice only to test whether the
 * path was blank or control-padded. The scans now read the key from
 * the prefix end in place; the name is only materialised where it is
 * kept as a map key or named in a refusal. These pins hold the
 * rulings exact against the pre-change copying form as oracle: the
 * four seats in any ASCII case (prefix included), the material
 * alphabet, Kelvin/long-s spellings staying differing names, the
 * duplicate-seat refusal naming the first owner, and blank or
 * control-padded nbt paths refusing whole.
 */
class CitRuleKeySuffixInPlaceScanContractTest {

    private static final String ARMOR =
            "type=armor\nitems=minecraft:diamond_chestplate\ntexture=diamond\n";
    private static final String SOURCE = "assets/minecraft/optifine/cit/armor/diamond.properties";

    /** The pre-change layer-seat answer for a cut-out name. */
    private static String referenceSeat(String name) {
        StringBuilder lowered = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            lowered.append(c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c);
        }
        String n = lowered.toString();
        for (String seat : List.of("layer_1_overlay", "layer_2_overlay", "layer_1", "layer_2")) {
            if (n.endsWith("_" + seat) && n.length() > seat.length() + 1
                    && n.substring(0, n.length() - seat.length() - 1)
                            .matches("[a-z0-9_.-]+")) {
                return seat;
            }
        }
        return null;
    }

    private static String asciiLower(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            out.append(c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c);
        }
        return out.toString();
    }

    @Test
    void namedSheetsInstallAndRefuseAsBefore() {
        String text = ARMOR
                + "TEXTURE.DIAMOND_LAYER_1=custom_top\n"
                + "texture.Leather_Layer_2_OVERLAY=dyed_trim\n";
        assertNull(CitRule.refusal(McPatcherProperties.parse(text)), text);
        CitRule rule = CitRule.parse(McPatcherProperties.parse(text), SOURCE);
        assertEquals("custom_top", rule.layerTextures().get("diamond_layer_1"));
        assertEquals("dyed_trim", rule.layerTextures().get("leather_layer_2_overlay"));

        // A Kelvin/long-s material is a differing name, not the plain sheet.
        for (String bad : new String[] {"texture.dar\u212a_layer_1=a",
                "texture.a\u017fsets_layer_1=a", "texture.layer_1=a",
                "texture._layer_1=a", "texture.diamond_layer_3=a",
                "texture.diamond=a"}) {
            String reason = CitRule.refusal(McPatcherProperties.parse(ARMOR + bad + "\n"));
            assertNotNull(reason, bad);
            assertTrue(reason.contains("is not supported (only texture."), reason);
        }

        // Two materials naming one seat still refuse, naming the first owner.
        String dup = ARMOR + "texture.DIAMOND_layer_1=a\ntexture.iron_layer_1=b\n";
        String reason = CitRule.refusal(McPatcherProperties.parse(dup));
        assertNotNull(reason);
        assertTrue(reason.contains("texture.iron_layer_1= and texture.diamond_layer_1="), reason);
    }

    @Test
    void blankAndControlPaddedNbtPathsRefuseAsBefore() {
        for (String bad : new String[] {"nbt.=x", "nbt.  =x",
                "nbt.\\u0001display.Name=x", "nbt.display.Name\\u0001=x",
                "NBT.\\u001cpath=x"}) {
            String reason = CitRule.refusal(McPatcherProperties.parse(ARMOR + bad + "\n"));
            assertNotNull(reason, bad);
            assertTrue(reason.contains("nbt condition has"), reason);
        }
        assertNull(CitRule.refusal(McPatcherProperties.parse(
                ARMOR + "nbt.display.Name=Foo\n")));
        CitRule rule = CitRule.parse(McPatcherProperties.parse(
                ARMOR + "NBT.Display.Name=Foo\n"), SOURCE);
        assertEquals("Foo", rule.nbt().get("Display.Name"));
    }

    @Test
    void matchesCopyingOracleOverGeneratedNames() {
        String[] materials = {"", "a", "diamond", "DIAMOND", "a.b-c_d9", "dar\u212a",
                "a\u017fsets", "_", "-", ".", "layer_1", "x_layer_2", "x_layer_1_overlay"};
        String[] suffixes = {"", "_layer_1", "_layer_2", "_layer_1_overlay",
                "_layer_2_overlay", "_LAYER_1", "_layer_3", "layer_1", "_overlay",
                "_layer_1_overlay_overlay", "_layer_12"};
        String[] prefixes = {"texture.", "TEXTURE.", "Texture."};
        Random random = new Random(359);
        for (int i = 0; i < 800; i++) {
            String name = materials[random.nextInt(materials.length)]
                    + suffixes[random.nextInt(suffixes.length)];
            String key = prefixes[random.nextInt(prefixes.length)] + name;
            String text = ARMOR + key + "=sheet\n";
            String seat = referenceSeat(name);
            String reason = CitRule.refusal(McPatcherProperties.parse(text));
            if (seat == null) {
                assertNotNull(reason, key);
                assertTrue(reason.contains("is not supported (only texture."), reason);
            } else {
                assertNull(reason, key);
                CitRule rule = CitRule.parse(McPatcherProperties.parse(text), SOURCE);
                assertEquals("sheet", rule.layerTextures().get(asciiLower(name)), key);
            }
        }
    }
}
