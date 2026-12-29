package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;

import com.google.common.collect.ImmutableList;

/**
 * {@code skipAllRendering} (#2744) slice 1 parsed and carried the
 * directive but warned, through the inert-directives path, that gbuffer
 * rendering was not skipped yet. The honouring slice (slice 2) removed
 * that warning: the executor now suppresses the gbuffer draw windows
 * and the hand window, so {@code true} no longer reads as applied while
 * doing nothing. The parse itself is unchanged - the value still lands
 * on the properties in every accepted form, and {@code false} still
 * requests exactly the full-rendering behaviour.
 */
class ShaderPropertiesSkipAllRenderingHonouredContractTest {

    private static ShaderProperties properties(Path tempDir, String contents) {
        IncludeGraph graph = new IncludeGraph(tempDir, ImmutableList.of());
        return new ShaderProperties(contents, new ShaderPackOptions(graph, Map.of()), List.of(), () -> true);
    }

    @Test
    void skipAllRenderingTrueParsesWithoutInertWarning(@TempDir Path tempDir) {
        assertTrue(properties(tempDir, "skipAllRendering=true\n").getInertDirectives().isEmpty(),
                "true is honoured now, so no inert warning remains");
        assertTrue(properties(tempDir, "skipAllRendering=1\n").getInertDirectives().isEmpty());
        assertEquals(OptionalBoolean.TRUE,
                properties(tempDir, "skipAllRendering=true\n").getSkipAllRendering(),
                "the parsed value still lands, exactly as slice 1 left it");
        assertTrue(properties(tempDir, "skipAllRendering=true\n").getUnknownKeys().isEmpty(),
                "the key stays claimed, not unknown");
    }

    @Test
    void satisfiedAndGarbledFormsStaySilent(@TempDir Path tempDir) {
        assertTrue(properties(tempDir, "skipAllRendering=false\n").getInertDirectives().isEmpty(),
                "false requests the current full-rendering state");
        assertTrue(properties(tempDir, "skipAllRendering=0\n").getInertDirectives().isEmpty());
        assertEquals(OptionalBoolean.FALSE,
                properties(tempDir, "skipAllRendering=false\n").getSkipAllRendering());
        assertTrue(properties(tempDir, "").getInertDirectives().isEmpty());
        assertTrue(properties(tempDir, "skipAllRendering=maybe\n").getInertDirectives().isEmpty(),
                "garbled value already warns in the boolean handler");
        assertEquals(OptionalBoolean.DEFAULT,
                properties(tempDir, "skipAllRendering=maybe\n").getSkipAllRendering(),
                "garbled value leaves the field unset");
    }

    @Test
    void directiveStrippedByInactiveConditionStaysUnset(@TempDir Path tempDir) {
        ShaderProperties properties = properties(tempDir, """
                #if 0
                skipAllRendering=true
                #endif
                """);
        assertTrue(properties.getInertDirectives().isEmpty());
        assertEquals(OptionalBoolean.DEFAULT, properties.getSkipAllRendering());
    }
}
