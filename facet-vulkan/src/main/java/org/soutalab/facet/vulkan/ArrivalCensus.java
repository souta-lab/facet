package org.soutalab.facet.vulkan;

import org.soutalab.facet.core.DebugProps;

/**
 * R-360's next-stage discrimination instrument: a debug-gated census of the two
 * issuance surfaces the earlier traces could not see, built after the submission
 * funnel trace, the retained-submission trace and the replay trace had all
 * measured zero, and the static census (record DIAG-R360-TERRAIN-2026-12-02) had
 * eliminated the terrain draw records and the compositor's direct draws. The
 * fragment - two to three cubes of BLOCK geometry, 48 to 72 vertices, placed
 * with a camera-basis or stale modelView translation and lit independently of
 * the terrain - kept presenting byte-identical across runs, and the static
 * census narrowed the uneliminated issuance paths to exactly two, both inside
 * Lane 2 but in the coverage gaps of the existing instruments:
 *
 * <ul>
 *   <li><b>seat=arrival</b> - every batch offered to
 *       {@code Lane2ImmediateRecorder.submitGeometryBatch}, in <em>every</em>
 *       format. The BLOCK batch trace watched format 3 only, and the enqueue
 *       samples that exist ({@code FACET_IMMEDIATE_ENQ}) are a capped sample,
 *       not a census: a non-BLOCK batch carrying the block atlas (format 2, 4,
 *       8 or 9 can all sample a texture) with the fragment's vertex band and
 *       translation would have passed unseen. The row names the format, the
 *       vertex count, the draw mode, the texture bound at the offer, whether
 *       the offer carried retained geometry, whether the world pass was open,
 *       the live modelView translation the batch was offered under, and the
 *       offering stack. The block atlas's own texture name is read off the
 *       same run's format-3 rows, so an atlas reference on any other format is
 *       a name match, not a guess.</li>
 *   <li><b>seat=queue</b> - every group newly queued into the recorder's
 *       immediate group queue, from every issuer: the recorder's own close
 *       path, and the two {@code facet$queueImmediateGroup} callers that build
 *       their own groups off the accept path ({@code ModelReplay}'s display-list
 *       and instance-run paths, and the native framebuffer compositor). The
 *       replay trace's flush seat prints only groups drawn in a later frame
 *       than their stamp, so a ModelReplay group queued and drawn in the
 *       <em>same</em> frame - the ordinary case - was invisible to it; the GUI
 *       draw census sees this queue only through a screen-rectangle filter.
 *       The row names the issuer, the format, the group's total vertex count,
 *       its batch count, its texture, whether it is a model instance run, its
 *       target, and the modelView translation it was queued with. Queue
 *       rebuilds ({@code facet$retainQueuedImmediateGroups}) and the recorded
 *       groups' restoration are not new issuance and are not noted.</li>
 * </ul>
 *
 * <p>The signature band is 48 to 72 vertices ({@link #BAND_MIN_VERTICES} ..
 * {@link #BAND_MAX_VERTICES}): two to three cubes' worth of geometry. Band
 * records draw on their own per-frame print budget, the same size as the
 * general one, so a frame full of GUI traffic cannot crowd the candidates out
 * of the log; the frame summary counts band arrivals and band queues whether
 * or not their rows printed, so a zero on either seat reads against the
 * traffic that seat actually carried, never as a bare absence.
 *
 * <p>Output discipline follows the tree's other censuses: one
 * {@code FACET_ARRIVAL_CENSUS} line per printed record on stdout under the
 * {@code [Facet]} prefix, plus one {@code FACET_ARRIVAL_CENSUS_FRAME} summary
 * per frame (emitted when the next frame's first note arrives) carrying both
 * seats' totals and the arrivals' per-format histogram. A leg reading these
 * lines passes {@code -Dfacet.debug.logLinesPerTag=100000} as usual.
 *
 * <p>Switches: {@code -Dfacet.debug.arrivalCensus=true} (default off),
 * {@code -Dfacet.debug.probes=facet.debug.arrivalCensusMax=<n>} (per-frame
 * print budget per record class, default 32).
 *
 * <p>While disabled, the only cost at every seat is one read of the
 * static-final {@link #ENABLED}: each hook is an {@code if (ENABLED)} guard,
 * and the noting helpers only observe - the arrival seat reads the offer's
 * own parameters and the recorder's live state, the queue seat reads the
 * group's fields; neither mutates the batch, the group or the queue. That
 * shape is pinned by {@code ArrivalCensusWiringTest}.
 */
public final class ArrivalCensus {

    /** The gate: one static-final boolean read per seat while off. */
    public static final boolean ENABLED = DebugProps.bool("facet.debug.arrivalCensus");

    /** Most lines printed per frame per record class (general, and band separately). */
    static final int MAX_PER_FRAME =
            Math.max(1, org.soutalab.facet.core.FacetDebugFlags.probeInt("facet.debug.arrivalCensusMax", 32).intValue());

    /** The fragment signature's vertex band: two to three cubes of geometry. */
    static final int BAND_MIN_VERTICES = 48;

    /** The fragment signature's vertex band, upper edge. */
    static final int BAND_MAX_VERTICES = 72;

    /** Caller-stack frames kept per printed record, after the instrument's plumbing is trimmed. */
    private static final int STACK_FRAMES = 6;

    private static final FrameLedger LEDGER = new FrameLedger();

    private ArrivalCensus() {
    }

    /** Whether a vertex count falls in the fragment signature's band. */
    static boolean inBand(int vertices) {
        return vertices >= BAND_MIN_VERTICES && vertices <= BAND_MAX_VERTICES;
    }

    /**
     * Notes one batch offered to the submission funnel (seat=arrival), in any
     * format. {@code mvx}..{@code mvz} are the live modelView translation the
     * batch was offered under. Enabled only - the caller guards on
     * {@link #ENABLED}.
     */
    static void noteArrival(long frameId, int formatId, int vertexCount, int drawMode,
                            int texture, boolean retained, boolean worldPass,
                            float mvx, float mvy, float mvz) {
        String summary = LEDGER.roll(frameId);
        if (summary != null) {
            System.out.println(summary);
        }
        boolean band = inBand(vertexCount);
        LEDGER.noteArrival(formatId, band);
        if (LEDGER.admit(band)) {
            System.out.println("[Facet] FACET_ARRIVAL_CENSUS seat=arrival"
                    + " frame=" + frameId
                    + " seq=" + LEDGER.hits()
                    + " fmt=" + formatId
                    + " verts=" + vertexCount
                    + " mode=" + modeName(drawMode) + "(" + drawMode + ")"
                    + " tex=" + texture
                    + " retained=" + (retained ? 1 : 0)
                    + " worldPass=" + (worldPass ? 1 : 0)
                    + " mvT=(" + round3(mvx) + "," + round3(mvy) + "," + round3(mvz) + ")"
                    + " band=" + (band ? 1 : 0)
                    + " stack=" + callerStack());
        }
    }

    /**
     * Notes one group newly queued into the immediate group queue
     * (seat=queue). {@code issuer} names the issuing path - {@code "recorder"}
     * for the accept path's own close, or null to classify the caller of
     * {@code facet$queueImmediateGroup} from the stack (the model replay paths
     * or the compositor). Enabled only - the caller guards on {@link #ENABLED}.
     */
    static void noteQueue(long frameId, ImmediateGroup group, String issuer) {
        String summary = LEDGER.roll(frameId);
        if (summary != null) {
            System.out.println(summary);
        }
        int vertices = group.mesh == null ? 0 : group.mesh.vertexCount();
        boolean band = inBand(vertices);
        LEDGER.noteQueue(band);
        if (LEDGER.admit(band)) {
            System.out.println("[Facet] FACET_ARRIVAL_CENSUS seat=queue"
                    + " frame=" + frameId
                    + " seq=" + LEDGER.hits()
                    + " issuer=" + (issuer != null ? issuer : callerIssuer())
                    + " fmt=" + group.formatId
                    + " verts=" + vertices
                    + " batches=" + group.batches
                    + " tex=" + group.texture
                    + " modelRun=" + (group.modelRun != null ? 1 : 0)
                    + " target=0x" + Long.toHexString(group.target)
                    + " mvT=" + translation(group.modelView)
                    + " band=" + (band ? 1 : 0)
                    + " stack=" + callerStack());
        }
    }

    private static String translation(float[] modelView) {
        if (modelView == null || modelView.length < 15) {
            return "(absent)";
        }
        return "(" + round3(modelView[12]) + "," + round3(modelView[13]) + ","
                + round3(modelView[14]) + ")";
    }

    private static String round3(float value) {
        return Float.toString(Math.round(value * 1000.0f) / 1000.0f);
    }

    /** The GL draw mode's name, mirroring the tree's other trace lines. */
    static String modeName(int glMode) {
        switch (glMode) {
            case org.lwjgl.opengl.GL11.GL_POINTS: return "POINTS";
            case org.lwjgl.opengl.GL11.GL_LINES: return "LINES";
            case org.lwjgl.opengl.GL11.GL_LINE_LOOP: return "LINE_LOOP";
            case org.lwjgl.opengl.GL11.GL_LINE_STRIP: return "LINE_STRIP";
            case org.lwjgl.opengl.GL11.GL_TRIANGLES: return "TRIANGLES";
            case org.lwjgl.opengl.GL11.GL_TRIANGLE_STRIP: return "TRIANGLE_STRIP";
            case org.lwjgl.opengl.GL11.GL_TRIANGLE_FAN: return "TRIANGLE_FAN";
            case org.lwjgl.opengl.GL11.GL_QUADS: return "QUADS";
            case org.lwjgl.opengl.GL11.GL_QUAD_STRIP: return "QUAD_STRIP";
            case org.lwjgl.opengl.GL11.GL_POLYGON: return "POLYGON";
            default: return "MODE_" + glMode;
        }
    }

    /**
     * The issuer of a {@code facet$queueImmediateGroup} call, from the calling
     * class: the model replay paths and the compositor are the only callers of
     * that funnel, so the first stack frame outside the instrument and the
     * recorder names the issuer.
     */
    static String callerIssuer() {
        StackTraceElement[] trace = Thread.currentThread().getStackTrace();
        for (int i = 1; i < trace.length; i++) {
            String className = trace[i].getClassName();
            if (className.equals("org.soutalab.facet.vulkan.ArrivalCensus")
                    || className.equals("org.soutalab.facet.vulkan.Lane2ImmediateRecorder")) {
                continue;
            }
            return issuerName(className);
        }
        return "other";
    }

    /** The issuer label for one calling class name. */
    static String issuerName(String className) {
        if (className.equals("org.soutalab.facet.vulkan.ModelReplay")) {
            return "model";
        }
        if (className.equals("org.soutalab.facet.vulkan.NativeFramebufferCompositor")) {
            return "compositor";
        }
        return "other";
    }

    /**
     * The caller stack for a printed record: up to {@link #STACK_FRAMES}
     * frames once the instrument's own plumbing (this class and the seat
     * classes) is trimmed, so the first frame names the code that offered or
     * queued - a mod, the GLSM hooks or the game's own machinery.
     */
    static String callerStack() {
        StackTraceElement[] trace = Thread.currentThread().getStackTrace();
        StringBuilder text = new StringBuilder(192);
        int kept = 0;
        for (int i = 1; i < trace.length && kept < STACK_FRAMES; i++) {
            String className = trace[i].getClassName();
            if (className.equals("org.soutalab.facet.vulkan.ArrivalCensus")
                    || className.equals("org.soutalab.facet.vulkan.Lane2ImmediateRecorder")
                    || className.equals("org.soutalab.facet.vulkan.ModelReplay")
                    || className.equals("org.soutalab.facet.vulkan.NativeFramebufferCompositor")) {
                continue;
            }
            if (kept > 0) {
                text.append(';');
            }
            text.append(className).append('#').append(trace[i].getMethodName());
            kept++;
        }
        return text.length() == 0 ? "none" : text.toString();
    }

    /**
     * Per-frame accounting shared by both seats: the frame the census
     * currently sits on, both seats' totals (arrivals and queues, with their
     * signature-band subsets), the arrivals' per-format histogram, and the
     * print accounting. General records and band records draw on separate
     * budgets of {@link #MAX_PER_FRAME} lines each, enforced through
     * {@link #admit}: a refused record is suppressed, and the refusal is
     * itself counted so the frame summary can state it.
     */
    static final class FrameLedger {
        private long currentFrame = Long.MIN_VALUE;
        private int arrivals;
        private int bandArrivals;
        private int queues;
        private int bandQueues;
        private final int[] formatArrivals = new int[VulkanImmediateFormats.COUNT];
        private int hits;
        private int printed;
        private int suppressed;
        private int bandPrinted;
        private int bandSuppressed;

        /**
         * Moves the census to {@code frameId}; when the frame changes and the
         * previous frame carried any traffic, returns its summary line, else
         * null.
         */
        String roll(long frameId) {
            if (frameId == this.currentFrame) {
                return null;
            }
            String summary = null;
            if (this.currentFrame != Long.MIN_VALUE && (this.arrivals > 0 || this.queues > 0)) {
                summary = "[Facet] FACET_ARRIVAL_CENSUS_FRAME frame=" + this.currentFrame
                        + " arrivals=" + this.arrivals
                        + " bandArrivals=" + this.bandArrivals
                        + " queues=" + this.queues
                        + " bandQueues=" + this.bandQueues
                        + " printed=" + this.printed
                        + " suppressed=" + this.suppressed
                        + " bandPrinted=" + this.bandPrinted
                        + " bandSuppressed=" + this.bandSuppressed
                        + " fmtArrivals=" + formatHistogram();
            }
            this.currentFrame = frameId;
            this.arrivals = 0;
            this.bandArrivals = 0;
            this.queues = 0;
            this.bandQueues = 0;
            java.util.Arrays.fill(this.formatArrivals, 0);
            this.hits = 0;
            this.printed = 0;
            this.suppressed = 0;
            this.bandPrinted = 0;
            this.bandSuppressed = 0;
            return summary;
        }

        long currentFrame() {
            return this.currentFrame;
        }

        void noteArrival(int formatId, boolean band) {
            this.arrivals++;
            if (band) {
                this.bandArrivals++;
            }
            if (formatId >= 0 && formatId < this.formatArrivals.length) {
                this.formatArrivals[formatId]++;
            }
            this.hits++;
        }

        void noteQueue(boolean band) {
            this.queues++;
            if (band) {
                this.bandQueues++;
            }
            this.hits++;
        }

        int hits() {
            return this.hits;
        }

        int arrivals() {
            return this.arrivals;
        }

        int bandArrivals() {
            return this.bandArrivals;
        }

        int queues() {
            return this.queues;
        }

        int bandQueues() {
            return this.bandQueues;
        }

        /** Whether one more line of this record class may print this frame; a yes is spent immediately. */
        boolean admit(boolean band) {
            if (band) {
                if (this.bandPrinted >= MAX_PER_FRAME) {
                    this.bandSuppressed++;
                    return false;
                }
                this.bandPrinted++;
                this.printed++;
                return true;
            }
            if (this.printed - this.bandPrinted >= MAX_PER_FRAME) {
                this.suppressed++;
                return false;
            }
            this.printed++;
            return true;
        }

        /** The arrivals' per-format counts, nonzero formats only, or {@code "none"}. */
        String formatHistogram() {
            StringBuilder text = new StringBuilder(64);
            for (int format = 0; format < this.formatArrivals.length; format++) {
                if (this.formatArrivals[format] <= 0) {
                    continue;
                }
                if (text.length() > 0) {
                    text.append(',');
                }
                text.append(format).append(':').append(this.formatArrivals[format]);
            }
            return text.length() == 0 ? "none" : text.toString();
        }
    }
}
