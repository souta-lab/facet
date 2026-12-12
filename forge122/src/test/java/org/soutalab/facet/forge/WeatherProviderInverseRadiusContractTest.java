package org.soutalab.facet.forge;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract test for R-285 / BH23-C1: {@link ShaderFrameStateFeeder} must populate
 * {@code weatherParams3.x} with the active inverse radius and forward it to
 * {@code PackWeatherFeed.WeatherState} rather than hardcoding {@code 0.0f}.
 * Structural pin (AGENTS.md): the feeder's two wiring lines sit inside the
 * world-bound frame fill, so their shape is pinned below; the weather
 * parameter math and the WeatherState carrier they feed are executed here.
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

    @Test
    void weatherParamsCarryTheInverseRadiusForBothGraphicsModes() {
        // Vanilla rain/snow render distance: Fancy 10 -> 0.1, Fast 5 -> 0.2.
        for (float invRadius : new float[]{0.1f, 0.2f}) {
            org.soutalab.facet.shader.uniforms.ShaderFrameState state =
                    new org.soutalab.facet.shader.uniforms.ShaderFrameState();
            state.cameraPosition.set(10.25, 64.0, -3.75);
            state.worldTime = 6000L;
            ShaderFrameStateFeeder.applyWeatherParams(state, invRadius, 0.5f);
            assertEquals(invRadius, state.weatherParams0.w, 0.0f,
                    "weatherParams0.w is the active inverse radius");
            assertEquals(-0.25f, state.weatherParams0.x, 1e-6f);
            assertEquals(-64.0f, state.weatherParams0.y, 0.0f);
            assertEquals(-0.25f, state.weatherParams0.z, 1e-6f);
            assertEquals(0.25f, state.weatherParams1.x, 1e-6f);
            assertEquals(0.25f, state.weatherParams1.y, 1e-6f);
            assertEquals(0.5f, state.weatherParams1.z, 0.0f);
        }
    }

    @Test
    void weatherStateCarriesProviderInverseRadiusSeparately() {
        org.soutalab.facet.vulkan.pack.PackWeatherFeed.WeatherState weather =
                new org.soutalab.facet.vulkan.pack.PackWeatherFeed.WeatherState(
                        1f, 2f, 3f, 0.1f, 0.25f, 0.75f, 0.5f, 6000.5f,
                        6000f, 6000f, 0.8f, 6000.5f, 0.2f);
        assertEquals(0.1f, weather.inverseRadius(), 0.0f);
        assertEquals(0.2f, weather.providerInverseRadius(), 0.0f,
                "the provider fallback is its own seat, never folded into inverseRadius");
        assertEquals(0.8f, weather.rainStrength(), 0.0f);
        org.soutalab.facet.vulkan.pack.PackWeatherFeed.WeatherState calm =
                org.soutalab.facet.vulkan.pack.PackWeatherFeed.WeatherState.calm(0.25f);
        assertEquals(0.0f, calm.providerInverseRadius(), 0.0f);
        assertEquals(0.25f, calm.partialTicks(), 0.0f);
    }

    @Test
    void freshFrameStateWeatherParamsStartZeroed() {
        org.soutalab.facet.shader.uniforms.ShaderFrameState state =
                new org.soutalab.facet.shader.uniforms.ShaderFrameState();
        assertEquals(0.0f, state.weatherParams3.x, 0.0f,
                "before the feeder runs there is no provider radius to forward");
        state.weatherParams3.set(0.1f, 0.0f, 0.0f, 0.0f);
        assertEquals(0.1f, state.weatherParams3.x, 0.0f);
        assertEquals(0.0f, state.weatherParams3.y, 0.0f);
        assertEquals(0.0f, state.weatherParams3.z, 0.0f);
        assertEquals(0.0f, state.weatherParams3.w, 0.0f);
    }
}
