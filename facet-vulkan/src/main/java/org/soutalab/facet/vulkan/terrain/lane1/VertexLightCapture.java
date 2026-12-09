package org.soutalab.facet.vulkan.terrain.lane1;

import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.soutalab.facet.core.FacetDebugFlags;

/**
 * Vertex-stage light-sample capture for q-facet-v040-0909 (the successor
 * instrument to q-facet-v040-0906's DrawSampleAudit): the light map is sampled
 * in the VERTEX stage ({@code textureLod(lightMap, lightUv, 0.0)} folded into
 * fragColor), and q-0906 proved the descriptor, the mirror view/generation and
 * the device content all clean while the presented terrain stays black
 * (blackFraction 0.8159). What nobody had measured is the sample itself.
 *
 * <p>When armed through the consolidated probes switch
 * ({@code -Dfacet.debug.probes=facet.debug.vertexLightCapture}), the terrain
 * vertex stages write, per vertex, into a storage buffer keyed by
 * {@code gl_VertexIndex & (CAPACITY-1)}: the lightUv they sampled at (packed
 * as two float bits words are NOT used - the entry is
 * {@code (packedLightUv, packedSampledTexel, vertexIndex, stream)} where
 * packedLightUv packs the 6-bit light fields the shader derived:
 * {@code blockLight | skyLight << 6} scaled back from the sampled coordinate,
 * packedSampledTexel is {@code packUnorm4x8} of the value
 * {@code textureLod} actually returned, and stream is 1 (axis) or 2
 * (general)). The drain aggregates by (lightUv, texel): a texel of zero for
 * live lightUv values pins the sampler/binding at draw time; live texels with
 * a black presentation move the seat downstream of the vertex fold.
 * Diagnostic-only; when off, no variant machinery exists.
 */
public final class VertexLightCapture {

    public static final String PROBE = "facet.debug.vertexLightCapture";
    /** Entries in the capture buffer (power of two; the shader masks with it). */
    public static final int CAPACITY = 1 << 18;
    public static final int ENTRY_BYTES = 16;
    public static final long BUFFER_BYTES = (long) CAPACITY * ENTRY_BYTES;
    public static final int CAPTURE_BINDING = 12; // 11 is LIGHT_LUT_BINDING on current main (C3-LUT); renumbered in the q-1030 semantic port
    public static final int STREAM_AXIS = 1;
    public static final int STREAM_GENERAL = 2;

    private static final int TOP_AGGREGATES = 32;

    private static final boolean ARMED = FacetDebugFlags.probeBool(PROBE);

    private VertexLightCapture() {
    }

    public static boolean armed() {
        return ARMED;
    }

    /** Packs a lightUv coordinate pair (each in [0,1]) into 16 bits per axis. */
    public static int packLightUv(float u, float v) {
        int pu = Math.round(Math.max(0.0f, Math.min(1.0f, u)) * 65535.0f);
        int pv = Math.round(Math.max(0.0f, Math.min(1.0f, v)) * 65535.0f);
        return pu | (pv << 16);
    }

    public static float lightU(int packed) {
        return (packed & 0xFFFF) / 65535.0f;
    }

    public static float lightV(int packed) {
        return ((packed >>> 16) & 0xFFFF) / 65535.0f;
    }

    /** Aggregates one capture buffer into the drain's lines. Unwritten entries (stream 0) are skipped. */
    public static List<String> aggregate(IntBuffer entries) {
        Map<Long, long[]> aggregates = new HashMap<>();
        long captured = 0L;
        long zeroTexel = 0L;
        int total = entries.remaining() / 4;
        int base = entries.position();
        for (int i = 0; i < total; i++) {
            int stream = entries.get(base + i * 4 + 3);
            if (stream == 0) {
                continue;
            }
            int packedUv = entries.get(base + i * 4);
            int packedTexel = entries.get(base + i * 4 + 1);
            long key = ((long) packedUv & 0xFFFFFFFFL) | ((long) packedTexel << 32);
            long[] agg = aggregates.computeIfAbsent(key, ignored -> new long[2]);
            agg[0]++;
            agg[1] |= 1L << stream;
            captured++;
            if ((packedTexel & 0x00FFFFFF) == 0) {
                zeroTexel++;
            }
        }
        List<Map.Entry<Long, long[]>> sorted = new ArrayList<>(aggregates.entrySet());
        sorted.sort((a, b) -> {
            int byCount = Long.compare(b.getValue()[0], a.getValue()[0]);
            return byCount != 0 ? byCount : Long.compare(a.getKey(), b.getKey());
        });
        List<String> lines = new ArrayList<>();
        lines.add("FACET_VERTEX_LIGHT captured=" + captured
                + " distinct=" + aggregates.size()
                + " zeroTexel=" + zeroTexel
                + " capacity=" + CAPACITY);
        int shown = Math.min(sorted.size(), TOP_AGGREGATES);
        for (int i = 0; i < shown; i++) {
            Map.Entry<Long, long[]> entry = sorted.get(i);
            int packedUv = (int) (entry.getKey() & 0xFFFFFFFFL);
            int packedTexel = (int) (entry.getKey() >>> 32);
            lines.add(String.format(Locale.ROOT,
                    "FACET_VERTEX_LIGHT_AGG lightUv=(%.4f,%.4f) texel=%s count=%d streams=%s",
                    lightU(packedUv), lightV(packedUv),
                    SampledTexelCapture.texelHex(packedTexel), entry.getValue()[0],
                    (entry.getValue()[1] & (1L << STREAM_AXIS)) != 0
                            ? ((entry.getValue()[1] & (1L << STREAM_GENERAL)) != 0 ? "axis+general" : "axis")
                            : "general"));
        }
        return lines;
    }
}
