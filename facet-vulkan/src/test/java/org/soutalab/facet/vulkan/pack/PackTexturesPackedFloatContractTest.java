package org.soutalab.facet.vulkan.pack;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.model.InternalTextureFormat;
import org.soutalab.facet.shader.model.PixelFormat;
import org.soutalab.facet.shader.model.PixelType;
import org.soutalab.facet.shader.model.TextureType;
import org.soutalab.facet.shader.shaderpack.texture.CustomTextureData;
import org.soutalab.facet.shader.shaderpack.texture.TextureFilteringData;

/**
 * R11F_G11F_B10F and RGB9_E5 are declared internal formats with a modelled
 * packed layout, but their GL packed pixel types were absent from
 * {@link PixelType} and from the packed pairing switch, so no spelling of a
 * raw custom texture could ever upload them: the directive either failed to
 * parse its pixel type or resolved to the 1x1 fallback.
 */
class PackTexturesPackedFloatContractTest {

    private static CustomTextureData.RawData raw(
            InternalTextureFormat internal, PixelType type, int bytes) {
        return new CustomTextureData.RawData2D(
                new byte[bytes], new TextureFilteringData(false, false), internal, PixelFormat.RGB, type, 2, 1);
    }

    @Test
    void packedFloatPairingsUploadByteExact() {
        assertTrue(PixelType.fromString("UNSIGNED_INT_10F_11F_11F_REV").isPresent());
        assertTrue(PixelType.fromString("UNSIGNED_INT_5_9_9_9_REV").isPresent());
        PackTextures.RawShape shape = new PackTextures.RawShape(TextureType.TEXTURE_2D, 2, 1, 1);
        assertArrayEquals(new byte[8], PackTextures.rawUploadBytes(
                raw(InternalTextureFormat.R11F_G11F_B10F,
                        PixelType.UNSIGNED_INT_10F_11F_11F_REV, 8), shape));
        assertArrayEquals(new byte[8], PackTextures.rawUploadBytes(
                raw(InternalTextureFormat.RGB9_E5,
                        PixelType.UNSIGNED_INT_5_9_9_9_REV, 8), shape));
    }

    @Test
    void swappedPackedFloatPairingsStayRefused() {
        PackTextures.RawShape shape = new PackTextures.RawShape(TextureType.TEXTURE_2D, 2, 1, 1);
        assertNull(PackTextures.rawUploadBytes(
                raw(InternalTextureFormat.R11F_G11F_B10F,
                        PixelType.UNSIGNED_INT_5_9_9_9_REV, 8), shape));
        assertNull(PackTextures.rawUploadBytes(
                raw(InternalTextureFormat.RGB9_E5,
                        PixelType.UNSIGNED_INT_10F_11F_11F_REV, 8), shape));
        assertNull(PackTextures.rawUploadBytes(
                raw(InternalTextureFormat.R11F_G11F_B10F,
                        PixelType.UNSIGNED_INT_10F_11F_11F_REV, 7), shape));
    }
}
