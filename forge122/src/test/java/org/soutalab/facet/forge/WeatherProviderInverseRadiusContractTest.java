package org.soutalab.facet.forge;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract test for R-285 / BH23-C1: {@link ShaderFrameStateFeeder} must populate
 * {@code weatherParams3.x} with the active inverse radius and forward it to
 * {@code PackWeatherFeed.WeatherState} rather than hardcoding {@code 0.0f}.
 */
class WeatherProviderInverseRadiusContractTest {

    @Test
    void feederSuppliesNonZeroProviderInverseRadiusFallback() throws Exception {
        String source = Files.readString(
                Path.of("src/main/java/org/soutalab/facet/forge/ShaderFrameStateFeeder.java"),
                StandardCharsets.UTF_8);
        assertTrue(source.contains("state.weatherParams3.set(invRadius, 0.0f, 0.0f, 0.0f);"),
                "weatherParams3.x must receive invRadius fallback");
        assertTrue(source.contains("state.rainStrength, state.weatherParams2.w, state.weatherParams3.x);"),
                "PackWeatherFeed.WeatherState must forward state.weatherParams3.x");
        assertFalse(source.contains("state.weatherParams3.set(0.0f, 0.0f, 0.0f, 0.0f);"),
                "weatherParams3 must no longer be permanently zeroed");
    }
}
