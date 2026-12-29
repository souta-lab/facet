package org.soutalab.facet.vulkan.hud;

/**
 * The redraw deadline for the non-interactive cached HUD class (#3410): a retained
 * face is rebuilt at most once per display refresh interval, however fast the world renders.
 * Pure state and arithmetic beside {@link HudScheduler} - the caller owns the clock, the
 * measured interval, and the drawing; {@link HudCacheRuntime} consults it at rebuild
 * initiation, so cached-element redraw is capped while the front face keeps presenting.
 * <p>
 * The interval is the measured display refresh only
 * ({@code FacetFramePacing.measuredRefreshIntervalNanos()}), never a pacing target: the
 * player cap, idle cap, divisor, and FIFO stand-down are presentation semantics, and coupling
 * a redraw cap to them would slow the HUD for reasons that have nothing to do with what the
 * display can show. An unknown, non-positive, or absurd interval means uncapped - today's
 * behaviour - never a guessed fixed cap: a cap invented from a bad reading would throttle
 * redraws below what the panel displays, which is the one failure this gate must not have.
 * <p>
 * Peeking ({@link #due}) moves no state; only {@link #markDrawn} anchors the next window, so
 * an invalidation or interactive bypass draw - which never consults the gate - still anchors
 * the capped window that follows it. The deadline is recomputed from the last draw on every
 * call, so an interval shrink or grow mid-window (a window move to another panel) re-anchors
 * the deadline instead of resetting it. Render-thread confined, like the scheduler.
 */
public final class HudRefreshGate {

    /** The shortest interval that still reads as a display refresh: 1 ms, a 1000 Hz panel. */
    static final long MIN_INTERVAL_NANOS = 1_000_000L;
    /** The longest interval that still reads as a display refresh: 100 ms, a 10 Hz panel. */
    static final long MAX_INTERVAL_NANOS = 100_000_000L;

    private long lastDrawNanos;
    private boolean drawn;

    /** {@return whether {@code intervalNanos} reads as a measured display refresh interval}. */
    static boolean facet$validInterval(long intervalNanos) {
        return intervalNanos >= MIN_INTERVAL_NANOS && intervalNanos <= MAX_INTERVAL_NANOS;
    }

    /**
     * {@return whether a redraw is due at {@code nowNanos}}: the first draw always is, and
     * after a recorded draw the next one is due at {@code lastDraw + intervalNanos}, boundary
     * inclusive, so a redraw landing exactly on the refresh tick is not held a whole extra
     * interval. An interval that does not read as a measured refresh is always due (uncapped).
     * A clock reading before the last draw is not due early. Moves no state.
     */
    public boolean due(long nowNanos, long intervalNanos) {
        if (!facet$validInterval(intervalNanos) || !this.drawn) {
            return true;
        }
        return nowNanos >= this.lastDrawNanos
                && nowNanos - this.lastDrawNanos >= intervalNanos;
    }

    /** Records a redraw at {@code nowNanos}, anchoring the next capped window to it. */
    public void markDrawn(long nowNanos) {
        this.lastDrawNanos = nowNanos;
        this.drawn = true;
    }

    /** Forgets the last draw, so the next redraw is due at once (element lifecycle restart). */
    public void reset() {
        this.drawn = false;
        this.lastDrawNanos = 0L;
    }
}
