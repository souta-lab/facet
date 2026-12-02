package org.soutalab.facet.vulkan;

import org.lwjgl.system.MemoryUtil;
import org.soutalab.facet.core.DebugProps;

/**
 * R-360 frame-arena census: a one-frame enumeration of every Lane 2 draw,
 * decoding the vertex bytes inside each drawn range and projecting them
 * through the draw's own record matrix against the fragment's signature
 * rectangle.
 * <p>
 * The fragment's issuance universe and the terrain slab are closed by
 * measurement (LEG-R360-CENSUS-2026-12-02, DIAG-R360-TERRAIN-2026-12-02,
 * DIAG-R360-VDATA-2026-12-02), which leaves the vertex stores the immediate
 * path draws from: the frame arena's slot buffers, the frame linear ring the
 * batch segments stage into, and the buffers meshes own. The hypothesis under
 * test is that some draw's range points at a past capture's never-overwritten
 * region of one of those stores, so stale geometry presents every frame under
 * the current transform. This census therefore reads the drawn ranges
 * themselves, at presentation time, the way the GPU will.
 * <p>
 * Lane 2 has exactly four draw seats, and the recorder reports each issued
 * draw to one of this class's {@code note*} methods: the batch segment flush
 * ({@code BatchDrawSink.drawIndexed}, vertices staged in the frame linear
 * ring, indices from the shared quad pattern), the direct twin draw and the
 * particle fallback ({@code VulkanDynamicMesh#bindAndDrawInstanced} over the
 * group's mesh), and the non-quad emitter (vertices re-staged into the batch
 * ring). Every records pipeline computes
 * {@code gl_Position = record.u_ProjectionMatrix * vec4(a_Position, 1)} with
 * the matrix at the head of the draw's record and the model view already
 * baked into the positions (see the {@code immediate_*_records.vert}
 * shaders), so the projection test here is the frame's own: the record's 16
 * floats against the positions decoded from the drawn range, with no camera
 * term. Candidates print against the signature rectangle (pixels
 * x 355..551, y 266..409 at 1280x720; NDC x [-0.4453, -0.1391],
 * y [-0.1361, 0.2611] - DIAG-R360-FRAGMENT-2026-12-02) in an exact zone and a
 * margin-expanded wide zone, and the summary carries the full-viewport hit
 * count as the projection convention's positive control, mirroring
 * {@code VertexDataCensus}.
 * <p>
 * Arming is driven from the terrain frontend's {@code prepareFrame} seat,
 * beside the vertex-data census: the census arms at the first frame id
 * reaching {@code facet.debug.arenaCensusFrame} (default 100) and closes -
 * printing its summary - at the next {@code prepareFrame}. The window
 * between the two is one presented frame's complete Lane 2 draw set,
 * including the previous frame's captures the frame's first pass draws (the
 * batch timing note in {@code Lane2ImmediateRecorder#drawPendingImmediate});
 * the fragment is byte-invariant across thousands of frames, so one
 * steady-state frame is the sample the hypothesis is judged on.
 * <p>
 * Gated by {@code facet.debug.arenaCensus} as a static-final {@link #ENABLED}:
 * each hook is an {@code if (ENABLED)} guard, the census only reads mapped
 * memory and prints, and a census failure is counted, never allowed to
 * disturb the draw it observes. At most {@code facet.debug.arenaCensusMax}
 * lines print (default 4000, draws and candidates sharing the budget); the
 * summary always prints with the suppressed counts.
 */
public final class ArenaCensus {

    public static final boolean ENABLED = DebugProps.bool("facet.debug.arenaCensus");

    private static final long TARGET_FRAME = Math.max(1L,
            org.soutalab.facet.core.FacetDebugFlags.probeInt(
                    "facet.debug.arenaCensusFrame", 100).longValue());

    private static final int MAX_LINES = Math.max(1,
            org.soutalab.facet.core.FacetDebugFlags.probeInt(
                    "facet.debug.arenaCensusMax", 4000).intValue());

    /** Hard ceiling on decoded primitives, so a pathological frame stays bounded. */
    private static final int MAX_PRIMITIVES = 4_000_000;

    /** Signature rectangle in NDC (see class doc for the measured pixel extent). */
    static final double RECT_X0 = -0.4453;
    static final double RECT_X1 = -0.1391;
    static final double RECT_Y0 = -0.1361;
    static final double RECT_Y1 = 0.2611;
    /** Margin for the wide zone: catches a small projection-convention offset. */
    static final double WIDE_MARGIN = 0.18;

    /** Seat ids, in the summary's field order. */
    static final int SEAT_SEGMENT = 0;
    static final int SEAT_DIRECT = 1;
    static final int SEAT_PARTICLE = 2;
    static final int SEAT_NONQUAD = 3;
    private static final String[] SEAT_NAMES = {"segment", "direct", "particle", "nonquad"};

    /** Per-pipeline-key vertex layout of batch-captured groups, stashed at capture time. */
    private static final java.util.Map<Integer, int[]> PIPELINE_LAYOUTS =
            new java.util.HashMap<Integer, int[]>();

    private static boolean fired;
    private static boolean armed;
    private static long armedFrame = -1L;

    private static long draws;
    private static long[] seatDraws = new long[4];
    private static long primitives;
    private static long viewportHits;
    private static long exactHits;
    private static long wideHits;
    private static long behind;
    private static long errors;
    private static int printed;
    private static long suppressed;

    private ArenaCensus() {
    }

    /**
     * Frame boundary, called from the frontend's prepareFrame seat beside the
     * vertex-data census hook: closes the armed frame's census (printing its
     * summary) and arms the census at the first frame id reaching the target.
     */
    public static void beginFrame(long frameId) {
        if (!ENABLED) {
            return;
        }
        if (armed && frameId != armedFrame) {
            finish();
        }
        if (!fired && frameId >= TARGET_FRAME) {
            fired = true;
            armed = true;
            armedFrame = frameId;
            draws = 0L;
            seatDraws = new long[4];
            primitives = 0L;
            viewportHits = 0L;
            exactHits = 0L;
            wideHits = 0L;
            behind = 0L;
            errors = 0L;
            printed = 0;
            suppressed = 0L;
            System.out.println("[Facet] FACET_ARENA_CENSUS_ARM frame=" + frameId);
        }
    }

    /** Whether the census is inside its armed frame (the seats' second guard). */
    public static boolean armed() {
        return armed;
    }

    private static void finish() {
        armed = false;
        System.out.println("[Facet] FACET_ARENA_CENSUS_SUMMARY frame=" + armedFrame
                + " draws=" + draws
                + " drawsSegment=" + seatDraws[SEAT_SEGMENT]
                + " drawsDirect=" + seatDraws[SEAT_DIRECT]
                + " drawsParticle=" + seatDraws[SEAT_PARTICLE]
                + " drawsNonquad=" + seatDraws[SEAT_NONQUAD]
                + " primitives=" + primitives
                + " viewportHits=" + viewportHits
                + " exactHits=" + exactHits
                + " wideHits=" + wideHits
                + " behind=" + behind
                + " errors=" + errors
                + " printed=" + printed
                + " suppressed=" + suppressed);
    }

    /**
     * Stashes the vertex layout (stride, position offset, format id) a batch
     * pipeline key draws with, at the capture that interns the key: segment
     * entries fuse only within one group's captures of one record, so one key
     * carries one layout for the whole frame.
     */
    public static void notePipelineLayout(int pipelineKey, int stride, int positionOffset,
                                          int formatId) {
        PIPELINE_LAYOUTS.put(Integer.valueOf(pipelineKey),
                new int[]{stride, positionOffset, formatId});
    }

    /**
     * One batch segment entry, reported by the segment flush's draw sink as
     * the entry is issued: vertices staged in the frame linear ring at
     * {@code ringBaseAddress}, addressed by the shared quad pattern slice
     * {@code firstIndex..firstIndex+indexCount} plus {@code vertexOffset},
     * transformed by the record at {@code recordAddress}.
     */
    public static void noteSegmentDraw(long ringBaseAddress, int pipelineKey,
                                       int firstIndex, int indexCount, int instanceCount,
                                       int vertexOffset, int firstInstance, long recordAddress,
                                       int textureSlot, boolean textureInRecord) {
        if (!armed) {
            return;
        }
        int[] layout = PIPELINE_LAYOUTS.get(Integer.valueOf(pipelineKey));
        int stride = layout == null ? 0 : layout[0];
        int positionOffset = layout == null ? 0 : layout[1];
        int formatId = layout == null ? -1 : layout[2];
        long drawId = draws;
        countDraw(SEAT_SEGMENT);
        emitDraw(SEAT_SEGMENT, drawId, "vb=ring vOff=" + (vertexOffset * (long) Math.max(stride, 0))
                + " verts=" + (indexCount / 6 * 4) + " iCount=" + indexCount
                + " firstIndex=" + firstIndex + " inst=" + instanceCount
                + " vertexOffset=" + vertexOffset
                + " stride=" + stride + " fmt=" + formatId
                + " tex=" + textureSlot + (textureInRecord ? "(record)" : "")
                + " rec=" + firstInstance);
        if (ringBaseAddress == 0L || recordAddress == 0L || stride <= 0) {
            errors++;
            return;
        }
        try {
            float[] matrix = readMatrix(recordAddress);
            // The shared quad pattern: position p of the pattern addresses
            // quad p/6, whose local index sequence is 0,1,2, 0,2,3.
            int quads = indexCount / 6;
            for (int q = 0; q < quads; q++) {
                if (primitives >= MAX_PRIMITIVES) {
                    return;
                }
                int patternQuad = (firstIndex + q * 6) / 6;
                long quadVertexBase = (long) vertexOffset + patternQuad * 4L;
                testPrimitive(SEAT_SEGMENT, drawId, q, matrix, ringBaseAddress, stride,
                        positionOffset, quadVertexBase, 4);
            }
        } catch (RuntimeException | LinkageError error) {
            errors++;
        }
    }

    /**
     * One direct twin draw or particle fallback draw over a group's mesh,
     * reported after the draw was issued: the mesh's own vertex stream (an
     * arena slice, a ring slice or an owned buffer - the line names the
     * buffer and bind offset), its own index stream or the shared quad
     * pattern, transformed by the record at {@code recordAddress}.
     */
    public static void noteMeshDraw(int seat, VulkanDynamicMesh mesh, long recordAddress,
                                    int formatId, int texture) {
        if (!armed || mesh == null) {
            return;
        }
        long drawId = draws;
        countDraw(seat);
        VulkanDynamicMesh.Layout layout = mesh.layout();
        emitDraw(seat, drawId, "vb=0x" + Long.toHexString(mesh.vertexBuffer())
                + " vOff=" + mesh.vertexBindOffset()
                + " arena=" + (mesh.isArenaBorrow() ? 1 : 0)
                + " ib=0x" + Long.toHexString(mesh.indexBuffer())
                + " iOff=" + mesh.indexBindOffset()
                + " sharedIdx=" + (mesh.usesSharedQuadIndex() ? 1 : 0)
                + " verts=" + mesh.vertexCount() + " iCount=" + mesh.indexCount()
                + " stride=" + (layout == null ? 0 : layout.stride)
                + " fmt=" + formatId + " tex=" + texture);
        if (recordAddress == 0L || layout == null || layout.stride <= 0
                || mesh.vertexAddress() == 0L) {
            errors++;
            return;
        }
        try {
            float[] matrix = readMatrix(recordAddress);
            if (mesh.usesSharedQuadIndex()) {
                int quads = mesh.vertexCount() / 4;
                for (int q = 0; q < quads; q++) {
                    if (primitives >= MAX_PRIMITIVES) {
                        return;
                    }
                    testPrimitive(seat, drawId, q, matrix, mesh.vertexAddress(),
                            layout.stride, layout.position, q * 4L, 4);
                }
            } else {
                long indexAddress = mesh.indexAddress();
                if (indexAddress == 0L) {
                    errors++;
                    return;
                }
                int triangles = mesh.indexCount() / 3;
                int[] corner = new int[3];
                float[] px = new float[3];
                float[] py = new float[3];
                float[] pz = new float[3];
                for (int t = 0; t < triangles; t++) {
                    if (primitives >= MAX_PRIMITIVES) {
                        return;
                    }
                    for (int c = 0; c < 3; c++) {
                        corner[c] = MemoryUtil.memGetInt(
                                indexAddress + (t * 3L + c) * (long) Integer.BYTES);
                    }
                    for (int c = 0; c < 3; c++) {
                        long at = mesh.vertexAddress()
                                + corner[c] * (long) layout.stride + layout.position;
                        px[c] = MemoryUtil.memGetFloat(at);
                        py[c] = MemoryUtil.memGetFloat(at + 4L);
                        pz[c] = MemoryUtil.memGetFloat(at + 8L);
                    }
                    testPrimitive(seat, drawId, t, matrix, px, py, pz, 3);
                }
            }
        } catch (RuntimeException | LinkageError error) {
            errors++;
        }
    }

    /**
     * One non-quad emitter draw, reported after the draw was issued: the
     * group's vertices re-staged into the batch ring at
     * {@code emissionVertexOffset} (and its indices at
     * {@code emissionIndexOffset} when indexed), in the source mesh's layout,
     * expanded by {@code drawMode}'s topology, transformed by the record at
     * {@code recordAddress}.
     */
    public static void noteEmissionDraw(long ringBaseAddress, long vertexOffset, long indexOffset,
                                        int indexCount, int vertexCount, int drawMode,
                                        int stride, int positionOffset, long recordAddress,
                                        int formatId, int texture) {
        if (!armed) {
            return;
        }
        long drawId = draws;
        countDraw(SEAT_NONQUAD);
        emitDraw(SEAT_NONQUAD, drawId, "vb=ring vOff=" + vertexOffset
                + " iOff=" + indexOffset + " verts=" + vertexCount + " iCount=" + indexCount
                + " mode=" + drawMode + " stride=" + stride + " fmt=" + formatId
                + " tex=" + texture);
        if (ringBaseAddress == 0L || recordAddress == 0L || stride <= 0 || vertexCount <= 0) {
            errors++;
            return;
        }
        try {
            float[] matrix = readMatrix(recordAddress);
            long vertexBase = ringBaseAddress + vertexOffset;
            if (indexOffset >= 0L && indexCount > 0) {
                long indexBase = ringBaseAddress + indexOffset;
                int triangles = indexCount / 3;
                int[] corner = new int[3];
                float[] px = new float[3];
                float[] py = new float[3];
                float[] pz = new float[3];
                for (int t = 0; t < triangles; t++) {
                    if (primitives >= MAX_PRIMITIVES) {
                        return;
                    }
                    for (int c = 0; c < 3; c++) {
                        corner[c] = MemoryUtil.memGetInt(
                                indexBase + (t * 3L + c) * (long) Integer.BYTES);
                    }
                    for (int c = 0; c < 3; c++) {
                        long at = vertexBase + corner[c] * (long) stride + positionOffset;
                        px[c] = MemoryUtil.memGetFloat(at);
                        py[c] = MemoryUtil.memGetFloat(at + 4L);
                        pz[c] = MemoryUtil.memGetFloat(at + 8L);
                    }
                    testPrimitive(SEAT_NONQUAD, drawId, t, matrix, px, py, pz, 3);
                }
            } else {
                // Non-indexed: consecutive triples are the census's primitive
                // for the triangle modes; line and point modes over-report
                // bounds slightly, which the wide zone already tolerates.
                float[] px = new float[3];
                float[] py = new float[3];
                float[] pz = new float[3];
                for (int v = 0; v + 2 < vertexCount; v += 3) {
                    if (primitives >= MAX_PRIMITIVES) {
                        return;
                    }
                    for (int c = 0; c < 3; c++) {
                        long at = vertexBase + (v + c) * (long) stride + positionOffset;
                        px[c] = MemoryUtil.memGetFloat(at);
                        py[c] = MemoryUtil.memGetFloat(at + 4L);
                        pz[c] = MemoryUtil.memGetFloat(at + 8L);
                    }
                    testPrimitive(SEAT_NONQUAD, drawId, v / 3, matrix, px, py, pz, 3);
                }
            }
        } catch (RuntimeException | LinkageError error) {
            errors++;
        }
    }

    private static void countDraw(int seat) {
        draws++;
        seatDraws[seat]++;
    }

    private static void emitDraw(int seat, long drawId, String fields) {
        if (printed >= MAX_LINES) {
            suppressed++;
            return;
        }
        printed++;
        System.out.println("[Facet] FACET_ARENA_CENSUS frame=" + armedFrame
                + " seat=" + SEAT_NAMES[seat] + " draw=" + drawId + " " + fields);
    }

    /** Reads the record's 16 matrix floats (column-major, at the record's head). */
    static float[] readMatrix(long recordAddress) {
        float[] matrix = new float[16];
        for (int i = 0; i < 16; i++) {
            matrix[i] = MemoryUtil.memGetFloat(recordAddress + i * 4L);
        }
        return matrix;
    }

    /** Decodes {@code corners} consecutive vertices starting at vertex index {@code firstVertex} and tests them. */
    static String testPrimitive(int seat, long drawId, int primitive, float[] matrix,
                                long vertexBaseAddress, int stride, int positionOffset,
                                long firstVertex, int corners) {
        float[] px = new float[corners];
        float[] py = new float[corners];
        float[] pz = new float[corners];
        for (int c = 0; c < corners; c++) {
            long at = vertexBaseAddress + (firstVertex + c) * (long) stride + positionOffset;
            px[c] = MemoryUtil.memGetFloat(at);
            py[c] = MemoryUtil.memGetFloat(at + 4L);
            pz[c] = MemoryUtil.memGetFloat(at + 8L);
        }
        return testPrimitive(seat, drawId, primitive, matrix, px, py, pz, corners);
    }

    /**
     * Projects one primitive's corners through the record matrix and tests
     * the projected bounds against the viewport (the positive control) and
     * the signature zones. Returns the zone name, or null when the primitive
     * is behind the camera or outside both zones.
     */
    static String testPrimitive(int seat, long drawId, int primitive, float[] matrix,
                                float[] px, float[] py, float[] pz, int corners) {
        primitives++;
        double[] ndc = project(matrix, px, py, pz, corners);
        if (ndc == null) {
            behind++;
            return null;
        }
        if (intersects(ndc, -1, -1, 1, 1)) {
            viewportHits++;
        }
        String zone = zone(ndc);
        if (zone == null) {
            return null;
        }
        if (zone.equals("exact")) {
            exactHits++;
        } else {
            wideHits++;
        }
        if (printed >= MAX_LINES) {
            suppressed++;
            return zone;
        }
        printed++;
        System.out.println("[Facet] FACET_ARENA_CENSUS_CANDIDATE frame=" + armedFrame
                + " seat=" + SEAT_NAMES[seat] + " draw=" + drawId + " prim=" + primitive
                + " zone=" + zone
                + " ndc=(" + fmt(ndc[0]) + "," + fmt(ndc[1]) + ")-(" + fmt(ndc[2]) + "," + fmt(ndc[3]) + ")"
                + " minNdcZ=" + fmt(ndc[4])
                + " p0=(" + fmt(px[0]) + "," + fmt(py[0]) + "," + fmt(pz[0]) + ")"
                + " pLast=(" + fmt(px[corners - 1]) + "," + fmt(py[corners - 1]) + "," + fmt(pz[corners - 1]) + ")");
        return zone;
    }

    /** Projects corners; returns {ndcMinX, ndcMinY, ndcMaxX, ndcMaxY, minNdcZ} or null when any corner is behind. */
    static double[] project(float[] m, float[] px, float[] py, float[] pz, int corners) {
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        for (int i = 0; i < corners; i++) {
            double x = px[i];
            double y = py[i];
            double z = pz[i];
            double cw = m[3] * x + m[7] * y + m[11] * z + m[15];
            if (cw <= 0.05) {
                return null;
            }
            double cx = m[0] * x + m[4] * y + m[8] * z + m[12];
            double cy = m[1] * x + m[5] * y + m[9] * z + m[13];
            double cz = m[2] * x + m[6] * y + m[10] * z + m[14];
            minX = Math.min(minX, cx / cw);
            maxX = Math.max(maxX, cx / cw);
            minY = Math.min(minY, cy / cw);
            maxY = Math.max(maxY, cy / cw);
            minZ = Math.min(minZ, cz / cw);
        }
        return new double[]{minX, minY, maxX, maxY, minZ};
    }

    static boolean intersects(double[] ndc, double x0, double y0, double x1, double y1) {
        return ndc[0] <= x1 && ndc[2] >= x0 && ndc[1] <= y1 && ndc[3] >= y0;
    }

    private static String zone(double[] ndc) {
        if (intersects(ndc, RECT_X0, RECT_Y0, RECT_X1, RECT_Y1)) {
            return "exact";
        }
        if (intersects(ndc, RECT_X0 - WIDE_MARGIN, RECT_Y0 - WIDE_MARGIN,
                RECT_X1 + WIDE_MARGIN, RECT_Y1 + WIDE_MARGIN)) {
            return "wide";
        }
        return null;
    }

    private static String fmt(double v) {
        return String.format(java.util.Locale.ROOT, "%.4f", v);
    }
}
