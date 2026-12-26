package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A non-finite published anisotropy limit is no anisotropy to advertise: the
 * cap already floors a NaN or at-or-below-1 limit to 1, but a positive
 * infinity slipped through both spellings - the float answer promised a cap
 * no sampler can serve ({@code SamplerAnisotropy.Resolved} requires a finite
 * value), and the integer spelling saturated to {@link Integer#MAX_VALUE}.
 */
class GlAnisotropyCapNonFiniteContractTest {

    @AfterEach
    void restore() {
        GlAnisotropyCap.unpublish();
    }

    @Test
    void positiveInfinityFloorsToOneInBothSpellings() {
        GlAnisotropyCap.publish(true, Float.POSITIVE_INFINITY);
        assertEquals(1.0f, GlAnisotropyCap.maxTextureMaxAnisotropy(),
                "an infinite limit is no anisotropy to advertise");
        assertEquals(1, GlAnisotropyCap.maxTextureMaxAnisotropyInt(),
                "the integer spelling must not saturate to Integer.MAX_VALUE");
    }

    @Test
    void negativeInfinityAndNaNStillFloorToOne() {
        GlAnisotropyCap.publish(true, Float.NEGATIVE_INFINITY);
        assertEquals(1.0f, GlAnisotropyCap.maxTextureMaxAnisotropy());
        assertEquals(1, GlAnisotropyCap.maxTextureMaxAnisotropyInt());
        GlAnisotropyCap.publish(true, Float.NaN);
        assertEquals(1.0f, GlAnisotropyCap.maxTextureMaxAnisotropy());
        assertEquals(1, GlAnisotropyCap.maxTextureMaxAnisotropyInt());
    }

    @Test
    void finiteLimitStillAnswersVerbatim() {
        GlAnisotropyCap.publish(true, 16.0f);
        assertEquals(16.0f, GlAnisotropyCap.maxTextureMaxAnisotropy());
        assertEquals(16, GlAnisotropyCap.maxTextureMaxAnisotropyInt());
        GlAnisotropyCap.publish(false, Float.POSITIVE_INFINITY);
        assertEquals(1.0f, GlAnisotropyCap.maxTextureMaxAnisotropy(),
                "a device without the feature answers 1 whatever the limit says");
    }
}
