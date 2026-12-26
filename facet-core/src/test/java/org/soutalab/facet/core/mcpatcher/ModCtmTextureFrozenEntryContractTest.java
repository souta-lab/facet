package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * {@link ModCtmTexture}'s type and sprite are frozen at construction: the
 * type picks the tile picker and the sprite is the name the atlas registers
 * and looks the texture up by, so a null type or a null/blank sprite must be
 * refused by name instead of dying unnamed in the first switch on the type
 * or freezing a texture no lookup could ever name. The atlas reader returns
 * early when no supported type is found and passes the sprite name it read
 * the section from, so no producer is refused.
 */
class ModCtmTextureFrozenEntryContractTest {

    @Test
    void aNullTypeIsRefusedByName() {
        var refused = assertThrows(NullPointerException.class, () ->
                new ModCtmTexture(null, "chisel:blocks/x", 1, 1, List.of()));
        assertTrue(refused.getMessage().contains("type"), refused.getMessage());
    }

    @Test
    void aNullOrBlankSpriteIsRefusedByName() {
        for (String sprite : new String[] {null, "", "  "}) {
            var refused = assertThrows(IllegalArgumentException.class, () ->
                    new ModCtmTexture(ModCtmTexture.Type.PLAIN, sprite, 1, 1,
                            List.of()));
            assertTrue(refused.getMessage().contains("sprite"),
                    refused.getMessage());
        }
    }

    @Test
    void aRealTypeAndSpriteStayExact() {
        var plain = new ModCtmTexture(ModCtmTexture.Type.PLAIN, "chisel:blocks/x",
                1, 1, List.of());
        assertEquals(ModCtmTexture.Type.PLAIN, plain.type());
        assertEquals("chisel:blocks/x", plain.sprite());
        // A null joins still means the default, as before.
        var joined = new ModCtmTexture(ModCtmTexture.Type.CTM, "chisel:blocks/y",
                1, 1, List.of(), null);
        assertEquals(ModCtmTexture.Joins.DEFAULT, joined.joins());
    }
}
