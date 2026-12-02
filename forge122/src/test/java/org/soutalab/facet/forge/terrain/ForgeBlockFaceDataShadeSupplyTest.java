package org.soutalab.facet.forge.terrain;

import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.renderer.vertex.VertexFormat;
import net.minecraft.util.EnumFacing;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The shade-supply pins of the R-363 fix (superseding the capture pins of
 * GRASS-SHADE-ORIGIN-CHECK-2026-11-29 section 6-4): a general quad's directional
 * shade is the diffuse factor of the game's own terrain lighter, computed at table
 * build from the quad's shade flag and corner normal - never read from the baked
 * vertex colour. The capture premise (FaceBakery's grey survives into the runtime's
 * quads) was measured false by LEG-GRASS-SHADE-CENSUS-2026-12-02: all 61,115 quads
 * of a real build read 255 from their COLOR element, so the capture supplied a
 * factor of 1.0 to every general quad and the directional shade was lost whole.
 * The flag ({@code shade: false} elements) and the normal are the carriers that
 * survive the bake, and they are what the lighter itself consumes.
 */
class ForgeBlockFaceDataShadeSupplyTest {

    private static TextureAtlasSprite sprite() {
        TextureAtlasSprite sprite = new TextureAtlasSprite("minecraft:blocks/tallgrass") {
        };
        sprite.setIconWidth(16);
        sprite.setIconHeight(16);
        sprite.initSprite(1024, 1024, 0, 0, false);
        return sprite;
    }

    /** A normal int in the vertex format's packing: signed bytes x, y, z in bytes 0, 1, 2. */
    private static int normalInt(int nx, int ny, int nz) {
        return (nx & 0xFF) | ((ny & 0xFF) << 8) | ((nz & 0xFF) << 16);
    }

    /**
     * One quad in the ITEM format (7 ints per corner: position, colour, UV, normal)
     * with the same baked colour and normal on every corner, as a bake produces.
     */
    private static BakedQuad quad(int colour, EnumFacing face, boolean diffuse, int normal) {
        int[] data = new int[28];
        for (int c = 0; c < 4; c++) {
            int base = c * 7;
            data[base + 3] = colour;
            data[base + 6] = normal;
        }
        return new BakedQuad(data, -1, face, sprite(), diffuse, DefaultVertexFormats.ITEM);
    }

    /** One quad in a format with neither COLOR nor NORMAL (position + padding, 4 ints per corner). */
    private static BakedQuad quadWithoutNormal(EnumFacing face, boolean diffuse) {
        VertexFormat format = new VertexFormat()
                .addElement(DefaultVertexFormats.POSITION_3F)
                .addElement(DefaultVertexFormats.PADDING_1B);
        int[] data = new int[16];
        return new BakedQuad(data, -1, face, sprite(), diffuse, format);
    }

    @Test
    void shadeFalseQuadAppliesNoDiffuse() {
        // A cross quad: shade:false in the model. The flag is the carrier - the
        // factor is 1.0 whatever the (white) baked colour and the diagonal normal.
        assertEquals(255, ForgeBlockFaceData.diffuseShadeByte(
                quad(-1, EnumFacing.WEST, false, normalInt(90, 0, 90))));
    }

    @Test
    void shadeFalseQuadIgnoresEvenAnAxisNormal() {
        // The opt-out is the element's, not the geometry's: a shade:false element
        // whose normal happens to be axis-aligned still takes no diffuse.
        assertEquals(255, ForgeBlockFaceData.diffuseShadeByte(
                quad(-1, EnumFacing.DOWN, false, normalInt(0, -127, 0))));
    }

    @Test
    void whiteBakedColourNoLongerErasesTheShade() {
        // The R-363 regression pin: the real runtime's west face - shade:true,
        // baked colour white (255 from COLOR, as the census measured on every
        // quad). The supply must still produce the west factor 153.
        assertEquals(153, ForgeBlockFaceData.diffuseShadeByte(
                quad(-1, EnumFacing.WEST, true, normalInt(-127, 0, 0))));
    }

    @Test
    void axisNormalsReproduceTheFacingTable() {
        // On axis normals the lighter's formula returns the vanilla facing table
        // exactly, so a general-path face agrees with the axis path's directly
        // written value for the same facing (the dirt-side consistency).
        for (EnumFacing face : EnumFacing.VALUES) {
            int normal = normalInt(face.getDirectionVec().getX() * 127,
                    face.getDirectionVec().getY() * 127,
                    face.getDirectionVec().getZ() * 127);
            assertEquals(TerrainDirs.SHADE[face.getIndex()],
                    ForgeBlockFaceData.diffuseShadeByte(quad(-1, face, true, normal)),
                    "facing " + face);
        }
    }

    @Test
    void bakedColourDoesNotOverrideTheComputedShade() {
        // A baked colour that disagrees with the normal (here the 0.6 grey on a
        // north face) is not consulted: the north factor is 204.
        assertEquals(204, ForgeBlockFaceData.diffuseShadeByte(
                quad(0xFF999999, EnumFacing.NORTH, true, normalInt(0, 0, -127))));
    }

    @Test
    void diagonalNormalInterpolatesLikeTheLighter() {
        // A shade:true diagonal quad (no facing needed - the NORMAL element
        // speaks): (90/127)^2 * (0.6 + 0.8) = 0.7031 -> 179. This is the lighter's
        // own interpolation, not a dominant-axis snap to a table value.
        assertEquals(179, ForgeBlockFaceData.diffuseShadeByte(
                quad(-1, null, true, normalInt(90, 0, 90))));
    }

    @Test
    void normallessFormatFallsBackToTheFacing() {
        // No NORMAL element: the baked facing's direction vector is the normal,
        // the same source appendQuad packs from. No facing either: no diffuse
        // direction exists, and the quad keeps 255.
        assertEquals(204, ForgeBlockFaceData.diffuseShadeByte(
                quadWithoutNormal(EnumFacing.NORTH, true)));
        assertEquals(128, ForgeBlockFaceData.diffuseShadeByte(
                quadWithoutNormal(EnumFacing.DOWN, true)));
        assertEquals(255, ForgeBlockFaceData.diffuseShadeByte(
                quadWithoutNormal(null, true)));
    }

    @Test
    void faceShadeTableIsTheVanillaTable() {
        // DOWN 0.5, UP 1.0, NORTH/SOUTH 0.8, WEST/EAST 0.6, as bytes over 255.
        assertArrayEquals(new int[]{128, 255, 204, 204, 153, 153}, TerrainDirs.SHADE);
    }
}
