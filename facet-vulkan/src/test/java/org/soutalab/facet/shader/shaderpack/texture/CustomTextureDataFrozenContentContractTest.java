package org.soutalab.facet.shader.shaderpack.texture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.model.InternalTextureFormat;
import org.soutalab.facet.shader.model.PixelFormat;
import org.soutalab.facet.shader.model.PixelType;

/**
 * {@code PngData} and {@code RawData} retained the producer's byte array and
 * handed it back live through the Lombok getter, so mutating the array a pack
 * texture was built from (or one read out of it) rewrote the installed
 * texture. Content is now cloned in and out; null stays null, as every
 * consumer already dereferences it.
 */
class CustomTextureDataFrozenContentContractTest {

    private static final TextureFilteringData FILTERING = new TextureFilteringData(false, false);

    @Test
    void pngContentSurvivesProducerAndAccessorMutation() {
        byte[] source = {1, 2, 3};
        CustomTextureData.PngData png = new CustomTextureData.PngData(FILTERING, source);
        source[0] = 9;
        assertArrayEquals(new byte[] {1, 2, 3}, png.getContent());

        byte[] read = png.getContent();
        assertNotSame(read, png.getContent());
        read[1] = 9;
        assertArrayEquals(new byte[] {1, 2, 3}, png.getContent());
    }

    @Test
    void rawContentSurvivesProducerAndAccessorMutation() {
        byte[] source = {4, 5, 6, 7};
        CustomTextureData.RawData2D raw = new CustomTextureData.RawData2D(source, FILTERING,
                InternalTextureFormat.RGBA8, PixelFormat.RGBA, PixelType.UNSIGNED_BYTE, 1, 1);
        source[0] = 9;
        assertArrayEquals(new byte[] {4, 5, 6, 7}, raw.getContent());

        byte[] read = raw.getContent();
        assertNotSame(read, raw.getContent());
        read[3] = 9;
        assertArrayEquals(new byte[] {4, 5, 6, 7}, raw.getContent());
    }

    @Test
    void nullContentStaysNull() {
        assertNull(new CustomTextureData.PngData(FILTERING, null).getContent());
        assertNull(new CustomTextureData.RawData1D(null, FILTERING,
                InternalTextureFormat.R8UI, PixelFormat.RED_INTEGER, PixelType.UNSIGNED_BYTE, 4)
                .getContent());
    }
}
