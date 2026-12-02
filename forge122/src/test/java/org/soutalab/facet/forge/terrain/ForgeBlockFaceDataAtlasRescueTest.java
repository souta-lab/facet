package org.soutalab.facet.forge.terrain;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.junit.jupiter.api.Test;

import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * The contract of the face-table correction's atlas-wide second chance (IE belt,
 * 2026-11-30): the sprite index only learns sprites some quad declared, so a sprite
 * no quad references - IE's conveyor belt sprite, whose baked quads carry a null
 * sprite - is invisible to {@link AtlasSpriteIndex#spriteContaining} and its quads
 * kept the unknown index 0. The fallback asks the texture map's UV index for the
 * allocation owner of the centroid and accepts it only when the candidate's own UV
 * rectangle contains the centroid ({@link ForgeBlockFaceData#verifiedAtlasCandidate}).
 */
class ForgeBlockFaceDataAtlasRescueTest {

    /** A sprite of the given pixel size at the given pixel origin of a 1024x1024 atlas. */
    private static TextureAtlasSprite sprite(String name, int originX, int originY,
                                             int width, int height) {
        TextureAtlasSprite sprite = new TextureAtlasSprite(name) {
        };
        sprite.setIconWidth(width);
        sprite.setIconHeight(height);
        sprite.initSprite(1024, 1024, originX, originY, false);
        return sprite;
    }

    /** The belt sprite's shape: one 16x16 frame at pixel origin (256, 512). */
    private static TextureAtlasSprite beltSprite() {
        return sprite("immersiveengineering:blocks/conveyor", 256, 512, 16, 16);
    }

    @Test
    void candidateWhoseUvRectangleContainsTheCentroidIsAccepted() {
        TextureAtlasSprite belt = beltSprite();
        // The centre of the belt sprite's frame: (264, 520) of 1024.
        assertSame(belt, ForgeBlockFaceData.verifiedAtlasCandidate(
                belt, 264.0f / 1024.0f, 520.0f / 1024.0f));
    }

    @Test
    void candidateOnTheRectangleEdgeIsAccepted() {
        TextureAtlasSprite belt = beltSprite();
        // Inclusive bounds, the same rule spriteContaining applies: the max corner counts.
        assertSame(belt, ForgeBlockFaceData.verifiedAtlasCandidate(
                belt, 272.0f / 1024.0f, 528.0f / 1024.0f));
    }

    @Test
    void centroidBelowTheFirstFrameIsRejected() {
        TextureAtlasSprite belt = beltSprite();
        // The belt allocation is a 16x256 strip; its UV rectangle is frame zero only.
        // A centroid at frame three's centre - (264, 568) - is inside the allocation
        // the UV index searched but outside the UV rectangle, and must not be
        // re-based onto frame zero.
        assertNull(ForgeBlockFaceData.verifiedAtlasCandidate(
                belt, 264.0f / 1024.0f, 568.0f / 1024.0f));
    }

    @Test
    void degenerateCandidateIsRejected() {
        TextureAtlasSprite flat = sprite("minecraft:blocks/flat", 256, 512, 0, 16);
        assertNull(ForgeBlockFaceData.verifiedAtlasCandidate(
                flat, 256.0f / 1024.0f, 520.0f / 1024.0f));
    }

    @Test
    void nullCandidateIsRejected() {
        assertNull(ForgeBlockFaceData.verifiedAtlasCandidate(
                null, 264.0f / 1024.0f, 520.0f / 1024.0f));
    }

    // ------------------------------------------------------------------
    // The whole correction chain, driven through the injectable candidate
    // source: the acceptance leg showed the fallback never firing in a real
    // run, so each branch split is pinned here and counted in the rescue
    // census the build prints (FACET_BELT_RESCUE_CENSUS).
    // ------------------------------------------------------------------

    /** One pooled quad whose corners are the given sprite's frame corners. */
    private static FloatArrayList atlasUvsOf(TextureAtlasSprite sprite) {
        FloatArrayList atlasUvs = new FloatArrayList();
        atlasUvs.add(sprite.getMinU());
        atlasUvs.add(sprite.getMinV());
        atlasUvs.add(sprite.getMinU());
        atlasUvs.add(sprite.getMaxV());
        atlasUvs.add(sprite.getMaxU());
        atlasUvs.add(sprite.getMaxV());
        atlasUvs.add(sprite.getMaxU());
        atlasUvs.add(sprite.getMinV());
        return atlasUvs;
    }

    /** The pool lists of one quad declared with a null sprite (index 0). */
    private static IntArrayList poolMeta() {
        return new IntArrayList(new int[]{0, 0, -1, 255});
    }

    private static IntArrayList poolUvs() {
        return new IntArrayList(new int[]{0, 0, 0, 0});
    }

    @Test
    void correctionRescuesANullSpriteQuadFromTheAtlasCandidate() {
        AtlasSpriteIndex index = new AtlasSpriteIndex();
        index.setAtlasSize(1024, 1024);
        TextureAtlasSprite belt = beltSprite();
        IntArrayList meta = poolMeta();
        ForgeBlockFaceData.resetRescueCensus();
        ForgeBlockFaceData.correctMisdeclaredSprites(index, meta, poolUvs(),
                atlasUvsOf(belt), new IntArrayList(new int[]{0}), (u, v) -> belt);
        assertEquals(index.indexFor(belt), meta.get(0));
        // candidates, noFiniteUv, registered, fallbackUnavailable, fallbackRejected, rescued
        assertArrayEquals(new int[]{1, 0, 0, 0, 0, 1}, ForgeBlockFaceData.rescueCensusSnapshot());
    }

    @Test
    void correctionKeepsIndexZeroWhenTheAtlasHasNoCandidate() {
        AtlasSpriteIndex index = new AtlasSpriteIndex();
        index.setAtlasSize(1024, 1024);
        TextureAtlasSprite belt = beltSprite();
        IntArrayList meta = poolMeta();
        ForgeBlockFaceData.resetRescueCensus();
        ForgeBlockFaceData.correctMisdeclaredSprites(index, meta, poolUvs(),
                atlasUvsOf(belt), new IntArrayList(new int[]{0}), (u, v) -> null);
        assertEquals(0, meta.get(0));
        assertArrayEquals(new int[]{1, 0, 0, 1, 0, 0}, ForgeBlockFaceData.rescueCensusSnapshot());
    }

    @Test
    void correctionKeepsIndexZeroWhenTheGateRejectsTheCandidate() {
        AtlasSpriteIndex index = new AtlasSpriteIndex();
        index.setAtlasSize(1024, 1024);
        TextureAtlasSprite belt = beltSprite();
        // The quad's corners sit at frame three of the belt strip: inside the
        // allocation the UV index searches, outside the sprite's UV rectangle.
        FloatArrayList atlasUvs = new FloatArrayList();
        float u0 = 256.0f / 1024.0f;
        float u1 = 272.0f / 1024.0f;
        float v0 = (512.0f + 48.0f) / 1024.0f;
        float v1 = (512.0f + 64.0f) / 1024.0f;
        atlasUvs.add(u0);
        atlasUvs.add(v0);
        atlasUvs.add(u0);
        atlasUvs.add(v1);
        atlasUvs.add(u1);
        atlasUvs.add(v1);
        atlasUvs.add(u1);
        atlasUvs.add(v0);
        IntArrayList meta = poolMeta();
        ForgeBlockFaceData.resetRescueCensus();
        ForgeBlockFaceData.correctMisdeclaredSprites(index, meta, poolUvs(),
                atlasUvs, new IntArrayList(new int[]{0}), (u, v) -> belt);
        assertEquals(0, meta.get(0));
        assertArrayEquals(new int[]{1, 0, 0, 0, 1, 0}, ForgeBlockFaceData.rescueCensusSnapshot());
    }

    @Test
    void correctionPrefersARegisteredSpriteAndNeverConsultsTheAtlas() {
        AtlasSpriteIndex index = new AtlasSpriteIndex();
        index.setAtlasSize(1024, 1024);
        TextureAtlasSprite declared = sprite("minecraft:blocks/stone", 256, 512, 16, 16);
        index.indexFor(declared);
        IntArrayList meta = poolMeta();
        ForgeBlockFaceData.resetRescueCensus();
        ForgeBlockFaceData.correctMisdeclaredSprites(index, meta, poolUvs(),
                atlasUvsOf(declared), new IntArrayList(new int[]{0}),
                (u, v) -> {
                    throw new AssertionError("the atlas must not be consulted");
                });
        assertEquals(index.indexFor(declared), meta.get(0));
        assertArrayEquals(new int[]{1, 0, 1, 0, 0, 0}, ForgeBlockFaceData.rescueCensusSnapshot());
    }

    @Test
    void theRegisteredSearchMissesAnUnreferencedSpriteUntilItIsRegistered() {
        AtlasSpriteIndex index = new AtlasSpriteIndex();
        index.setAtlasSize(1024, 1024);
        TextureAtlasSprite declared = sprite("minecraft:blocks/stone", 0, 0, 16, 16);
        TextureAtlasSprite belt = beltSprite();
        index.indexFor(declared);
        float centroidU = 264.0f / 1024.0f;
        float centroidV = 520.0f / 1024.0f;
        // The gap the fallback covers: the belt sprite exists in the atlas but no
        // quad declared it, so the registered search cannot see it.
        assertNull(index.spriteContaining(centroidU, centroidV));
        // The fallback's verified candidate, once registered by the correction,
        // is found by the ordinary search as well.
        assertSame(belt, ForgeBlockFaceData.verifiedAtlasCandidate(belt, centroidU, centroidV));
        index.indexFor(belt);
        assertSame(belt, index.spriteContaining(centroidU, centroidV));
    }
}
