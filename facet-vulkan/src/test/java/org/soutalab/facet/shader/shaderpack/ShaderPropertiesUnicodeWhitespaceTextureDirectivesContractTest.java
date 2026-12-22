package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
 * {@code texture.noise}, {@code texture.<stage>.<sampler>},
 * {@code customTexture.<name>} and the raw texture definition
 * stripped their values with {@code String.strip}, so
 * Unicode-whitespace or FS-GS-RS-US padded paths landed as the
 * canonical textures (spending custom-texture cap slots) even
 * though properties whitespace is ASCII. Only ASCII whitespace is
 * stripped now (the existing {@code asciiStrip}) and a path/token
 * still carrying Unicode/control edge padding refuses whole
 * through the existing malformed-directive warn-and-drop, before
 * any cap slot is spent; canonical, trailing-space, VT and
 * interior-Unicode path forms are unchanged.
 */
class ShaderPropertiesUnicodeWhitespaceTextureDirectivesContractTest {

    private static ShaderProperties properties(Path tempDir, String contents) {
        IncludeGraph graph = new IncludeGraph(tempDir, ImmutableList.of());
        return new ShaderProperties(contents, new ShaderPackOptions(graph, Map.of()), List.of(), () -> true);
    }

    @Test
    void unicodePaddedNoisePathStoresNothing(@TempDir Path tempDir) {
        ShaderProperties em = properties(tempDir, "texture.noise=\u2003noise.png\n");
        assertEquals(Optional.empty(), em.getNoiseTexturePath(),
                "em-space padded noise path stores nothing");
        assertEquals(List.of(), em.getUnknownKeys(), "claimed key must not warn as unknown");

        ShaderProperties fs = properties(tempDir, "texture.noise=\u001cnoise.png\n");
        assertEquals(Optional.empty(), fs.getNoiseTexturePath(),
                "FS padded noise path stores nothing");

        ShaderProperties trail = properties(tempDir, "texture.noise=noise.png\u3000\n");
        assertEquals(Optional.empty(), trail.getNoiseTexturePath(),
                "ideographic-space trailing noise path stores nothing");
    }

    @Test
    void unicodePaddedTextureDirectivesStoreNothing(@TempDir Path tempDir) {
        ShaderProperties tex = properties(tempDir, "texture.composite.colortex7=\u001clut.png\n");
        assertTrue(tex.getCustomTextures().isEmpty()
                        || tex.getCustomTextures().values().stream().allMatch(Map::isEmpty),
                "FS padded texture path stores nothing");
        assertTrue(tex.getCustomTexturePatching().isEmpty(),
                "FS padded texture path spends no patching entry");
        assertEquals(List.of(), tex.getUnknownKeys(), "claimed key must not warn as unknown");

        ShaderProperties custom = properties(tempDir, "customTexture.foo=\u3000lut.png\n");
        assertTrue(custom.getIrisCustomTextures().isEmpty(),
                "ideographic-space padded custom texture stores nothing");

        ShaderProperties raw = properties(tempDir,
                "customTexture.bar=lut.png TEXTURE_2D RGBA8 256 256 RGBA UNSIGNED_BYTE\u2003\n");
        assertTrue(raw.getIrisCustomTextures().isEmpty(),
                "em-space padded raw definition stores nothing");
    }

    @Test
    void canonicalFormsUnchanged(@TempDir Path tempDir) {
        ShaderProperties noise = properties(tempDir, "texture.noise=noise.png \n");
        assertEquals(Optional.of("noise.png"), noise.getNoiseTexturePath());

        ShaderProperties noiseVt = properties(tempDir, "texture.noise=noise.png\u000b\n");
        assertEquals(Optional.of("noise.png"), noiseVt.getNoiseTexturePath(),
                "VT padding still strips");

        ShaderProperties interior = properties(tempDir, "texture.noise=my\u2003noise.png\n");
        assertEquals(Optional.of("my\u2003noise.png"), interior.getNoiseTexturePath(),
                "interior-Unicode path name unchanged");

        ShaderProperties custom = properties(tempDir, "customTexture.foo=lut.png\n");
        assertEquals(1, custom.getIrisCustomTextures().size(),
                "canonical custom texture still lands");

        ShaderProperties tex = properties(tempDir, "texture.composite.colortex7=lut.png\n");
        assertEquals(1, tex.getCustomTexturePatching().size(),
                "canonical texture directive still lands");
    }
}
