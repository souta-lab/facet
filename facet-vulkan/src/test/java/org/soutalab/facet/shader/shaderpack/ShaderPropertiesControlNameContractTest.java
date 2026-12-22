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
 * The image/customTexture/texture/variable/uniform name guards refuse
 * whitespace-bearing names as phantoms no GLSL identifier lookup can
 * match, but {@code Character.isWhitespace} does not cover controls:
 * a name carrying DEL ({@code \u007f}) landed as a phantom entry, spending
 * a capped custom-image/texture slot. Controls refuse the same way.
 */
class ShaderPropertiesControlNameContractTest {

    private static ShaderProperties properties(Path tempDir, String contents) {
        IncludeGraph graph = new IncludeGraph(tempDir, ImmutableList.of());
        return new ShaderProperties(contents, new ShaderPackOptions(graph, Map.of()), List.of(), () -> true);
    }

    @Test
    void controlBearingNamesRefuse(@TempDir Path tempDir) {
        assertTrue(properties(tempDir,
                "image.foo\u007fbar = mySampler rgba rgba16f float false false 64 64\n")
                .getCustomImages().isEmpty(), "control-bearing image name");
        assertTrue(properties(tempDir, "customTexture.foo\u007fbar = /tex.png\n")
                .getIrisCustomTextures().isEmpty(), "control-bearing customTexture name");
        assertTrue(properties(tempDir, "texture.composite.foo\u007fbar = /tex.png\n")
                .getCustomTexturePatching().isEmpty(), "control-bearing texture sampler name");
    }

    @Test
    void canonicalNamesAreUnchanged(@TempDir Path tempDir) {
        assertEquals(1, properties(tempDir,
                "image.foobar = mySampler rgba rgba16f float false false 64 64\n")
                .getCustomImages().size());
        assertEquals(1, properties(tempDir, "customTexture.foobar = /tex.png\n")
                .getIrisCustomTextures().size());
    }
}
