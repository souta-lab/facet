package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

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
 * The {@code profile.}/{@code profile2.}/{@code screen.} prefixed
 * families and the {@code screen.<name>.columns} suffix matched
 * exact-case only, so {@code PROFILE.High=...},
 * {@code SCREEN.Sub=...} and {@code screen.Sub.COLUMNS=2} were
 * dropped as unknown keys while {@code SCREEN=} and
 * {@code SCREEN.COLUMNS=} already parse in any case. The known
 * prefix/suffix tokens now fold case; profile/screen names and
 * option values keep theirs.
 */
class ShaderPropertiesUppercaseProfileScreenContractTest {

    private static ShaderProperties properties(Path tempDir, String contents) {
        IncludeGraph graph = new IncludeGraph(tempDir, ImmutableList.of());
        return new ShaderProperties(contents, new ShaderPackOptions(graph, Map.of()), List.of(), () -> true);
    }

    @Test
    void uppercaseProfileAndScreenPrefixesParseLikeCanonicalSpellings(@TempDir Path tempDir) {
        ShaderProperties p = properties(tempDir, """
                PROFILE.High=BloomStrength MotionBlur
                Profile2.Med=ShadowQuality
                SCREEN.Sub=BloomStrength
                screen.Other.COLUMNS=2
                SCREEN.Third.Columns=4
                """);
        assertEquals(List.of("BloomStrength", "MotionBlur"), p.getProfiles().get("High"));
        assertEquals(List.of("ShadowQuality"), p.getProfiles2().get("Med"));
        assertFalse(p.getProfiles().containsKey("Med"), "PROFILE2. must not land in the profile. map");
        assertEquals(List.of("BloomStrength"), p.getSubScreenOptions().get("Sub"));
        assertEquals(2, p.getSubScreenColumnCount().get("Other"));
        assertEquals(4, p.getSubScreenColumnCount().get("Third"));
        assertEquals(List.of(), p.getUnknownKeys(), "claimed uppercase keys must not warn as unknown");
    }

    @Test
    void namesAndValuesKeepCaseAndLaterLineWins(@TempDir Path tempDir) {
        ShaderProperties p = properties(tempDir, """
                profile.High=OldOption
                PROFILE.High=NewOption
                SCREEN.sub=lowerOption
                """);
        assertEquals(List.of("NewOption"), p.getProfiles().get("High"),
                "later alternate spelling wins like a duplicate");
        assertFalse(p.getProfiles().containsKey("high"), "profile names keep their case");
        assertEquals(List.of("lowerOption"), p.getSubScreenOptions().get("sub"));
        assertEquals(List.of(), p.getUnknownKeys());
    }

    @Test
    void canonicalAndInvalidSpellingsAreUnchanged(@TempDir Path tempDir) {
        ShaderProperties p = properties(tempDir, """
                profile.low=FOO
                screen.colortex0=BAR
                screen.colortex0.columns=1
                SCREEN.Bad.COLUMNS=0
                SCREEN=MainOption
                SCREEN.COLUMNS=3
                profil.high=NOPE
                """);
        assertEquals(List.of("FOO"), p.getProfiles().get("low"));
        assertEquals(List.of("BAR"), p.getSubScreenOptions().get("colortex0"));
        assertEquals(1, p.getSubScreenColumnCount().get("colortex0"));
        assertFalse(p.getSubScreenColumnCount().containsKey("Bad"),
                "an invalid column count still stores nothing");
        assertFalse(p.getSubScreenOptions().containsKey("Bad.COLUMNS"),
                "a refused columns directive is not a sub-screen list");
        assertEquals(Optional.of(List.of("MainOption")), p.getMainScreenOptions());
        assertEquals(Optional.of(3), p.getMainScreenColumnCount());
        assertEquals(List.of("profil.high"), p.getUnknownKeys(), "typo prefixes still warn as unknown");
    }
}
