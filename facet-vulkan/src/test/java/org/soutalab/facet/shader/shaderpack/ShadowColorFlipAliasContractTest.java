package org.soutalab.facet.shader.shaderpack;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The capital-C {@code shadowColor<i>} spelling is the same buffer as
 * {@code shadowcolor<i>} for every shadowcolor directive (mipmap, nearest,
 * format, clear, clear colour), but flip targets recognised only the
 * lowercase spelling: {@code flip.shadowcomp.shadowColor0 = false} was
 * dropped as an unknown buffer and the flip silently did nothing. The alias
 * canonicalises to {@code shadowcolor<i>}, stays inside the 0..7 buffer
 * range, and loses to the canonical spelling when both are declared, in
 * either declaration order.
 */
class ShadowColorFlipAliasContractTest {

    private static PackDirectives directives(Path tempDir, String properties) throws IOException {
        IncludeGraph graph = new IncludeGraph(tempDir, ImmutableList.of());
        ShaderProperties parsed = new ShaderProperties(properties,
                new ShaderPackOptions(graph, Map.of()), List.of(), () -> false);
        return new PackDirectives(
                PackRenderTargetDirectives.BASELINE_SUPPORTED_RENDER_TARGETS, parsed);
    }

    @Test
    void capitalCFlipTargetsCanonicalise(@TempDir Path tempDir) throws IOException {
        PackDirectives directives = directives(tempDir, """
                flip.shadowcomp.shadowColor0 = false
                flip.shadowcomp.shadowColor7 = true
                """);

        assertEquals(ImmutableMap.of("shadowcolor0", false, "shadowcolor7", true),
                directives.getExplicitFlips("shadowcomp"));
    }

    @Test
    void canonicalSpellingWinsOnConflictingAlias(@TempDir Path tempDir) throws IOException {
        PackDirectives aliasFirst = directives(tempDir, """
                flip.shadowcomp.shadowColor0 = true
                flip.shadowcomp.shadowcolor0 = false
                """);
        assertEquals(ImmutableMap.of("shadowcolor0", false),
                aliasFirst.getExplicitFlips("shadowcomp"));

        PackDirectives canonicalFirst = directives(tempDir, """
                flip.shadowcomp.shadowcolor0 = false
                flip.shadowcomp.shadowColor0 = true
                """);
        assertEquals(ImmutableMap.of("shadowcolor0", false),
                canonicalFirst.getExplicitFlips("shadowcomp"),
                "the canonical spelling wins regardless of declaration order");
    }

    @Test
    void outOfRangeAndNonCanonicalAliasTargetsAreDropped(@TempDir Path tempDir) throws IOException {
        PackDirectives directives = directives(tempDir, """
                flip.shadowcomp.shadowColor8 = true
                flip.shadowcomp.shadowColor99 = true
                flip.shadowcomp.shadowColor01 = true
                flip.shadowcomp.shadowcolor1 = false
                """);

        assertEquals(ImmutableMap.of("shadowcolor1", false),
                directives.getExplicitFlips("shadowcomp"),
                "only shadowcolor0..7 denote flip targets, under either spelling");
    }
}
