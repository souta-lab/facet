package org.soutalab.facet.forge.terrain;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.geometry.SectionDesc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MesherHotPathWave2ContractTest {

    private static final int WORDS = (WorldSectionSnapshot.VOLUME + 63) / 64;

    @Test
    void defaultCellBoardFlagsPacksAllPerCellAttributesBitForBit() {
        BlockFaceData stub = new BlockFaceData() {
            @Override public boolean isAir(int state) { return state == 0 || state == 9; }
            @Override public boolean isFullCube(int state) { return state == 1 || state == 2; }
            @Override public boolean occludes(int state, int dir) { return state == 1 || (state == 2 && (dir & 1) == 0); }
            @Override public boolean cullsSameState(int state) { return state == 2; }
            @Override public int sameBlockCullGroup(int state) { return 0; }
            @Override public int liquidMaterialGroup(int state) { return 0; }
            @Override public int layer(int state) { return state == 2 ? TerrainLayer.TRANSLUCENT.ordinal() : TerrainLayer.SOLID.ordinal(); }
            @Override public int faceTexture(int state, int dir) { return 0; }
            @Override public int faceCell(int state, int dir) { return 0; }
            @Override public void spriteRect(int textureIndex, float[] out) {}
            @Override public int faceTintIndex(int state, int dir) { return -1; }
            @Override public boolean faceEscapesToGeneral(int state, int dir) { return false; }
            @Override public boolean isLeaves(int state) { return state == 3; }
            @Override public boolean isLiquid(int state) { return state == 5; }
            @Override public boolean isSideSolid(int state, int dir) { return false; }
            @Override public boolean noGreedyWhenPack(int state) { return state == 2; }
            @Override public int lightValue(int state) { return 0; }
            @Override public short mcEntityId(int state) { return 0; }
            @Override public float aoLightValue(int state) { return 1.0f; }
            @Override public boolean isTranslucent(int state) { return state == 2; }
            @Override public int generalQuadCount(int state) { return state == 4 ? 2 : 0; }
            @Override public float fluidHeight(int state) { return state == 5 ? 0.875f : 0.0f; }
            @Override public boolean isDynamicModel(int state) { return state == 6; }
            @Override public void readGeneralQuad(int state, int quadIndex, ModelQuadView out) {}
        };

        assertEquals(BlockFaceData.BOARD_IS_AIR, stub.cellBoardFlags(0));
        assertEquals(BlockFaceData.BOARD_IS_AIR, stub.cellBoardFlags(9));

        int f1 = stub.cellBoardFlags(1);
        assertEquals(BlockFaceData.BOARD_OCCL_MASK, f1 & BlockFaceData.BOARD_OCCL_MASK);
        assertTrue((f1 & BlockFaceData.BOARD_FULL_CUBE) != 0);
        assertEquals(TerrainLayer.SOLID.ordinal(),
                (f1 >>> BlockFaceData.BOARD_LAYER_SHIFT) & BlockFaceData.BOARD_LAYER_MASK);
        assertFalse((f1 & BlockFaceData.BOARD_HAS_GENERAL) != 0);

        int f2 = stub.cellBoardFlags(2);
        assertEquals(0b010101, f2 & BlockFaceData.BOARD_OCCL_MASK);
        assertTrue((f2 & BlockFaceData.BOARD_FULL_CUBE) != 0);
        assertEquals(TerrainLayer.TRANSLUCENT.ordinal(),
                (f2 >>> BlockFaceData.BOARD_LAYER_SHIFT) & BlockFaceData.BOARD_LAYER_MASK);
        assertTrue((f2 & BlockFaceData.BOARD_CULLS_SAME) != 0);
        assertTrue((f2 & BlockFaceData.BOARD_NO_GREEDY) != 0);

        assertTrue((stub.cellBoardFlags(3) & BlockFaceData.BOARD_LEAVES) != 0);
        assertTrue((stub.cellBoardFlags(4) & BlockFaceData.BOARD_HAS_GENERAL) != 0);
        assertTrue((stub.cellBoardFlags(5) & BlockFaceData.BOARD_HAS_GENERAL) != 0);
        assertTrue((stub.cellBoardFlags(6) & BlockFaceData.BOARD_HAS_GENERAL) != 0);
    }

    @Test
    void sectionVisibilityBakerEarlyExitsAndFloodFillAreBitExact() {
        SectionVisibilityBaker baker = new SectionVisibilityBaker();

        // 1. All-air section: VIS_PAIR_MASK, no Y bounds.
        WorldSectionSnapshot empty = new WorldSectionSnapshot();
        empty.fill(0, 0, 0);
        long[][] emptyOccl = new long[TerrainDirs.COUNT][WORDS];
        int emptyFlags = baker.bake(empty, emptyOccl);
        assertEquals(SectionDesc.VIS_PAIR_MASK, emptyFlags & SectionDesc.VIS_PAIR_MASK);
        assertEquals(0, SectionDesc.tightMinY(emptyFlags));
        assertEquals(16, SectionDesc.tightMaxY(emptyFlags));

        // 2. Sparse (<256 opaque): single non-air cell at inner y=7 -> padded tight Y [6, 9].
        WorldSectionSnapshot sparse = new WorldSectionSnapshot();
        sparse.fill(0, 0, 0);
        int idx = WorldSectionSnapshot.index(5, 8, 5); // inner (4, 7, 4)
        sparse.setCell(idx, 1, 0, 15, WorldSectionSnapshot.NO_TINT);
        long[][] sparseOccl = new long[TerrainDirs.COUNT][WORDS];
        for (int d = 0; d < TerrainDirs.COUNT; d++) {
            sparseOccl[d][idx >>> 6] |= 1L << (idx & 63);
        }
        int sparseFlags = baker.bake(sparse, sparseOccl);
        assertEquals(SectionDesc.VIS_PAIR_MASK, sparseFlags & SectionDesc.VIS_PAIR_MASK);
        assertEquals(6, SectionDesc.tightMinY(sparseFlags));
        assertEquals(9, SectionDesc.tightMaxY(sparseFlags));

        // 3. Solid (4096 opaque): visMask == 0, full Y [0, 16].
        WorldSectionSnapshot solid = new WorldSectionSnapshot();
        solid.fill(0, 0, 0);
        long[][] solidOccl = new long[TerrainDirs.COUNT][WORDS];
        for (int y = 1; y <= 16; y++) {
            for (int z = 1; z <= 16; z++) {
                for (int x = 1; x <= 16; x++) {
                    int c = WorldSectionSnapshot.index(x, y, z);
                    solid.setCell(c, 1, 0, 0, WorldSectionSnapshot.NO_TINT);
                    for (int d = 0; d < TerrainDirs.COUNT; d++) {
                        solidOccl[d][c >>> 6] |= 1L << (c & 63);
                    }
                }
            }
        }
        int solidFlags = baker.bake(solid, solidOccl);
        assertEquals(0, solidFlags & SectionDesc.VIS_PAIR_MASK);
        assertEquals(0, SectionDesc.tightMinY(solidFlags));
        assertEquals(16, SectionDesc.tightMaxY(solidFlags));

        // 4. Horizontal wall at inner y=8 (256 opaque cells): blocks DOWN<->UP while keeping side pairs open.
        WorldSectionSnapshot wall = new WorldSectionSnapshot();
        wall.fill(0, 0, 0);
        long[][] wallOccl = new long[TerrainDirs.COUNT][WORDS];
        for (int z = 1; z <= 16; z++) {
            for (int x = 1; x <= 16; x++) {
                int c = WorldSectionSnapshot.index(x, 9, z); // inner y=8
                wall.setCell(c, 1, 0, 15, WorldSectionSnapshot.NO_TINT);
                for (int d = 0; d < TerrainDirs.COUNT; d++) {
                    wallOccl[d][c >>> 6] |= 1L << (c & 63);
                }
            }
        }
        int wallFlags = baker.bake(wall, wallOccl);
        assertFalse(SectionDesc.canSeeThrough(wallFlags, 0, 1), "horizontal wall must block DOWN<->UP");
        assertTrue(SectionDesc.canSeeThrough(wallFlags, 2, 3), "north<->south must remain connected");
        assertEquals(7, SectionDesc.tightMinY(wallFlags));
        assertEquals(10, SectionDesc.tightMaxY(wallFlags));
    }

    @Test
    void computeBoardFlagsReflectsLazyRowPopulationAndAirState() {
        ForgeBlockFaceData.Tables t = new ForgeBlockFaceData.Tables();
        t.size = 4;
        t.air = new boolean[4];
        t.air[0] = true;
        t.occludes = new boolean[4 * TerrainDirs.COUNT];
        t.fullCube = new boolean[4];
        t.layer = new byte[4];
        t.leaves = new boolean[4];
        t.cullsSame = new boolean[4];
        t.noGreedy = new boolean[4];
        t.generalCount = new int[4];
        t.fluidHeight = new float[4];
        t.dynamicModel = new boolean[4];

        // Before lazy populateStateRow runs, state 1..3 have zeroed table rows -> boardFlags == 0.
        assertEquals(BlockFaceData.BOARD_IS_AIR, ForgeBlockFaceData.computeBoardFlags(t, 0));
        assertEquals(0, ForgeBlockFaceData.computeBoardFlags(t, 1));
        assertEquals(0, ForgeBlockFaceData.computeBoardFlags(t, 2));

        // Simulate lazy populateStateRow filling state 1 (opaque full cube) and state 2 (general-quad block).
        t.fullCube[1] = true;
        t.layer[1] = (byte) TerrainLayer.SOLID.ordinal();
        for (int d = 0; d < TerrainDirs.COUNT; d++) {
            t.occludes[TerrainDirs.COUNT + d] = true;
        }
        t.generalCount[2] = 6;
        t.leaves[2] = true;
        t.air[3] = true;

        int f1 = ForgeBlockFaceData.computeBoardFlags(t, 1);
        assertTrue((f1 & BlockFaceData.BOARD_FULL_CUBE) != 0);
        assertEquals(BlockFaceData.BOARD_OCCL_MASK, f1 & BlockFaceData.BOARD_OCCL_MASK);
        assertEquals(TerrainLayer.SOLID.ordinal(),
                (f1 >>> BlockFaceData.BOARD_LAYER_SHIFT) & BlockFaceData.BOARD_LAYER_MASK);
        assertFalse((f1 & BlockFaceData.BOARD_HAS_GENERAL) != 0);

        int f2 = ForgeBlockFaceData.computeBoardFlags(t, 2);
        assertTrue((f2 & BlockFaceData.BOARD_HAS_GENERAL) != 0);
        assertTrue((f2 & BlockFaceData.BOARD_LEAVES) != 0);
        assertFalse((f2 & BlockFaceData.BOARD_FULL_CUBE) != 0);

        assertEquals(BlockFaceData.BOARD_IS_AIR, ForgeBlockFaceData.computeBoardFlags(t, 3));
    }
}
