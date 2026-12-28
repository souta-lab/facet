package org.soutalab.facet.forge.splash.cls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * A large splash config whose only line breaks are LF or CRLF finds
 * line ends and {@code '='} separators with {@code indexOf}; small
 * configs and any config carrying a rarer {@code \R} spelling or a
 * lone CR keep the scalar scan. Both routes rule identically: the
 * same keys land, a separator on a later line is not this line's,
 * comments and the random list behave as before, and an
 * unterminated random list still refuses.
 */
class ClsSettingsIndexOfLinesContractTest {

    private static String filler(String separator, int lines) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < lines; i++) {
            builder.append("unknown_setting_").append(i)
                    .append("=some_value").append(separator);
        }
        return builder.toString();
    }

    @Test
    void largeLfAndCrlfConfigsParseTheSame() {
        for (String separator : List.of("\n", "\r\n")) {
            String config = filler(separator, 300)
                    + "B:use_custom=false" + separator
                    + "S:screen_config=custom/root=extra" + separator
                    + "I:fps_limit=120" + separator
                    + "no-separator-here" + separator
                    + "#B:use_custom=true" + separator;
            assertTrue(config.length() >= 4096);
            ClsSettings settings = ClsSettings.parse(config);
            assertFalse(settings.enabled());
            assertEquals("custom/root=extra", settings.root());
            assertEquals(120, settings.fps());
            assertTrue(settings.random().isEmpty());
        }
    }

    @Test
    void largeConfigWithRarerBreaksKeepsScalarRulings() {
        for (String separator : List.of("\r", "\u000b", "\u000c",
                "\u0085", "\u2028", "\u2029")) {
            String config = filler("\n", 300)
                    + "B:use_custom=false" + separator
                    + "I:fps_limit=90" + separator;
            assertTrue(config.length() >= 4096);
            ClsSettings settings = ClsSettings.parse(config);
            assertFalse(settings.enabled(), "separator " + (int) separator.charAt(0));
            assertEquals(90, settings.fps(), "separator " + (int) separator.charAt(0));
        }
        // A lone CR at the very end of a large LF config is a break,
        // not part of the last value.
        ClsSettings trailing = ClsSettings.parse(
                filler("\n", 300) + "I:fps_limit=90\r");
        assertEquals(90, trailing.fps());
    }

    @Test
    void largeRandomListAndRefusalAreUnchanged() {
        String config = filler("\n", 300)
                + "S:random_configs <\n  alpha \n#not-an-entry\n\nbeta\n > \n"
                + "I:fps_limit=90\n";
        ClsSettings settings = ClsSettings.parse(config);
        assertEquals(List.of("alpha", "beta"), settings.random());
        assertEquals(90, settings.fps());
        assertThrows(IllegalArgumentException.class, () -> ClsSettings.parse(
                filler("\n", 300) + "S:random_configs <\nalpha\n"));
    }

    @Test
    void separatorOnALaterLineIsNotThisLines() {
        String config = filler("\n", 300)
                + "S:screen_config\n"
                + "I:fps_limit=90\n";
        ClsSettings settings = ClsSettings.parse(config);
        assertEquals("sample/default", settings.root());
        assertEquals(90, settings.fps());
    }
}
