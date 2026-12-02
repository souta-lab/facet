package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * P1-3 contract: {@code centerDepthSmooth} is supplied directly via the per-frame
 * std140 uniform block rather than a 1x1 {@code iris_centerDepthSmooth} R32F texture,
 * eliminating per-frame staging uploads and transfer barriers entirely.
 */
class PackCenterDepthUploadBarrierTest {

    @Test
    void centerDepthSmoothUploadsStayZeroOnDirectUboPath() {
        assertEquals(0L, PackTextures.centerDepthSmoothUploads(),
                "P1-3 removes the 1x1 iris_centerDepthSmooth texture upload; uploads must stay 0");
    }
}
