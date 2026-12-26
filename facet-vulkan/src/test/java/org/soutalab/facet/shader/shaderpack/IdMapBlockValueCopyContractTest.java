package org.soutalab.facet.shader.shaderpack;

import com.google.common.collect.ImmutableList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.materialmap.BlockEntry;
import org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId;
import org.soutalab.facet.shader.shaderpack.materialmap.TagEntry;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * parseBlockMap reads each block.* value in place instead of copying it
 * into a StringBuilder and back out. The entries, tags, duplicate
 * later-wins rule and refusals must stay exactly as the copying form
 * produced them, including for the non-block keys that used to pay the
 * copy before the prefix check.
 */
class IdMapBlockValueCopyContractTest {

    private static IdMap load(Path tempDir) {
        ShaderPackOptions options = new ShaderPackOptions(new IncludeGraph(tempDir, ImmutableList.of()), Map.of());
        return new IdMap(tempDir, options, List.of(new StringPair("MC_VERSION", "11202")));
    }

    private static NamespacedId id(String name) {
        return new NamespacedId("minecraft", name);
    }

    private static List<NamespacedId> ids(List<BlockEntry> entries) {
        return entries.stream().map(BlockEntry::getId).toList();
    }

    @Test
    void plainMetaStateAndTagEntriesParseAsBefore(@TempDir Path tempDir) throws IOException {
        Files.writeString(tempDir.resolve("block.properties"), """
                block.10001=minecraft:stone minecraft:dirt:2 oak_leaves:persistent=false
                block.10002=%minecraft:leaves minecraft:glass
                layer.translucent=minecraft:water
                unknown.key=minecraft:bedrock
                """, StandardCharsets.UTF_8);

        IdMap map = load(tempDir);

        List<BlockEntry> first = map.getBlockProperties().get(10001);
        assertEquals(List.of(id("stone"), id("dirt"), id("oak_leaves")), ids(first));
        assertEquals(Set.of(2), first.get(1).getMetas());
        assertEquals(Map.of("persistent", "false"), first.get(2).getStateProperties());

        assertEquals(List.of(id("glass")), ids(map.getBlockProperties().get(10002)));
        assertEquals(List.of(TagEntry.parse("%minecraft:leaves")),
                map.getTagEntries().get(10002));
        // The layer./unknown lines register no block entry.
        assertFalse(map.getBlockProperties().containsKey(10003));
        assertEquals(2, map.getBlockProperties().size());
    }

    @Test
    void duplicateAlternateSpellingLaterWinsAndTagsDoNotSurvive(@TempDir Path tempDir) throws IOException {
        Files.writeString(tempDir.resolve("block.properties"), """
                block.10001=%minecraft:leaves minecraft:stone
                block.010001=minecraft:dirt
                """, StandardCharsets.UTF_8);

        IdMap map = load(tempDir);

        assertEquals(List.of(id("dirt")), ids(map.getBlockProperties().get(10001)));
        assertFalse(map.getTagEntries().containsKey(10001));
    }

    @Test
    void refusedLinesAndLeavesWideningStayAsBefore(@TempDir Path tempDir) throws IOException {
        Files.writeString(tempDir.resolve("block.properties"), """
                block.-5=minecraft:bedrock
                block.garbled=minecraft:bedrock
                block.10001=minecraft:leaves
                block.10002=
                """, StandardCharsets.UTF_8);
        NamespacedId modded = new NamespacedId("examplemod", "pine_leaves");
        IdMap.setExtraLeavesSupplier(() -> List.of(modded));
        try {
            IdMap map = load(tempDir);

            assertEquals(List.of(id("leaves"), modded),
                    ids(map.getBlockProperties().get(10001)));
            assertTrue(map.getBlockProperties().get(10002).isEmpty());
            assertFalse(map.getBlockProperties().containsKey(-5));
            assertEquals(2, map.getBlockProperties().size());
        } finally {
            IdMap.setExtraLeavesSupplier(null);
        }
    }
}
