package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;

import com.google.common.collect.ImmutableList;

/**
 * Layout directives ({@code sliders}, {@code profile.},
 * {@code profile2.}, {@code screen}, {@code screen.},
 * {@code screen.columns}, {@code screen.<name>.columns}) parsed
 * from the raw, non-preprocessed {@code shaders.properties}, so a
 * pack gating its config-screen layout with {@code #if}/{@code #else}
 * got duplicate-key last-wins over both branches: when the inactive
 * branch was written later, its screen tree, profiles and slider
 * list applied. Layout now parses from the preprocessed text like
 * every other directive family (#4064); ungated files load
 * identically and duplicate active keys stay last-wins. Layout
 * lines are shielded from macro expansion on the way through:
 * their values name options, and an option name is also a
 * preprocessor macro (boolean options expand to nothing), so
 * unshielded {@code screen=BLOOM} lost the BLOOM token.
 */
class ShaderPropertiesLayoutPreprocessContractTest {

    private static ShaderProperties properties(Path tempDir, String contents) {
        IncludeGraph graph = new IncludeGraph(tempDir, ImmutableList.of());
        return new ShaderProperties(contents, new ShaderPackOptions(graph, Map.of()), List.of(), () -> true);
    }

    private static ShaderProperties properties(Path tempDir, String contents, List<StringPair> defines) {
        IncludeGraph graph = new IncludeGraph(tempDir, ImmutableList.of());
        return new ShaderProperties(contents, new ShaderPackOptions(graph, Map.of()), defines, () -> true);
    }

    @Test
    void ungatedLayoutLoadsIdentically(@TempDir Path tempDir) {
        ShaderProperties p = properties(tempDir, """
                sliders=BloomStrength ShadowQuality
                profile.High=BloomStrength MotionBlur
                profile2.Med=ShadowQuality
                screen=MainOption [Sub]
                screen.Sub=BloomStrength
                screen.columns=3
                screen.Sub.columns=2
                """);
        assertEquals(List.of("BloomStrength", "ShadowQuality"), p.getSliderOptions());
        assertEquals(List.of("BloomStrength", "MotionBlur"), p.getProfiles().get("High"));
        assertEquals(List.of("ShadowQuality"), p.getProfiles2().get("Med"));
        assertEquals(Optional.of(List.of("MainOption", "[Sub]")), p.getMainScreenOptions());
        assertEquals(List.of("BloomStrength"), p.getSubScreenOptions().get("Sub"));
        assertEquals(Optional.of(3), p.getMainScreenColumnCount());
        assertEquals(2, p.getSubScreenColumnCount().get("Sub"));
        assertEquals(List.of(), p.getUnknownKeys(),
                "claimed layout keys must not warn as unknown");
    }

    @Test
    void activeBranchWinsWhenInactiveBranchIsWrittenLater(@TempDir Path tempDir) {
        ShaderProperties p = properties(tempDir, """
                #if 1
                sliders=ActiveSlider
                profile.High=ActiveOption
                profile2.Med=ActiveOption
                screen=ActiveMain
                screen.Sub=ActiveOption
                screen.columns=3
                screen.Sub.columns=2
                #else
                sliders=InactiveSlider
                profile.High=InactiveOption
                profile2.Med=InactiveOption
                screen=InactiveMain
                screen.Sub=InactiveOption
                screen.columns=4
                screen.Sub.columns=5
                #endif
                """);
        assertEquals(List.of("ActiveSlider"), p.getSliderOptions());
        assertEquals(List.of("ActiveOption"), p.getProfiles().get("High"));
        assertEquals(List.of("ActiveOption"), p.getProfiles2().get("Med"));
        assertEquals(Optional.of(List.of("ActiveMain")), p.getMainScreenOptions());
        assertEquals(List.of("ActiveOption"), p.getSubScreenOptions().get("Sub"));
        assertEquals(Optional.of(3), p.getMainScreenColumnCount());
        assertEquals(2, p.getSubScreenColumnCount().get("Sub"));
        assertEquals(List.of(), p.getUnknownKeys());
    }

    @Test
    void activeBranchWinsWhenInactiveBranchIsWrittenFirst(@TempDir Path tempDir) {
        ShaderProperties p = properties(tempDir, """
                #if 0
                profile.High=InactiveOption
                screen.columns=4
                #else
                profile.High=ActiveOption
                screen.columns=3
                #endif
                """);
        assertEquals(List.of("ActiveOption"), p.getProfiles().get("High"));
        assertEquals(Optional.of(3), p.getMainScreenColumnCount());
        assertEquals(List.of(), p.getUnknownKeys());
    }

    @Test
    void layoutOnlyInInactiveBranchStoresNothingAndDoesNotWarn(@TempDir Path tempDir) {
        ShaderProperties p = properties(tempDir, """
                #if 0
                sliders=InactiveSlider
                profile.High=InactiveOption
                screen=InactiveMain
                screen.Sub=InactiveOption
                screen.columns=4
                #endif
                """);
        assertEquals(List.of(), p.getSliderOptions());
        assertTrue(p.getProfiles().isEmpty());
        assertEquals(Optional.empty(), p.getMainScreenOptions());
        assertTrue(p.getSubScreenOptions().isEmpty());
        assertEquals(Optional.empty(), p.getMainScreenColumnCount());
        assertEquals(List.of(), p.getUnknownKeys(),
                "a layout key stripped by #if is not an unknown key");
    }

    @Test
    void malformedEscapeInInactiveBranchDoesNotLoseLaterLayout(@TempDir Path tempDir) {
        ShaderProperties p = properties(tempDir, """
                #if 0
                texture.noise=textures\\users\\lut.png
                #endif
                profile.High=ActiveOption
                screen.Sub=ActiveOption
                """);
        assertEquals(List.of("ActiveOption"), p.getProfiles().get("High"));
        assertEquals(List.of("ActiveOption"), p.getSubScreenOptions().get("Sub"));
        assertEquals(List.of(), p.getUnknownKeys());
    }

    @Test
    void duplicateActiveKeysStayLastWinsAndMenuOrderIsKept(@TempDir Path tempDir) {
        ShaderProperties p = properties(tempDir, """
                profile.High=OldOption
                screen.First=FirstOption
                #if 0
                screen.Gated=GatedOption
                #endif
                screen.Second=SecondOption
                profile.High=NewOption
                """);
        assertEquals(List.of("NewOption"), p.getProfiles().get("High"),
                "duplicate active keys stay last-wins");
        assertFalse(p.getSubScreenOptions().containsKey("Gated"));
        assertEquals(List.of("First", "Second"),
                List.copyOf(p.getSubScreenOptions().keySet()),
                "gated-out entries are absent, surviving menu order is file order");
        assertEquals(List.of(), p.getUnknownKeys());
    }

    @Test
    void optionNamesInLayoutValuesAreNotMacroExpanded(@TempDir Path tempDir) {
        // BLOOM as a boolean macro expands to nothing and QUALITY as a
        // string macro to its value; layout values name options, so
        // both tokens must survive verbatim, gated or not.
        ShaderProperties p = properties(tempDir, """
                sliders=BLOOM QUALITY
                profile.High=BLOOM QUALITY
                screen=BLOOM [Quality]
                screen.Quality=BLOOM
                #if 1
                profile2.Med=BLOOM
                #else
                profile2.Med=QUALITY
                #endif
                """, List.of(new StringPair("BLOOM", ""), new StringPair("QUALITY", "high")));
        assertEquals(List.of("BLOOM", "QUALITY"), p.getSliderOptions());
        assertEquals(List.of("BLOOM", "QUALITY"), p.getProfiles().get("High"));
        assertEquals(Optional.of(List.of("BLOOM", "[Quality]")), p.getMainScreenOptions());
        assertEquals(List.of("BLOOM"), p.getSubScreenOptions().get("Quality"));
        assertEquals(List.of("BLOOM"), p.getProfiles2().get("Med"));
        assertEquals(List.of(), p.getUnknownKeys());
    }

    @Test
    void unicodeLineSeparatorPaddingAColumnCountStillRefuses(@TempDir Path tempDir) {
        ShaderProperties p = properties(tempDir,
                "screen.Sub.columns=3\u2028\n"
                        + "screen.Other.columns=2\n");
        assertFalse(p.getSubScreenColumnCount().containsKey("Sub"),
                "line-separator trailing column count stores nothing");
        assertEquals(2, p.getSubScreenColumnCount().get("Other"));
        assertEquals(List.of(), p.getUnknownKeys());
    }
}
