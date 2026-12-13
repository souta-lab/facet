package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Contract for the HUD cache composite's row-order mapping (item 18, q-1134). The front face is
 * an owned image and always holds GL order (row 0 = picture bottom); {@code post_blit.vert}
 * emits {@code pos} in [0,1]x[0,1] with {@code texCoord = (pos.x, 1 - pos.y)}. The push must
 * land the picture upright on both destination orders: GL order (owned frame image) and
 * display order (borrowed present image, row 0 = picture top).
 */
class HudCacheCompositePushTest {

    /** NDC y the push assigns to a vertex at the given pos.y, and the texCoord.y it samples. */
    private static float[] mapping(boolean dstDisplayOrder, float posY) {
        FloatBuffer push = ByteBuffer.allocate(HudCacheCompositePass.PUSH_BYTES).asFloatBuffer();
        HudCacheCompositePass.writeIdentityPush(push, dstDisplayOrder);
        // ProjMat is column-major: y_ndc = m[5] * pos.y + m[13] (pos.x and pos.z terms are 0).
        float yNdc = push.get(5) * posY + push.get(13);
        float texCoordY = 1.0f - posY;
        return new float[] {yNdc, texCoordY};
    }

    @Test
    void glOrderDestinationIsIdentity() {
        // Destination row 0 (NDC -1) is the picture bottom and must sample the front face's
        // row 0 (texCoord.y = 0, also the picture bottom).
        float[] bottom = mapping(false, 1.0f);
        assertEquals(-1.0f, bottom[0]);
        assertEquals(0.0f, bottom[1]);
        float[] top = mapping(false, 0.0f);
        assertEquals(1.0f, top[0]);
        assertEquals(1.0f, top[1]);
    }

    @Test
    void samplerSelectionMatchesSourceShape() {
        // The HUD cache front face is frame-sized: its composite is a 1:1 copy and stays
        // texel-exact NEAREST (VK_FILTER_NEAREST=0, VK_SAMPLER_MIPMAP_MODE_NEAREST=0).
        assertEquals(0, HudCacheCompositePass.compositeFilter(false));
        assertEquals(0, HudCacheCompositePass.compositeMipmapMode(false));
        // The native panorama composite is 256x256 upscaled to the presented size (#1178):
        // it samples LINEAR (VK_FILTER_LINEAR=1, VK_SAMPLER_MIPMAP_MODE_LINEAR=1), matching
        // every sink-internal stage and the capture path's presented-resolution draw.
        assertEquals(1, HudCacheCompositePass.compositeFilter(true));
        assertEquals(1, HudCacheCompositePass.compositeMipmapMode(true));
    }

    @Test
    void displayOrderDestinationFlipsY() {
        // Destination row 0 (NDC -1) is the picture top and must sample the front face's last
        // row (texCoord.y = 1, the picture top in GL order).
        float[] top = mapping(true, 0.0f);
        assertEquals(-1.0f, top[0]);
        assertEquals(1.0f, top[1]);
        float[] bottom = mapping(true, 1.0f);
        assertEquals(1.0f, bottom[0]);
        assertEquals(0.0f, bottom[1]);
    }
}
