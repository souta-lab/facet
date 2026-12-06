package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.geometry.GeneralQuad;
import org.soutalab.facet.core.geometry.PackedAxisQuad;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the boundary specification of {@link TerrainSectionStore#hasChangeWithin}
 * (S-4 shadow map reuse): the change ring records every upload/removal with the
 * store generation at which it happened, and the query answers whether any change
 * strictly after {@code sinceGeneration} has a bounding sphere intersecting the
 * query sphere. The conservative fallbacks are part of the contract: a generation
 * window larger than the ring (256 entries), or a {@code sinceGeneration} ahead of
 * the store, must answer {@code true} rather than risk a missed shadow update.
 */
class TerrainSectionStoreHasChangeWithinTest {

    /** Mirrors TerrainSectionStore's SECTION_HALF_DIAGONAL (8 * sqrt(3)). */
    private static final double HALF_DIAGONAL = 8.0 * Math.sqrt(3.0);

    private TerrainSectionStore newStore() {
        return new TerrainSectionStore(new HostSlabSpace(1 << 20), new HostSlabSpace(1 << 20),
                new HostSlabSpace(1 << 16));
    }

    private static PackedAxisQuad quad(int x) {
        return PackedAxisQuad.of(x, 0, 0, 1, false, 1, 1, 3, 0, 0, 15, 15, 255, 0, 0, 0, 0);
    }

    private static SectionGeometry geometry() {
        float[] positions = new float[12];
        return new SectionGeometry(List.of(quad(0)), List.of(), List.of(),
                List.of(new GeneralQuad(positions, 1, 0, 0, 0)), List.of(), List.of(),
                new short[0]);
    }

    private static void upload(TerrainSectionStore store, int sectionX, int sectionY, int sectionZ) {
        store.upload(sectionX, sectionY, sectionZ, geometry(), 1L);
    }

    @Test
    void sameGenerationIsAlwaysFalse() {
        TerrainSectionStore store = newStore();
        long gen = store.generation();
        assertFalse(store.hasChangeWithin(gen, 8, 8, 8, 1000),
                "no residency change yet: generation identical");
        upload(store, 0, 0, 0);
        assertFalse(store.hasChangeWithin(store.generation(), 8, 8, 8, 1000),
                "querying at the current generation excludes every recorded change");
    }

    @Test
    void changeAtCameraIsWithinZeroRadius() {
        TerrainSectionStore store = newStore();
        long before = store.generation();
        upload(store, 0, 0, 0); // centre (8, 8, 8)
        assertTrue(store.hasChangeWithin(before, 8, 8, 8, 0),
                "distance 0 is within radius 0 + section half-diagonal");
    }

    @Test
    void distantChangeIsOutsideSmallRadius() {
        TerrainSectionStore store = newStore();
        long before = store.generation();
        upload(store, 100, 0, 0); // centre (1608, 8, 8)
        assertFalse(store.hasChangeWithin(before, 8, 8, 8, 16),
                "1600 blocks away is far outside radius 16 + half-diagonal");
    }

    @Test
    void sectionBoundingSphereExtendsTheRadiusByHalfDiagonal() {
        TerrainSectionStore store = newStore();
        long before = store.generation();
        upload(store, 2, 0, 0); // centre (40, 8, 8): 32 blocks from the camera point
        assertTrue(store.hasChangeWithin(before, 8, 8, 8, 32 - HALF_DIAGONAL + 0.5),
                "centre distance 32 <= limit (radius + half-diagonal ~32.5)");
        assertFalse(store.hasChangeWithin(before, 8, 8, 8, 32 - HALF_DIAGONAL - 0.5),
                "centre distance 32 > limit (radius + half-diagonal ~31.5)");
    }

    @Test
    void negativeRadiusIsClampedToZero() {
        TerrainSectionStore store = newStore();
        long before = store.generation();
        upload(store, 0, 0, 0); // centre (8, 8, 8)
        assertTrue(store.hasChangeWithin(before, 8, 8, 8, -5),
                "clamped radius 0 still reaches the section centre itself");
        assertFalse(store.hasChangeWithin(before, 8 + 20, 8, 8, -5),
                "20 blocks from the centre exceeds the clamped limit (half-diagonal only)");
    }

    @Test
    void changesAtOrBeforeSinceGenerationAreIgnored() {
        TerrainSectionStore store = newStore();
        upload(store, 0, 0, 0);
        long afterNear = store.generation();
        upload(store, 500, 0, 0); // only change strictly after afterNear, and far away
        assertFalse(store.hasChangeWithin(afterNear, 8, 8, 8, 100),
                "the near change happened at sinceGeneration, not strictly after it");
    }

    @Test
    void removalCountsAsAChange() {
        TerrainSectionStore store = newStore();
        upload(store, 0, 0, 0);
        long afterUpload = store.generation();
        assertTrue(store.remove(0, 0, 0, 2L));
        assertTrue(store.hasChangeWithin(afterUpload, 8, 8, 8, 0),
                "a removal is recorded in the change ring like an upload");
    }

    @Test
    void exactlyRingSizeChangesAreStillScannedExactly() {
        TerrainSectionStore store = newStore();
        long before = store.generation();
        for (int i = 0; i < 256; i++) {
            upload(store, 1000 + i, 0, 0);
        }
        assertFalse(store.hasChangeWithin(before, 8, 8, 8, 16),
                "delta == CHANGE_RING_SIZE (256) is scanned, and every change is far away");
    }

    @Test
    void moreThanRingSizeChangesAreConservativelyTrue() {
        TerrainSectionStore store = newStore();
        long before = store.generation();
        for (int i = 0; i < 257; i++) {
            upload(store, 1000 + i, 0, 0);
        }
        assertTrue(store.hasChangeWithin(before, 8, 8, 8, 16),
                "delta > CHANGE_RING_SIZE (256): the oldest change may be overwritten, answer true");
    }

    @Test
    void futureSinceGenerationIsConservativelyTrue() {
        TerrainSectionStore store = newStore();
        upload(store, 0, 0, 0);
        assertTrue(store.hasChangeWithin(store.generation() + 1, 8, 8, 8, 0),
                "negative delta (sinceGeneration ahead of the store) answers true");
    }
}
