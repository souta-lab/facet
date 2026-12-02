package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for R-287 Neon B §4: {@code TextureCopyService.facet$getTexImage} must apply the same
 * borrowed-present-image row-order conversion ({@code PresentFlip.flipY} + {@code PresentFlip.reverseRows})
 * as {@code facet$readPixels}, so screenshots taken via {@code glGetTexImage} on a borrowed swapchain
 * image are returned in GL bottom-first row order rather than upside-down.
 */
final class TextureCopyServiceGetTexImageFlipContractTest {

    @Test
    void getTexImageAppliesBorrowedFrameImageFlip() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java"));
        int start = source.indexOf("public boolean facet$getTexImage(");
        int end = source.indexOf("private int getTexImageServes;", start);
        assertTrue(start > 0 && end > start, "facet$getTexImage body must be locatable");
        String body = source.substring(start, end);
        assertTrue(body.contains("facet$borrowedFrameImage(image)"),
                "facet$getTexImage must check facet$borrowedFrameImage(image)");
        assertTrue(body.contains("PresentFlip.flipY("),
                "facet$getTexImage must flip Y when reading a borrowed frame image");
        assertTrue(body.contains("PresentFlip.reverseRows("),
                "facet$getTexImage must reverse rows when reading a borrowed frame image");
    }
}
