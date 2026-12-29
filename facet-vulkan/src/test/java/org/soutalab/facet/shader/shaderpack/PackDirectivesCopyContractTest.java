package org.soutalab.facet.shader.shaderpack;

import com.google.common.collect.ImmutableList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.shader.model.InternalTextureFormat;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Round 23 F18: the {@link PackDirectives} copy constructor dropped every
 * field it did not list - the vanilla-feature toggles (sun, moon, stars,
 * sky, weather, weather particles, underwater overlay, vignette) reset to
 * the Java {@code false} default, {@code dhClouds}, {@code oldHandLight},
 * {@code supportsColorCorrection} and {@code fallbackTex} were lost, the
 * const-directive scalars (noise resolution, sun path rotation, AO level,
 * the four half-lives) reverted to defaults, and the render-target
 * settings started fresh. A copy must carry the source's declared state
 * whole, with render-target settings deep-copied.
 */
class PackDirectivesCopyContractTest {

    private static PackDirectives directives(Path tempDir, String properties) throws IOException {
        IncludeGraph graph = new IncludeGraph(tempDir, ImmutableList.of());
        ShaderProperties parsed = new ShaderProperties(properties,
                new ShaderPackOptions(graph, Map.of()), List.of(), () -> false);
        return new PackDirectives(
                PackRenderTargetDirectives.BASELINE_SUPPORTED_RENDER_TARGETS, parsed);
    }

    private static PackDirectives copyOf(PackDirectives source) {
        return new PackDirectives(
                PackRenderTargetDirectives.BASELINE_SUPPORTED_RENDER_TARGETS, source);
    }

    private static void accept(PackDirectives directives, String constSource) {
        DispatchingDirectiveHolder holder = new DispatchingDirectiveHolder();
        directives.acceptDirectivesFrom(holder);

        for (ConstDirectiveParser.ConstDirective directive : ConstDirectiveParser.findDirectives(constSource)) {
            holder.processDirective(directive);
        }
    }

    @Test
    void copyOfDefaultSourceKeepsVanillaFeaturesOn(@TempDir Path tempDir) throws IOException {
        PackDirectives copy = copyOf(directives(tempDir, ""));

        assertTrue(copy.underwaterOverlay());
        assertTrue(copy.vignette());
        assertTrue(copy.shouldRenderSun());
        assertTrue(copy.shouldRenderMoon());
        assertTrue(copy.shouldRenderStars());
        assertTrue(copy.shouldRenderSkyDisc());
        assertTrue(copy.shouldRenderWeather());
        assertTrue(copy.shouldRenderWeatherParticles());
        assertTrue(copy.isOldHandLight());
        assertTrue(copy.isDynamicHandLight());
        assertTrue(copy.shouldUseFrustumCulling());
        assertTrue(copy.shouldUseOcclusionCulling());
        assertFalse(copy.shouldSkipAllRendering());
    }

    @Test
    void copyCarriesDeclaredTogglesAndScalars(@TempDir Path tempDir) throws IOException {
        PackDirectives source = directives(tempDir, """
                clouds = fast
                dhClouds = off
                underwaterOverlay = false
                vignette = false
                sun = false
                moon = false
                stars = false
                sky = false
                weather = false false
                oldHandLight = false
                dynamicHandLight = false
                supportsColorCorrection = true
                fallbackTex = 7
                rain.depth = true
                prepareBeforeShadow = true
                skipAllRendering = true
                """);
        accept(source, """
                const int noiseTextureResolution = 512;
                const float sunPathRotation = 30.0;
                const float ambientOcclusionLevel = 0.5;
                const float wetnessHalfLife = 77.0;
                const float drynessHalfLife = 42.0;
                const float eyeBrightnessHalfLife = 3.5;
                const float centerDepthHalfLife = 2.5;
                """);

        PackDirectives copy = copyOf(source);

        assertEquals(CloudSetting.FAST, copy.getCloudSetting());
        assertEquals(CloudSetting.OFF, copy.getDHCloudSetting());
        assertFalse(copy.underwaterOverlay());
        assertFalse(copy.vignette());
        assertFalse(copy.shouldRenderSun());
        assertFalse(copy.shouldRenderMoon());
        assertFalse(copy.shouldRenderStars());
        assertFalse(copy.shouldRenderSkyDisc());
        assertFalse(copy.shouldRenderWeather());
        assertFalse(copy.shouldRenderWeatherParticles());
        assertFalse(copy.isOldHandLight());
        assertFalse(copy.isDynamicHandLight());
        assertTrue(copy.isSupportsColorCorrection());
        assertEquals(7, copy.getFallbackTex());
        assertTrue(copy.rainDepth());
        assertTrue(copy.isPrepareBeforeShadow());
        assertTrue(copy.shouldSkipAllRendering());
        assertEquals(512, copy.getNoiseTextureResolution());
        assertEquals(30.0f, copy.getSunPathRotation(), 0.0f);
        assertEquals(0.5f, copy.getAmbientOcclusionLevel(), 0.0f);
        assertEquals(77.0f, copy.getWetnessHalfLife(), 0.0f);
        assertEquals(42.0f, copy.getDrynessHalfLife(), 0.0f);
        assertEquals(3.5f, copy.getEyeBrightnessHalfLife(), 0.0f);
        assertEquals(2.5f, copy.getCenterDepthHalfLife(), 0.0f);
        assertEquals(source.getParticleRenderingSettings(), copy.getParticleRenderingSettings());
        assertEquals(source.getTextureMap(), copy.getTextureMap());
        assertEquals(source.getBufferObjects(), copy.getBufferObjects());
    }

    @Test
    void copyCarriesRenderTargetSettingsDeepCopied(@TempDir Path tempDir) throws IOException {
        PackDirectives source = directives(tempDir, "");
        accept(source, """
                const int colortex2Format = RGBA16F;
                const bool colortex2Clear = false;
                const vec4 colortex2ClearColor = vec4(0.25, 0.5, 0.75, 1.0);
                """);

        PackDirectives copy = copyOf(source);
        var copied = copy.getRenderTargetDirectives().getRenderTargetSettings().get(2);

        assertEquals(InternalTextureFormat.RGBA16F, copied.getInternalFormat());
        assertFalse(copied.shouldClear());
        assertTrue(copied.getClearColor().isPresent());
        assertEquals(0.25f, copied.getClearColor().get().x(), 0.0f);
        assertEquals(0.75f, copied.getClearColor().get().z(), 0.0f);
        // The colortex5 history-buffer default survives the copy too.
        assertEquals(InternalTextureFormat.RGBA16F,
                copy.getRenderTargetDirectives().getRenderTargetSettings().get(5).getInternalFormat());

        // Deep copy: later directive acceptance on the copy must not leak
        // back into the source.
        accept(copy, "const int colortex2Format = RGBA32F;");
        assertEquals(InternalTextureFormat.RGBA32F,
                copy.getRenderTargetDirectives().getRenderTargetSettings().get(2).getInternalFormat());
        assertEquals(InternalTextureFormat.RGBA16F,
                source.getRenderTargetDirectives().getRenderTargetSettings().get(2).getInternalFormat());
        assertEquals(Optional.of(ParticleRenderingSettings.BEFORE),
                copyOf(directives(tempDir, "particles.ordering = before\n"))
                        .getParticleRenderingSettings());
    }

    @Test
    void copyCarriesShadowSamplingSettingsDeepCopied(@TempDir Path tempDir) throws IOException {
        PackDirectives source = directives(tempDir, "");
        accept(source, """
                const bool shadowtex0Mipmap = true;
                const bool shadowHardwareFiltering1 = false;
                const int shadowcolor0Format = RGBA16F;
                const bool shadowcolor0Clear = false;
                const vec4 shadowcolor0ClearColor = vec4(0.25, 0.5, 0.75, 1.0);
                const bool shadowcolor1Nearest = true;
                """);

        PackDirectives copy = copyOf(source);
        var copiedShadow = copy.getShadowDirectives();
        assertTrue(copiedShadow.getDepthSamplingSettings().get(0).getMipmap());
        assertFalse(copiedShadow.getDepthSamplingSettings().get(1).getHardwareFiltering());
        assertTrue(copiedShadow.getDepthSamplingSettings().get(1).isHardwareFilteringSpecified());
        assertEquals(InternalTextureFormat.RGBA16F,
                copiedShadow.getColorSamplingSettings().get(0).getFormat());
        assertFalse(copiedShadow.getColorSamplingSettings().get(0).getClear());
        assertEquals(0.25f, copiedShadow.getColorSamplingSettings().get(0).getClearColor().x, 0.0f);
        assertTrue(copiedShadow.getColorSamplingSettings().get(1).getNearest());

        // Deep copy: later directive acceptance on the copy must not leak
        // back into the source, as with the render-target settings above.
        accept(copy, """
                const bool shadowtex0Mipmap = false;
                const bool shadowHardwareFiltering1 = true;
                const int shadowcolor0Format = RGBA32F;
                const bool shadowcolor0Clear = true;
                const vec4 shadowcolor0ClearColor = vec4(1.0, 0.0, 0.0, 1.0);
                const bool shadowcolor1Nearest = false;
                """);
        var sourceShadow = source.getShadowDirectives();
        assertTrue(sourceShadow.getDepthSamplingSettings().get(0).getMipmap(),
                "copy acceptance leaked into the source depth settings");
        assertFalse(sourceShadow.getDepthSamplingSettings().get(1).getHardwareFiltering(),
                "copy acceptance leaked into the source hardware filtering");
        assertEquals(InternalTextureFormat.RGBA16F,
                sourceShadow.getColorSamplingSettings().get(0).getFormat(),
                "copy acceptance leaked into the source shadowcolor format");
        assertFalse(sourceShadow.getColorSamplingSettings().get(0).getClear());
        assertEquals(0.25f, sourceShadow.getColorSamplingSettings().get(0).getClearColor().x, 0.0f);
        assertTrue(sourceShadow.getColorSamplingSettings().get(1).getNearest());
    }
}
