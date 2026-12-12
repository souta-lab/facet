package org.soutalab.facet.forge.terrain;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.TerrainVertexRequirements;

import java.lang.reflect.Proxy;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Verifies opaque-sprite CUTOUT -> SOLID pass promotion on full-cube axis faces
 * when a shader pack is active, while keeping leaves, non-opaque sprites, and
 * partial-alpha faces in CUTOUT.
 */
class SectionMesherPackAxisPassPromoteTest {

    private static final int GRASS_LIKE = 10;
    private static final int CUTOUT_LEAVES = 11;
    private static final int CUTOUT_GLASS = 12;
    private static final int CUTOUT_ALPHA_FACE = 13;

    private static final int TEX_OPAQUE = 70;
    private static final int TEX_TRANSPARENT = 71;

    private static final int SOLID = TerrainLayer.SOLID.ordinal();
    private static final int CUTOUT = TerrainLayer.CUTOUT.ordinal();

    private static final MesherOptions PACK_ON =
            new MesherOptions(NativeLeafCulling.Mode.DEFAULT, true, TerrainVertexRequirements.NONE, true);

    private static BlockFaceData opaqueSpriteData() {
        SectionMesherTest.Stub delegate = new SectionMesherTest.Stub();

        delegate.rows[GRASS_LIKE].fullCube = true;
        delegate.rows[GRASS_LIKE].occludes = true;
        delegate.rows[GRASS_LIKE].layer = CUTOUT;
        delegate.rows[GRASS_LIKE].texture = TEX_OPAQUE;

        delegate.rows[CUTOUT_LEAVES].fullCube = true;
        delegate.rows[CUTOUT_LEAVES].occludes = false;
        delegate.rows[CUTOUT_LEAVES].layer = CUTOUT;
        delegate.rows[CUTOUT_LEAVES].leaves = true;
        delegate.rows[CUTOUT_LEAVES].texture = TEX_OPAQUE;

        delegate.rows[CUTOUT_GLASS].fullCube = true;
        delegate.rows[CUTOUT_GLASS].occludes = false;
        delegate.rows[CUTOUT_GLASS].layer = CUTOUT;
        delegate.rows[CUTOUT_GLASS].texture = TEX_TRANSPARENT;

        delegate.rows[CUTOUT_ALPHA_FACE].fullCube = true;
        delegate.rows[CUTOUT_ALPHA_FACE].occludes = false;
        delegate.rows[CUTOUT_ALPHA_FACE].layer = CUTOUT;
        delegate.rows[CUTOUT_ALPHA_FACE].alpha = 128;
        delegate.rows[CUTOUT_ALPHA_FACE].texture = TEX_OPAQUE;

        return (BlockFaceData) Proxy.newProxyInstance(
                BlockFaceData.class.getClassLoader(),
                new Class<?>[]{BlockFaceData.class},
                (proxy, method, args) -> {
                    if ("isSpriteOpaque".equals(method.getName()) && args != null && args.length == 1) {
                        return ((Integer) args[0]) == TEX_OPAQUE;
                    }
                    return method.invoke(delegate, args);
                });
    }

    private static WorldSectionSnapshot singleBlock(int state) {
        WorldSectionSnapshot snap = new WorldSectionSnapshot();
        snap.fill(0, 0, 0);
        Arrays.fill(snap.skyLight(), (byte) 15);
        Arrays.fill(snap.blockLight(), (byte) 0);
        snap.states()[WorldSectionSnapshot.index(9, 9, 9)] = state;
        return snap;
    }

    private static MeshBuffers meshPackOn(int state) {
        MeshBuffers out = new MeshBuffers();
        new SectionMesher().mesh(singleBlock(state), opaqueSpriteData(), PACK_ON, out);
        return out;
    }

    @Test
    void opaqueNonLeafCutoutAxisFacesPromoteToSolidUnderPack() {
        MeshBuffers out = meshPackOn(GRASS_LIKE);
        assertEquals(6, out.axisCount(SOLID), "opaque CUTOUT full-cube axis faces must promote to SOLID");
        assertEquals(0, out.axisCount(CUTOUT), "promoted faces must not also remain in CUTOUT");
    }

    @Test
    void leavesStayInCutoutUnderPack() {
        MeshBuffers out = meshPackOn(CUTOUT_LEAVES);
        assertEquals(0, out.axisCount(SOLID), "leaves must not promote to SOLID under shader packs");
        assertEquals(6, out.axisCount(CUTOUT));
    }

    @Test
    void nonOpaqueSpriteStaysInCutoutUnderPack() {
        MeshBuffers out = meshPackOn(CUTOUT_GLASS);
        assertEquals(0, out.axisCount(SOLID), "non-opaque cutout sprite must remain in CUTOUT");
        assertEquals(6, out.axisCount(CUTOUT));
    }

    @Test
    void partialFaceAlphaStaysInCutoutUnderPack() {
        MeshBuffers out = meshPackOn(CUTOUT_ALPHA_FACE);
        assertEquals(0, out.axisCount(SOLID), "non-opaque face alpha must remain in CUTOUT");
        assertEquals(6, out.axisCount(CUTOUT));
    }
}
