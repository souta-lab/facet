package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression pin for q-facet-v040-0131 (PR #502 C-2b): the Hi-Z SPD continuation descriptor update
 * loop iterates {@code HIZ_SPD_CONTINUE_STEPS} (= 3) times with {@code firstLevel = 4, 8, 12}. At
 * 1280x720 and 1920x1080 {@code pyramid.levels} is 11 (indices 0..10), so {@code firstLevel - 1}
 * on step 2 evaluated to 11 and threw {@link ArrayIndexOutOfBoundsException} every frame.
 * <p>
 * Issue #451 conversion: the clamp helpers execute over every common resolution;
 * that {@code ensureHiZResources} routes through them remains a documented structural
 * pin (AGENTS.md: the seat is inside device-bound resource creation).
 */
final class HiZContinueDescriptorIndexContractTest {

    @Test
    void continuationSourceAndDestLevelsStayInBoundsForAllCommonResolutions() {
        int[][] resolutions = {
                {854, 480},
                {1280, 720},
                {1920, 1080},
                {2560, 1440},
                {3840, 2160},
                {64, 64},
                {32, 32}
        };
        for (int[] res : resolutions) {
            int levels = 1 + TerrainCullStage.hiZPyramidLevels(res[0], res[1]);
            for (int step = 0; step < 3; step++) {
                int firstLevel = 4 + step * 4;
                int src = Lane1TerrainFrontend.hiZContinueSourceLevel(firstLevel, levels);
                assertTrue(src >= 0 && src < levels,
                        "sourceLevel=" + src + " out of bounds for " + res[0] + "x" + res[1]
                                + " (levels=" + levels + ", step=" + step + ")");
                for (int m = 0; m < 4; m++) {
                    int dst = Lane1TerrainFrontend.hiZContinueDestLevel(firstLevel, m, levels);
                    assertTrue(dst >= 0 && dst < levels,
                            "destLevel=" + dst + " out of bounds for " + res[0] + "x" + res[1]
                                    + " (levels=" + levels + ", step=" + step + ", m=" + m + ")");
                }
            }
        }
    }

    @Test
    void exact1080pPyramidHasElevenLevelsAndClampsStepTwoSourceToTen() {
        int levels = 1 + TerrainCullStage.hiZPyramidLevels(1920, 1080);
        assertEquals(11, levels);
        assertEquals(3, Lane1TerrainFrontend.hiZContinueSourceLevel(4, levels));
        assertEquals(7, Lane1TerrainFrontend.hiZContinueSourceLevel(8, levels));
        assertEquals(10, Lane1TerrainFrontend.hiZContinueSourceLevel(12, levels));
    }

    @Test
    void destLevelsClampToTheLastPyramidLevelAndNeverRegress() {
        int levels = 11;
        int previous = -1;
        for (int step = 0; step < 3; step++) {
            int firstLevel = 4 + step * 4;
            for (int m = 0; m < 4; m++) {
                int dst = Lane1TerrainFrontend.hiZContinueDestLevel(firstLevel, m, levels);
                assertTrue(dst >= previous,
                        "dest levels walk forward through the pyramid, never back: " + dst + " < " + previous);
                previous = dst;
            }
        }
        assertEquals(levels - 1, previous,
                "the last continuation step lands exactly on the coarsest level, clamped not wrapped");
        assertEquals(0, Lane1TerrainFrontend.hiZContinueSourceLevel(4, 1),
                "a single-level pyramid clamps the source to its only level");
        assertEquals(0, Lane1TerrainFrontend.hiZContinueDestLevel(12, 3, 1),
                "a single-level pyramid clamps every dest to its only level");
    }

    @Test
    void ensureHiZResourcesUsesClampedContinueHelpers() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java"));
        assertTrue(source.contains("hiZContinueSourceLevel(firstLevel, pyramid.levels)"),
                "ensureHiZResources must clamp continuation source level via hiZContinueSourceLevel");
        assertTrue(source.contains("hiZContinueDestLevel(firstLevel, m, pyramid.levels)"),
                "ensureHiZResources must clamp continuation destination level via hiZContinueDestLevel");
    }

    @Test
    void exactStepLevelsStopsAtOddMipBoundaries() {
        assertEquals(4, Lane1TerrainFrontend.hiZContinueExactStepLevels(128, 64, 4));
        assertEquals(2, Lane1TerrainFrontend.hiZContinueExactStepLevels(160, 90, 4));
        assertEquals(1, Lane1TerrainFrontend.hiZContinueExactStepLevels(80, 45, 4));
        assertEquals(1, Lane1TerrainFrontend.hiZContinueExactStepLevels(120, 67, 4));
        assertEquals(4, Lane1TerrainFrontend.hiZContinueExactStepLevels(8, 1, 4));
    }
}
