package org.soutalab.facet.shader.shaderpack;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The {@code PackDirectives} const scalars were stored unvalidated:
 * {@code noiseTextureResolution <= 0} reached the compiled pack (its
 * consumer then silently substituted 256), a non-finite
 * {@code sunPathRotation} reached the sun-direction rotation as NaN, a
 * NaN {@code ambientOcclusionLevel} survived the 0..1 clamp
 * ({@code clamp(NaN)} is NaN), and negative / non-finite half-lives
 * were stored even though every smoothing consumer treats them as a
 * degenerate snap or, for centre depth, ignores them. An invalid
 * declaration is now dropped with a bounded warning, keeping the
 * current value (the default, or the last valid declaration).
 *
 * <p>Valid ranges follow the consumers: noise resolution is a
 * texture side, so positive (the consumer caps the allocation at
 * 4096); sun path rotation is an angle in degrees, so any finite
 * value; AO level is clamped to 0..1 as before, but must be finite;
 * a half-life is a duration in deciseconds, so finite and
 * non-negative - zero stays legal because the smoothing consumers
 * define a non-positive half-life as "no smoothing, snap to the
 * target", which a pack may declare on purpose.
 *
 * <p>The tests drive the production path: const text parsed by
 * {@link ConstDirectiveParser}, dispatched through
 * {@link DispatchingDirectiveHolder} into a fresh
 * {@link PackDirectives}.
 */
class PackDirectivesScalarValidationContractTest {

    private static PackDirectives accept(String constSource) {
        PackDirectives directives = new PackDirectives(
                PackRenderTargetDirectives.BASELINE_SUPPORTED_RENDER_TARGETS, ShaderProperties.empty());
        DispatchingDirectiveHolder holder = new DispatchingDirectiveHolder();
        directives.acceptDirectivesFrom(holder);

        for (ConstDirectiveParser.ConstDirective directive : ConstDirectiveParser.findDirectives(constSource)) {
            holder.processDirective(directive);
        }

        return directives;
    }

    @Test
    void nonPositiveNoiseTextureResolutionKeepsDefault() {
        assertEquals(256, accept("const int noiseTextureResolution = 0;").getNoiseTextureResolution());
        assertEquals(256, accept("const int noiseTextureResolution = -512;").getNoiseTextureResolution());
    }

    @Test
    void positiveNoiseTextureResolutionIsStored() {
        assertEquals(512, accept("const int noiseTextureResolution = 512;").getNoiseTextureResolution());
        // The allocation consumer caps the side at 4096; the directive
        // itself stays as declared.
        assertEquals(8192, accept("const int noiseTextureResolution = 8192;").getNoiseTextureResolution());
    }

    @Test
    void invalidNoiseTextureResolutionKeepsLastValidDeclaration() {
        PackDirectives directives = accept("""
                const int noiseTextureResolution = 512;
                const int noiseTextureResolution = -1;
                """);

        assertEquals(512, directives.getNoiseTextureResolution());
    }

    @Test
    void nonFiniteSunPathRotationKeepsDefault() {
        assertEquals(0.0f, accept("const float sunPathRotation = NaN;").getSunPathRotation(), 0.0f);
        assertEquals(0.0f, accept("const float sunPathRotation = Infinity;").getSunPathRotation(), 0.0f);
        assertEquals(0.0f, accept("const float sunPathRotation = -Infinity;").getSunPathRotation(), 0.0f);
        // An overflowing literal parses to Infinity and is dropped the same way.
        assertEquals(0.0f, accept("const float sunPathRotation = 1e999;").getSunPathRotation(), 0.0f);
    }

    @Test
    void finiteSunPathRotationIsStoredAtAnyAngle() {
        assertEquals(30.0f, accept("const float sunPathRotation = 30.0;").getSunPathRotation(), 0.0f);
        assertEquals(-40.0f, accept("const float sunPathRotation = -40.0;").getSunPathRotation(), 0.0f);
        assertEquals(720.0f, accept("const float sunPathRotation = 720.0;").getSunPathRotation(), 0.0f);
    }

    @Test
    void nonFiniteAmbientOcclusionLevelKeepsDefault() {
        assertEquals(1.0f, accept("const float ambientOcclusionLevel = NaN;").getAmbientOcclusionLevel(), 0.0f);
        assertEquals(1.0f, accept("const float ambientOcclusionLevel = Infinity;").getAmbientOcclusionLevel(), 0.0f);
        assertEquals(1.0f, accept("const float ambientOcclusionLevel = -Infinity;").getAmbientOcclusionLevel(), 0.0f);
    }

    @Test
    void finiteAmbientOcclusionLevelIsStillClampedToUnitRange() {
        assertEquals(0.5f, accept("const float ambientOcclusionLevel = 0.5;").getAmbientOcclusionLevel(), 0.0f);
        assertEquals(0.0f, accept("const float ambientOcclusionLevel = -0.5;").getAmbientOcclusionLevel(), 0.0f);
        assertEquals(1.0f, accept("const float ambientOcclusionLevel = 2.0;").getAmbientOcclusionLevel(), 0.0f);
    }

    @Test
    void negativeAndNonFiniteHalfLivesKeepDefaults() {
        PackDirectives directives = accept("""
                const float wetnessHalfLife = -1.0;
                const float drynessHalfLife = NaN;
                const float eyeBrightnessHalfLife = Infinity;
                const float centerDepthHalfLife = -Infinity;
                """);

        assertEquals(600.0f, directives.getWetnessHalfLife(), 0.0f);
        assertEquals(200.0f, directives.getDrynessHalfLife(), 0.0f);
        assertEquals(10.0f, directives.getEyeBrightnessHalfLife(), 0.0f);
        assertEquals(1.0f, directives.getCenterDepthHalfLife(), 0.0f);
    }

    @Test
    void legacySpellingHalfLivesAreValidatedToo() {
        PackDirectives directives = accept("""
                const float wetnessHalflife = -1.0;
                const float drynessHalflife = NaN;
                const float eyeBrightnessHalflife = Infinity;
                const float centerDepthHalflife = -2.0;
                """);

        assertEquals(600.0f, directives.getWetnessHalfLife(), 0.0f);
        assertEquals(200.0f, directives.getDrynessHalfLife(), 0.0f);
        assertEquals(10.0f, directives.getEyeBrightnessHalfLife(), 0.0f);
        assertEquals(1.0f, directives.getCenterDepthHalfLife(), 0.0f);
    }

    @Test
    void zeroHalfLifeStaysLegalAsNoSmoothing() {
        PackDirectives directives = accept("""
                const float wetnessHalfLife = 0.0;
                const float drynessHalfLife = 0.0;
                const float eyeBrightnessHalfLife = 0.0;
                const float centerDepthHalfLife = 0.0;
                """);

        assertEquals(0.0f, directives.getWetnessHalfLife(), 0.0f);
        assertEquals(0.0f, directives.getDrynessHalfLife(), 0.0f);
        assertEquals(0.0f, directives.getEyeBrightnessHalfLife(), 0.0f);
        assertEquals(0.0f, directives.getCenterDepthHalfLife(), 0.0f);
    }

    @Test
    void invalidHalfLifeKeepsLastValidDeclaration() {
        PackDirectives directives = accept("""
                const float wetnessHalfLife = 77.0;
                const float wetnessHalflife = -1.0;
                """);

        assertEquals(77.0f, directives.getWetnessHalfLife(), 0.0f);
    }
}
