package org.soutalab.facet.forge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Test;

/**
 * Item 29(b): the hand bracket's opening re-supplies the render view entity's
 * own light-map pair, pinned at the source seam (same form as
 * {@link PackFogSeatPinTest}). First-person model draws that carry no
 * brightness of their own (GVCR2's gun meshes) otherwise shade with the
 * mirror's stale residue and render bright at night. The behavioural half -
 * the gun's texel falling into the night terrain domain in the leg774 scene,
 * without over-darkening at day - is a fixture-leg matter; what the offline
 * suite pins is that the seed sits at the hand pass' head, reads the render
 * view entity's packed pair, and supplies it through the one existing
 * forwarding seat ({@code OpenGlHelper.setLightmapTextureCoords}, whose head
 * hook in LightmapCoordsMixin forwards to the backend and the GLSM mirror).
 * Structural pin (AGENTS.md): the mixin seat itself is frame-bound, so its
 * shape is the contract; the GLSM mirror it forwards into is executed below.
 */
class HandLightmapSeedPinTest {

    private static final String MIXIN =
            "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/EntityRendererMixin.java";

    private static String source(String repoRelative) throws Exception {
        return Files.readString(findRepoFile(repoRelative, "../" + repoRelative))
                .replace("\r\n", "\n");
    }

    private static Path findRepoFile(String direct, String fromModule) {
        Path directPath = Paths.get(direct);
        if (Files.exists(directPath)) {
            return directPath;
        }
        Path modulePath = Paths.get(fromModule);
        if (Files.exists(modulePath)) {
            return modulePath;
        }
        return directPath;
    }

    /** The body of one method: from its declaration marker to the next marker. */
    private static String bodyBetween(String text, String startMarker, String endMarker) {
        int start = text.indexOf(startMarker);
        assertTrue(start >= 0, "marker not found: " + startMarker);
        int end = text.indexOf(endMarker, start + startMarker.length());
        assertTrue(end > start, "end marker not found after: " + startMarker);
        return text.substring(start, end);
    }

    @Test
    void theHandBracketOpensWithThePlayerLightmapSeed() throws Exception {
        String mixin = source(MIXIN);
        int hook = mixin.indexOf("private void facet$handPassTimedBegin(");
        assertTrue(hook >= 0, "the hand bracket HEAD hook was not found");
        String head = mixin.substring(0, hook);
        assertTrue(head.contains("@Inject(method = \"func_78476_b\", at = @At(\"HEAD\"), require = 0)"),
                "the hand bracket does not open at renderHand (func_78476_b) HEAD");
        String begin = bodyBetween(mixin,
                "private void facet$handPassTimedBegin", "facet$handPassTimedEnd");
        int timing = begin.indexOf("FramePassTimings.begin(\"hand\")");
        int seedCall = begin.indexOf("facet$seedHandLightmapFromPlayer();");
        assertTrue(timing >= 0 && seedCall > timing,
                "the seed does not run inside the hand bracket, after it opens");

        String seed = bodyBetween(mixin,
                "private static void facet$seedHandLightmapFromPlayer", "A hint must never break the frame.");
        assertTrue(seed.contains("getRenderViewEntity()"),
                "the seed does not read the render view entity");
        assertTrue(seed.contains("if (viewEntity == null)"),
                "the seed must stand down when there is no render view entity");
        assertTrue(seed.contains("viewEntity.getBrightnessForRender()"),
                "the seed does not read the entity's packed brightness pair");
        assertTrue(seed.contains("packed & 0xFFFF") && seed.contains("(packed >> 16) & 0xFFFF"),
                "the seed does not unpack the block/sky pair the way vanilla's hand supply does");
        assertTrue(seed.contains("OpenGlHelper.setLightmapTextureCoords(")
                        && seed.contains("OpenGlHelper.lightmapTexUnit"),
                "the seed does not supply the pair through the existing forwarding seat");
    }

    @Test
    void lightmapMirrorHoldsTheSeededPairOnUnit1Only() {
        float beforeX = org.soutalab.facet.glcompat.GLStateManager.getLastBrightnessX();
        float beforeY = org.soutalab.facet.glcompat.GLStateManager.getLastBrightnessY();
        try {
            // The packed pair the seed unpacks: block light in the low half,
            // sky light in the high half (vanilla's getBrightnessForRender).
            int packed = (240 << 16) | 96;
            org.soutalab.facet.glcompat.GLSMCurrentAttribs.setLightmapTextureCoords(
                    org.lwjgl.opengl.GL13.GL_TEXTURE1,
                    (float) (packed & 0xFFFF), (float) ((packed >> 16) & 0xFFFF));
            assertEquals(96.0f,
                    org.soutalab.facet.glcompat.GLStateManager.getLastBrightnessX(), 0.0f);
            assertEquals(240.0f,
                    org.soutalab.facet.glcompat.GLStateManager.getLastBrightnessY(), 0.0f);
            // Unit 0 coordinates are not the light map: they must not move it.
            org.soutalab.facet.glcompat.GLSMCurrentAttribs.setLightmapTextureCoords(
                    org.lwjgl.opengl.GL13.GL_TEXTURE0, 1.0f, 2.0f);
            assertEquals(96.0f,
                    org.soutalab.facet.glcompat.GLStateManager.getLastBrightnessX(), 0.0f);
            assertEquals(240.0f,
                    org.soutalab.facet.glcompat.GLStateManager.getLastBrightnessY(), 0.0f);
            // A later supply overwrites the residue: a renderer that supplies
            // its own coordinate inside the hand section is unaffected.
            org.soutalab.facet.glcompat.GLSMCurrentAttribs.setLightmapTextureCoords(
                    org.lwjgl.opengl.GL13.GL_TEXTURE1, 240.0f, 240.0f);
            assertEquals(240.0f,
                    org.soutalab.facet.glcompat.GLStateManager.getLastBrightnessX(), 0.0f);
        } finally {
            org.soutalab.facet.glcompat.GLSMCurrentAttribs.setLightmapTextureCoords(
                    org.lwjgl.opengl.GL13.GL_TEXTURE1, beforeX, beforeY);
        }
    }

    @Test
    void packedBrightnessUnpacksBlockAndSkyHalvesIndependently() {
        int[][] cases = {{0, 0}, {240, 0}, {0, 240}, {240, 240}, {96, 160}};
        for (int[] c : cases) {
            int packed = (c[1] << 16) | c[0];
            assertEquals(c[0], packed & 0xFFFF);
            assertEquals(c[1], (packed >> 16) & 0xFFFF);
        }
    }
}
