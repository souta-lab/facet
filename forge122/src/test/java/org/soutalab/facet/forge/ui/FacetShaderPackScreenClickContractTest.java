package org.soutalab.facet.forge.ui;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.shaderpack.option.OptionType;
import org.soutalab.facet.shader.shaderpack.option.StringOption;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Click contract for pack config option rows (issue #4069): left-click
 * steps forward (+1), right-click steps backward (-1, the house
 * CycleOption convention), and shift-click with either button resets
 * (0) to the pack default. The reset writes the default into the pending
 * map explicitly - dropping the entry would show the applied value,
 * because the pending view falls back to applied - except when the row
 * already shows the default with no pending entry, where writing one
 * would only mark the row changed for nothing.
 */
class FacetShaderPackScreenClickContractTest {

    @Test
    void clickDeltaMapsButtonsAndShift() {
        assertEquals(1, FacetShaderPackScreen.clickDelta(0, false), "left-click steps forward");
        assertEquals(-1, FacetShaderPackScreen.clickDelta(1, false), "right-click steps backward");
        assertEquals(0, FacetShaderPackScreen.clickDelta(0, true), "shift-left resets");
        assertEquals(0, FacetShaderPackScreen.clickDelta(1, true), "shift-right resets");
    }

    @Test
    void booleanRowTogglesEitherWayAndResetsToDefault() {
        Map<String, String> pending = new HashMap<>();

        FacetShaderPackScreen.clickBooleanOption(pending, "SHADOWS", true, true, -1);
        assertEquals(Map.of("SHADOWS", "false"), pending,
                "right-click toggles a boolean, same as left (two values)");

        FacetShaderPackScreen.clickBooleanOption(pending, "SHADOWS", false, true, 0);
        assertEquals(Map.of("SHADOWS", "true"), pending,
                "shift-click writes the default back explicitly");

        Map<String, String> untouched = new HashMap<>();
        FacetShaderPackScreen.clickBooleanOption(untouched, "SHADOWS", true, true, 0);
        assertTrue(untouched.isEmpty(),
                "resetting a row already at its default with no pending entry writes nothing");

        // Applied override in force, nothing pending: the row shows false,
        // the default is true, so the reset must write or it is invisible.
        Map<String, String> appliedOverride = new HashMap<>();
        FacetShaderPackScreen.clickBooleanOption(appliedOverride, "SHADOWS", false, true, 0);
        assertEquals(Map.of("SHADOWS", "true"), appliedOverride);
    }

    @Test
    void stringRowCyclesBothWaysWithWrapAndResetsToDefault() {
        List<String> allowed = List.of("LOW", "MEDIUM", "HIGH");
        Map<String, String> pending = new HashMap<>();

        FacetShaderPackScreen.clickStringOption(pending, "QUALITY", "MEDIUM", "LOW", allowed, null, -1);
        assertEquals(Map.of("QUALITY", "LOW"), pending, "right-click cycles to the previous value");

        FacetShaderPackScreen.clickStringOption(pending, "QUALITY", "LOW", "LOW", allowed, null, -1);
        assertEquals(Map.of("QUALITY", "HIGH"), pending, "previous wraps first -> last");

        FacetShaderPackScreen.clickStringOption(pending, "QUALITY", "HIGH", "LOW", allowed, null, 1);
        assertEquals(Map.of("QUALITY", "LOW"), pending, "next wraps last -> first, as before");

        FacetShaderPackScreen.clickStringOption(pending, "QUALITY", "HIGH", "LOW", allowed, null, 0);
        assertEquals(Map.of("QUALITY", "LOW"), pending, "shift-click resets to the default");

        FacetShaderPackScreen.clickStringOption(pending, "QUALITY", "STALE", "LOW", allowed, null, -1);
        assertEquals(Map.of("QUALITY", "HIGH"), pending,
                "a current value outside the allowed list steps back onto the last value");
        FacetShaderPackScreen.clickStringOption(pending, "QUALITY", "STALE", "LOW", allowed, null, 1);
        assertEquals(Map.of("QUALITY", "LOW"), pending,
                "a current value outside the allowed list steps forward onto the first, as before");

        Map<String, String> untouched = new HashMap<>();
        FacetShaderPackScreen.clickStringOption(untouched, "QUALITY", "LOW", "LOW", allowed, null, 0);
        assertTrue(untouched.isEmpty(),
                "resetting a row already at its default with no pending entry writes nothing");
    }

    @Test
    void sliderRowStepsDownAndResetsToDefault() {
        StringOption option = StringOption.create(OptionType.CONST, "CLOUD_QUALITY",
                "[0.0 2.0 0.25] quality", "0.5");
        StringOption.SliderRange range = option.sliderRange().orElseThrow(
                () -> new AssertionError("a [min max step] bracket must read as a slider range"));
        Map<String, String> pending = new HashMap<>();

        FacetShaderPackScreen.clickStringOption(
                pending, "CLOUD_QUALITY", "0.0", "0.5", option.getAllowedValues(), range, -1);
        assertEquals(Map.of("CLOUD_QUALITY", "2.0"), pending,
                "slider right-click steps down, wrapping min -> max");

        FacetShaderPackScreen.clickStringOption(
                pending, "CLOUD_QUALITY", "2.0", "0.5", option.getAllowedValues(), range, 0);
        assertEquals(Map.of("CLOUD_QUALITY", "0.5"), pending,
                "slider shift-click resets to the pack default, not the range minimum");
    }
}
