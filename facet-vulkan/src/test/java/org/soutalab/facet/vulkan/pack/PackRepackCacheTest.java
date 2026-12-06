/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.PackVertexRepack;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PackRepackCacheTest {

    private static List<PackVertexRepack.Attribute> cloudsAttrs() {
        return List.of(
                new PackVertexRepack.Attribute("iris_Vertex", 3, PackVertexRepack.Scalar.FLOAT, 0),
                new PackVertexRepack.Attribute("iris_Color", 4, PackVertexRepack.Scalar.FLOAT, 1),
                new PackVertexRepack.Attribute("iris_MultiTexCoord0", 2, PackVertexRepack.Scalar.FLOAT, 2),
                new PackVertexRepack.Attribute("iris_Normal", 3, PackVertexRepack.Scalar.FLOAT, 4),
                new PackVertexRepack.Attribute("mc_midTexCoord", 2, PackVertexRepack.Scalar.FLOAT, 5),
                new PackVertexRepack.Attribute("at_tangent", 4, PackVertexRepack.Scalar.FLOAT, 13)
        );
    }

    @Test
    void intraFrameHitDeduplicatesIdenticalDrawsAndClearsNextFrame() {
        try (PackRepackCache cache = new PackRepackCache(null, null, 2)) {
            byte[] src1 = new byte[28 * 120];
            for (int i = 0; i < src1.length; i++) src1[i] = (byte) (i * 31 + 7);
            byte[] src2 = src1.clone();
            var attrs = cloudsAttrs();
            var c = new PackVertexRepack.DrawConstants(new float[]{1, 1, 1, 1}, null, new float[]{240, 240});

            cache.beginFrame();
            var k1 = cache.buildKey(src1, 8, PackVertexRepack.GL_QUADS, -1, c, attrs);
            assertNull(cache.lookup(k1));
            cache.recordIntraFrame(k1, 0x1000L, 64L, 180);

            var k2 = cache.buildKey(src2, 8, PackVertexRepack.GL_QUADS, -1, c, attrs);
            var hit = cache.lookup(k2);
            assertNotNull(hit);
            assertEquals(0x1000L, hit.buffer());
            assertEquals(64L, hit.offset());
            assertEquals(180, hit.vertexCount());
            assertFalse(hit.persistent());
            assertEquals(1L, cache.intraFrameHits());

            // Next frame resets intra-frame cache.
            cache.beginFrame();
            assertNull(cache.lookup(k2));
        }
    }

    @Test
    void singleBitDifferenceOutsideSampledRegionsNeverFalseHits() {
        try (PackRepackCache cache = new PackRepackCache(null, null, 2)) {
            byte[] src1 = new byte[4096];
            for (int i = 0; i < src1.length; i++) src1[i] = (byte) (i * 13);
            byte[] src2 = src1.clone();
            // Flip a single bit at index 200 (between head 64B and mid 2048B) -> identical fastHash!
            src2[200] ^= 0x01;
            var attrs = cloudsAttrs();

            cache.beginFrame();
            var k1 = cache.buildKey(src1, 8, PackVertexRepack.GL_QUADS, -1, PackVertexRepack.DrawConstants.NONE, attrs);
            var k2 = cache.buildKey(src2, 8, PackVertexRepack.GL_QUADS, -1, PackVertexRepack.DrawConstants.NONE, attrs);
            assertEquals(k1.fastHash, k2.fastHash, "test requires same fastHash to verify full-byte guard");
            assertNotEquals(k1, k2);

            cache.recordIntraFrame(k1, 0x2000L, 0L, 100);
            assertNull(cache.lookup(k2), "full byte comparison must reject colliding hash");
        }
    }

    @Test
    void metadataDifferencesProduceDistinctKeys() {
        try (PackRepackCache cache = new PackRepackCache(null, null, 2)) {
            byte[] src = new byte[28 * 16];
            var attrs = cloudsAttrs();
            var c1 = new PackVertexRepack.DrawConstants(new float[]{1, 1, 1, 1}, null, new float[]{240, 240});
            var c2 = new PackVertexRepack.DrawConstants(new float[]{0.5f, 1, 1, 1}, null, new float[]{240, 240});

            cache.beginFrame();
            var kBase = cache.buildKey(src, 8, PackVertexRepack.GL_QUADS, -1, c1, attrs);
            cache.recordIntraFrame(kBase, 0x3000L, 0L, 24);

            assertNull(cache.lookup(cache.buildKey(src, 8, PackVertexRepack.GL_QUADS, 42, c1, attrs)));
            assertNull(cache.lookup(cache.buildKey(src, 8, PackVertexRepack.GL_TRIANGLES, -1, c1, attrs)));
            assertNull(cache.lookup(cache.buildKey(src, 8, PackVertexRepack.GL_QUADS, -1, c2, attrs)));
            assertNull(cache.lookup(cache.buildKey(src, 4, PackVertexRepack.GL_QUADS, -1, c1, attrs)));
            assertNotNull(cache.lookup(cache.buildKey(src.clone(), 8, PackVertexRepack.GL_QUADS, -1, c1, attrs)));
        }
    }

    @Test
    void persistentModeParsingAndPropertyResolutionDefaultsToHostVisible() {
        assertEquals(PackRepackCache.PersistentMode.HOST_VISIBLE, PackRepackCache.PersistentMode.parse(null));
        assertEquals(PackRepackCache.PersistentMode.HOST_VISIBLE, PackRepackCache.PersistentMode.parse(""));
        assertEquals(PackRepackCache.PersistentMode.HOST_VISIBLE, PackRepackCache.PersistentMode.parse("host"));
        assertEquals(PackRepackCache.PersistentMode.HOST_VISIBLE, PackRepackCache.PersistentMode.parse("unknown"));
        assertEquals(PackRepackCache.PersistentMode.DISABLED, PackRepackCache.PersistentMode.parse("off"));
        assertEquals(PackRepackCache.PersistentMode.DISABLED, PackRepackCache.PersistentMode.parse("false"));
        assertEquals(PackRepackCache.PersistentMode.DISABLED, PackRepackCache.PersistentMode.parse("intra_only"));
        assertEquals(PackRepackCache.PersistentMode.DEVICE_LOCAL, PackRepackCache.PersistentMode.parse("device_local"));
        assertEquals(PackRepackCache.PersistentMode.DEVICE_LOCAL, PackRepackCache.PersistentMode.parse("device-local"));
        assertEquals(PackRepackCache.PersistentMode.DEVICE_LOCAL, PackRepackCache.PersistentMode.parse("vram"));

        String prevDirect = System.getProperty(PackRepackCache.PERSISTENT_MODE_PROPERTY);
        String prevProbes = System.getProperty(org.soutalab.facet.core.FacetDebugFlags.PROBES_PROPERTY);
        try {
            System.clearProperty(PackRepackCache.PERSISTENT_MODE_PROPERTY);
            System.clearProperty(org.soutalab.facet.core.FacetDebugFlags.PROBES_PROPERTY);
            assertEquals(PackRepackCache.PersistentMode.HOST_VISIBLE, PackRepackCache.resolvePersistentMode());

            System.setProperty(PackRepackCache.PERSISTENT_MODE_PROPERTY, "off");
            assertEquals(PackRepackCache.PersistentMode.DISABLED, PackRepackCache.resolvePersistentMode());

            System.setProperty(PackRepackCache.PERSISTENT_MODE_PROPERTY, "device_local");
            assertEquals(PackRepackCache.PersistentMode.DEVICE_LOCAL, PackRepackCache.resolvePersistentMode());

            System.clearProperty(PackRepackCache.PERSISTENT_MODE_PROPERTY);
            System.setProperty(org.soutalab.facet.core.FacetDebugFlags.PROBES_PROPERTY,
                    PackRepackCache.PERSISTENT_MODE_PROPERTY + "=device_local");
            assertEquals(PackRepackCache.PersistentMode.DEVICE_LOCAL, PackRepackCache.resolvePersistentMode());
        } finally {
            if (prevDirect == null) {
                System.clearProperty(PackRepackCache.PERSISTENT_MODE_PROPERTY);
            } else {
                System.setProperty(PackRepackCache.PERSISTENT_MODE_PROPERTY, prevDirect);
            }
            if (prevProbes == null) {
                System.clearProperty(org.soutalab.facet.core.FacetDebugFlags.PROBES_PROPERTY);
            } else {
                System.setProperty(org.soutalab.facet.core.FacetDebugFlags.PROBES_PROPERTY, prevProbes);
            }
        }
    }

    @Test
    void disabledPersistentModeKeepsIntraFrameDeduplicationOnly() {
        try (PackRepackCache cache = new PackRepackCache(null, null, 2,
                PackRepackCache.DEFAULT_MIN_PERSISTENT_VERTICES,
                PackRepackCache.DEFAULT_MAX_PERSISTENT_BYTES,
                PackRepackCache.DEFAULT_MAX_PERSISTENT_ENTRIES,
                PackRepackCache.PersistentMode.DISABLED)) {
            assertEquals(PackRepackCache.PersistentMode.DISABLED, cache.persistentMode());
            assertTrue(PackRepackCache.formatModeLine(cache.persistentMode())
                    .contains("FACET_PACK_REPACK_CACHE_MODE mode=off"));

            byte[] src = new byte[28 * 64];
            for (int i = 0; i < src.length; i++) src[i] = (byte) (i * 17 + 3);
            var attrs = cloudsAttrs();

            cache.beginFrame();
            var k1 = cache.buildKey(src, 8, PackVertexRepack.GL_QUADS, -1, PackVertexRepack.DrawConstants.NONE, attrs);
            assertNull(cache.lookup(k1));
            assertNull(cache.storePersistentIfAdmitted(k1, 96, 1024L, null));
            cache.recordIntraFrame(k1, 0x4000L, 128L, 96);

            var hit = cache.lookup(cache.buildKey(src.clone(), 8, PackVertexRepack.GL_QUADS, -1,
                    PackVertexRepack.DrawConstants.NONE, attrs));
            assertNotNull(hit);
            assertFalse(hit.persistent());
            assertEquals(0x4000L, hit.buffer());
            assertEquals(1L, cache.intraFrameHits());

            // Second frame: still never promotes to persistent, and flushPendingUploads is a safe no-op.
            cache.beginFrame();
            cache.flushPendingUploads(null);
            var k2 = cache.buildKey(src.clone(), 8, PackVertexRepack.GL_QUADS, -1,
                    PackVertexRepack.DrawConstants.NONE, attrs);
            assertNull(cache.lookup(k2));
            assertNull(cache.storePersistentIfAdmitted(k2, 96, 1024L, null));
            assertEquals(0L, cache.persistentHits());
            assertEquals(0, cache.pendingUploadCount());
            assertEquals(0L, cache.deviceLocalUploads());
        }
    }
}
