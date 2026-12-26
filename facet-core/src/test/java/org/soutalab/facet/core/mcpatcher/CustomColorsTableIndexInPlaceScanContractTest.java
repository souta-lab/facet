package org.soutalab.facet.core.mcpatcher;

import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Contract tests for the in-place {@code map.}/{@code dye.} table
 * scan: the name segment is compared inside the key instead of
 * being copied out, trimmed and lower-cased first. Rulings are
 * unchanged: canonical and capitalised names and era aliases
 * land by table index, ASCII pads land, control/em-space pads
 * and Unicode-fold spellings miss and stay recorded unsupported.
 */
class CustomColorsTableIndexInPlaceScanContractTest {

    private static final String[] MAP_NAMES = {
            "air", "grass", "sand", "cloth", "tnt", "ice", "iron",
            "foliage", "white", "clay", "dirt", "stone", "water",
            "wood", "quartz", "orange", "magenta", "light_blue",
            "yellow", "lime", "pink", "gray", "light_gray", "cyan",
            "purple", "blue", "brown", "green", "red", "black",
            "gold", "diamond", "lapis", "emerald", "obsidian",
            "netherrack", "white_terracotta", "orange_terracotta",
            "magenta_terracotta", "light_blue_terracotta",
            "yellow_terracotta", "lime_terracotta", "pink_terracotta",
            "gray_terracotta", "light_gray_terracotta",
            "cyan_terracotta", "purple_terracotta", "blue_terracotta",
            "brown_terracotta", "green_terracotta", "red_terracotta",
            "black_terracotta",
    };

    private static final String[] DYE_NAMES = {
            "white", "orange", "magenta", "light_blue", "yellow",
            "lime", "pink", "gray", "light_gray", "cyan", "purple",
            "blue", "brown", "green", "red", "black",
    };

    private static final Map<String, String> MAP_ALIASES = Map.ofEntries(
            Map.entry("snow", "white"),
            Map.entry("adobe", "orange"),
            Map.entry("silver", "light_gray"),
            Map.entry("lightblue", "light_blue"),
            Map.entry("silver_stained_hardened_clay", "light_gray_terracotta"),
            Map.entry("black_stained_hardened_clay", "black_terracotta"));

    private static final Map<String, String> DYE_ALIASES = Map.of(
            "silver", "light_gray",
            "lightblue", "light_blue");

    /** The pre-change segment-copy lookup, as oracle. */
    private static int oracleIndex(String segment, String[] names,
                                   Map<String, String> aliases) {
        int start = 0;
        int end = segment.length();
        while (start < end && isAsciiWhitespace(segment.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(segment.charAt(end - 1))) {
            end--;
        }
        StringBuilder lowered = new StringBuilder();
        for (int i = start; i < end; i++) {
            char c = segment.charAt(i);
            lowered.append(c >= 'A' && c <= 'Z' ? (char) (c + 32) : c);
        }
        String name = aliases.getOrDefault(lowered.toString(), lowered.toString());
        for (int i = 0; i < names.length; i++) {
            if (names[i].equals(name)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n'
                || c == 0x0b || c == '\f';
    }

    /** Encodes a decoded segment back into properties-key text. */
    private static String encode(String segment) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < segment.length(); i++) {
            char c = segment.charAt(i);
            switch (c) {
                case ' ' -> out.append("\\ ");
                case '\t' -> out.append("\\t");
                case 0x1c -> out.append("\\u001c");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    private static void checkOne(String prefix, String segment,
                                 String[] names, Map<String, String> aliases) {
        int index = oracleIndex(segment, names, aliases);
        CustomColors colors = CustomColors.parse(McPatcherProperties.parse(
                prefix + "." + encode(segment) + "=112233\n"));
        Map<Integer, Integer> expected = index >= 0
                ? Map.of(index, 0x112233) : Map.of();
        if (prefix.equalsIgnoreCase("map")) {
            assertEquals(expected, colors.mapColors(),
                    () -> prefix + "." + segment);
        } else {
            assertEquals(expected, colors.dyeColors(),
                    () -> prefix + "." + segment);
        }
        assertEquals(index >= 0 ? List.of() : List.of(prefix + "." + segment),
                colors.unsupportedKeys(), () -> prefix + "." + segment);
    }

    @Test
    void pinnedSpellingsKeepTheirRulings() {
        checkOne("map", "grass", MAP_NAMES, MAP_ALIASES);
        checkOne("MAP", "WHITE_TERRACOTTA", MAP_NAMES, MAP_ALIASES);
        checkOne("Map", "Snow", MAP_NAMES, MAP_ALIASES);
        checkOne("map", " silver_stained_hardened_clay ", MAP_NAMES, MAP_ALIASES);
        checkOne("map", "\tblack\t", MAP_NAMES, MAP_ALIASES);
        checkOne("map", "\u001cgrass", MAP_NAMES, MAP_ALIASES);
        checkOne("map", "\u2003grass\u2003", MAP_NAMES, MAP_ALIASES);
        checkOne("map", "blac\u212a", MAP_NAMES, MAP_ALIASES);
        checkOne("map", "podzol", MAP_NAMES, MAP_ALIASES);
        checkOne("map", "", MAP_NAMES, MAP_ALIASES);
        checkOne("map", " ", MAP_NAMES, MAP_ALIASES);
        checkOne("dye", "lightBlue", DYE_NAMES, DYE_ALIASES);
        checkOne("DYE", " SILVER ", DYE_NAMES, DYE_ALIASES);
        checkOne("dye", "chartreuse", DYE_NAMES, DYE_ALIASES);
        checkOne("dye", "grass", DYE_NAMES, DYE_ALIASES);
    }

    @Test
    void randomizedSegmentsMatchTheSegmentCopyOracle() {
        String[] mapPool = {"grass", "white", "black", "light_blue",
                "white_terracotta", "snow", "adobe", "silver", "lightblue",
                "silver_stained_hardened_clay", "podzol", "grassx", "",
                "light-blue", "blacK"};
        String[] dyePool = {"white", "red", "black", "light_gray",
                "silver", "lightblue", "chartreuse", "grass", ""};
        String[] pads = {"", " ", "  ", "\t", " \t", "\u001c", "\u2003", " x"};
        Random random = new Random(0x357);
        for (int trial = 0; trial < 800; trial++) {
            boolean map = random.nextBoolean();
            String[] pool = map ? mapPool : dyePool;
            String segment = pool[random.nextInt(pool.length)];
            if (random.nextBoolean()) {
                segment = segment.toUpperCase(java.util.Locale.ROOT);
            }
            if (random.nextInt(4) == 0 && segment.length() > 1) {
                int at = random.nextInt(segment.length());
                segment = segment.substring(0, at)
                        + Character.toUpperCase(segment.charAt(at))
                        + segment.substring(at + 1);
            }
            segment = pads[random.nextInt(pads.length)] + segment
                    + pads[random.nextInt(pads.length)];
            String prefix = map
                    ? new String[] {"map", "MAP", "Map"}[random.nextInt(3)]
                    : new String[] {"dye", "DYE", "Dye"}[random.nextInt(3)];
            checkOne(prefix, segment,
                    map ? MAP_NAMES : DYE_NAMES,
                    map ? MAP_ALIASES : DYE_ALIASES);
        }
    }

    @Test
    void exactCanonicalSpellingStillWins() {
        CustomColors colors = CustomColors.parse(McPatcherProperties.parse(
                "map.white=111111\nMAP.WHITE=222222\nmap.snow=333333\n"
                        + "dye.silver=444444\ndye.light_gray=555555\n"));
        assertEquals(Map.of(8, 0x111111), colors.mapColors());
        assertEquals(Map.of(8, 0x555555), colors.dyeColors());
        assertEquals(List.of(), colors.unsupportedKeys());
    }
}
