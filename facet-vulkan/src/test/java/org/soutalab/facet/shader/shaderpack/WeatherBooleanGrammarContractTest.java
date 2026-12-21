package org.soutalab.facet.shader.shaderpack;

import com.google.common.collect.ImmutableList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code weather} directive carries two booleans (weather, then
 * optionally weatherParticles) and used to read every token that was not
 * exactly {@code "true"} as false: {@code weather = flase}, {@code yes},
 * {@code 1} or {@code TRUE} silently turned the weather off. It now follows
 * the sibling boolean-toggle grammar (handleBooleanDirective): true/1 and
 * false/0 land, a garbled token leaves that toggle at its default.
 */
class WeatherBooleanGrammarContractTest {

    private static PackDirectives directives(Path tempDir, String properties) throws IOException {
        IncludeGraph graph = new IncludeGraph(tempDir, ImmutableList.of());
        ShaderProperties parsed = new ShaderProperties(properties,
                new ShaderPackOptions(graph, Map.of()), List.of(), () -> false);
        return new PackDirectives(
                PackRenderTargetDirectives.BASELINE_SUPPORTED_RENDER_TARGETS, parsed);
    }

    @Test
    void validFormsLandOnBothToggles(@TempDir Path tempDir) throws IOException {
        PackDirectives off = directives(tempDir, "weather = false false\n");
        assertFalse(off.shouldRenderWeather());
        assertFalse(off.shouldRenderWeatherParticles());

        PackDirectives numeric = directives(tempDir, "weather = 1 0\n");
        assertTrue(numeric.shouldRenderWeather(), "1 is true in the sibling grammar");
        assertFalse(numeric.shouldRenderWeatherParticles(), "0 is false in the sibling grammar");

        PackDirectives single = directives(tempDir, "weather = false\n");
        assertFalse(single.shouldRenderWeather());
        assertTrue(single.shouldRenderWeatherParticles(),
                "an absent second token keeps the particles default");
    }

    @Test
    void garbledTokensKeepTheDefaultInsteadOfTurningWeatherOff(@TempDir Path tempDir)
            throws IOException {
        for (String garbled : List.of("flase", "yes", "TRUE", "off", "")) {
            PackDirectives directives = directives(tempDir, "weather = " + garbled + "\n");
            assertTrue(directives.shouldRenderWeather(),
                    "weather = '" + garbled + "' must not silently disable the weather");
            assertTrue(directives.shouldRenderWeatherParticles());
        }

        PackDirectives particles = directives(tempDir, "weather = true flase\n");
        assertTrue(particles.shouldRenderWeather());
        assertTrue(particles.shouldRenderWeatherParticles(),
                "a garbled second token keeps the particles default");

        PackDirectives extra = directives(tempDir, "weather = false true true\n");
        assertFalse(extra.shouldRenderWeather());
        assertTrue(extra.shouldRenderWeatherParticles(),
                "extra tokens are warned about, the first two still land");
    }
}
