package org.soutalab.facet.shader.shaderpack.option;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code StringOption.sliderRange()} only builds a {@link StringOption.SliderRange}
 * its bracket checks already passed, but the record itself froze anything: a
 * directly built range with a NaN bound, an inverted span, a non-positive step
 * or negative decimals only surfaced later as a stuck or unnamed slider step.
 * The record now refuses those by name where it freezes, mirroring the
 * bracket checks; a valid range steps and formats exactly as before.
 */
class StringOptionSliderRangeFrozenEntryContractTest {

    @Test
    void validRangeStepsAndFormatsUnchanged() {
        StringOption.SliderRange range = new StringOption.SliderRange(0.0, 1.0, 0.25, 2, true);
        assertEquals("0.25", range.nextValue("0.0"));
        assertEquals("0.0", range.nextValue("1.0"));
        assertEquals("0.75", range.prevValue("1.0"));
        assertEquals("1.0", range.prevValue("0.0"));

        // The bracket producer's own range still builds and steps.
        StringOption option = StringOption.create(
                OptionType.DEFINE, "QUALITY", "Quality [0 10 1]", "5");
        StringOption.SliderRange fromBracket = option.sliderRange().orElseThrow();
        assertEquals("6", fromBracket.nextValue("5"));
        assertEquals("4", fromBracket.prevValue("5"));
    }

    @Test
    void nonFiniteOrInvertedRangeRefusedByName() {
        IllegalArgumentException nan = assertThrows(IllegalArgumentException.class,
                () -> new StringOption.SliderRange(Double.NaN, 1.0, 0.25, 2, true));
        assertTrue(nan.getMessage().contains("finite"), nan.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> new StringOption.SliderRange(0.0, Double.POSITIVE_INFINITY, 0.25, 2, true));
        assertThrows(IllegalArgumentException.class,
                () -> new StringOption.SliderRange(0.0, 1.0, Double.NaN, 2, true));

        IllegalArgumentException inverted = assertThrows(IllegalArgumentException.class,
                () -> new StringOption.SliderRange(1.0, 1.0, 0.25, 2, true));
        assertTrue(inverted.getMessage().contains("min"), inverted.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> new StringOption.SliderRange(2.0, 1.0, 0.25, 2, true));
    }

    @Test
    void badStepOrDecimalsRefusedByName() {
        IllegalArgumentException zeroStep = assertThrows(IllegalArgumentException.class,
                () -> new StringOption.SliderRange(0.0, 1.0, 0.0, 2, true));
        assertTrue(zeroStep.getMessage().contains("step"), zeroStep.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> new StringOption.SliderRange(0.0, 1.0, -0.25, 2, true));
        // A step wider than the whole range, and one so fine the bracket
        // check's 100_000-step cap would have refused it.
        assertThrows(IllegalArgumentException.class,
                () -> new StringOption.SliderRange(0.0, 1.0, 2.0, 2, true));
        assertThrows(IllegalArgumentException.class,
                () -> new StringOption.SliderRange(0.0, 1.0, 0.000001, 6, true));

        IllegalArgumentException decimals = assertThrows(IllegalArgumentException.class,
                () -> new StringOption.SliderRange(0.0, 1.0, 0.25, -1, true));
        assertTrue(decimals.getMessage().contains("decimals"), decimals.getMessage());
    }
}
