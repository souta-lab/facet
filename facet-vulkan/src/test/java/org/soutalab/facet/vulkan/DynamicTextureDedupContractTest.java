package org.soutalab.facet.vulkan;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DynamicTextureDedupContractTest {

    @Test
    void dedupesBitIdenticalSmallDynamicTexturesAndRejectsAnyChangeOrInvalidation() {
        Int2ObjectOpenHashMap<Lane2ImmediateRecorder.CachedDynamicPixels> cache =
                new Int2ObjectOpenHashMap<>();
        int glId = 17;
        int[] lightmap = new int[16 * 16];
        for (int i = 0; i < lightmap.length; i++) {
            lightmap[i] = 0xFF000000 | (i * 0x010101);
        }

        // First upload misses, then records at entryVersion=5.
        assertFalse(Lane2ImmediateRecorder.isDynamicTextureDedupHit(cache, glId, lightmap, 16, 16, false, 5));
        Lane2ImmediateRecorder.recordDynamicTexturePixels(cache, glId, lightmap, 16, 16, 5);

        // Identical pixels + same live entry version -> hit.
        assertTrue(Lane2ImmediateRecorder.isDynamicTextureDedupHit(cache, glId, lightmap, 16, 16, false, 5));

        // Mutating the caller's int[] in place (as Minecraft's DynamicTexture does) must NOT alias the cache!
        lightmap[255] ^= 1;
        assertFalse(Lane2ImmediateRecorder.isDynamicTextureDedupHit(cache, glId, lightmap, 16, 16, false, 5));

        // Restoring the bit hits again.
        lightmap[255] ^= 1;
        assertTrue(Lane2ImmediateRecorder.isDynamicTextureDedupHit(cache, glId, lightmap, 16, 16, false, 5));

        // Any external overwrite / stale / forgotten mirror changes or invalidates entryVersion -> miss.
        assertFalse(Lane2ImmediateRecorder.isDynamicTextureDedupHit(cache, glId, lightmap, 16, 16, false, 6));
        assertFalse(Lane2ImmediateRecorder.isDynamicTextureDedupHit(cache, glId, lightmap, 16, 16, false, -1));

        // Dimension change -> miss.
        int[] resized = new int[32 * 8];
        System.arraycopy(lightmap, 0, resized, 0, lightmap.length);
        assertFalse(Lane2ImmediateRecorder.isDynamicTextureDedupHit(cache, glId, resized, 32, 8, false, 5));

        // Splash upload must bypass dedupe and evict cache.
        assertFalse(Lane2ImmediateRecorder.isDynamicTextureDedupHit(cache, glId, lightmap, 16, 16, true, 5));
        assertFalse(Lane2ImmediateRecorder.isDynamicTextureDedupHit(cache, glId, lightmap, 16, 16, false, 5));

        // Textures larger than 64x64 are never cached.
        int[] large = new int[128 * 128];
        Lane2ImmediateRecorder.recordDynamicTexturePixels(cache, 18, large, 128, 128, 9);
        assertFalse(Lane2ImmediateRecorder.isDynamicTextureDedupHit(cache, 18, large, 128, 128, false, 9));
    }
}
