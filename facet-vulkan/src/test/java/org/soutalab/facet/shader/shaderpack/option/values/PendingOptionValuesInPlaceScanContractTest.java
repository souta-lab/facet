package org.soutalab.facet.shader.shaderpack.option.values;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.shaderpack.OptionalBoolean;
import org.soutalab.facet.shader.shaderpack.include.AbsolutePackPath;
import org.soutalab.facet.shader.shaderpack.option.BooleanOption;
import org.soutalab.facet.shader.shaderpack.option.OptionLocation;
import org.soutalab.facet.shader.shaderpack.option.OptionSet;
import org.soutalab.facet.shader.shaderpack.option.OptionType;

/**
 * The pending view is asked for each option row's boolean value once per
 * frame, and recognising a pending spelling used to ASCII-trim a copy of
 * the value first. The spelling is now recognised on its bounds in the
 * value as stored; every ruling is the pre-change copying one's: any-case
 * {@code true}/{@code false} and {@code 1}/{@code 0} with ASCII-whitespace
 * padding apply, control or Unicode padding and anything else reset the
 * option to its default.
 */
class PendingOptionValuesInPlaceScanContractTest {

    private static OptionSet options() {
        OptionSet.Builder builder = OptionSet.builder();
        OptionLocation location =
                new OptionLocation(AbsolutePackPath.fromAbsolutePath("/pending-in-place-test"), 0);
        // SHADOWS defaults on, BLOOM defaults off, so each spelling moves one of them.
        builder.addBooleanOption(location, new BooleanOption(OptionType.DEFINE, "SHADOWS", null, true));
        builder.addBooleanOption(location, new BooleanOption(OptionType.DEFINE, "BLOOM", null, false));
        return builder.build();
    }

    private static PendingOptionValues pending(String name, String value) {
        return new PendingOptionValues(
                new MutableOptionValues(options(), Map.of()).toImmutable(), Map.of(name, value));
    }

    /** The pre-change copying recognition, as oracle. */
    private static OptionalBoolean oracle(String value, boolean defaultValue) {
        String token = asciiTrim(value);
        boolean actual;
        if (equalsAsciiIgnoreCase(token, "true") || token.equals("1")) {
            actual = true;
        } else if (equalsAsciiIgnoreCase(token, "false") || token.equals("0")) {
            actual = false;
        } else {
            actual = defaultValue;
        }
        if (actual == defaultValue) {
            return OptionalBoolean.DEFAULT;
        }
        return actual ? OptionalBoolean.TRUE : OptionalBoolean.FALSE;
    }

    private static boolean equalsAsciiIgnoreCase(String token, String ascii) {
        if (token.length() != ascii.length()) {
            return false;
        }
        for (int i = 0; i < ascii.length(); i++) {
            char c = token.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                c = (char) (c + ('a' - 'A'));
            }
            if (c != ascii.charAt(i)) {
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
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000b'
                || c == '\f' || c == '\r';
    }

    private static void check(String value) {
        assertEquals(oracle(value, false), pending("BLOOM", value).getBooleanValue("BLOOM"),
                () -> "BLOOM <" + value + ">");
        assertEquals(oracle(value, true), pending("SHADOWS", value).getBooleanValue("SHADOWS"),
                () -> "SHADOWS <" + value + ">");
    }

    @Test
    void pinnedSpellings() {
        check("true");
        check("TRUE");
        check(" True ");
        check("\tFalse\r\n");
        check("1");
        check(" 0 ");
        check("");
        check("   ");
        check("maybe");
        check("truex");
        check("xtrue");
        check("10");
        check("-1");
    }

    @Test
    void controlAndUnicodePaddingStaysPartOfTheToken() {
        check("\u001ctrue");
        check("true\u001f");
        check("\u0001false");
        check("\u2003true");
        check("false\u00a0");
        check("\u017ftrue");
        check("tr\u017fe");
    }

    @Test
    void generatedSpellingsMatchTheCopyingOracle() {
        String[] pads = {"", " ", "\t", "\n", "\u000b", "\f", "\r", " \t ", "\u001c", "\u2003", " \u001c"};
        String[] cores = {"true", "True", "TRUE", "tRuE", "false", "False", "FALSE", "fAlSe",
                "1", "0", "2", "", "tru", "truee", "fals", "falsee", "yes", "no", "on", "off"};
        int checked = 0;
        for (String before : pads) {
            for (String core : cores) {
                for (String after : pads) {
                    check(before + core + after);
                    checked++;
                }
            }
        }
        assertEquals(2420, checked);
    }
}
