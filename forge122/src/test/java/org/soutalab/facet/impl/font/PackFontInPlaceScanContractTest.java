package org.soutalab.facet.impl.font;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.awt.image.BufferedImage;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/**
 * Pins the width/blur sidecar rulings while {@link PackFont#metrics}
 * scans them in place: every {@code width.<index>} key used to cut its
 * index suffix out with {@code substring}, every width value was cut
 * out with an ASCII-trim copy, and the blur value was cut out the same
 * way, although none of those strings is ever kept. The index and the
 * ASCII-trimmed bounds are now scanned where they sit (an accepted
 * padded width is still cut out once for {@code Float.parseFloat}'s
 * exact rounding).
 *
 * <p>Rulings unchanged: plain-digit indices only (a sign, a space, a
 * fullwidth digit or an overflowing index is ignored), plain decimal
 * widths only, ASCII-whitespace pads stripped, a control or Unicode
 * pad refuses the width, and blur is true/on/false/off in any ASCII
 * case with the same pad rules (a long-s never spells false). The
 * oracle below is the pre-change copying form; generated spellings
 * must agree with it exactly.
 */
class PackFontInPlaceScanContractTest {

    private static final String[] PADS = {
        "", " ", "\t", " \t\r\n\u000B\u000C", "\u0001", "\u001C", "\u00A0", "\u2003"
    };

    private static PackFont.Metrics metrics(Properties properties) {
        BufferedImage image = new BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB);
        PackFont.Metrics metrics = PackFont.metrics(image, properties, true);
        assertNotNull(metrics);
        return metrics;
    }

    private static int advance(PackFont.Metrics metrics, int index) {
        int[] widths = new int[256];
        metrics.install(widths);
        return widths[index];
    }

    // ---- pre-change copying oracle ----

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0x0B || c == 0x0C;
    }

    private static String asciiTrim(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isAsciiWhitespace(value.charAt(start))) start++;
        while (end > start && isAsciiWhitespace(value.charAt(end - 1))) end--;
        return value.substring(start, end);
    }

    private static boolean isPad(char c) {
        return c <= ' ' || Character.isWhitespace(c);
    }

    /** Expected advance at 65 for one canonical width entry, or -1 for the measured 1. */
    private static int oracleWidth(String indexText, String rawValue) {
        try {
            if (indexText.isEmpty()) throw new NumberFormatException("empty");
            for (int i = 0; i < indexText.length(); i++) {
                char c = indexText.charAt(i);
                if (c < '0' || c > '9') throw new NumberFormatException("index");
            }
            int index = Integer.parseInt(indexText);
            if (index != 65) return 1;
            String value = asciiTrim(rawValue);
            if (!value.isEmpty()
                    && (isPad(value.charAt(0)) || isPad(value.charAt(value.length() - 1)))) {
                throw new NumberFormatException("padded");
            }
            float width = oracleWidthValue(value);
            if (Float.isFinite(width) && width >= 0 && width <= 64) return Math.round(width);
            return 1;
        } catch (NumberFormatException ignored) {
            return 1;
        }
    }

    private static float oracleWidthValue(String value) {
        int i = 0;
        boolean digits = false;
        while (i < value.length() && value.charAt(i) >= '0' && value.charAt(i) <= '9') {
            i++;
            digits = true;
        }
        if (i < value.length() && value.charAt(i) == '.') {
            i++;
            while (i < value.length() && value.charAt(i) >= '0' && value.charAt(i) <= '9') {
                i++;
                digits = true;
            }
        }
        if (!digits) throw new NumberFormatException("width");
        if (i < value.length() && (value.charAt(i) == 'e' || value.charAt(i) == 'E')) {
            i++;
            if (i < value.length() && (value.charAt(i) == '+' || value.charAt(i) == '-')) i++;
            boolean exponentDigits = false;
            while (i < value.length() && value.charAt(i) >= '0' && value.charAt(i) <= '9') {
                i++;
                exponentDigits = true;
            }
            if (!exponentDigits) throw new NumberFormatException("width");
        }
        if (i != value.length()) throw new NumberFormatException("width");
        return Float.parseFloat(value);
    }

    private static boolean oracleBlurOn(String rawBlur) {
        if (rawBlur == null) return false;
        String blur = asciiTrim(rawBlur);
        return asciiEquals(blur, "true") || asciiEquals(blur, "on");
    }

    private static boolean asciiEquals(String value, String canonical) {
        if (value.length() != canonical.length()) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= 'A' && c <= 'Z') c = (char) (c + ('a' - 'A'));
            if (c != canonical.charAt(i)) return false;
        }
        return true;
    }

    // ---- generated spellings against the oracle ----

    @Test
    void widthIndexSpellingsAgreeWithCopyingOracle() {
        String[] indices = {
            "", "65", "065", "00065", "66", "0", "255", "256", "999",
            "+65", "-65", " 65", "65 ", "6 5", "6a", "a65",
            "2147483647", "2147483648", "99999999999999999999999",
            "\uFF16\uFF15", "65\u0001"
        };
        for (String index : indices) {
            Properties properties = new Properties();
            properties.setProperty("width." + index, "3");
            assertEquals(oracleWidth(index, "3"), advance(metrics(properties), 65),
                    "width." + index);
        }
    }

    @Test
    void widthValueSpellingsAgreeWithCopyingOracle() {
        String[] cores = {
            "3", "3.4", "3.5", ".5", "5.", "3e0", "3E+1", "1e-1", "0", "0.4",
            "64", "64.4", "65", "-1", "+3", "3f", "wide", "", ".", "3.4.5",
            "1e999", "1e", "3 4", "0x1.0p1"
        };
        int checked = 0;
        for (String core : cores) {
            for (String left : PADS) {
                for (String right : PADS) {
                    String value = left + core + right;
                    Properties properties = new Properties();
                    properties.setProperty("width.65", value);
                    assertEquals(oracleWidth("65", value), advance(metrics(properties), 65),
                            "width.65=[" + value + "]");
                    checked++;
                }
            }
        }
        assertEquals(cores.length * PADS.length * PADS.length, checked);
    }

    @Test
    void blurSpellingsAgreeWithCopyingOracle() {
        String[] cores = {
            "true", "TRUE", "True", "on", "ON", "false", "FALSE", "off", "OFF",
            "maybe", "fal\u017Fe", "tru\u0113", "", "truex", "x"
        };
        int checked = 0;
        for (String core : cores) {
            for (String left : PADS) {
                for (String right : PADS) {
                    String value = left + core + right;
                    Properties properties = new Properties();
                    properties.setProperty("blur", value);
                    assertEquals(oracleBlurOn(value), metrics(properties).linear(),
                            "blur=[" + value + "]");
                    checked++;
                }
            }
        }
        assertEquals(cores.length * PADS.length * PADS.length, checked);
    }

    @Test
    void pinnedSpellingsStillApply() {
        Properties properties = new Properties();
        properties.setProperty("WIDTH.065", " 3 ");
        properties.setProperty("BLUR", "\tTRUE ");
        PackFont.Metrics metrics = metrics(properties);
        assertEquals(3, advance(metrics, 65));
        assertEquals(true, metrics.linear());
    }
}
