package org.soutalab.facet.forge.terrain;

import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.renderer.vertex.VertexFormat;
import net.minecraft.util.EnumFacing;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.geometry.GeneralQuad;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end reproduction of issue #1136 (Neeyo normal-pack crash, PR #486):
 * a modded {@link BakedQuad} whose signed-byte {@code NORMAL} element carries
 * {@code -128} ({@code 0x80}) decodes in {@link ForgeBlockFaceData#appendQuad}
 * to {@code -128 / 127.0f = -1.007874f}. Before #486, {@code GeneralQuad.packNormal}
 * threw {@link IllegalArgumentException}, aborting terrain builds during
 * {@code setupTerrain}. Also pins zero-length byte normals, diagonal {@code (-128,-128,-128)},
 * and a {@code null}-face quad carrying no {@code NORMAL} element.
 */
class ForgeBlockFaceDataNormalPackReproTest {

    private static final float[][] POSITIONS = {{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0}};

    private static TextureAtlasSprite stoneSprite() {
        TextureAtlasSprite sprite = new TextureAtlasSprite("minecraft:blocks/stone") {
        };
        sprite.setIconWidth(16);
        sprite.setIconHeight(16);
        sprite.initSprite(1024, 1024, 0, 0, false);
        return sprite;
    }

    private static int packNormalBytes(int bx, int by, int bz) {
        return (bx & 0xFF) | ((by & 0xFF) << 8) | ((bz & 0xFF) << 16);
    }

    private static BakedQuad itemQuadWithNormalBytes(int bx, int by, int bz, TextureAtlasSprite sprite) {
        int[] data = new int[28];
        int packedNormal = packNormalBytes(bx, by, bz);
        for (int c = 0; c < 4; c++) {
            int base = c * 7;
            data[base] = Float.floatToRawIntBits(POSITIONS[c][0]);
            data[base + 1] = Float.floatToRawIntBits(POSITIONS[c][1]);
            data[base + 2] = Float.floatToRawIntBits(POSITIONS[c][2]);
            data[base + 3] = -1;
            data[base + 4] = Float.floatToRawIntBits(sprite.getMinU());
            data[base + 5] = Float.floatToRawIntBits(sprite.getMinV());
            data[base + 6] = packedNormal;
        }
        return new BakedQuad(data, -1, EnumFacing.WEST, sprite, true, DefaultVertexFormats.ITEM);
    }

    private static BakedQuad noNormalNullFaceQuad(TextureAtlasSprite sprite) {
        VertexFormat noNormal = new VertexFormat()
                .addElement(DefaultVertexFormats.POSITION_3F)
                .addElement(DefaultVertexFormats.COLOR_4UB)
                .addElement(DefaultVertexFormats.TEX_2F);
        int[] data = new int[24];
        for (int c = 0; c < 4; c++) {
            int base = c * 6;
            data[base] = Float.floatToRawIntBits(POSITIONS[c][0]);
            data[base + 1] = Float.floatToRawIntBits(POSITIONS[c][1]);
            data[base + 2] = Float.floatToRawIntBits(POSITIONS[c][2]);
            data[base + 3] = -1;
            data[base + 4] = Float.floatToRawIntBits(sprite.getMinU());
            data[base + 5] = Float.floatToRawIntBits(sprite.getMinV());
        }
        return new BakedQuad(data, -1, null, sprite, true, noNormal);
    }

    private static int appendAndReturnPackedNormal(BakedQuad quad) {
        AtlasSpriteIndex sprites = new AtlasSpriteIndex();
        sprites.setAtlasSize(1024, 1024);
        FloatArrayList positions = new FloatArrayList();
        IntArrayList meta = new IntArrayList();
        IntArrayList uvs = new IntArrayList();
        FloatArrayList atlasUvs = new FloatArrayList();
        IntArrayList needsCorrection = new IntArrayList();
        ByteArrayList cullFaces = new ByteArrayList();
        ByteArrayList layerFaces = new ByteArrayList();
        assertTrue(ForgeBlockFaceData.appendQuad(positions, meta, uvs, atlasUvs,
                needsCorrection, sprites, quad, cullFaces, -1, layerFaces));
        return meta.getInt(1);
    }

    @Test
    void appendQuadAcceptsMinSignedByteNormalWithoutThrowing() {
        TextureAtlasSprite sprite = stoneSprite();
        int packedX = appendAndReturnPackedNormal(itemQuadWithNormalBytes(-128, 0, 0, sprite));
        assertEquals(-1.0f, GeneralQuad.unpackNormalComponent(packedX, 0), 0.002f);
        assertEquals(0.0f, GeneralQuad.unpackNormalComponent(packedX, 10), 0.002f);
        assertEquals(0.0f, GeneralQuad.unpackNormalComponent(packedX, 20), 0.002f);

        int packedY = appendAndReturnPackedNormal(itemQuadWithNormalBytes(0, -128, 0, sprite));
        assertEquals(-1.0f, GeneralQuad.unpackNormalComponent(packedY, 10), 0.002f);

        int packedZ = appendAndReturnPackedNormal(itemQuadWithNormalBytes(0, 0, -128, sprite));
        assertEquals(-1.0f, GeneralQuad.unpackNormalComponent(packedZ, 20), 0.002f);

        int packedDiag = appendAndReturnPackedNormal(itemQuadWithNormalBytes(-128, -128, -128, sprite));
        float expected = (float) (-1.0 / Math.sqrt(3.0));
        assertEquals(expected, GeneralQuad.unpackNormalComponent(packedDiag, 0), 0.003f);
        assertEquals(expected, GeneralQuad.unpackNormalComponent(packedDiag, 10), 0.003f);
        assertEquals(expected, GeneralQuad.unpackNormalComponent(packedDiag, 20), 0.003f);
    }

    @Test
    void appendQuadFallsBackToUpNormalForZeroNormalOrNullFaceWithoutNormalElement() {
        TextureAtlasSprite sprite = stoneSprite();
        int packedZero = appendAndReturnPackedNormal(itemQuadWithNormalBytes(0, 0, 0, sprite));
        assertEquals(0.0f, GeneralQuad.unpackNormalComponent(packedZero, 0), 0.002f);
        assertEquals(1.0f, GeneralQuad.unpackNormalComponent(packedZero, 10), 0.002f);
        assertEquals(0.0f, GeneralQuad.unpackNormalComponent(packedZero, 20), 0.002f);

        int packedNullFace = appendAndReturnPackedNormal(noNormalNullFaceQuad(sprite));
        assertEquals(0.0f, GeneralQuad.unpackNormalComponent(packedNullFace, 0), 0.002f);
        assertEquals(1.0f, GeneralQuad.unpackNormalComponent(packedNullFace, 10), 0.002f);
        assertEquals(0.0f, GeneralQuad.unpackNormalComponent(packedNullFace, 20), 0.002f);
    }
}
