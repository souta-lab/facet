package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * The armor texture name's ASCII-trimmed bounds and {@code .png}
 * extension are scanned in place instead of copying the name
 * through a blank scan, a trimmed copy, an extension substring and
 * a strip substring on every layer ask (and the same copies for a
 * named layer sheet). Rulings unchanged: ASCII-whitespace pads
 * land, control/em-space pads stay in the name and miss, an
 * all-ASCII-whitespace texture is absent, and the author's
 * extension spelling is kept on the derived sheet.
 */
class CitArmorTexturesInPlaceScanContractTest {

    private static final String SOURCE =
            "assets/minecraft/optifine/cit/armor/diamond.properties";
    private static final String DIR = "minecraft:optifine/cit/armor/";
    private static final String CANONICAL = DIR + "diamond_layer_1.png";

    private static CitRule rule(String texture, Map<String, String> layers) {
        return new CitRule(CitRule.Type.ARMOR,
                List.of("minecraft:diamond_chestplate"), texture, layers,
                null, 0, 0, false, null, 0, 0,
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                Map.of(), 0, SOURCE);
    }

    @Test
    void pinnedFormsAreUnchanged() {
        for (String texture : new String[] {
                "diamond", " diamond ", "\tdiamond\t", "\u000bdiamond\u000c",
                "diamond.png", " diamond.PNG ", "\tdiamond.PnG\t"}) {
            String ext = texture.contains(".PNG") ? ".PNG"
                    : texture.contains(".PnG") ? ".PnG" : ".png";
            assertEquals(DIR + "diamond_layer_1" + ext,
                    CitArmorTextures.textureFor(rule(texture, null),
                            CitArmorTextures.LAYER_MAIN, false), texture);
            assertEquals(DIR + "diamond_layer_2" + ext,
                    CitArmorTextures.textureFor(rule(texture, null),
                            CitArmorTextures.LAYER_LEGGINGS, false), texture);
        }
        // Layer suffix and overlay derivation still see the stripped base.
        assertEquals(DIR + "diamond_LAYER_2.PNG",
                CitArmorTextures.textureFor(rule(" diamond_LAYER_1.PNG ", null),
                        CitArmorTextures.LAYER_LEGGINGS, false));
        assertEquals(DIR + "leather_layer_1_overlay.png",
                CitArmorTextures.textureFor(rule(" leather_layer_1_overlay.png ", null),
                        CitArmorTextures.LAYER_MAIN, true));
        // Only one extension is stripped.
        assertEquals(DIR + "x.png_layer_1.png",
                CitArmorTextures.textureFor(rule("x.png.png", null),
                        CitArmorTextures.LAYER_MAIN, false));
        assertEquals(DIR + "diamond_layer_1.png",
                CitArmorTextures.textureFor(rule("diamond .png", null),
                        CitArmorTextures.LAYER_MAIN, false));
        // Short names never read an extension out of the pads.
        assertEquals(DIR + "a_layer_1.png",
                CitArmorTextures.textureFor(rule(" a ", null),
                        CitArmorTextures.LAYER_MAIN, false));
        assertEquals(DIR + "ab_layer_1.PNG",
                CitArmorTextures.textureFor(rule(" ab.PNG ", null),
                        CitArmorTextures.LAYER_MAIN, false));
    }

    @Test
    void blankAndNonAsciiPadsKeepTheirRulings() {
        assertNull(CitArmorTextures.textureFor(rule(null, null),
                CitArmorTextures.LAYER_MAIN, false));
        assertNull(CitArmorTextures.textureFor(rule("", null),
                CitArmorTextures.LAYER_MAIN, false));
        assertNull(CitArmorTextures.textureFor(rule(" \t\u000b\u000c", null),
                CitArmorTextures.LAYER_MAIN, false));
        assertNotNull(CitArmorTextures.textureFor(rule("\u001c", null),
                CitArmorTextures.LAYER_MAIN, false));
        assertNotNull(CitArmorTextures.textureFor(rule("\u2003", null),
                CitArmorTextures.LAYER_MAIN, false));
        assertNotEquals(CANONICAL, CitArmorTextures.textureFor(
                rule("\u001cdiamond.png", null), CitArmorTextures.LAYER_MAIN, false));
        assertNotEquals(CANONICAL, CitArmorTextures.textureFor(
                rule("diamond.png\u001d", null), CitArmorTextures.LAYER_MAIN, false));
        assertNotEquals(CANONICAL, CitArmorTextures.textureFor(
                rule("\u2003diamond", null), CitArmorTextures.LAYER_MAIN, false));
    }

    @Test
    void namedSheetFormsAreUnchanged() {
        for (String value : new String[] {
                "diamond_layer_1", " diamond_layer_1 ",
                "\u000bdiamond_layer_1\u000c", "diamond_layer_1.png",
                " diamond_layer_1.PNG "}) {
            String ext = value.contains(".PNG") ? ".PNG" : ".png";
            assertEquals(DIR + "diamond_layer_1" + ext,
                    CitArmorTextures.textureFor(
                            rule(null, Map.of("diamond_layer_1", value)),
                            CitArmorTextures.LAYER_MAIN, false), value);
        }
        assertNotEquals(CANONICAL, CitArmorTextures.textureFor(
                rule(null, Map.of("diamond_layer_1", "\u001cdiamond_layer_1.png")),
                CitArmorTextures.LAYER_MAIN, false));
    }

    @Test
    void randomizedPaddedNamesMatchTheTrimmedCopyOracle() {
        String[] pads = {"", " ", "\t", "\u000b", "\u000c", "\r\n", " \t "};
        String[] stems = {"diamond", "leather", "a", "x.y", "trim_overlay"};
        String[] exts = {"", ".png", ".PNG", ".PnG", ".jpg"};
        Random random = new Random(0xC17A);
        for (int i = 0; i < 800; i++) {
            String stem = stems[random.nextInt(stems.length)];
            String ext = exts[random.nextInt(exts.length)];
            String value = pads[random.nextInt(pads.length)] + stem + ext
                    + pads[random.nextInt(pads.length)];
            int layer = random.nextBoolean()
                    ? CitArmorTextures.LAYER_MAIN : CitArmorTextures.LAYER_LEGGINGS;
            boolean overlay = random.nextBoolean();
            // Oracle: the pre-change trimmed-copy derivation for a
            // bare name beside the rule.
            String keptExt = ext.equalsIgnoreCase(".png") ? ext : ".png";
            String stemKept = ext.equalsIgnoreCase(".png") ? stem : stem + ext;
            String expected = DIR + stemKept + "_layer_" + layer
                    + (overlay ? "_overlay" : "") + keptExt;
            assertEquals(expected, CitArmorTextures.textureFor(
                    rule(value, null), layer, overlay), value);
            // The named-sheet path resolves the same value verbatim.
            String sheetExpected = DIR + stemKept + keptExt;
            assertEquals(sheetExpected, CitArmorTextures.textureFor(
                    rule(null, Map.of("diamond_layer_" + layer
                            + (overlay ? "_overlay" : ""), value)),
                    layer, overlay), value);
        }
    }
}
