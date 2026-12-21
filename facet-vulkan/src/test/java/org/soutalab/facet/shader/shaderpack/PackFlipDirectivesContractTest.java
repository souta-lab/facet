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
 * The flip-directive name contract (ledger R-200, hunt C4-05 flips part):
 * {@code flip.<pass>.<buffer>} directives keep the buffer's own namespace
 * end to end. Legacy names resolve to their colortex target, colortex and
 * shadowcolor names pass through unchanged, and a name that denotes no
 * render target is dropped. The previous index-keyed form dropped every
 * {@code shadowcolor} flip as "unknown" - and, had it parsed, would have
 * applied it to the colour target of the same index.
 */
class PackFlipDirectivesContractTest {

    private static PackDirectives directives(Path tempDir, String properties) throws IOException {
        IncludeGraph graph = new IncludeGraph(tempDir, ImmutableList.of());
        ShaderProperties parsed = new ShaderProperties(properties,
                new ShaderPackOptions(graph, Map.of()), List.of(), () -> false);
        return new PackDirectives(
                PackRenderTargetDirectives.BASELINE_SUPPORTED_RENDER_TARGETS, parsed);
    }

    @Test
    void shadowcolorFlipsKeepTheirNamespace(@TempDir Path tempDir) throws IOException {
        PackDirectives directives = directives(tempDir, """
                flip.shadowcomp.shadowcolor0 = true
                flip.shadowcomp.shadowcolor1 = false
                """);

        assertEquals(ImmutableMap.of("shadowcolor0", true, "shadowcolor1", false),
                directives.getExplicitFlips("shadowcomp"),
                "shadow flips stay in the shadow namespace instead of being dropped "
                        + "or folded onto colortex of the same index");
    }

    @Test
    void legacyNamesResolveToTheirColortexTarget(@TempDir Path tempDir) throws IOException {
        PackDirectives directives = directives(tempDir, """
                flip.composite.gcolor = false
                flip.composite.gaux2 = true
                flip.composite.colortex3 = true
                flip.composite.notabuffer = true
                """);

        assertEquals(ImmutableMap.of("colortex0", false, "colortex3", true, "colortex5", true),
                directives.getExplicitFlips("composite"),
                "legacy names resolve to colortex indices (gcolor=0, gaux2=5), "
                        + "colortex names pass through, unknown names are dropped");
    }

    @Test
    void legacyAndModernSpellingsOfOneTargetDedupe(@TempDir Path tempDir) throws IOException {
        PackDirectives directives = directives(tempDir, """
                flip.composite.gcolor = true
                flip.composite.colortex0 = true
                flip.composite.gaux2 = false
                flip.composite.colortex5 = false
                """);

        assertEquals(ImmutableMap.of("colortex0", true, "colortex5", false),
                directives.getExplicitFlips("composite"),
                "agreeing legacy+modern spellings of one target collapse to "
                        + "one entry instead of throwing on the duplicate key");
    }

    @Test
    void legacySpellingWinsOnConflictingAlias(@TempDir Path tempDir) throws IOException {
        PackDirectives directives = directives(tempDir, """
                flip.composite.gcolor = false
                flip.composite.colortex0 = true
                flip.composite.colortex5 = true
                flip.composite.gaux2 = false
                """);

        assertEquals(ImmutableMap.of("colortex0", false, "colortex5", false),
                directives.getExplicitFlips("composite"),
                "conflicting legacy+modern spellings resolve to the legacy "
                        + "value regardless of declaration order, matching "
                        + "texture-scale and render-target precedence");
    }

    @Test
    void passesWithoutDirectivesHaveNoFlips(@TempDir Path tempDir) throws IOException {
        PackDirectives directives = directives(tempDir, """
                flip.composite.colortex0 = true
                """);

        assertEquals(ImmutableMap.of(), directives.getExplicitFlips("deferred"));
    }

    @Test
    void nonCanonicalFlipTargetsAreDroppedAsUnknown(@TempDir Path tempDir) throws IOException {
        PackDirectives directives = directives(tempDir, """
                flip.composite.colortex01 = true
                flip.composite.colortex+1 = true
                flip.composite.colortex-1 = true
                flip.composite.colortex999 = true
                flip.composite.colortex15 = true
                flip.shadowcomp.shadowcolor01 = true
                flip.shadowcomp.shadowcolor-1 = true
                flip.shadowcomp.shadowcolor1 = false
                """);

        assertEquals(ImmutableMap.of("colortex15", true),
                directives.getExplicitFlips("composite"),
                "leading-zero, signed and out-of-range colortex spellings denote "
                        + "no target and are dropped instead of stored verbatim "
                        + "where no lookup ever matches them");
        assertEquals(ImmutableMap.of("shadowcolor1", false),
                directives.getExplicitFlips("shadowcomp"),
                "the canonical-spelling rule applies to shadowcolor too");
    }
}
