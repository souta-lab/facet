package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * {@code mentionsVanillaLeaves} runs over every token of every
 * {@code block.properties} value at pack load and built a lower-cased
 * copy of each token just to test the three leaves spellings. The
 * spellings are now compared in place, ASCII case-insensitively, so
 * the Kelvin sign and other non-ASCII spellings still miss exactly
 * as the ASCII-lower-cased copy ruled them. The pre-change copying
 * implementation is the oracle.
 */
class IdMapLeavesInPlaceScanContractTest {

    private static boolean oracle(List<String> parts) {
        for (String part : parts) {
            String token = asciiLower(part);
            if (token.equals("leaves") || token.startsWith("leaves:") || token.startsWith("leaves[")
                    || token.equals(":leaves") || token.startsWith(":leaves:")
                    || token.startsWith(":leaves[")
                    || token.equals("minecraft:leaves") || token.startsWith("minecraft:leaves:")
                    || token.startsWith("minecraft:leaves[")) {
                return true;
            }
        }
        return false;
    }

    private static String asciiLower(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            out.append(c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c);
        }
        return out.toString();
    }

    @Test
    void pinnedSpellingsResolveAsBefore() {
        String[] pinned = {
            "leaves", "Leaves", "LEAVES", "leaves:0", "leaves[check_decay=false]",
            ":leaves", ":Leaves:3", ":leaves[", "minecraft:leaves",
            "Minecraft:Leaves", "MINECRAFT:LEAVES:0", "minecraft:leaves[",
            "leaves2", "leaves_fence", "minecraft:leaves2", ":leaves2",
            "minecraft:stone", "stone", "", ":", "minecraft:", "minecraft",
            "minecraf\u212a:leaves", "minecraft:leave\u017f", "\u017feaves",
            "minecraft::leaves", "::leaves", " minecraft:leaves",
            "minecraft:leaves ", "leaves ", "leaves]", "leaves=",
            "%leaves", "example:leaves", "minecraft:leaves:0:extra",
        };
        for (String part : pinned) {
            assertEquals(oracle(List.of(part)), IdMap.mentionsVanillaLeaves(List.of(part)),
                    () -> "part=[" + part + "]");
        }
        assertEquals(false, IdMap.mentionsVanillaLeaves(List.of()));
        assertEquals(true, IdMap.mentionsVanillaLeaves(
                List.of("minecraft:stone", "example:oak_log", "Minecraft:Leaves")));
        assertEquals(false, IdMap.mentionsVanillaLeaves(
                List.of("minecraft:stone", "minecraft:leaves2")));
    }

    @Test
    void generatedSpellingsMatchTheCopyingOracle() {
        String[] prefixes = {
            "", ":", "minecraft:", "Minecraft:", "MINECRAFT:", "minecraft",
            "minecraf\u212a:", "minecraft::", "::", "example:", " ", "%",
        };
        String[] cores = {
            "leaves", "Leaves", "LEAVES", "lEaVeS", "leaves2", "leaf",
            "leave", "leavess", "stone", "", "leave\u017f", "LEAVE\u017f",
        };
        String[] suffixes = {
            "", ":0", ":", "[", "[state=1]", "2", "_fence", " ", "]", "=",
            "\u2003", ":0:extra",
        };
        int checked = 0;
        for (String prefix : prefixes) {
            for (String core : cores) {
                for (String suffix : suffixes) {
                    String part = prefix + core + suffix;
                    assertEquals(oracle(List.of(part)),
                            IdMap.mentionsVanillaLeaves(List.of(part)),
                            () -> "part=[" + part + "]");
                    checked++;
                }
            }
        }
        assertEquals(prefixes.length * cores.length * suffixes.length, checked);
    }
}
