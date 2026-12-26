package org.soutalab.facet.core.mcpatcher;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The scanner's fixed-name checks copied the piece they compared out
 * with {@code substring} only to compare and discard it: the colormap
 * stem per channel, the {@code .properties} extension for every
 * scanned path (and again inside every stem check), the fixed stem
 * per probed root file, and the file name plus its {@code block_}
 * prefix for every CTM rule. They now compare on spans of the string
 * already in hand; the rulings are unchanged, ASCII-only folding and
 * Unicode lookalikes included.
 */
class McPatcherPackScannerSpanCompareContractTest {

    @Test
    void pinnedNamesRuleAsBefore() {
        assertTrue(McPatcherPackScanner.hasPropertiesExtension("glass.properties"));
        assertTrue(McPatcherPackScanner.hasPropertiesExtension("GLASS.PROPERTIES"));
        assertTrue(McPatcherPackScanner.hasPropertiesExtension(".properties"));
        assertFalse(McPatcherPackScanner.hasPropertiesExtension("glass.property"));
        assertFalse(McPatcherPackScanner.hasPropertiesExtension("glass.propertiesx"));
        assertFalse(McPatcherPackScanner.hasPropertiesExtension("properties"));
        assertFalse(McPatcherPackScanner.hasPropertiesExtension(""));
        // Dotless-i / long-s extensions stay dead, as before.
        assertFalse(McPatcherPackScanner.hasPropertiesExtension("emissive.propert\u0131es"));
        assertFalse(McPatcherPackScanner.hasPropertiesExtension("emissive.propertie\u017F"));

        assertTrue(McPatcherPackScanner.isStemProperties("emissive.properties", "emissive"));
        assertTrue(McPatcherPackScanner.isStemProperties("EMISSIVE.PROPERTIES", "emissive"));
        assertTrue(McPatcherPackScanner.isStemProperties("Color.Properties", "color"));
        assertFalse(McPatcherPackScanner.isStemProperties("emissive2.properties", "emissive"));
        assertFalse(McPatcherPackScanner.isStemProperties("emissive.properties", "color"));
        assertFalse(McPatcherPackScanner.isStemProperties("em\u0131ss\u0131ve.properties", "emissive"));
        assertFalse(McPatcherPackScanner.isStemProperties("\u017Fuffix.properties", "suffix"));

        assertTrue(McPatcherPackScanner.isChannelColormap(
                "grass.png", CustomColors.Channel.GRASS));
        assertTrue(McPatcherPackScanner.isChannelColormap(
                "WATER.PNG", CustomColors.Channel.WATER));
        assertTrue(McPatcherPackScanner.isChannelColormap(
                "Foliage.Png", CustomColors.Channel.FOLIAGE));
        assertFalse(McPatcherPackScanner.isChannelColormap(
                "grass.png", CustomColors.Channel.WATER));
        assertFalse(McPatcherPackScanner.isChannelColormap(
                "gra\u017F\u017F.png", CustomColors.Channel.GRASS));
        assertFalse(McPatcherPackScanner.isChannelColormap(
                "fol\u0131age.png", CustomColors.Channel.FOLIAGE));
        assertFalse(McPatcherPackScanner.isChannelColormap(
                "grassxpng", CustomColors.Channel.GRASS));

        assertEquals(List.of("glass"),
                McPatcherPackScanner.inferMatchBlocks("assets/minecraft/optifine/ctm/block_glass.properties"));
        assertEquals(List.of("Glass"),
                McPatcherPackScanner.inferMatchBlocks("block_Glass.PROPERTIES"));
        // Only the last path segment is the file name.
        assertEquals(List.of(),
                McPatcherPackScanner.inferMatchBlocks("x/block_a/b.properties"));
        assertEquals(List.of(),
                McPatcherPackScanner.inferMatchBlocks("block_.properties"));
        assertEquals(List.of(),
                McPatcherPackScanner.inferMatchBlocks("block_glass.png"));
        assertEquals(List.of(),
                McPatcherPackScanner.inferMatchBlocks("glass.properties"));
        // Kelvin-sign prefix stays unrecognised, as before.
        assertEquals(List.of(),
                McPatcherPackScanner.inferMatchBlocks("bloc\u212A_glass.properties"));
        assertEquals(List.of(),
                McPatcherPackScanner.inferMatchBlocks(""));
        assertEquals(List.of(),
                McPatcherPackScanner.inferMatchBlocks("a/"));
    }

    @Test
    void generatedNamesMatchSubstringOracle() {
        List<String> names = new ArrayList<>();
        String[] bases = {
                "grass.png", "foliage.png", "water.png", "emissive.properties",
                "color.properties", "cit.properties", "natural.properties",
                "block_glass.properties", "block_.properties", "glass.properties",
                ".properties", "block_x.properties", "suffix.properties",
        };
        String[] prefixes = {"", "x", "BLOCK_", "block_", "a/", "assets/m/optifine/ctm/",
                "/", "//", "bloc\u212A_", " "};
        String[] suffixes = {"", "x", ".properties", ".PROPERTIES", ".png", "/",
                ".propert\u0131es", " "};
        for (String base : bases) {
            for (String prefix : prefixes) {
                for (String suffix : suffixes) {
                    names.add(prefix + base + suffix);
                    names.add(prefix + flipCase(base) + suffix);
                }
            }
        }
        // Single-character lookalike / case substitutions at each position
        // of a few bases, so every compared span is probed.
        char[] swaps = {'A', 'a', '\u017F', '\u0131', '\u212A', '.', '/', '_', ' '};
        for (String base : new String[] {"grass.png", "emissive.properties",
                "block_glass.properties"}) {
            for (int i = 0; i < base.length(); i++) {
                for (char swap : swaps) {
                    names.add(base.substring(0, i) + swap + base.substring(i + 1));
                    names.add("dir/" + base.substring(0, i) + swap + base.substring(i + 1));
                }
            }
        }
        String[] stems = {"color", "cit", "emissive", "natural", "suffix", "glass", ""};
        int checked = 0;
        for (String name : names) {
            assertEquals(oracleHasPropertiesExtension(name),
                    McPatcherPackScanner.hasPropertiesExtension(name), name);
            assertEquals(oracleInferMatchBlocks(name),
                    McPatcherPackScanner.inferMatchBlocks(name), name);
            for (String stem : stems) {
                assertEquals(oracleIsStemProperties(name, stem),
                        McPatcherPackScanner.isStemProperties(name, stem),
                        name + " / " + stem);
            }
            for (CustomColors.Channel channel : CustomColors.Channel.values()) {
                assertEquals(oracleIsChannelColormap(name, channel),
                        McPatcherPackScanner.isChannelColormap(name, channel),
                        name + " / " + channel);
            }
            checked++;
        }
        assertTrue(checked > 2_000, "generated names: " + checked);
    }

    private static String flipCase(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 'a' && c <= 'z') {
                c = (char) (c - ('a' - 'A'));
            } else if (c >= 'A' && c <= 'Z') {
                c = (char) (c + ('a' - 'A'));
            }
            out.append(c);
        }
        return out.toString();
    }

    // The pre-change substring reading, as oracle.

    private static boolean oracleAsciiEqualsIgnoreCase(String segment, String known) {
        if (segment.length() != known.length()) {
            return false;
        }
        for (int i = 0; i < known.length(); i++) {
            char a = segment.charAt(i);
            char b = known.charAt(i);
            if (a >= 'A' && a <= 'Z') {
                a = (char) (a + ('a' - 'A'));
            }
            if (b >= 'A' && b <= 'Z') {
                b = (char) (b + ('a' - 'A'));
            }
            if (a != b) {
                return false;
            }
        }
        return true;
    }

    private static boolean oracleHasPngExtension(String fileName) {
        return fileName.length() >= 4
                && fileName.regionMatches(true, fileName.length() - 4, ".png", 0, 4);
    }

    private static boolean oracleIsChannelColormap(String fileName,
                                                    CustomColors.Channel channel) {
        return fileName.length() == channel.key.length() + 4
                && oracleAsciiEqualsIgnoreCase(
                        fileName.substring(0, channel.key.length()), channel.key)
                && fileName.charAt(channel.key.length()) == '.'
                && oracleHasPngExtension(fileName);
    }

    private static boolean oracleHasPropertiesExtension(String fileName) {
        return fileName.length() >= ".properties".length()
                && oracleAsciiEqualsIgnoreCase(
                        fileName.substring(fileName.length() - ".properties".length()),
                        ".properties");
    }

    private static boolean oracleIsStemProperties(String fileName, String stem) {
        return fileName.length() == stem.length() + ".properties".length()
                && oracleAsciiEqualsIgnoreCase(fileName.substring(0, stem.length()), stem)
                && fileName.charAt(stem.length()) == '.'
                && oracleHasPropertiesExtension(fileName);
    }

    private static List<String> oracleInferMatchBlocks(String propertiesPath) {
        String file = propertiesPath.substring(propertiesPath.lastIndexOf('/') + 1);
        if (file.length() >= "block_".length()
                && oracleAsciiEqualsIgnoreCase(file.substring(0, "block_".length()), "block_")
                && oracleHasPropertiesExtension(file)) {
            String name = file.substring("block_".length(),
                    file.length() - ".properties".length());
            if (!name.isEmpty()) {
                return List.of(name);
            }
        }
        return List.of();
    }
}
