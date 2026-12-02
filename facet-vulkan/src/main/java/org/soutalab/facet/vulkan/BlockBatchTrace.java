package org.soutalab.facet.vulkan;

import org.soutalab.facet.core.DebugProps;

/**
 * R-360's discrimination instrument: a debug-gated trace of the BLOCK-format batches the
 * Lane 2 receive seat takes in during the world pass, built to name the issuer of the
 * floating grass-and-sand block fragment that sits byte-identical on the fp2 scene's
 * presented frames (record DIAG-R360-FRAGMENT-2026-12-02).
 * <p>
 * The static diagnosis seated the fragment in the Lane 2 immediate receive family and
 * fixed its failure shape: a batch whose placement transform never reached the state
 * mirror falls with the camera basis (or a previous batch's borrowed matrix) and is drawn
 * large, bright and pinned to the screen. Every vanilla issuer in that scene was
 * eliminated individually (no tile entities, no entity on the sight line, empty hand, no
 * GUI), so the issuer itself is not statically identifiable - it has to be caught
 * arriving. This trace is that catch: for each BLOCK batch received during the world
 * pass it prints one {@code FACET_BLOCK_BATCH_TRACE} line carrying the tuple the
 * diagnosis' pre-registered reading names as discriminating - the vertex count (two to
 * three cubes in BLOCK form is 48 to 72), the translation of the modelView the batch is
 * placed with (a camera-basis or stale value is the signature), whether the mirror was
 * still dirty at arrival (the transform had not been consumed by any earlier seat), and
 * the caller stack in shortened form (which names the issuing seat directly).
 * <p>
 * Seat: {@code Lane2ImmediateRecorder.submitGeometryBatch}, the funnel every Lane 2
 * batch enters through - the immediate offers from the uploader hook and the retained
 * geometry alike, so the pre-registered fallback of the diagnosis (extend the same trace
 * to the retained seat if no BLOCK batch arrives) is already inside this seat's span.
 * The seat is ahead of the capture registration and of every refusal below it, so refused
 * and accepted arrivals are both seen. The modelView translation is read from the state
 * mirror's live stack top ({@code peekMatrix}): that is the matrix the batch is placed
 * with, because the accept path copies exactly that array into {@code glModelView}
 * whenever the dirty flag is set, and {@code glModelView} already holds it when the flag
 * is clear. The trace never refreshes the mirror and never consumes the dirty flag - it
 * observes the receive state, it does not take part in it.
 * <p>
 * Output discipline: one line per traced batch on stdout under the {@code [Facet]}
 * prefix, plus one {@code FACET_BLOCK_BATCH_TRACE_FRAME} summary line per frame
 * (emitted when the next frame's first note arrives) carrying hits / printed /
 * suppressed, so a capped frame still states its totals. The per-frame cap
 * ({@code facet.debug.blockBatchTraceMax}, default 16) follows the diagnosis' "first N
 * per frame": the fragment's batch is a per-frame arrival like any other, and sixteen
 * lines a frame is far past the handful of BLOCK issuers a world pass legitimately has
 * (falling blocks, dropped block items, tile-entity block models, a mod's Tessellator
 * draws). A leg reading these lines passes {@code -Dfacet.debug.logLinesPerTag=100000}
 * as usual.
 * <p>
 * Switches: {@code -Dfacet.debug.blockBatchTrace=true} (default off),
 * {@code -Dfacet.debug.blockBatchTraceMax=<n>} (default 16).
 * <p>
 * While disabled, the only cost at the seat is one read of the static-final
 * {@link #ENABLED}: the hook is an {@code if (ENABLED)} guard, and inside it the
 * recorder first tests format, pass and vertex count before anything is read, built or
 * captured - no stack capture, no string is built and nothing is allocated. That shape
 * is pinned by {@code BlockBatchTraceWiringTest}.
 */
public final class BlockBatchTrace {

    /** The gate: one static-final boolean read at the seat while off. */
    public static final boolean ENABLED = DebugProps.bool("facet.debug.blockBatchTrace");

    /** Most trace lines printed per frame; arrivals past the cap are counted, not printed. */
    static final int MAX_PER_FRAME =
            Math.max(1, Integer.getInteger("facet.debug.blockBatchTraceMax", 16).intValue());

    /** Caller-stack frames kept per record, after the instrument's own plumbing is trimmed. */
    private static final int STACK_FRAMES = 6;

    private static final FrameLedger LEDGER = new FrameLedger();

    private BlockBatchTrace() {
    }

    /**
     * Notes one BLOCK-format batch received during the world pass. {@code mvx},
     * {@code mvy} and {@code mvz} are elements 12..14 of the modelView the batch is
     * placed with, read from the state mirror at arrival; {@code matricesDirty} is the
     * mirror's dirty flag at arrival, before any seat consumed it. Enabled only - the
     * caller guards on {@link #ENABLED}.
     */
    static void noteBlockBatch(long frameId, int vertexCount, int drawMode, boolean retained,
                               float mvx, float mvy, float mvz, boolean matricesDirty) {
        String summary = LEDGER.roll(frameId);
        if (summary != null) {
            System.out.println(summary);
        }
        LEDGER.noteHit();
        if (LEDGER.admit(MAX_PER_FRAME)) {
            System.out.println("[Facet] FACET_BLOCK_BATCH_TRACE frame=" + frameId
                    + " seq=" + LEDGER.hits()
                    + " vertices=" + vertexCount
                    + " mode=" + GuiDrawCensus.modeName(drawMode) + "(" + drawMode + ")"
                    + " retained=" + (retained ? 1 : 0)
                    + " mvT=(" + round3(mvx) + "," + round3(mvy) + "," + round3(mvz) + ")"
                    + " matricesDirty=" + (matricesDirty ? 1 : 0)
                    + " stack=" + callerStack());
        }
    }

    private static String round3(float value) {
        return Float.toString(Math.round(value * 1000.0f) / 1000.0f);
    }

    /**
     * The caller stack for a record: up to {@link #STACK_FRAMES} frames once the
     * instrument's own plumbing (this class, the receive seat and the uploader hook that
     * funnels into it) is trimmed, so the first frame names the code that issued the
     * batch - a mod, the game's own renderers or the GLSM hooks.
     */
    static String callerStack() {
        StackTraceElement[] trace = Thread.currentThread().getStackTrace();
        StringBuilder text = new StringBuilder(192);
        int kept = 0;
        for (int i = 1; i < trace.length && kept < STACK_FRAMES; i++) {
            String className = trace[i].getClassName();
            if (className.equals("org.soutalab.facet.vulkan.BlockBatchTrace")
                    || className.equals("org.soutalab.facet.vulkan.Lane2ImmediateRecorder")
                    || className.equals(
                            "org.soutalab.facet.forge.mixin.core.WorldVertexBufferUploaderMixin")) {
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
     * Per-frame accounting: the frame the trace currently sits on, how many BLOCK
     * arrivals it produced and how many were printed. The cap is enforced through
     * {@link #admit}: a refused record is suppressed, and the refusal is itself counted
     * so the frame summary can state it.
     */
    static final class FrameLedger {
        private long currentFrame = Long.MIN_VALUE;
        private int hits;
        private int printed;

        /**
         * Moves the trace to {@code frameId}; when the frame changes and the previous
         * frame produced any arrival, returns its summary line, else null.
         */
        String roll(long frameId) {
            if (frameId == this.currentFrame) {
                return null;
            }
            String summary = null;
            if (this.currentFrame != Long.MIN_VALUE && this.hits > 0) {
                summary = "[Facet] FACET_BLOCK_BATCH_TRACE_FRAME frame=" + this.currentFrame
                        + " hits=" + this.hits
                        + " printed=" + this.printed
                        + " suppressed=" + (this.hits - this.printed);
            }
            this.currentFrame = frameId;
            this.hits = 0;
            this.printed = 0;
            return summary;
        }

        long currentFrame() {
            return this.currentFrame;
        }

        void noteHit() {
            this.hits++;
        }

        int hits() {
            return this.hits;
        }

        /** Whether one more line may print this frame; a yes is spent immediately. */
        boolean admit(int maxPerFrame) {
            if (this.printed >= maxPerFrame) {
                return false;
            }
            this.printed++;
            return true;
        }
    }
}
