package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.PresentFlip;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the PresentFlip Y-axis contract for the Hi-Z occlusion pyramid:
 *
 * <p>When vanilla direct-present borrows the swapchain image ({@code PresentFlip}), terrain
 * renders into color and depth with a negative-height Vulkan viewport
 * ({@code y = H, height = -H}), placing display top ({@code ndc.y = +1}) at memory row 0
 * ({@code uv.y = 0}) and display bottom ({@code ndc.y = -1}) at row {@code H - 1}
 * ({@code uv.y = 1}). Pack {@code depthtex0} and owned targets stay in GL order
 * ({@code y = 0, height = +H}), where {@code ndc.y = -1} maps to row 0.
 *
 * <p>Without flipping {@code uv.y} when the pyramid was built from a {@code PresentFlip} depth
 * buffer, distant terrain chunks above the screen center ({@code ndc.y > 0}) sampled the lower
 * half of the depth buffer (close foreground ground) and were falsely occluded / flickered.
 */
class HiZPresentFlipUvContractTest {

    private static double shaderUvY(double ndcY, int prevCamSectionW) {
        double uvY = ndcY * 0.5 + 0.5;
        if (prevCamSectionW < 0) {
            uvY = 1.0 - uvY;
        }
        return uvY;
    }

    /** Normalized Vulkan framebuffer Y under VkViewport(y, height) for a given NDC y. */
    private static double vulkanViewportUvY(double ndcY, float viewportY, float viewportHeight, int frameHeight) {
        double fbY = viewportY + (viewportHeight * 0.5) * ndcY + (viewportHeight * 0.5);
        return fbY / frameHeight;
    }

    @Test
    void activeFlagEncodesInactiveGlOrderAndDisplayOrder() {
        assertEquals(0, Lane1TerrainFrontend.hiZActiveFlag(false, false));
        assertEquals(0, Lane1TerrainFrontend.hiZActiveFlag(false, true));
        assertEquals(1, Lane1TerrainFrontend.hiZActiveFlag(true, false));
        assertEquals(-1, Lane1TerrainFrontend.hiZActiveFlag(true, true));
    }

    @Test
    void allHiZConsumersCarryPresentFlipUvBranch() {
        String[] shaders = {
                Lane1Shaders.CULL_COMPUTE,
                Lane1Shaders.CULL_COMPUTE_REGIONS,
                Lane1Shaders.CULL_COMPUTE_TWO_STAGE,
                Lane1Shaders.OCCLUSION_BOX_COMPUTE
        };
        for (String shader : shaders) {
            assertTrue(shader.contains("if (hiz.prevCamSection.w < 0)"),
                    "Missing PresentFlip flag check in Hi-Z visibility shader");
            assertTrue(shader.contains("uv.y = 1.0 - uv.y;"),
                    "Missing uv.y flip in Hi-Z visibility shader");
        }
    }

    @Test
    void shaderUvYMatchesVulkanViewportTransformInBothOrders() {
        int height = 1080;
        float glVpY = 0.0f;
        float glVpH = (float) height;
        float flipVpY = PresentFlip.flipViewportY((float) height, 0.0f);
        float flipVpH = -(float) height;

        int glFlag = Lane1TerrainFrontend.hiZActiveFlag(true, false);
        int flipFlag = Lane1TerrainFrontend.hiZActiveFlag(true, true);

        for (double ndcY = -1.0; ndcY <= 1.0; ndcY += 0.125) {
            double expectedGl = vulkanViewportUvY(ndcY, glVpY, glVpH, height);
            double expectedFlip = vulkanViewportUvY(ndcY, flipVpY, flipVpH, height);
            assertEquals(expectedGl, shaderUvY(ndcY, glFlag), 1e-6,
                    "GL-order uv.y mismatch at ndcY=" + ndcY);
            assertEquals(expectedFlip, shaderUvY(ndcY, flipFlag), 1e-6,
                    "PresentFlip display-order uv.y mismatch at ndcY=" + ndcY);
        }

        // Upper-screen distant chunk (ndc.y = +0.2) must sample the upper half (uv.y = 0.4)
        // under PresentFlip, not the lower-half foreground ground (uv.y = 0.6).
        assertEquals(0.4, shaderUvY(0.2, flipFlag), 1e-6);
        assertEquals(0.6, shaderUvY(0.2, glFlag), 1e-6);
    }
}
