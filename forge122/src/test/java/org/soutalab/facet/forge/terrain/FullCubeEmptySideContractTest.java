package org.soutalab.facet.forge.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.List;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.client.renderer.block.model.ItemOverrideList;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.init.Bootstrap;
import net.minecraft.init.Blocks;
import net.minecraft.util.EnumFacing;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * An opaque block whose model lists nothing for a side has nothing to draw there. MiniaTuria's 3D furnace names no
 * cullface at all, so every side list is empty; the sides kept texture 0 and were still drawn as full faces, a plain
 * grey box in the same planes as the model, flickering through it.
 */
class FullCubeEmptySideContractTest {

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    private static TextureAtlasSprite sprite(String name, int x, int y) {
        TextureAtlasSprite sprite = new TextureAtlasSprite(name) {
        };
        sprite.setIconWidth(16);
        sprite.setIconHeight(16);
        sprite.initSprite(1024, 1024, x, y, false);
        return sprite;
    }

    private static BakedQuad quad(TextureAtlasSprite sprite, EnumFacing face) {
        float[][] positions = {{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0}};
        float[][] corners = {
                {sprite.getMinU(), sprite.getMinV()},
                {sprite.getMinU(), sprite.getMaxV()},
                {sprite.getMaxU(), sprite.getMaxV()},
                {sprite.getMaxU(), sprite.getMinV()}};
        int[] data = new int[28];
        for (int c = 0; c < 4; c++) {
            int base = c * 7;
            data[base] = Float.floatToRawIntBits(positions[c][0]);
            data[base + 1] = Float.floatToRawIntBits(positions[c][1]);
            data[base + 2] = Float.floatToRawIntBits(positions[c][2]);
            data[base + 3] = -1;
            data[base + 4] = Float.floatToRawIntBits(corners[c][0]);
            data[base + 5] = Float.floatToRawIntBits(corners[c][1]);
            data[base + 6] = 127 << 8;
        }
        return new BakedQuad(data, -1, face, sprite, true, DefaultVertexFormats.ITEM);
    }

    private static IBakedModel model(List<BakedQuad> unculled, List<BakedQuad> up) {
        return new IBakedModel() {
            @Override
            public List<BakedQuad> getQuads(IBlockState state, EnumFacing side, long rand) {
                if (side == null) {
                    return unculled;
                }
                return side == EnumFacing.UP ? up : List.of();
            }

            @Override
            public boolean isAmbientOcclusion() {
                return true;
            }

            @Override
            public boolean isGui3d() {
                return false;
            }

            @Override
            public boolean isBuiltInRenderer() {
                return false;
            }

            @Override
            public TextureAtlasSprite getParticleTexture() {
                return null;
            }

            @Override
            public ItemOverrideList getOverrides() {
                return ItemOverrideList.NONE;
            }
        };
    }

    /** Runs the real row recording for stone drawn with {@code model}. */
    private static ForgeBlockFaceData.Tables row(IBakedModel model) {
        ForgeBlockFaceData.Tables tables = new ForgeBlockFaceData.Tables();
        tables.size = 1;
        tables.allocate();
        AtlasSpriteIndex sprites = new AtlasSpriteIndex();
        sprites.setAtlasSize(1024, 1024);
        ForgeBlockFaceData.fillRow(tables, sprites, 0, Blocks.STONE.getDefaultState(), new FloatArrayList(),
                new IntArrayList(), new IntArrayList(), new FloatArrayList(), new IntArrayList(),
                new ByteArrayList(), new ByteArrayList(), null, state -> model);
        return tables;
    }

    @Test
    void aSideTheModelLeavesEmptyIsNotDrawnAsAFullFace() {
        TextureAtlasSprite stone = sprite("minecraft:blocks/stone", 16, 16);
        ForgeBlockFaceData.Tables tables = row(model(List.of(quad(stone, EnumFacing.UP)), List.of()));
        assertTrue(tables.fullCube[0]);
        assertEquals(1, tables.generalCount[0], "the model itself is drawn from its own surfaces");
        for (int dir = 0; dir < TerrainDirs.COUNT; dir++) {
            assertTrue(tables.faceGeneral[dir], "side " + dir + " must not add a full face over the model");
        }
    }

    @Test
    void aSideTheModelFillsKeepsItsFullFace() {
        TextureAtlasSprite stone = sprite("minecraft:blocks/stone", 16, 16);
        ForgeBlockFaceData.Tables tables = row(model(List.of(), List.of(quad(stone, EnumFacing.UP))));
        int up = EnumFacing.UP.getIndex();
        assertFalse(tables.faceGeneral[up], "an ordinary full side stays on the merged path");
        assertTrue(tables.faceTexture[up] != 0);
        assertTrue(tables.faceGeneral[EnumFacing.DOWN.getIndex()], "its empty opposite side is still left out");
    }
}
