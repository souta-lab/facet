package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The frame colour image's two layout contracts after it came to rest in
 * {@code COLOR_ATTACHMENT_OPTIMAL} (PR #551), measured as the acceptance leg's
 * VUID-vkCmdDraw-None-09600 pair on the validation screenshot capture:
 * <ul>
 *   <li>Its published name is not pair-marked. The pair mark is the standing
 *   {@code GENERAL} descriptor declaration, true only for images that rest in
 *   GENERAL; the frame image rests in the render layout, and the walk's pair
 *   arm serves no sampling transition, so a window sampling the name declared
 *   GENERAL against an image in the render layout. Unmarked, the name is a
 *   normal sampled name (SHADER_READ_ONLY declaration, walk-served).</li>
 *   <li>Reads that resolve to the frame image through {@code TextureCopyService}
 *   (the FBO-routed glReadPixels, the glGetTexImage name route and the
 *   texture-copy host route) name the owner's tracked layout as their resting
 *   layout. The GENERAL form's restore barrier landed the image in GENERAL
 *   behind the owner's record, and the next descriptor written from that
 *   record sampled an image no longer in it.</li>
 * </ul>
 * The publication and routed-read seats are device-bound, so those wiring pins remain
 * structural per AGENTS.md; the declared-layout decision and the owner's layout tracking
 * below execute directly. They prove the wiring, not a frame; the validation leg is the
 * measurement.
 */
class FrameImageLayoutContractTest {

    @Test
    void theFrameTexturePublicationDoesNotPairMark() throws IOException {
        String source = presentSource();
        int method = source.indexOf("void facet$publishFrameTexture(int glTextureName, long image, long view,");
        assertTrue(method >= 0, "the frame texture publication is present");
        int methodEnd = source.indexOf("\n    }", method);
        assertTrue(methodEnd > method, "the publication body is delimited");
        String body = source.substring(method, methodEnd);
        int mark = body.indexOf("notePairImage(");
        assertTrue(mark >= 0, "the publication still marks genuine pair images");
        String markCall = body.substring(mark, body.indexOf(";", mark));
        assertFalse(markCall.contains("colorImage()"),
                "the pair mark must not be conditioned on the frame image: its standing GENERAL "
                        + "declaration is false for an image resting in the render layout");
        assertTrue(markCall.contains("isChainPairColorImage"),
                "the pair mark still covers the chain pair images");
    }

    @Test
    void thePublishedDeclaredLayoutNamesTheRestingLayout() {
        // q-facet-v040-0404: a published wrapper born declaring GENERAL for the frame image is the
        // recorded-layout half of the title-screen VUID-vkCmdDraw-None-09600 pair.
        org.junit.jupiter.api.Assertions.assertEquals(GllessFrameTarget.COLOR_RENDER_LAYOUT,
                PresentSwapchain.facet$publishedDeclaredLayout(true),
                "the frame image's published wrapper declares the layout the image rests in");
        org.junit.jupiter.api.Assertions.assertEquals(
                org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL,
                PresentSwapchain.facet$publishedDeclaredLayout(false),
                "pair publications keep the GENERAL declaration of the pair contract");
    }

    @Test
    void thePublicationPublishesWithTheDeclaredLayout() throws IOException {
        // The registry pin below spans the signature's line break, so the read is normalised to LF:
        // a CRLF checkout (Windows CI) carries the same signature with \r\n and must not defeat the pin.
        String source = presentSource();
        assertTrue(source.contains("facet$publishedDeclaredLayout(frameImage)"),
                "the frame texture publication publishes through the declared-layout decision");
        String registry = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java"))
                .replace("\r\n", "\n");
        assertTrue(registry.contains("publishExternalImage(int glTextureId, long image, long view, int width,"
                        + " int height,\n            int declaredLayout)"),
                "the registry offers the declared-layout publication overload");
        assertTrue(registry.contains("shareExternal(this.context, image, view, width, height, declaredLayout)"),
                "the overload passes the declared layout to the wrapper it builds");
    }

    @Test
    void theRoutedReadsNameTheFrameImagesRestingLayout() throws IOException {
        String source = copyServiceSource();
        assertTrue(source.contains("private int facet$readRestingLayout(long image)"),
                "the resting-layout decision exists");
        assertTrue(source.contains("image == this.host.frameTarget().colorImage()"),
                "the decision keys on the frame target's current colour image");
        assertTrue(source.contains("this.host.frameTarget().colorImageLayout()"),
                "the decision answers the owner's tracked layout for that image");
        int uses = source.split("facet\\$readRestingLayout\\(image\\)", -1).length - 1;
        assertTrue(uses >= 3,
                "the texture-copy host route, glReadPixels and glGetTexImage all read through the "
                        + "decision (found " + uses + ")");
    }

    private static String presentSource() throws IOException {
        return Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java"));
    }

    private static String copyServiceSource() throws IOException {
        return Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java"));
    }

    private static Path findRepoFile(String relative) {
        Path dir = Paths.get("").toAbsolutePath();
        for (int i = 0; i < 8 && dir != null; i++) {
            Path candidate = dir.resolve(relative);
            if (Files.exists(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("repo file not found from the test working directory: " + relative);
    }

    @Test
    void theRestingLayoutIsNeitherGeneralNorShaderReadOnly() {
        org.junit.jupiter.api.Assertions.assertEquals(
                org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                GllessFrameTarget.COLOR_RENDER_LAYOUT,
                "the frame image rests in the colour-attachment layout");
        assertFalse(GllessFrameTarget.COLOR_RENDER_LAYOUT
                        == org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL,
                "the resting layout is not the pair contract's GENERAL declaration");
        assertFalse(PresentSwapchain.facet$publishedDeclaredLayout(true)
                        == PresentSwapchain.facet$publishedDeclaredLayout(false),
                "frame and pair publications declare different layouts");
    }

    @Test
    void theOwnerTracksTheLayoutTheRoutedReadsName() throws Exception {
        GllessFrameTarget target = TestInstances.allocate(GllessFrameTarget.class);
        target.noteColorImageLayout(GllessFrameTarget.COLOR_RENDER_LAYOUT);
        org.junit.jupiter.api.Assertions.assertEquals(GllessFrameTarget.COLOR_RENDER_LAYOUT,
                target.colorImageLayout(),
                "the owner's record answers the resting layout the routed reads restore to");
        target.noteColorImageLayout(org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL);
        org.junit.jupiter.api.Assertions.assertEquals(
                org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL, target.colorImageLayout(),
                "the record follows the latest noted layout, never a stale one");
    }

    @Test
    void theRegistryOffersBothPublicationShapes() throws Exception {
        org.junit.jupiter.api.Assertions.assertNotNull(VulkanTextureRegistry.class.getMethod(
                        "publishExternalImage", int.class, long.class, long.class, int.class, int.class),
                "the plain publication shape remains");
        org.junit.jupiter.api.Assertions.assertNotNull(VulkanTextureRegistry.class.getMethod(
                        "publishExternalImage", int.class, long.class, long.class, int.class, int.class,
                        int.class),
                "the declared-layout publication shape the frame image uses remains");
    }
}
