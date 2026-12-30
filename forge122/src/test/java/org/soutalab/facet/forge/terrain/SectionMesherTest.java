package org.soutalab.facet.forge.terrain;

import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.geometry.GeneralQuad;
import org.soutalab.facet.core.geometry.FaceVariants;
import org.soutalab.facet.core.geometry.PackedAxisQuad;
import org.soutalab.facet.core.shader.TerrainVertexRequirements;
import org.soutalab.facet.core.mcpatcher.CtmFaceUvRewriter;
import org.soutalab.facet.core.mcpatcher.McPatcherPackScanner;
import org.soutalab.facet.core.mcpatcher.ModCtmTexture;
import org.soutalab.facet.core.mcpatcher.PackResourceSource;
import org.soutalab.facet.core.mcpatcher.TileRef;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The zero-based mesher's behaviour tables, against a hand-built {@link BlockFaceData}:
 * exposure culling, greedy merging and its boundaries, same-state merging, the D-57 leaf
 * decisions, the pack auxiliary column, pack-ON greedy exclusion, general quads and fluids.
 */
class SectionMesherTest {

    // State ids in the stub table.
    private static final int STONE = 1;
    private static final int STONE2 = 2;
    private static final int GLASS = 3;
    private static final int LEAVES = 4;
    private static final int TINT = 5;
    static final int MODEL = 6;
    private static final int SWAY = 7;
    private static final int FLUID = 8;
    // Row 9 belongs to SectionMesherFacingCullTest's ESCAPED state (it configures the
    // row itself and relies on the defaults for the fields it does not set), so the
    // liquid row takes the free end of the table.
    private static final int WATER = 15;

    /** A configurable stub table. Defaults describe an opaque stone cube. */
    static final class Stub implements BlockFaceData {
        static final class Row {
            boolean fullCube = true;
            boolean occludes = true;
            boolean cullsSame = false;
            int sameBlockGroup = 0;
            int liquidGroup = 0;
            int layer = TerrainLayer.SOLID.ordinal();
            int texture = 10;
            int alpha = 255;
            int topTintIndex = -1;
            boolean leaves = false;
            boolean liquid = false;
            boolean sideSolid = true;
            boolean noGreedy = false;
            short mcEntity = 0;
            float[][] quads = new float[0][];
            int quadTexture = 0;
            int[] quadTintIndices;
            boolean[] generalFaces = new boolean[6];
            int[] quadUvs = null;
            /** Per-quad cull facing (TerrainDirs index), parallel to quads; null = all -1. */
            int[] quadCullFaces = null;
            /** Per-quad baked light ({@code BlockFaceData.packBakedLight}), parallel to quads; null = none. */
            int[] quadBakedLight = null;
            /** Per-quad AO layer facing (TerrainDirs index), parallel to quads; null = all -1. */
            int[] quadLayerFaces = null;
            float ao = 1.0f;
            boolean modelAo = true;
            boolean translucent = false;
            int emission = 0;
            int variantClass = 0;
            FaceLook[] looks = null;
            int[] generalVariants = null;
            /** Per-quad packed normal, parallel to quads; null = all up (0, 1, 0). */
            int[] quadNormals = null;
            /** Per-quad signed-duplicate mark (#429 section 10); null = none. */
            boolean[] quadDuplicates = null;
            /** The real table and its state id that answer for this row's position offset; null = none. */
            BlockFaceData offsetSource = null;
            int offsetState = 0;
            boolean dynamic = false;
        }

        final Row[] rows = new Row[16];
        float ambientOcclusionLevel = 1.0f;
        final java.util.Set<Integer> opaqueTextures = new java.util.HashSet<>();
        TerrainCtm ctm;

        @Override
        public boolean isSpriteOpaque(int textureIndex) {
            return opaqueTextures.contains(textureIndex);
        }

        @Override
        public TerrainCtm terrainCtm() {
            return ctm;
        }

        Stub() {
            for (int i = 0; i < rows.length; i++) {
                rows[i] = new Row();
            }
            // State 0 is air: it occludes nothing and is solid on no side (the real table's
            // air row, without which every leaf looks "surrounded" by air).
            rows[0].fullCube = false;
            rows[0].occludes = false;
            rows[0].sideSolid = false;
            rows[0].translucent = true;
            rows[STONE].texture = 10;
            rows[STONE].ao = 0.2f;
            rows[STONE2].texture = 11;
            rows[GLASS].occludes = false;
            rows[GLASS].cullsSame = true;
            rows[GLASS].layer = TerrainLayer.CUTOUT.ordinal();
            rows[GLASS].texture = 20;
            rows[LEAVES].occludes = false;
            rows[LEAVES].layer = TerrainLayer.CUTOUT.ordinal();
            rows[LEAVES].texture = 30;
            rows[LEAVES].leaves = true;
            rows[LEAVES].sideSolid = false;
            rows[TINT].texture = 40;
            rows[TINT].topTintIndex = 0;
            rows[MODEL].fullCube = false;
            rows[MODEL].occludes = false;
            rows[MODEL].quads = new float[][]{{
                    0, 1, 0, 0, 1, 1, 1, 1, 1, 1, 1, 0}};
            rows[MODEL].quadTexture = 60;
            rows[SWAY].layer = TerrainLayer.CUTOUT.ordinal();
            rows[SWAY].texture = 50;
            rows[SWAY].noGreedy = true;
            rows[FLUID].fullCube = false;
            rows[FLUID].occludes = false;
            rows[FLUID].layer = TerrainLayer.TRANSLUCENT.ordinal();
            rows[FLUID].texture = 70;
            // A liquid state with a baked-model quad: like real water, the quad carries
            // no tint index (readGeneralQuad below always answers tintIndex = -1).
            rows[WATER].fullCube = false;
            rows[WATER].occludes = false;
            rows[WATER].layer = TerrainLayer.TRANSLUCENT.ordinal();
            rows[WATER].quads = new float[][]{{
                    0, 1, 0, 0, 1, 1, 1, 1, 1, 1, 1, 0}};
            rows[WATER].quadTexture = 80;
            rows[WATER].liquid = true;
        }

        @Override
        public boolean isAir(int state) {
            return state == 0;
        }

        @Override
        public boolean isFullCube(int state) {
            return rows[state].fullCube;
        }

        @Override
        public boolean occludes(int state, int dir) {
            return rows[state].occludes;
        }

        @Override
        public boolean cullsSameState(int state) {
            return rows[state].cullsSame;
        }

        @Override
        public int sameBlockCullGroup(int state) {
            return rows[state].sameBlockGroup;
        }

        @Override
        public int liquidMaterialGroup(int state) {
            return rows[state].liquidGroup;
        }

        @Override
        public int layer(int state) {
            return rows[state].layer;
        }

        @Override
        public int faceTexture(int state, int dir) {
            return rows[state].texture;
        }

        @Override
        public int faceCell(int state, int dir) {
            return 0;
        }

        @Override
        public int faceAlpha(int state, int dir) {
            return rows[state].alpha;
        }

        /** Sprite rectangles by texture index, for the mesher's mid-texcoord computation. */
        final java.util.Map<Integer, float[]> spriteRects = new java.util.HashMap<>();

        Stub withSpriteRect(int texture, float minU, float minV, float sizeU, float sizeV) {
            spriteRects.put(texture, new float[]{minU, minV, sizeU, sizeV});
            return this;
        }

        @Override
        public void spriteRect(int textureIndex, float[] out) {
            float[] rect = spriteRects.getOrDefault(textureIndex, new float[]{0.0f, 0.0f, 1.0f, 1.0f});
            System.arraycopy(rect, 0, out, 0, 4);
        }

        @Override
        public int faceTintIndex(int state, int dir) {
            return dir == TerrainDirs.UP ? rows[state].topTintIndex : -1;
        }

        @Override
        public boolean faceEscapesToGeneral(int state, int dir) {
            return rows[state].generalFaces[dir];
        }

        @Override
        public boolean isLeaves(int state) {
            return rows[state].leaves;
        }

        @Override
        public boolean isLiquid(int state) {
            return rows[state].liquid;
        }

        @Override
        public boolean isSideSolid(int state, int dir) {
            return rows[state].sideSolid;
        }

        @Override
        public int faceVariantClass(int state, int dir) {
            return rows[state].variantClass;
        }

        @Override
        public FaceLook[] faceLooks(int state, int dir) {
            return rows[state].looks;
        }

        @Override
        public int[] generalVariants(int state) {
            return rows[state].generalVariants;
        }

        @Override
        public boolean noGreedyWhenPack(int state) {
            return rows[state].noGreedy;
        }

        @Override
        public short mcEntityId(int state) {
            return rows[state].mcEntity;
        }

        @Override
        public int lightValue(int state) {
            return rows[state].emission;
        }

        @Override
        public float aoLightValue(int state) {
            return rows[state].ao;
        }

        @Override
        public float ambientOcclusionLevel() {
            return ambientOcclusionLevel;
        }

        @Override
        public boolean modelAmbientOcclusion(int state) {
            return rows[state].modelAo;
        }

        @Override
        public boolean isTranslucent(int state) {
            return rows[state].translucent;
        }

        @Override
        public int generalQuadCount(int state) {
            return rows[state].quads.length;
        }

        @Override
        public boolean isDynamicModel(int state) {
            return rows[state].dynamic;
        }

        @Override
        public boolean hasPositionOffset(int state) {
            Row row = rows[state];
            return row.offsetSource != null && row.offsetSource.hasPositionOffset(row.offsetState);
        }

        @Override
        public void positionOffset(int state, int worldX, int worldY, int worldZ, float[] out) {
            rows[state].offsetSource.positionOffset(rows[state].offsetState, worldX, worldY, worldZ, out);
        }

        @Override
        public boolean generalQuadDuplicate(int state, int quadIndex) {
            boolean[] duplicates = rows[state].quadDuplicates;
            return duplicates != null && quadIndex < duplicates.length && duplicates[quadIndex];
        }

        @Override
        public void readGeneralQuad(int state, int quadIndex, ModelQuadView out) {
            System.arraycopy(rows[state].quads[quadIndex], 0, out.positions, 0, 12);
            out.normalPacked = rows[state].quadNormals != null
                    ? rows[state].quadNormals[quadIndex]
                    : GeneralQuad.packNormal(0, 1, 0);
            out.textureIndex = rows[state].quadTexture;
            out.tintIndex = rows[state].quadTintIndices == null ? -1 : rows[state].quadTintIndices[quadIndex];
            out.noGreedyWhenPack = rows[state].noGreedy;
            int[] uvs = rows[state].quadUvs != null ? rows[state].quadUvs
                    : GeneralQuad.fullSpriteUvPackedCopy();
            System.arraycopy(uvs, 0, out.uvPacked, 0, 4);
            out.cullFace = rows[state].quadCullFaces != null
                    ? rows[state].quadCullFaces[quadIndex] : -1;
            out.layerFace = rows[state].quadLayerFaces != null
                    ? rows[state].quadLayerFaces[quadIndex] : -1;
            out.bakedLight = rows[state].quadBakedLight != null
                    ? rows[state].quadBakedLight[quadIndex] : 0;
        }
    }

    private static WorldSectionSnapshot snapshot() {
        WorldSectionSnapshot snap = new WorldSectionSnapshot();
        snap.fill(0, 0, 0);
        java.util.Arrays.fill(snap.skyLight(), (byte) 15);
        java.util.Arrays.fill(snap.blockLight(), (byte) 0);
        return snap;
    }

    /** Sets a cell by section-local coordinates (0..15). */
    static void set(WorldSectionSnapshot snap, int x, int y, int z, int state) {
        snap.states()[WorldSectionSnapshot.index(x + 1, y + 1, z + 1)] = state;
    }

    /** Sets a cell by raw snapshot coordinates (0..17), apron included. */
    private static void setApron(WorldSectionSnapshot snap, int x, int y, int z, int state) {
        snap.states()[WorldSectionSnapshot.index(x, y, z)] = state;
    }

    /** Fills every apron cell (everything outside the inner 16^3) with {@code state}. */
    private static void fillApron(WorldSectionSnapshot snap, int state) {
        for (int y = 0; y < WorldSectionSnapshot.SIZE; y++) {
            for (int z = 0; z < WorldSectionSnapshot.SIZE; z++) {
                for (int x = 0; x < WorldSectionSnapshot.SIZE; x++) {
                    if (!WorldSectionSnapshot.isInner(x, y, z)) {
                        setApron(snap, x, y, z, state);
                    }
                }
            }
        }
    }

    static MeshBuffers mesh(WorldSectionSnapshot snap, BlockFaceData data, MesherOptions options) {
        MeshBuffers out = new MeshBuffers();
        new SectionMesher().mesh(snap, data, options, out);
        return out;
    }

    private static List<PackedAxisQuad> quadsWithTexture(MeshBuffers out, int layer, int texture) {
        List<PackedAxisQuad> found = new ArrayList<>();
        for (int i = 0; i < out.axisCount(layer); i++) {
            PackedAxisQuad quad = out.axisQuad(layer, i);
            if (quad.textureIndex() == texture) {
                found.add(quad);
            }
        }
        return found;
    }

    // ---------------------------------------------------------------------------------------------
    // Eldritch centre warp (#2114 ruling parts 2+3+4): axis exclusion, subdivision seat
    // ---------------------------------------------------------------------------------------------

    private static final int ELD = 10;
    private static final int ELDRITCH_SPRITE = 13;
    private static final int ELDRITCH_TILE_TEXTURE = 400;

    /** A {@link TerrainCtm} whose only mod texture is an eldritch one on sprite 13. */
    private static TerrainCtm eldritchCtm() {
        TileRef base = TileRef.sprite("assets/facet/ctm_mod/eldritch/base.png");
        java.util.Map<TileRef, TerrainCtm.Tile> tiles =
                java.util.Map.of(base, new TerrainCtm.Tile(ELDRITCH_TILE_TEXTURE, 0));
        ModCtmTexture eldritch = new ModCtmTexture(ModCtmTexture.Type.ELDRITCH,
                "chisel:blocks/temple", 1, 1, List.of(base));
        java.util.Map<Integer, TerrainCtm.ModTexture> mods = java.util.Map.of(ELDRITCH_SPRITE,
                new TerrainCtm.ModTexture(eldritch, List.of(base), null, null));
        return new TerrainCtm(new org.soutalab.facet.core.mcpatcher.McPatcherPackIndex(
                        List.of(), List.of(), List.of()),
                i -> "minecraft:blocks/stone", i -> "minecraft:stone", i -> 0, i -> null,
                java.util.Map.of(), mods, java.util.Map.of(), ref -> tiles.get(ref),
                TerrainCtm.ModSettings.DEFAULT);
    }

    private static Stub eldritchStub() {
        Stub stub = new Stub();
        stub.rows[ELD].texture = ELDRITCH_SPRITE;
        stub.ctm = eldritchCtm();
        return stub;
    }

    @Test
    void eldritchFaceLeavesTheAxisPathAndSubdividesIntoFourGeneralQuads() {
        Stub stub = eldritchStub();
        WorldSectionSnapshot snap = snapshot();
        set(snap, 5, 5, 5, ELD);
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        int solid = TerrainLayer.SOLID.ordinal();
        // Six exposed faces, four sub-quads each, and no axis quad at all:
        // the face left the axis mask and did not vanish.
        assertEquals(24, out.generalCount(solid));
        assertEquals(0, out.axisCount(solid));
        for (int q = 0; q < out.generalCount(solid); q++) {
            assertEquals(ELDRITCH_TILE_TEXTURE, out.generalQuad(solid, q).textureIndex());
        }
        // The shared centre vertex of the south face (plane z = 6, centre
        // (5.5, 5.5, 6)) carries the expected warped UV, hand-computed from
        // the eldritch seed for the block's world position (5, 5, 5).
        float[] expected = new float[2];
        ModCtmTexture.eldritchCentreOffset(
                net.minecraft.util.math.MathHelper.getPositionRandom(
                        new net.minecraft.util.math.BlockPos(5 & 7, 5 & 7, 5 & 7)),
                TerrainDirs.SOUTH, expected);
        boolean centreSeen = false;
        for (int q = 0; q < out.generalCount(solid); q++) {
            GeneralQuad quad = out.generalQuad(solid, q);
            float[] p = quad.positions();
            for (int c = 0; c < 4; c++) {
                if (p[c * 3] == 5.5f && p[c * 3 + 1] == 5.5f && p[c * 3 + 2] == 6.0f) {
                    centreSeen = true;
                    assertEquals(0.5f + expected[0],
                            GeneralQuad.unpackUvU(quad.uvPacked()[c]), 1.0f / 32768.0f);
                    assertEquals(0.5f + expected[1],
                            GeneralQuad.unpackUvV(quad.uvPacked()[c]), 1.0f / 32768.0f);
                }
            }
        }
        assertTrue(centreSeen, "the south face's centre vertex was emitted");
    }

    @Test
    void eldritchFacesNeverEnterAMergedAxisRectangle() {
        Stub stub = eldritchStub();
        WorldSectionSnapshot snap = snapshot();
        set(snap, 5, 5, 5, ELD);
        set(snap, 6, 5, 5, ELD);
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        int solid = TerrainLayer.SOLID.ordinal();
        assertEquals(0, out.axisCount(solid));
        // Ten exposed faces (the shared face is occluded), four sub-quads each.
        assertEquals(40, out.generalCount(solid));
    }

    @Test
    void eldritchFaceBetweenSameCullNeighboursIsCulledNotSubdivided() {
        // #5134: the eldritch exclusion runs before the same-state
        // correction, so without a guard the subdivision seat resurrects a
        // face that same-state culling would have removed. The neighbour
        // here occludes nothing (the glass-family shape), so the shared
        // faces survive the occlusion mask and only same-state culling can
        // drop them.
        Stub stub = eldritchStub();
        stub.rows[ELD].occludes = false;
        stub.rows[ELD].cullsSame = true;
        WorldSectionSnapshot snap = snapshot();
        set(snap, 5, 5, 5, ELD);
        set(snap, 6, 5, 5, ELD);
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        int solid = TerrainLayer.SOLID.ordinal();
        assertEquals(0, out.axisCount(solid),
                "the culled shared faces must not reappear on the axis path either");
        // Ten exposed faces subdivided; the two shared faces are culled,
        // not resurrected as subdivided eldritch quads (which would be 48).
        assertEquals(40, out.generalCount(solid));
    }

    @Test
    void nonEldritchFaceIsByteIdenticalWithAnEldritchCtmPresent() {
        WorldSectionSnapshot snap = snapshot();
        set(snap, 5, 5, 5, STONE);
        MeshBuffers plain = mesh(snap, new Stub(), MesherOptions.PACK_OFF);
        MeshBuffers withCtm = mesh(snap, eldritchStub(), MesherOptions.PACK_OFF);
        for (int layer = 0; layer < TerrainLayer.COUNT; layer++) {
            assertEquals(plain.axisCount(layer), withCtm.axisCount(layer));
            assertEquals(plain.generalCount(layer), withCtm.generalCount(layer));
            for (int q = 0; q < plain.axisCount(layer); q++) {
                assertEquals(plain.axisQuad(layer, q), withCtm.axisQuad(layer, q));
            }
        }
    }

    @Test
    void ctmResolvesOriginalFacesAcrossTheApronAndCarriesPackedUv() throws java.io.IOException {
        Stub stub = new Stub();
        WorldSectionSnapshot snap = snapshot();
        set(snap, 15, 5, 5, STONE);
        set(snap, 16, 5, 5, STONE); // east apron, connects on the south face
        set(snap, 4, 5, 5, MODEL);
        int[] uv = {GeneralQuad.packUv(0.25f, 0.5f), GeneralQuad.packUv(0.75f, 0.5f),
                GeneralQuad.packUv(0.75f, 1.0f), GeneralQuad.packUv(0.25f, 1.0f)};
        stub.rows[MODEL].quadUvs = uv;
        stub.rows[MODEL].quadCullFaces = new int[]{TerrainDirs.UP};
        String root = "assets/minecraft/optifine/ctm/";
        var rules = McPatcherPackScanner.scan(PackResourceSource.ofMap(java.util.Map.of(
                root + "axis.properties", ("matchTiles=axis\nfaces=south\nconnect=block\n"
                        + "method=ctm\ntiles=0-46\n").getBytes(java.nio.charset.StandardCharsets.UTF_8),
                root + "model.properties", ("matchTiles=model\nfaces=up\nmethod=fixed\ntiles=model_tile\n")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8)))).index();
        int modelTexture = stub.rows[MODEL].quadTexture;
        stub.ctm = new TerrainCtm(rules, i -> i == 10 ? "minecraft:blocks/axis"
                : i == modelTexture ? "minecraft:blocks/model" : null,
                i -> "state_" + i, i -> 0, i -> null,
                java.util.Map.of(TileRef.sprite(root + "1.png"), new TerrainCtm.Tile(50, 3),
                        TileRef.sprite(root + "model_tile.png"), new TerrainCtm.Tile(51, 4)));
        MeshBuffers mesh = mesh(snap, stub, MesherOptions.PACK_OFF);
        var changed = quadsWithTexture(mesh, TerrainLayer.SOLID.ordinal(), 50);
        assertEquals(1, changed.size());
        assertEquals(2, changed.getFirst().axis());
        assertFalse(changed.getFirst().negativeFacing());
        assertEquals(3, changed.getFirst().cellU());
        assertEquals(4, quadsWithTexture(mesh, TerrainLayer.SOLID.ordinal(), 10).size());
        var model = mesh.generalLayerList(TerrainLayer.SOLID.ordinal()).getFirst();
        assertEquals(51, model.textureIndex());
        org.junit.jupiter.api.Assertions.assertArrayEquals(CtmFaceUvRewriter.carryLocal(uv), model.uvPacked());
    }

    @Test
    void eldritchApronCellsAreSkippedAndInnerSubdivisionIsUnchanged() {
        Stub stub = eldritchStub();
        WorldSectionSnapshot plain = snapshot();
        set(plain, 5, 5, 5, ELD);
        MeshBuffers expected = mesh(plain, stub, MesherOptions.PACK_OFF);

        WorldSectionSnapshot withApron = snapshot();
        set(withApron, 5, 5, 5, ELD);
        fillApron(withApron, ELD);
        MeshBuffers actual = mesh(withApron, stub, MesherOptions.PACK_OFF);

        int solid = TerrainLayer.SOLID.ordinal();
        assertEquals(24, actual.generalCount(solid),
                "the inner block keeps all six faces, four sub-quads each");
        assertEquals(0, actual.axisCount(solid), "no eldritch face stays on the axis path");
        assertEquals(0, actual.generalTotal() - actual.generalCount(solid),
                "apron cells never emit general quads");
        assertEquals(expected.generalCount(solid), actual.generalCount(solid));
        for (int q = 0; q < expected.generalCount(solid); q++) {
            GeneralQuad want = expected.generalQuad(solid, q);
            GeneralQuad got = actual.generalQuad(solid, q);
            assertEquals(want, got, "apron cells must not change inner quad " + q);
            assertEquals(expected.generalCornerLight(solid, q, 0),
                    actual.generalCornerLight(solid, q, 0));
            assertEquals(expected.generalCornerLight(solid, q, 1),
                    actual.generalCornerLight(solid, q, 1));
            for (int c = 0; c < 4; c++) {
                assertTrue(got.cornerX(c) >= 0.0f && got.cornerX(c) <= 16.0f
                                && got.cornerY(c) >= 0.0f && got.cornerY(c) <= 16.0f
                                && got.cornerZ(c) >= 0.0f && got.cornerZ(c) <= 16.0f,
                        "every emitted quad stays inside the section");
            }
        }
    }

    @Test
    void eldritchInnerFaceAgainstAnApronNeighbourIsCulledNormally() {
        Stub stub = eldritchStub();
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 0, 8, ELD);
        // The apron cell directly below the inner cell (block y = -1).
        setApron(snap, 9, 0, 9, ELD);
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        int solid = TerrainLayer.SOLID.ordinal();
        assertEquals(20, out.generalCount(solid),
                "the apron neighbour occludes the inner DOWN face; five faces subdivide");
        assertEquals(0, out.axisCount(solid));
        for (int q = 0; q < out.generalCount(solid); q++) {
            GeneralQuad quad = out.generalQuad(solid, q);
            for (int c = 0; c < 4; c++) {
                assertTrue(quad.cornerY(c) >= 0.0f && quad.cornerY(c) <= 16.0f,
                        "the apron neighbour adds no quad of its own");
            }
        }
    }

    @Test
    void eldritchCaptureHoldsMoreThanVolumeFaces() {
        Stub stub = eldritchStub();
        WorldSectionSnapshot snap = snapshot();
        int cells = 0;
        for (int y = 2; y <= 14; y++) {
            for (int z = 2; z <= 14; z++) {
                for (int x = 2; x <= 14; x++) {
                    if (((x + y + z) & 1) == 0) {
                        set(snap, x, y, z, ELD);
                        cells++;
                    }
                }
            }
        }
        int faces = cells * TerrainDirs.COUNT;
        assertTrue(faces > WorldSectionSnapshot.VOLUME,
                "the checkerboard exposes " + faces + " faces, more than one per snapshot cell");
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        int solid = TerrainLayer.SOLID.ordinal();
        assertEquals(0, out.axisCount(solid),
                "capacity overflow would leave faces on the axis path");
        assertEquals(faces * 4, out.generalCount(solid),
                "every exposed eldritch face subdivides into four general quads");
        assertEquals(faces * 4, out.generalTotal());
    }

    @Test
    void eldritchSubdivisionScratchIsReusedAcrossMeshes() {
        Stub stub = eldritchStub();
        WorldSectionSnapshot snap = snapshot();
        set(snap, 5, 5, 5, ELD);
        set(snap, 6, 5, 5, ELD);
        SectionMesher reusable = new SectionMesher();
        MeshBuffers first = new MeshBuffers();
        reusable.mesh(snap, stub, MesherOptions.PACK_OFF, first);
        MeshBuffers second = new MeshBuffers();
        reusable.mesh(snap, stub, MesherOptions.PACK_OFF, second);
        MeshBuffers fresh = mesh(snap, stub, MesherOptions.PACK_OFF);
        int solid = TerrainLayer.SOLID.ordinal();
        assertEquals(40, first.generalCount(solid));
        assertEquals(first.generalCount(solid), second.generalCount(solid));
        for (int q = 0; q < fresh.generalCount(solid); q++) {
            assertEquals(fresh.generalQuad(solid, q), first.generalQuad(solid, q));
            assertEquals(fresh.generalQuad(solid, q), second.generalQuad(solid, q));
        }
    }

    /** A pillar texture over {@code sprite}: cap tile 400, sheet quarters 401-404. */
    private static TerrainCtm pillarCtm(int sprite) {
        var tiles = new java.util.HashMap<TileRef, TerrainCtm.Tile>();
        var refs = new ArrayList<TileRef>();
        for (int tile = 0; tile < 5; tile++) {
            var ref = TileRef.sprite("assets/facet/ctm_mod/mod3/" + tile + ".png");
            refs.add(ref);
            tiles.put(ref, new TerrainCtm.Tile(400 + tile, tile));
        }
        var texture = new org.soutalab.facet.core.mcpatcher.ModCtmTexture(
                org.soutalab.facet.core.mcpatcher.ModCtmTexture.Type.PILLAR,
                "chisel:blocks/marblepillar/wideplain-top", 1, 1, refs);
        return new TerrainCtm(
                new org.soutalab.facet.core.mcpatcher.McPatcherPackIndex(List.of(), List.of(), List.of()),
                i -> i == sprite ? "chisel:blocks/marblepillar/wideplain-top" : null,
                i -> "chisel:marblepillar", i -> 0, i -> null, java.util.Map.of(),
                java.util.Map.of(sprite, new TerrainCtm.ModTexture(texture, refs, null, null)),
                java.util.Map.of(), tiles::get, TerrainCtm.ModSettings.DEFAULT);
    }

    @Test
    void eastWestPillarFacesCarryTheirRotationAndDoNotMerge() {
        Stub stub = new Stub();
        stub.ctm = pillarCtm(stub.rows[STONE].texture);
        // The cap cell is the face cell, so the variant class still applies to caps and
        // the pillar rotation composes over its pick.
        stub.rows[STONE].variantClass = 1;
        WorldSectionSnapshot snap = snapshot();
        int east = 1 << TerrainDirs.EAST;
        int west = 1 << TerrainDirs.WEST;
        for (int x = 6; x <= 9; x++) {
            set(snap, x, 8, 8, STONE);
        }
        snap.setPillarMask(WorldSectionSnapshot.index(7, 9, 9), east);
        snap.setPillarMask(WorldSectionSnapshot.index(8, 9, 9), east | west);
        snap.setPillarMask(WorldSectionSnapshot.index(9, 9, 9), west | east);
        snap.setPillarMask(WorldSectionSnapshot.index(10, 9, 9), west);
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        int solid = TerrainLayer.SOLID.ordinal();
        // South faces: end quarters and two middles. The middles share tile, light and
        // orientation 6 (SWAP|FLIP_V) yet stay single-block quads, as only a single
        // face can carry its own orientation.
        var southMiddle = quadsWithTexture(out, solid, 403).stream()
                .filter(q -> q.axis() == 2 && !q.negativeFacing()).toList();
        assertEquals(2, southMiddle.size());
        for (PackedAxisQuad q : southMiddle) {
            assertEquals(1, q.extentU());
            assertEquals(1, q.extentV());
            assertEquals(6, q.orientation());
        }
        var northMiddle = quadsWithTexture(out, solid, 403).stream()
                .filter(q -> q.axis() == 2 && q.negativeFacing()).toList();
        assertEquals(2, northMiddle.size());
        for (PackedAxisQuad q : northMiddle) {
            assertEquals(5, q.orientation(), "north rotation 3 is SWAP|FLIP_U");
        }
        // End caps: east turned half a turn (3 = FLIP_U|FLIP_V) composed over the
        // variant pick, west unturned.
        var caps = quadsWithTexture(out, solid, 400);
        assertEquals(2, caps.size());
        for (PackedAxisQuad q : caps) {
            assertEquals(0, q.axis());
            if (q.negativeFacing()) {
                int pick = FaceVariants.positionPick(6, 8, 8) % FaceVariants.variants(1);
                assertEquals(FaceVariants.orientation(1, TerrainDirs.WEST, pick), q.orientation());
            } else {
                int pick = FaceVariants.positionPick(9, 8, 8) % FaceVariants.variants(1);
                assertEquals(FaceVariants.compose(3,
                        FaceVariants.orientation(1, TerrainDirs.EAST, pick)), q.orientation());
            }
        }
    }

    @Test
    void verticalPillarSidesMergeLikePlainFaces() {
        Stub stub = new Stub();
        stub.ctm = pillarCtm(stub.rows[STONE].texture);
        WorldSectionSnapshot snap = snapshot();
        int up = 1 << TerrainDirs.UP;
        int down = 1 << TerrainDirs.DOWN;
        for (int y = 6; y <= 9; y++) {
            set(snap, 8, y, 8, STONE);
        }
        snap.setPillarMask(WorldSectionSnapshot.index(9, 7, 9), up);
        snap.setPillarMask(WorldSectionSnapshot.index(9, 8, 9), up | down);
        snap.setPillarMask(WorldSectionSnapshot.index(9, 9, 9), up | down);
        snap.setPillarMask(WorldSectionSnapshot.index(9, 10, 9), down);
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        int solid = TerrainLayer.SOLID.ordinal();
        // The two middle sides share the bottom-left quarter at orientation 0, so they
        // greedy-merge into one 1x2 quad; the ends keep their own quarters.
        var middle = quadsWithTexture(out, solid, 403).stream()
                .filter(q -> q.axis() == 2 && !q.negativeFacing()).toList();
        assertEquals(1, middle.size());
        assertEquals(1, middle.getFirst().extentU());
        assertEquals(2, middle.getFirst().extentV());
        assertEquals(0, middle.getFirst().orientation());
        assertEquals(1, quadsWithTexture(out, solid, 404).stream()
                .filter(q -> q.axis() == 2 && !q.negativeFacing()).count());
        assertEquals(1, quadsWithTexture(out, solid, 402).stream()
                .filter(q -> q.axis() == 2 && !q.negativeFacing()).count());
        // Caps above and below.
        assertEquals(2, quadsWithTexture(out, solid, 400).size());
    }

    @Test
    void generalPillarQuadUvsTurnWithThePillar() {
        Stub stub = new Stub();
        stub.rows[MODEL].quadTexture = stub.rows[STONE].texture;
        stub.rows[MODEL].quadCullFaces = new int[]{TerrainDirs.SOUTH};
        stub.rows[MODEL].quadUvs = new int[]{GeneralQuad.packUv(0.25f, 0.5f),
                GeneralQuad.packUv(0.75f, 0.5f), GeneralQuad.packUv(0.75f, 1.0f),
                GeneralQuad.packUv(0.25f, 1.0f)};
        stub.ctm = pillarCtm(stub.rows[STONE].texture);
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, MODEL);
        snap.setPillarMask(WorldSectionSnapshot.index(9, 9, 9),
                (1 << TerrainDirs.EAST) | (1 << TerrainDirs.WEST));
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        var general = out.generalLayerList(TerrainLayer.SOLID.ordinal());
        assertEquals(1, general.size());
        assertEquals(403, general.getFirst().textureIndex());
        // South face of an east-west pillar turns once: (u, v) -> (v, 1 - u).
        org.junit.jupiter.api.Assertions.assertArrayEquals(new int[]{
                GeneralQuad.packUv(0.5f, 0.75f), GeneralQuad.packUv(0.5f, 0.25f),
                GeneralQuad.packUv(1.0f, 0.25f), GeneralQuad.packUv(1.0f, 0.75f)},
                general.getFirst().uvPacked());
    }

    /**
     * A pillar mod texture on {@code sprite} plus a south-face overlay rule for
     * the general path: the overlay's UVs must follow the quad's own mapping,
     * before the pillar replacement rotates them.
     */
    private static TerrainCtm pillarOverlayCtm(int sprite) throws java.io.IOException {
        var tiles = new java.util.HashMap<TileRef, TerrainCtm.Tile>();
        var refs = new ArrayList<TileRef>();
        for (int tile = 0; tile < 5; tile++) {
            var ref = TileRef.sprite("assets/facet/ctm_mod/mod3/" + tile + ".png");
            refs.add(ref);
            tiles.put(ref, new TerrainCtm.Tile(400 + tile, tile));
        }
        var texture = new org.soutalab.facet.core.mcpatcher.ModCtmTexture(
                org.soutalab.facet.core.mcpatcher.ModCtmTexture.Type.PILLAR,
                "chisel:blocks/marblepillar/wideplain-top", 1, 1, refs);
        String root = "assets/minecraft/optifine/ctm/";
        var rules = McPatcherPackScanner.scan(PackResourceSource.ofMap(java.util.Map.of(
                root + "overlay.properties", ("matchBlocks=stone\nfaces=south\nmethod=overlay_random\n"
                        + "tiles=0\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)))).index();
        tiles.put(TileRef.sprite(root + "0.png"), new TerrainCtm.Tile(51, 4));
        return new TerrainCtm(rules,
                i -> i == sprite ? "chisel:blocks/marblepillar/wideplain-top" : null,
                i -> "minecraft:stone", i -> 0, i -> null, tiles,
                java.util.Map.of(sprite, new TerrainCtm.ModTexture(texture, refs, null, null)),
                java.util.Map.of(), tiles::get, TerrainCtm.ModSettings.DEFAULT);
    }

    @Test
    void generalQuadOverlayKeepsOriginalUvsAcrossPillarRotation() throws java.io.IOException {
        Stub stub = new Stub();
        stub.rows[MODEL].quadTexture = 10;
        stub.rows[MODEL].quadCullFaces = new int[]{TerrainDirs.SOUTH};
        int[] uvs = {GeneralQuad.packUv(0.25f, 0.5f), GeneralQuad.packUv(0.75f, 0.5f),
                GeneralQuad.packUv(0.75f, 1.0f), GeneralQuad.packUv(0.25f, 1.0f)};
        stub.rows[MODEL].quadUvs = uvs;
        stub.ctm = pillarOverlayCtm(stub.rows[MODEL].quadTexture);
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, MODEL);
        set(snap, 10, 8, 8, MODEL);
        snap.setPillarMask(WorldSectionSnapshot.index(9, 9, 9),
                (1 << TerrainDirs.EAST) | (1 << TerrainDirs.WEST));
        snap.setPillarMask(WorldSectionSnapshot.index(11, 9, 9), 0);
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        int solid = TerrainLayer.SOLID.ordinal();
        int cutout = TerrainLayer.CUTOUT.ordinal();
        assertEquals(2, out.generalCount(solid));
        assertEquals(2, out.generalCount(cutout));
        // Cell (8,8,8): the pillar's south face turns (tile 403, orientation 6).
        GeneralQuad rotatedBase = out.generalQuad(solid, 0);
        assertEquals(403, rotatedBase.textureIndex());
        org.junit.jupiter.api.Assertions.assertArrayEquals(new int[]{
                GeneralQuad.packUv(0.5f, 0.75f), GeneralQuad.packUv(0.5f, 0.25f),
                GeneralQuad.packUv(1.0f, 0.25f), GeneralQuad.packUv(1.0f, 0.75f)},
                rotatedBase.uvPacked());
        // Cell (10,8,8): pillar mask 0 draws the plain side quarter unrotated.
        GeneralQuad plainBase = out.generalQuad(solid, 1);
        assertEquals(401, plainBase.textureIndex());
        org.junit.jupiter.api.Assertions.assertArrayEquals(uvs, plainBase.uvPacked());
        // Both overlays keep the quad's original UV mapping, not the rotating tile's.
        assertEquals(51, out.generalQuad(cutout, 0).textureIndex());
        org.junit.jupiter.api.Assertions.assertArrayEquals(uvs,
                out.generalQuad(cutout, 0).uvPacked(),
                "an oriented base quad's overlay keeps the pre-rotation UVs");
        org.junit.jupiter.api.Assertions.assertArrayEquals(uvs,
                out.generalQuad(cutout, 1).uvPacked(),
                "an unoriented base quad's overlay carries the quad's own UVs");
        for (int q = 0; q < 2; q++) {
            GeneralQuad base = out.generalQuad(solid, q);
            GeneralQuad overlay = out.generalQuad(cutout, q);
            for (int c = 0; c < 4; c++) {
                assertEquals(base.cornerX(c), overlay.cornerX(c));
                assertEquals(base.cornerY(c), overlay.cornerY(c));
                assertEquals(base.cornerZ(c), overlay.cornerZ(c));
            }
        }
    }

    @Test
    void overlayCtmAddsCutoutAfterTheSolidBase() throws java.io.IOException {
        Stub stub = new Stub();
        WorldSectionSnapshot snap = snapshot();
        set(snap, 6, 6, 6, STONE);
        String root = "assets/minecraft/optifine/ctm/";
        var rules = McPatcherPackScanner.scan(PackResourceSource.ofMap(java.util.Map.of(
                root + "overlay.properties", ("matchBlocks=stone\nfaces=up\nmethod=overlay_ctm\n"
                        + "tiles=0-46\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)))).index();
        stub.ctm = new TerrainCtm(rules, i -> null, i -> "minecraft:stone", i -> 0, i -> null,
                java.util.Map.of(TileRef.sprite(root + "0.png"), new TerrainCtm.Tile(51, 4)));
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        assertEquals(6, quadsWithTexture(out, TerrainLayer.SOLID.ordinal(), 10).size());
        var overlays = quadsWithTexture(out, TerrainLayer.CUTOUT.ordinal(), 51);
        assertEquals(1, overlays.size());
        assertEquals(1, overlays.getFirst().axis());
        assertEquals(7, overlays.getFirst().minY());
    }

    @Test
    void overlayRandomAddsCutoutAfterTheSolidBaseAndDoesNotReplaceIt() throws java.io.IOException {
        Stub stub = new Stub();
        WorldSectionSnapshot snap = snapshot();
        set(snap, 6, 6, 6, STONE);
        String root = "assets/minecraft/optifine/ctm/";
        var rules = McPatcherPackScanner.scan(PackResourceSource.ofMap(java.util.Map.of(
                root + "overlay.properties", ("matchBlocks=stone\nfaces=up\nmethod=overlay_random\n"
                        + "tiles=0\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)))).index();
        stub.ctm = new TerrainCtm(rules, i -> null, i -> "minecraft:stone", i -> 0, i -> null,
                java.util.Map.of(TileRef.sprite(root + "0.png"), new TerrainCtm.Tile(51, 4)));
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        // The base face keeps its own texture on all six faces; the overlay is a
        // second quad, not a replacement.
        assertEquals(6, quadsWithTexture(out, TerrainLayer.SOLID.ordinal(), 10).size());
        var overlays = quadsWithTexture(out, TerrainLayer.CUTOUT.ordinal(), 51);
        assertEquals(1, overlays.size());
        assertEquals(1, overlays.getFirst().axis());
        assertEquals(7, overlays.getFirst().minY());
    }

    @Test
    void overlayRepeatAddsCutoutAfterTheSolidBaseAndDoesNotReplaceIt() throws java.io.IOException {
        Stub stub = new Stub();
        WorldSectionSnapshot snap = snapshot();
        set(snap, 6, 6, 6, STONE);
        String root = "assets/minecraft/optifine/ctm/";
        var rules = McPatcherPackScanner.scan(PackResourceSource.ofMap(java.util.Map.of(
                root + "overlay.properties", ("matchBlocks=stone\nfaces=up\nmethod=overlay_repeat\n"
                        + "width=1\nheight=1\ntiles=0\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)))).index();
        stub.ctm = new TerrainCtm(rules, i -> null, i -> "minecraft:stone", i -> 0, i -> null,
                java.util.Map.of(TileRef.sprite(root + "0.png"), new TerrainCtm.Tile(51, 4)));
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        assertEquals(6, quadsWithTexture(out, TerrainLayer.SOLID.ordinal(), 10).size());
        var overlays = quadsWithTexture(out, TerrainLayer.CUTOUT.ordinal(), 51);
        assertEquals(1, overlays.size());
        assertEquals(1, overlays.getFirst().axis());
        assertEquals(7, overlays.getFirst().minY());
    }

    @Test
    void overlayFixedAddsCutoutAfterTheSolidBaseAndDoesNotReplaceIt() throws java.io.IOException {
        Stub stub = new Stub();
        WorldSectionSnapshot snap = snapshot();
        set(snap, 6, 6, 6, STONE);
        String root = "assets/minecraft/optifine/ctm/";
        var rules = McPatcherPackScanner.scan(PackResourceSource.ofMap(java.util.Map.of(
                root + "overlay.properties", ("matchBlocks=stone\nfaces=up\nmethod=overlay_fixed\n"
                        + "tiles=0\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)))).index();
        stub.ctm = new TerrainCtm(rules, i -> null, i -> "minecraft:stone", i -> 0, i -> null,
                java.util.Map.of(TileRef.sprite(root + "0.png"), new TerrainCtm.Tile(51, 4)));
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        // The base face keeps its own texture on all six faces; the overlay is a
        // second quad, not a replacement.
        assertEquals(6, quadsWithTexture(out, TerrainLayer.SOLID.ordinal(), 10).size());
        var overlays = quadsWithTexture(out, TerrainLayer.CUTOUT.ordinal(), 51);
        assertEquals(1, overlays.size());
        assertEquals(1, overlays.getFirst().axis());
        assertEquals(7, overlays.getFirst().minY());
    }

    /** A TerrainCtm carrying only an emissive map: base texture 10 glows with sprite 61. */
    private static TerrainCtm emissiveCtm(java.util.Map<Integer, TerrainCtm.Tile> emissive) {
        return new TerrainCtm(new org.soutalab.facet.core.mcpatcher.McPatcherPackIndex(
                java.util.List.of(), java.util.List.of(), java.util.List.of()),
                i -> null, i -> "minecraft:stone", i -> 0, i -> null,
                java.util.Map.of(), java.util.Map.of(), java.util.Map.of(), ref -> null,
                TerrainCtm.ModSettings.DEFAULT, TerrainCtm.StateProperties.NONE, emissive);
    }

    @Test
    void emissiveSheetAddsFullbrightCutoutQuadOverEveryAxisFace() {
        Stub stub = new Stub();
        stub.ctm = emissiveCtm(java.util.Map.of(10, new TerrainCtm.Tile(61, 4)));
        WorldSectionSnapshot snap = snapshot();
        // Darkness: the base face's own light is low, the emissive quad must not inherit it.
        java.util.Arrays.fill(snap.skyLight(), (byte) 0);
        java.util.Arrays.fill(snap.blockLight(), (byte) 0);
        set(snap, 6, 6, 6, STONE);
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        assertEquals(6, quadsWithTexture(out, TerrainLayer.SOLID.ordinal(), 10).size());
        var emissive = quadsWithTexture(out, TerrainLayer.CUTOUT.ordinal(), 61);
        assertEquals(6, emissive.size());
        for (PackedAxisQuad quad : emissive) {
            assertEquals(15, quad.skyLight(), "emissive quad is fullbright (sky)");
            assertEquals(15, quad.blockLight(), "emissive quad is fullbright (block)");
        }
    }

    @Test
    void emissiveFollowsTheCtmReplacementTextureNotTheReplacedBase() throws java.io.IOException {
        Stub stub = new Stub();
        WorldSectionSnapshot snap = snapshot();
        set(snap, 6, 6, 6, STONE);
        String root = "assets/minecraft/optifine/ctm/";
        var rules = McPatcherPackScanner.scan(PackResourceSource.ofMap(java.util.Map.of(
                root + "fixed.properties", ("matchBlocks=stone\nfaces=up\nmethod=fixed\n"
                        + "tiles=0\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)))).index();
        // Base texture 10 has an emissive sheet (61); the CTM tile 51 replacing the
        // up face has none, so the up face must not glow with the base's sheet.
        stub.ctm = new TerrainCtm(rules, i -> null, i -> "minecraft:stone", i -> 0, i -> null,
                java.util.Map.of(TileRef.sprite(root + "0.png"), new TerrainCtm.Tile(51, 4)),
                java.util.Map.of(), java.util.Map.of(), ref -> null,
                TerrainCtm.ModSettings.DEFAULT, TerrainCtm.StateProperties.NONE,
                java.util.Map.of(10, new TerrainCtm.Tile(61, 4)));
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        var emissive = quadsWithTexture(out, TerrainLayer.CUTOUT.ordinal(), 61);
        assertEquals(5, emissive.size(), "only the five unreplaced faces glow");
        assertTrue(emissive.stream().noneMatch(q -> q.axis() == 1 && !q.negativeFacing()),
                "the CTM-replaced up face carries no emissive quad");
    }

    @Test
    void emissiveSheetOffTheCellGridDrawsNothingOnTheAxisPath() {
        Stub stub = new Stub();
        stub.ctm = emissiveCtm(java.util.Map.of(10, new TerrainCtm.Tile(61, -1)));
        WorldSectionSnapshot snap = snapshot();
        set(snap, 6, 6, 6, STONE);
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        assertEquals(6, quadsWithTexture(out, TerrainLayer.SOLID.ordinal(), 10).size());
        assertEquals(0, quadsWithTexture(out, TerrainLayer.CUTOUT.ordinal(), 61).size());
    }

    @Test
    void emissiveSheetIsNotEmittedUnderAShaderPack() {
        Stub stub = new Stub();
        stub.ctm = emissiveCtm(java.util.Map.of(10, new TerrainCtm.Tile(61, 4)));
        WorldSectionSnapshot snap = snapshot();
        set(snap, 6, 6, 6, STONE);
        MeshBuffers out = mesh(snap, stub, new MesherOptions(
                NativeLeafCulling.Mode.DEFAULT, true,
                org.soutalab.facet.core.shader.TerrainVertexRequirements.NONE, true));
        assertEquals(0, quadsWithTexture(out, TerrainLayer.CUTOUT.ordinal(), 61).size());
    }

    @Test
    void emissiveSheetFollowsTranslucentBaseLayerAndAlphaOnTheAxisPath() {
        // #5133: the general path preserves the base face's layer and alpha
        // for the emissive sheet; the axis seat must do the same instead of
        // forcing CUTOUT with alpha 255.
        Stub stub = new Stub();
        stub.rows[STONE].layer = TerrainLayer.TRANSLUCENT.ordinal();
        stub.rows[STONE].alpha = 128;
        stub.ctm = emissiveCtm(java.util.Map.of(10, new TerrainCtm.Tile(61, 4)));
        WorldSectionSnapshot snap = snapshot();
        set(snap, 6, 6, 6, STONE);
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        int translucent = TerrainLayer.TRANSLUCENT.ordinal();
        assertEquals(6, quadsWithTexture(out, translucent, 10).size(),
                "the base faces stay in the translucent pass");
        var emissive = quadsWithTexture(out, translucent, 61);
        assertEquals(6, emissive.size(),
                "the emissive sheet follows the base into the translucent pass");
        assertEquals(0, quadsWithTexture(out, TerrainLayer.CUTOUT.ordinal(), 61).size(),
                "no emissive sheet is forced into the cutout pass");
        for (PackedAxisQuad quad : emissive) {
            assertEquals(128, quad.alpha(), "the sheet carries the face's alpha");
            assertEquals(15, quad.skyLight(), "the sheet stays fullbright (sky)");
            assertEquals(15, quad.blockLight(), "the sheet stays fullbright (block)");
        }
    }

    @Test
    void overlayRandomAddsGeneralQuadForNonAxisModelFace() throws java.io.IOException {
        // #2113 completion: a general-pool (non-axis) face with a defined
        // facing gets the overlay as a second general quad following its own
        // geometry, not an axis quad and not a replacement.
        Stub stub = new Stub();
        stub.rows[MODEL].quadCullFaces = new int[]{TerrainDirs.UP};
        WorldSectionSnapshot snap = snapshot();
        set(snap, 6, 6, 6, MODEL);
        String root = "assets/minecraft/optifine/ctm/";
        var rules = McPatcherPackScanner.scan(PackResourceSource.ofMap(java.util.Map.of(
                root + "overlay.properties", ("matchBlocks=stone\nfaces=up\nmethod=overlay_random\n"
                        + "tiles=0\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)))).index();
        stub.ctm = new TerrainCtm(rules, i -> null, i -> "minecraft:stone", i -> 0, i -> null,
                java.util.Map.of(TileRef.sprite(root + "0.png"), new TerrainCtm.Tile(51, 4)));
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        assertEquals(1, out.generalCount(TerrainLayer.SOLID.ordinal()));
        assertEquals(60, out.generalQuad(TerrainLayer.SOLID.ordinal(), 0).textureIndex());
        assertEquals(1, out.generalCount(TerrainLayer.CUTOUT.ordinal()));
        GeneralQuad overlay = out.generalQuad(TerrainLayer.CUTOUT.ordinal(), 0);
        assertEquals(51, overlay.textureIndex());
        // Same geometry as the base quad (the MODEL quad at cell 6,6,6).
        GeneralQuad base = out.generalQuad(TerrainLayer.SOLID.ordinal(), 0);
        for (int c = 0; c < 4; c++) {
            assertEquals(base.cornerX(c), overlay.cornerX(c));
            assertEquals(base.cornerY(c), overlay.cornerY(c));
            assertEquals(base.cornerZ(c), overlay.cornerZ(c));
        }
        assertEquals(0, out.axisCount(TerrainLayer.CUTOUT.ordinal()));
    }

    @Test
    void overlayRandomSkipsGeneralQuadWithNoFacing() throws java.io.IOException {
        // An internal quad (cullFace -1, e.g. a cross plant) has no face for a
        // rule to resolve against: refused, no second quad.
        Stub stub = new Stub();
        WorldSectionSnapshot snap = snapshot();
        set(snap, 6, 6, 6, MODEL);
        String root = "assets/minecraft/optifine/ctm/";
        var rules = McPatcherPackScanner.scan(PackResourceSource.ofMap(java.util.Map.of(
                root + "overlay.properties", ("matchBlocks=stone\nfaces=up\nmethod=overlay_random\n"
                        + "tiles=0\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)))).index();
        stub.ctm = new TerrainCtm(rules, i -> null, i -> "minecraft:stone", i -> 0, i -> null,
                java.util.Map.of(TileRef.sprite(root + "0.png"), new TerrainCtm.Tile(51, 4)));
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        assertEquals(1, out.generalTotal());
        assertEquals(0, out.generalCount(TerrainLayer.CUTOUT.ordinal()));
    }

    @Test
    void overlayRandomDrawsOnCutoutBlockWithOpaqueSpriteLikeGrass() throws java.io.IOException {
        // Grass declares CUTOUT but its opaque top sprite is promoted to SOLID
        // at emit time, so the CUTOUT overlay quad still lands after the base.
        Stub stub = new Stub();
        stub.rows[STONE].layer = TerrainLayer.CUTOUT.ordinal();
        stub.opaqueTextures.add(10);
        WorldSectionSnapshot snap = snapshot();
        set(snap, 6, 6, 6, STONE);
        String root = "assets/minecraft/optifine/ctm/";
        var rules = McPatcherPackScanner.scan(PackResourceSource.ofMap(java.util.Map.of(
                root + "overlay.properties", ("matchBlocks=stone\nfaces=up\nmethod=overlay_random\n"
                        + "tiles=0\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)))).index();
        stub.ctm = new TerrainCtm(rules, i -> null, i -> "minecraft:stone", i -> 0, i -> null,
                java.util.Map.of(TileRef.sprite(root + "0.png"), new TerrainCtm.Tile(51, 4)));
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        assertEquals(1, quadsWithTexture(out, TerrainLayer.CUTOUT.ordinal(), 51).size());
    }

    @Test
    void overlayRandomSkipsCutoutBlockWithNonOpaqueSpriteLikeLeaves() throws java.io.IOException {
        Stub stub = new Stub();
        stub.rows[STONE].layer = TerrainLayer.CUTOUT.ordinal();
        WorldSectionSnapshot snap = snapshot();
        set(snap, 6, 6, 6, STONE);
        String root = "assets/minecraft/optifine/ctm/";
        var rules = McPatcherPackScanner.scan(PackResourceSource.ofMap(java.util.Map.of(
                root + "overlay.properties", ("matchBlocks=stone\nfaces=up\nmethod=overlay_random\n"
                        + "tiles=0\n").getBytes(java.nio.charset.StandardCharsets.UTF_8)))).index();
        stub.ctm = new TerrainCtm(rules, i -> null, i -> "minecraft:stone", i -> 0, i -> null,
                java.util.Map.of(TileRef.sprite(root + "0.png"), new TerrainCtm.Tile(51, 4)));
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        assertEquals(0, quadsWithTexture(out, TerrainLayer.CUTOUT.ordinal(), 51).size());
    }

    @Test
    void emptySectionEmitsNothing() {
        MeshBuffers out = mesh(snapshot(), new Stub(), MesherOptions.PACK_OFF);
        assertEquals(0, out.axisTotal());
        assertEquals(0, out.generalTotal());
    }

    @Test
    void singleCubeEmitsSixFaces() {
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, STONE);
        MeshBuffers out = mesh(snap, new Stub(), MesherOptions.PACK_OFF);
        assertEquals(6, out.axisCount(TerrainLayer.SOLID.ordinal()));
        List<PackedAxisQuad> up = new ArrayList<>();
        for (int i = 0; i < out.axisCount(0); i++) {
            PackedAxisQuad q = out.axisQuad(0, i);
            if (q.axis() == 1 && !q.negativeFacing()) {
                up.add(q);
            }
        }
        assertEquals(1, up.size());
        PackedAxisQuad quad = up.get(0);
        assertEquals(8, quad.minX());
        assertEquals(9, quad.minY());
        assertEquals(8, quad.minZ());
        assertEquals(1, quad.extentU());
        assertEquals(1, quad.extentV());
        assertEquals(10, quad.textureIndex());
        assertEquals(255, quad.shade());
        assertEquals(15, quad.skyLight());
    }

    @Test
    void adjacentCubesCullSharedFaces() {
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, STONE);
        set(snap, 9, 8, 8, STONE);
        MeshBuffers out = mesh(snap, new Stub(), MesherOptions.PACK_OFF);
        // Two cubes: 12 faces - 2 shared. Greedy merges the coplanar pairs (top, bottom,
        // north, south) into single quads: top 1 + bottom 1 + north 1 + south 1 + 2 ends = 6.
        assertEquals(6, out.axisCount(TerrainLayer.SOLID.ordinal()));
        List<PackedAxisQuad> top = quadsWithTexture(out, 0, 10);
        boolean mergedTop = top.stream().anyMatch(q -> q.axis() == 1 && !q.negativeFacing()
                && q.extentU() == 2 && q.extentV() == 1);
        assertTrue(mergedTop, "the two top faces must greedy-merge into one 2x1 quad");
    }

    @Test
    void emptyExposureMaskCanSkipGreedyMeshing() {
        long[] mask = new long[92];
        assertFalse(SectionMesher.hasExposedFaces(mask));
        mask[mask.length - 1] = Long.MIN_VALUE;
        assertTrue(SectionMesher.hasExposedFaces(mask));
    }

    @Test
    void greedyMergesFullFloor() {
        WorldSectionSnapshot snap = snapshot();
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                set(snap, x, 0, z, STONE);
            }
        }
        MeshBuffers out = mesh(snap, new Stub(), MesherOptions.PACK_OFF);
        // top 1 + bottom 1 + 4 sides = 6 quads for the whole 16x16 slab.
        assertEquals(6, out.axisCount(TerrainLayer.SOLID.ordinal()));
        List<PackedAxisQuad> tops = new ArrayList<>();
        for (int i = 0; i < out.axisCount(0); i++) {
            PackedAxisQuad q = out.axisQuad(0, i);
            if (q.axis() == 1 && !q.negativeFacing()) {
                tops.add(q);
            }
        }
        assertEquals(1, tops.size());
        assertEquals(16, tops.get(0).extentU());
        assertEquals(16, tops.get(0).extentV());
    }

    @Test
    void facesWithRandomVariantsStillMergeAndCarryTheirClass() {
        Stub stub = new Stub();
        stub.rows[STONE].variantClass = 1;
        // Same sprite and light, but a block that always looks the same.
        stub.rows[STONE2].texture = stub.rows[STONE].texture;
        stub.rows[STONE2].ao = stub.rows[STONE].ao;
        WorldSectionSnapshot snap = snapshot();
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                set(snap, x, 0, z, x < 8 ? STONE : STONE2);
            }
        }
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        int[] areaOfClass = new int[4];
        int tops = 0;
        for (int i = 0; i < out.axisCount(0); i++) {
            PackedAxisQuad q = out.axisQuad(0, i);
            if (q.axis() == 1 && !q.negativeFacing()) {
                tops++;
                areaOfClass[q.variantClass()] += q.extentU() * q.extentV();
            }
        }
        assertEquals(2, tops, "each block's 8x16 top is one quad; the two classes do not merge");
        assertEquals(128, areaOfClass[1]);
        assertEquals(128, areaOfClass[0]);
    }

    @Test
    void netherrackMergesLikeAPlainBlock() {
        Stub stub = new Stub();
        stub.rows[STONE].variantClass = FaceVariants.TUMBLED;
        WorldSectionSnapshot snap = snapshot();
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                set(snap, x, 0, z, STONE);
            }
        }
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        assertEquals(6, out.axisCount(0));
        for (int i = 0; i < 6; i++) {
            PackedAxisQuad q = out.axisQuad(0, i);
            assertEquals(FaceVariants.TUMBLED, q.variantClass());
            assertEquals(0, q.orientation());
            assertEquals(16, q.extentU());
            assertEquals(q.axis() == 1 ? 16 : 1, q.extentV());
        }
    }

    private static int pickAt(int x, int y, int z) {
        return FaceVariants.positionPick(x, y, z);
    }

    @Test
    void facesWithOtherSpritesShowVanillasPickAndMergeOnlyWithTheirOwnLook() {
        Stub stub = new Stub();
        // Uneven weights (2, 1, 1); the last look is turned.
        BlockFaceData.FaceLook plain = new BlockFaceData.FaceLook(21, PackedAxisQuad.packCell(1, 0), 0);
        BlockFaceData.FaceLook other = new BlockFaceData.FaceLook(22, PackedAxisQuad.packCell(2, 0), 0);
        BlockFaceData.FaceLook turned = new BlockFaceData.FaceLook(22, PackedAxisQuad.packCell(2, 0), 5);
        BlockFaceData.FaceLook[] looks = {plain, plain, other, turned};
        stub.rows[STONE].looks = looks;
        WorldSectionSnapshot snap = snapshot();
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                set(snap, x, 0, z, STONE);
            }
        }
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        int area = 0;
        int quads = 0;
        for (int i = 0; i < out.axisCount(0); i++) {
            PackedAxisQuad q = out.axisQuad(0, i);
            if (q.axis() != 1 || q.negativeFacing()) {
                continue;
            }
            quads++;
            assertEquals(0, q.variantClass());
            for (int u = 0; u < q.extentU(); u++) {
                for (int v = 0; v < q.extentV(); v++) {
                    BlockFaceData.FaceLook look = looks[pickAt(q.minX() + u, 0, q.minZ() + v) % 4];
                    assertEquals(look.texture(), q.textureIndex());
                    assertEquals(look.cell(), PackedAxisQuad.packCell(q.cellU(), q.cellV()));
                    assertEquals(look.orientation(), q.orientation());
                    area++;
                }
            }
        }
        assertEquals(256, area, "every top is drawn once");
        assertTrue(quads < 256, "equal looks still merge");
    }

    @Test
    void generalModelsEmitOnlyTheVariantOfTheirPosition() {
        Stub stub = new Stub();
        float[][] quads = new float[3][];
        for (int q = 0; q < 3; q++) {
            float h = 0.25f * (q + 1);
            quads[q] = new float[]{0, h, 0, 0, h, 1, 1, h, 1, 1, h, 0};
        }
        stub.rows[MODEL].quads = quads;
        // Pick 0 is the first quad, pick 1 the other two, pick 2 repeats pick 0.
        stub.rows[MODEL].generalVariants = new int[]{0, 1, 1, 2, 0, 1};
        int seen = 0;
        for (int x = 0; x < 16; x++) {
            WorldSectionSnapshot snap = snapshot();
            set(snap, x, 3, 5, MODEL);
            MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
            int pick = pickAt(x, 3, 5) % 3;
            assertEquals(pick == 1 ? 2 : 1, out.generalCount(0), "x " + x);
            seen |= 1 << pick;
        }
        assertEquals(7, seen, "the positions cover every pick");
    }

    @Test
    void singleBlockFacesCarryVanillasPickForTheirPosition() {
        for (int variantClass = 1; variantClass <= 4; variantClass++) {
            Stub stub = new Stub();
            stub.rows[STONE].variantClass = variantClass;
            WorldSectionSnapshot snap = snapshot();
            // No two of these touch, so nothing merges.
            for (int n = 0; n < 8; n++) {
                set(snap, n * 2, n, (n * 5) % 16, STONE);
            }
            MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
            int seen = 0;
            int horizontals = 0;
            for (int i = 0; i < out.axisCount(0); i++) {
                PackedAxisQuad q = out.axisQuad(0, i);
                if (q.axis() != 1) {
                    continue;
                }
                horizontals++;
                int blockY = q.negativeFacing() ? q.minY() : q.minY() - 1;
                int pick = FaceVariants.positionPick(snap.sectionX() * 16 + q.minX(),
                        snap.sectionY() * 16 + blockY, snap.sectionZ() * 16 + q.minZ()) % FaceVariants.variants(variantClass);
                assertEquals(FaceVariants.orientation(variantClass, q.negativeFacing() ? 0 : 1, pick),
                        q.orientation());
                assertEquals(1, q.extentV(), "the swap bit stays out of the extent");
                assertEquals(stub.rows[STONE].texture, q.textureIndex());
                seen |= 1 << pick;
            }
            assertEquals(16, horizontals);
            assertTrue(Integer.bitCount(seen) > 1, "the positions cover more than one variant");
        }
    }

    @Test
    void axisQuadsCarryTheFaceAlpha() {
        // WATER-02: the baked alpha of the face's representative quad reaches the
        // axis record instead of the vertex colour's alpha being fixed downstream.
        Stub stub = new Stub();
        stub.rows[STONE].alpha = 128;
        WorldSectionSnapshot snap = snapshot();
        set(snap, 4, 4, 4, STONE);
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        assertEquals(6, out.axisCount(TerrainLayer.SOLID.ordinal()));
        for (int i = 0; i < out.axisCount(0); i++) {
            assertEquals(128, out.axisQuad(0, i).alpha());
        }
    }

    @Test
    void greedyMergeStopsAtAnAlphaBoundary() {
        // Two coplanar top faces with the same texture, light and tint but different
        // baked alphas must not merge: the merged quad could only carry one alpha.
        Stub stub = new Stub();
        stub.rows[STONE2].texture = stub.rows[STONE].texture;
        stub.rows[STONE2].ao = stub.rows[STONE].ao;
        stub.rows[STONE2].alpha = 128;
        WorldSectionSnapshot snap = snapshot();
        set(snap, 4, 0, 4, STONE);
        set(snap, 5, 0, 4, STONE2);
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        List<PackedAxisQuad> tops = new ArrayList<>();
        for (int i = 0; i < out.axisCount(0); i++) {
            PackedAxisQuad q = out.axisQuad(0, i);
            if (q.axis() == 1 && !q.negativeFacing()) {
                tops.add(q);
            }
        }
        assertEquals(2, tops.size());
        assertTrue(tops.stream().anyMatch(q -> q.alpha() == 255 && q.extentU() == 1));
        assertTrue(tops.stream().anyMatch(q -> q.alpha() == 128 && q.extentU() == 1));
    }

    /** The UP quads of the y=0 stone row built by the corner-key tests (corner plane y=1). */
    private static List<PackedAxisQuad> rowTops(MeshBuffers out) {
        List<PackedAxisQuad> tops = new ArrayList<>();
        for (int i = 0; i < out.axisCount(0); i++) {
            PackedAxisQuad q = out.axisQuad(0, i);
            if (q.axis() == 1 && !q.negativeFacing() && q.minY() == 1) {
                tops.add(q);
            }
        }
        return tops;
    }

    @Test
    void greedyMergeStopsAtCornerAoBoundary() {
        // A row of four stone tops under uniform flat light and texture. A stone in
        // the air layer east of the row lowers only the easternmost top face's corner
        // AO (its east corners average the occluder's 0.2 in place of air's 1.0). The
        // flat merge keys agree across the whole row, so without the corner key all
        // four tops would merge and the GPU would stretch that one face's darkening
        // across the merged rectangle - the terrace banding seat
        // (DIAG-BANDING-SEAT-2026-12-03).
        WorldSectionSnapshot snap = snapshot();
        for (int x = 4; x < 8; x++) {
            set(snap, x, 0, 4, STONE);
        }
        set(snap, 8, 1, 4, STONE);
        MeshBuffers out = mesh(snap, new Stub(), MesherOptions.PACK_OFF);
        List<PackedAxisQuad> tops = rowTops(out);
        assertEquals(2, tops.size(),
                "the corner-AO-different end face must not merge with the uniform row");
        assertTrue(tops.stream().anyMatch(q -> q.extentU() == 3),
                "the three uniform faces still merge together");
        assertTrue(tops.stream().anyMatch(q -> q.extentU() == 1),
                "the AO-different face stays a unit quad");

        // Control: the same row with no occluder has uniform corner fields on every
        // face and merges into a single quad, exactly as before the corner key.
        WorldSectionSnapshot flat = snapshot();
        for (int x = 4; x < 8; x++) {
            set(flat, x, 0, 4, STONE);
        }
        List<PackedAxisQuad> flatTops = rowTops(mesh(flat, new Stub(), MesherOptions.PACK_OFF));
        assertEquals(1, flatTops.size(), "uniform corner fields must still merge");
        assertEquals(4, flatTops.get(0).extentU());
    }

    @Test
    void greedyMergeStopsAtCornerLightBoundary() {
        // Darken only the east edge cell of the easternmost top face (the snapshot
        // cell above the empty cell east of the row): no face's flat light, texture
        // or tint changes, but that face's east corner sky sums drop from 60 to 52,
        // so the corner key must split it off the merge.
        WorldSectionSnapshot snap = snapshot();
        for (int x = 4; x < 8; x++) {
            set(snap, x, 0, 4, STONE);
        }
        snap.skyLight()[WorldSectionSnapshot.index(9, 2, 5)] = 7;
        MeshBuffers out = mesh(snap, new Stub(), MesherOptions.PACK_OFF);
        List<PackedAxisQuad> tops = rowTops(out);
        assertEquals(2, tops.size(),
                "the corner-light-different end face must not merge with the uniform row");
        assertTrue(tops.stream().anyMatch(q -> q.extentU() == 3));
        assertTrue(tops.stream().anyMatch(q -> q.extentU() == 1));
    }

    @Test
    void greedyCornerFieldsMatchUnitFacesAtRectangleCorners() {
        WorldSectionSnapshot snap = snapshot();
        for (int x = 4; x < 8; x++) {
            set(snap, x, 0, 4, STONE);
        }
        snap.skyLight()[WorldSectionSnapshot.index(9, 2, 5)] = 7;
        MeshBuffers greedy = mesh(snap, new Stub(), MesherOptions.PACK_OFF);
        MeshBuffers singles = mesh(snap, new Stub(), MesherOptions.PACK_OFF.withGreedyEnabled(false));
        assertEquals(3, greedy.axisQuad(0, upFaceIndex(greedy, 4, 4)).extentU());
        assertEquals(1, greedy.axisQuad(0, upFaceIndex(greedy, 7, 4)).extentU());
        for (int start : new int[]{4, 7}) {
            int mergedIndex = upFaceIndex(greedy, start, 4);
            int width = greedy.axisQuad(0, mergedIndex).extentU();
            for (int corner = 0; corner < 4; corner++) {
                int x = start + (corner & 1) * (width - 1);
                int singleIndex = upFaceIndex(singles, x, 4);
                assertEquals(cornerField(singles, 0, singleIndex, false, corner),
                        cornerField(greedy, 0, mergedIndex, false, corner));
            }
        }
    }

    @Test
    void greedyStopsAtTextureAndLightBoundaries() {
        WorldSectionSnapshot snap = snapshot();
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                set(snap, x, 0, z, x < 8 ? STONE : STONE2);
            }
        }
        MeshBuffers byTexture = mesh(snap, new Stub(), MesherOptions.PACK_OFF);
        long tops = 0;
        for (int i = 0; i < byTexture.axisCount(0); i++) {
            PackedAxisQuad q = byTexture.axisQuad(0, i);
            if (q.axis() == 1 && !q.negativeFacing()) {
                tops++;
            }
        }
        assertEquals(2, tops, "different textures must not merge");

        WorldSectionSnapshot dark = snapshot();
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                set(dark, x, 0, z, STONE);
            }
        }
        // Darken the sky light of the cells above the eastern half's top faces.
        // The darkened slab spans the full snapshot width in z and the east apron
        // column, so every corner sample a dark-half face takes is dark too: each
        // half is corner-uniform in its interior, and only the two columns beside
        // the light boundary carry mixed corner fields.
        for (int x = 8; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                dark.skyLight()[WorldSectionSnapshot.index(x + 1, 2, z + 1)] = 7;
            }
        }
        for (int sx = 9; sx < WorldSectionSnapshot.SIZE; sx++) {
            for (int sz = 0; sz < WorldSectionSnapshot.SIZE; sz++) {
                dark.skyLight()[WorldSectionSnapshot.index(sx, 2, sz)] = 7;
            }
        }
        MeshBuffers byLight = mesh(dark, new Stub(), MesherOptions.PACK_OFF);
        long darkTops = 0;
        for (int i = 0; i < byLight.axisCount(0); i++) {
            PackedAxisQuad q = byLight.axisQuad(0, i);
            if (q.axis() == 1 && !q.negativeFacing()) {
                darkTops++;
            }
        }
        // Under exact integer affine greedy merging, the two boundary columns (x=7 with
        // west=60/east=44 and x=8 with west=44/east=28) form an exact linear ramp 60 -> 44 -> 28
        // and merge bit-identically into a single 2x16 ramp quad while staying strictly separate
        // from the flat lit (0..6) and flat dark (9..15) interiors, yielding 3 tops total.
        assertEquals(3, darkTops, "lit interior + exact affine boundary ramp + dark interior");
    }

    /** Total face area (in unit faces) of one texture's quads in a layer - greedy-proof counting. */
    private static int faceArea(MeshBuffers out, int layer, int texture) {
        int area = 0;
        for (PackedAxisQuad quad : quadsWithTexture(out, layer, texture)) {
            area += quad.extentU() * quad.extentV();
        }
        return area;
    }

    @Test
    void glassMergesWithItselfButDoesNotOcclude() {
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, GLASS);
        set(snap, 9, 8, 8, GLASS);
        set(snap, 10, 8, 8, STONE);
        MeshBuffers out = mesh(snap, new Stub(), MesherOptions.PACK_OFF);
        // Glass pair: the shared faces are culled by the same-state rule and the face against
        // the stone is culled by the stone's occlusion, leaving 9 unit faces of glass; the
        // stone keeps all 6 faces because glass occludes nothing.
        assertEquals(9, faceArea(out, TerrainLayer.CUTOUT.ordinal(), 20));
        assertEquals(6, faceArea(out, TerrainLayer.SOLID.ordinal(), 10));
    }

    @Test
    void leafSolidifyMovesSurroundedLeavesToSolid() {
        WorldSectionSnapshot snap = snapshot();
        // A solid 3x3x3 of leaves: the centre leaf is surrounded (predicate A via leaves).
        for (int x = 7; x <= 9; x++) {
            for (int y = 7; y <= 9; y++) {
                for (int z = 7; z <= 9; z++) {
                    set(snap, x, y, z, LEAVES);
                }
            }
        }
        Stub stub = new Stub();
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        // Only the centre leaf solidifies: its 6 faces land in SOLID with the leaf texture.
        assertEquals(6, faceArea(out, TerrainLayer.SOLID.ordinal(), 30),
                "the surrounded centre leaf emits its faces as SOLID");
        assertEquals(6, quadsWithTexture(out, TerrainLayer.SOLID.ordinal(), 30).size());

        // Under a pack the swap is suppressed: no leaf face lands in SOLID at all.
        MeshBuffers packed = mesh(snap, stub, new MesherOptions(
                NativeLeafCulling.Mode.SOLID, true, TerrainVertexRequirements.NONE));
        assertEquals(0, faceArea(packed, TerrainLayer.SOLID.ordinal(), 30));
    }

    @Test
    void leafHollowSuppressesDepthTwoRuns() {
        WorldSectionSnapshot snap = snapshot();
        set(snap, 7, 8, 8, LEAVES);
        set(snap, 8, 8, 8, LEAVES);
        set(snap, 9, 8, 8, LEAVES);
        Stub stub = new Stub();
        MeshBuffers hollow = mesh(snap, stub, new MesherOptions(
                NativeLeafCulling.Mode.HOLLOW, false, TerrainVertexRequirements.NONE));
        // Depth-2 runs exist only inward from the two end leaves: each end leaf loses its
        // inward X face, the middle leaf keeps everything: 18 - 2 = 16 unit faces.
        assertEquals(16, faceArea(hollow, TerrainLayer.CUTOUT.ordinal(), 30));

        MeshBuffers none = mesh(snap, stub, new MesherOptions(
                NativeLeafCulling.Mode.NONE, false, TerrainVertexRequirements.NONE));
        assertEquals(18, faceArea(none, TerrainLayer.CUTOUT.ordinal(), 30));
    }

    @Test
    void generalQuadIsTranslatedAndLit() {
        WorldSectionSnapshot snap = snapshot();
        set(snap, 3, 4, 5, MODEL);
        MeshBuffers out = mesh(snap, new Stub(), MesherOptions.PACK_OFF);
        assertEquals(1, out.generalTotal());
        GeneralQuad quad = out.generalQuad(TerrainLayer.SOLID.ordinal(), 0);
        assertEquals(60, quad.textureIndex());
        assertEquals(3.0f, quad.cornerX(0));
        assertEquals(5.0f, quad.cornerY(0));
        assertEquals(5.0f, quad.cornerZ(0));
        assertEquals(15 * 17, quad.lightWord() & 0xFF, "sky light 15 scaled by 17");
    }

    @Test
    void generalQuadCarriesUvPacked() {
        Stub stub = new Stub();
        int[] uvs = {GeneralQuad.packUv(0.25f, 0.25f), GeneralQuad.packUv(0.25f, 0.5f),
                GeneralQuad.packUv(0.5f, 0.5f), GeneralQuad.packUv(0.5f, 0.25f)};
        stub.rows[MODEL].quadUvs = uvs;
        WorldSectionSnapshot snap = snapshot();
        set(snap, 3, 4, 5, MODEL);
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        assertEquals(1, out.generalTotal());
        GeneralQuad quad = out.generalQuad(TerrainLayer.SOLID.ordinal(), 0);
        for (int c = 0; c < 4; c++) {
            assertEquals(uvs[c], quad.uvPacked(c));
        }
    }

    @Test
    void escapedFaceLeavesAxisPathAndEmitsGeneral() {
        Stub stub = new Stub();
        // A full cube whose UP face escaped into the general pool (partial-rectangle UVs):
        // the axis UP face must vanish and the pooled quad must be emitted instead.
        stub.rows[STONE].generalFaces[TerrainDirs.UP] = true;
        stub.rows[STONE].quads = new float[][]{{
                0, 1, 0, 0, 1, 1, 1, 1, 1, 1, 1, 0}};
        stub.rows[STONE].quadTexture = 10;
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, STONE);
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        assertEquals(5, out.axisCount(TerrainLayer.SOLID.ordinal()));
        assertEquals(1, out.generalTotal());
    }

    @Test
    void auxColumnFollowsRequirements() {
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, STONE);
        Stub stub = new Stub();
        stub.rows[STONE].mcEntity = 42;
        MeshBuffers withAux = mesh(snap, stub, new MesherOptions(
                NativeLeafCulling.Mode.SOLID, true,
                new TerrainVertexRequirements(true, false, false, false)));
        assertTrue(withAux.auxEnabled());
        assertEquals(6, withAux.axisCount(0));
        for (int i = 0; i < 6; i++) {
            assertEquals(42, withAux.axisAux(0, i));
        }
        MeshBuffers without = mesh(snap, stub, MesherOptions.PACK_OFF);
        assertFalse(without.auxEnabled());
    }

    @Test
    void generalAuxCarriesTheBlocksOwnEntityId() {
        // D-3 (hunt bundle L-I): general-path quads carry their own block's mc_Entity
        // id in the shared column, after every axis quad - the value the general
        // fetch reads back at the axis-then-general index.
        Stub stub = new Stub();
        stub.rows[STONE].mcEntity = 42;
        stub.rows[MODEL].mcEntity = 99;
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, STONE);
        set(snap, 3, 4, 5, MODEL);
        MeshBuffers out = mesh(snap, stub, new MesherOptions(
                NativeLeafCulling.Mode.SOLID, true,
                new TerrainVertexRequirements(true, false, false, false)));
        assertEquals(6, out.axisTotal());
        assertEquals(1, out.generalTotal());
        assertEquals(99, out.generalAux(0, 0), "the model quad's own block id");
        short[] column = out.auxColumn();
        assertEquals(7, column.length, "axis quads first, then general quads");
        for (int i = 0; i < 6; i++) {
            assertEquals(42, column[i]);
        }
        assertEquals(99, column[6], "the general part starts after the axis part");
    }

    private static int midBlockComponent(int packed, int shift) {
        return (byte) ((packed >> shift) & 0xFF);
    }

    @Test
    void midBlockColumnFollowsRequirements() {
        // C4-04 (hunt bundle L-I): at_midBlock is baked per corner - axis corners sit
        // exactly on block corners (offsets ±32 in 1/64 units), general corners take
        // (0.5 - local) * 64 of their own block-local position, and w is the block's
        // light emission.
        Stub stub = new Stub();
        stub.rows[STONE].emission = 15;
        stub.rows[MODEL].emission = 7;
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, STONE);
        set(snap, 3, 4, 5, MODEL);
        MeshBuffers out = mesh(snap, stub, new MesherOptions(
                NativeLeafCulling.Mode.SOLID, true,
                new TerrainVertexRequirements(false, false, false, false, true)));
        assertTrue(out.midBlockEnabled());
        assertEquals(6, out.axisTotal());
        assertEquals(1, out.generalTotal());
        assertEquals((6 + 1) * 4, out.midBlockColumn().length,
                "four packed ints per quad, axis quads first");
        for (int q = 0; q < 6; q++) {
            for (int c = 0; c < 4; c++) {
                int packed = out.axisMidBlock(0, q, c);
                assertEquals(15, (packed >> 24) & 0xFF, "axis w = the block's emission");
                for (int shift = 0; shift <= 16; shift += 8) {
                    int component = midBlockComponent(packed, shift);
                    assertTrue(component == 32 || component == -32,
                            "axis corners sit on block corners: " + component);
                }
            }
        }
        // The model quad's corners are (0,1,0), (0,1,1), (1,1,1), (1,1,0) block-local.
        int corner0 = out.generalMidBlock(0, 0, 0);
        assertEquals(32, midBlockComponent(corner0, 0));
        assertEquals(-32, midBlockComponent(corner0, 8));
        assertEquals(32, midBlockComponent(corner0, 16));
        assertEquals(7, (corner0 >> 24) & 0xFF, "general w = the block's emission");
        int corner2 = out.generalMidBlock(0, 0, 2);
        assertEquals(-32, midBlockComponent(corner2, 0));
        assertEquals(-32, midBlockComponent(corner2, 8));
        assertEquals(-32, midBlockComponent(corner2, 16));

        MeshBuffers without = mesh(snap, stub, MesherOptions.PACK_OFF);
        assertFalse(without.midBlockEnabled());
        assertEquals(0, without.midBlockColumn().length);
    }

    @Test
    void midBlockRequirementKeepsMergedRectanglesEmissionHomogeneous() {
        // The axis path emits one at_midBlock.w per logical quad: while the column is
        // built, the greedy merge key folds the emission in, so two same-texture
        // neighbours with different emissions stay separate quads (each with its own
        // exact w) instead of merging into one quad with a wrong w for half of it.
        Stub stub = new Stub();
        stub.rows[STONE].emission = 15;
        stub.rows[STONE2].texture = 10;
        stub.rows[STONE2].emission = 3;
        WorldSectionSnapshot snap = snapshot();
        // Saturate the block light so the corner fields of both cubes agree (the
        // corner sampler floors the block channel at the face block's own
        // emission, which would otherwise split the pair on the corner merge key
        // and hide the emission key's own effect, which is what this test is for).
        java.util.Arrays.fill(snap.blockLight(), (byte) 15);
        set(snap, 8, 8, 8, STONE);
        set(snap, 9, 8, 8, STONE2);
        MeshBuffers merged = mesh(snap, stub, MesherOptions.PACK_OFF);
        MeshBuffers split = mesh(snap, stub, new MesherOptions(
                NativeLeafCulling.Mode.SOLID, true,
                new TerrainVertexRequirements(false, false, false, false, true)));
        assertTrue(split.axisTotal() > merged.axisTotal(),
                "emission-homogeneous merging: " + merged.axisTotal()
                        + " merged vs " + split.axisTotal() + " split");
    }

    @Test
    void midColumnFollowsRequirementsAndCarriesOriginalCentres() {
        // Q8 (ledger D-137): the mesher computes each logical quad's UV centre from the
        // original face data - for an axis face (a canonical full-sprite face) the centre
        // of its sprite's atlas rectangle; for a general quad the average of its four
        // corners' atlas UVs.
        Stub stub = new Stub();
        stub.withSpriteRect(10, 0.25f, 0.5f, 0.125f, 0.25f);
        stub.withSpriteRect(60, 0.5f, 0.25f, 0.25f, 0.5f);
        int[] uvs = {GeneralQuad.packUv(0.25f, 0.25f), GeneralQuad.packUv(0.25f, 0.5f),
                GeneralQuad.packUv(0.5f, 0.5f), GeneralQuad.packUv(0.5f, 0.25f)};
        stub.rows[MODEL].quadUvs = uvs;
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, STONE);
        set(snap, 3, 4, 5, MODEL);
        MesherOptions midOptions = new MesherOptions(
                NativeLeafCulling.Mode.SOLID, true,
                new TerrainVertexRequirements(false, false, false, true));
        MeshBuffers out = mesh(snap, stub, midOptions);
        assertTrue(out.midEnabled());
        assertEquals(6, out.axisTotal());
        assertEquals(1, out.generalTotal());
        float[] column = out.midTexCoordColumn();
        assertEquals((6 + 1) * 2, column.length, "axis quads first, then general quads");
        for (int i = 0; i < 6; i++) {
            assertEquals(0.3125f, column[i * 2], 1e-6f, "axis mid U = sprite rect centre");
            assertEquals(0.625f, column[i * 2 + 1], 1e-6f, "axis mid V = sprite rect centre");
        }
        // Local corner average (0.375, 0.375) composed with the sprite rect.
        assertEquals(0.59375f, column[12], 1e-6f, "general mid U = corner atlas average");
        assertEquals(0.4375f, column[13], 1e-6f, "general mid V = corner atlas average");

        MeshBuffers without = mesh(snap, stub, MesherOptions.PACK_OFF);
        assertFalse(without.midEnabled());
        assertEquals(0, without.midTexCoordColumn().length,
                "requirement off: no column is produced");
    }

    @Test
    void packOnSplitsSwayFacesOutOfGreedy() {
        WorldSectionSnapshot snap = snapshot();
        for (int x = 4; x < 8; x++) {
            set(snap, x, 0, 8, SWAY);
        }
        Stub stub = new Stub();
        MeshBuffers off = mesh(snap, stub, MesherOptions.PACK_OFF);
        List<PackedAxisQuad> offTops = new ArrayList<>();
        for (int i = 0; i < off.axisCount(TerrainLayer.CUTOUT.ordinal()); i++) {
            PackedAxisQuad q = off.axisQuad(TerrainLayer.CUTOUT.ordinal(), i);
            if (q.axis() == 1 && !q.negativeFacing()) {
                offTops.add(q);
            }
        }
        assertEquals(1, offTops.size());
        assertEquals(4, offTops.get(0).extentU());

        MeshBuffers on = mesh(snap, stub, new MesherOptions(
                NativeLeafCulling.Mode.SOLID, true, TerrainVertexRequirements.NONE));
        int onTops = 0;
        for (int i = 0; i < on.axisCount(TerrainLayer.CUTOUT.ordinal()); i++) {
            PackedAxisQuad q = on.axisQuad(TerrainLayer.CUTOUT.ordinal(), i);
            if (q.axis() == 1 && !q.negativeFacing()) {
                onTops++;
                assertEquals(1, q.extentU(), "pack-ON sway faces stay single");
            }
        }
        assertEquals(4, onTops);
    }

    @Test
    void tintIsCarriedAndSeparatesMerging() {
        WorldSectionSnapshot snap = snapshot();
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                set(snap, x, 0, z, TINT);
                snap.tintRgb()[WorldSectionSnapshot.index(x + 1, 1, z + 1)] =
                        x < 8 ? 0x7CBD6B : 0xAA0000;
            }
        }
        MeshBuffers out = mesh(snap, new Stub(), MesherOptions.PACK_OFF);
        List<PackedAxisQuad> tops = new ArrayList<>();
        for (int i = 0; i < out.axisCount(0); i++) {
            PackedAxisQuad q = out.axisQuad(0, i);
            if (q.axis() == 1 && !q.negativeFacing()) {
                tops.add(q);
            }
        }
        assertEquals(2, tops.size(), "different tints must not merge");
        PackedAxisQuad west = tops.stream().filter(q -> q.minX() == 0).findFirst().orElseThrow();
        assertTrue(west.hasTint());
        assertEquals(0x7C, west.tintR());
        assertEquals(0xBD, west.tintG());
        assertEquals(0x6B, west.tintB());
    }

    @Test
    void bakedIndicesSelectColourInBothMeshStreams() {
        Stub data = new Stub();
        data.rows[TINT].topTintIndex = 3;
        data.rows[MODEL].quads = new float[][]{data.rows[MODEL].quads[0], data.rows[MODEL].quads[0]};
        data.rows[MODEL].quadTintIndices = new int[]{0, 3};
        WorldSectionSnapshot snap = snapshot();
        set(snap, 1, 1, 1, TINT);
        set(snap, 3, 1, 1, MODEL);
        int axisCell = WorldSectionSnapshot.index(2, 2, 2);
        int generalCell = WorldSectionSnapshot.index(4, 2, 2);
        snap.tintRgb()[axisCell] = 0x111111;
        snap.tintRgb()[generalCell] = 0x002244;
        snap.setExtraTint(axisCell, 3, 0xCC8844);
        snap.setExtraTint(generalCell, 3, 0xAA6644);

        MeshBuffers out = mesh(snap, data, MesherOptions.PACK_OFF);
        List<PackedAxisQuad> tinted = new ArrayList<>();
        for (int i = 0; i < out.axisCount(0); i++) {
            PackedAxisQuad q = out.axisQuad(0, i);
            if (q.hasTint()) {
                tinted.add(q);
            }
        }
        assertEquals(1, tinted.size());
        assertEquals(0xCC, tinted.get(0).tintR());
        assertEquals(2, out.generalCount(0));
        assertEquals(SectionMesher.tintFlags(0x002244), out.generalQuad(0, 0).flags());
        assertEquals(SectionMesher.tintFlags(0xAA6644), out.generalQuad(0, 1).flags());
    }

    @Test
    void bakedEntityTextureChoosesCutoutIndependentlyOfBlockLayer() {
        Stub data = new Stub();
        WorldSectionSnapshot snap = snapshot();
        int cutoutCell = WorldSectionSnapshot.index(2, 2, 2);
        int solidCell = WorldSectionSnapshot.index(4, 2, 2);
        FloatArrayList positions = new FloatArrayList(data.rows[MODEL].quads[0]);
        IntArrayList meta = new IntArrayList(new int[]{60, GeneralQuad.packNormal(0, 1, 0), -1, 0xFFFF});
        IntArrayList uvs = new IntArrayList(GeneralQuad.fullSpriteUvPackedCopy());
        ByteArrayList noFace = new ByteArrayList(new byte[]{-1});

        snap.setBeCellQuads(cutoutCell, positions, meta, uvs, noFace, noFace, true);
        snap.setBeCellQuads(solidCell, positions, meta, uvs, noFace, noFace, false);
        MeshBuffers out = mesh(snap, data, MesherOptions.PACK_OFF);
        assertEquals(1, out.generalCount(TerrainLayer.CUTOUT.ordinal()));
        assertEquals(1, out.generalCount(TerrainLayer.SOLID.ordinal()));

        snap.fill(0, 0, 0);
        snap.setBeCellQuads(cutoutCell, positions, meta, uvs, noFace, noFace, false);
        out = mesh(snap, data, MesherOptions.PACK_OFF);
        assertEquals(0, out.generalCount(TerrainLayer.CUTOUT.ordinal()));
        assertEquals(1, out.generalCount(TerrainLayer.SOLID.ordinal()));
    }

    @Test
    void loggedFluidUsesItsOwnTintInsteadOfItsHostColour() {
        WorldSectionSnapshot snap = snapshot();
        int cell = WorldSectionSnapshot.index(9, 9, 9);
        set(snap, 8, 8, 8, TINT);
        snap.tintRgb()[cell] = 0x338844;
        snap.setFluid(cell, FLUID, 0x2244AA);
        Stub data = new Stub();
        data.rows[TINT].occludes = false;
        MeshBuffers out = mesh(snap, data, MesherOptions.PACK_OFF);
        int translucent = TerrainLayer.TRANSLUCENT.ordinal();
        assertEquals(6, out.generalCount(translucent));
        for (int i = 0; i < out.generalCount(translucent); i++) {
            assertEquals(SectionMesher.tintFlags(0x2244AA), out.generalQuad(translucent, i).flags());
        }
    }

    @Test
    void liquidQuadCarriesResolvedTintWithoutTintIndex() {
        // Water's model quads carry no tint index (the stub's readGeneralQuad always
        // answers tintIndex = -1), yet the resolved biome water colour must reach
        // the quad: vanilla's fluid renderer applies the block colour handlers by
        // block, unconditionally. 0x617B64 is the swamp water colour.
        WorldSectionSnapshot snap = snapshot();
        set(snap, 3, 4, 5, WATER);
        snap.tintRgb()[WorldSectionSnapshot.index(4, 5, 6)] = 0x617B64;
        MeshBuffers out = mesh(snap, new Stub(), MesherOptions.PACK_OFF);
        assertEquals(1, out.generalCount(TerrainLayer.TRANSLUCENT.ordinal()));
        GeneralQuad quad = out.generalQuad(TerrainLayer.TRANSLUCENT.ordinal(), 0);
        // The flags layout the general vertex shader decodes: bit 0 present,
        // then R / G / B bytes ascending (0x61 / 0x7B / 0x64 for this tint) -
        // the whole-word shift the pre-fix form used put blue in red's byte.
        assertEquals(1 | (0x61 << 8) | (0x7B << 16) | (0x64 << 24), quad.flags());
    }

    @Test
    void liquidQuadWithNoTintStaysUntinted() {
        // NO_TINT is the plains outcome (the water colour is white there, and a
        // handler answering -1 lands on NO_TINT in the scanner): no tint is applied,
        // exactly as before this fix.
        WorldSectionSnapshot snap = snapshot();
        set(snap, 3, 4, 5, WATER);
        // The scanner writes NO_TINT into every cell it fills; the snapshot's fill no
        // longer resets the tint array, so the no-tint premise is stated explicitly.
        snap.tintRgb()[WorldSectionSnapshot.index(4, 5, 6)] = WorldSectionSnapshot.NO_TINT;
        MeshBuffers out = mesh(snap, new Stub(), MesherOptions.PACK_OFF);
        assertEquals(1, out.generalCount(TerrainLayer.TRANSLUCENT.ordinal()));
        assertEquals(0, out.generalQuad(TerrainLayer.TRANSLUCENT.ordinal(), 0).flags());
    }

    @Test
    void nonLiquidQuadWithoutTintIndexIgnoresResolvedTint() {
        // The liquid pass-through must not widen: a non-liquid general quad without a
        // tint index still ignores the cell's resolved tint.
        WorldSectionSnapshot snap = snapshot();
        set(snap, 3, 4, 5, MODEL);
        snap.tintRgb()[WorldSectionSnapshot.index(4, 5, 6)] = 0x617B64;
        MeshBuffers out = mesh(snap, new Stub(), MesherOptions.PACK_OFF);
        assertEquals(1, out.generalTotal());
        assertEquals(0, out.generalQuad(TerrainLayer.SOLID.ordinal(), 0).flags());
    }

    @Test
    void fluidloggedCellEmitsFluidFaces() {
        WorldSectionSnapshot snap = snapshot();
        snap.setFluid(WorldSectionSnapshot.index(9, 9, 9), FLUID, WorldSectionSnapshot.NO_TINT);
        MeshBuffers out = mesh(snap, new Stub(), MesherOptions.PACK_OFF);
        assertEquals(6, out.generalCount(TerrainLayer.TRANSLUCENT.ordinal()));

        // Two logged neighbours share (and drop) their common faces.
        WorldSectionSnapshot pair = snapshot();
        pair.setFluid(WorldSectionSnapshot.index(9, 9, 9), FLUID, WorldSectionSnapshot.NO_TINT);
        pair.setFluid(WorldSectionSnapshot.index(10, 9, 9), FLUID, WorldSectionSnapshot.NO_TINT);
        MeshBuffers pairOut = mesh(pair, new Stub(), MesherOptions.PACK_OFF);
        assertEquals(10, pairOut.generalCount(TerrainLayer.TRANSLUCENT.ordinal()));
    }

    // ---------------------------------------------------------------------------------------------
    // Per-corner smooth light (R-107)
    // ---------------------------------------------------------------------------------------------

    /** One packed corner-light field: corner c of quad i in a layer, axis or general stream. */
    private static int cornerField(MeshBuffers out, int layer, int i, boolean general, int corner) {
        int word = general ? out.generalCornerLight(layer, i, corner >> 1)
                : out.axisCornerLight(layer, i, corner >> 1);
        return (word >> ((corner & 1) * 16)) & 0xFFFF;
    }

    private static int skySum(int field) {
        return field & 63;
    }

    private static int blockSum(int field) {
        return (field >> 6) & 63;
    }

    private static int aoStep(int field) {
        return (field >> 12) & 15;
    }

    /** The index (in its layer) of the single cube's UP face at section-local (x, z). */
    private static int upFaceIndex(MeshBuffers out, int x, int z) {
        for (int i = 0; i < out.axisCount(0); i++) {
            PackedAxisQuad q = out.axisQuad(0, i);
            if (q.axis() == 1 && !q.negativeFacing() && q.minX() == x && q.minZ() == z) {
                return i;
            }
        }
        throw new AssertionError("no UP face at " + x + ", " + z);
    }

    @Test
    void axisCornerLightVariesAcrossAFace() {
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, STONE);
        // The UP face's face cell is snapshot (9, 10, 9). Darken the west edge cell and the
        // west-north diagonal to sky 7: the (cu=0, cv=0) corner averages 15+7+15+7, the
        // (cu=0, cv=1) corner 15+7+15+15, the east corners stay at 60.
        snap.skyLight()[WorldSectionSnapshot.index(8, 10, 9)] = 7;
        snap.skyLight()[WorldSectionSnapshot.index(8, 10, 8)] = 7;
        MeshBuffers out = mesh(snap, new Stub(), MesherOptions.PACK_OFF);
        int i = upFaceIndex(out, 8, 8);
        assertEquals(44, skySum(cornerField(out, 0, i, false, 0)), "west-north corner");
        assertEquals(60, skySum(cornerField(out, 0, i, false, 1)), "east-north corner");
        assertEquals(52, skySum(cornerField(out, 0, i, false, 2)), "west-south corner");
        assertEquals(60, skySum(cornerField(out, 0, i, false, 3)), "east-south corner");
        assertEquals(0, blockSum(cornerField(out, 0, i, false, 0)));
    }

    @Test
    void axisCornerAoRespondsToOccluder() {
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, STONE);
        // A stone in the west edge cell of the west corners (snapshot (8, 10, 9)): its AO
        // value 0.2 replaces air's 1.0 in that corner's average - (1 + 0.2 + 1 + 1) / 4 = 0.8,
        // step 12 of 15. The east corners keep full AO.
        set(snap, 7, 9, 8, STONE);
        MeshBuffers out = mesh(snap, new Stub(), MesherOptions.PACK_OFF);
        int i = upFaceIndex(out, 8, 8);
        assertEquals(12, aoStep(cornerField(out, 0, i, false, 0)));
        assertEquals(12, aoStep(cornerField(out, 0, i, false, 2)));
        assertEquals(15, aoStep(cornerField(out, 0, i, false, 1)));
        assertEquals(15, aoStep(cornerField(out, 0, i, false, 3)));
    }

    @Test
    void ceilingOverhangDoesNotDarkenUnoccludedWallCorner() {
        // Regression for MC-138211-style darkening under ceilings/canopies:
        // floor block at (8,8,8) UP face (face cell F = (9,10,9) in snapshot) has one
        // opaque wall neighbour on the west edge (7,9,8) while north (8,9,7) and
        // west-north diagonal (7,9,7) are open air, AND an opaque ceiling two blocks
        // above at y=10 (snapshot y=11). The diagonal must still be sampled (eb is
        // translucent), so the west-north corner stays at AO step 12 (0.8) instead of
        // double-counting the west wall down to step 9 (0.6).
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, STONE);
        set(snap, 7, 9, 8, STONE);
        // Opaque ceiling at y=10 (two blocks above the floor's UP face).
        for (int cx = 7; cx <= 9; cx++) {
            for (int cz = 7; cz <= 9; cz++) {
                set(snap, cx, 10, cz, STONE);
            }
        }
        MeshBuffers out = mesh(snap, new Stub(), MesherOptions.PACK_OFF);
        int i = upFaceIndex(out, 8, 8);
        assertEquals(12, aoStep(cornerField(out, 0, i, false, 0)),
                "west-north corner must not double-count the west wall under a ceiling");
        assertEquals(12, aoStep(cornerField(out, 0, i, false, 2)),
                "west-south corner must match symmetrically");
        assertEquals(15, aoStep(cornerField(out, 0, i, false, 1)));
        assertEquals(15, aoStep(cornerField(out, 0, i, false, 3)));
    }

    @Test
    void opaqueLCornerBlocksDiagonalLightLeakEvenUnderOpenSky() {
        // When both tangent edge cells (west and north) are opaque stone, the diagonal
        // cell behind the L-corner must be blocked (diagUsed=false) even when the cells
        // above the wall are open air: AO averages (1.0 + 0.2 + 0.2 + 0.2)/4 = 0.4 -> step 6.
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, STONE);
        set(snap, 7, 9, 8, STONE);
        set(snap, 8, 9, 7, STONE);
        MeshBuffers out = mesh(snap, new Stub(), MesherOptions.PACK_OFF);
        int i = upFaceIndex(out, 8, 8);
        assertEquals(6, aoStep(cornerField(out, 0, i, false, 0)),
                "L-corner with two opaque edges must block diagonal air behind the wall");
    }

    @Test
    void generalQuadCornerLightVaries() {
        WorldSectionSnapshot snap = snapshot();
        set(snap, 3, 4, 5, MODEL);
        // The model quad faces UP; its face cell is snapshot (4, 6, 6). Darken the west edge
        // and the west-north diagonal: corner 0 (at block-local (0, 1, 0)) averages 44,
        // corner 2 (at (1, 1, 1)) stays at 60.
        snap.skyLight()[WorldSectionSnapshot.index(3, 6, 6)] = 7;
        snap.skyLight()[WorldSectionSnapshot.index(3, 6, 5)] = 7;
        // The quad is a boundary-face quad (its intent: the face cell above), so it
        // carries its UP cull facing explicitly - an internal quad (cullFace -1)
        // takes the flat own-cell corner form instead (R-116 synthesis ruling).
        Stub stub = new Stub();
        stub.rows[MODEL].quadCullFaces = new int[]{TerrainDirs.UP};
        MeshBuffers out = mesh(snap, stub, MesherOptions.PACK_OFF);
        assertEquals(1, out.generalTotal());
        int layer = TerrainLayer.SOLID.ordinal();
        assertEquals(44, skySum(cornerField(out, layer, 0, true, 0)));
        assertEquals(60, skySum(cornerField(out, layer, 0, true, 2)));
    }

    @Test
    void cornerLightColumnMatchesStoreLayout() {
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, STONE);
        set(snap, 3, 4, 5, MODEL);
        MeshBuffers out = mesh(snap, new Stub(), MesherOptions.PACK_OFF);
        int[] column = out.cornerLightColumn();
        assertEquals((out.axisTotal() + out.generalTotal()) * 2, column.length);
        // Axis quads first (layer order), then general quads.
        int axisCursor = 0;
        for (int layer = 0; layer < TerrainLayer.COUNT; layer++) {
            for (int i = 0; i < out.axisCount(layer); i++) {
                assertEquals(out.axisCornerLight(layer, i, 0), column[axisCursor++]);
                assertEquals(out.axisCornerLight(layer, i, 1), column[axisCursor++]);
            }
        }
        for (int layer = 0; layer < TerrainLayer.COUNT; layer++) {
            for (int i = 0; i < out.generalCount(layer); i++) {
                assertEquals(out.generalCornerLight(layer, i, 0), column[axisCursor++]);
                assertEquals(out.generalCornerLight(layer, i, 1), column[axisCursor++]);
            }
        }
        assertEquals(column.length, axisCursor);
    }

    @Test
    void snapshotArraysAreReusedAcrossFills() {
        WorldSectionSnapshot snap = new WorldSectionSnapshot();
        snap.fill(0, 0, 0);
        int[] states = snap.states();
        byte[] light = snap.skyLight();
        snap.fill(3, 1, -2);
        assertSame(states, snap.states());
        assertSame(light, snap.skyLight());
        assertEquals(3, snap.sectionX());
        assertEquals(-2, snap.sectionZ());
    }

    // ------------------------------------------------------------------
    // S2-b-perf K2 (Gate G2-31): the greedyEnabled switch. The off arm must
    // emit exactly the greedy arm's face set, only unmerged - that identity
    // is what makes the on/off pair a usable measurement contrast.
    // ------------------------------------------------------------------

    /** Every unit face a buffer's axis quads cover, as (layer, plane, cell, texture) keys. */
    private static java.util.Set<String> unitFaces(MeshBuffers out) {
        int[] uAxisByAxis = {2, 0, 0};
        int[] vAxisByAxis = {1, 2, 1};
        java.util.Set<String> faces = new java.util.TreeSet<>();
        for (int layer = 0; layer < TerrainLayer.COUNT; layer++) {
            for (int i = 0; i < out.axisCount(layer); i++) {
                PackedAxisQuad quad = out.axisQuad(layer, i);
                int axis = quad.axis();
                int[] corner = {quad.minX(), quad.minY(), quad.minZ()};
                for (int du = 0; du < quad.extentU(); du++) {
                    for (int dv = 0; dv < quad.extentV(); dv++) {
                        int[] cell = corner.clone();
                        cell[uAxisByAxis[axis]] += du;
                        cell[vAxisByAxis[axis]] += dv;
                        faces.add(layer + ":" + axis + ":" + quad.negativeFacing() + ":"
                                + cell[0] + "," + cell[1] + "," + cell[2]
                                + ":" + quad.textureIndex());
                    }
                }
            }
        }
        return faces;
    }

    @Test
    void greedyOffEmitsTheSameFacesUnmerged() {
        WorldSectionSnapshot snap = snapshot();
        // A flat 6x6 stone platform: the top and bottom faces merge hard under greedy.
        for (int x = 5; x <= 10; x++) {
            for (int z = 5; z <= 10; z++) {
                set(snap, x, 8, z, STONE);
            }
        }
        Stub stub = new Stub();
        MeshBuffers greedy = mesh(snap, stub, MesherOptions.PACK_OFF);
        MeshBuffers singles = mesh(snap, stub, new MesherOptions(
                NativeLeafCulling.Mode.DEFAULT, false, TerrainVertexRequirements.NONE, false));
        assertEquals(unitFaces(greedy), unitFaces(singles),
                "the off arm covers exactly the greedy arm's faces");
        assertTrue(singles.axisTotal() > greedy.axisTotal(),
                "unmerged emission is strictly more quads on a mergeable platform: "
                        + singles.axisTotal() + " vs " + greedy.axisTotal());
    }

    @Test
    void greedyOffComposesWithThePackNoGreedySeparation() {
        WorldSectionSnapshot snap = snapshot();
        for (int x = 5; x <= 10; x++) {
            for (int z = 5; z <= 10; z++) {
                set(snap, x, 8, z, STONE);
            }
        }
        // A sway row on top: under a pack its faces are noGreedy singles in both arms.
        for (int x = 5; x <= 10; x++) {
            set(snap, x, 9, 7, SWAY);
        }
        Stub stub = new Stub();
        MeshBuffers greedy = mesh(snap, stub, new MesherOptions(
                NativeLeafCulling.Mode.DEFAULT, true, TerrainVertexRequirements.NONE, true));
        MeshBuffers singles = mesh(snap, stub, new MesherOptions(
                NativeLeafCulling.Mode.DEFAULT, true, TerrainVertexRequirements.NONE, false));
        assertEquals(unitFaces(greedy), unitFaces(singles),
                "pack arm: the off switch changes merging only, never the face set");
        assertTrue(singles.axisTotal() >= greedy.axisTotal());
    }

    @Test
    void packOnEmitsAllAxisFacesAsUnitQuadsEvenWhenGreedyEnabled() {
        WorldSectionSnapshot snap = snapshot();
        for (int x = 5; x <= 10; x++) {
            for (int z = 5; z <= 10; z++) {
                set(snap, x, 8, z, STONE);
            }
        }
        Stub stub = new Stub();
        MeshBuffers packOff = mesh(snap, stub, MesherOptions.PACK_OFF);
        MeshBuffers packOn = mesh(snap, stub, new MesherOptions(
                NativeLeafCulling.Mode.DEFAULT, true, TerrainVertexRequirements.NONE, true));
        assertEquals(unitFaces(packOff), unitFaces(packOn),
                "pack-ON covers the exact same unit faces as pack-OFF greedy meshing");
        assertTrue(packOn.axisTotal() > packOff.axisTotal(),
                "pack-ON splits mergeable solid faces into unit quads");
        for (int layer = 0; layer < TerrainLayer.COUNT; layer++) {
            for (int i = 0; i < packOn.axisCount(layer); i++) {
                PackedAxisQuad q = packOn.axisQuad(layer, i);
                assertEquals(1, q.extentU(), "pack-ON axis quad must not merge along U");
                assertEquals(1, q.extentV(), "pack-ON axis quad must not merge along V");
            }
        }
    }

    @Test
    void greedyPropertySelectsTheOffArm() {
        // The arm answer latches at class init (#1822 seat 39), so this
        // drives the pure grammar seam the latch resolves through.
        assertSame(MesherOptions.PACK_OFF, MesherOptions.packOffForGreedyArm(
                MesherOptions.greedyPropertyDisables(null)));
        assertSame(MesherOptions.PACK_OFF, MesherOptions.packOffForGreedyArm(
                MesherOptions.greedyPropertyDisables("true")));
        MesherOptions off = MesherOptions.packOffForGreedyArm(
                MesherOptions.greedyPropertyDisables("false"));
        assertFalse(off.greedyEnabled());
        assertEquals(MesherOptions.PACK_OFF.leafMode(), off.leafMode());
        assertEquals(MesherOptions.PACK_OFF.packInUse(), off.packInUse());
        assertEquals(MesherOptions.PACK_OFF.requirements(), off.requirements());
    }

    /**
     * Structural pin (AGENTS.md): the per-quad original-UV copy is a reusable
     * mesher scratch field, not an {@code int[4]} allocated inside
     * {@code emitGeneralCell}'s quad loop. Behaviour parity is covered by the
     * overlay/orientation test above; this pins the shape that keeps the hot
     * loop allocation-free.
     */
    @Test
    void generalQuadPathReusesItsOriginalUvScratch() throws java.io.IOException {
        String relative =
                "forge122/src/main/java/org/soutalab/facet/forge/terrain/SectionMesher.java";
        java.nio.file.Path direct = java.nio.file.Paths.get(relative);
        java.nio.file.Path path = java.nio.file.Files.exists(direct)
                ? direct : java.nio.file.Paths.get("..").resolve(relative);
        String source = java.nio.file.Files.readString(path);
        int start = source.indexOf("private void emitGeneralCell(");
        int end = source.indexOf("private void emitEldritchFaces(", start);
        assertTrue(start >= 0 && end > start, "emitGeneralCell is located");
        String method = source.substring(start, end);
        assertFalse(method.contains("int[] originalUv = {"),
                "the original-UV copy is not an array initializer allocated per quad");
        assertFalse(method.contains("new int["),
                "emitGeneralCell allocates no per-quad int array");
        assertTrue(method.contains("generalOriginalUv"),
                "emitGeneralCell copies into the reusable original-UV scratch field");
        assertTrue(source.contains("private final int[] generalOriginalUv = new int[4];"),
                "the scratch field lives on the mesher instance");
    }

    /**
     * Structural pin: the eldritch subdivision topology is instance scratch,
     * not per-face {@code int[][]} initializers allocated in the emission
     * loops. Geometry parity is covered by the eldritch subdivision tests
     * above; this pins the shape that keeps the subdivided face path
     * allocation-free once the mesher is warm.
     */
    @Test
    void eldritchSubdivisionReusesItsTopologyScratch() throws java.io.IOException {
        String relative =
                "forge122/src/main/java/org/soutalab/facet/forge/terrain/SectionMesher.java";
        java.nio.file.Path direct = java.nio.file.Paths.get(relative);
        java.nio.file.Path path = java.nio.file.Files.exists(direct)
                ? direct : java.nio.file.Paths.get("..").resolve(relative);
        String source = java.nio.file.Files.readString(path);
        int facesStart = source.indexOf("private void emitEldritchFaces(");
        int quadSetStart = source.indexOf("private void emitEldritchQuadSet(", facesStart);
        int quadSetEnd = source.indexOf("private static void writeUnitFace(", quadSetStart);
        assertTrue(facesStart >= 0 && quadSetStart > facesStart && quadSetEnd > quadSetStart,
                "the eldritch emission methods are located");
        String faces = source.substring(facesStart, quadSetStart);
        String quadSet = source.substring(quadSetStart, quadSetEnd);
        assertFalse(faces.contains("int[][] edges = {"),
                "the edge pair table is not allocated per face");
        assertFalse(faces.contains("new int["),
                "emitEldritchFaces allocates no per-face int array");
        assertTrue(faces.contains("eldritchEdges"),
                "emitEldritchFaces reads the reusable edge scratch field");
        assertFalse(quadSet.contains("int[][] subQuads = {"),
                "the sub-quad corner table is not allocated per face");
        assertFalse(quadSet.contains("new int["),
                "emitEldritchQuadSet allocates no per-face int array");
        assertTrue(quadSet.contains("eldritchSubQuads"),
                "emitEldritchQuadSet reads the reusable sub-quad scratch field");
        assertTrue(source.contains("private final int[][] eldritchEdges ="),
                "the edge scratch lives on the mesher instance");
        assertTrue(source.contains("private final int[][] eldritchSubQuads ="),
                "the sub-quad scratch lives on the mesher instance");
    }
}
