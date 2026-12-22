package org.soutalab.facet.shader.shaderpack.option;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.shaderpack.include.AbsolutePackPath;
import org.soutalab.facet.shader.shaderpack.option.menu.OptionMenuProfileElement;
import org.soutalab.facet.shader.shaderpack.option.values.MutableOptionValues;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Right-click-previous / shift-click-reset contract for the pack config
 * screen (issue #4069): a slider steps down through its [min max step]
 * range wrapping min -> max, mirroring {@code nextValue}'s max -> min
 * wrap and the house CycleOption floorMod cycle, and resetting a profile
 * row writes the pack defaults for exactly the options that profile set
 * constrains into the pending map. The defaults are written explicitly:
 * dropping the pending entries would fall back to the applied values in
 * the pending view, so the reset would be invisible until Apply.
 */
class ShaderPackOptionClickContractTest {

    @Test
    void sliderPrevValueStepsDownAndWrapsMinToMax() {
        StringOption option = StringOption.create(OptionType.CONST, "CLOUD_QUALITY",
                "[0.0 2.0 0.25] quality", "0.5");
        StringOption.SliderRange range = option.sliderRange().orElseThrow(
                () -> new AssertionError("a [min max step] bracket must read as a slider range"));

        assertEquals("0.25", range.prevValue("0.5"));
        assertEquals("1.75", range.prevValue("2.0"));
        assertEquals("2.0", range.prevValue("0.0"),
                "stepping below the minimum wraps to the maximum, mirroring nextValue");
        assertEquals("0.5", range.nextValue(range.prevValue("0.5")),
                "next after previous returns to the starting value");
        assertEquals("0.5", range.prevValue(range.nextValue("0.5")),
                "previous after next returns to the starting value");
    }

    @Test
    void sliderPrevValueHandlesIntegerBracketsAndOutOfRangeCurrents() {
        StringOption integers = StringOption.create(OptionType.CONST, "RENDER_DISTANCE",
                "[0 100 5]", "50");
        StringOption.SliderRange range = integers.sliderRange().orElseThrow(
                () -> new AssertionError("an integer [min max step] bracket must read as a range"));

        assertEquals("45", range.prevValue("50"));
        assertEquals("100", range.prevValue("0"), "integer sliders wrap min -> max too");
        assertEquals("100", range.prevValue("not-a-number"),
                "an unparseable current value is treated as the minimum, so stepping down wraps");
        assertEquals("100", range.prevValue("105"),
                "a current value above the maximum steps down onto the maximum, never past it");
    }

    @Test
    void resettingAProfileWritesDefaultsForItsConstrainedOptionsOnly() {
        OptionSet.Builder builder = OptionSet.builder();
        OptionLocation location =
                new OptionLocation(AbsolutePackPath.fromAbsolutePath("/rightclick-test"), 0);
        builder.addBooleanOption(location,
                new BooleanOption(OptionType.DEFINE, "SHADOWS", null, true));
        builder.addStringOption(location,
                StringOption.create(OptionType.DEFINE, "QUALITY", "[LOW HIGH]", "LOW"));
        builder.addStringOption(location,
                StringOption.create(OptionType.DEFINE, "MANUAL", "[A B]", "A"));
        OptionSet options = builder.build();

        Profile high = new Profile.Builder("High")
                .option("QUALITY", "HIGH")
                .option("SHADOWS", "false")
                .option("NOT_AN_OPTION", "1")
                .build();
        LinkedHashMap<String, Profile> profiles = new LinkedHashMap<>();
        profiles.put(high.name, high);
        OptionMenuProfileElement element = new OptionMenuProfileElement(
                new ProfileSet(profiles), options, new MutableOptionValues(options, Map.of()));

        Map<String, String> pending = new HashMap<>();
        pending.put("QUALITY", "HIGH");
        pending.put("MANUAL", "B"); // not constrained by this profile set: a manual edit

        element.resetToDefaults(pending);

        assertEquals(Map.of("QUALITY", "LOW", "SHADOWS", "true", "MANUAL", "B"), pending,
                "constrained options reset to their pack defaults (written, not dropped),"
                        + " manual edits outside the set survive, unknown names are not carried");
    }
}
