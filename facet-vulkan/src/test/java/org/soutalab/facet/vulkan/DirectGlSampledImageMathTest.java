package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.SamplerParams;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.TextureRegion;

/**
 * The pure half of the sampled-image seat (R-355/R-356, design slices S3/S5): mip
 * arithmetic, BC block arithmetic and the region validation the upload path
 * answers counted refusals from - block alignment (VUID-…-06218), whole blocks
 * away from the mip edge (…-06219), source length (…-00171) and the 16-byte
 * staging alignment the dedicated staging buffer keeps by construction (…-01558).
 * The GPU half - creation, upload, sampling - is leg work and deliberately not
 * claimed here.
 */
final class DirectGlSampledImageMathTest {

    private static final int BC1_RGBA = 133; // 8-byte blocks
    private static final int BC3 = 137;      // 16-byte blocks
    private static final int BC7 = 146;      // 16-byte blocks

    @Test
    void mipArithmeticFollowsTheChain() {
        assertEquals(1, DirectGlSampledImage.fullMipLevels(1, 1, 1));
        assertEquals(3, DirectGlSampledImage.fullMipLevels(4, 1, 1));
        assertEquals(5, DirectGlSampledImage.fullMipLevels(16, 8, 2));
        assertEquals(9, DirectGlSampledImage.fullMipLevels(256, 256, 256));
        assertEquals(8, DirectGlSampledImage.mipExtent(256, 5));
        assertEquals(1, DirectGlSampledImage.mipExtent(256, 20));
        assertEquals(3, DirectGlSampledImage.mipExtent(7, 1));
    }

    @Test
    void bcBlockBytesFollowTheFormatRanges() {
        assertEquals(8, DirectGlSampledImage.bcBlockBytes(131));
        assertEquals(8, DirectGlSampledImage.bcBlockBytes(BC1_RGBA));
        assertEquals(16, DirectGlSampledImage.bcBlockBytes(135));
        assertEquals(16, DirectGlSampledImage.bcBlockBytes(BC3));
        assertEquals(8, DirectGlSampledImage.bcBlockBytes(139));
        assertEquals(8, DirectGlSampledImage.bcBlockBytes(140));
        assertEquals(16, DirectGlSampledImage.bcBlockBytes(141));
        assertEquals(16, DirectGlSampledImage.bcBlockBytes(BC7));
        assertEquals(-1, DirectGlSampledImage.bcBlockBytes(100)); // R8G8B8A8_UNORM is not BC
        assertEquals(-1, DirectGlSampledImage.bcBlockBytes(147));
    }

    @Test
    void bcRegionValidationAcceptsWholeBlocksAndMipTailEdges() {
        // A whole 8x8 level of BC1: 2x2 blocks, 32 bytes.
        assertNull(DirectGlSampledImage.bcRegionRefusal(BC1_RGBA, 8, 8, 1,
                new TextureRegion(0, 0, 0, 0, 8, 8, 1), 32));
        // The mip tail: level 3 of a 16x16 image is 2x2 - one partial block whose
        // extent is not a multiple of 4 but reaches the mip's own edge on both axes,
        // which the extent rule allows (VUID-…-06219). (An offset of (2,2) would
        // not be: offsets carry no edge exception, VUID-…-06218.)
        assertNull(DirectGlSampledImage.bcRegionRefusal(BC3, 16, 16, 5,
                new TextureRegion(3, 0, 0, 0, 2, 2, 1), 16));
        // A 1x1 final mip is one whole block.
        assertNull(DirectGlSampledImage.bcRegionRefusal(BC7, 16, 16, 5,
                new TextureRegion(4, 0, 0, 0, 1, 1, 1), 16));
    }

    @Test
    void bcRegionValidationRefusesMisalignmentOverrunAndShortSources() {
        // Offset not a multiple of 4 (VUID-…-06218).
        assertNotNull(DirectGlSampledImage.bcRegionRefusal(BC1_RGBA, 16, 16, 1,
                new TextureRegion(0, 2, 0, 0, 4, 4, 1), 8));
        // Extent not a multiple of 4 away from the mip edge (VUID-…-06219).
        assertNotNull(DirectGlSampledImage.bcRegionRefusal(BC1_RGBA, 16, 16, 1,
                new TextureRegion(0, 0, 0, 0, 6, 4, 1), 16));
        // Source shorter than the blocks require (VUID-…-00171).
        assertNotNull(DirectGlSampledImage.bcRegionRefusal(BC1_RGBA, 8, 8, 1,
                new TextureRegion(0, 0, 0, 0, 8, 8, 1), 16));
        // Past the mip's edge, and past the chain.
        assertNotNull(DirectGlSampledImage.bcRegionRefusal(BC1_RGBA, 8, 8, 1,
                new TextureRegion(0, 4, 0, 0, 8, 8, 1), 32));
        assertNotNull(DirectGlSampledImage.bcRegionRefusal(BC1_RGBA, 8, 8, 1,
                new TextureRegion(1, 0, 0, 0, 4, 4, 1), 8));
    }

    @Test
    void uncompressedRegionValidationBoundsTheVolume() {
        assertNull(DirectGlSampledImage.regionRefusal(4, 4, 4, 3,
                new TextureRegion(1, 0, 0, 0, 2, 2, 2), 32));
        assertNotNull(DirectGlSampledImage.regionRefusal(4, 4, 4, 3,
                new TextureRegion(0, 3, 0, 0, 2, 2, 2), 64));
        assertNotNull(DirectGlSampledImage.regionRefusal(4, 4, 4, 3,
                new TextureRegion(0, 0, 0, 0, 2, 2, 2), 16));
        assertNotNull(DirectGlSampledImage.regionRefusal(4, 4, 4, 3,
                new TextureRegion(3, 0, 0, 0, 1, 1, 1), 4));
    }

    @Test
    void stagingAlignmentIsTheCopyRule() {
        assertEquals(16, DirectGlSampledImage.STAGING_ALIGNMENT,
                "the dedicated staging buffer's offset 0 keeps every copy 16-byte aligned");
        assertTrue(DirectGlSampledImage.bcExpectedBytes(BC1_RGBA, 5, 3) == 16L);
    }

    @Test
    void samplerParamsAreValueKeys() {
        // The sink's sampler cache keys on SamplerParams: equal states must key equal.
        SamplerParams a = new SamplerParams(true, false, true, false, 0x2901, 0x812F, 0x2901);
        SamplerParams b = new SamplerParams(true, false, true, false, 0x2901, 0x812F, 0x2901);
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertEquals(SamplerParams.DEFAULT,
                new SamplerParams(true, true, true, true, 0x2901, 0x2901, 0x2901));
    }
}
