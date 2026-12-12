package org.soutalab.facet.forge.mixin;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The renderSky sub-stage anchors (render-stage subdivision, EXE-08):
 * {@code RenderGlobalAnchorMixin} brackets each vanilla sub-draw of
 * {@code RenderGlobal.renderSky} (func_174976_a) with the matching
 * FramePassTimings sky sub-section, so the Lane 2 capture seat can read the
 * sub-stage of the draw being submitted. The ordinals are load-bearing -
 * they count the sub-draws in the order the decompiled vanilla body issues
 * them:
 * <ul>
 * <li>Tessellator draw (func_78381_a): 0 = sunset fan, 1 = sun, 2 = moon,
 * 3 = the void's black box;</li>
 * <li>GlStateManager callList (func_179148_o): 0 = dome, 1 = stars,
 * 2 = the void's below-horizon list, 3 = the horizon plane (no bracket -
 * the plain SKY stage);</li>
 * <li>VertexBuffer drawArrays (func_177358_a, the useVBOs path): 0 = dome,
 * 1 = stars, 2 = the void's below-horizon buffer;</li>
 * <li>TextureManager bindTexture (func_110577_a): 0 = sun, 1 = moon
 * phases;</li>
 * <li>GlStateManager shadeModel (func_179103_j): 0 = the GL_SMOOTH (7425)
 * the sunset fan block opens with.</li>
 * </ul>
 * A drift in any ordinal silently re-stages a neighbouring sub-draw (the
 * moon read as the sun), so the whole set is pinned here against the mixin
 * source, beside the count of brackets each sub-section opens.
 * <p>
 * Structural pin per AGENTS.md: the injection ordinals are game-bound shape
 * (they count calls inside vanilla's renderSky body) and stay source-form,
 * explicitly labelled as such; what the brackets open - the sub-stage the
 * capture seat reads - and the celestial substitution's vanilla passthrough
 * execute below against the production seats directly.
 */
class RenderSkySubStageAnchorTest {

    private static final String DRAW =
            "Lnet/minecraft/client/renderer/Tessellator;func_78381_a()V";
    private static final String CALL_LIST =
            "Lnet/minecraft/client/renderer/GlStateManager;func_179148_o(I)V";
    private static final String DRAW_ARRAYS =
            "Lnet/minecraft/client/renderer/vertex/VertexBuffer;func_177358_a(I)V";
    private static final String BIND_TEXTURE =
            "Lnet/minecraft/client/renderer/texture/TextureManager;"
                    + "func_110577_a(Lnet/minecraft/util/ResourceLocation;)V";
    private static final String SHADE_MODEL =
            "Lnet/minecraft/client/renderer/GlStateManager;func_179103_j(I)V";

    @Test
    void everySubDrawCarriesItsBracket() throws Exception {
        String text = anchorSource();
        // Sunset: opens at the fan block's shadeModel, closes after its draw.
        assertAnchor(text, SHADE_MODEL, 0, false, "facet$skySunsetBegin");
        assertAnchor(text, DRAW, 0, true, "facet$skySunsetEnd");
        // Sun and moon: open at their texture bind, close after their draw.
        assertAnchor(text, BIND_TEXTURE, 0, true, "facet$skySunBegin");
        assertAnchor(text, DRAW, 1, true, "facet$skySunEnd");
        assertAnchor(text, BIND_TEXTURE, 1, true, "facet$skyMoonBegin");
        assertAnchor(text, DRAW, 2, true, "facet$skyMoonEnd");
        // Stars: around the list call and around the VBO draw.
        assertAnchor(text, CALL_LIST, 1, false, "facet$skyStarsListBegin");
        assertAnchor(text, CALL_LIST, 1, true, "facet$skyStarsListEnd");
        assertAnchor(text, DRAW_ARRAYS, 1, false, "facet$skyStarsVboBegin");
        assertAnchor(text, DRAW_ARRAYS, 1, true, "facet$skyStarsVboEnd");
        // Void: around the below-horizon list call, the VBO draw, and the
        // black box draw.
        assertAnchor(text, CALL_LIST, 2, false, "facet$skyVoidListBegin");
        assertAnchor(text, CALL_LIST, 2, true, "facet$skyVoidListEnd");
        assertAnchor(text, DRAW_ARRAYS, 2, false, "facet$skyVoidVboBegin");
        assertAnchor(text, DRAW_ARRAYS, 2, true, "facet$skyVoidVboEnd");
        assertAnchor(text, DRAW, 3, false, "facet$skyVoidBoxBegin");
        assertAnchor(text, DRAW, 3, true, "facet$skyVoidBoxEnd");
    }

    @Test
    void celestialBindsCarryTheCustomSkySubstitution() throws Exception {
        String text = anchorSource();
        // The Custom Sky sun/moon texture substitution wraps exactly the two
        // bindTexture anchors (ordinal 0 = sun, 1 = moon phases) - the same
        // calls the skySun/skyMoon brackets open on - and no other bind.
        assertWrap(text, BIND_TEXTURE, 0, "facet$skySunTexture");
        assertWrap(text, BIND_TEXTURE, 1, "facet$skyMoonTexture");
        assertEquals(2, occurrences(text, "@WrapOperation(method = \"func_174976_a(FI)V\""));
        assertTrue(text.contains("FacetCustomSky.sunTexture(this.world, location)"),
                "sun wrap must resolve through FacetCustomSky.sunTexture");
        assertTrue(text.contains("FacetCustomSky.moonTexture(this.world, location)"),
                "moon wrap must resolve through FacetCustomSky.moonTexture");
    }

    private static void assertWrap(String text, String target, int ordinal, String handler) {
        String point = "target = \"" + target + "\", ordinal = " + ordinal + "), require = 0)";
        assertTrue(text.contains(point),
                "missing wrap point " + point + " for " + handler);
        assertTrue(text.contains("private void " + handler
                        + "(TextureManager instance, ResourceLocation location"),
                "missing wrap handler " + handler);
    }

    @Test
    void packSkyHorizonEnclosureAnchorsBeforeUpperSkyDome() throws Exception {
        String text = anchorSource();
        assertAnchor(text, CALL_LIST, 0, false, "facet$packSkyHorizonListBackdrop");
        assertAnchor(text, DRAW_ARRAYS, 0, false, "facet$packSkyHorizonVboBackdrop");
        assertTrue(text.contains("ShaderPackRuntime.builtInPackActive()"),
                "pack sky horizon enclosure must be gated on builtInPackActive()");
    }

    @Test
    void theBracketsOpenAndCloseTheMatchingSubSections() throws Exception {
        String text = anchorSource();
        assertEquals(1, occurrences(text, "FramePassTimings.begin(\"skySunset\")"));
        assertEquals(1, occurrences(text, "FramePassTimings.end(\"skySunset\")"));
        assertEquals(1, occurrences(text, "FramePassTimings.begin(\"skySun\")"));
        assertEquals(1, occurrences(text, "FramePassTimings.end(\"skySun\")"));
        assertEquals(1, occurrences(text, "FramePassTimings.begin(\"skyMoon\")"));
        assertEquals(1, occurrences(text, "FramePassTimings.end(\"skyMoon\")"));
        // Stars and void each have one bracket pair per draw form (list + VBO),
        // and the void a third pair for the black box.
        assertEquals(2, occurrences(text, "FramePassTimings.begin(\"skyStars\")"));
        assertEquals(2, occurrences(text, "FramePassTimings.end(\"skyStars\")"));
        assertEquals(3, occurrences(text, "FramePassTimings.begin(\"skyVoid\")"));
        assertEquals(3, occurrences(text, "FramePassTimings.end(\"skyVoid\")"));
    }

    @Test
    void eachSubSectionBracketOpensItsOwnSubStage() {
        // Execution: the names the anchors bracket are the names the capture
        // seat reads back, one sub-stage per sub-draw, NONE outside all.
        assertEquals(org.soutalab.facet.core.shader.Lane2CaptureLedger.SkySubStage.NONE,
                org.soutalab.facet.vulkan.FramePassTimings.skySubStage());
        String[][] sections = {
                {"skySunset", "SUNSET"}, {"skySun", "SUN"}, {"skyMoon", "MOON"},
                {"skyStars", "STARS"}, {"skyVoid", "VOID"},
        };
        for (String[] section : sections) {
            org.soutalab.facet.vulkan.FramePassTimings.begin(section[0]);
            try {
                assertEquals(
                        org.soutalab.facet.core.shader.Lane2CaptureLedger.SkySubStage
                                .valueOf(section[1]),
                        org.soutalab.facet.vulkan.FramePassTimings.skySubStage(),
                        section[0] + " opens the " + section[1] + " sub-stage");
            } finally {
                org.soutalab.facet.vulkan.FramePassTimings.end(section[0]);
            }
        }
        assertEquals(org.soutalab.facet.core.shader.Lane2CaptureLedger.SkySubStage.NONE,
                org.soutalab.facet.vulkan.FramePassTimings.skySubStage(),
                "every bracket closed again: no sub-stage leaks into the next draw");
    }

    @Test
    void celestialSubstitutionPassesVanillaThroughWithoutAWorld() {
        // Execution: with no world to key a pack override on, both wraps bind
        // exactly the vanilla texture they were handed.
        net.minecraft.util.ResourceLocation sun =
                new net.minecraft.util.ResourceLocation("minecraft", "textures/environment/sun.png");
        net.minecraft.util.ResourceLocation moon = new net.minecraft.util.ResourceLocation(
                "minecraft", "textures/environment/moon_phases.png");
        assertSame(sun, org.soutalab.facet.forge.mcpatcher.FacetCustomSky
                .sunTexture((net.minecraft.world.World) null, sun));
        assertSame(moon, org.soutalab.facet.forge.mcpatcher.FacetCustomSky
                .moonTexture((net.minecraft.world.World) null, moon));
    }

    @Test
    void exactlyTwoWrapOperationsRideRenderSky() throws Exception {
        // Reflection over the loaded (not game-applied) mixin, beside the
        // source pins: the sun/moon substitution is the only wrap on
        // renderSky, so no third bind is silently substituted.
        Class<?> mixin = Class.forName(
                "org.soutalab.facet.forge.mixin.core.terrain.RenderGlobalAnchorMixin",
                false, RenderSkySubStageAnchorTest.class.getClassLoader());
        int wraps = 0;
        for (java.lang.reflect.Method method : mixin.getDeclaredMethods()) {
            var wrap = method.getAnnotation(
                    com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation.class);
            if (wrap != null && java.util.Arrays.asList(wrap.method())
                    .contains("func_174976_a(FI)V")) {
                wraps++;
                assertEquals(1, wrap.at().length);
                assertEquals(BIND_TEXTURE, wrap.at()[0].target(),
                        "every renderSky wrap rides a celestial bind");
            }
        }
        assertEquals(2, wraps, "the sun and moon wraps, and no other");
    }

    private static void assertAnchor(String text, String target, int ordinal,
                                     boolean after, String handler) {
        String point = "target = \"" + target + "\", ordinal = " + ordinal
                + (after ? ", shift = At.Shift.AFTER" : "");
        assertTrue(text.contains(point),
                "missing injection point " + point + " for " + handler);
        assertTrue(text.contains("private void " + handler + "(float partialTicks, int pass"),
                "missing handler " + handler + " with renderSky's own arguments");
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
    }

    private static String anchorSource() throws Exception {
        String packagePath = "org/soutalab/facet/forge/mixin";
        Path[] candidates = {
                Paths.get("forge122/src/main/java").resolve(packagePath),
                Paths.get("src/main/java").resolve(packagePath),
                Paths.get("../forge122/src/main/java").resolve(packagePath),
        };
        for (Path candidate : candidates) {
            Path source = candidate.resolve(
                    Paths.get("core", "terrain", "RenderGlobalAnchorMixin.java"));
            if (Files.isRegularFile(source)) {
                return Files.readString(source).replace("\r\n", "\n");
            }
        }
        throw new IllegalStateException("RenderGlobalAnchorMixin.java not found");
    }
}
