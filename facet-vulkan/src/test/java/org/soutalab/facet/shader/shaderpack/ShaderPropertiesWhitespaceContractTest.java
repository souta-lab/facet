package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
 * The {@code weather}, {@code size.buffer}, {@code alphaTest}, {@code blend}, {@code indirect}
 * and per-buffer blend directives split their value on exactly one space, while their
 * neighbours split on whitespace runs. A tab or a doubled space inserted an empty token, so
 * {@code weather=true  true} read its particles flag from an empty string (and turned
 * particles off with no log line) and the other four dropped the directive.
 */
class ShaderPropertiesWhitespaceContractTest {

    private static ShaderProperties properties(Path tempDir, String contents) {
        IncludeGraph graph = new IncludeGraph(tempDir, ImmutableList.of());
        return new ShaderProperties(contents, new ShaderPackOptions(graph, Map.of()), List.of(), () -> true);
    }

    @Test
    void weatherReadsTheParticlesFlagAcrossAnyWhitespace(@TempDir Path tempDir) {
        for (String separator : List.of(" ", "  ", "\t", " \t ")) {
            ShaderProperties p = properties(tempDir, "weather=true" + separator + "true\n");
            assertEquals(OptionalBoolean.TRUE, p.getWeather(), "weather, separator " + separator.length());
            assertEquals(OptionalBoolean.TRUE, p.getWeatherParticles(),
                    "particles flag, separator '" + separator.replace("\t", "\\t") + "'");
        }
        ShaderProperties off = properties(tempDir, "weather=true\t\tfalse\n");
        assertEquals(OptionalBoolean.FALSE, off.getWeatherParticles());
    }

    @Test
    void sizeBufferAlphaTestBlendAndIndirectAcceptWhitespaceRuns(@TempDir Path tempDir) {
        ShaderProperties p = properties(tempDir, """
                size.buffer.colortex0 = 0.5\t1.0
                size.buffer.colortex1 = 0.5   1.0
                alphaTest.gbuffers_terrain = GREATER  0.1
                alphaTest.gbuffers_water = LESS\t0.5
                blend.gbuffers_terrain = SRC_ALPHA  ONE_MINUS_SRC_ALPHA\tONE ZERO
                indirect.composite = 2\t16
                blend.composite.colortex0 = SRC_ALPHA  ONE_MINUS_SRC_ALPHA ONE  ZERO
                """);

        assertTrue(p.getTextureScaleOverrides().containsKey("colortex0"), "size.buffer, tab");
        assertTrue(p.getTextureScaleOverrides().containsKey("colortex1"), "size.buffer, double space");
        assertTrue(p.getAlphaTestOverrides().containsKey("gbuffers_terrain"), "alphaTest, double space");
        assertTrue(p.getAlphaTestOverrides().containsKey("gbuffers_water"), "alphaTest, tab");
        assertTrue(p.getBlendModeOverrides().containsKey("gbuffers_terrain"), "blend, mixed");
        assertNotNull(p.getIndirectPointers().get("composite"), "indirect, tab");
        assertEquals(2, p.getIndirectPointers().get("composite").buffer());
        assertEquals(16L, p.getIndirectPointers().get("composite").offset());
        assertNotNull(p.getBufferBlendOverrides().get("composite"), "per-buffer blend, double space");
        assertEquals(1, p.getBufferBlendOverrides().get("composite").size());
    }

    @Test
    void tabSeparatedListsSplitIntoTwoOptions(@TempDir Path tempDir) {
        ShaderProperties p = properties(tempDir, "screen=FOO\tBAR\nsliders=BAZ\tQUX\n");
        assertEquals(List.of("FOO", "BAR"), p.getMainScreenOptions().orElseThrow());
        assertTrue(p.isSliderOption("BAZ"), "sliders, tab, first");
        assertTrue(p.isSliderOption("QUX"), "sliders, tab, second");
        ShaderProperties mixed = properties(tempDir, "screen=FOO \t BAR\n");
        assertEquals(List.of("FOO", "BAR"), mixed.getMainScreenOptions().orElseThrow());
    }

    @Test
    void singleSpacedFormsAndMalformedTokenCountsAreUnchanged(@TempDir Path tempDir) {
        ShaderProperties p = properties(tempDir, """
                weather=true false
                size.buffer.colortex0 = 0.5 1.0
                alphaTest.gbuffers_terrain = GREATER 0.1
                size.buffer.colortex2 = 0.5
                alphaTest.gbuffers_water = GREATER
                """);
        assertEquals(OptionalBoolean.FALSE, p.getWeatherParticles());
        assertTrue(p.getTextureScaleOverrides().containsKey("colortex0"));
        assertTrue(p.getAlphaTestOverrides().containsKey("gbuffers_terrain"));
        assertTrue(!p.getTextureScaleOverrides().containsKey("colortex2"), "one token is still refused");
        assertTrue(!p.getAlphaTestOverrides().containsKey("gbuffers_water"), "one token is still refused");
    }
}
