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
 * A {@code shaders.properties} key the parser claims but the engine cannot
 * honor used to read as applied while resolving to fixed pipeline state.
 * The inert set now warns per key - but only when the pack's explicit value
 * requests something other than what Facet does: {@code frustum.culling=true}
 * matches the always-culled engine and stays silent, while {@code
 * frustum.culling=false} asks for a cull bypass that does not exist. Keys an
 * inactive preprocessor {@code #if} strips never set the judged fields, so a
 * disabled declaration cannot false-warn.
 */
class ShaderPropertiesInertToggleContractTest {

    private static ShaderProperties properties(Path tempDir, String contents) {
        IncludeGraph graph = new IncludeGraph(tempDir, ImmutableList.of());
        return new ShaderProperties(contents, new ShaderPackOptions(graph, Map.of()), List.of(), () -> true);
    }

    @Test
    void unhonoredRequestsWarnWithTheirDeclaration(@TempDir Path tempDir) {
        ShaderProperties properties = properties(tempDir, """
                frustum.culling=false
                occlusion.culling=false
                supportsColorCorrection=false
                fallbackTex=1
                """);
        assertEquals(List.of(
                "frustum.culling=false",
                "occlusion.culling=false",
                "supportsColorCorrection=false",
                "fallbackTex=1"), properties.getInertDirectives());
    }

    @Test
    void requestsMatchingTheEngineStateStaySilent(@TempDir Path tempDir) {
        ShaderProperties properties = properties(tempDir, """
                frustum.culling=true
                occlusion.culling=true
                dynamicHandLight=false
                supportsColorCorrection=true
                """);
        assertTrue(properties.getInertDirectives().isEmpty(),
                "values matching what Facet already does are honored vacuously");
    }

    @Test
    void handLightDirectivesAreNoLongerInertOnAnyValue(@TempDir Path tempDir) {
        // #2761: GroupLighting's hand payload reads both directives, so no
        // explicit value of either key is inert any more.
        for (String contents : List.of(
                "dynamicHandLight=true\n", "dynamicHandLight=false\n",
                "oldHandLight=true\n", "oldHandLight=false\n",
                "dynamicHandLight=true\noldHandLight=false\n")) {
            assertTrue(properties(tempDir, contents).getInertDirectives().isEmpty(),
                    "hand-light directives must not warn as inert: " + contents);
        }
    }

    @Test
    void directiveStrippedByInactiveConditionDoesNotWarn(@TempDir Path tempDir) {
        // `frustum.culling=false` sits inside `#if 0`: it never reaches the
        // effective properties and never sets the field the check judges.
        ShaderProperties properties = properties(tempDir, """
                #if 0
                frustum.culling=false
                dynamicHandLight=true
                #endif
                """);
        assertTrue(properties.getInertDirectives().isEmpty());
    }

    @Test
    void inertKeysAreStillClaimedNotUnknown(@TempDir Path tempDir) {
        // The warn lives on its own list - the keys remain claimed directives
        // and must not also surface as unknown keys.
        ShaderProperties properties = properties(tempDir, """
                frustum.culling=false
                dynamicHandLight=true
                """);
        assertTrue(properties.getUnknownKeys().isEmpty());
    }

    @Test
    void emptyPropertiesHaveNoInertWarnings(@TempDir Path tempDir) {
        assertTrue(properties(tempDir, "").getInertDirectives().isEmpty());
        assertTrue(ShaderProperties.empty().getInertDirectives().isEmpty());
    }
}
