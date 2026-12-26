package org.soutalab.facet.shader.shaderpack.option.values;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.shaderpack.OptionalBoolean;
import org.soutalab.facet.shader.shaderpack.include.AbsolutePackPath;
import org.soutalab.facet.shader.shaderpack.option.BooleanOption;
import org.soutalab.facet.shader.shaderpack.option.OptionLocation;
import org.soutalab.facet.shader.shaderpack.option.OptionSet;
import org.soutalab.facet.shader.shaderpack.option.OptionType;
import org.soutalab.facet.shader.shaderpack.option.StringOption;

/**
 * The mutable option-values table stored its constructor arguments
 * unchecked, unlike its immutable sibling: a null option set or value
 * table died unnamed inside {@code addAll}, and with an empty option
 * set a null value table was swallowed silently, installing an entry
 * whose tables did not match what the caller handed in. Both
 * constructors and {@code addAll} now refuse each null by name.
 */
class MutableOptionValuesFrozenEntryContractTest {

    private static OptionSet options() {
        OptionSet.Builder builder = OptionSet.builder();
        OptionLocation location =
                new OptionLocation(AbsolutePackPath.fromAbsolutePath("/option-values-test"), 0);
        builder.addBooleanOption(location, new BooleanOption(OptionType.DEFINE, "BLOOM", null, false));
        builder.addStringOption(location,
                StringOption.create(OptionType.DEFINE, "QUALITY", "[LOW HIGH]", "LOW"));
        return builder.build();
    }

    @Test
    void nullOptionsRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new MutableOptionValues(null, Map.of()));
        assertEquals("options", e.getMessage());
        NullPointerException e2 = assertThrows(NullPointerException.class,
                () -> new MutableOptionValues(null, Map.of(), Map.of()));
        assertEquals("options", e2.getMessage());
    }

    @Test
    void nullValuesRefusedByNameEvenWithNoOptions() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new MutableOptionValues(OptionSet.builder().build(), null));
        assertEquals("values", e.getMessage());
    }

    @Test
    void nullBooleanValuesRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new MutableOptionValues(options(), null, Map.of()));
        assertEquals("booleanValues", e.getMessage());
    }

    @Test
    void nullStringValuesRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new MutableOptionValues(options(), Map.of(), null));
        assertEquals("stringValues", e.getMessage());
    }

    @Test
    void nullAddAllRefusedByNameAndLeavesStateAlone() {
        MutableOptionValues values = new MutableOptionValues(options(), Map.of("BLOOM", "true"));
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> values.addAll(null));
        assertEquals("values", e.getMessage());
        assertEquals(OptionalBoolean.TRUE, values.getBooleanValue("BLOOM"));
        assertEquals(1, values.getOptionsChanged());
    }

    @Test
    void validEntryReadsAsBefore() {
        OptionSet options = options();
        MutableOptionValues values = new MutableOptionValues(options,
                Map.of("BLOOM", "true", "QUALITY", "HIGH"));
        assertSame(options, values.getOptionSet());
        assertEquals(OptionalBoolean.TRUE, values.getBooleanValue("BLOOM"));
        assertEquals(OptionalBoolean.DEFAULT, values.getBooleanValue("UNKNOWN"));
        assertEquals(Optional.of("HIGH"), values.getStringValue("QUALITY"));
        assertEquals(Optional.empty(), values.getStringValue("UNKNOWN"));
        assertEquals(2, values.getOptionsChanged());
        assertEquals(2, values.toImmutable().getOptionsChanged());
        assertEquals(2, values.mutableCopy().getOptionsChanged());
    }
}
