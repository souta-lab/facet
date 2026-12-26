package org.soutalab.facet.shader.shaderpack.option.menu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.shaderpack.ShaderProperties;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.option.OptionSet;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;
import org.soutalab.facet.shader.shaderpack.option.values.MutableOptionValues;

import com.google.common.collect.ImmutableList;

/**
 * An option menu element freezes its option id and applied values
 * unchecked: a null id or applied-values table only surfaced as an
 * unnamed NullPointerException when the screen first drew the row, and
 * a null properties table died unnamed on the slider lookup, though
 * the menu factory always supplies all three. Each null is refused by
 * name where the element freezes; a real element and a null container
 * (standalone elements are built without one) stay legal.
 */
class OptionMenuOptionElementFrozenEntryContractTest {

    private static ShaderProperties shaderProperties() {
        IncludeGraph graph = new IncludeGraph(Path.of("/option-element-test"), ImmutableList.of());
        ShaderPackOptions options = new ShaderPackOptions(graph, Map.of());
        return new ShaderProperties("", options, List.of(), () -> false);
    }

    private static MutableOptionValues applied() {
        return new MutableOptionValues(OptionSet.builder().build(), Map.of());
    }

    @Test
    void nullElementStringRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new OptionMenuOptionElement(null, null, shaderProperties(), applied()) {});
        assertTrue(e.getMessage().contains("elementString"), e.getMessage());
    }

    @Test
    void nullShaderPropertiesRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new OptionMenuOptionElement("BLOOM", null, null, applied()) {});
        assertTrue(e.getMessage().contains("shaderProperties"), e.getMessage());
    }

    @Test
    void nullPackAppliedValuesRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new OptionMenuOptionElement("BLOOM", null, shaderProperties(), null) {});
        assertTrue(e.getMessage().contains("packAppliedValues"), e.getMessage());
    }

    @Test
    void realElementAndNullContainerStayLegal() {
        MutableOptionValues applied = applied();
        OptionMenuOptionElement element =
                new OptionMenuOptionElement("BLOOM", null, shaderProperties(), applied) {};
        assertEquals("BLOOM", element.optionId);
        assertNull(element.container);
        assertFalse(element.slider);
        assertSame(applied, element.getAppliedOptionValues());
    }
}
