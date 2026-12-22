package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.common.collect.ImmutableList;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.option.OptionAnnotatedSource;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;

/**
 * The shadow depth settings carry a clear flag and clear colour that the
 * compiler reads into the {@code shadowtex} target specs, but no directive
 * could set them: {@code shadowtex0Clear} / {@code shadowtex0ClearColor}
 * (and the singular {@code shadowtexClear} / {@code shadowtexClearColor}
 * aliases for sampler 0, mirroring {@code shadowtexNearest}) were silently
 * ignored while the {@code shadowcolor} counterparts landed. The boolean
 * names are configurable options like the other shadow const names.
 */
class ShadowtexClearDirectiveContractTest {

    private static PackShadowDirectives feed(Path tempDir, String... programSources) {
        IncludeGraph graph = new IncludeGraph(tempDir, ImmutableList.of());
        ShaderProperties properties = new ShaderProperties("", new ShaderPackOptions(graph, Map.of()),
                List.of(), () -> false);
        PackShadowDirectives shadow = new PackShadowDirectives(properties);
        DispatchingDirectiveHolder holder = new DispatchingDirectiveHolder();
        shadow.acceptDirectives(holder);
        for (String source : programSources) {
            holder.processCommentDirectives(source);
            for (ConstDirectiveParser.ConstDirective directive : ConstDirectiveParser.findDirectives(source)) {
                holder.processDirective(directive);
            }
        }
        return shadow;
    }

    @Test
    void numberedClearAndClearColorLand(@TempDir Path dir) {
        PackShadowDirectives shadow = feed(dir,
                "const bool shadowtex0Clear = false;\n"
                        + "const vec4 shadowtex1ClearColor = vec4(0.25, 0.5, 0.75, 1.0);\n");

        assertFalse(shadow.getDepthSamplingSettings().get(0).getClear());
        assertTrue(shadow.getDepthSamplingSettings().get(1).getClear(),
                "the other depth sampler keeps its default clear");
        assertEquals(0.25f, shadow.getDepthSamplingSettings().get(1).getClearColor().x);
        assertEquals(0.75f, shadow.getDepthSamplingSettings().get(1).getClearColor().z);
    }

    @Test
    void singularAliasesNameTheFirstSampler(@TempDir Path dir) {
        PackShadowDirectives shadow = feed(dir,
                "const bool shadowtexClear = false;\n"
                        + "const vec4 shadowtexClearColor = vec4(0.0, 0.0, 0.0, 1.0);\n");

        assertFalse(shadow.getDepthSamplingSettings().get(0).getClear());
        assertEquals(0.0f, shadow.getDepthSamplingSettings().get(0).getClearColor().x);
        assertTrue(shadow.getDepthSamplingSettings().get(1).getClear());
        assertEquals(1.0f, shadow.getDepthSamplingSettings().get(1).getClearColor().x);
    }

    @Test
    void clearNamesAreConfigurableOptions() {
        OptionAnnotatedSource source = new OptionAnnotatedSource(String.join("\n",
                "const bool shadowtexClear = false;",
                "const bool shadowtex0Clear = false;",
                "const bool shadowtex1Clear = true;"));

        assertEquals(3, source.getBooleanOptions().size());
        assertTrue(source.getDiagnostics().isEmpty(), source.getDiagnostics().toString());
    }
}
