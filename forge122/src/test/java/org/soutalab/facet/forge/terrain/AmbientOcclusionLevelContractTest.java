package org.soutalab.facet.forge.terrain;

import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.geometry.GeneralQuad;
import org.soutalab.facet.shader.block_rendering.BlockRenderingSettings;
import org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId;

import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for {@code ambientOcclusionLevel} (#3804):
 * <ul>
 *   <li>Pack directive value flows from {@link BlockRenderingSettings#ambientOcclusionLevel()}
 *       through {@link ForgeBlockFaceData#resolveAmbientOcclusionLevel(BlockRenderingSettings)}
 *       and {@link BlockFaceData#ambientOcclusionLevel()} into {@link SectionMesher}'s
 *       corner light field AO step (bits 12..15).</li>
 *   <li>Semantics: {@code effectiveAo = 1 - level * (1 - ao)}, quantized to {@code 1/15}
 *       steps ({@code 0..15}).</li>
 *   <li>{@code level = 1.0f} is byte-identical to the unscaled default path on both axis and
 *       general geometry.</li>
 *   <li>{@code level = 0.0f} disables smooth AO (step 15) without perturbing sky/block light
 *       sums (bits 0..11).</li>
 * </ul>
 */
class AmbientOcclusionLevelContractTest {

    private static final int SOLID = TerrainLayer.SOLID.ordinal();
    private static final int STONE = 1;
    private static final int FACING_GENERAL = 10;
    private static final int FLAT_CUBE = 11;
    private static final float[] UP_QUAD = {0, 1, 0, 0, 1, 1, 1, 1, 1, 1, 1, 0};

    private static BlockRenderingSettings packSettings(float ambientOcclusionLevel) {
        Object2IntMap<NamespacedId> empty = new Object2IntOpenHashMap<>();
        empty.defaultReturnValue(BlockRenderingSettings.UNMAPPED_ID);
        return new BlockRenderingSettings(
                Map.of(), empty, Map.of(), empty, empty,
                ambientOcclusionLevel, false, true, true);
    }

    private static SectionMesherTest.Stub stubWithLevel(float level) {
        SectionMesherTest.Stub stub = new SectionMesherTest.Stub();
        stub.ambientOcclusionLevel = level;
        stub.rows[0].translucent = true;
        stub.rows[0].ao = 1.0f;

        stub.rows[STONE].fullCube = true;
        stub.rows[STONE].occludes = true;
        stub.rows[STONE].translucent = false;
        stub.rows[STONE].ao = 0.2f;

        stub.rows[FACING_GENERAL].fullCube = false;
        stub.rows[FACING_GENERAL].occludes = false;
        stub.rows[FACING_GENERAL].translucent = true;
        stub.rows[FACING_GENERAL].ao = 1.0f;
        stub.rows[FACING_GENERAL].quads = new float[][]{UP_QUAD};
        stub.rows[FACING_GENERAL].quadCullFaces = new int[]{TerrainDirs.UP};
        stub.rows[FACING_GENERAL].quadNormals = new int[]{GeneralQuad.packNormal(0, 1, 0)};

        stub.rows[FLAT_CUBE].fullCube = true;
        stub.rows[FLAT_CUBE].occludes = true;
        stub.rows[FLAT_CUBE].translucent = false;
        stub.rows[FLAT_CUBE].ao = 0.2f;
        stub.rows[FLAT_CUBE].modelAo = false;
        return stub;
    }

    private static WorldSectionSnapshot litSnapshot() {
        WorldSectionSnapshot snap = new WorldSectionSnapshot();
        snap.fill(0, 0, 0);
        Arrays.fill(snap.skyLight(), (byte) 15);
        Arrays.fill(snap.blockLight(), (byte) 7);
        return snap;
    }

    private static void set(WorldSectionSnapshot snap, int x, int y, int z, int state) {
        snap.states()[WorldSectionSnapshot.index(x + 1, y + 1, z + 1)] = state;
    }

    private static int unpackCorner(int word, int cornerInPair) {
        return (word >> (cornerInPair * 16)) & 0xFFFF;
    }

    private static int aoStep(int field) {
        return (field >> 12) & 15;
    }

    private static int lightBits(int field) {
        return field & 0x0FFF;
    }

    @Test
    void quantizeAoStepMatchesEffectiveAoAndOneFifteenthGrid() {
        // Vanilla 4-sample combinations of 1.0f (air) and 0.2f (opaque cube):
        //   4 air:           rawAo = 1.0 -> level 1.0: 15, level 0.5: 15, level 0.0: 15
        //   3 air, 1 stone:  rawAo = 0.8 -> level 1.0: 12, level 0.5: round(0.9*15)=14, level 0.0: 15
        //   2 air, 2 stone:  rawAo = 0.6 -> level 1.0: 9,  level 0.5: round(0.8*15)=12, level 0.0: 15
        //   1 air, 3 stone:  rawAo = 0.4 -> level 1.0: 6,  level 0.5: round(0.7*15)=11, level 0.0: 15
        //   4 stone:         rawAo = 0.2 -> level 1.0: 3,  level 0.5: round(0.6*15)=9,  level 0.0: 15
        //   zero occlusion:  rawAo = 0.0 -> level 1.0: 0,  level 0.5: round(0.5*15)=8,  level 0.0: 15
        float[] sums = {4.0f, 3.2f, 2.4f, 1.6f, 0.8f, 0.0f};
        int[] expectedAt1 = {15, 12, 9, 6, 3, 0};
        int[] expectedAtHalf = {15, 14, 12, 11, 9, 8};

        for (int i = 0; i < sums.length; i++) {
            assertEquals(expectedAt1[i], SectionMesher.quantizeAoStep(sums[i], 1.0f),
                    "level=1.0 for aoSum=" + sums[i]);
            assertEquals(expectedAtHalf[i], SectionMesher.quantizeAoStep(sums[i], 0.5f),
                    "level=0.5 for aoSum=" + sums[i]);
            assertEquals(15, SectionMesher.quantizeAoStep(sums[i], 0.0f),
                    "level=0.0 disables AO for aoSum=" + sums[i]);
        }
    }

    @Test
    void quantizeAoStepAtLevelOneIsBitIdenticalToLegacyFormulaAcrossDenseSweep() {
        for (int i = -10; i <= 420; i++) {
            float aoSum = i * 0.01f;
            int legacy = Math.max(0, Math.min(15, Math.round(aoSum * 0.25f * 15.0f)));
            assertEquals(legacy, SectionMesher.quantizeAoStep(aoSum, 1.0f),
                    "level=1.0 must match legacy formula bit-for-bit at aoSum=" + aoSum);
        }
    }

    @Test
    void quantizeAoStepIsMonotonicInLevelAndRawAo() {
        float[] levels = {0.0f, 0.1f, 0.25f, 0.5f, 0.75f, 0.9f, 1.0f};
        for (int s = 0; s <= 40; s++) {
            float aoSum = s * 0.1f;
            int prev = 15;
            for (float level : levels) {
                int step = SectionMesher.quantizeAoStep(aoSum, level);
                assertTrue(step >= 0 && step <= 15, "step in [0, 15]");
                assertTrue(step <= prev,
                        "increasing level must not brighten AO (aoSum=" + aoSum + ", level=" + level + ")");
                prev = step;
            }
        }
        for (float level : levels) {
            int prev = 0;
            for (int s = 0; s <= 40; s++) {
                float aoSum = s * 0.1f;
                int step = SectionMesher.quantizeAoStep(aoSum, level);
                assertTrue(step >= prev,
                        "increasing aoSum must not darken AO (aoSum=" + aoSum + ", level=" + level + ")");
                prev = step;
            }
        }
    }

    @Test
    void resolveAndSanitizeAmbientOcclusionLevelNormalizesEdgeValues() {
        assertEquals(1.0f, ForgeBlockFaceData.resolveAmbientOcclusionLevel(null));
        assertEquals(0.0f, ForgeBlockFaceData.resolveAmbientOcclusionLevel(packSettings(0.0f)));
        assertEquals(0.5f, ForgeBlockFaceData.resolveAmbientOcclusionLevel(packSettings(0.5f)));
        assertEquals(0.75f, ForgeBlockFaceData.resolveAmbientOcclusionLevel(packSettings(0.75f)));
        assertEquals(1.0f, ForgeBlockFaceData.resolveAmbientOcclusionLevel(packSettings(1.0f)));

        assertEquals(1.0f, ForgeBlockFaceData.resolveAmbientOcclusionLevel(packSettings(Float.NaN)));
        assertEquals(1.0f, ForgeBlockFaceData.resolveAmbientOcclusionLevel(packSettings(Float.POSITIVE_INFINITY)));
        assertEquals(1.0f, ForgeBlockFaceData.resolveAmbientOcclusionLevel(packSettings(Float.NEGATIVE_INFINITY)));
        assertEquals(0.0f, ForgeBlockFaceData.resolveAmbientOcclusionLevel(packSettings(-0.5f)));
        assertEquals(1.0f, ForgeBlockFaceData.resolveAmbientOcclusionLevel(packSettings(1.5f)));

        // -0.0f normalizes to +0.0f
        float negZero = ForgeBlockFaceData.resolveAmbientOcclusionLevel(packSettings(-0.0f));
        assertEquals(Float.floatToRawIntBits(0.0f), Float.floatToRawIntBits(negZero));
    }

    @Test
    void axisFacesLevelOneIsByteIdenticalAndScalesOccludedCornersWithoutTouchingLight() {
        // Floor cube at (8, 8, 8) with a corner wall of two adjacent opaque cubes above it
        // at (7, 9, 8) and (8, 9, 7) — creates distinct AO levels across the UP face's 4 corners:
        // one occluded inner corner (2 opaque edges -> diag gated off -> aoSum = 1.0 + 0.2 + 0.2 + 0.2 = 1.6 -> rawAo 0.4),
        // two single-edge corners (aoSum = 3.2 -> rawAo 0.8),
        // and one unoccluded corner (aoSum = 4.0 -> rawAo 1.0).
        WorldSectionSnapshot snap = litSnapshot();
        set(snap, 8, 8, 8, STONE);
        set(snap, 7, 9, 8, STONE);
        set(snap, 8, 9, 7, STONE);

        SectionMesherTest.Stub defaultStub = stubWithLevel(1.0f);
        SectionMesherTest.Stub levelHalf = stubWithLevel(0.5f);
        SectionMesherTest.Stub levelZero = stubWithLevel(0.0f);

        MeshBuffers outDefault = new MeshBuffers();
        MeshBuffers outOne = new MeshBuffers();
        MeshBuffers outHalf = new MeshBuffers();
        MeshBuffers outZero = new MeshBuffers();

        SectionMesher mesher = new SectionMesher();
        mesher.mesh(snap, defaultStub, MesherOptions.PACK_OFF, outDefault);
        // Re-mesh with explicit level=1.0f after meshing with a non-1.0 level to verify
        // per-bake snapshot state does not leak across mesher invocations.
        mesher.mesh(snap, levelZero, MesherOptions.PACK_OFF, outZero);
        mesher.mesh(snap, stubWithLevel(1.0f), MesherOptions.PACK_OFF, outOne);

        // Byte-identical at level = 1.0f vs default BlockFaceData
        int count = outDefault.axisCount(SOLID);
        assertEquals(count, outOne.axisCount(SOLID));
        assertArrayEquals(
                Arrays.copyOf(outDefault.axisWords(SOLID), count * 4),
                Arrays.copyOf(outOne.axisWords(SOLID), count * 4),
                "axis quad words must be byte-identical at level=1.0");
        assertArrayEquals(
                Arrays.copyOf(outDefault.axisLightArray(SOLID), count * 2),
                Arrays.copyOf(outOne.axisLightArray(SOLID), count * 2),
                "axis corner light fields must be byte-identical at level=1.0");

        // Disable greedy so the 1:1 quad index mapping holds across all three levels.
        MesherOptions noGreedy = MesherOptions.PACK_OFF.withGreedyEnabled(false);
        mesher.mesh(snap, defaultStub, noGreedy, outOne);
        mesher.mesh(snap, levelHalf, noGreedy, outHalf);
        mesher.mesh(snap, levelZero, noGreedy, outZero);

        int n = outOne.axisCount(SOLID);
        assertEquals(n, outHalf.axisCount(SOLID));
        assertEquals(n, outZero.axisCount(SOLID));

        boolean sawOccludedCorner = false;
        boolean sawInnerCornerSixToEleven = false;
        for (int i = 0; i < n; i++) {
            for (int c = 0; c < 4; c++) {
                int f1 = unpackCorner(outOne.axisCornerLight(SOLID, i, c >> 1), c & 1);
                int fHalf = unpackCorner(outHalf.axisCornerLight(SOLID, i, c >> 1), c & 1);
                int f0 = unpackCorner(outZero.axisCornerLight(SOLID, i, c >> 1), c & 1);

                assertEquals(lightBits(f1), lightBits(fHalf), "sky/block sums unchanged at level=0.5");
                assertEquals(lightBits(f1), lightBits(f0), "sky/block sums unchanged at level=0.0");

                int ao1 = aoStep(f1);
                int aoHalf = aoStep(fHalf);
                int ao0 = aoStep(f0);
                assertEquals(15, ao0, "level=0.0 sets every corner AO step to 15");
                assertTrue(aoHalf >= ao1 && aoHalf <= 15, "level=0.5 softens or preserves AO");
                if (ao1 < 15) {
                    sawOccludedCorner = true;
                    assertTrue(aoHalf > ao1, "occluded corner AO step strictly increases at level=0.5");
                }
                if (ao1 == 6) {
                    sawInnerCornerSixToEleven = true;
                    assertEquals(11, aoHalf, "rawAo=0.4 (step 6) at level=0.5 quantizes to round(0.7*15)=11");
                }
            }
        }
        assertTrue(sawOccludedCorner, "scene must exercise at least one occluded axis corner");
        assertTrue(sawInnerCornerSixToEleven, "scene must exercise the rawAo=0.4 inner corner (step 6 -> 11)");
    }

    @Test
    void generalFacingQuadCornerFieldsScaleWithAmbientOcclusionLevel() {
        // Facing general quad (UP) at (8, 8, 8) with two adjacent opaque walls at (7, 9, 8) and (8, 9, 7).
        WorldSectionSnapshot snap = litSnapshot();
        set(snap, 8, 8, 8, FACING_GENERAL);
        set(snap, 7, 9, 8, STONE);
        set(snap, 8, 9, 7, STONE);

        MeshBuffers outDefault = new MeshBuffers();
        MeshBuffers outOne = new MeshBuffers();
        MeshBuffers outHalf = new MeshBuffers();
        MeshBuffers outZero = new MeshBuffers();

        SectionMesher mesher = new SectionMesher();
        mesher.mesh(snap, stubWithLevel(1.0f), MesherOptions.PACK_OFF, outDefault);
        mesher.mesh(snap, stubWithLevel(0.0f), MesherOptions.PACK_OFF, outZero);
        mesher.mesh(snap, stubWithLevel(0.5f), MesherOptions.PACK_OFF, outHalf);
        mesher.mesh(snap, stubWithLevel(1.0f), MesherOptions.PACK_OFF, outOne);

        assertEquals(1, outDefault.generalCount(SOLID));
        assertEquals(1, outOne.generalCount(SOLID));
        assertEquals(1, outHalf.generalCount(SOLID));
        assertEquals(1, outZero.generalCount(SOLID));

        boolean sawOccluded = false;
        for (int c = 0; c < 4; c++) {
            int fDef = unpackCorner(outDefault.generalCornerLight(SOLID, 0, c >> 1), c & 1);
            int f1 = unpackCorner(outOne.generalCornerLight(SOLID, 0, c >> 1), c & 1);
            int fHalf = unpackCorner(outHalf.generalCornerLight(SOLID, 0, c >> 1), c & 1);
            int f0 = unpackCorner(outZero.generalCornerLight(SOLID, 0, c >> 1), c & 1);

            assertEquals(fDef, f1, "general corner field must be bit-identical at level=1.0");
            assertEquals(lightBits(f1), lightBits(fHalf), "general sky/block sums unchanged at level=0.5");
            assertEquals(lightBits(f1), lightBits(f0), "general sky/block sums unchanged at level=0.0");
            assertEquals(15, aoStep(f0), "level=0.0 sets general corner AO step to 15");
            if (aoStep(f1) < 15) {
                sawOccluded = true;
                assertTrue(aoStep(fHalf) > aoStep(f1), "occluded general corner softens at level=0.5");
            }
        }
        assertTrue(sawOccluded, "general quad scene must exercise at least one occluded corner");
    }

    @Test
    void flatLightModelsStayUnoccludedAcrossAllLevels() {
        WorldSectionSnapshot snap = litSnapshot();
        set(snap, 8, 8, 8, FLAT_CUBE);
        set(snap, 7, 9, 8, STONE);
        set(snap, 8, 9, 7, STONE);

        SectionMesher mesher = new SectionMesher();
        for (float level : new float[]{0.0f, 0.5f, 1.0f}) {
            MeshBuffers out = new MeshBuffers();
            mesher.mesh(snap, stubWithLevel(level), MesherOptions.PACK_OFF, out);
            int n = out.axisCount(SOLID);
            assertTrue(n > 0);
            for (int i = 0; i < n; i++) {
                var q = out.axisQuad(SOLID, i);
                if (q.minX() == 8 && q.minY() == 8 && q.minZ() == 8) {
                    for (int c = 0; c < 4; c++) {
                        int field = unpackCorner(out.axisCornerLight(SOLID, i, c >> 1), c & 1);
                        assertEquals(15, aoStep(field),
                                "flat-light cube stays unoccluded (step 15) at level=" + level);
                    }
                }
            }
        }
    }
}
