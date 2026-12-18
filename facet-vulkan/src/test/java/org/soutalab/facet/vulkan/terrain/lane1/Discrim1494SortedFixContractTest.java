package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract test for the #1494 sorted-translucent follow-up
 * (facet-1494sortedfix-1219, successor of q-facet-v040-2272).
 *
 * <p>The q-2272 acceptance leg reproduced the pause-open pure-black
 * frame (BLACK_AUDIT present=0 frame=86, blackPixels 921600/921600,
 * VUID-01197=0) and the new instrument named the seat: the content
 * window's single draw came from {@code sinkDraw}'s sorted translucent
 * path ({@code usedSortedIndices}), the one issuance PR #2091 left
 * untouched. Its identity read {@code k19SinkIndexCount=-1 /
 * k19SinkFirstInstance=-1} because that seat hardcoded the staged
 * identity to -1, so whether the sorted run carried vertices was not
 * readable.
 *
 * <p>Two parts, both pinned here:
 * <ul>
 *   <li>Instrument: the sink-indirect seat now reads its first staged
 *   record's identity from the indirect segment on the sorted path
 *   too, via {@code firstNonZeroStagedRecord} (executed directly
 *   below; the production seat feeds it the mapped segment, the test
 *   an array - the decision is the same code).</li>
 *   <li>Suppression: the sorted builder
 *   ({@code facet$stageCoalescedTranslucent}) stages no indirect
 *   record for a group whose commands carry no vertices, the same
 *   zero-vertex suppression PR #2091 applied to the compacted staging
 *   and the direct remainder. That builder is segment-bound, so no
 *   device-free call can execute it; its shape is the contract, per
 *   the repository rule (wiring check below).</li>
 * </ul>
 */
class Discrim1494SortedFixContractTest {

    /** Staged record layout: indexCount, instanceCount, firstIndex, vertexOffset, firstInstance. */
    private static int[] records(int... words) {
        return words;
    }

    @Test
    void firstNonZeroStagedRecordFindsTheSortedIdentity() {
        int[] staged = records(
                0, 1, 0, 0, 7,
                36, 1, 0, 16, 9,
                12, 1, 36, 32, 9);
        assertEquals(1, Lane1TerrainFrontend.firstNonZeroStagedRecord(
                r -> staged[r * 5], 3),
                "the first record carrying vertices is the staged identity");
        assertEquals(36, staged[1 * 5], "its indexCount rides the k19 read");
        assertEquals(9, staged[1 * 5 + 4], "its firstInstance rides the k19 read");
    }

    @Test
    void firstNonZeroStagedRecordOfOnlyZeroRecordsIsUnnamed() {
        int[] staged = records(
                0, 1, 0, 0, 3,
                0, 1, 0, 0, 4);
        assertEquals(-1, Lane1TerrainFrontend.firstNonZeroStagedRecord(
                r -> staged[r * 5], 2),
                "an all-zero staged run has no vertex-carrying identity");
        assertEquals(-1, Lane1TerrainFrontend.firstNonZeroStagedRecord(
                r -> staged[r * 5], 0));
    }

    @Test
    void sortedBuilderSuppressesZeroVertexGroups() throws IOException {
        String src = sourceOf("Lane1TerrainFrontend.java");
        int builder = src.indexOf("facet$stageCoalescedTranslucent(");
        assertTrue(builder >= 0, "the sorted builder must exist");
        int builderEnd = src.indexOf("private int readBackStagedRun", builder);
        assertTrue(builderEnd > builder, "the sorted builder body must be delimited");
        String body = src.substring(builder, builderEnd);
        int suppression = body.indexOf("totalIndices == 0");
        int recordFill = body.indexOf("fillIndirectRecord(tdsIndirectScratch");
        assertTrue(suppression >= 0, "the builder must test for an all-zero-vertex group");
        assertTrue(recordFill > suppression,
                "the zero-vertex suppression must precede the record fill, so no record is staged");
    }

    @Test
    void sinkDrawReadsSortedIdentityFromTheSegment() throws IOException {
        String src = sourceOf("Lane1TerrainFrontend.java");
        int sink = src.indexOf("private void sinkDraw(");
        assertTrue(sink >= 0, "sinkDraw body must exist");
        int sinkEnd = src.indexOf("static void fillIndirectRecord", sink);
        assertTrue(sinkEnd > sink, "sinkDraw body must end before fillIndirectRecord");
        String body = src.substring(sink, sinkEnd);
        assertTrue(body.contains("firstNonZeroStagedRecord("),
                "the sink seat must resolve the sorted staged identity through the pure scan");
        assertTrue(body.contains("indirectSegments[slot]"),
                "the sorted identity must be read from the staged indirect segment");
        assertTrue(!body.contains("its identity stays unnamed"),
                "the -1 unnamed case for the sorted path must be gone");
    }

    private static String sourceOf(String name) throws IOException {
        String repoRelative = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/" + name;
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return Files.readString(direct);
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return Files.readString(fromModule);
        }
        throw new IllegalStateException("cannot locate " + repoRelative);
    }
}
