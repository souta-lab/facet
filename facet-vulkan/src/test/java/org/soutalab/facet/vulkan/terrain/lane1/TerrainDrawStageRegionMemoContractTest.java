package org.soutalab.facet.vulkan.terrain.lane1;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;

/**
 * Source pin for the H4 draw-stage seat: the general walk's per-build region
 * verdicts live in the stage-owned primitive verdict table (encounter-order keys,
 * verdict bits, build epochs, one-entry head cache), never in a per-build
 * {@code HashMap} - the per-build allocation and the per-candidate boxing are
 * gone, and the two-tier walk's visible set is unchanged (its parity is covered
 * behaviourally by {@link RegionCullParityTest}).
 */
class TerrainDrawStageRegionMemoContractTest {

    private static final String DRAW_STAGE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/TerrainDrawStage.java";

    @Test
    void regionMemoIsThePrimitiveVerdictTable() throws IOException {
        String source = read(DRAW_STAGE);
        assertFalse(source.contains("HashMap"),
                "the draw stage allocates no HashMap for the region memo");
        assertTrue(source.contains("regionVerdictKeys"),
                "verdict keys sit in the stage-owned primitive table");
        assertTrue(source.contains("regionVerdictBits"),
                "verdicts sit in the table's bit mask");
        assertTrue(source.contains("regionVerdictEpoch"),
                "table entries carry the build epoch stamp");
        assertTrue(source.contains("TerrainCullStage.regionVisible(frustum, pose,"),
                "a table miss still computes the TP-3 verdict itself");
    }

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }
}
