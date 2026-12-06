/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.core.shader;

/**
 * The pack's sky and weather display directives - the {@code shaders.properties}
 * toggles {@code sun}, {@code moon}, {@code stars}, {@code sky} and
 * {@code weather} - resolved once at compile time and carried on the
 * {@link PackExecutionPlan} to the Lane 2 windows, the same ride the shadow
 * content directives take on the shadow pass. A {@code false} value is a
 * presentation instruction, not a parse curiosity: the window consumes the
 * inputs of the turned-off feature as skipped under
 * {@link Lane2CaptureLedger.SkipReason#DISABLED_BY_DIRECTIVE} instead of
 * drawing them, so a pack that draws its own sun, moon and stars in its sky
 * programs does not get the vanilla ones drawn over them.
 *
 * <p>The mapping from directive to captured input is the capture's own
 * classification: the sun, moon and stars are the sky sub-stages of the same
 * names; the sky disc ({@code sky}) is the rest of the sky window's draw -
 * the dome and horizon plane (sub-stage {@code NONE}), the sunset glow fan
 * and the below-horizon void, the parts of the vanilla sky that are the disc
 * itself rather than a body on it; the weather is the {@code WEATHER} input
 * kind (the rain and snow streaks of the weather phase).
 *
 * <p>The sixth toggle of the family, {@code weatherParticles}, is carried
 * here as {@code renderWeatherParticles} but is NOT consumed by a window:
 * the weather particles (the rain splashes) are drawn inside the shared
 * particle pass, and the capture classifies that pass's batched draws as
 * {@code PARTICLE} inputs with no per-particle provenance, so no window can
 * gate them without gating every particle in the scene. Its seat is the
 * spawn side instead (the R-323 ruling): on pack activation
 * {@code ShaderPackRuntime} derives {@code shouldSuppressWeatherParticles()}
 * from this component, and {@code MixinEntityRendererWeatherParticles}
 * redirects only the {@code spawnParticle} call inside
 * {@code EntityRenderer.addRainParticles} - the one spawn site that creates
 * rain splashes - so {@code weatherParticles = false} suppresses exactly
 * the rain splashes and leaves every other particle untouched.
 */
public record PackSkyWeatherDirectives(
        boolean renderSun,
        boolean renderMoon,
        boolean renderStars,
        boolean renderSkyDisc,
        boolean renderWeather,
        boolean renderWeatherParticles) {

    /** Backwards-compatible 5-arg constructor defaulting {@code renderWeatherParticles} to true. */
    public PackSkyWeatherDirectives(
            boolean renderSun,
            boolean renderMoon,
            boolean renderStars,
            boolean renderSkyDisc,
            boolean renderWeather) {
        this(renderSun, renderMoon, renderStars, renderSkyDisc, renderWeather, true);
    }

    /** The undeclared form: every vanilla sky and weather feature renders. */
    public static final PackSkyWeatherDirectives DEFAULTS =
            new PackSkyWeatherDirectives(true, true, true, true, true, true);
}
