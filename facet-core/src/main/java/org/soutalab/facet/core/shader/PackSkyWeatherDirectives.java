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
 * <p>The sixth toggle of the family, {@code weatherParticles}, is
 * deliberately not carried here - a named remainder, not an oversight. The
 * weather particles (the rain splashes) are drawn inside the shared particle
 * pass, and the capture classifies that pass's batched draws as
 * {@code PARTICLE} inputs with no per-particle provenance: no window can
 * gate the weather particles without gating every particle in the scene.
 * The only other seat is suppressing the spawn itself (a simulation seat in
 * the game's rain code, not a render-consumption seat), which this record's
 * ride does not reach. Until a ruling gives the directive a seat of its own,
 * it stays parsed-and-retained on the pack side and is named here so the
 * remainder is visible rather than silent.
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
