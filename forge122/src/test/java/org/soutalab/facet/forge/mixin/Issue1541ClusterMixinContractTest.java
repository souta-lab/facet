package org.soutalab.facet.forge.mixin;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Mixin seat contracts for the #1541 / #1542 / #1545 cluster.
 */
class Issue1541ClusterMixinContractTest {

    private static String source(String relative) throws IOException {
        Path[] candidates = {
                Paths.get("forge122/src/main/java").resolve(relative),
                Paths.get("src/main/java").resolve(relative),
                Paths.get("../forge122/src/main/java").resolve(relative),
        };
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                return Files.readString(candidate).replace("\r\n", "\n");
            }
        }
        return Files.readString(candidates[0]);
    }

    @Test
    void entityRendererSnapshotsWorldDepthForHiZAfterDispatchRenderLast() throws IOException {
        String mixin = source("org/soutalab/facet/forge/mixin/core/EntityRendererMixin.java");
        int start = mixin.indexOf("private void facet$wpRenderLastTimedEnd(");
        assertTrue(start >= 0, "facet$wpRenderLastTimedEnd must exist");
        int end = mixin.indexOf("@Inject", start);
        String body = mixin.substring(start, end > start ? end : mixin.length());
        int timingEnd = body.indexOf("FramePassTimings.end(\"wpRenderLast\");");
        int snapshot = body.indexOf("backend.snapshotWorldDepthForHiZ();");
        assertTrue(timingEnd >= 0 && snapshot > timingEnd,
                "#1542: vanilla Hi-Z world depth snapshot must run right after dispatchRenderLast, before clear(256)+renderHand");
    }

    @Test
    void entityRendererHandBracketSavesAndRestoresLightmapAndGlState() throws IOException {
        String mixin = source("org/soutalab/facet/forge/mixin/core/EntityRendererMixin.java");

        int beginStart = mixin.indexOf("private void facet$handPassTimedBegin(");
        assertTrue(beginStart >= 0);
        int beginEnd = mixin.indexOf("private static int facet$handLightLastPacked", beginStart);
        String beginBody = mixin.substring(beginStart, beginEnd > beginStart ? beginEnd : mixin.length());
        int saveX = beginBody.indexOf("facet$handSavedLightmapX");
        int seed = beginBody.indexOf("facet$seedHandLightmapFromPlayer();");
        assertTrue(saveX >= 0 && seed > saveX,
                "#1541/#1545: pre-hand lightmap state must be saved before seeding hand lightmap");

        int endStart = mixin.indexOf("private void facet$handPassTimedEnd(");
        assertTrue(endStart >= 0);
        int endEnd = mixin.indexOf("private void ", endStart + 20);
        String endBody = mixin.substring(endStart, endEnd > endStart ? endEnd : mixin.length());
        assertTrue(endBody.contains("OpenGlHelper.setLightmapTextureCoords("),
                "#1541/#1545: hand RETURN must restore lightmap coords via setLightmapTextureCoords");
        assertTrue(endBody.contains("backend.setLightmapUnitEnabled(this.facet$handSavedLightmapUnitEnabled)"),
                "#1541/#1545: hand RETURN must restore lightmapUnitEnabled");
        assertTrue(endBody.contains("GlStateManager.colorMask(true, true, true, true)"),
                "#1541: hand RETURN must restore colorMask");
        assertTrue(endBody.contains("GlStateManager.depthMask(true)"),
                "#1541: hand RETURN must restore depthMask");
    }

    @Test
    void renderItemReplayRestoresLightmapViaDualForwardInsteadOfDirectFieldWrites() throws IOException {
        String mixin = source("org/soutalab/facet/forge/mixin/core/RenderItemMixin.java");
        int start = mixin.indexOf("private void facet$replay(");
        assertTrue(start >= 0, "facet$replay must exist");
        int end = mixin.indexOf("private static BufferBuilder facet$scratch()", start);
        String body = mixin.substring(start, end > start ? end : mixin.length());
        assertFalse(body.contains("OpenGlHelper.lastBrightnessX ="),
                "#1545: facet$replay must not bypass LightmapCoordsMixin with direct lastBrightnessX writes");
        assertFalse(body.contains("OpenGlHelper.lastBrightnessY ="),
                "#1545: facet$replay must not bypass LightmapCoordsMixin with direct lastBrightnessY writes");
        assertTrue(body.contains("OpenGlHelper.setLightmapTextureCoords(OpenGlHelper.lightmapTexUnit, lastBl, lastSl)"),
                "#1545: facet$replay must restore per-segment lightmap via setLightmapTextureCoords");
    }
}
