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
 * Boolean option values are read by scanning the ASCII-trimmed bounds in
 * place instead of cutting the token out with substring. The rulings are
 * unchanged: any ASCII case, the 1/0 spellings, ASCII-whitespace pads
 * stripped, control/non-breaking pads kept (so the value stays invalid),
 * and no Unicode case fold (long-s never spells the s in false).
 */
class MutableOptionValuesInPlaceScanContractTest {

    private static OptionSet options() {
        OptionSet.Builder builder = OptionSet.builder();
        OptionLocation location =
                new OptionLocation(AbsolutePackPath.fromAbsolutePath("/option-values-scan-test"), 0);
        // BLOOM defaults off and SHADOWS defaults on, so the pair of
        // stored values distinguishes true, false and invalid/default.
        builder.addBooleanOption(location, new BooleanOption(OptionType.DEFINE, "BLOOM", null, false));
        builder.addBooleanOption(location, new BooleanOption(OptionType.DEFINE, "SHADOWS", null, true));
        return builder.build();
    }

    /** The pre-change copying form: trim to a token, then compare it. */
    private static OptionalBoolean oracle(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isAsciiWhitespace(value.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
            end--;
        }
        String token = value.substring(start, end);
        if (equalsAsciiIgnoreCase(token, "false") || token.equals("0")) {
            return OptionalBoolean.FALSE;
        }
        if (equalsAsciiIgnoreCase(token, "true") || token.equals("1")) {
            return OptionalBoolean.TRUE;
        }
        return OptionalBoolean.DEFAULT;
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000b' || c == '\f' || c == '\r';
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

    private static void assertSpelling(OptionSet options, String value) {
        MutableOptionValues values = new MutableOptionValues(options,
                Map.of("BLOOM", value, "SHADOWS", value));
        OptionalBoolean expected = oracle(value);
        // An explicit value equal to the default is stored as no override.
        assertEquals(expected == OptionalBoolean.TRUE ? OptionalBoolean.TRUE : OptionalBoolean.DEFAULT,
                values.getBooleanValue("BLOOM"), () -> "BLOOM <" + value + ">");
        assertEquals(expected == OptionalBoolean.FALSE ? OptionalBoolean.FALSE : OptionalBoolean.DEFAULT,
                values.getBooleanValue("SHADOWS"), () -> "SHADOWS <" + value + ">");
    }

    @Test
    void pinnedSpellings() {
        OptionSet options = options();
        for (String value : new String[] {
                "true", "TRUE", "True", "tRuE", " true ", "\tTRUE\r\n",
                "false", "FALSE", "False", " fAlSe\t",
                "1", " 1 ", "0", "\u000b0\f",
                "", " ", "maybe", "yes", "no", "2", "-1", "00", "01", "+1",
                "tru", "truee", "fals", "falsee", "true false",
                "\u0001true", "true\u001f", "\u00a0true", "fa\u017fse",
                "\u212atrue", "t rue", "1.0", "0x1"}) {
            assertSpelling(options, value);
        }
    }

    @Test
    void generatedSpellingsMatchTheCopyingOracle() {
        OptionSet options = options();
        String[] pads = {"", " ", "\t", "\n", "\u000b", "\f", "\r", "  \t ",
                "\u0001", "\u001f", "\u00a0", " \u0001", "\u0001 "};
        String[] cores = {"true", "TRUE", "True", "tRUE", "false", "FALSE", "False",
                "0", "1", "00", "01", "2", "-0", "", "tru", "truex", "falsx",
                "fa\u017fse", "yes", "on", "off"};
        int checked = 0;
        for (String left : pads) {
            for (String core : cores) {
                for (String right : pads) {
                    assertSpelling(options, left + core + right);
                    checked++;
                }
            }
        }
        assertEquals(pads.length * cores.length * pads.length, checked);
    }
}
