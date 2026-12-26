package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/**
 * {@code CustomColors.parseHex} scans the trimmed region in place
 * instead of paying an asciiTrim substring copy (plus a second
 * substring for the '#' spelling) per declared colour. The rulings
 * pinned here are the ones the copying body already made: ASCII
 * whitespace only trims, one optional leading '#', exactly six ASCII
 * hex digits, everything else garbled.
 */
class CustomColorsParseHexInPlaceScanContractTest {

    /** The pre-change copying body, as the oracle. */
    private static Integer copyingParseHex(String s) {
        if (s == null) {
            return null;
        }
        String t = asciiTrim(s);
        if (t.startsWith("#")) {
            t = t.substring(1);
        }
        if (t.length() != 6) {
            return null;
        }
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            boolean hex = c >= '0' && c <= '9' || c >= 'a' && c <= 'f'
                    || c >= 'A' && c <= 'F';
            if (!hex) {
                return null;
            }
        }
        return Integer.parseInt(t, 16);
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

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0x0b || c == '\f';
    }

    @Test
    void pinnedSpellingsKeepTheirRulings() {
        assertNull(CustomColors.parseHex(null));
        assertEquals(0x000000, CustomColors.parseHex("000000"));
        assertEquals(0xFFFFFF, CustomColors.parseHex("FFFFFF"));
        assertEquals(0xabcdef, CustomColors.parseHex("#aBcDeF"));
        assertEquals(0x123456, CustomColors.parseHex(" \t123456\r\n"));
        assertEquals(0x123456, CustomColors.parseHex("\u000b\f#123456 "));
        // Wrong lengths, signs, and stray '#' spellings stay garbled.
        assertNull(CustomColors.parseHex(""));
        assertNull(CustomColors.parseHex("#"));
        assertNull(CustomColors.parseHex("12345"));
        assertNull(CustomColors.parseHex("1234567"));
        assertNull(CustomColors.parseHex("#12345"));
        assertNull(CustomColors.parseHex("##123456"));
        assertNull(CustomColors.parseHex("-12345"));
        assertNull(CustomColors.parseHex("+12345"));
        assertNull(CustomColors.parseHex("# 123456"));
        assertNull(CustomColors.parseHex("12345#"));
        assertNull(CustomColors.parseHex("12 456"));
        assertNull(CustomColors.parseHex("gggggg"));
        // Control and Unicode padding is not ASCII whitespace, and
        // Unicode digits / fullwidth letters are not ASCII hex.
        assertNull(CustomColors.parseHex("\u001c123456"));
        assertNull(CustomColors.parseHex("123456\u001f"));
        assertNull(CustomColors.parseHex("\u2003123456"));
        assertNull(CustomColors.parseHex("\uff11\uff12\uff13\uff14\uff15\uff16"));
        assertNull(CustomColors.parseHex("\uff21\uff22\uff23\uff24\uff25\uff26"));
        assertNull(CustomColors.parseHex("12345\u212a"));
    }

    @Test
    void generatedSpellingsMatchTheCopyingOracle() {
        String[] pads = {"", " ", "\t\r\n", "\u000b\f", "\u001c", "\u2003", " \u001c"};
        String[] hashes = {"", "#", "##", "# "};
        String[] bodies = {
            "000000", "ffffff", "ABCDEF", "a1B2c3", "12345", "1234567",
            "gggggg", "-12345", "12 456", "12345g", "", "abcdef",
            "\uff11\uff12\uff13\uff14\uff15\uff16", "12345\u212a",
        };
        int checked = 0;
        for (String left : pads) {
            for (String hash : hashes) {
                for (String body : bodies) {
                    for (String right : pads) {
                        String spelling = left + hash + body + right;
                        assertEquals(copyingParseHex(spelling),
                                CustomColors.parseHex(spelling),
                                () -> "spelling: " + spelling.replace("\t", "\\t"));
                        checked++;
                    }
                }
            }
        }
        assertEquals(7 * 4 * 14 * 7, checked);
    }
}
