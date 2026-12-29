package org.soutalab.facet.vulkan.hud;

import java.util.List;

/**
 * The cycle state machine of the time-distributed HUD redraw (item #429-4): one cached redraw is
 * split by {@link HudPassPartition} into passes sized by measured group cost, one pass is drawn per
 * frame into the {@link HudCacheTarget} back face, and the faces flip only when the last pass of the
 * cycle completes - so a presented face is always a complete HUD, never a half-built one.
 * <p>
 * This is the measured replacement for the blind fixed rotation the design rejected: the partition
 * is recomputed at every cycle start from the {@link HudCostModel}'s per-group costs (the previous
 * cycle's measurements, indexed by group ordinal), and every completed pass feeds its measured wall
 * time back into the model, so the split follows the mod's actual drawing cost instead of a declared
 * bucket layout. A group sequence whose shape changed (different group count) restarts the cycle:
 * ordinals from the old sequence would name different work.
 * <p>
 * Invalidation is immediate and cheap: {@link #invalidate()} abandons the in-progress cycle (the
 * front face keeps presenting the last complete image) and the next {@link #beginFrame()} starts a
 * fresh cycle on the next frame - there is no frame of delay, because the redraw starts at once and
 * the stale-but-complete front face is what covers the frames the rebuild spans. The one exception
 * is {@link #invalidateCoalesced()}, for state that can change again on the very next tick: it lets
 * the in-flight cycle finish and queues exactly one fresh cycle behind the flip, because abandoning
 * a multi-pass cycle on every tick restarts it at pass 0 forever whenever a tick spans fewer frames
 * than the cycle has passes.
 * <p>
 * The scheduler is pure state and arithmetic: the caller owns the clock and the drawing. It reports
 * which face to build into and which pass range to draw; it never touches Vulkan itself, which is
 * what lets the contract test drive whole cycles without a GPU.
 */
public final class HudScheduler {

    /** Why a cycle (re)started, for the census line. */
    public enum StartReason {
        FIRST,
        COMPLETED_CYCLE,
        INVALIDATED,
        SEQUENCE_CHANGED,
        BUDGET_CHANGED
    }

    private final HudCostModel costModel = new HudCostModel();
    private final long fallbackGroupNanos;
    private long budgetNanos;
    private final int maxPasses;

    private List<HudPassPartition.Range> partition = List.of();
    private int groupCount;
    private int nextPass;
    private boolean cycleActive;
    private int frontFace = HudCacheTarget.FRONT;
    private long cyclesCompleted;
    private long cyclesAbandoned;
    private StartReason lastStartReason = StartReason.FIRST;
    private boolean startPending = true;
    /** A coalesced invalidation landed mid-cycle: restart once, right after this cycle flips. */
    private boolean restartAfterCycle;
    /**
     * The #3410 redraw gate: deferrable cycle starts (fingerprint invalidation, bounded
     * refresh) are capped at the measured display refresh the caller passes to
     * {@link #beginFrame(int, long[], long, long)}. Gating at cycle start - not at
     * invalidation - is what makes start-to-start spacing the guarantee, including a
     * coalesced restart queued behind a flip. A gated start is not consumed: the caller
     * presents the completed front face on that HIT frame and the start stays pending.
     */
    private final HudRefreshGate redrawGate = new HudRefreshGate();
    /** The next start bypasses the gate: structural/config/budget/sequence changes. */
    private boolean nextStartBypass = true;
    private long gatedCycleStarts;

    /**
     * @param fallbackGroupNanos the per-group cost used before any measurement exists (the census'
     *                           fitted slope); must be &gt; 0
     * @param budgetNanos        one frame's redraw budget; &lt;= 0 means a single pass per cycle
     * @param maxPasses          the cap on passes per cycle; &lt; 1 is read as 1
     */
    public HudScheduler(long fallbackGroupNanos, long budgetNanos, int maxPasses) {
        this.fallbackGroupNanos = Math.max(1L, fallbackGroupNanos);
        this.budgetNanos = budgetNanos;
        this.maxPasses = Math.max(1, maxPasses);
    }

    public HudCostModel costModel() {
        return this.costModel;
    }

    /** {@return the face the presented (complete) image lives on}. */
    public int frontFace() {
        return this.frontFace;
    }

    /** {@return the face the in-progress cycle builds into: always the other face}. */
    public int backFace() {
        return this.frontFace == HudCacheTarget.FRONT ? HudCacheTarget.BACK : HudCacheTarget.FRONT;
    }

    public boolean cycleActive() {
        return this.cycleActive;
    }

    public long cyclesCompleted() {
        return this.cyclesCompleted;
    }

    public long cyclesAbandoned() {
        return this.cyclesAbandoned;
    }

    /** {@return deferrable cycle starts the #3410 redraw gate has held to a later frame}. */
    public long gatedCycleStarts() {
        return this.gatedCycleStarts;
    }

    public StartReason lastStartReason() {
        return this.lastStartReason;
    }

    /** {@return the current cycle's partition, or an empty list while no cycle is planned}. */
    public List<HudPassPartition.Range> partition() {
        return this.partition;
    }

    /**
     * Marks the cached image stale: the in-progress cycle is abandoned and a fresh one starts at the
     * next {@link #beginFrame()}. The front face is untouched, so presentation never shows a hole.
     */
    public void invalidate() {
        if (this.cycleActive) {
            this.cyclesAbandoned++;
        }
        this.cycleActive = false;
        this.startPending = true;
        this.restartAfterCycle = false;
        this.nextStartBypass = true;
        this.lastStartReason = StartReason.INVALIDATED;
    }

    /**
     * Marks the cached image stale without abandoning a cycle already in flight: the cycle runs
     * to its flip (the front face presents the last complete image throughout either way, so no
     * presentation delay is added), and exactly one fresh cycle starts at the next
     * {@link #beginFrame()} after the flip, capturing the newest state. Repeated calls during one
     * cycle still queue only that one restart. With no cycle in flight this is
     * {@link #invalidate()}: the fresh cycle starts at the next frame, zero frames of delay.
     * <p>
     * This is the fingerprint path. Several fingerprint fields change on consecutive ticks in
     * ordinary play (air while underwater, the hurt-time countdown, saturation and health drift,
     * a ticking scoreboard), and a tick is 50 ms: at any frame rate below 20 fps per pass, a
     * hard invalidation per tick abandons every multi-pass cycle before its last pass, so the
     * front face never flips and pass 0 is recaptured every frame - the same starvation
     * {@link #requestRefresh()} already guards against on the refresh path. Structural changes
     * (resize, world, screen, pack) must keep using {@link #invalidate()}: they invalidate the
     * passes already captured, not just their freshness.
     */
    public void invalidateCoalesced() {
        if (!this.cycleActive) {
            // Deferrable start: unlike invalidate(), this must not claim the gate
            // bypass - but it must not clear a bypass a structural change already
            // queued either, so the flag is left exactly as it stands.
            this.startPending = true;
            this.restartAfterCycle = false;
            this.lastStartReason = StartReason.INVALIDATED;
            return;
        }
        this.restartAfterCycle = true;
    }

    /** Changes the per-frame budget; the next cycle is planned against the new budget. */
    public void setBudgetNanos(long budgetNanos) {
        if (budgetNanos != this.budgetNanos) {
            this.budgetNanos = budgetNanos;
            if (this.cycleActive) {
                this.cyclesAbandoned++;
            }
            this.cycleActive = false;
            this.startPending = true;
            this.restartAfterCycle = false;
            this.nextStartBypass = true;
            this.lastStartReason = StartReason.BUDGET_CHANGED;
        }
    }

    /**
     * Starts a cycle when one is due and returns the pass to draw this frame.
     *
     * @param groupCount         how many groups the current HUD group sequence holds
     * @param observedGroupNanos per-group costs measured for this sequence's ordinals, or null
     * @return the pass range to draw into {@link #backFace()} this frame, or null when no cycle is
     *         due (the caller presents the front face and draws the HUD live elements only)
     */
    public HudPassPartition.Range beginFrame(int groupCount, long[] observedGroupNanos) {
        return beginFrame(groupCount, observedGroupNanos, 0L, 0L);
    }

    /**
     * As {@link #beginFrame(int, long[])}, with the #3410 redraw gate: a deferrable
     * cycle start inside {@code intervalNanos} of the previous start returns null
     * without consuming the pending start, so the caller presents the front face and
     * the repaint begins on the first frame at or after the display interval. An
     * interval that does not read as a measured refresh (0, absurd) is uncapped, the
     * first cycle is never gated, and a bypass start (structural/config/budget/
     * sequence) always starts and anchors the next window.
     */
    public HudPassPartition.Range beginFrame(int groupCount, long[] observedGroupNanos,
                                             long nowNanos, long intervalNanos) {
        if (groupCount <= 0) {
            return null;
        }
        if (this.cycleActive && groupCount != this.groupCount) {
            this.cyclesAbandoned++;
            this.cycleActive = false;
            this.startPending = true;
            this.restartAfterCycle = false;
            this.nextStartBypass = true;
            this.lastStartReason = StartReason.SEQUENCE_CHANGED;
        }
        if (!this.cycleActive) {
            if (!this.startPending && this.cyclesCompleted > 0) {
                return null;
            }
            if (this.cyclesCompleted > 0 && !this.nextStartBypass
                    && !this.redrawGate.due(nowNanos, intervalNanos)) {
                this.gatedCycleStarts++;
                return null;
            }
            this.nextStartBypass = false;
            this.redrawGate.markDrawn(nowNanos);
            long[] costs = observedGroupNanos;
            if (costs == null && this.costModel.groupNanos() > 0L) {
                costs = uniformCosts(groupCount, this.costModel.groupNanos());
            }
            this.partition = HudPassPartition.partition(
                    groupCount, costs, this.fallbackGroupNanos, this.budgetNanos, this.maxPasses);
            this.groupCount = groupCount;
            this.nextPass = 0;
            this.cycleActive = true;
            this.startPending = false;
            if (this.restartAfterCycle) {
                // The restart a coalesced invalidation queued behind the previous flip.
                this.restartAfterCycle = false;
                this.lastStartReason = StartReason.INVALIDATED;
            } else if (this.cyclesCompleted == 0L && this.cyclesAbandoned == 0L) {
                this.lastStartReason = StartReason.FIRST;
            }
        }
        return this.partition.get(this.nextPass);
    }

    boolean lastPass() {
        return cycleActive && nextPass + 1 == partition.size();
    }

    /**
     * Files one drawn pass. When it was the cycle's last pass the faces flip - the back face becomes
     * the presented one - and the cycle closes; the next cycle starts only when {@link #invalidate()}
     * or a refresh request asks for one (see {@link #requestRefresh()}).
     *
     * @param nanos the pass' measured wall time; non-positive samples are ignored by the model
     */
    public void completePass(long nanos) {
        if (!this.cycleActive) {
            return;
        }
        HudPassPartition.Range range = this.partition.get(this.nextPass);
        this.costModel.observe(this.nextPass, range.size(), nanos);
        this.nextPass++;
        if (this.nextPass >= this.partition.size()) {
            this.frontFace = backFace();
            this.cycleActive = false;
            this.cyclesCompleted++;
            this.lastStartReason = StartReason.COMPLETED_CYCLE;
            if (this.restartAfterCycle) {
                // State changed again while this cycle captured: one fresh cycle follows the
                // flip at once. The flag stays set until beginFrame consumes it, so the census
                // names the restart INVALIDATED rather than the completion before it.
                this.startPending = true;
            }
        }
    }

    /**
     * Asks for a fresh cycle at the next frame (the periodic tick refresh path). A refresh that
     * lands while a cycle is already rebuilding does not queue another one behind it: the cycle
     * in flight is itself the fresh capture, and re-pending here is what closed every HIT frame
     * on leg1071b (the next cycle started the frame after the previous one flipped, so element
     * skipping never engaged and the cache was pure capture-plus-composite overhead).
     */
    public void requestRefresh() {
        if (!this.cycleActive) {
            this.startPending = true;
        }
    }

    /** {@return whether a fresh cycle will start at the next {@link #beginFrame()} call}. */
    public boolean refreshPending() {
        return this.startPending || this.cycleActive;
    }

    private static long[] uniformCosts(int groupCount, long groupNanos) {
        long[] costs = new long[groupCount];
        java.util.Arrays.fill(costs, groupNanos);
        return costs;
    }
}
