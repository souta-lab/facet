package org.soutalab.facet.shader.shaderpack;

import com.google.common.collect.ImmutableList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins slice 1a of the unmapped-id sentinel staging (#2775): whether each
 * of block/item/entity.properties was present is retained at load instead
 * of being discarded with the load Optional, while every unmapped id
 * still reads the era sentinel -1 (the Iris 65535/0 switch is gated on
 * pinning the pack-form signal against real packs). Present-but-unreadable
 * and malformed files count as present; absent block still gets the
 * legacy values; presence is part of equals/hashCode because the two
 * cases will resolve unmapped ids differently once the switch lands.
 */
class IdMapUnmappedSentinelContractTest {

    private static IdMap load(Path tempDir) {
        ShaderPackOptions options = new ShaderPackOptions(new IncludeGraph(tempDir, ImmutableList.of()), Map.of());
        return new IdMap(tempDir, options, List.of(new StringPair("MC_VERSION", "11202")));
    }

    private static void write(Path tempDir, String name, String contents) throws IOException {
        Files.writeString(tempDir.resolve(name), contents, StandardCharsets.UTF_8);
    }

    @Test
    void absentFilesRetainNoPresenceAndKeepEraSentinel(@TempDir Path tempDir) {
        IdMap idMap = load(tempDir);

        assertFalse(idMap.hasBlockPropertiesFile());
        assertFalse(idMap.hasItemPropertiesFile());
        assertFalse(idMap.hasEntityPropertiesFile());
        assertEquals(-1, idMap.unmappedBlockId());
        assertEquals(-1, idMap.unmappedItemId());
        assertEquals(-1, idMap.unmappedEntityId());
        // Absent block.properties still falls back to the legacy values.
        assertFalse(idMap.getBlockProperties().isEmpty());
        assertNull(IdMap.unmappedSentinelDiagnostic(false, false, false));

        assertFalse(IdMap.EMPTY.hasBlockPropertiesFile());
        assertFalse(IdMap.EMPTY.hasItemPropertiesFile());
        assertFalse(IdMap.EMPTY.hasEntityPropertiesFile());
        assertEquals(-1, IdMap.EMPTY.unmappedEntityId());
    }

    @Test
    void presenceIsRetainedPerFamilyIndependently(@TempDir Path entityOnly, @TempDir Path itemOnly,
            @TempDir Path blockOnly) throws IOException {
        write(entityOnly, "entity.properties", "entity.7=minecraft:pig\n");
        IdMap entity = load(entityOnly);
        assertTrue(entity.hasEntityPropertiesFile());
        assertFalse(entity.hasItemPropertiesFile());
        assertFalse(entity.hasBlockPropertiesFile());
        assertEquals(7, entity.getEntityIdMap().getInt(new NamespacedId("minecraft", "pig")));
        assertEquals(-1, entity.unmappedEntityId());

        write(itemOnly, "item.properties", "item.5=minecraft:apple\n");
        IdMap item = load(itemOnly);
        assertTrue(item.hasItemPropertiesFile());
        assertFalse(item.hasEntityPropertiesFile());
        assertFalse(item.hasBlockPropertiesFile());
        assertEquals(5, item.getItemIdMap().getInt(new NamespacedId("minecraft", "apple")));
        assertEquals(-1, item.unmappedItemId());

        write(blockOnly, "block.properties", "block.100=minecraft:stone\n");
        IdMap block = load(blockOnly);
        assertTrue(block.hasBlockPropertiesFile());
        assertFalse(block.hasItemPropertiesFile());
        assertFalse(block.hasEntityPropertiesFile());
        assertEquals(-1, block.unmappedBlockId());
    }

    @Test
    void emptyPresentBlockFileRecordsPresenceWithoutLegacyFallback(@TempDir Path tempDir) throws IOException {
        write(tempDir, "block.properties", "");

        IdMap idMap = load(tempDir);

        assertTrue(idMap.hasBlockPropertiesFile());
        assertTrue(idMap.getBlockProperties().isEmpty());
    }

    @Test
    void caseSpellingFallbackStillCountsAsPresent(@TempDir Path tempDir) throws IOException {
        write(tempDir, "ENTITY.PROPERTIES", "entity.7=minecraft:pig\n");

        IdMap idMap = load(tempDir);

        assertTrue(idMap.hasEntityPropertiesFile());
        assertEquals(7, idMap.getEntityIdMap().getInt(new NamespacedId("minecraft", "pig")));
    }

    @Test
    void malformedEscapeFileCountsAsPresentAndKeepsEarlierEntries(@TempDir Path tempDir) throws IOException {
        write(tempDir, "entity.properties", "entity.7=minecraft:pig\nentity.8=\\uZZZZ\n");

        IdMap idMap = load(tempDir);

        assertTrue(idMap.hasEntityPropertiesFile());
        assertEquals(7, idMap.getEntityIdMap().getInt(new NamespacedId("minecraft", "pig")));
        assertEquals(-1, idMap.unmappedEntityId());
    }

    @Test
    void unreadablePresentFileCountsAsPresentAndFallsBack(@TempDir Path tempDir) throws IOException {
        // A directory where the file belongs: present, but reading it
        // throws IOException rather than NoSuchFileException.
        Files.createDirectory(tempDir.resolve("entity.properties"));

        IdMap idMap = load(tempDir);

        assertTrue(idMap.hasEntityPropertiesFile());
        assertEquals(-1, idMap.getEntityIdMap().getInt(new NamespacedId("minecraft", "pig")));
        assertEquals(-1, idMap.unmappedEntityId());
    }

    @Test
    void presenceIsPartOfIdentity(@TempDir Path noEntity, @TempDir Path noEntityAgain,
            @TempDir Path emptyEntity, @TempDir Path emptyEntityAgain) throws IOException {
        // block.properties present (empty) in every fixture, so no legacy
        // fallback entries differ between loads: the only difference left
        // is entity.properties presence.
        for (Path dir : List.of(noEntity, noEntityAgain, emptyEntity, emptyEntityAgain)) {
            write(dir, "block.properties", "");
        }
        write(emptyEntity, "entity.properties", "");
        write(emptyEntityAgain, "entity.properties", "");

        IdMap noEntityMap = load(noEntity);
        IdMap emptyEntityMap = load(emptyEntity);

        // Same resolved maps, different file presence: not interchangeable
        // once the sentinel switch lands. (Distinct loads never compare
        // equal today regardless -- the fastutil unmodifiable wrappers use
        // identity equality -- so this pins the presence direction and
        // reflexivity, not load-to-load equality.)
        assertNotEquals(noEntityMap, emptyEntityMap);
        assertEquals(noEntityMap, noEntityMap);
        assertEquals(emptyEntityMap, emptyEntityMap);
        assertEquals(noEntityMap.hashCode(), noEntityMap.hashCode());
        assertFalse(load(noEntityAgain).hasEntityPropertiesFile());
        assertTrue(load(emptyEntityAgain).hasEntityPropertiesFile());
    }

    @Test
    void diagnosticNamesPresentFilesAndStandsDownWhenNone() {
        assertEquals("Unmapped-id sentinel: entity.properties present, but the pack form is not pinned, "
                        + "so unmapped block/item/entity ids keep reading -1 "
                        + "(Iris 65535/0 not emitted yet, #2775)",
                IdMap.unmappedSentinelDiagnostic(false, false, true));
        assertEquals("Unmapped-id sentinel: block.properties, item.properties, entity.properties present, "
                        + "but the pack form is not pinned, "
                        + "so unmapped block/item/entity ids keep reading -1 "
                        + "(Iris 65535/0 not emitted yet, #2775)",
                IdMap.unmappedSentinelDiagnostic(true, true, true));
        assertNull(IdMap.unmappedSentinelDiagnostic(false, false, false));
    }
}
