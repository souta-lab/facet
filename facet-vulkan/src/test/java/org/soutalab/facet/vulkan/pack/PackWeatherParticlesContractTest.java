package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.Lane2CaptureLedger;
import org.soutalab.facet.core.shader.PackSkyWeatherDirectives;

import java.lang.reflect.Field;

import org.soutalab.facet.patch.PatchGroups;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Issue #441, the weatherParticles remainder: {@code weatherParticles = false}
 * must switch off exactly the rain splashes and nothing else. The render-side
 * separation was verified impossible in AUDIT441-CELESTIAL-FIX-2026-12-01.md
 * (the shared particle pass classifies batched draws as PARTICLE inputs with
 * no per-particle provenance, so a window gate would kill every particle),
 * so the seat is the spawn side (R-323): the runtime derives a suppression
 * flag from the plan's {@code renderWeatherParticles} component on pack
 * activation, and a mixin redirects only the spawnParticle call inside
 * {@code EntityRenderer.addRainParticles} - the rain-splash spawn site.
 * The runtime flag, patch-group registration and tail gate are executed
 * below; the mixin redirect annotation itself (scoped to
 * {@code addRainParticles}' spawnParticle invocation, require = 0) is a
 * patch-table shape contract in forge122, documented here per AGENTS.md.
 */
class PackWeatherParticlesContractTest {

    @Test
    void directiveRecordCarriesWeatherParticlesDefaultingToOn() {
        assertTrue(PackSkyWeatherDirectives.DEFAULTS.renderWeatherParticles(),
                "an undeclared pack keeps vanilla rain splashes");
        PackSkyWeatherDirectives off =
                new PackSkyWeatherDirectives(true, true, true, true, true, false);
        assertFalse(off.renderWeatherParticles());
        // The 5-arg form (pre-directive callers) defaults the toggle on.
        assertTrue(new PackSkyWeatherDirectives(false, false, false, false, false)
                .renderWeatherParticles());
    }

    @Test
    void runtimeSuppressionFlagIsWhatTheMixinConsults() throws Exception {
        Field defaultSeat = ShaderPackRuntime.class.getDeclaredField("DEFAULT_SEAT");
        defaultSeat.setAccessible(true);
        Object seat = defaultSeat.get(null);
        Field suppress = seat.getClass().getDeclaredField("suppressWeatherParticles");
        suppress.setAccessible(true);
        boolean previous = suppress.getBoolean(seat);
        try {
            suppress.setBoolean(seat, true);
            assertTrue(ShaderPackRuntime.shouldSuppressWeatherParticles(),
                    "weatherParticles = false on the active pack suppresses rain splashes");
            suppress.setBoolean(seat, false);
            assertFalse(ShaderPackRuntime.shouldSuppressWeatherParticles(),
                    "clearing the flag on deactivation restores splashes");
        } finally {
            suppress.setBoolean(seat, previous);
        }
    }

    @Test
    void mixinIsRegisteredInTheWeatherPatchGroup() {
        assertTrue(PatchGroups.get("sky").members()
                        .contains("features.weather.MixinEntityRendererWeatherParticles"),
                "the weather particles mixin must be registered to ever apply");
    }

    @Test
    void particleWindowGateStaysUntouchedByWeatherParticles() {
        // The separation that must NOT happen: gating PARTICLE inputs in a
        // window would suppress every particle in the scene, not just rain
        // splashes. The tail gate fires for the WEATHER kind only.
        PackSkyWeatherDirectives noWeather =
                new PackSkyWeatherDirectives(true, true, true, true, false);
        assertTrue(PackLane2Windows.tailInputDisabled(noWeather,
                tail(Lane2CaptureLedger.InputKind.WEATHER)),
                "the tail directive gate is about the WEATHER kind");
        assertFalse(PackLane2Windows.tailInputDisabled(noWeather,
                tail(Lane2CaptureLedger.InputKind.PARTICLE)),
                "the tail directive gate must never consume PARTICLE inputs");
    }

    private static Lane2CaptureLedger.Input tail(Lane2CaptureLedger.InputKind kind) {
        return new Lane2CaptureLedger.Input(1L, kind, true, true,
                0, 0, 0, 0, true, Lane2CaptureLedger.SkySubStage.NONE, false);
    }
}
