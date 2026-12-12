package org.soutalab.facet.forge.terrain;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.geometry.GeneralQuad;
import org.soutalab.facet.core.geometry.PackedAxisQuad;
import org.soutalab.facet.core.shader.TerrainVertexRequirements;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lossless correctness & compression tests for Meshelium-inspired non-mesh-shader optimizations:
 * <ul>
 *   <li>Exact integer affine light/AO greedy merging in {@link SectionMesher}.</li>
 *   <li>Plane-pure flat-water greedy merging into tiled {@link GeneralQuad}s (pack-OFF only).</li>
 * </ul>
 */
class SectionMesherMesheliumLosslessTest {

    private static final int STONE = 1;
    private static final int WATER = 9;
    private static final int GLASS = 10;
    private static final int SOLID = TerrainLayer.SOLID.ordinal();
    private static final int TRANSLUCENT = TerrainLayer.TRANSLUCENT.ordinal();

    private static final MesherOptions PACK_ON_OPTS = new MesherOptions(
            NativeLeafCulling.Mode.DEFAULT, true, TerrainVertexRequirements.NONE, true);

    private static WorldSectionSnapshot emptySnapshot() {
        WorldSectionSnapshot snap = new WorldSectionSnapshot();
        Arrays.fill(snap.skyLight(), (byte) 15);
        Arrays.fill(snap.blockLight(), (byte) 0);
        return snap;
    }

    private static void setBlock(WorldSectionSnapshot snap, int x, int y, int z, int state) {
        snap.states()[WorldSectionSnapshot.index(x + 1, y + 1, z + 1)] = state;
    }

    private static final class WaterAndGlassStub implements BlockFaceData {
        private final SectionMesherTest.Stub base = new SectionMesherTest.Stub();

        WaterAndGlassStub() {
            SectionMesherTest.Stub.Row water = base.rows[WATER];
            water.fullCube = false;
            water.occludes = false;
            water.cullsSame = true;
            water.liquid = true;
            water.liquidGroup = 1;
            water.layer = TRANSLUCENT;
            water.texture = 20;

            SectionMesherTest.Stub.Row glass = base.rows[GLASS];
            glass.fullCube = true;
            glass.occludes = false;
            glass.cullsSame = true;
            glass.layer = TRANSLUCENT;
            glass.texture = 25;
        }

        @Override public boolean isAir(int state) { return base.isAir(state); }
        @Override public boolean isFullCube(int state) { return base.isFullCube(state); }
        @Override public boolean occludes(int state, int dir) { return base.occludes(state, dir); }
        @Override public boolean cullsSameState(int state) { return base.cullsSameState(state); }
        @Override public int sameBlockCullGroup(int state) { return base.sameBlockCullGroup(state); }
        @Override public int liquidMaterialGroup(int state) { return base.liquidMaterialGroup(state); }
        @Override public int layer(int state) { return base.layer(state); }
        @Override public int faceTexture(int state, int dir) { return base.faceTexture(state, dir); }
        @Override public int faceCell(int state, int dir) { return base.faceCell(state, dir); }
        @Override public int faceTintIndex(int state, int dir) { return base.faceTintIndex(state, dir); }
        @Override public int lightValue(int state) { return base.lightValue(state); }
        @Override public boolean isLeaves(int state) { return base.isLeaves(state); }
        @Override public boolean isLiquid(int state) { return base.isLiquid(state); }
        @Override public boolean isTranslucent(int state) { return base.isTranslucent(state); }
        @Override public float aoLightValue(int state) { return base.aoLightValue(state); }
        @Override public short mcEntityId(int state) { return base.mcEntityId(state); }
        @Override public void spriteRect(int textureIndex, float[] out) { base.spriteRect(textureIndex, out); }
        @Override public boolean faceEscapesToGeneral(int state, int dir) { return base.faceEscapesToGeneral(state, dir); }
        @Override public boolean isSideSolid(int state, int dir) { return base.isSideSolid(state, dir); }
        @Override public boolean noGreedyWhenPack(int state) { return base.noGreedyWhenPack(state); }
        @Override public int generalQuadCount(int state) { return base.generalQuadCount(state); }
        @Override public void readGeneralQuad(int state, int quadIndex, ModelQuadView out) {
            base.readGeneralQuad(state, quadIndex, out);
        }
        @Override public float fluidHeight(int state) {
            return state == WATER ? ForgeBlockFaceData.fluidHeightForClassicLevel(0) : 0.0f;
        }
        @Override public boolean isFluidFullLevel(int state) { return state == WATER; }
        @Override public boolean isSolidMaterial(int state) { return state == STONE; }
    }

    @Test
    void affineGreedyMergeCombinesExactLinearLightRampBitIdentically() {
        WorldSectionSnapshot snap = emptySnapshot();
        for (int z = 4; z < 8; z++) {
            for (int x = 0; x < 8; x++) {
                setBlock(snap, x, 0, z, STONE);
            }
        }
        // Exact linear sky-light ramp along X in the air plane y = 1 (snapshot y = 2):
        // skyLight(sx) = 15 - sx for sx = 1..10 (so inner x=0..7 has exact slope -4 per block).
        for (int sz = 0; sz < WorldSectionSnapshot.SIZE; sz++) {
            for (int sx = 0; sx < WorldSectionSnapshot.SIZE; sx++) {
                int sky = Math.max(0, Math.min(15, 15 - sx));
                snap.skyLight()[WorldSectionSnapshot.index(sx, 2, sz)] = (byte) sky;
            }
        }

        SectionMesher mesher = new SectionMesher();
        SectionMesherTest.Stub data = new SectionMesherTest.Stub();
        MeshBuffers greedy = new MeshBuffers();
        MeshBuffers singles = new MeshBuffers();
        mesher.mesh(snap, data, MesherOptions.PACK_OFF, greedy);
        mesher.mesh(snap, data, MesherOptions.PACK_OFF.withGreedyEnabled(false), singles);

        List<Integer> upIndices = new ArrayList<>();
        for (int i = 0; i < greedy.axisCount(SOLID); i++) {
            PackedAxisQuad q = greedy.axisQuad(SOLID, i);
            if (q.axis() == 1 && !q.negativeFacing()) {
                upIndices.add(i);
            }
        }
        assertEquals(1, upIndices.size(),
                "exact linear sky-light ramp across 8x4 floor must merge into 1 affine quad");
        int qi = upIndices.get(0);
        PackedAxisQuad merged = greedy.axisQuad(SOLID, qi);
        assertEquals(8, merged.extentU());
        assertEquals(4, merged.extentV());

        int[] gLights = greedy.axisLightArray(SOLID);
        int gl0 = gLights[qi * 2];
        int gl1 = gLights[qi * 2 + 1];
        int c00 = gl0 & 0xFFFF;
        int c10 = (gl0 >>> 16) & 0xFFFF;
        int c01 = gl1 & 0xFFFF;
        int c11 = (gl1 >>> 16) & 0xFFFF;

        int[] sLights = singles.axisLightArray(SOLID);
        for (int i = 0; i < singles.axisCount(SOLID); i++) {
            PackedAxisQuad uq = singles.axisQuad(SOLID, i);
            if (uq.axis() != 1 || uq.negativeFacing()) {
                continue;
            }
            int ux = uq.minX();
            int uz = uq.minZ() - 4;
            int sl0 = sLights[i * 2];
            int sl1 = sLights[i * 2 + 1];
            int[] uCorners = {sl0 & 0xFFFF, (sl0 >>> 16) & 0xFFFF, sl1 & 0xFFFF, (sl1 >>> 16) & 0xFFFF};
            for (int c = 0; c < 4; c++) {
                int gx = ux + (c & 1);
                int gz = uz + ((c >>> 1) & 1);
                int interpS = (((c00 >>> 6) & 0x3F) * (8 - gx) * (4 - gz)
                        + ((c10 >>> 6) & 0x3F) * gx * (4 - gz)
                        + ((c01 >>> 6) & 0x3F) * (8 - gx) * gz
                        + ((c11 >>> 6) & 0x3F) * gx * gz) / (8 * 4);
                int interpB = ((c00 & 0x3F) * (8 - gx) * (4 - gz)
                        + (c10 & 0x3F) * gx * (4 - gz)
                        + (c01 & 0x3F) * (8 - gx) * gz
                        + (c11 & 0x3F) * gx * gz) / (8 * 4);
                int interpA = (((c00 >>> 12) & 0xF) * (8 - gx) * (4 - gz)
                        + ((c10 >>> 12) & 0xF) * gx * (4 - gz)
                        + ((c01 >>> 12) & 0xF) * (8 - gx) * gz
                        + ((c11 >>> 12) & 0xF) * gx * gz) / (8 * 4);
                assertEquals((uCorners[c] >>> 6) & 0x3F, interpS, "sky corner mismatch at (" + gx + "," + gz + ")");
                assertEquals(uCorners[c] & 0x3F, interpB, "block corner mismatch at (" + gx + "," + gz + ")");
                assertEquals((uCorners[c] >>> 12) & 0xF, interpA, "AO corner mismatch at (" + gx + "," + gz + ")");
            }
        }
    }

    @Test
    void planePureFlatWaterMerges16x16OceanSurfaceIntoSingleTiledQuad() {
        WorldSectionSnapshot snap = emptySnapshot();
        for (int sz = 0; sz < WorldSectionSnapshot.SIZE; sz++) {
            for (int sx = 0; sx < WorldSectionSnapshot.SIZE; sx++) {
                snap.states()[WorldSectionSnapshot.index(sx, 5, sz)] = WATER;
                snap.states()[WorldSectionSnapshot.index(sx, 4, sz)] = STONE;
            }
        }
        SectionMesher mesher = new SectionMesher();
        WaterAndGlassStub data = new WaterAndGlassStub();

        // Pack OFF: 256 flat water cells merge into 1 tiled 16x16 GeneralQuad.
        MeshBuffers out = new MeshBuffers();
        mesher.mesh(snap, data, MesherOptions.PACK_OFF, out);
        assertEquals(0, out.axisCount(TRANSLUCENT));
        assertEquals(1, out.generalCount(TRANSLUCENT),
                "plane-pure 16x16 flat water surface must merge into 1 tiled GeneralQuad");
        int[] words = out.generalWords(TRANSLUCENT);
        int shadeWord = words[20];
        assertTrue((shadeWord & GeneralQuad.SHADE_FLAG_TILED) != 0, "merged water quad must carry SHADE_FLAG_TILED");
        assertEquals(15, (shadeWord >>> 16) & 0xF, "tileU - 1 must be 15 (16x)");
        assertEquals(15, (shadeWord >>> 20) & 0xF, "tileV - 1 must be 15 (16x)");
        assertEquals(0.0f, Float.intBitsToFloat(words[0]));
        assertEquals(16.0f, Float.intBitsToFloat(words[6]));
        assertEquals(16.0f, Float.intBitsToFloat(words[8]));

        // Pack ON: must NOT merge water (shader packs animate per-block water vertices).
        MeshBuffers packOut = new MeshBuffers();
        mesher.mesh(snap, data, PACK_ON_OPTS, packOut);
        assertEquals(256, packOut.generalCount(TRANSLUCENT),
                "pack-ON must keep water unmerged for vertex wave animation");
        assertEquals(0, packOut.generalWords(TRANSLUCENT)[20] & GeneralQuad.SHADE_FLAG_TILED);
    }

    @Test
    void nonPlanePureWaterSectionDoesNotMerge() {
        WorldSectionSnapshot snap = emptySnapshot();
        for (int sz = 0; sz < WorldSectionSnapshot.SIZE; sz++) {
            for (int sx = 0; sx < WorldSectionSnapshot.SIZE; sx++) {
                snap.states()[WorldSectionSnapshot.index(sx, 5, sz)] = WATER;
                snap.states()[WorldSectionSnapshot.index(sx, 4, sz)] = STONE;
            }
        }
        // Add stained glass above the water so the section is NOT plane-pure.
        setBlock(snap, 8, 8, 8, GLASS);

        SectionMesher mesher = new SectionMesher();
        WaterAndGlassStub data = new WaterAndGlassStub();
        MeshBuffers out = new MeshBuffers();
        mesher.mesh(snap, data, MesherOptions.PACK_OFF, out);

        assertEquals(256, out.generalCount(TRANSLUCENT),
                "non-plane-pure section must keep water quads unmerged for back-to-front sorting");
        assertEquals(0, out.generalWords(TRANSLUCENT)[20] & GeneralQuad.SHADE_FLAG_TILED);
    }
}
