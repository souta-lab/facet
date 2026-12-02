package org.soutalab.facet.forge.terrain;

import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.renderer.vertex.VertexFormat;
import net.minecraft.client.renderer.vertex.VertexFormatElement;
import net.minecraft.util.EnumFacing;
import org.junit.jupiter.api.Test;

import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The belt-quad vertex-format pins of the IE belt rescue (R-143): the census leg
 * (IE-BELT-CENSUS-LEG-VERDICTS-2026-12-01) measured candidates=0 in a real run - the
 * belt quads sat in the pool at index 0 yet never entered the sprite correction,
 * because {@code appendQuad} only flagged a quad when its atlas UVs had been read,
 * and the reading only accepted a FLOAT UV 0 element. A quad whose UV 0 element is
 * integer-encoded, or which carries no UV element at all beside an unusable sprite,
 * fell out of the correction silently. These pins fix the widened reading (Forge's
 * packed-vertex convention, as in {@code LightUtil.unpack}) and the rule that an
 * unusable-sprite quad with unreadable UVs is counted by the correction (as a
 * centroid-less candidate), never silently dropped and never mis-rescued.
 */
class ForgeBlockFaceDataBeltUvFormatTest {

    /** The belt sprite's shape: one 16x16 frame at pixel origin (256, 512) of a 1024 atlas. */
    private static TextureAtlasSprite beltSprite() {
        TextureAtlasSprite sprite = new TextureAtlasSprite(
                "immersiveengineering:blocks/conveyor") {
        };
        sprite.setIconWidth(16);
        sprite.setIconHeight(16);
        sprite.initSprite(1024, 1024, 256, 512, false);
        return sprite;
    }

    private static TextureAtlasSprite stoneSprite() {
        TextureAtlasSprite sprite = new TextureAtlasSprite("minecraft:blocks/stone") {
        };
        sprite.setIconWidth(16);
        sprite.setIconHeight(16);
        sprite.initSprite(1024, 1024, 0, 0, false);
        return sprite;
    }

    /** The belt rect's corners in append order: (minU,minV), (minU,maxV), (maxU,maxV), (maxU,minV). */
    private static float[][] beltCorners(TextureAtlasSprite belt) {
        return new float[][]{
                {belt.getMinU(), belt.getMinV()},
                {belt.getMinU(), belt.getMaxV()},
                {belt.getMaxU(), belt.getMaxV()},
                {belt.getMaxU(), belt.getMinV()}};
    }

    private static final float[][] POSITIONS = {{0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0}};

    /**
     * The belt shape with an integer-encoded UV 0: ITEM's layout with the FLOAT UV
     * element replaced by a SHORT one (6 ints per corner: position, colour, UV,
     * normal+padding). UV components are packed with {@code LightUtil.pack}'s
     * convention for signed types - value times half the mask, rounded.
     */
    private static VertexFormat shortUvFormat() {
        return new VertexFormat()
                .addElement(DefaultVertexFormats.POSITION_3F)
                .addElement(DefaultVertexFormats.COLOR_4UB)
                .addElement(new VertexFormatElement(0, VertexFormatElement.EnumType.SHORT,
                        VertexFormatElement.EnumUsage.UV, 2))
                .addElement(DefaultVertexFormats.NORMAL_3B)
                .addElement(DefaultVertexFormats.PADDING_1B);
    }

    private static int packShort(float value) {
        return Math.round(value * 32767.0f) & 0xFFFF;
    }

    private static BakedQuad shortUvBeltQuad(TextureAtlasSprite sprite) {
        TextureAtlasSprite belt = beltSprite();
        float[][] uv = beltCorners(belt);
        int[] data = new int[24];
        for (int c = 0; c < 4; c++) {
            int base = c * 6;
            data[base] = Float.floatToRawIntBits(POSITIONS[c][0]);
            data[base + 1] = Float.floatToRawIntBits(POSITIONS[c][1]);
            data[base + 2] = Float.floatToRawIntBits(POSITIONS[c][2]);
            data[base + 3] = -1;
            data[base + 4] = packShort(uv[c][0]) | (packShort(uv[c][1]) << 16);
            data[base + 5] = 127 << 8;
        }
        return new BakedQuad(data, -1, EnumFacing.UP, sprite, true, shortUvFormat());
    }

    /** A format with no UV element at all (5 ints per corner). */
    private static VertexFormat noUvFormat() {
        return new VertexFormat()
                .addElement(DefaultVertexFormats.POSITION_3F)
                .addElement(DefaultVertexFormats.COLOR_4UB)
                .addElement(DefaultVertexFormats.NORMAL_3B)
                .addElement(DefaultVertexFormats.PADDING_1B);
    }

    private static BakedQuad noUvQuad(TextureAtlasSprite sprite) {
        int[] data = new int[20];
        for (int c = 0; c < 4; c++) {
            int base = c * 5;
            data[base] = Float.floatToRawIntBits(POSITIONS[c][0]);
            data[base + 1] = Float.floatToRawIntBits(POSITIONS[c][1]);
            data[base + 2] = Float.floatToRawIntBits(POSITIONS[c][2]);
            data[base + 3] = -1;
            data[base + 4] = 127 << 8;
        }
        return new BakedQuad(data, -1, EnumFacing.UP, sprite, true, noUvFormat());
    }

    /** An ITEM-format quad with a null sprite and FLOAT UVs on the belt rect. */
    private static BakedQuad floatUvBeltQuad() {
        TextureAtlasSprite belt = beltSprite();
        float[][] uv = beltCorners(belt);
        int[] data = new int[28];
        for (int c = 0; c < 4; c++) {
            int base = c * 7;
            data[base] = Float.floatToRawIntBits(POSITIONS[c][0]);
            data[base + 1] = Float.floatToRawIntBits(POSITIONS[c][1]);
            data[base + 2] = Float.floatToRawIntBits(POSITIONS[c][2]);
            data[base + 3] = -1;
            data[base + 4] = Float.floatToRawIntBits(uv[c][0]);
            data[base + 5] = Float.floatToRawIntBits(uv[c][1]);
            data[base + 6] = 127 << 8;
        }
        return new BakedQuad(data, -1, EnumFacing.UP, null, true, DefaultVertexFormats.ITEM);
    }

    /** The pool lists of one append, with the sprite index on a 1024 atlas. */
    private static final class Pool {
        final AtlasSpriteIndex sprites = new AtlasSpriteIndex();
        final FloatArrayList positions = new FloatArrayList();
        final IntArrayList meta = new IntArrayList();
        final IntArrayList uvs = new IntArrayList();
        final FloatArrayList atlasUvs = new FloatArrayList();
        final IntArrayList needsCorrection = new IntArrayList();
        final ByteArrayList cullFaces = new ByteArrayList();

        Pool() {
            sprites.setAtlasSize(1024, 1024);
        }

        boolean append(BakedQuad quad) {
            return ForgeBlockFaceData.appendQuad(positions, meta, uvs, atlasUvs,
                    needsCorrection, sprites, quad, cullFaces, -1);
        }
    }

    @Test
    void shortEncodedUv0IsReadBackAsAtlasUvs() {
        TextureAtlasSprite belt = beltSprite();
        float[][] uv = beltCorners(belt);
        float[] out = new float[8];
        assertTrue(ForgeBlockFaceData.extractAtlasUvs(shortUvBeltQuad(null), out));
        for (int c = 0; c < 4; c++) {
            // SHORT quantisation: one step is 1/32767, far below the tolerance.
            assertEquals(uv[c][0], out[c * 2], 1e-3f);
            assertEquals(uv[c][1], out[c * 2 + 1], 1e-3f);
        }
    }

    @Test
    void beltQuadWithShortUv0EntersTheCorrectionAndIsRescued() {
        Pool pool = new Pool();
        TextureAtlasSprite belt = beltSprite();
        assertTrue(pool.append(shortUvBeltQuad(null)));
        assertEquals(0, pool.meta.get(0));
        assertEquals(List.of(0), pool.needsCorrection);
        ForgeBlockFaceData.resetRescueCensus();
        ForgeBlockFaceData.correctMisdeclaredSprites(pool.sprites, pool.meta, pool.uvs,
                pool.atlasUvs, pool.needsCorrection, (u, v) -> belt);
        assertEquals(pool.sprites.indexFor(belt), pool.meta.get(0));
        // candidates, noFiniteUv, registered, fallbackUnavailable, fallbackRejected, rescued
        assertArrayEquals(new int[]{1, 0, 0, 0, 0, 1},
                ForgeBlockFaceData.rescueCensusSnapshot());
    }

    @Test
    void quadWithNoUvElementAndNoSpriteIsCountedNotSilent() {
        Pool pool = new Pool();
        assertTrue(pool.append(noUvQuad(null)));
        assertEquals(0, pool.meta.get(0));
        assertEquals(List.of(0), pool.needsCorrection);
        ForgeBlockFaceData.resetRescueCensus();
        ForgeBlockFaceData.correctMisdeclaredSprites(pool.sprites, pool.meta, pool.uvs,
                pool.atlasUvs, pool.needsCorrection,
                (u, v) -> {
                    throw new AssertionError("a centroid-less candidate consults no source");
                });
        assertEquals(0, pool.meta.get(0));
        assertArrayEquals(new int[]{1, 1, 0, 0, 0, 0},
                ForgeBlockFaceData.rescueCensusSnapshot());
    }

    @Test
    void quadWithNoUvElementAndAUsableSpriteStaysOutOfTheCorrection() {
        Pool pool = new Pool();
        TextureAtlasSprite stone = stoneSprite();
        assertTrue(pool.append(noUvQuad(stone)));
        assertEquals(pool.sprites.indexFor(stone), pool.meta.get(0));
        assertTrue(pool.needsCorrection.isEmpty());
    }

    /**
     * The R-354 accumulator identity pin: the pool lists are primitive buffers
     * (fastutil), and what an append stores - and what the build's copy stage reads
     * back through {@code toFloatArray()} / {@code toByteArray()} - is value-for-value
     * what the boxed lists held, in the same order. The finished tables are built
     * from exactly these arrays, so this pins the table identity across the
     * primitive conversion.
     */
    @Test
    void appendedValuesLandInThePrimitivePoolVerbatim() {
        TextureAtlasSprite belt = beltSprite();
        Pool pool = new Pool();
        assertTrue(pool.append(floatUvBeltQuad()));
        assertEquals(12, pool.positions.size());
        assertArrayEquals(new float[]{0, 1, 0, 0, 1, 1, 1, 1, 1, 1, 1, 0},
                pool.positions.toFloatArray(), 0.0f);
        assertEquals(8, pool.atlasUvs.size());
        assertArrayEquals(new float[]{belt.getMinU(), belt.getMinV(),
                        belt.getMinU(), belt.getMaxV(),
                        belt.getMaxU(), belt.getMaxV(),
                        belt.getMaxU(), belt.getMinV()},
                pool.atlasUvs.toFloatArray(), 0.0f);
        assertEquals(4, pool.meta.size());
        assertEquals(-1, pool.meta.getInt(2));
        assertEquals(4, pool.uvs.size());
        assertArrayEquals(new byte[]{-1}, pool.cullFaces.toByteArray());
    }

    @Test
    void floatUv0ReadingIsUnchanged() {
        TextureAtlasSprite belt = beltSprite();
        float[][] uv = beltCorners(belt);
        BakedQuad quad = floatUvBeltQuad();
        float[] out = new float[8];
        assertTrue(ForgeBlockFaceData.extractAtlasUvs(quad, out));
        for (int c = 0; c < 4; c++) {
            assertEquals(uv[c][0], out[c * 2]);
            assertEquals(uv[c][1], out[c * 2 + 1]);
        }
        Pool pool = new Pool();
        assertTrue(pool.append(quad));
        assertEquals(List.of(0), pool.needsCorrection);
    }
}
