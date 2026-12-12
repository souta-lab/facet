package org.soutalab.facet.vulkan.terrain.lane1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;

/**
 * The H4 draw-stage seat: the general walk's per-build region verdicts live in
 * the stage-owned primitive verdict table (encounter-order keys, verdict bits,
 * build epochs, one-entry head cache), never in a per-build {@code HashMap} -
 * the per-build allocation and the per-candidate boxing are gone, and the
 * two-tier walk's visible set is unchanged (its parity is covered
 * behaviourally by {@link RegionCullParityTest}).
 *
 * <p>Execution conversion (issue #451): the verdict a table miss computes
 * ({@link TerrainCullStage#regionVisible} over {@link RegionSlotAllocator}
 * region origins) is executed directly, and the table's primitive shape is
 * asserted on the stage's declared fields. Which seat the walk consults is
 * device-bound frame recording, so that half stays a documented structural pin.
 */
class TerrainDrawStageRegionMemoContractTest {

    private static final String DRAW_STAGE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/TerrainDrawStage.java";

    /** An axis-aligned box frustum in camera-relative space: inside is |axis| within reach. */
    private static FrustumPlanes boxFrustum(double reach) {
        float[] c = new float[FrustumPlanes.FLOAT_COUNT];
        c[0] = 1.0f;
        c[3] = (float) reach;
        c[4] = -1.0f;
        c[7] = (float) reach;
        c[9] = 1.0f;
        c[11] = (float) reach;
        c[12] = -1.0f;
        c[15] = (float) reach;
        c[18] = 1.0f;
        c[19] = (float) reach;
        c[20] = -1.0f;
        c[23] = (float) reach;
        return FrustumPlanes.of(c);
    }

    @Test
    void theMissVerdictKeepsTheCamerasRegionAndCullsDistantOnes() {
        CameraPose pose = new CameraPose(8.0, 64.0, 8.0, 0.0f, 0.0f);
        FrustumPlanes frustum = boxFrustum(64.0);
        assertTrue(TerrainCullStage.regionVisible(frustum, pose,
                        RegionSlotAllocator.regionOriginX(0),
                        RegionSlotAllocator.regionOriginY(4),
                        RegionSlotAllocator.regionOriginZ(0)),
                "the camera's own region survives the coarse tier");
        assertFalse(TerrainCullStage.regionVisible(frustum, pose,
                        RegionSlotAllocator.regionOriginX(64),
                        RegionSlotAllocator.regionOriginY(4),
                        RegionSlotAllocator.regionOriginZ(0)),
                "a region far outside the frustum is culled");
        assertFalse(TerrainCullStage.regionVisible(frustum, pose,
                        RegionSlotAllocator.regionOriginX(0),
                        RegionSlotAllocator.regionOriginY(4),
                        RegionSlotAllocator.regionOriginZ(-64)),
                "a region far behind the frustum is culled");
    }

    @Test
    void regionOriginsSnapToTheRegionGrid() {
        for (int section = -33; section <= 33; section++) {
            int originX = RegionSlotAllocator.regionOriginX(section);
            assertTrue(originX <= section && section < originX + 8,
                    "regionOriginX(" + section + ") is the 8-section grid origin");
            assertEquals(0, Math.floorMod(originX, 8));
            int originY = RegionSlotAllocator.regionOriginY(section);
            assertTrue(originY <= section && section < originY + 4,
                    "regionOriginY(" + section + ") is the 4-section grid origin");
            assertEquals(0, Math.floorMod(originY, 4));
            assertEquals(originX, RegionSlotAllocator.regionOriginZ(section),
                    "X and Z share the horizontal region grid");
        }
    }

    @Test
    void verdictTableFieldsArePrimitiveArrays() throws Exception {
        assertEquals(long[].class,
                TerrainDrawStage.class.getDeclaredField("regionVerdictKeys").getType(),
                "verdict keys sit in a primitive long table");
        assertEquals(long[].class,
                TerrainDrawStage.class.getDeclaredField("regionVerdictBits").getType(),
                "verdicts sit in a primitive bit mask");
        assertEquals(int[].class,
                TerrainDrawStage.class.getDeclaredField("regionVerdictEpoch").getType(),
                "table entries carry primitive epoch stamps");
        assertEquals(long.class,
                TerrainDrawStage.class.getDeclaredField("regionHeadKey").getType(),
                "the one-entry head cache keys on a primitive long");
        for (Field field : TerrainDrawStage.class.getDeclaredFields()) {
            assertFalse(HashMap.class.isAssignableFrom(field.getType()),
                    "no HashMap field backs the region memo: " + field.getName());
        }
    }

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
        assertTrue(source.contains("TerrainCullStage.classifyRegion(frustum, pose,"),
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
