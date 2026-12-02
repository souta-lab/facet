/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.core.shader.Lane2CaptureLedger;

/**
 * R-360's next-stage discrimination instrument: a debug-gated trace of the two draw
 * paths that never pass through the Lane 2 submission funnel, built after the
 * funnel trace and the retained-submission trace both measured zero BLOCK arrivals
 * while the fp2 scene's floating grass-and-sand fragment kept presenting
 * byte-identical (records LEG-R360-DISCRIM-2026-12-02 and
 * LEG-R360-DISCRIM-3-2026-12-02, verdict form (iii)). The submission paths are
 * eliminated; what can still draw the fragment is a replay:
 *
 * <ul>
 *   <li><b>seat=window</b> - geometry registered into a frame's capture session
 *       ({@link Lane2CaptureSession}) and drawn later by the pack windows. The seat
 *       is {@link PackLane2Windows#emit}, the one funnel every window draw of a
 *       captured input passes through, so one row names the input's registration
 *       id, its kind and destination window, its format and vertex count, the GL
 *       texture name it was captured against (with the resolved view / sampler
 *       handles), its captured modelView translation, and the outcome (drawn, or
 *       the skip reason). A BLOCK-format input of two to three cubes (48 to 72
 *       vertices) drawn here with a camera-basis or stale translation is the
 *       fragment's signature on this path.</li>
 *   <li><b>seat=flush</b> - a queued immediate group stamped in an earlier frame
 *       and drawn only now, in a later frame's flush. The seat is the group loop
 *       of {@code Lane2ImmediateRecorder.drawPendingImmediate}, the one window
 *       recording every queued group passes through. Groups carry their queue
 *       frame in {@code GroupStamp.frameId}; a group whose stamp predates the
 *       frame that draws it is a cross-frame flush replay, and the row names the
 *       group and mesh identities (stable within a run, so a group - or a mesh -
 *       drawn again frame after frame is visible as the same identity), its
 *       format, vertex count, batch count, GL texture, target, and the modelView
 *       translation it was queued with. Same-frame groups are counted in the
 *       frame summary but not printed: they are the ordinary flush, not a
 *       replay.</li>
 * </ul>
 *
 * <p>Output discipline follows the BLOCK batch trace: one
 * {@code FACET_REPLAY_TRACE} line per noted replay on stdout under the
 * {@code [Facet]} prefix, plus one {@code FACET_REPLAY_TRACE_FRAME} summary per
 * frame (emitted when the next frame's first note arrives) carrying the row
 * totals and both seats' denominators - window emits seen, groups drawn, groups
 * drawn cross-frame - so a zero on either seat reads against the traffic that
 * seat actually carried, never as a bare absence. The per-frame cap
 * ({@code facet.debug.replayTraceMax}, default 32) is shared by both seats.
 *
 * <p>Switches: {@code -Dfacet.debug.replayTrace=true} (default off),
 * {@code -Dfacet.debug.replayTraceMax=<n>} (default 32).
 *
 * <p>While disabled, the only cost at either seat is one read of the static-final
 * {@link #ENABLED}: each hook is an {@code if (ENABLED)} guard, and the noting
 * helpers only observe - the window seat reads the input and payload it is
 * handed, the flush helper reads the group's stamp and matrices; neither seat
 * mutates the queue, the ledger, or the group. That shape is pinned by
 * {@code ReplayTraceWiringTest}.
 */
public final class ReplayTrace {

    /** The gate: one static-final boolean read at each seat while off. */
    public static final boolean ENABLED = DebugProps.bool("facet.debug.replayTrace");

    /** Most trace lines printed per frame; replays past the cap are counted, not printed. */
    static final int MAX_PER_FRAME =
            Math.max(1, Integer.getInteger("facet.debug.replayTraceMax", 32).intValue());

    private static final FrameLedger LEDGER = new FrameLedger();

    private ReplayTrace() {
    }

    /**
     * Notes one captured input the pack windows just emitted (seat=window).
     * {@code payload} is the input's captured payload, or null when the session
     * never stored one; {@code skip} is the draw's outcome - null when drawn.
     * Enabled only - the caller guards on {@link #ENABLED}.
     */
    static void noteWindowDraw(long frameId, Lane2CaptureLedger.Input input,
                               Lane2CaptureSession.Payload payload, boolean shadow,
                               Lane2CaptureLedger.SkipReason skip) {
        String summary = LEDGER.roll(frameId);
        if (summary != null) {
            System.out.println(summary);
        }
        LEDGER.noteWindowHit();
        LEDGER.noteHit();
        if (LEDGER.admit(MAX_PER_FRAME)) {
            float[] modelView = payload == null ? null : payload.modelView();
            System.out.println("[Facet] FACET_REPLAY_TRACE seat=window"
                    + " frame=" + frameId
                    + " seq=" + LEDGER.hits()
                    + " id=" + input.id()
                    + " kind=" + input.kind()
                    + " window=" + input.window()
                    + " fmt=" + input.formatId()
                    + " vertices=" + input.vertexCount()
                    + " mode=" + modeName(input.drawMode()) + "(" + input.drawMode() + ")"
                    + " texName=" + input.boundTextureName()
                    + " texView=0x" + Long.toHexString(payload == null ? 0L : payload.textureView())
                    + " texSampler=0x" + Long.toHexString(payload == null ? 0L : payload.textureSampler())
                    + " entity=" + (payload == null ? Integer.MIN_VALUE : payload.entityId())
                    + " mvT=" + translation(modelView)
                    + " shadow=" + (shadow ? 1 : 0)
                    + " outcome=" + (skip == null ? "drawn" : "skip:" + skip));
        }
    }

    /**
     * Notes one group the immediate window loop just finished with (seat=flush).
     * Every finished group is counted; a row is printed only for a group that was
     * actually drawn and whose queue frame predates the drawing frame (or that
     * carries no stamp and so cannot be aged). {@code groupFrame} is the group's
     * stamp frame, or -1 when unstamped. Enabled only - the caller guards on
     * {@link #ENABLED}.
     */
    public static void noteFlushGroup(long frameId, long groupFrame, int groupIdentity, int meshIdentity,
                               boolean drew, int formatId, int vertexCount, int batches,
                               int texture, boolean onMain, boolean borrowed, boolean modelRun,
                               float mvx, float mvy, float mvz) {
        String summary = LEDGER.roll(frameId);
        if (summary != null) {
            System.out.println(summary);
        }
        if (drew) {
            LEDGER.noteFlushDrawn();
            if (groupFrame >= 0L && groupFrame < frameId) {
                LEDGER.noteFlushCross();
            }
        }
        boolean replay = drew && (groupFrame < 0L || groupFrame < frameId);
        if (!replay) {
            return;
        }
        LEDGER.noteHit();
        if (LEDGER.admit(MAX_PER_FRAME)) {
            System.out.println("[Facet] FACET_REPLAY_TRACE seat=flush"
                    + " frame=" + frameId
                    + " seq=" + LEDGER.hits()
                    + " groupFrame=" + groupFrame
                    + " age=" + (groupFrame < 0L ? -1L : frameId - groupFrame)
                    + " group=@" + Integer.toHexString(groupIdentity)
                    + " mesh=@" + Integer.toHexString(meshIdentity)
                    + " fmt=" + formatId
                    + " vertices=" + vertexCount
                    + " batches=" + batches
                    + " texture=" + texture
                    + " onMain=" + (onMain ? 1 : 0)
                    + " borrowed=" + (borrowed ? 1 : 0)
                    + " modelRun=" + (modelRun ? 1 : 0)
                    + " mvT=(" + round3(mvx) + "," + round3(mvy) + "," + round3(mvz) + ")");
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
     * Per-frame accounting shared by both seats: the frame the trace currently
     * sits on, the row totals (hits / printed, suppression derived), and the
     * seats' denominators - window emits seen, groups the flush drew, groups the
     * flush drew cross-frame. The cap is enforced through {@link #admit}: a
     * refused record is suppressed, and the refusal is itself counted so the
     * frame summary can state it.
     */
    static final class FrameLedger {
        private long currentFrame = Long.MIN_VALUE;
        private int hits;
        private int printed;
        private int windowHits;
        private int flushDrawn;
        private int flushCross;

        /**
         * Moves the trace to {@code frameId}; when the frame changes and the
         * previous frame produced any note, returns its summary line, else null.
         */
        String roll(long frameId) {
            if (frameId == this.currentFrame) {
                return null;
            }
            String summary = null;
            if (this.currentFrame != Long.MIN_VALUE
                    && (this.hits > 0 || this.windowHits > 0 || this.flushDrawn > 0)) {
                summary = "[Facet] FACET_REPLAY_TRACE_FRAME frame=" + this.currentFrame
                        + " hits=" + this.hits
                        + " printed=" + this.printed
                        + " suppressed=" + (this.hits - this.printed)
                        + " windowHits=" + this.windowHits
                        + " flushDrawn=" + this.flushDrawn
                        + " flushCross=" + this.flushCross;
            }
            this.currentFrame = frameId;
            this.hits = 0;
            this.printed = 0;
            this.windowHits = 0;
            this.flushDrawn = 0;
            this.flushCross = 0;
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

        void noteWindowHit() {
            this.windowHits++;
        }

        void noteFlushDrawn() {
            this.flushDrawn++;
        }

        void noteFlushCross() {
            this.flushCross++;
        }

        int flushDrawn() {
            return this.flushDrawn;
        }

        int flushCross() {
            return this.flushCross;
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
