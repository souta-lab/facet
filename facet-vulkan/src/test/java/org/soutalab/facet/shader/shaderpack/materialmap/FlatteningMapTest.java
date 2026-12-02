package org.soutalab.facet.shader.shaderpack.materialmap;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Behavioral unit tests for {@link FlatteningMap} (R-320 / #452).
 */
class FlatteningMapTest {

    @Test
    void mapsModernRenamesAndColoredBlocksToLegacy1122Ids() {
        List<BlockEntry> grass = FlatteningMap.toLegacy("grass_block");
        assertNotNull(grass);
        assertFalse(grass.isEmpty());
        assertEquals("grass", grass.get(0).getId().getName());

        List<BlockEntry> redWool = FlatteningMap.toLegacy("red_wool");
        assertNotNull(redWool);
        assertFalse(redWool.isEmpty());
        assertEquals("wool", redWool.get(0).getId().getName());
    }

    @Test
    void stateMappingsAndUnknownNamesBehavePredictably() {
        List<BlockEntry> withState = FlatteningMap.toLegacy("grass_block", Map.of("snowy", "true"));
        assertNotNull(withState);
        assertFalse(withState.isEmpty());

        Map<String, String> unmapped = FlatteningMap.getUnmappedStateProperties(
                "grass_block", Map.of("custom_prop", "val"));
        assertEquals("val", unmapped.get("custom_prop"));

        List<BlockEntry> unknown = FlatteningMap.toLegacy("nonexistent_mod_block_xyz");
        assertTrue(unknown == null || unknown.isEmpty());
    }
}
