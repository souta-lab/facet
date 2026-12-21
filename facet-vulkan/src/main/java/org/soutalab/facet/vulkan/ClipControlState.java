package org.soutalab.facet.vulkan;

import org.soutalab.facet.glcompat.GlCompatLog;

/**
 * The one ledger of the context's clip control state (GL 4.5 {@code glClipControl}): the clip
 * origin and the clip depth mode, with GL's own defaults until a caller sets them.
 * <p>
 * What this state can honestly mean on the converter's Vulkan form, per value:
 * <ul>
 *   <li>{@code GL_LOWER_LEFT} is the house convention itself - the converter keeps guest images
 *   in GL row order (the translator's depth injection in {@code ModGlslTranslator} records that
 *   y is not flipped), so accepting and recording it states exactly what the draws already do.
 *   <li>{@code GL_UPPER_LEFT} contradicts that row order. Recording it would claim a flip no
 *   seat performs, so the call is refused: the state keeps its previous value, the refusal is
 *   counted and warned once per refusal kind - never a silent no-op, and never log spam
 *   from a caller repeating the refused call.
 *   <li>{@code GL_NEGATIVE_ONE_TO_ONE} is the depth convention the translator's injection
 *   ({@code gl_Position.z = (gl_Position.z + gl_Position.w) * 0.5}) already assumes.
 *   <li>{@code GL_ZERO_TO_ONE} is effective, not just recorded (R-287 F1'/F3', audit
 *   AUDIT-R287-TRUE-SEAT-2026-12-03 §4): while this mode is in force the translator's
 *   depth remap injection is skipped at both of its seats and at the FFP generator's
 *   seat (the guest's z already spans [0, w], so it uses the full [0, 1] range), and
 *   the frame-head main depth clear (and deferred pair clear) reads the guest's live
 *   clearDepth at clear time instead of a latched value. The effective compareOp and
 *   clear depth under this mode are counted by {@code R287DepthCensus} and printed on
 *   FACET_VERIFY, so a leg can verify the contract from the log rather than from this
 *   ledger's say-so.
 * </ul>
 * An enum value outside the two origins or the two depth modes is refused the same counted way
 * (the seat GL itself would answer with INVALID_ENUM). The integer queries
 * ({@code GL_CLIP_ORIGIN} / {@code GL_CLIP_DEPTH_MODE}) on both surfaces read this ledger, so a
 * caller always reads back the state that is actually in force - a refused call never changes
 * the answer.
 */
public final class ClipControlState {
    /** GL_LOWER_LEFT. */
    public static final int LOWER_LEFT = 0x8CA1;
    /** GL_UPPER_LEFT. */
    public static final int UPPER_LEFT = 0x8CA2;
    /** GL_NEGATIVE_ONE_TO_ONE. */
    public static final int NEGATIVE_ONE_TO_ONE = 0x935E;
    /** GL_ZERO_TO_ONE. */
    public static final int ZERO_TO_ONE = 0x935F;
    /** GL_CLIP_ORIGIN. */
    public static final int CLIP_ORIGIN = 0x935C;
    /** GL_CLIP_DEPTH_MODE. */
    public static final int CLIP_DEPTH_MODE = 0x935D;

    private static final ClipControlState CURRENT = new ClipControlState();

    public static ClipControlState current() {
        return CURRENT;
    }

    // Bounded refusal kinds, one warning each per context: a caller repeating a refused
    // call every frame must not spam the log. The first example of each kind is warned;
    // later refusals of that kind are still counted in refused, just not warned again.
    private static final int WARNED_UPPER_LEFT = 1;
    private static final int WARNED_UNKNOWN_ORIGIN = 2;
    private static final int WARNED_UNKNOWN_DEPTH_MODE = 4;

    private int origin = LOWER_LEFT;
    private int depthMode = NEGATIVE_ONE_TO_ONE;
    private long accepted;
    private long refused;
    private int warnedRefusalKinds;

    private ClipControlState() {
    }

    public synchronized int origin() {
        return this.origin;
    }

    public synchronized int depthMode() {
        return this.depthMode;
    }

    public synchronized long acceptedCount() {
        return this.accepted;
    }

    public synchronized long refusedCount() {
        return this.refused;
    }

    /**
     * Applies one {@code glClipControl} call.
     *
     * @return true when the state took the call; false when the call was refused (counted,
     * warned, state unchanged) because the origin contradicts the converter's row order or an
     * enum value is not one GL defines
     */
    public boolean clipControl(int origin, int depthMode) {
        String refusal = null;
        int refusalKind = 0;
        boolean warn;
        synchronized (this) {
            if (origin == UPPER_LEFT) {
                refusal = "GL_UPPER_LEFT contradicts the converter's GL row order";
                refusalKind = WARNED_UPPER_LEFT;
            } else if (origin != LOWER_LEFT) {
                refusal = "unknown clip origin 0x" + Integer.toHexString(origin);
                refusalKind = WARNED_UNKNOWN_ORIGIN;
            } else if (depthMode != NEGATIVE_ONE_TO_ONE && depthMode != ZERO_TO_ONE) {
                refusal = "unknown clip depth mode 0x" + Integer.toHexString(depthMode);
                refusalKind = WARNED_UNKNOWN_DEPTH_MODE;
            }
            if (refusal == null) {
                this.origin = origin;
                this.depthMode = depthMode;
                this.accepted++;
                return true;
            }
            this.refused++;
            warn = (this.warnedRefusalKinds & refusalKind) == 0;
            this.warnedRefusalKinds |= refusalKind;
        }
        if (warn) {
            GlCompatLog.LOGGER.warn("glClipControl refused ({}): origin=0x{} depthMode=0x{}; state unchanged"
                            + " (further refusals of this kind are counted, not warned)",
                    refusal, Integer.toHexString(origin), Integer.toHexString(depthMode));
        }
        return false;
    }

    /** The verify-summary fragment: the state in force and the counted refusals beside it. */
    public synchronized String clipControlSummary() {
        return "clipOrigin=0x" + Integer.toHexString(this.origin)
                + " clipDepthMode=0x" + Integer.toHexString(this.depthMode)
                + " clipControlAccepted=" + this.accepted
                + " clipControlRefused=" + this.refused
                + " clipControlRefusalWarnings=" + Integer.bitCount(this.warnedRefusalKinds);
    }

    /** Restores the GL defaults and clears the counters. For tests only. */
    public synchronized void resetForTest() {
        this.origin = LOWER_LEFT;
        this.depthMode = NEGATIVE_ONE_TO_ONE;
        this.accepted = 0;
        this.refused = 0;
        this.warnedRefusalKinds = 0;
    }
}
