package org.soutalab.facet.forge.mcpatcher;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;

import net.minecraft.util.ResourceLocation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.mcpatcher.PackResourceSource;
import org.soutalab.facet.core.mcpatcher.SkyPackScanner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wiring and runtime-state contract tests for {@link FacetCustomSky} (issue #429 §7 / D5).
 * <p>
 * Structural-pin label (AGENTS.md, issue #451): the CtmAtlas reload seat is game-bound
 * (a resource reload stitching the atlas), so its clear-then-install wiring stays pinned
 * at the source seam, explicitly. The mixin seats are resolved by reflection annotation
 * below, and every runtime-state seat of {@link FacetCustomSky} itself is executed.
 */
class FacetCustomSkyWiringTest {

    @AfterEach
    void resetRuntime() {
        FacetCustomSky.clear();
    }

    @Test
    void installAndClearManageActiveSkyLayersByDimension() {
        String validG5 = "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\n";
        PackResourceSource pack = PackResourceSource.ofMap(Map.of(
                "assets/minecraft/optifine/sky/world0/sky1.properties",
                validG5.getBytes(StandardCharsets.UTF_8)));

        FacetCustomSky.install(pack);
        assertTrue(FacetCustomSky.hasSkyLayers(0));
        assertFalse(FacetCustomSky.hasSkyLayers(1));
        assertEquals(1, FacetCustomSky.currentResult().layersFor(0).size());

        FacetCustomSky.clear();
        assertFalse(FacetCustomSky.hasSkyLayers(0));
        assertTrue(FacetCustomSky.currentResult().isEmpty());
    }

    @Test
    void celestialBindSubstitutionFollowsInstalledOverridesPerDimension() {
        ResourceLocation vanillaSun = new ResourceLocation("minecraft", "textures/environment/sun.png");
        ResourceLocation vanillaMoon = new ResourceLocation("minecraft", "textures/environment/moon_phases.png");

        // No pack installed: both binds pass through untouched.
        assertEquals(vanillaSun, FacetCustomSky.sunTexture(0, vanillaSun));
        assertEquals(vanillaMoon, FacetCustomSky.moonTexture(0, vanillaMoon));

        FacetCustomSky.installResult(new SkyPackScanner.Result(
                Map.of(),
                Map.of(0, new SkyPackScanner.CelestialOverride(0,
                        "assets/minecraft/mcpatcher/sky/world0/sun.properties",
                        "assets/minecraft/mcpatcher/sky/world0/sun.png")),
                Map.of(-1, new SkyPackScanner.CelestialOverride(-1,
                        "assets/mymod/mcpatcher/sky/world-1/moon_phases.properties",
                        "assets/mymod/mcpatcher/sky/world-1/moon.png")),
                java.util.List.of()));

        // Matching dimension: the override texture is bound.
        assertEquals(new ResourceLocation("minecraft", "mcpatcher/sky/world0/sun.png"),
                FacetCustomSky.sunTexture(0, vanillaSun));
        assertEquals(new ResourceLocation("mymod", "mcpatcher/sky/world-1/moon.png"),
                FacetCustomSky.moonTexture(-1, vanillaMoon));
        // Other dimensions and the other celestial body stay vanilla.
        assertEquals(vanillaSun, FacetCustomSky.sunTexture(-1, vanillaSun));
        assertEquals(vanillaMoon, FacetCustomSky.moonTexture(0, vanillaMoon));

        // Reload clear drops the overrides with the rest of the held result.
        FacetCustomSky.clear();
        assertEquals(vanillaSun, FacetCustomSky.sunTexture(0, vanillaSun));
        assertEquals(vanillaMoon, FacetCustomSky.moonTexture(-1, vanillaMoon));
    }

    @Test
    void packRelativePathsConvertToResourceLocations() {
        ResourceLocation loc = FacetCustomSky.toResourceLocation(
                "assets/minecraft/optifine/sky/world0/sky1.png");
        assertNotNull(loc);
        assertEquals("minecraft", loc.getNamespace());
        assertEquals("optifine/sky/world0/sky1.png", loc.getPath());

        ResourceLocation customNs = FacetCustomSky.toResourceLocation(
                "assets/mymod/mcpatcher/sky/world-1/stars.png");
        assertNotNull(customNs);
        assertEquals("mymod", customNs.getNamespace());
        assertEquals("mcpatcher/sky/world-1/stars.png", customNs.getPath());

        assertNull(FacetCustomSky.toResourceLocation(null));
        assertNull(FacetCustomSky.toResourceLocation("   "));
    }

    @Test
    void ctmAtlasAndRenderGlobalAnchorMixinCarryCustomSkySeats() throws Exception {
        String ctmAtlas = readSource("org/soutalab/facet/forge/terrain/CtmAtlas.java");
        assertTrue(ctmAtlas.contains("FacetCustomSky.clear()"),
                "CtmAtlas.register must clear FacetCustomSky before reloading");
        assertTrue(ctmAtlas.contains("FacetCustomSky.install(source)"),
                "CtmAtlas.register must install Custom Sky from the merged PackResourceSource");

        String anchor = readSource("org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalAnchorMixin.java");
        assertTrue(anchor.contains("facet$renderCustomSky"),
                "RenderGlobalAnchorMixin must inject custom sky drawing into renderSky");
        assertTrue(anchor.contains("Lnet/minecraft/client/renderer/GlStateManager;func_179114_b(FFFF)V\", ordinal = 3, shift = At.Shift.AFTER"),
                "facet$renderCustomSky must target GlStateManager.rotate ordinal 3 (after -90 Y rotation)");
        assertTrue(anchor.contains("facet$suppressStarsWhenCustomSkyActive"),
                "RenderGlobalAnchorMixin must suppress vanilla stars when custom sky layers are active");
        assertTrue(anchor.contains("Lnet/minecraft/client/multiplayer/WorldClient;func_72880_h(F)F"),
                "star suppression must target WorldClient.getStarBrightness");
    }

    private static String readSource(String relPath) throws Exception {
        Path[] candidates = {
                Paths.get("forge122/src/main/java").resolve(relPath),
                Paths.get("src/main/java").resolve(relPath),
                Paths.get("../forge122/src/main/java").resolve(relPath),
        };
        for (Path p : candidates) {
            if (Files.isRegularFile(p)) {
                return Files.readString(p).replace("\r\n", "\n");
            }
        }
        throw new IllegalStateException("source file not found: " + relPath);
    }

    // ---- Execution tests (issue #451) ----

    @Test
    void nullSeatsClearAndPassThroughInsteadOfFaulting() {
        ResourceLocation vanillaSun =
                new ResourceLocation("minecraft", "textures/environment/sun.png");
        FacetCustomSky.installResult(new SkyPackScanner.Result(
                Map.of(),
                Map.of(0, new SkyPackScanner.CelestialOverride(0,
                        "assets/minecraft/mcpatcher/sky/world0/sun.properties",
                        "assets/minecraft/mcpatcher/sky/world0/sun.png")),
                Map.of(), java.util.List.of()));
        assertFalse(vanillaSun.equals(FacetCustomSky.sunTexture(0, vanillaSun)));

        // A null pack / null result is the reload-with-nothing state: it clears.
        FacetCustomSky.install(null);
        assertEquals(vanillaSun, FacetCustomSky.sunTexture(0, vanillaSun));
        assertTrue(FacetCustomSky.currentResult().isEmpty());
        FacetCustomSky.installResult(null);
        assertTrue(FacetCustomSky.currentResult().isEmpty());

        // No world (menu, dimension switch): every world-keyed seat passes through.
        assertFalse(FacetCustomSky.hasSkyLayers((net.minecraft.world.World) null));
        assertEquals(vanillaSun,
                FacetCustomSky.sunTexture((net.minecraft.world.World) null, vanillaSun));
        assertEquals(vanillaSun,
                FacetCustomSky.moonTexture((net.minecraft.world.World) null, vanillaSun));
        FacetCustomSky.renderSky(null, null, 0.0f);
    }

    @Test
    void resolveCelestialFallsBackToVanillaOnUnconvertibleOverride() {
        ResourceLocation vanilla =
                new ResourceLocation("minecraft", "textures/environment/sun.png");
        assertEquals(vanilla, FacetCustomSky.resolveCelestial(null, vanilla));
        // An assets path with no namespace segment cannot convert: vanilla stands.
        assertEquals(vanilla, FacetCustomSky.resolveCelestial(
                new SkyPackScanner.CelestialOverride(0, "sun.properties", "assets/sun.png"),
                vanilla));
        assertEquals(new ResourceLocation("minecraft", "mcpatcher/sky/world0/sun.png"),
                FacetCustomSky.resolveCelestial(
                        new SkyPackScanner.CelestialOverride(0, "sun.properties",
                                "assets/minecraft/mcpatcher/sky/world0/sun.png"),
                        vanilla));
        // A bare pack-relative path lands in the minecraft namespace, backslashes normalized.
        assertEquals(new ResourceLocation("minecraft", "sky/world0/sky1.png"),
                FacetCustomSky.toResourceLocation("sky\\world0\\sky1.png"));
        assertNull(FacetCustomSky.toResourceLocation("assets/minecraft/"),
                "an assets path with no file segment does not convert");
    }

    @Test
    void anchorMixinSeatsResolveByReflectionAnnotation() throws Exception {
        Class<?> anchor = Class.forName(
                "org.soutalab.facet.forge.mixin.core.terrain.RenderGlobalAnchorMixin",
                false, getClass().getClassLoader());
        java.lang.reflect.Method render = anchor.getDeclaredMethod(
                "facet$renderCustomSky", float.class, int.class,
                org.spongepowered.asm.mixin.injection.callback.CallbackInfo.class);
        org.spongepowered.asm.mixin.injection.Inject inject =
                render.getAnnotation(org.spongepowered.asm.mixin.injection.Inject.class);
        assertNotNull(inject, "facet$renderCustomSky must carry its @Inject");
        assertEquals(java.util.List.of("func_174976_a(FI)V"), java.util.Arrays.asList(inject.method()),
                "custom sky draws inside RenderGlobal.renderSky");
        assertEquals(1, inject.at().length);
        assertEquals("INVOKE", inject.at()[0].value());
        assertEquals("Lnet/minecraft/client/renderer/GlStateManager;func_179114_b(FFFF)V",
                inject.at()[0].target());
        assertEquals(3, inject.at()[0].ordinal(),
                "after the -90 Y rotation (ordinal 3), before the celestial rotation");
        assertEquals(org.spongepowered.asm.mixin.injection.At.Shift.AFTER, inject.at()[0].shift());

        java.lang.reflect.Method suppress = null;
        for (java.lang.reflect.Method method : anchor.getDeclaredMethods()) {
            if (method.getName().equals("facet$suppressStarsWhenCustomSkyActive")) {
                suppress = method;
            }
        }
        assertNotNull(suppress, "the star-suppression handler must exist");
        org.spongepowered.asm.mixin.injection.Redirect redirect =
                suppress.getAnnotation(org.spongepowered.asm.mixin.injection.Redirect.class);
        assertNotNull(redirect, "star suppression must be a @Redirect of the brightness read");
        assertEquals(java.util.List.of("func_174976_a(FI)V"),
                java.util.Arrays.asList(redirect.method()));
        assertEquals("Lnet/minecraft/client/multiplayer/WorldClient;func_72880_h(F)F",
                redirect.at().target(),
                "star suppression targets WorldClient.getStarBrightness");
        assertEquals(float.class, suppress.getReturnType());
    }
}
