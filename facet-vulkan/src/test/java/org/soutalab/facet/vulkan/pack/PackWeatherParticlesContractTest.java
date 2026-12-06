package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.PackSkyWeatherDirectives;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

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
 * These pins hold that chain end to end in the house source-pin style.
 */
class PackWeatherParticlesContractTest {

    private static String read(String repoRelative) throws IOException {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Paths.get("..").resolve(repoRelative));
    }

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
    void runtimeDerivesSuppressionFromThePlanComponentOnActivation() throws IOException {
        String runtime = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/"
                + "ShaderPackRuntime.java");
        assertTrue(runtime.contains(
                        "suppressWeatherParticles = active && pack != null"),
                "suppression is derived when the pack activation state changes");
        assertTrue(runtime.contains(
                        "!pack.executionPlan().skyWeatherDirectives().renderWeatherParticles()"),
                "suppression follows weatherParticles = false on the active pack's plan");
        assertTrue(runtime.contains("shouldSuppressWeatherParticles()"),
                "the runtime exposes the suppression query the mixin consumes");
        // Deactivation clears the flag, so removing the pack restores splashes.
        assertTrue(runtime.contains("seatState.suppressWeatherParticles = false"),
                "the flag is cleared when the seat is torn down");
    }

    @Test
    void mixinGatesOnlyTheRainSplashSpawnSite() throws IOException {
        String mixin = read("forge122/src/main/java/org/soutalab/facet/forge/mixin/features/"
                + "weather/MixinEntityRendererWeatherParticles.java");
        assertTrue(mixin.contains("method = \"addRainParticles\""),
                "the redirect is scoped to EntityRenderer.addRainParticles only");
        assertTrue(mixin.contains("WorldClient;spawnParticle"),
                "the redirect targets the spawnParticle invocation, not the whole method");
        assertTrue(mixin.contains("ShaderPackRuntime.shouldSuppressWeatherParticles()"),
                "the gate consults the runtime suppression flag");
        assertTrue(mixin.contains("world.spawnParticle("),
                "when the flag is off the spawn goes through unchanged (ON case)");
        // require = 0 keeps the mixin inert where the target is absent.
        assertTrue(mixin.contains("require = 0"));
    }

    @Test
    void mixinIsRegisteredInTheWeatherPatchGroup() throws IOException {
        String patchGroups = read("facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchGroups.java");
        assertTrue(patchGroups.contains("features.weather.MixinEntityRendererWeatherParticles"),
                "the weather particles mixin must be registered to ever apply");
    }

    @Test
    void particleWindowGateStaysUntouchedByWeatherParticles() throws IOException {
        // The separation that must NOT happen: gating PARTICLE inputs in a
        // window would suppress every particle in the scene, not just rain
        // splashes. The tail gate fires for the WEATHER kind only.
        String windows = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/"
                + "PackLane2Windows.java");
        int gateStart = windows.indexOf("static boolean tailInputDisabled");
        String gate = windows.substring(gateStart, windows.indexOf("}", gateStart) + 1);
        assertTrue(gate.contains("InputKind.WEATHER"),
                "the tail directive gate is about the WEATHER kind");
        assertFalse(gate.contains("InputKind.PARTICLE"),
                "the tail directive gate must never consume PARTICLE inputs");
    }
}
