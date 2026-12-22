package org.soutalab.facet.shader.shaderpack.option.values;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.shaderpack.OptionalBoolean;
import org.soutalab.facet.shader.shaderpack.include.AbsolutePackPath;
import org.soutalab.facet.shader.shaderpack.option.BooleanOption;
import org.soutalab.facet.shader.shaderpack.option.OptionLocation;
import org.soutalab.facet.shader.shaderpack.option.OptionSet;
import org.soutalab.facet.shader.shaderpack.option.OptionType;

/**
 * MutableOptionValues.addAll and PendingOptionValues.getBooleanValue read
 * a boolean option token with String.trim, which strips every control at
 * or below space, so a config or pending value padded with an FS-GS-RS-US
 * or other control landed as the canonical true/false/1/0 instead of
 * resetting to the default. ProfileSet's profile boolean strip beside
 * them is ASCII only, and an em-space pad already reset. Canonical,
 * ASCII-padded and em-space-padded values are unchanged, and the pending
 * view still matches what addAll applies.
 */
class OptionValuesBooleanControlPadContractTest {

    private static OptionSet options() {
        OptionSet.Builder builder = OptionSet.builder();
        OptionLocation location =
                new OptionLocation(AbsolutePackPath.fromAbsolutePath("/option-values-test"), 0);
        // SHADOWS defaults on, BLOOM defaults off, so each spelling moves one of them.
        builder.addBooleanOption(location, new BooleanOption(OptionType.DEFINE, "SHADOWS", null, true));
        builder.addBooleanOption(location, new BooleanOption(OptionType.DEFINE, "BLOOM", null, false));
        return builder.build();
    }

    private static void assertDefaults(OptionValues values) {
        assertFalse(values.getBooleanValueOrDefault("BLOOM"));
        assertTrue(values.getBooleanValueOrDefault("SHADOWS"));
        assertEquals(OptionalBoolean.DEFAULT, values.getBooleanValue("BLOOM"));
        assertEquals(OptionalBoolean.DEFAULT, values.getBooleanValue("SHADOWS"));
    }

    private static void assertApplied(OptionValues values) {
        assertTrue(values.getBooleanValueOrDefault("BLOOM"));
        assertFalse(values.getBooleanValueOrDefault("SHADOWS"));
        assertEquals(OptionalBoolean.TRUE, values.getBooleanValue("BLOOM"));
        assertEquals(OptionalBoolean.FALSE, values.getBooleanValue("SHADOWS"));
    }

    @Test
    void controlPaddedValuesResetToDefault() {
        Map<String, String> edits = Map.of("BLOOM", "\u001ctrue", "SHADOWS", "false\u001f");
        assertDefaults(new MutableOptionValues(options(), edits));
        OptionSet options = options();
        assertDefaults(new PendingOptionValues(
                new MutableOptionValues(options, Map.of()).toImmutable(), edits));
    }

    @Test
    void controlPaddedNumericValuesResetToDefault() {
        Map<String, String> edits = Map.of("BLOOM", "\u00011", "SHADOWS", "0\u0002");
        assertDefaults(new MutableOptionValues(options(), edits));
        OptionSet options = options();
        assertDefaults(new PendingOptionValues(
                new MutableOptionValues(options, Map.of()).toImmutable(), edits));
    }

    @Test
    void canonicalAndAsciiPaddedValuesUnchanged() {
        Map<String, String> canonical = Map.of("BLOOM", "true", "SHADOWS", "false");
        assertApplied(new MutableOptionValues(options(), canonical));
        Map<String, String> padded = Map.of("BLOOM", " \tTRUE\u000b\f", "SHADOWS", " False ");
        assertApplied(new MutableOptionValues(options(), padded));
        OptionSet options = options();
        assertApplied(new PendingOptionValues(
                new MutableOptionValues(options, Map.of()).toImmutable(), padded));
    }

    @Test
    void emSpacePaddedValuesStillReset() {
        Map<String, String> edits = Map.of("BLOOM", "\u2003true", "SHADOWS", "false\u2003");
        assertDefaults(new MutableOptionValues(options(), edits));
        OptionSet options = options();
        assertDefaults(new PendingOptionValues(
                new MutableOptionValues(options, Map.of()).toImmutable(), edits));
    }
}
