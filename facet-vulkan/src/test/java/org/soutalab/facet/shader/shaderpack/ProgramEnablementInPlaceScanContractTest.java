package org.soutalab.facet.shader.shaderpack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.shaderpack.option.OptionSet;
import org.soutalab.facet.shader.shaderpack.option.values.ImmutableOptionValues;
import org.soutalab.facet.shader.shaderpack.option.values.MutableOptionValues;
import org.soutalab.facet.shader.shaderpack.option.values.OptionValues;

import java.util.Map;
import java.util.Optional;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A padded {@code program.<dim>/<name>.enabled} gate is read on its
 * ASCII-trimmed bounds in place instead of through a trimmed copy:
 * ASCII pads land exactly as the unpadded gate, while a control or
 * Unicode pad is not a separator, stays in the gate, and keeps it
 * malformed and off.
 */
class ProgramEnablementInPlaceScanContractTest {

    private static OptionValues values() {
        OptionSet empty = OptionSet.builder().build();
        Map<String, Boolean> booleans = Map.of("FXAA", true, "RETRO_FILTER", false);
        Map<String, String> strings = Map.of("QUALITY", "2", "PADDED", " 1 ");
        return new OptionValues() {
            @Override
            public OptionalBoolean getBooleanValue(String name) {
                Boolean value = booleans.get(name);
                return value == null ? OptionalBoolean.DEFAULT
                        : value ? OptionalBoolean.TRUE : OptionalBoolean.FALSE;
            }

            @Override
            public Optional<String> getStringValue(String name) {
                return Optional.ofNullable(strings.get(name));
            }

            @Override
            public int getOptionsChanged() {
                return 0;
            }

            @Override
            public MutableOptionValues mutableCopy() {
                throw new UnsupportedOperationException();
            }

            @Override
            public ImmutableOptionValues toImmutable() {
                throw new UnsupportedOperationException();
            }

            @Override
            public OptionSet getOptionSet() {
                return empty;
            }
        };
    }

    @Test
    void asciiPaddedGatesLandAsWritten() {
        OptionValues values = values();
        assertTrue(ProgramEnablement.evaluate("  true  ", values));
        assertTrue(ProgramEnablement.evaluate("\tTRUE\r\n", values));
        assertFalse(ProgramEnablement.evaluate(" false ", values));
        assertFalse(ProgramEnablement.evaluate("\u000bFaLsE\f", values));
        assertTrue(ProgramEnablement.evaluate("   ", values));
        assertTrue(ProgramEnablement.evaluate("", values));
        assertTrue(ProgramEnablement.evaluate(" FXAA && !RETRO_FILTER ", values));
        assertTrue(ProgramEnablement.evaluate("\tQUALITY == 2 ", values));
        assertTrue(ProgramEnablement.evaluate(" QUALITY==2.0f ", values));
        assertTrue(ProgramEnablement.evaluate(" (QUALITY) == 2 ", values));
        assertTrue(ProgramEnablement.evaluate(" defined(FXAA) ", values));
        assertFalse(ProgramEnablement.evaluate(" FXAA == ", values));
        assertFalse(ProgramEnablement.evaluate(" ! ", values));
        assertFalse(ProgramEnablement.evaluate(" QUALITY == 1e+ ", values));
        assertFalse(ProgramEnablement.evaluate(" NOPE ", values));
    }

    @Test
    void controlAndUnicodePadsKeepTheGateOff() {
        OptionValues values = values();
        assertFalse(ProgramEnablement.evaluate("\u0001true", values));
        assertFalse(ProgramEnablement.evaluate("true\u0001", values));
        assertFalse(ProgramEnablement.evaluate("\u2003true\u2003", values));
        assertFalse(ProgramEnablement.evaluate("\u2003", values));
        assertFalse(ProgramEnablement.evaluate("\u001cFXAA", values));
        assertFalse(ProgramEnablement.evaluate(" FXAA\u2003", values));
        // A long-s spelling is not the literal, padded or not.
        assertFalse(ProgramEnablement.evaluate(" fal\u017fe ", values));
    }

    /** The pre-change reading: evaluate the ASCII-trimmed copy. */
    private static String asciiTrimOracle(String value) {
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
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0x0b || c == '\f';
    }

    @Test
    void paddedGatesMatchTheTrimmedCopyOracle() {
        OptionValues values = values();
        String[] gates = {
                "true", "TRUE", "false", "FaLsE", "", "FXAA", "!FXAA",
                "FXAA && !RETRO_FILTER", "FXAA || RETRO_FILTER",
                "QUALITY == 2", "QUALITY==2.0f", "QUALITY > 1e0",
                "(QUALITY) == 2", "defined(FXAA)", "defined FXAA",
                "-QUALITY == -2", "QUALITY == ", "!", "QUALITY == 1e+",
                "NOPE", "QUALITY !=", "FXAA |", "fal\u017fe", "QUALITY == 2 garbage",
        };
        String[] pads = {"", " ", "  ", "\t", "\r\n", "\u000b", "\f", "\u0001", "\u2003", " \u2003", "\u2003 "};
        Random random = new Random(0x1822_354L);
        for (int i = 0; i < 800; i++) {
            String gate = pads[random.nextInt(pads.length)]
                    + gates[random.nextInt(gates.length)]
                    + pads[random.nextInt(pads.length)];
            assertEquals(
                    ProgramEnablement.evaluate(asciiTrimOracle(gate), values),
                    ProgramEnablement.evaluate(gate, values),
                    () -> "gate [" + gate + "]");
        }
    }
}
