package org.soutalab.facet.vulkan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression contract for issue #1560: game/mod side FBOs (such as GregTech Bloom's
 * PingPongBuffer / DownSample / UpSample framebuffers) must realize through
 * {@link VulkanDirectGlSink} using published external color images, prepare external
 * samplers (including {@code mainFBO}) instead of refusing them, and restore
 * {@code main.colorImage()} back to {@code main.colorLayout()} after side-FBO draws.
 */
class DirectGlExternalFboContractTest {

    private static final String SINK_SOURCE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDirectGlSink.java";

    @Test
    void frameBridgeRegistersPublishesAndClearsFramebufferColorPublisher() {
        AtomicInteger requested = new AtomicInteger();
        try {
            DirectGlFrameBridge.unbindFrame();
            assertFalse(DirectGlFrameBridge.hasFramebufferColorTexturePublisher());
            assertFalse(DirectGlFrameBridge.publishFramebufferColorTexture(50473));

            DirectGlFrameBridge.registerFramebufferColorTexturePublisher(id -> {
                requested.set(id);
                return id == 50473;
            });
            assertTrue(DirectGlFrameBridge.hasFramebufferColorTexturePublisher());
            assertTrue(DirectGlFrameBridge.publishFramebufferColorTexture(50473));
            assertEquals(50473, requested.get());
            assertFalse(DirectGlFrameBridge.publishFramebufferColorTexture(17));
            assertEquals(17, requested.get());
        } finally {
            DirectGlFrameBridge.unbindFrame();
        }
        assertFalse(DirectGlFrameBridge.hasFramebufferColorTexturePublisher());
    }

    @Test
    void sinkAcceptsExternalColorAttachmentsPreparesExternalSamplersAndRestoresMainLayout() throws IOException {
        String source = Files.readString(findRepoFile(SINK_SOURCE));

        assertTrue(source.contains("resolveExternalColorAttachment((int) colorTextureId)"),
                "createFramebuffer must accept published external FBO color attachments");
        assertTrue(source.contains("color.externalTexture().ensureHandBackLayout(cmd, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)"),
                "beginSideRendering must transition external color attachments to COLOR_ATTACHMENT_OPTIMAL");
        assertTrue(source.contains("color.externalTexture().ensureSampledLayout(cmd)"),
                "finishSideRendering must transition external color attachments back to their sampling layout");
        assertFalse(source.contains("was not prepared for sampling"),
                "resolveSamplers must prepare external samplers rather than refusing them");
        assertTrue(source.contains("prepareExternalSamplers(cmd, samplers, mainImages)"),
                "submitDraw must prepare external samplers before drawing");
        assertTrue(source.contains("mainSampledTexture.ensureHandBackLayout(cmd, mainImages.colorLayout())"),
                "submitDraw must restore main.colorImage() back to main.colorLayout() in finally");
        assertTrue(source.contains("this.textures.existingExternal(glTextureId)"),
                "external color attachment resolution must read externalImages, not entries-only existing()");
        assertTrue(source.contains("this.textures.existingExternal((int) id)"),
                "resolveSamplers must check externalImages before falling back to mirror creation");
        assertTrue(source.contains("textures.existingExternal(color.externalGlTextureId()) != color.externalTexture()"),
                "stale external attachment check must compare against externalImages");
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
