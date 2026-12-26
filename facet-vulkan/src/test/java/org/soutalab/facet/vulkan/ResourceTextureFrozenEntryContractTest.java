package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * A {@link ResourceTextureSource.ResourceTexture} is a resolved texture: its
 * PNG bytes are handed on as the pack texture's content. A provider answering
 * with null bytes is a failed load, but unchecked the non-null record escaped
 * {@code load()}'s failure census and fallback and the null only died unnamed
 * at decode/upload. Refusing null bytes by name at construction routes it
 * through that same census-and-fallback path. The ownership contract is
 * unchanged: bytes are taken over as handed in, never cloned.
 */
class ResourceTextureFrozenEntryContractTest {

    @AfterEach
    void clearProvider() {
        ResourceTextureSource.install(null);
        ResourceTextureSource.resetProviderFailuresForTest();
    }

    @Test
    void nullPngBytesAreRefusedByName() {
        NullPointerException error = assertThrows(NullPointerException.class,
                () -> new ResourceTextureSource.ResourceTexture(null, false, false));
        assertTrue(error.getMessage().contains("pngBytes"), error.getMessage());
    }

    @Test
    void providerAnsweringNullBytesFallsBackAndIsCounted() {
        ResourceTextureSource.resetProviderFailuresForTest();
        ResourceTextureSource.install((namespace, location) ->
                new ResourceTextureSource.ResourceTexture(null, true, true));
        assertNull(ResourceTextureSource.load("somepack", "textures/foo.png"),
                "null bytes answer like any other provider failure");
        assertEquals(1L, ResourceTextureSource.providerFailures());
        assertTrue(ResourceTextureSource.firstProviderFailure().contains("pngBytes"),
                ResourceTextureSource.firstProviderFailure());
    }

    @Test
    void realBytesStayAsHandedIn() {
        byte[] bytes = {1, 2, 3};
        ResourceTextureSource.ResourceTexture texture =
                new ResourceTextureSource.ResourceTexture(bytes, true, false);
        assertArrayEquals(new byte[] {1, 2, 3}, texture.pngBytes());
        assertTrue(texture.blur());
        assertFalse(texture.clamp());
        ResourceTextureSource.install((namespace, location) ->
                new ResourceTextureSource.ResourceTexture(new byte[] {9}, false, true));
        assertArrayEquals(new byte[] {9},
                ResourceTextureSource.load("somepack", "textures/foo.png").pngBytes());
        assertEquals(0L, ResourceTextureSource.providerFailures());
    }
}
