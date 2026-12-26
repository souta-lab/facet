package org.soutalab.facet.shader.shaderpack.texture;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.model.InternalTextureFormat;
import org.soutalab.facet.shader.model.PixelFormat;
import org.soutalab.facet.shader.model.PixelType;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A custom texture entry freezes its parts for the pack's whole life, so
 * a null part is refused by name where it freezes instead of dying
 * unnamed at cap accounting or upload (or, for a resource marker,
 * silently matching no lookup). ShaderPack only ever passes real
 * filtering, bytes it read, split resource-location halves, and the
 * formats a RawDefinition already refused to freeze null.
 */
class CustomTextureDataFrozenEntryContractTest {

    private static final TextureFilteringData FILTERING = new TextureFilteringData(true, true);

    @Test
    void pngDataRefusesNullPartsByName() {
        NullPointerException filtering = assertThrows(NullPointerException.class,
                () -> new CustomTextureData.PngData(null, new byte[1]));
        assertEquals("filteringData", filtering.getMessage());
        NullPointerException content = assertThrows(NullPointerException.class,
                () -> new CustomTextureData.PngData(FILTERING, null));
        assertEquals("content", content.getMessage());
    }

    @Test
    void resourceDataRefusesNullHalvesByName() {
        NullPointerException namespace = assertThrows(NullPointerException.class,
                () -> new CustomTextureData.ResourceData(null, "textures/block/stone.png"));
        assertEquals("namespace", namespace.getMessage());
        NullPointerException location = assertThrows(NullPointerException.class,
                () -> new CustomTextureData.ResourceData("minecraft", null));
        assertEquals("location", location.getMessage());
    }

    @Test
    void rawDataRefusesNullPartsByName() {
        byte[] content = new byte[4];
        assertEquals("content", assertThrows(NullPointerException.class,
                () -> new CustomTextureData.RawData2D(null, FILTERING,
                        InternalTextureFormat.RGBA8, PixelFormat.RGBA,
                        PixelType.UNSIGNED_BYTE, 1, 1)).getMessage());
        assertEquals("filteringData", assertThrows(NullPointerException.class,
                () -> new CustomTextureData.RawData2D(content, null,
                        InternalTextureFormat.RGBA8, PixelFormat.RGBA,
                        PixelType.UNSIGNED_BYTE, 1, 1)).getMessage());
        assertEquals("internalFormat", assertThrows(NullPointerException.class,
                () -> new CustomTextureData.RawData2D(content, FILTERING,
                        null, PixelFormat.RGBA,
                        PixelType.UNSIGNED_BYTE, 1, 1)).getMessage());
        assertEquals("pixelFormat", assertThrows(NullPointerException.class,
                () -> new CustomTextureData.RawData2D(content, FILTERING,
                        InternalTextureFormat.RGBA8, null,
                        PixelType.UNSIGNED_BYTE, 1, 1)).getMessage());
        assertEquals("pixelType", assertThrows(NullPointerException.class,
                () -> new CustomTextureData.RawData2D(content, FILTERING,
                        InternalTextureFormat.RGBA8, PixelFormat.RGBA,
                        null, 1, 1)).getMessage());
    }

    @Test
    void realPartsFreezeExactlyAsBefore() {
        byte[] png = {1, 2, 3};
        CustomTextureData.PngData pngData = new CustomTextureData.PngData(FILTERING, png);
        assertSame(FILTERING, pngData.getFilteringData());
        // Ownership transfer, never a clone: the same array answers.
        assertSame(png, pngData.getContent());

        CustomTextureData.ResourceData resource =
                new CustomTextureData.ResourceData("minecraft", "textures/block/stone.png");
        assertEquals("minecraft", resource.getNamespace());
        assertEquals("textures/block/stone.png", resource.getLocation());

        byte[] raw = new byte[4];
        CustomTextureData.RawData2D rawData = new CustomTextureData.RawData2D(raw, FILTERING,
                InternalTextureFormat.RGBA8, PixelFormat.RGBA, PixelType.UNSIGNED_BYTE, 1, 1);
        assertSame(raw, rawData.getContent());
        assertSame(FILTERING, rawData.getFilteringData());
        assertEquals(InternalTextureFormat.RGBA8, rawData.getInternalFormat());
        assertEquals(PixelFormat.RGBA, rawData.getPixelFormat());
        assertEquals(PixelType.UNSIGNED_BYTE, rawData.getPixelType());
        assertEquals(1, rawData.getSizeX());
        assertEquals(1, rawData.getSizeY());
    }
}
