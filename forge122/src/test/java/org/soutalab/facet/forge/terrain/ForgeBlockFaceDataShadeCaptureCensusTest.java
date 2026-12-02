package org.soutalab.facet.forge.terrain;

import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.renderer.vertex.VertexFormat;
import net.minecraft.util.EnumFacing;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The pins of the shade capture census (DIAG-GRASS-SIDE-BRIGHT-2026-12-02 section
 * 4.2, candidate 1): the discriminator leg reads the census print, so the walk it
 * reports - the COLOR element's int offset, the source split against
 * {@code bakedShadeByte}'s own read condition, and the per-sprite-and-facing
 * aggregation - is pinned here, where the live bake cannot reach. The runtime
 * verdict itself (the live bake's byte for grass_side) is the leg's, not this
 * test's: these pins keep the instrument honest, they do not prejudge its reading.
 */
class ForgeBlockFaceDataShadeCaptureCensusTest {

    private static TextureAtlasSprite sprite(String name) {
        TextureAtlasSprite sprite = new TextureAtlasSprite(name) {
        };
        sprite.setIconWidth(16);
        sprite.setIconHeight(16);
        sprite.initSprite(1024, 1024, 0, 0, false);
        return sprite;
    }

    /** One quad in FaceBakery's ITEM layout with the given baked colour on every corner. */
    private static BakedQuad quadWithColour(String spriteName, int colour, EnumFacing face) {
        int[] data = new int[28];
        for (int c = 0; c < 4; c++) {
            data[c * 7 + 3] = colour;
        }
        return new BakedQuad(data, -1, face, sprite(spriteName), true, DefaultVertexFormats.ITEM);
    }

    @Test
    void colorElementOffsetIsTheWalkedIntOffset() {
        // ITEM and BLOCK both lay out position (12 B) then colour (4 B): int offset 3.
        assertEquals(3, ForgeBlockFaceData.colorElementOffset(DefaultVertexFormats.ITEM));
        assertEquals(3, ForgeBlockFaceData.colorElementOffset(DefaultVertexFormats.BLOCK));
        // A colour placed after position + UV walks past both: (12 + 8) / 4 = 5.
        VertexFormat lateColour = new VertexFormat()
                .addElement(DefaultVertexFormats.POSITION_3F)
                .addElement(DefaultVertexFormats.TEX_2F)
                .addElement(DefaultVertexFormats.COLOR_4UB);
        assertEquals(5, ForgeBlockFaceData.colorElementOffset(lateColour));
        // No COLOR element at all: -1, the fallback marker the census prints.
        VertexFormat colourless = new VertexFormat()
                .addElement(DefaultVertexFormats.POSITION_3F)
                .addElement(DefaultVertexFormats.NORMAL_3B)
                .addElement(DefaultVertexFormats.PADDING_1B);
        assertEquals(-1, ForgeBlockFaceData.colorElementOffset(colourless));
    }

    @Test
    void censusAggregatesBytesPerSpriteAndFacing() {
        ForgeBlockFaceData.resetShadeCaptureCensus();
        String grassSide = "minecraft:blocks/grass_side";
        ForgeBlockFaceData.recordShadeCapture(grassSide, EnumFacing.WEST.getIndex(), 255, 3, true);
        ForgeBlockFaceData.recordShadeCapture(grassSide, EnumFacing.WEST.getIndex(), 255, 3, true);
        ForgeBlockFaceData.recordShadeCapture(grassSide, EnumFacing.WEST.getIndex(), 153, 3, true);
        ForgeBlockFaceData.recordShadeCapture(grassSide, EnumFacing.EAST.getIndex(), 153, 3, true);
        ForgeBlockFaceData.recordShadeCapture("minecraft:blocks/dirt", -1, 204, -1, false);

        var snapshot = ForgeBlockFaceData.shadeCaptureCensusSnapshot();
        assertEquals(3, snapshot.size());
        var west = snapshot.get(grassSide + '|' + EnumFacing.WEST.getIndex());
        assertEquals(2, west.bytes.get(255));
        assertEquals(1, west.bytes.get(153));
        assertEquals(3, west.fromColor);
        assertEquals(0, west.fromFallback);
        assertTrue(west.colorOffsets.contains(3));
        var dirt = snapshot.get("minecraft:blocks/dirt|-1");
        assertEquals(1, dirt.bytes.get(204));
        assertEquals(1, dirt.fromFallback);
        assertTrue(dirt.colorOffsets.contains(-1));
    }

    @Test
    void quadRecordSplitsSourceByTheReadCondition() {
        ForgeBlockFaceData.resetShadeCaptureCensus();
        // ITEM carries COLOR at int offset 3 and the data reaches it: a colour read.
        BakedQuad coloured = quadWithColour("minecraft:blocks/grass_side", -1, EnumFacing.WEST);
        ForgeBlockFaceData.recordShadeCapture(coloured,
                ForgeBlockFaceData.bakedShadeByte(coloured));
        var bucket = ForgeBlockFaceData.shadeCaptureCensusSnapshot().get(
                "minecraft:blocks/grass_side|" + EnumFacing.WEST.getIndex());
        assertEquals(1, bucket.fromColor);
        assertEquals(0, bucket.fromFallback);
        assertEquals(1, bucket.bytes.get(255));

        // A colourless format never reads: the same entry point counts the fallback
        // and the -1 offset, matching the byte bakedShadeByte took from the table.
        VertexFormat colourless = new VertexFormat()
                .addElement(DefaultVertexFormats.POSITION_3F)
                .addElement(DefaultVertexFormats.NORMAL_3B)
                .addElement(DefaultVertexFormats.PADDING_1B);
        BakedQuad plain = new BakedQuad(new int[16], -1, EnumFacing.WEST,
                sprite("minecraft:blocks/dirt"), true, colourless);
        ForgeBlockFaceData.recordShadeCapture(plain,
                ForgeBlockFaceData.bakedShadeByte(plain));
        var dirt = ForgeBlockFaceData.shadeCaptureCensusSnapshot().get(
                "minecraft:blocks/dirt|" + EnumFacing.WEST.getIndex());
        assertEquals(0, dirt.fromColor);
        assertEquals(1, dirt.fromFallback);
        assertEquals(1, dirt.bytes.get(153));
        assertTrue(dirt.colorOffsets.contains(-1));
    }
}
