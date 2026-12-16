package org.soutalab.facet.vulkan;

import java.util.HashSet;
import java.util.Set;

/**
 * Pixel-content census for the #1560 bloom discrimination, second stage
 * (q-facet-v040-1978). Modelled on {@link PanoramaStageReadback} (#1672) and
 * {@link HudFrontFaceReadback} (#1608): a pure helper whose seat wiring reads
 * device pixels through the existing frame-boundary readback
 * ({@code VulkanBackendAdapter.facet$readImageRectangle}, which flushes the
 * deferred frame and awaits idle before copying - a frame-boundary-only
 * operation, never callable mid-draw).
 *
 * <p>Why this stage exists: the q-facet-v040-1958 leg (PR #1874 census)
 * rejected H1 (re-publication gate starved) and H2 (borrow latched on the
 * owned image). The published image for GL texture 3 converges to the current
 * main colour image {@code 0x220000000022}, both seats point at the same
 * image, main IS sampled, and the presented frame is still the same
 * all-black signature (world box distinct=13, max-channel&gt;=32 fraction
 * 0.04%). The seat therefore moved to the CONTENT of the main colour image:
 * either (A) the bloom FBO colour-0 image that {@code drawFboColor0} names
 * already holds black before the composite samples it, or (B) the bloom
 * image holds the scene but the composite/writeback into main loses it, or
 * (C) both hold the scene and the loss is downstream of main (already
 * constrained by the 1958 leg: main is sampled by the present chain).
 *
 * <p>The seat wiring (follow-up, see the q-facet-v040-1978 RESULT) latches,
 * at the existing {@code facet$bloomCensus} sink seat, the last
 * {@code drawFboColor0} handle and main colour handle seen for texture id 3,
 * then at the next frame boundary reads a centre rectangle of each image and
 * prints one {@code FACET_BLOOM_CONTENT} line per image through
 * {@link #formatLine}. The discrimination is read off the pair:
 * bloom black + main black = (A); bloom scene + main black = (B);
 * bloom scene + main scene = seat moves downstream of main.
 *
 * <p>Instrument only: default OFF, armed by
 * {@code -Dfacet.debug.bloomContentCensus} (registered in FacetDebugFlags),
 * bounded by {@link #DEFAULT_LIMIT} image reads per run.
 */
public final class BloomContentCensus {

    /** Arming key (direct property, registered in FacetDebugFlags). */
    public static final String PROPERTY = "facet.debug.bloomContentCensus";

    /** Bound on image reads per run; each read awaits idle, so keep it small. */
    public static final int DEFAULT_LIMIT = 6;

    /** Centre-rectangle edge (clamped to the image) read per image. */
    public static final int RECT_EDGE = 256;

    /** A pixel counts as "lit" when its max RGB channel reaches this value. */
    public static final int LIT_CHANNEL = 32;

    private BloomContentCensus() {
    }

    public static boolean isEnabled() {
        return org.soutalab.facet.core.DebugProps.bool(PROPERTY);
    }

    /**
     * Stage gate (q-facet-v040-1998): the read seat must not consume the latch
     * before the harness has placed the scene stage the preregistered leg
     * discriminates on. The first wiring read the budget out on the first
     * three presented frames after world entry, all before the GregTech stage
     * placement (FACET_GREGTECH_STAGE) landed, so no pair described the
     * preregistered scene. The harness sets this property from the placement
     * seat itself (ValidationClient, after the FACET_GREGTECH_STAGE line);
     * until then the latch keeps being overwritten by the sink seat and no
     * read budget is spent.
     */
    public static final String STAGE_PLACED_PROPERTY = "facet.debug.bloomContentStagePlaced";

    public static boolean isStageGateOpen() {
        return org.soutalab.facet.core.DebugProps.bool(STAGE_PLACED_PROPERTY);
    }

    // ---- Latch: the sink seat records handles/extents mid-draw; the read seat
    // consumes the pair at the next frame boundary. Static because the sink
    // holds no adapter reference. Budget: each takeLatch reserves 2 of the
    // DEFAULT_LIMIT reads (one per image); a latch that cannot be fully
    // reserved is dropped rather than half-read.

    private static Latch latched;
    private static int readsReserved;
    private static long latchFrames;

    /** One latched image pair: the drawFboColor0 image and the main colour image, with extents. */
    public record Latch(long frame, long bloomImage, int bloomWidth, int bloomHeight,
                        long mainImage, int mainWidth, int mainHeight) {
    }

    /** Records the latest pair seen at the sink seat (last writer wins). */
    public static synchronized void latch(long bloomImage, int bloomWidth, int bloomHeight,
                                          long mainImage, int mainWidth, int mainHeight) {
        latched = new Latch(0L, bloomImage, bloomWidth, bloomHeight, mainImage, mainWidth, mainHeight);
    }

    /**
     * Consumes the latched pair, reserving 2 reads of the run budget.
     * Returns null when nothing is latched or the budget cannot cover both reads.
     */
    public static synchronized Latch takeLatch() {
        if (latched == null || readsReserved + 2 > DEFAULT_LIMIT) {
            return null;
        }
        readsReserved += 2;
        Latch taken = latched;
        latched = null;
        return new Latch(++latchFrames, taken.bloomImage(), taken.bloomWidth(), taken.bloomHeight(),
                taken.mainImage(), taken.mainWidth(), taken.mainHeight());
    }

    /** Test-only reset of the latch state and budget. */
    static synchronized void resetLatchForTest() {
        latched = null;
        readsReserved = 0;
        latchFrames = 0L;
    }

    /** Immutable census over one ARGB rectangle. */
    public static final class Census {
        public final int pixels;
        public final int distinct;
        public final int litPixels;
        public final int maxChannel;
        public final long meanR;
        public final long meanG;
        public final long meanB;

        Census(int pixels, int distinct, int litPixels, int maxChannel,
               long meanR, long meanG, long meanB) {
            this.pixels = pixels;
            this.distinct = distinct;
            this.litPixels = litPixels;
            this.maxChannel = maxChannel;
            this.meanR = meanR;
            this.meanG = meanG;
            this.meanB = meanB;
        }

        /** Fraction of pixels at or above {@link #LIT_CHANNEL}, in permille. */
        public int litPermille() {
            return this.pixels == 0 ? 0 : (int) ((this.litPixels * 1000L) / this.pixels);
        }
    }

    /** Census over ARGB texels as returned by {@code facet$readImageRectangle}. */
    public static Census compute(int[] argb) {
        if (argb == null || argb.length == 0) {
            return new Census(0, 0, 0, 0, 0L, 0L, 0L);
        }
        Set<Integer> distinct = new HashSet<>();
        int lit = 0;
        int maxChannel = 0;
        long sumR = 0L;
        long sumG = 0L;
        long sumB = 0L;
        for (int px : argb) {
            distinct.add(px & 0x00FFFFFF);
            int r = (px >>> 16) & 0xFF;
            int g = (px >>> 8) & 0xFF;
            int b = px & 0xFF;
            int m = Math.max(r, Math.max(g, b));
            if (m >= LIT_CHANNEL) {
                lit++;
            }
            if (m > maxChannel) {
                maxChannel = m;
            }
            sumR += r;
            sumG += g;
            sumB += b;
        }
        int n = argb.length;
        return new Census(n, distinct.size(), lit, maxChannel, sumR / n, sumG / n, sumB / n);
    }

    /** Centre rectangle {@code [x, y, w, h]} of edge {@link #RECT_EDGE} clamped to the image. */
    public static int[] centreRect(int width, int height) {
        if (width <= 0 || height <= 0) {
            return null;
        }
        int w = Math.min(RECT_EDGE, width);
        int h = Math.min(RECT_EDGE, height);
        return new int[] {(width - w) / 2, (height - h) / 2, w, h};
    }

    /**
     * One census line. {@code seat} is {@code bloom} (the drawFboColor0 image)
     * or {@code main} (the main colour image); the pair of lines for one frame
     * is the discrimination unit of the preregistered leg.
     */
    public static String formatLine(long frame, String seat, long image, Census census) {
        return "[Facet] FACET_BLOOM_CONTENT frame=" + frame
                + " seat=" + seat
                + " image=0x" + Long.toHexString(image)
                + " pixels=" + census.pixels
                + " distinct=" + census.distinct
                + " litPermille=" + census.litPermille()
                + " maxChannel=" + census.maxChannel
                + " meanRGB=" + census.meanR + "," + census.meanG + "," + census.meanB;
    }
}
