package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

/**
 * Issue #429 section 7 (D3) residuals: the {@code symmetry=} and
 * {@code linked=} grammar keys of CTM random/repeat, and the scan-time
 * validation of {@code method=repeat} dimensions. The reference behaviour
 * is the MCPatcher / OptiFine decompilation record (D3): the originals
 * feed {@code face / symmetry} into the random choice, mask the face with
 * {@code ~1} before computing a repeat pattern under
 * {@code symmetry=opposite}, read the linked representative coordinate
 * for {@code linked=true}, and reject a repeat rule whose tile count is
 * not exactly {@code width * height} (or whose dimensions are absent /
 * non-positive).
 */
class CtmSymmetryLinkedContractTest {

    private static byte[] text(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static CtmRule rule(String props) throws IOException {
        return CtmRule.parse(McPatcherProperties.parse(props), "test");
    }

    @Test
    void symmetryAndLinkedParseIntoTheRule() throws IOException {
        assertEquals(2, rule("method=random\ntiles=0-3\nsymmetry=opposite\n").symmetry());
        assertEquals(6, rule("method=random\ntiles=0-3\nsymmetry=all\n").symmetry());
        assertEquals(1, rule("method=random\ntiles=0-3\n").symmetry());
        assertEquals(1, rule("method=random\ntiles=0-3\nsymmetry=none\n").symmetry());
        assertTrue(rule("method=random\ntiles=0-3\nlinked=true\n").linked());
        assertFalse(rule("method=random\ntiles=0-3\n").linked());
    }

    @Test
    void randomChoiceGroupsFacesBySymmetry() throws IOException {
        CtmRule opposite = rule("method=random\ntiles=0-15\nsymmetry=opposite\n");
        CtmRule all = rule("method=random\ntiles=0-15\nsymmetry=all\n");
        CtmRule plain = rule("method=random\ntiles=0-15\n");
        boolean plainEverDiffers = false;
        for (int x = -8; x < 8; x++) {
            for (int z = -8; z < 8; z++) {
                int y = 64;
                assertEquals(opposite.randomSlot(x, y, z, 0, 7L), opposite.randomSlot(x, y, z, 1, 7L),
                        "opposite: down/up share one pick");
                assertEquals(opposite.randomSlot(x, y, z, 2, 7L), opposite.randomSlot(x, y, z, 3, 7L),
                        "opposite: north/south share one pick");
                assertEquals(opposite.randomSlot(x, y, z, 4, 7L), opposite.randomSlot(x, y, z, 5, 7L),
                        "opposite: west/east share one pick");
                int first = all.randomSlot(x, y, z, 0, 7L);
                for (int face = 1; face < 6; face++) {
                    assertEquals(first, all.randomSlot(x, y, z, face, 7L),
                            "all: every face shares one pick");
                }
                if (plain.randomSlot(x, y, z, 0, 7L) != plain.randomSlot(x, y, z, 1, 7L)) {
                    plainEverDiffers = true;
                }
            }
        }
        assertTrue(plainEverDiffers, "without symmetry the faces are distinct inputs");
    }

    @Test
    void repeatRulesWithBrokenDimensionsAreSkippedAtScan() throws IOException {
        Map<String, byte[]> pack = new HashMap<>();
        pack.put("assets/minecraft/mcpatcher/ctm/ok.properties", text(
                "method=repeat\nwidth=2\nheight=2\ntiles=0-3\nmatchBlocks=stone\n"));
        pack.put("assets/minecraft/mcpatcher/ctm/zerowidth.properties", text(
                "method=repeat\nwidth=0\nheight=2\ntiles=0-3\nmatchBlocks=dirt\n"));
        pack.put("assets/minecraft/mcpatcher/ctm/countmismatch.properties", text(
                "method=repeat\nwidth=2\nheight=2\ntiles=0-2\nmatchBlocks=gravel\n"));
        pack.put("assets/minecraft/mcpatcher/ctm/nowidth.properties", text(
                "method=repeat\nheight=2\ntiles=0-3\nmatchBlocks=sand\n"));
        McPatcherPackScanner.Result result = McPatcherPackScanner.scan(PackResourceSource.ofMap(pack));
        assertEquals(1, result.index().ctmRules().size(),
                "only the dimensionally exact repeat rule survives the scan");
        assertEquals("stone", result.index().ctmRules().get(0).rule().matchBlocks().get(0));
        assertTrue(result.skipped().contains("assets/minecraft/mcpatcher/ctm/zerowidth.properties"));
        assertTrue(result.skipped().contains("assets/minecraft/mcpatcher/ctm/countmismatch.properties"));
        assertTrue(result.skipped().contains("assets/minecraft/mcpatcher/ctm/nowidth.properties"),
                "a missing width defaults to 1 in the raw read, so 4 tiles != 1*2 and the rule is rejected");
    }

    @Test
    void repeatWithOppositeSymmetryReadsThePairedFacePattern() throws IOException {
        Map<String, byte[]> pack = new HashMap<>();
        pack.put("assets/minecraft/mcpatcher/ctm/r.properties", text(
                "method=repeat\nwidth=2\nheight=2\ntiles=0-3\nmatchBlocks=stone\nsymmetry=opposite\n"));
        ScannedCtmRule scanned = McPatcherPackScanner.scan(PackResourceSource.ofMap(pack))
                .index().ctmRules().get(0);
        // Own pattern (0,0) would give slot 0; the paired face's pattern
        // (1,0) must win under symmetry=opposite: slot = 1 + 2 * 0 = 1.
        int slot = CtmTileSelector.select(scanned, 0, 5, 64, 5, 3, 0L, 0, 0,
                5, 64, 5, 1, 0);
        assertEquals(1, slot, "repeat + symmetry=opposite reads the pattern of face & ~1");
    }

    @Test
    void linkedRandomReadsTheRepresentativeCoordinate() throws IOException {
        Map<String, byte[]> pack = new HashMap<>();
        pack.put("assets/minecraft/mcpatcher/ctm/l.properties", text(
                "method=random\ntiles=0-15\nmatchBlocks=stone\nlinked=true\n"));
        McPatcherPackIndex index = McPatcherPackScanner.scan(PackResourceSource.ofMap(pack)).index();
        CtmResolver resolver = new CtmResolver(index);
        CtmRule scanned = index.ctmRules().get(0).rule();
        long ruleSeed = 0L ^ (scanned.sourceName().hashCode() & 0xFFFFFFFFL);
        // Face at (10, 64, 10) with linked representatives below it: the
        // resolved pick must be the pick at the representative, not at the
        // block itself. Sweep several representatives so the equality
        // assertions cannot pass by a coincidental same-tile pick.
        int unlinkedTile = scanned.randomSlot(10, 64, 10, 2, ruleSeed);
        boolean representativeEverDiffers = false;
        for (int dy = 1; dy <= 8; dy++) {
            int ry = 64 - dy;
            var atBlock = new CtmResolver.FaceQuery(
                    null, "stone", "north", null, 64, 0, 10, 64, 10, 2, 0L, 0, 0,
                    10, ry, 10, 0, 0);
            Optional<CtmResolver.Resolved> linked = resolver.resolve(atBlock);
            assertTrue(linked.isPresent());
            int expectedTile = scanned.randomSlot(10, ry, 10, 2, ruleSeed);
            assertEquals(expectedTile, (int) scanned.tiles().get(linked.get().slot()),
                    "linked=true resolves the random pick at the representative coordinate");
            if (expectedTile != unlinkedTile) {
                representativeEverDiffers = true;
            }
        }
        assertTrue(representativeEverDiffers,
                "the sweep contains representatives whose pick differs from the block's own");
    }
}
