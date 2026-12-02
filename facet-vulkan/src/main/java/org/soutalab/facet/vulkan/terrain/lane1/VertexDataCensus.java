package org.soutalab.facet.vulkan.terrain.lane1;

import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.core.geometry.GeneralQuad;
import org.soutalab.facet.core.geometry.PackedAxisQuad;

/**
 * R-360 vertex-data census: a one-shot, presentation-time scan of every resident
 * section's stored quads, projected through the frame's own view-projection.
 * <p>
 * The fragment's issuance universe is closed by measurement (submission funnel,
 * retained draws, window replay, cross-frame flush, the Lane 3 sink, terrain
 * draw recording, the compositor, all-format arrivals and all-issuer queues -
 * LEG-R360-CENSUS-2026-12-02 and DIAG-R360-TERRAIN-2026-12-02), which leaves the
 * vertex data itself: a quad already inside a drawn range whose stored fields
 * place it somewhere its section's blocks are not. Every earlier census keyed
 * on per-draw vertex counts, so a quad riding inside a large section draw was
 * invisible to all of them. This census instead reads the slab the way the
 * store's presented re-read does ({@code TerrainSectionStore#captureAllVertexData}),
 * decodes each quad exactly as the Lane 1 vertex stages do (the axis stage's
 * corner construction in {@code Lane1Shaders}, the general stage's stored
 * corners), projects its four corners with the frame's view-projection against
 * the camera-relative origin the draw push carries, and prints every quad whose
 * projected bounds intersect the fragment's signature rectangle.
 * <p>
 * The signature rectangle is the fragment's measured extent on the kept
 * presented frames (1280x720, x 355..551, y 266..409 - DIAG-R360-FRAGMENT-2026-12-02),
 * expressed in NDC: x [-0.4453, -0.1391], y [-0.1361, 0.2611] (Vulkan NDC y is
 * up; image rows run down). Candidates print against both the exact rectangle
 * ({@code zone=exact}) and a margin-expanded one ({@code zone=wide}), so a
 * projection-convention slip shows up as a systematic offset between the two
 * populations instead of a silent zero. The summary also carries the count of
 * quads intersecting the full viewport, the positive control that the
 * projection convention is the frame's own: in a world frame most drawn-range
 * quads land inside it.
 * <p>
 * Gated by {@code facet.debug.vertexDataCensus} as a static-final
 * {@link #ENABLED}: each hook is an {@code if (ENABLED)} guard and the scan
 * only observes - it reads the store's CPU-side slab segments and prints. The
 * scan fires once, at the prepareFrame whose frame id reaches
 * {@code facet.debug.vertexDataCensusFrame} (default 100), and prints at most
 * {@code facet.debug.vertexDataCensusMax} candidate lines (default 4000); the
 * summary always prints, with the suppressed count, so a capped run still
 * reads against its denominator.
 */
public final class VertexDataCensus {

    public static final boolean ENABLED = DebugProps.bool("facet.debug.vertexDataCensus");

    private static final long TARGET_FRAME = Math.max(1L,
            org.soutalab.facet.core.FacetDebugFlags.probeInt(
                    "facet.debug.vertexDataCensusFrame", 100).longValue());

    private static final int MAX_LINES = Math.max(1,
            org.soutalab.facet.core.FacetDebugFlags.probeInt(
                    "facet.debug.vertexDataCensusMax", 4000).intValue());

    /** Signature rectangle in NDC (see class doc for the measured pixel extent). */
    static final double RECT_X0 = -0.4453;
    static final double RECT_X1 = -0.1391;
    static final double RECT_Y0 = -0.1361;
    static final double RECT_Y1 = 0.2611;
    /** Margin for the wide zone: catches a small projection-convention offset. */
    static final double WIDE_MARGIN = 0.18;

    private static boolean fired;

    private VertexDataCensus() {
    }

    /** Whether this frame's prepareFrame should run the scan (one-shot). */
    public static boolean shouldScan(long frameId) {
        return ENABLED && !fired && frameId >= TARGET_FRAME;
    }

    /**
     * Runs the scan once against the store's presented state. Called from the
     * frontend's prepareFrame seat with that frame's view-projection (the same
     * 16 floats the draw push carries, JOML column-major) and camera origin;
     * the vertex stages draw {@code viewProj * (world - camera)}, so the scan
     * projects world corners through the same relative transform.
     */
    public static void scan(TerrainSectionStore store, float[] viewProj,
                            double camX, double camY, double camZ, long frameId) {
        if (fired) {
            return;
        }
        fired = true;
        Scan scan = new Scan(viewProj, camX, camY, camZ, frameId);
        int sections = store.captureAllVertexData(scan);
        scan.printSummary(sections);
    }

    /** The store-side callback: one call per stored quad of a resident section. */
    public interface Sink {
        /** @param layer the layer range the quad belongs to, or -1 when outside every range */
        void axis(int sectionX, int sectionY, int sectionZ, int index, int layer, PackedAxisQuad quad);

        /** @param layer the layer range the quad belongs to, or -1 when outside every range */
        void general(int sectionX, int sectionY, int sectionZ, int index, int layer, GeneralQuad quad);
    }

    /** Projects one quad's four world corners; returns {ndcMinX, ndcMinY, ndcMaxX, ndcMaxY, minNdcZ} or null when any corner is behind. */
    static double[] project(float[] m, double camX, double camY, double camZ,
                            double[] wx, double[] wy, double[] wz) {
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        for (int i = 0; i < 4; i++) {
            double x = wx[i] - camX;
            double y = wy[i] - camY;
            double z = wz[i] - camZ;
            double cw = m[3] * x + m[7] * y + m[11] * z + m[15];
            if (cw <= 0.05) {
                return null;
            }
            double cx = m[0] * x + m[4] * y + m[8] * z + m[12];
            double cy = m[1] * x + m[5] * y + m[9] * z + m[13];
            double cz = m[2] * x + m[6] * y + m[10] * z + m[14];
            double nx = cx / cw;
            double ny = cy / cw;
            double nz = cz / cw;
            minX = Math.min(minX, nx);
            maxX = Math.max(maxX, nx);
            minY = Math.min(minY, ny);
            maxY = Math.max(maxY, ny);
            minZ = Math.min(minZ, nz);
        }
        return new double[]{minX, minY, maxX, maxY, minZ};
    }

    static boolean intersects(double[] ndc, double x0, double y0, double x1, double y1) {
        return ndc[0] <= x1 && ndc[2] >= x0 && ndc[1] <= y1 && ndc[3] >= y0;
    }

    /**
     * The axis vertex stage's corner construction (Lane1Shaders AXIS_VERTEX):
     * the min corner plus, per corner, the axis' two varying axes scaled by the
     * extents. Fills section-local corners into {@code lx}/{@code ly}/{@code lz}.
     */
    static void axisCorners(PackedAxisQuad quad, double[] lx, double[] ly, double[] lz) {
        double mx = quad.minX();
        double my = quad.minY();
        double mz = quad.minZ();
        double eu = quad.extentU();
        double ev = quad.extentV();
        int axis = quad.axis();
        for (int c = 0; c < 4; c++) {
            double cu = (c & 1) == 0 ? 0 : eu;
            double cv = (c & 2) == 0 ? 0 : ev;
            lx[c] = mx;
            ly[c] = my;
            lz[c] = mz;
            if (axis == 0) {
                lz[c] += cu;
                ly[c] += cv;
            } else if (axis == 1) {
                lx[c] += cu;
                lz[c] += cv;
            } else {
                lx[c] += cu;
                ly[c] += cv;
            }
        }
    }

    private static final class Scan implements Sink {
        private final float[] viewProj;
        private final double camX;
        private final double camY;
        private final double camZ;
        private final long frameId;
        private long axisScanned;
        private long generalScanned;
        private long viewportHits;
        private long exactHits;
        private long wideHits;
        private long behind;
        private int printed;
        private long suppressed;

        Scan(float[] viewProj, double camX, double camY, double camZ, long frameId) {
            this.viewProj = viewProj.clone();
            this.camX = camX;
            this.camY = camY;
            this.camZ = camZ;
            this.frameId = frameId;
        }

        @Override
        public void axis(int sectionX, int sectionY, int sectionZ, int index, int layer,
                         PackedAxisQuad quad) {
            axisScanned++;
            double[] lx = new double[4];
            double[] ly = new double[4];
            double[] lz = new double[4];
            axisCorners(quad, lx, ly, lz);
            double ox = sectionX * 16.0;
            double oy = sectionY * 16.0;
            double oz = sectionZ * 16.0;
            double[] wx = new double[4];
            double[] wy = new double[4];
            double[] wz = new double[4];
            for (int c = 0; c < 4; c++) {
                wx[c] = ox + lx[c];
                wy[c] = oy + ly[c];
                wz[c] = oz + lz[c];
            }
            double[] ndc = project(viewProj, camX, camY, camZ, wx, wy, wz);
            if (ndc == null) {
                behind++;
                return;
            }
            if (intersects(ndc, -1, -1, 1, 1)) {
                viewportHits++;
            }
            String zone = zone(ndc);
            if (zone == null) {
                return;
            }
            if (zone.equals("exact")) {
                exactHits++;
            } else {
                wideHits++;
            }
            emit("axis", sectionX, sectionY, sectionZ, index, layer, ndc, zone,
                    "axis=" + quad.axis() + " neg=" + (quad.negativeFacing() ? 1 : 0)
                            + " min=(" + quad.minX() + "," + quad.minY() + "," + quad.minZ() + ")"
                            + " ext=(" + quad.extentU() + "," + quad.extentV() + ")"
                            + " tex=" + quad.textureIndex()
                            + " cell=(" + quad.cellU() + "," + quad.cellV() + ")"
                            + " shade=" + quad.shade());
        }

        @Override
        public void general(int sectionX, int sectionY, int sectionZ, int index, int layer,
                            GeneralQuad quad) {
            generalScanned++;
            double ox = sectionX * 16.0;
            double oy = sectionY * 16.0;
            double oz = sectionZ * 16.0;
            double[] wx = new double[4];
            double[] wy = new double[4];
            double[] wz = new double[4];
            for (int c = 0; c < 4; c++) {
                wx[c] = ox + quad.cornerX(c);
                wy[c] = oy + quad.cornerY(c);
                wz[c] = oz + quad.cornerZ(c);
            }
            double[] ndc = project(viewProj, camX, camY, camZ, wx, wy, wz);
            if (ndc == null) {
                behind++;
                return;
            }
            if (intersects(ndc, -1, -1, 1, 1)) {
                viewportHits++;
            }
            String zone = zone(ndc);
            if (zone == null) {
                return;
            }
            if (zone.equals("exact")) {
                exactHits++;
            } else {
                wideHits++;
            }
            emit("general", sectionX, sectionY, sectionZ, index, layer, ndc, zone,
                    "tex=" + quad.textureIndex()
                            + " c0=(" + quad.cornerX(0) + "," + quad.cornerY(0) + "," + quad.cornerZ(0) + ")"
                            + " c2=(" + quad.cornerX(2) + "," + quad.cornerY(2) + "," + quad.cornerZ(2) + ")"
                            + " shade=" + quad.shade());
        }

        private String zone(double[] ndc) {
            if (intersects(ndc, RECT_X0, RECT_Y0, RECT_X1, RECT_Y1)) {
                return "exact";
            }
            if (intersects(ndc, RECT_X0 - WIDE_MARGIN, RECT_Y0 - WIDE_MARGIN,
                    RECT_X1 + WIDE_MARGIN, RECT_Y1 + WIDE_MARGIN)) {
                return "wide";
            }
            return null;
        }

        private void emit(String stream, int sectionX, int sectionY, int sectionZ,
                          int index, int layer, double[] ndc, String zone, String fields) {
            if (printed >= MAX_LINES) {
                suppressed++;
                return;
            }
            printed++;
            System.out.println("[Facet] FACET_VERTEX_DATA_CENSUS frame=" + frameId
                    + " stream=" + stream + " zone=" + zone
                    + " section=(" + sectionX + "," + sectionY + "," + sectionZ + ")"
                    + " index=" + index + " layer=" + layer
                    + " ndc=(" + fmt(ndc[0]) + "," + fmt(ndc[1]) + ")-(" + fmt(ndc[2]) + "," + fmt(ndc[3]) + ")"
                    + " minNdcZ=" + fmt(ndc[4])
                    + " " + fields);
        }

        void printSummary(int sections) {
            System.out.println("[Facet] FACET_VERTEX_DATA_CENSUS_SUMMARY frame=" + frameId
                    + " sections=" + sections
                    + " axisScanned=" + axisScanned
                    + " generalScanned=" + generalScanned
                    + " viewportHits=" + viewportHits
                    + " exactHits=" + exactHits
                    + " wideHits=" + wideHits
                    + " behind=" + behind
                    + " printed=" + printed
                    + " suppressed=" + suppressed);
        }

        private static String fmt(double v) {
            return String.format(java.util.Locale.ROOT, "%.4f", v);
        }
    }
}
