package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.shader.model.ImageInformation;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;

import com.google.common.collect.ImmutableList;

/**
 * The {@code image.*} clear/relative fields use the sibling
 * shaders.properties boolean grammar ({@code true}/{@code 1},
 * {@code false}/{@code 0}): {@code Boolean.parseBoolean} read every
 * other spelling - {@code 1} included - as false, so a typo silently
 * disabled clearing and a garbled relative flag reinterpreted the
 * dimension tail. Garbage now log-and-drops only that directive.
 */
class ShaderPropertiesCustomImageBooleanContractTest {

    private static ShaderProperties properties(Path tempDir, String contents) {
        IncludeGraph graph = new IncludeGraph(tempDir, ImmutableList.of());
        return new ShaderProperties(contents, new ShaderPackOptions(graph, Map.of()), List.of(), () -> true);
    }

    @Test
    void numericBooleanSpellingsMeanWhatTheyMeanElsewhere(@TempDir Path tempDir) {
        ShaderProperties properties = properties(tempDir, """
                image.ones = oneSampler rgba rgba16f float 1 1 0.5 0.25
                image.zeros = zeroSampler rgba rgba16f float 0 0 64 32
                image.words = wordSampler rgba rgba16f float true false 64 32
                """);

        assertEquals(3, properties.getCustomImages().size());
        ImageInformation ones = properties.getCustomImages().get("ones");
        assertNotNull(ones);
        assertTrue(ones.clear(), "clear=1 is true, as in every sibling boolean directive");
        assertTrue(ones.isRelative(), "relative=1 is true, so the tail is float scales");
        assertEquals(0.5f, ones.relativeWidth());

        ImageInformation zeros = properties.getCustomImages().get("zeros");
        assertNotNull(zeros);
        assertFalse(zeros.clear());
        assertFalse(zeros.isRelative());
        assertEquals(64, zeros.width());

        ImageInformation words = properties.getCustomImages().get("words");
        assertNotNull(words);
        assertTrue(words.clear());
        assertFalse(words.isRelative());
    }

    @Test
    void garbageBooleanDropsOnlyThatDirective(@TempDir Path tempDir) {
        ShaderProperties properties = properties(tempDir, """
                image.typoClear = aSampler rgba rgba16f float treu false 64 32
                image.yesRelative = bSampler rgba rgba16f float false yes 64 32
                image.twoClear = cSampler rgba rgba16f float 2 false 64 32
                image.good = goodSampler rgba rgba16f float true true 0.5 0.5
                """);

        assertEquals(1, properties.getCustomImages().size(),
                "only the well-formed directive survives: " + properties.getCustomImages().keySet());
        assertTrue(properties.getCustomImages().containsKey("good"),
                "the well-formed directive after the garbled ones still lands");
    }
}
