package org.soutalab.facet.shader.shaderpack.option.menu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.shaderpack.ShaderProperties;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.option.BooleanOption;
import org.soutalab.facet.shader.shaderpack.option.OptionSet;
import org.soutalab.facet.shader.shaderpack.option.OptionType;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;
import org.soutalab.facet.shader.shaderpack.option.StringOption;
import org.soutalab.facet.shader.shaderpack.option.values.MutableOptionValues;

import com.google.common.collect.ImmutableList;

/**
 * The boolean/string menu elements froze their option unchecked: the
 * screen dereferences it unconditionally when it draws or clicks the
 * row, so a null only surfaced as an unnamed NullPointerException at
 * draw time, though the menu factory only builds these elements from
 * a merged option whose own option is already refused null. Each null
 * is refused by name where the element freezes; real elements stay
 * legal.
 */
class OptionMenuTypedOptionElementFrozenEntryContractTest {

    private static ShaderProperties shaderProperties() {
        IncludeGraph graph = new IncludeGraph(Path.of("/typed-option-element-test"), ImmutableList.of());
        ShaderPackOptions options = new ShaderPackOptions(graph, Map.of());
        return new ShaderProperties("", options, List.of(), () -> false);
    }

    private static MutableOptionValues applied() {
        return new MutableOptionValues(OptionSet.builder().build(), Map.of());
    }

    @Test
    void nullBooleanOptionRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new OptionMenuBooleanOptionElement("BLOOM", null, shaderProperties(), applied(), null));
        assertTrue(e.getMessage().contains("option"), e.getMessage());
    }

    @Test
    void nullStringOptionRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new OptionMenuStringOptionElement("QUALITY", null, shaderProperties(), applied(), null));
        assertTrue(e.getMessage().contains("option"), e.getMessage());
    }

    @Test
    void realElementsStayLegal() {
        BooleanOption bool = new BooleanOption(OptionType.DEFINE, "BLOOM", null, true);
        OptionMenuBooleanOptionElement boolElement =
                new OptionMenuBooleanOptionElement("BLOOM", null, shaderProperties(), applied(), bool);
        assertSame(bool, boolElement.option);
        assertEquals("BLOOM", boolElement.optionId);

        StringOption string = StringOption.create(OptionType.DEFINE, "QUALITY", "[LOW HIGH]", "LOW");
        OptionMenuStringOptionElement stringElement =
                new OptionMenuStringOptionElement("QUALITY", null, shaderProperties(), applied(), string);
        assertSame(string, stringElement.option);
        assertEquals("QUALITY", stringElement.optionId);
    }
}
