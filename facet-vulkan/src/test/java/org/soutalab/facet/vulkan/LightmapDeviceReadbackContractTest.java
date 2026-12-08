package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source contracts for q-facet-v040-0904: the binding-7 device readback must
 * read the funnel's own light map mirror (the object whose view the terrain
 * pass is handed), from the refresh seat, after the refresh's re-supply ran,
 * and only through the per-level device readback - never by transitioning a
 * level out of its sampling layout for the diagnostic. The behavioural proof
 * is the readback leg itself (FACET_BINDING7_READBACK nonzeroTexels against
 * the CPU census's 256/256).
 */
class LightmapDeviceReadbackContractTest {

    private static final String READ_SIDE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java";
    private static final String READBACK =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightmapDeviceReadback.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
    }

    private static String window(String text, String anchor, int length) {
        int start = text.indexOf(anchor);
        assertTrue(start >= 0, "anchor is present: " + anchor);
        return text.substring(start, Math.min(text.length(), start + length));
    }

    @Test
    void theReadbackRunsAtTheRefreshSeatAfterTheReSupply() throws IOException {
        String body = window(read(READ_SIDE), "private void refreshLightmapMirror()", 6000);
        int resupply = body.indexOf("funnel.facet$refreshLightmapContent();");
        int readback = body.indexOf("LightmapDeviceReadback.noteRefresh(funnel.lightmapTexture);");
        assertTrue(resupply >= 0, "the refresh still re-supplies the owner's current pixels");
        assertTrue(readback > resupply,
                "the device readback samples the mirror after this frame's re-supply");
    }

    @Test
    void theReadbackReadsLevelZeroFromTheDeviceAndRespectsTheSamplingLayout() throws IOException {
        String body = read(READBACK);
        assertTrue(body.contains("mirror.facet$readLevel(0)"),
                "the readback goes through the device readback of level 0");
        assertTrue(body.contains("VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL"),
                "levels outside the sampling layout are reported, not transitioned");
        assertTrue(body.contains("FACET_BINDING7_READBACK"),
                "the instrument prints its census line under its own name");
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }
}
