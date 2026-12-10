package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.Lane2CaptureLedger;
import org.soutalab.facet.core.shader.PackSkyWeatherDirectives;
import org.soutalab.facet.core.shader.PackVertexRepack;
import org.soutalab.facet.shader.shaderpack.ParticleRenderingSettings;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for Track 2 PackLane2Windows optimizations:
 * <ul>
 *   <li>Cross-pass (Shadow -&gt; Main) staged vertex cache: reuse on identical
 *       attribute lists (reference or structural equality), miss on differing
 *       attributes, capacity growth, and frame-boundary invalidation on bind/unbind.</li>
 *   <li>Single-pass lazy window bucketing: exact equivalence to per-window
 *       linear scans across all input kinds, shadow-only inputs, and
 *       {@code particles.ordering=before} vs {@code mixed}.</li>
 * </ul>
 */
class PackLane2PerfOptTest {

    private static final PackVertexRepack.Attribute POS =
            new PackVertexRepack.Attribute("iris_Vertex", 4, PackVertexRepack.Scalar.FLOAT, 0);
    private static final PackVertexRepack.Attribute COL =
            new PackVertexRepack.Attribute("iris_Color", 4, PackVertexRepack.Scalar.FLOAT, 1);
    private static final PackVertexRepack.Attribute UV0 =
            new PackVertexRepack.Attribute("iris_MultiTexCoord0", 4, PackVertexRepack.Scalar.FLOAT, 2);
    private static final PackVertexRepack.Attribute NORMAL =
            new PackVertexRepack.Attribute("iris_Normal", 3, PackVertexRepack.Scalar.FLOAT, 4);

    private static Lane2CaptureSession.Payload dummyPayload() {
        return new Lane2CaptureSession.Payload(
                new byte[28 * 4], 4, PackVertexRepack.GL_QUADS,
                new float[16], new float[16], 0L, 0L, 0,
                PackVertexRepack.DrawConstants.NONE, false, -1);
    }

    @Test
    void stagedVertexCacheReusesOnSameAttributesAndMissesOnDifferentAttributes() {
        PackLane2Windows windows = new PackLane2Windows(new Lane2CaptureSession(1L));
        List<PackVertexRepack.Attribute> shadowAttrs = List.of(POS, COL, UV0);
        List<PackVertexRepack.Attribute> sameContentAttrs = new ArrayList<>(List.of(POS, COL, UV0));
        List<PackVertexRepack.Attribute> mainExtraAttrs = List.of(POS, COL, UV0, NORMAL);

        // Before caching: miss.
        assertEquals(-1, windows.findCachedStagedVertexIndex(7L, shadowAttrs));

        // Cache staged vertex lease from shadow pass.
        windows.cacheStagedVertices(7L, shadowAttrs, 0xCAFEBABEL, 4096L, 24);

        // Same reference -> hit with identical (buffer, offset, vertexCount).
        int hitRef = windows.findCachedStagedVertexIndex(7L, shadowAttrs);
        assertTrue(hitRef >= 0);
        assertEquals(0xCAFEBABEL, windows.cachedStagedBuffer(hitRef));
        assertEquals(4096L, windows.cachedStagedOffset(hitRef));
        assertEquals(24, windows.cachedStagedVertexCount(hitRef));

        // Different list instance with equal attributes -> hit.
        int hitEq = windows.findCachedStagedVertexIndex(7L, sameContentAttrs);
        assertEquals(hitRef, hitEq);

        // Different attribute list -> miss (forces normal repack).
        assertEquals(-1, windows.findCachedStagedVertexIndex(7L, mainExtraAttrs));

        // Different input id -> miss.
        assertEquals(-1, windows.findCachedStagedVertexIndex(8L, shadowAttrs));

        // Large input id beyond initial capacity grows cleanly.
        windows.cacheStagedVertices(2050L, shadowAttrs, 0x1234L, 8192L, 36);
        int hitLarge = windows.findCachedStagedVertexIndex(2050L, shadowAttrs);
        assertTrue(hitLarge >= 0);
        assertEquals(0x1234L, windows.cachedStagedBuffer(hitLarge));
        assertEquals(8192L, windows.cachedStagedOffset(hitLarge));
        assertEquals(36, windows.cachedStagedVertexCount(hitLarge));

        // bind() clears cache at frame boundary.
        windows.bind(null, 0, null, true, true, -1.0f);
        assertEquals(-1, windows.findCachedStagedVertexIndex(7L, shadowAttrs));
        assertEquals(-1, windows.findCachedStagedVertexIndex(2050L, shadowAttrs));

        // Cache again and verify unbind() clears it too.
        windows.cacheStagedVertices(7L, shadowAttrs, 0xBEEFL, 128L, 6);
        assertTrue(windows.findCachedStagedVertexIndex(7L, shadowAttrs) >= 0);
        windows.unbind();
        assertEquals(-1, windows.findCachedStagedVertexIndex(7L, shadowAttrs));
    }

    @Test
    void singlePassBucketingMatchesLegacyWindowPredicatesForMixedAndBeforeOrdering() {
        Lane2CaptureSession session = new Lane2CaptureSession(42L);
        long skyId = session.capture(Lane2CaptureLedger.InputKind.SKY, false, true, 0, true,
                Lane2CaptureLedger.SkySubStage.SUN, dummyPayload());
        long opaqueEntityId = session.capture(Lane2CaptureLedger.InputKind.ENTITY, false, true, 0, true,
                Lane2CaptureLedger.SkySubStage.NONE, dummyPayload());
        long transEntityId = session.capture(Lane2CaptureLedger.InputKind.ENTITY, true, true, 0, true,
                Lane2CaptureLedger.SkySubStage.NONE, dummyPayload());
        long particleId = session.capture(Lane2CaptureLedger.InputKind.PARTICLE, true, true, 0, true,
                Lane2CaptureLedger.SkySubStage.NONE, dummyPayload());
        long opaqueTesrId = session.capture(Lane2CaptureLedger.InputKind.TESR, false, true, 0, true,
                Lane2CaptureLedger.SkySubStage.NONE, dummyPayload());
        long cloudId = session.capture(Lane2CaptureLedger.InputKind.CLOUD, true, false, 0, false,
                Lane2CaptureLedger.SkySubStage.NONE, dummyPayload());
        long weatherId = session.capture(Lane2CaptureLedger.InputKind.WEATHER, true, true, 0, true,
                Lane2CaptureLedger.SkySubStage.NONE, dummyPayload());
        long handId = session.capture(Lane2CaptureLedger.InputKind.HAND, false, true, 0, true,
                Lane2CaptureLedger.SkySubStage.NONE, dummyPayload());
        session.beginShadowSupplySweep();
        long shadowOnlyTesrId = session.capture(Lane2CaptureLedger.InputKind.TESR, false, true, 0, true,
                Lane2CaptureLedger.SkySubStage.NONE, dummyPayload());
        session.endShadowSupplySweep();
        session.seal();

        PackLane2Windows windows = new PackLane2Windows(session);

        // Default ordering (MIXED): particles stay in tail, not in entities.
        windows.bind(null, 0, null, true, true, false, -1.0f, false,
                ParticleRenderingSettings.MIXED, PackSkyWeatherDirectives.DEFAULTS, 0.0f);
        assertEquals(List.of(opaqueEntityId, opaqueTesrId, shadowOnlyTesrId),
                idsOf(windows.shadowOpaqueBucket()));
        assertEquals(List.of(transEntityId),
                idsOf(windows.shadowTranslucentBucket()));
        assertEquals(List.of(skyId),
                idsOf(windows.skyBucket()));
        assertEquals(List.of(opaqueEntityId, opaqueTesrId),
                idsOf(windows.entitiesBucket()));
        assertEquals(List.of(transEntityId, particleId, cloudId, weatherId),
                idsOf(windows.tailBucket()));
        assertEquals(List.of(handId),
                idsOf(windows.handBucket()));

        // particles.ordering == BEFORE: particle moves into entities in capture order,
        // and leaves tail with no overlap and no gap.
        windows.bind(null, 0, null, true, true, false, -1.0f, false,
                ParticleRenderingSettings.BEFORE, PackSkyWeatherDirectives.DEFAULTS, 0.0f);
        assertEquals(List.of(opaqueEntityId, particleId, opaqueTesrId),
                idsOf(windows.entitiesBucket()));
        assertEquals(List.of(transEntityId, cloudId, weatherId),
                idsOf(windows.tailBucket()));
        assertEquals(List.of(opaqueEntityId, opaqueTesrId, shadowOnlyTesrId),
                idsOf(windows.shadowOpaqueBucket()));
        assertEquals(List.of(transEntityId),
                idsOf(windows.shadowTranslucentBucket()));
        assertEquals(List.of(skyId),
                idsOf(windows.skyBucket()));
        assertEquals(List.of(handId),
                idsOf(windows.handBucket()));
    }

    private static List<Long> idsOf(List<Lane2CaptureLedger.Input> list) {
        List<Long> ids = new ArrayList<>(list.size());
        for (Lane2CaptureLedger.Input input : list) {
            ids.add(input.id());
        }
        return ids;
    }
}
