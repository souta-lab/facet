package org.soutalab.facet.core.cem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/**
 * {@code resolveTexturePath} builds the resolved sheet in one pass
 * over the ASCII-trim bounds of the raw value instead of a trimmed
 * copy, a backslash-replaced copy and substring concatenations.
 * Every ruling is the pre-change one: the five {@code cem_part.txt}
 * path forms, optional {@code .png}, ASCII-only trim/blank (a
 * control or Unicode pad stays on the name), backslashes read as
 * slashes, and {@code ..} traversal resolving to no sheet.
 */
class CemProgramTextureInPlaceScanContractTest {

    @Test
    void pinnedFormsResolveAsBefore() {
        assertNull(CemProgram.resolveTexturePath(null));
        assertNull(CemProgram.resolveTexturePath(""));
        assertNull(CemProgram.resolveTexturePath(" \t\r\n\u000b\f"));
        assertNull(CemProgram.resolveTexturePath("../zombie"));
        assertNull(CemProgram.resolveTexturePath("a..b"));
        assertEquals("assets/minecraft/optifine/cem/zombie.png",
                CemProgram.resolveTexturePath("zombie"));
        assertEquals("assets/minecraft/optifine/cem/zombie.png",
                CemProgram.resolveTexturePath(" zombie.png "));
        assertEquals("assets/minecraft/optifine/cem/skins/zombie.png",
                CemProgram.resolveTexturePath(".\\skins\\zombie"));
        assertEquals("assets/minecraft/optifine/skins/zombie.png",
                CemProgram.resolveTexturePath("~/skins/zombie.png"));
        assertEquals("assets/mymod/textures/zombie.png",
                CemProgram.resolveTexturePath("mymod:textures\\zombie"));
        assertEquals("assets/minecraft/textures/zombie.png",
                CemProgram.resolveTexturePath("/textures/zombie"));
        assertEquals("assets/minecraft/optifine/cem/\u001czombie.png",
                CemProgram.resolveTexturePath("\u001czombie"));
        assertEquals("assets/minecraft/optifine/cem/\u2003.png",
                CemProgram.resolveTexturePath("\u2003"));
    }

    @Test
    void generatedSpellingsMatchTheCopyingOracle() {
        String[] pads = {"", " ", "\t", "\u000b\f", "\u001c", "\u2003", " \u001f "};
        String[] cores = {
            "zombie", "zombie.png", "zombie.PNG", "./zombie", ".\\zombie.png",
            "~/zombie", "~\\a/b", "mod:zombie", "mod:a\\b.png", ":zombie",
            "a:b:c", "a/b", "\\a\\b", "/a", "a/", ".", "~", "./", "~/",
            "..", "a..", "..a", "a.b", ".png", "x.png", "png", "a:b.png",
            "mod:", ":", "/", "\\", "a b", "a:b/c:d", "./a:b", "~/a:b",
        };
        int checked = 0;
        for (String left : pads) {
            for (String core : cores) {
                for (String right : pads) {
                    String raw = left + core + right;
                    assertEquals(oracle(raw), CemProgram.resolveTexturePath(raw),
                            () -> "raw=<" + raw + ">");
                    checked++;
                }
            }
        }
        assertEquals(pads.length * cores.length * pads.length, checked);
    }

    /** The pre-change copying implementation, ruling for ruling. */
    private static String oracle(String raw) {
        if (raw == null || isAsciiBlank(raw)) {
            return null;
        }
        String value = asciiTrim(raw).replace('\\', '/');
        if (value.contains("..")) {
            return null;
        }
        String resolved;
        int colon = value.indexOf(':');
        if (value.startsWith("./")) {
            resolved = "assets/minecraft/optifine/cem/" + value.substring(2);
        } else if (value.startsWith("~/")) {
            resolved = "assets/minecraft/optifine/" + value.substring(2);
        } else if (colon > 0) {
            resolved = "assets/" + value.substring(0, colon) + "/" + value.substring(colon + 1);
        } else if (value.indexOf('/') < 0) {
            resolved = "assets/minecraft/optifine/cem/" + value;
        } else {
            resolved = "assets/minecraft/" + (value.startsWith("/") ? value.substring(1) : value);
        }
        if (!resolved.endsWith(".png")) {
            resolved += ".png";
        }
        return resolved;
    }

    private static boolean isAsciiBlank(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (!isAsciiWhitespace(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static String asciiTrim(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isAsciiWhitespace(value.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\u000b' || c == '\f';
    }
}
