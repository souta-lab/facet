package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@code ResourceTexture} retained the provider's byte array and handed it
 * back live, so mutating the array a resolved texture was built from (or one
 * read out of it) rewrote the bytes the pack model installs. The bytes cross
 * the provider boundary and are kept for the texture's whole life, so they
 * are now cloned in and out; null stays null, as the installed provider
 * answers null for the whole record when it cannot resolve.
 */
class ResourceTextureFrozenBytesContractTest {

    @Test
    void pngBytesSurviveProducerAndAccessorMutation() {
        byte[] source = {1, 2, 3};
        ResourceTextureSource.ResourceTexture texture =
                new ResourceTextureSource.ResourceTexture(source, true, false);
        source[0] = 9;
        assertArrayEquals(new byte[] {1, 2, 3}, texture.pngBytes());

        byte[] read = texture.pngBytes();
        assertNotSame(read, texture.pngBytes());
        read[1] = 9;
        assertArrayEquals(new byte[] {1, 2, 3}, texture.pngBytes());

        assertTrue(texture.blur());
        assertFalse(texture.clamp());
    }

    @Test
    void emptyBytesStayEmptyAndUnshared() {
        ResourceTextureSource.ResourceTexture texture =
                new ResourceTextureSource.ResourceTexture(new byte[0], false, true);
        assertEquals(0, texture.pngBytes().length);
        assertNotSame(texture.pngBytes(), texture.pngBytes());
    }

    @Test
    void nullBytesStayNull() {
        assertNull(new ResourceTextureSource.ResourceTexture(null, false, false).pngBytes());
    }
}
