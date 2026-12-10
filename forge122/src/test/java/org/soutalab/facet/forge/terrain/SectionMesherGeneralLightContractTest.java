package org.soutalab.facet.forge.terrain;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.geometry.GeneralQuad;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The L-1a contract (Neon culling review, 2026-11-29; ledger R-116): light
 * sampling in the general emitter follows the vanilla BlockModelRenderer
 * rule - a quad baked for a facing takes the light of the cell that facing
 * points into, and an internal quad (cullFace -1: cross plants, flowers, the
 * null-facing pool) takes its own cell's light. The pre-fix form derived the
 * cell from the quad normal's dominant axis, so a cross quad on a slope read
 * the (sky=0, block=0) interior of the hill its diagonal normal pointed into
 * and rendered pitch black (the black grass of the streamfix frames).
 *
 * <p>Item 27 qualification (play report 2026-12-07): the facing-cell half of
 * the rule holds only for a quad whose plane reaches the cell boundary its
 * facing points at - the line Forge's VertexLighterFlat draws with its
 * half-cell vertex shift (neighbour light only past &plusmn;0.99) and vanilla's
 * AmbientOcclusionFace draws with shape bit 0. An inset quad (the door
 * panel's broad face at 3/16) opens into its own cell and takes its own
 * cell's light; the unqualified form read the facing cell for it too, so an
 * opaque cube placed against a door blackened the door's whole facing side.
 */
class SectionMesherGeneralLightContractTest {

    private static final int PLANT = 10;
    private static final int SOLID_LAYER = TerrainLayer.SOLID.ordinal();
    private static final float[] QUAD = {0, 1, 0, 0, 1, 1, 1, 1, 1, 1, 1, 0};

    /** One internal/facing quad of the given cull facing and packed normal. */
    private static SectionMesherTest.Stub stub(int cullFace, int normalPacked) {
        SectionMesherTest.Stub stub = new SectionMesherTest.Stub();
        SectionMesherTest.Stub.Row row = stub.rows[PLANT];
        row.fullCube = false;
        row.occludes = false;
        row.quads = new float[][]{QUAD};
        row.quadCullFaces = new int[]{cullFace};
        row.quadNormals = new int[]{normalPacked};
        return stub;
    }

    /** All light zero except where a test writes it. */
    private static WorldSectionSnapshot snapshot() {
        WorldSectionSnapshot snap = new WorldSectionSnapshot();
        snap.fill(0, 0, 0);
        java.util.Arrays.fill(snap.skyLight(), (byte) 0);
        java.util.Arrays.fill(snap.blockLight(), (byte) 0);
        return snap;
    }

    private static void set(WorldSectionSnapshot snap, int x, int y, int z, int state) {
        snap.states()[WorldSectionSnapshot.index(x + 1, y + 1, z + 1)] = state;
    }

    private static void light(WorldSectionSnapshot snap, int x, int y, int z, int sky, int block) {
        int index = WorldSectionSnapshot.index(x + 1, y + 1, z + 1);
        snap.skyLight()[index] = (byte) sky;
        snap.blockLight()[index] = (byte) block;
    }

    private static int meshLightWord(WorldSectionSnapshot snap, BlockFaceData data) {
        MeshBuffers out = new MeshBuffers();
        new SectionMesher().mesh(snap, data, MesherOptions.PACK_OFF, out);
        assertEquals(1, out.generalCount(SOLID_LAYER), "exactly the one quad emits");
        return out.generalQuad(SOLID_LAYER, 0).lightWord();
    }

    private static int lightWord(int sky, int block) {
        return (sky * 17) | ((block * 17) << 8);
    }

    @Test
    void internalQuadTakesOwnCellLightWhenDominantNeighbourIsDark() {
        // The reported shape: a cross quad whose diagonal normal's dominant
        // axis (X wins the |nx| == |nz| tie) points east, into a dark cell.
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, PLANT);
        light(snap, 8, 8, 8, 15, 3);
        light(snap, 9, 8, 8, 0, 0);
        int word = meshLightWord(snap, stub(-1, GeneralQuad.packNormal(0.7071f, 0, 0.7071f)));
        assertEquals(lightWord(15, 3), word,
                "an internal quad takes its own cell's light, not the dark neighbour's");
    }

    @Test
    void internalQuadTakesOwnCellLightEvenWhenNeighbourIsBright() {
        // The rule is own-cell, not brightest: a dim cell's plant stays dim
        // even with a bright cell on its normal's dominant axis.
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, PLANT);
        light(snap, 8, 8, 8, 2, 1);
        light(snap, 9, 8, 8, 15, 15);
        int word = meshLightWord(snap, stub(-1, GeneralQuad.packNormal(0.7071f, 0, 0.7071f)));
        assertEquals(lightWord(2, 1), word,
                "an internal quad takes its own cell's light even when a neighbour is brighter");
    }

    private static MeshBuffers meshOut(WorldSectionSnapshot snap, BlockFaceData data) {
        MeshBuffers out = new MeshBuffers();
        new SectionMesher().mesh(snap, data, MesherOptions.PACK_OFF, out);
        assertEquals(1, out.generalCount(SOLID_LAYER), "exactly the one quad emits");
        return out;
    }

    private static int cornerField(MeshBuffers out, int corner) {
        int word = out.generalCornerLight(SOLID_LAYER, 0, corner >> 1);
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

    @Test
    void internalQuadCornerFieldsAreFlatOwnCellWithUnoccludedAo() {
        // Synthesis ruling section 4-1: an internal (cross) quad WITH NO
        // DECLARED FACE (this stub records no layer facing) has flat
        // own-cell corner fields - light sums of four times the own cell's
        // light and an AO step of 15 (unoccluded) - however dark or
        // occluding the neighbours below and on the slope are. An internal
        // quad whose declared face's shape bit0 held at bake time is the
        // belt form below, not this one.
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, PLANT);
        light(snap, 8, 8, 8, 15, 3);
        SectionMesherTest.Stub stub = stub(-1, GeneralQuad.packNormal(0.7071f, 0, 0.7071f));
        int stone = 1;
        stub.rows[stone].fullCube = true;
        stub.rows[stone].occludes = true;
        stub.rows[stone].ao = 0.2f;
        set(snap, 8, 7, 8, stone);
        set(snap, 9, 8, 8, stone);
        set(snap, 8, 8, 9, stone);
        set(snap, 9, 7, 8, stone);
        MeshBuffers out = meshOut(snap, stub);
        for (int c = 0; c < 4; c++) {
            int field = cornerField(out, c);
            assertEquals(60, skySum(field), "corner " + c + " sky sum is four times the own cell");
            assertEquals(12, blockSum(field), "corner " + c + " block sum is four times the own cell");
            assertEquals(15, aoStep(field), "corner " + c + " AO step is unoccluded");
        }
    }

    @Test
    void internalQuadOfOpaqueEmissiveCubeDoesNotSelfDarken() {
        // Synthesis ruling section 4-2: the flat form's AO step is 15 even
        // when the quad's own block is an opaque full cube whose aoLightValue
        // is 0.2 - that value is the occlusion the block casts on its
        // neighbours, never a factor on the block's own faces.
        WorldSectionSnapshot snap = snapshot();
        int lamp = 11;
        SectionMesherTest.Stub stub = new SectionMesherTest.Stub();
        SectionMesherTest.Stub.Row row = stub.rows[lamp];
        row.fullCube = true;
        row.occludes = true;
        row.ao = 0.2f;
        row.emission = 15;
        row.quads = new float[][]{QUAD};
        row.quadCullFaces = new int[]{-1};
        row.quadNormals = new int[]{GeneralQuad.packNormal(0, 1, 0)};
        set(snap, 8, 8, 8, lamp);
        MeshBuffers out = meshOut(snap, stub);
        for (int c = 0; c < 4; c++) {
            int field = cornerField(out, c);
            assertEquals(60, blockSum(field), "corner " + c + " block sum is four times the emission");
            assertEquals(15, aoStep(field), "corner " + c + " AO step is unoccluded, not the cube's 0.2");
        }
    }

    @Test
    void facingQuadCornerFieldsFollowCullFaceNotNormal() {
        // Synthesis ruling section 4-3: a facing quad's corner fields sample
        // around the cull facing's cell (EAST here), never around the
        // normal's cell (UP here). The scene is uniformly lit except the UP
        // cell (dark) and the EAST face cell's upper tangent-plane edge and
        // both upper diagonals (dimmer): every corner must read the EAST
        // form - centre 15, the dimmed edge 7, the dimmed diagonal 7 - and
        // ignore the dark UP cell entirely.
        WorldSectionSnapshot snap = snapshot();
        java.util.Arrays.fill(snap.skyLight(), (byte) 15);
        set(snap, 8, 8, 8, PLANT);
        light(snap, 8, 9, 8, 0, 0);
        light(snap, 9, 9, 8, 7, 0);
        light(snap, 9, 9, 9, 7, 0);
        light(snap, 9, 9, 7, 7, 0);
        MeshBuffers out = meshOut(snap,
                stub(TerrainDirs.EAST, GeneralQuad.packNormal(0, 1, 0)));
        for (int c = 0; c < 4; c++) {
            int field = cornerField(out, c);
            assertEquals(44, skySum(field),
                    "corner " + c + " reads the EAST face cell's tangent plane");
            assertEquals(15, aoStep(field), "corner " + c + " AO step");
        }
    }

    /** The IE conveyor belt's top quad: null-list (cullFace -1), declared UP, planar at y=0.13. */
    private static final float[] BELT_QUAD = {
            0, 0.13f, 0, 0, 0.13f, 1, 1, 0.13f, 1, 1, 0.13f, 0};

    private static SectionMesherTest.Stub beltStub() {
        SectionMesherTest.Stub stub = new SectionMesherTest.Stub();
        SectionMesherTest.Stub.Row row = stub.rows[PLANT];
        row.fullCube = true;
        row.occludes = false;
        row.quads = new float[][]{BELT_QUAD};
        row.quadCullFaces = new int[]{-1};
        row.quadLayerFaces = new int[]{TerrainDirs.UP};
        row.quadNormals = new int[]{GeneralQuad.packNormal(0, 1, 0)};
        return stub;
    }

    @Test
    void beltQuadTakesDeclaredFaceCellLightNotOwnCellLight() {
        // FIX-AO-BELT-LAYER-STATIC-2026-12-03, premise corrected by
        // DIAG-AO-BELT-2026-12-04: the GL reference's Forge lighter shifts a
        // vertex along its normal before sampling even for a null-list quad,
        // so the belt quad (declared UP, planar at y=0.13; the conveyor state
        // is NOT a full cube) is lit from the cell above - the pre-fix form
        // read its own cell's stored light and rendered the belt about 0.63x
        // as bright as the GL reference. This stub hands the mesher the
        // record the corrected record side now writes for that shape.
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, PLANT);
        light(snap, 8, 8, 8, 2, 1);
        light(snap, 8, 9, 8, 15, 3);
        int word = meshLightWord(snap, beltStub());
        assertEquals(lightWord(15, 3), word,
                "a bit0 internal quad takes its declared face's cell light");
    }

    @Test
    void beltQuadCornerFieldsSampleAroundDeclaredFaceCell() {
        // The corner fields follow the same layer: sampled around the UP
        // cell (centre 15/3, every neighbour dark - and a zero sample falls
        // back to the centre, so the sums are four times the UP cell), not
        // the flat own-cell form the cross-quad pin above holds.
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, PLANT);
        light(snap, 8, 8, 8, 2, 1);
        light(snap, 8, 9, 8, 15, 3);
        MeshBuffers out = meshOut(snap, beltStub());
        for (int c = 0; c < 4; c++) {
            int field = cornerField(out, c);
            assertEquals(60, skySum(field), "corner " + c + " sky sum is four times the UP cell");
            assertEquals(12, blockSum(field), "corner " + c + " block sum is four times the UP cell");
            assertEquals(15, aoStep(field), "corner " + c + " AO step is unoccluded");
        }
    }

    /** The doorway scene: an EAST-facing quad whose face cell is bright (15/3),
     * with opaque stone (AO weight 0.2, no light) in every tangent and diagonal
     * cell around the face cell - the wall and floor a door in a doorway is
     * flanked by. */
    private static WorldSectionSnapshot doorwaySnapshot() {
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, PLANT);
        light(snap, 9, 8, 8, 15, 3);
        int stone = 1;
        set(snap, 9, 9, 8, stone);
        set(snap, 9, 8, 7, stone);
        set(snap, 9, 8, 9, stone);
        set(snap, 9, 9, 7, stone);
        set(snap, 9, 9, 9, stone);
        return snap;
    }

    private static SectionMesherTest.Stub doorwayStub(boolean modelAo) {
        SectionMesherTest.Stub stub = stub(TerrainDirs.EAST, GeneralQuad.packNormal(0, 1, 0));
        stub.rows[PLANT].modelAo = modelAo;
        int stone = 1;
        stub.rows[stone].fullCube = true;
        stub.rows[stone].occludes = true;
        stub.rows[stone].ao = 0.2f;
        return stub;
    }

    @Test
    void aoOffModelFacingQuadCornerFieldsAreFlatFaceCell() {
        // The door rule (play report 2026-12-07): the door templates declare
        // "ambientocclusion": false, so vanilla renders a door through the
        // flat lighter - the face cell's light at every corner, AO step 15 -
        // however occluding the flanking wall is. The pre-fix mesher never
        // recorded the model's flag and laid the smooth corner AO over the
        // door, averaging the wall blocks' 0.2 into every corner.
        MeshBuffers out = meshOut(doorwaySnapshot(), doorwayStub(false));
        for (int c = 0; c < 4; c++) {
            int field = cornerField(out, c);
            assertEquals(60, skySum(field), "corner " + c + " sky sum is four times the face cell");
            assertEquals(12, blockSum(field), "corner " + c + " block sum is four times the face cell");
            assertEquals(15, aoStep(field), "corner " + c + " AO step is unoccluded");
        }
    }

    @Test
    void aoOnModelFacingQuadInTheSameDoorwayKeepsSmoothAo() {
        // The contrast pin: the identical scene with an AO-on model keeps the
        // smooth form - the corner AO averages the face cell's 1.0 with the
        // three flanking samples' 0.2 (the diagonal falls back to the A-side
        // edge, both opaque), landing on step 6. Only the model's flag
        // separates the two outcomes.
        MeshBuffers out = meshOut(doorwaySnapshot(), doorwayStub(true));
        for (int c = 0; c < 4; c++) {
            int field = cornerField(out, c);
            assertEquals(60, skySum(field), "corner " + c + " sky sum (dark samples fall back)");
            assertEquals(6, aoStep(field), "corner " + c + " AO step is the smooth average");
        }
    }

    @Test
    void facingQuadTakesCullFaceCellLightNotNormalCellLight() {
        // An EAST-baked quad whose normal points up: the light comes from the
        // east cell (the facing's cell), not from the bright cell above that
        // the normal-dominant form read, and not from the quad's own cell.
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, PLANT);
        light(snap, 8, 8, 8, 1, 0);
        light(snap, 8, 9, 8, 15, 15);
        light(snap, 9, 8, 8, 7, 2);
        int word = meshLightWord(snap,
                stub(TerrainDirs.EAST, GeneralQuad.packNormal(0, 1, 0)));
        assertEquals(lightWord(7, 2), word,
                "a facing quad takes the light of the cell its cull facing points into");
    }

    /** The door panel's broad face: an EAST-cull quad whose plane sits at
     * x = 3/16, deep inside its own cell (the panel hugs the west side). */
    private static final float[] DOOR_QUAD = {
            0.1875f, 0, 0, 0.1875f, 1, 0, 0.1875f, 1, 1, 0.1875f, 0, 1};

    private static SectionMesherTest.Stub insetDoorStub(boolean modelAo) {
        SectionMesherTest.Stub stub = new SectionMesherTest.Stub();
        SectionMesherTest.Stub.Row row = stub.rows[PLANT];
        row.fullCube = false;
        row.occludes = false;
        row.modelAo = modelAo;
        row.quads = new float[][]{DOOR_QUAD};
        row.quadCullFaces = new int[]{TerrainDirs.EAST};
        row.quadNormals = new int[]{GeneralQuad.packNormal(1, 0, 0)};
        return stub;
    }

    @Test
    void insetFacingQuadTakesOwnCellLightWhenFaceCellIsDark() {
        // Item 27 (play report 2026-12-07): a stone placed against a door.
        // The face cell here carries the stone's signature in the snapshot
        // arrays - stored light 0 - but the door's broad face is inset at
        // 3/16, so it opens into its own cell: the light is the door cell's
        // (15/3). The pre-fix form stepped a full cell along the cull
        // facing for every quad and rendered the whole side pitch black.
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, PLANT);
        light(snap, 8, 8, 8, 15, 3);
        light(snap, 9, 8, 8, 0, 0);
        int word = meshLightWord(snap, insetDoorStub(false));
        assertEquals(lightWord(15, 3), word,
                "an inset facing quad takes its own cell's light");
    }

    @Test
    void insetLayerFacingQuadAgainstOccluderTakesOwnCellLight() {
        // Item 8/27 (q-0847): a side-ignoring model wrapper answers the
        // door's broad face in the null list too, so QuadDedup keeps the
        // cullFace -1 copy and the record is layer-facing (declared EAST)
        // instead of cull-derived. Against an opaque stone in the facing
        // cell the unconditional layer-facing sample read the stone's
        // stored light 0 and the whole side went pitch black. An inset
        // layer-facing quad facing an occluder takes its own cell's
        // light; the belt pin above (open cell above) is unaffected.
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, PLANT);
        light(snap, 8, 8, 8, 15, 3);
        light(snap, 9, 8, 8, 0, 0);
        int stone = 1;
        set(snap, 9, 8, 8, stone);
        SectionMesherTest.Stub stub = insetDoorStub(false);
        stub.rows[PLANT].quadCullFaces = new int[]{-1};
        stub.rows[PLANT].quadLayerFaces = new int[]{TerrainDirs.EAST};
        stub.rows[stone].fullCube = true;
        stub.rows[stone].occludes = true;
        stub.rows[stone].ao = 0.2f;
        int word = meshLightWord(snap, stub);
        assertEquals(lightWord(15, 3), word,
                "an inset layer-facing quad against an occluder takes its own cell's light");
    }

    @Test
    void insetAoOffFacingQuadCornerFieldsAreFlatOwnCell() {
        // The door form end to end: AO off (the door templates declare
        // "ambientocclusion": false) and a dark face cell - the flat corner
        // fields are four times the OWN cell, not the face cell's zero.
        WorldSectionSnapshot snap = snapshot();
        set(snap, 8, 8, 8, PLANT);
        light(snap, 8, 8, 8, 15, 3);
        light(snap, 9, 8, 8, 0, 0);
        MeshBuffers out = meshOut(snap, insetDoorStub(false));
        for (int c = 0; c < 4; c++) {
            int field = cornerField(out, c);
            assertEquals(60, skySum(field), "corner " + c + " sky sum is four times the own cell");
            assertEquals(12, blockSum(field), "corner " + c + " block sum is four times the own cell");
            assertEquals(15, aoStep(field), "corner " + c + " AO step is unoccluded");
        }
    }
}
