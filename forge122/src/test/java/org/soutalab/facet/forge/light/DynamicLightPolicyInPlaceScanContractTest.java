package org.soutalab.facet.forge.light;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Perf seat 356 under #1822: {@code parseEntry} scans each override
 * entry's ASCII-whitespace bounds in place instead of copying it through
 * a trim, a key substring and trim, and a level substring and trim. The
 * stored key is the only string a usable entry needs, and the level/meta
 * canonical-int scan reads its bounds without a substring. Every ruling
 * is unchanged - ASCII pads land, control and em-space pads miss, only
 * the canonical integer spelling lands - pinned here against the
 * pre-change trimmed-copy parse as oracle. This is config-load work,
 * below per-PR percentile resolution; no frame-time claim is made.
 */
class DynamicLightPolicyInPlaceScanContractTest {

    @Test
    void pinnedEntriesParseAsTheTrimmedCopyDid() {
        List<String> entries = List.of(
                "minecraft:torch=12",
                "  minecraft:torch  =  12  ",
                "\tminecraft:TORCH@1\t=\t7\n",
                "minecraft:torch@-3=99",
                "minecraft:torch=-5",
                "minecraft:torch=0",
                "minecraft:torch@2147483647=5",
                "minecraft:torch@-2147483648=5",
                "minecraft:torch@2147483648=5",
                "minecraft:torch=2147483648",
                "minecraft:torch=-2147483648",
                "minecraft:torch@01=5",
                "minecraft:torch@-0=5",
                "minecraft:torch=+5",
                "minecraft:torch=05",
                "minecraft:torch=",
                "=12",
                "  =12",
                "minecrafttorch=12",
                "@1=12",
                "minecraft:torch@=12",
                "minecraft:torch@x=12",
                "minecraft:torch=12x",
                "minecraft:torch=1 2",
                "mine craft:torch=12",
                "\u0001minecraft:torch=12",
                "minecraft:torch=12\u0001",
                "\u2003minecraft:torch=12",
                "minecraft:dar\u212a_oak=9",
                "MINECRAFT:Glowstone=15",
                "",
                "   ",
                "minecraft:torch");
        assertEquals(oracle(entries, true), DynamicLightPolicy.parseItemOverrides(entries));
        assertEquals(oracle(entries, false), DynamicLightPolicy.parseEntityOverrides(entries));
    }

    @Test
    void laterEntryStillWinsByStoredKey() {
        List<String> entries = List.of(
                "minecraft:torch=3", " MINECRAFT:TORCH = 11 ", "minecraft:torch@1=4");
        assertEquals(Map.of("minecraft:torch", 11, "minecraft:torch@1", 4),
                DynamicLightPolicy.parseItemOverrides(entries));
    }

    @Test
    void randomizedPaddedEntriesMatchTheTrimmedCopyOracle() {
        String[] pads = {"", " ", "  ", "\t", "\n", "\r\n", "\u000b", "\f", "\u0001", "\u2003", " \t "};
        String[] keys = {"minecraft:torch", "MINECRAFT:Torch", "mod:item@2", "mod:item@-1",
                "mod:item@01", "mod:item@", "@2", "moditem", "mod:item@x", "a:b@c@d",
                "mod:dar\u212a_oak", "mod:item name", "mod:item=extra"};
        String[] levels = {"0", "7", "15", "99", "-3", "+7", "07", "-0", "x", "7x",
                "2147483647", "2147483648", "-2147483648", ""};
        Random random = new Random(3561822L);
        List<String> entries = new ArrayList<>();
        for (int i = 0; i < 800; i++) {
            entries.add(pads[random.nextInt(pads.length)]
                    + keys[random.nextInt(keys.length)]
                    + pads[random.nextInt(pads.length)] + "="
                    + pads[random.nextInt(pads.length)]
                    + levels[random.nextInt(levels.length)]
                    + pads[random.nextInt(pads.length)]);
        }
        assertEquals(oracle(entries, true), DynamicLightPolicy.parseItemOverrides(entries));
        assertEquals(oracle(entries, false), DynamicLightPolicy.parseEntityOverrides(entries));
    }

    /** The pre-change trimmed-copy parse, kept as the oracle. */
    private static Map<String, Integer> oracle(List<String> entries, boolean item) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String entry : entries) {
            if (entry == null) {
                continue;
            }
            String trimmed = asciiTrim(entry);
            int equals = trimmed.lastIndexOf('=');
            if (equals <= 0 || equals == trimmed.length() - 1) {
                continue;
            }
            String key = asciiLower(asciiTrim(trimmed.substring(0, equals)));
            String levelText = asciiTrim(trimmed.substring(equals + 1));
            Integer parsedLevel = parseCanonicalInt(levelText);
            if (parsedLevel == null) {
                continue;
            }
            int level = parsedLevel;
            if (key.isEmpty() || key.indexOf(':') < 0) {
                continue;
            }
            if (item) {
                int at = key.lastIndexOf('@');
                if (at >= 0) {
                    String metaText = key.substring(at + 1);
                    if (parseCanonicalInt(metaText) == null) {
                        continue;
                    }
                    if (at == 0) {
                        continue;
                    }
                }
            } else if (key.indexOf('@') >= 0) {
                continue;
            }
            out.put(key, Math.max(0, Math.min(DynamicLightPolicy.MAX_LEVEL, level)));
        }
        return out;
    }

    private static String asciiTrim(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && isAsciiWhitespace(text.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(start, end);
    }

    private static String asciiLower(String value) {
        StringBuilder lowered = null;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                if (lowered == null) {
                    lowered = new StringBuilder(value);
                }
                lowered.setCharAt(i, (char) (c + ('a' - 'A')));
            }
        }
        return lowered == null ? value : lowered.toString();
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000b' || c == '\f';
    }

    private static Integer parseCanonicalInt(String text) {
        if (text.isEmpty()) {
            return null;
        }
        int start = text.charAt(0) == '-' ? 1 : 0;
        if (start == text.length()) {
            return null;
        }
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
        }
        if (text.length() - start > 1 && text.charAt(start) == '0') {
            return null;
        }
        if (start == 1 && text.charAt(1) == '0') {
            return null;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException overflow) {
            return null;
        }
    }
}
