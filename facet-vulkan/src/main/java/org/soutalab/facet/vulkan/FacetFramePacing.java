package org.soutalab.facet.vulkan;

import org.lwjgl.sdl.SDL_DisplayMode;
import org.lwjgl.sdl.SDLVideo;
import org.soutalab.facet.core.DebugProps;

/**
 * The GL-less frame cap, applied at the point the game's own limiter used to sleep.
 * <p>
 * With VSync off the present mode is MAILBOX and the delivered rate is whatever a frame costs, so the interval jitters
 * with it - read as stutter at any average rate. VSync on (FIFO) already blocks in the presentation engine, so the
 * regular pacing stands down there: sleeping on top of FIFO would only add a refresh interval of latency. The one
 * exception is an engaged idle cap below the display's refresh rate (FP-2, ruling 4.3): FIFO delivers the refresh
 * rate, never anything slower, so a cap the player explicitly asked for - an unfocused window held to 10-30 fps -
 * would never bind at all unless this class sleeps toward it. Under FIFO the class therefore sleeps only toward
 * an engaged cap that is slower than the refresh rate, and toward nothing else.
 * <p>
 * The call site matters. It used to run at the top of the present, i.e. before the frame was handed to the compositor,
 * which pushed every frame back by the sleep. The call runs right after {@code updateDisplay} inside the game loop -
 * which is after the swap - so the cap sleeps after the frame is out rather than in front of it. It originally rode
 * the game's own {@code Display.sync} call at the loop's tail, but vanilla only makes that call below the frame-limit
 * option's maximum, so at the "max" setting the sleep - and with it the idle cap - never happened (item 388's
 * acceptance defect, measured in the item 522 legs); the loop-side call after {@code updateDisplay} is reached on
 * every frame at every setting.
 * <p>
 * In a world the cap is the player's own frame limit: pacing every capped run to the display's refresh instead
 * ignored the setting - a 120 fps limit ran at 60 on a 60 Hz display (Intel world leg, framerate 120: 16.56 ms
 * intervals against Celeritas' 8.33 ms), and a limit below the refresh rate was exceeded. Out of a world the game asks
 * for 30 fps, and there the refresh rate stays the target so the menus do not run at half the display's rate.
 * {@code -Dfacet.vulkan.paceToRefresh=false} turns it off.
 * <p>
 * The idle cap (item 388, the FPS Reducer mechanism in Facet's own shape) lowers that target while the window is
 * unfocused or no keyboard/mouse input has arrived for a while: the effective target is
 * {@code min(player target, cap)}, so the cap can only ever slow a run, never speed one up, and input restores the
 * full rate on the next frame because the cap is recomputed from the last-input timestamp on every call. It is
 * <b>off unless the player turns it on</b> in the video settings: the headless fixture has neither focus nor input,
 * so a default-on cap would silently cap every validation and KPI leg. When the option is on, one
 * {@code FACET_IDLE_CAP} line is printed and the validation report carries the state as its {@code idleCap}
 * property, so a leg always names whether it ran capped.
 * <p>
 * No wait is one long park (FP-3): a wait is slept in slices of at most {@link #MAX_PARK_SLICE_NANOS}, and a
 * cap-driven wait carries a wake probe - focus regained for the unfocused branch, fresh input for the idle
 * branch - that is re-checked between slices, so the return the cap was waiting out ends the sleep within one
 * slice instead of at the end of a 100 ms park. A wake drops the pacing schedule, and the next call re-anchors
 * against the live state.
 */
public final class FacetFramePacing {
    private static final boolean ENABLED = facet$switchEnabled(
            System.getProperty("facet.vulkan.paceToRefresh", "true"));

    /**
     * Whether a written switch value leaves the seat enabled: only an ASCII
     * any-case {@code false} disables it, ignoring surrounding ASCII
     * whitespace like every other {@code facet.*} switch ({@link DebugProps}).
     * {@code String.equalsIgnoreCase} also folds Unicode case, so a long-s
     * spelling (fal\u017fe) disabled frame pacing instead of reading as an
     * unrecognised value and staying enabled like any other mistyped opt-out;
     * a control- or Unicode-padded {@code false} is likewise unrecognised and
     * stays enabled. Pure and package-private so the contract test can drive
     * it; the switch itself is read once into {@link #ENABLED} at class load.
     */
    static boolean facet$switchEnabled(String value) {
        return value == null || !asciiEqualsIgnoreCase("false", asciiTrim(value));
    }

    /** Trims ASCII whitespace only; a control pad is not switch whitespace. */
    private static String asciiTrim(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isAsciiWhitespace(value.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\u000b' || c == '\f';
    }

    private static boolean asciiEqualsIgnoreCase(String expected, String value) {
        if (value == null || value.length() != expected.length()) {
            return false;
        }
        for (int i = 0; i < expected.length(); i++) {
            char a = expected.charAt(i);
            char b = value.charAt(i);
            if (a >= 'A' && a <= 'Z') {
                a = (char) (a + ('a' - 'A'));
            }
            if (b >= 'A' && b <= 'Z') {
                b = (char) (b + ('a' - 'A'));
            }
            if (a != b) {
                return false;
            }
        }
        return true;
    }

    /**
     * The video settings screen's pace-to-refresh override, or null when unset: the
     * property above stays the leg seat, and the setting wins while it is pushed.
     */
    private static volatile Boolean pacingEnabledOverride;

    public static void setPacingEnabledOverride(Boolean enabled) {
        pacingEnabledOverride = enabled;
        // The push is one of the latch's inputs: the next pacingEnabled() re-resolves
        // against it instead of waiting out the recheck cadence.
        pacingSwitchDirty = true;
    }

    /**
     * The longest the latched {@link #pacingEnabled()} answer may stand before it is re-resolved
     * (PERF-SCOUT6 F-2b, 2026-12-07). The answer's only movable input besides the settings override
     * is the {@code facet.vulkan.paceToRefresh} launch property, and no seat in a running JVM
     * rewrites a launch property - the settings screen pushes through the override, which dirties
     * the latch immediately - so the latch is bounded exactly like the refresh interval's (BH16-1):
     * the per-frame call re-reads the property at most once per this interval instead of on every
     * frame. A property set programmatically mid-run (a test, a debugger) is honoured within one
     * cadence rather than on the next frame; that is the whole of the behavioural difference.
     */
    static final long SWITCH_RECHECK_NANOS = 1_000_000_000L;
    /** {@link System#nanoTime()} of the last pacing-switch resolution; 0 means never resolved. */
    private static long lastSwitchResolveNanos;
    /** Set by the override's setter: the next {@link #pacingEnabled()} re-resolves at once. */
    private static volatile boolean pacingSwitchDirty = true;
    /** The latched answer. */
    private static boolean latchedPacingEnabled;

    public static boolean pacingEnabled() {
        long now = System.nanoTime();
        if (pacingSwitchDirty || facet$switchRecheckDue(lastSwitchResolveNanos, now)) {
            lastSwitchResolveNanos = now;
            pacingSwitchDirty = false;
            // A launch line that named the property keeps the last word over the
            // settings value pushed at startup (the A/B seat stays a seat).
            if (System.getProperty("facet.vulkan.paceToRefresh") != null) {
                latchedPacingEnabled = ENABLED;
            } else {
                Boolean override = pacingEnabledOverride;
                latchedPacingEnabled = override != null ? override.booleanValue() : ENABLED;
            }
        }
        return latchedPacingEnabled;
    }

    /**
     * {@return whether the latched pacing switch is due for a re-resolution}: the first resolution
     * is always due; after that, one re-resolution per {@link #SWITCH_RECHECK_NANOS}. Pure, so the
     * boundary is the one the contract tests pin.
     */
    static boolean facet$switchRecheckDue(long lastResolveNanos, long nowNanos) {
        return lastResolveNanos == 0L || nowNanos - lastResolveNanos >= SWITCH_RECHECK_NANOS;
    }
    private static long intervalNanos = 1_000_000_000L / 60L;
    private static long nextFrameNanos;

    // Divisor pacing (issue #1563, design call 2026-12-12): when the effective target is the
    // refresh interval itself and a frame persistently costs more than that interval, the sleep
    // target becomes the smallest divisor interval the frame actually fits (interval x2, x3, ...),
    // so the delivered cadence is even instead of missing vsyncs at random. Hysteresis, tuned
    // from the #1563 measurements on a 240 Hz panel (menu cost ~6.2-6.7 ms against a 4.17 ms
    // interval, divisor 2): the cost EMA (weight 1/30) steps the divisor down after
    // DIVISOR_DOWN_STREAK_FRAMES consecutive frames above the current divisor interval by more
    // than 5%, choosing the smallest divisor whose interval covers the EMA with 15% headroom;
    // it steps back up one divisor at a time only after ~2 s of EMA below 75% of the next-lower
    // divisor interval. A divisor change re-anchors the schedule; otherwise the deadline
    // advances by exactly one divisor interval (see facet$advanceDeadline). The FIFO divisor
    // sleep is a
    // separate seat (debug property, default OFF, item 2 below): with it off, under FIFO this
    // class stands down exactly as before. -Dfacet.vulkan.paceDivisor=false opts out.
    private static final boolean DIVISOR_ENABLED = facet$divisorSwitchEnabled(
            System.getProperty("facet.vulkan.paceDivisor", "true"));

    /**
     * Whether a written {@code facet.vulkan.paceDivisor} value leaves
     * divisor pacing enabled: only an ASCII any-case {@code false} opts
     * out (surrounding ASCII whitespace ignored), through the same
     * ASCII-only comparison as the pace-to-refresh
     * switch above. {@code String.equalsIgnoreCase} also folds Unicode
     * case, so a long-s spelling (fal\u017fe) disabled divisor pacing
     * instead of reading as an unrecognised value and staying enabled.
     * Pure and package-private so the contract test can drive it; the
     * switch itself is read once into {@link #DIVISOR_ENABLED} at class
     * load.
     */
    static boolean facet$divisorSwitchEnabled(String value) {
        return facet$switchEnabled(value);
    }
    // FIFO divisor sleep (issue #1563 item 2, ruling point 3): under FIFO the divisor seat
    // above still stands down by default - the WSI quantizes delivery to the refresh rate and
    // sleeping on top was not to be shipped on assumption. Behind
    // -Dfacet.vulkan.paceDivisorFifo=true (default OFF) the refresh seat under FIFO feeds the
    // same divisor tracker and, only once sustained misses have engaged a divisor above 1,
    // sleeps toward the divisor interval so submission aligns to every Nth vsync instead of
    // missing at random. While the divisor is 1 the FIFO stand-down is unchanged, so the seat
    // adds no latency to frames that fit the refresh interval. The A/B on a high-refresh panel
    // decides whether this ever becomes a default; until then it is a measurement seat only.
    // Scope: this seat is the refresh target only - pace(0), out of a world (menu/HUD). In a
    // world the call site passes the player's limit or -1, never 0, so in-world FIFO is parked
    // by construction until frame cost comes down. Splash/loading keeps its existing zero-sleep
    // gate throttle and gets no sleep seat here: the item-4 split ruling found the loading seats
    // have no backlog-depth signal and no per-seat tracker, so the no-starvation condition
    // cannot be guaranteed there; the divisor half stays with menu/HUD only.
    private static final boolean DIVISOR_FIFO_PROPERTY = DebugProps.bool("facet.vulkan.paceDivisorFifo");
    /** Test seam override for the FIFO divisor property; null means the property rules. */
    private static volatile Boolean divisorFifoOverride;

    /** {@return whether the FIFO divisor sleep seat is armed} (the {@code facet.vulkan.paceDivisorFifo} property, default OFF). */
    public static boolean divisorFifoEnabled() {
        Boolean override = divisorFifoOverride;
        return override != null ? override.booleanValue() : DIVISOR_FIFO_PROPERTY;
    }

    /** Test seam: arms or disarms the FIFO divisor seat without a launch property. Production code never calls this. */
    static void facet$setDivisorFifoEnabledForTest(boolean enabled) {
        divisorFifoOverride = enabled;
    }

    /**
     * {@return whether the FIFO divisor seat sleeps on this frame}: only while the seat is
     * armed and sustained misses have engaged a divisor above 1. Divisor 1 is the plain FIFO
     * stand-down - the frame fits the refresh interval and the WSI already delivers it evenly.
     * Pure, so the boundary is the one the contract tests pin.
     */
    static boolean facet$fifoDivisorSleepEngaged(boolean seatArmed, int engagedDivisor) {
        return seatArmed && engagedDivisor > 1;
    }
    static final int DIVISOR_DOWN_STREAK_FRAMES = 30;
    /** Sustained headroom required before stepping back up: ~2 s at the divided cadence. */
    static final long DIVISOR_UP_HEADROOM_NANOS = 2_000_000_000L;
    private static int divisor = 1;
    private static long divisorCostEmaNanos;
    private static int divisorDownStreak;
    private static int divisorUpStreak;
    private static long lastDivisorCallNanos;
    private static boolean measuredRefresh;
    private static int peakDivisor = 1;
    private static long dividedFrames;

    static int sampleWork(long now, long refresh, boolean measured) {
        if (!measured || !DIVISOR_ENABLED) {
            divisorChangedOnLastUpdate = false;
            lastDivisorCallNanos = 0L;
            return 1;
        }
        long cost = lastDivisorCallNanos == 0L ? 0L : now - lastDivisorCallNanos;
        lastDivisorCallNanos = now;
        int selected = facet$updateDivisor(cost, refresh);
        if (selected > 1) {
            peakDivisor = Math.max(peakDivisor, selected);
            dividedFrames++;
        }
        return selected;
    }

    static void finishRefreshWait(long now) {
        // The next observation starts after our own sleep. Counting the sleep as
        // work makes an otherwise idle menu unable to climb back to refresh.
        if (lastDivisorCallNanos != 0L) lastDivisorCallNanos = now;
    }

    private static boolean divisorChangedOnLastUpdate;

    /** {@return whether divisor pacing is enabled} (the {@code facet.vulkan.paceDivisor} property). */
    public static boolean divisorPacingEnabled() {
        return DIVISOR_ENABLED;
    }

    /** {@return the currently engaged divisor} (1 = plain refresh pacing). */
    public static int currentDivisor() {
        return divisor;
    }

    /** {@return the divisor pacing state in one line}, for the validation report's {@code paceDivisor} property. */
    public static String paceDivisorStatus() {
        if (!DIVISOR_ENABLED) {
            return "disabled";
        }
        return "enabled divisor=" + divisor + " costEmaMs=" + (divisorCostEmaNanos / 1_000_000L)
                + "." + ((divisorCostEmaNanos / 100_000L) % 10L)
                + " refreshSource=" + (measuredRefresh ? "SDL" : "fallback")
                + " peakDivisor=" + peakDivisor + " dividedFrames=" + dividedFrames
                + " fifoDivisor=" + (divisorFifoEnabled() ? "armed" : "off");
    }

    /**
     * {@return the smallest divisor whose interval fits {@code frameCostNanos}}: 1 while the cost
     * fits the refresh interval itself. Pure, so the boundary is the one the contract tests pin.
     */
    static int facet$smallestFittingDivisor(long frameCostNanos, long refreshIntervalNanos) {
        if (refreshIntervalNanos <= 0L || frameCostNanos <= refreshIntervalNanos) {
            return 1;
        }
        long d = (frameCostNanos + refreshIntervalNanos - 1L) / refreshIntervalNanos;
        return d > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) d;
    }

    /**
     * Feeds one frame's cost into the divisor tracker and {@return the divisor in force after the
     * update}. The EMA (1/30 weight, ~0.5 s at menu rates) smooths single spikes; the streaks are
     * the hysteresis, so one slow frame never moves the target and recovery is deliberately
     * slower than the step down. Sets {@link #divisorChangedOnLastUpdate} when the divisor
     * moved, so the caller re-anchors.
     */
    static int facet$updateDivisor(long frameCostNanos, long refreshIntervalNanos) {
        divisorChangedOnLastUpdate = false;
        if (!DIVISOR_ENABLED || refreshIntervalNanos <= 0L || frameCostNanos <= 0L) {
            return divisor;
        }
        // Warmed up from zero rather than seeded with the first frame: a single spike then
        // contributes only 1/30 of its cost and can never engage a divisor on its own, while a
        // sustained menu cost still crosses the step-down threshold within ~0.5 s.
        divisorCostEmaNanos += (frameCostNanos - divisorCostEmaNanos) / 30L;
        long currentTarget = refreshIntervalNanos * (long) divisor;
        if (divisorCostEmaNanos * 20L > currentTarget * 21L) {
            // Cost EMA above the current divisor interval by more than 5%, sustained.
            divisorUpStreak = 0;
            if (++divisorDownStreak >= DIVISOR_DOWN_STREAK_FRAMES) {
                // Smallest divisor whose interval covers the EMA with 15% headroom, so the
                // p95-p50 spread still lands inside the slot.
                divisor = facet$smallestFittingDivisor(
                        divisorCostEmaNanos * 115L / 100L, refreshIntervalNanos);
                divisorDownStreak = 0;
                divisorChangedOnLastUpdate = true;
            }
        } else if (divisor > 1
                && divisorCostEmaNanos * 4L < (long) (divisor - 1) * refreshIntervalNanos * 3L) {
            // Cost EMA below 75% of the next-lower divisor interval, sustained ~2 s: the
            // headroom the p95 needs to fit that interval before stepping back up.
            divisorDownStreak = 0;
            if (++divisorUpStreak >= facet$divisorUpStreakFrames(divisor, refreshIntervalNanos)) {
                divisor--;
                divisorUpStreak = 0;
                divisorChangedOnLastUpdate = true;
            }
        } else {
            divisorDownStreak = 0;
            divisorUpStreak = 0;
        }
        return divisor;
    }

    /**
     * {@return the frames at the divided cadence spanning {@link #DIVISOR_UP_HEADROOM_NANOS}}:
     * while divided, frames arrive one divisor interval apart, so the ~2 s of sustained
     * headroom is that span divided by the divisor interval (240 frames at divisor 2 on a
     * 240 Hz panel, 60 at divisor 2 on a 60 Hz panel). Pure, so the boundary is the one the
     * contract tests pin.
     */
    static int facet$divisorUpStreakFrames(int engagedDivisor, long refreshIntervalNanos) {
        long dividedInterval = refreshIntervalNanos * (long) Math.max(1, engagedDivisor);
        if (dividedInterval <= 0L) {
            return 1;
        }
        // Nearest frame: the integer refresh interval truncates (1e9/240 = 4166666 ns), and
        // a ceiling would read that truncation as a whole extra frame of headroom.
        long frames = (DIVISOR_UP_HEADROOM_NANOS + dividedInterval / 2L) / dividedInterval;
        return frames > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) Math.max(1L, frames);
    }

    /**
     * {@return the next deadline on the refresh/divisor seat}: advance by exactly one divisor
     * interval, so a small park overshoot does not drift the phase - re-anchoring on any
     * overshoot cost ~0.7 ms every frame (~9% of rate, the cap-120 legs of #1563: 9.0 ms
     * achieved against an 8.33 ms target). Re-anchor only when behind by more than one whole
     * divisor interval, where phase-locking would burst to recover a stall instead of holding
     * the cadence. Pure, so the boundary is the one the contract tests pin.
     */
    static long facet$advanceDeadline(long nextFrameNanos, long nowNanos, long intervalNanos) {
        if (nowNanos - nextFrameNanos > intervalNanos) {
            return nowNanos + intervalNanos;
        }
        return nextFrameNanos + intervalNanos;
    }
    /** The last per-frame target and its interval, so a constant cap does not pay a division every frame. */
    private static int cachedTargetFps = Integer.MIN_VALUE;
    private static long cachedTargetIntervalNanos;
    private static boolean fifoPacing;
    /**
     * The longest the latched refresh interval may stand before it is re-queried (BH16-1). The
     * answer changes when the window moves to a display with a different refresh rate and when
     * the OS changes a display mode, and neither event has a seat that reaches this class, so
     * the latch is bounded instead: the pacing calls themselves re-query at most once per this
     * interval - one SDL query a second on the callers' own cadence, never on a timer thread
     * and never per frame.
     */
    static final long REFRESH_RECHECK_NANOS = 1_000_000_000L;
    /** {@link System#nanoTime()} of the last refresh query; 0 means never queried. */
    private static long lastRefreshQueryNanos;
    /** Idle-cap configuration, pushed from the video settings by the call site every frame. Off by default. */
    private static volatile boolean idleCapEnabled;
    private static volatile int idleCapUnfocusedFps;
    private static volatile int idleCapIdleFps;
    private static volatile long idleCapDelayNanos;
    private static boolean idleCapAnnounced;
    private static org.lwjgl.sdl.SDL_EventFilter inputWatch;
    /** Set when the event watch could not be installed: the idle branch then never engages. */
    private static boolean inputWatchFailed;
    private static volatile long lastInputNanos;

    /**
     * The longest single park inside one pace wait (FP-3): longer waits are slept in slices of at most
     * this, so a wake probe armed for the wait is re-checked at least this often.
     */
    static final long MAX_PARK_SLICE_NANOS = 16_000_000L;

    /** A return signal sampled between the slices of one wait; see {@link #facet$parkSliced}. */
    interface WakeProbe {
        /** {@return whether the wait should end now, ahead of its deadline} */
        boolean wakeRequested();
    }

    private FacetFramePacing() {
    }

    /**
     * Tells the cap that the presentation engine paces the loop. The regular pacing then stands down -
     * FIFO already delivers the refresh rate - but an engaged idle cap slower than that rate still
     * sleeps here (FP-2), because the presentation engine cannot deliver slower than refresh on its own.
     */
    public static void setFifoPacing(boolean fifo) {
        fifoPacing = fifo;
    }

    /**
     * Hands the idle cap its video-settings values. Called every frame by the call site, so an option change is
     * honoured on the next frame; the one-time announcement and the input watch are installed on the first
     * enabling call only.
     */
    public static void setIdleCapConfig(boolean enabled, int unfocusedFps, int idleFps, int idleDelaySeconds) {
        idleCapEnabled = enabled;
        idleCapUnfocusedFps = unfocusedFps;
        idleCapIdleFps = idleFps;
        idleCapDelayNanos = idleDelaySeconds * 1_000_000_000L;
        if (enabled && !idleCapAnnounced) {
            idleCapAnnounced = true;
            installInputWatchOnce();
            System.out.println("[Facet] FACET_IDLE_CAP enabled unfocusedFps=" + unfocusedFps
                    + " idleFps=" + idleFps + " idleDelaySeconds=" + idleDelaySeconds
                    + " inputWatch=" + (inputWatchFailed ? "unavailable (idle branch off)" : "installed"));
        }
    }

    /** {@return the idle cap's state in one line}, for the validation report's {@code idleCap} property. */
    public static String idleCapStatus() {
        if (!idleCapEnabled) {
            return "disabled";
        }
        return "enabled unfocusedFps=" + idleCapUnfocusedFps + " idleFps=" + idleCapIdleFps
                + " idleDelaySeconds=" + (idleCapDelayNanos / 1_000_000_000L);
    }

    /**
     * Records the last keyboard/mouse input time through an SDL event watch - the same mechanism
     * {@link FacetSdlEventTrace} uses - so the idle branch measures input, not frame activity.
     */
    private static void installInputWatchOnce() {
        if (inputWatch != null || inputWatchFailed) {
            return;
        }
        lastInputNanos = System.nanoTime();
        try {
            inputWatch = org.lwjgl.sdl.SDL_EventFilter.create((userdata, event) -> {
                int type = org.lwjgl.system.MemoryUtil.memGetInt(event);
                if (type == org.lwjgl.sdl.SDLEvents.SDL_EVENT_KEY_DOWN
                        || type == org.lwjgl.sdl.SDLEvents.SDL_EVENT_KEY_UP
                        || type == org.lwjgl.sdl.SDLEvents.SDL_EVENT_TEXT_INPUT
                        || type == org.lwjgl.sdl.SDLEvents.SDL_EVENT_MOUSE_MOTION
                        || type == org.lwjgl.sdl.SDLEvents.SDL_EVENT_MOUSE_BUTTON_DOWN
                        || type == org.lwjgl.sdl.SDLEvents.SDL_EVENT_MOUSE_BUTTON_UP
                        || type == org.lwjgl.sdl.SDLEvents.SDL_EVENT_MOUSE_WHEEL) {
                    lastInputNanos = System.nanoTime();
                }
                return true;
            });
            org.lwjgl.sdl.SDLEvents.SDL_AddEventWatch(inputWatch, 0L);
        } catch (RuntimeException | LinkageError failed) {
            // No SDL event watch on this build: the unfocused branch still works, the idle branch stays off
            // rather than capping a player whose input it cannot see.
            inputWatch = null;
            inputWatchFailed = true;
        }
    }

    /** {@return whether the SDL window lacks input focus or is minimized}; unknown focus never caps. */
    private static boolean windowUnfocused() {
        long window = FacetWindow.sdlWindowPointer();
        if (window == 0L) {
            return false;
        }
        try {
            long flags = SDLVideo.SDL_GetWindowFlags(window);
            return (flags & SDLVideo.SDL_WINDOW_INPUT_FOCUS) == 0L
                    || (flags & SDLVideo.SDL_WINDOW_MINIMIZED) != 0L;
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /** {@return the cap that applies right now}, or 0 when no cap applies. */
    private static int activeCapFps() {
        if (windowUnfocused()) {
            return idleCapUnfocusedFps > 0 ? idleCapUnfocusedFps : 0;
        }
        if (inputWatch != null && idleCapDelayNanos > 0L
                && System.nanoTime() - lastInputNanos >= idleCapDelayNanos) {
            return idleCapIdleFps > 0 ? idleCapIdleFps : 0;
        }
        return 0;
    }

    /** Sleeps to the display's refresh interval when nothing else paces the loop. */
    public static void pace() {
        pace(0);
    }

    /**
     * Sleeps to {@code targetFps} when it is positive, to the display's refresh interval when it is 0, when nothing
     * else paces the loop. A negative target is the player's "max" limit - no target at all: the call then sleeps
     * only while an idle cap is engaged, and otherwise leaves the loop exactly as unpaced as the game left it.
     */
    public static void pace(int targetFps) {
        // The loop span's pacing part (q-facet-v040-0713): this call runs after updateDisplay, inside
        // the present-to-boundary interval the span calls outside, so its whole cost - the park slices
        // and their event pumps included - is filed against that interval when the span is measured.
        long outsideStarted = FrameBudgetTimings.outsidePartStarted();
        try {
            if (!pacingEnabled()) {
                return;
            }
            facet$paceWithCap(targetFps, idleCapEnabled ? activeCapFps() : 0);
        } finally {
            FrameBudgetTimings.outsidePacingEnded(outsideStarted);
        }
    }

    /**
     * The pacing decision with the idle cap already evaluated, split from {@link #pace(int)} so the
     * contract tests can drive the decision without an SDL window: {@code capFps} is the cap
     * {@link #activeCapFps()} returned for this frame, or 0 when no cap applies.
     * <p>
     * The FIFO normalization (ruling 4.3) lives here: while the presentation engine paces the loop
     * (FIFO), the wait is 0 - the WSI owns the rate - unless an engaged cap is the binding target
     * and is slower than the display's refresh rate (FP-2). A cap that merely sits above a slower
     * player target binds nothing and changes nothing under FIFO, exactly as without the cap.
     */
    static void facet$paceWithCap(int targetFps, int capFps) {
        boolean capDrives = false;
        if (capFps > 0) {
            // min(player target, cap); a target of 0 asks for the refresh interval, which the cap
            // replaces outright - it is a ceiling, and the refresh rate is above any sane cap. A negative
            // target (the "max" limit) is no target at all, so the cap becomes the target outright.
            targetFps = targetFps > 0 ? Math.min(targetFps, capFps) : capFps;
            capDrives = targetFps == capFps;
        }
        // The FIFO divisor seat (item 2) applies only to the refresh target itself: no cap
        // driving (a cap target is already an even cadence, and the FP-2 branch below owns it)
        // and no player target (a limit below refresh is already even, item 5).
        boolean fifoDivisorSeat = fifoPacing && divisorFifoEnabled() && !capDrives && targetFps == 0;
        if (targetFps != 0 || (fifoPacing && !fifoDivisorSeat)) {
            // An intervening player limit or cap is not a single expensive menu frame.
            lastDivisorCallNanos = 0L;
        }
        if (fifoPacing) {
            if (!fifoDivisorSeat
                    && (!capDrives || !facet$capBindsUnderFifo(capFps, refreshIntervalNanos()))) {
                return;
            }
        } else if (targetFps < 0) {
            // No player target and no idle cap engaged: no sleep, and the schedule below is left untouched,
            // so a cap that engages later starts from the same clean state a first capped frame has always had.
            return;
        }
        long interval;
        if (targetFps > 0) {
            if (targetFps != cachedTargetFps) {
                cachedTargetFps = targetFps;
                cachedTargetIntervalNanos = 1_000_000_000L / targetFps;
            }
            interval = cachedTargetIntervalNanos;
        } else {
            // Refresh target (out of world, no cap driving): the divisor seat. The frame cost is
            // the span since the previous pacing call on this seat; the first call only starts
            // the measurement. A player target or an engaged cap is already an even-cadence
            // target and never enters here (issue #1563 item 5 of the proposal).
            long refresh = refreshIntervalNanos();
            long nowForCost = System.nanoTime();
            int engaged = sampleWork(nowForCost, refresh, measuredRefresh);
            interval = refresh * (long) engaged;
            if (fifoDivisorSeat && !facet$fifoDivisorSleepEngaged(true, engaged)) {
                // FIFO stand-down while the frame fits the refresh interval: the tracker
                // above keeps learning from the delivered cadence, but no sleep is added
                // until sustained misses engage a divisor. The schedule is left untouched;
                // a later engagement re-anchors through the change path below.
                return;
            }
            if (divisorChangedOnLastUpdate) {
                // Re-anchor on every divisor change: the old schedule was built on the old
                // interval and would burst or stall against the new one.
                nextFrameNanos = nowForCost + interval;
                return;
            }
        }
        long now = System.nanoTime();
        if (nextFrameNanos == 0L || (targetFps != 0 && now - nextFrameNanos > interval * 4L)) {
            // First frame anchors. The refresh/divisor seat (target 0) does not take the
            // 4-interval early re-anchor: its deadline discipline below re-anchors only when
            // behind by more than one divisor interval, and a frame that far behind simply
            // does not sleep this call.
            nextFrameNanos = now + interval;
            return;
        }
        long wait = nextFrameNanos - now;
        if (wait > 0L) {
            WakeProbe probe = capDrives ? facet$capWakeProbe() : null;
            if (facet$parkSliced(wait, probe)) {
                // FP-3: the return the slices were watching for arrived mid-wait. The schedule was
                // anchored to a cap that no longer applies; drop it, so the next call re-anchors
                // against the live state instead of sleeping out the cap's remainder first.
                nextFrameNanos = 0L;
                return;
            }
        }
        now = System.nanoTime();
        if (targetFps == 0) {
            finishRefreshWait(now);
            // Deadline discipline (#1563): phase-locked advance by exactly one divisor
            // interval, re-anchoring only when behind by more than one whole interval.
            nextFrameNanos = facet$advanceDeadline(nextFrameNanos, now, interval);
        } else if (now > nextFrameNanos) {
            // Cap/player seat unchanged: catch up rather than carry the overshoot - a coarse
            // timer (Windows sleeps in ticks) can return late, and adding the interval to a
            // target already in the past leaves every later frame late too, which is what
            // makes a capped run burst to recover the lag instead of holding the rate.
            nextFrameNanos = now + interval;
        } else {
            nextFrameNanos += interval;
        }
    }

    /**
     * {@return whether an engaged idle cap must still bind while the presentation engine paces the
     * loop} (FP-2): only a cap slower than the display's refresh rate binds, because FIFO already
     * delivers the refresh rate itself - a cap at or above it is satisfied by the WSI doing nothing.
     * Pure, so the boundary is the one the contract tests pin.
     */
    static boolean facet$capBindsUnderFifo(int capFps, long refreshIntervalNanos) {
        return capFps > 0 && 1_000_000_000L / capFps > refreshIntervalNanos;
    }

    /**
     * {@return the refresh interval of the display the window is on}, re-queried on the
     * {@link #REFRESH_RECHECK_NANOS} cadence (BH16-1); the 60 Hz default stands until SDL has
     * an answer, and a failed re-query keeps the last known interval.
     */
    private static long refreshIntervalNanos() {
        long now = System.nanoTime();
        if (facet$refreshRecheckDue(lastRefreshQueryNanos, now)) {
            lastRefreshQueryNanos = now;
            try {
                SDL_DisplayMode mode = SDLVideo.SDL_GetCurrentDisplayMode(pacingDisplay());
                if (mode != null && mode.refresh_rate() > 1.0F && Float.isFinite(mode.refresh_rate())) {
                    long measured = (long) (1_000_000_000D / mode.refresh_rate());
                    if (measured > 0 && (!measuredRefresh || intervalNanos != measured)) {
                        measuredRefresh = true;
                        intervalNanos = measured;
                        divisor = 1;
                        divisorCostEmaNanos = lastDivisorCallNanos = nextFrameNanos = 0L;
                        divisorUpStreak = divisorDownStreak = 0;
                    }
                }
            } catch (RuntimeException | LinkageError ignored) {
                // No SDL display query here: the last known interval applies.
            }
        }
        return intervalNanos;
    }

    /**
     * {@return whether the latched refresh interval is due for a re-query} (BH16-1): the first
     * query is always due; after that, one query per {@link #REFRESH_RECHECK_NANOS}. Pure, so
     * the boundary is the one the contract tests pin.
     */
    static boolean facet$refreshRecheckDue(long lastQueryNanos, long nowNanos) {
        return lastQueryNanos == 0L || nowNanos - lastQueryNanos >= REFRESH_RECHECK_NANOS;
    }

    /**
     * {@return the display whose refresh rate paces the loop}: the one the window is on, so a
     * mixed-refresh multi-monitor setup paces to the panel the player is looking at; the
     * primary display answers when there is no window to ask, or it names no display.
     */
    private static int pacingDisplay() {
        long window = FacetWindow.sdlWindowPointer();
        if (window != 0L) {
            int display = SDLVideo.SDL_GetDisplayForWindow(window);
            if (display != 0) {
                return display;
            }
        }
        return SDLVideo.SDL_GetPrimaryDisplay();
    }

    /**
     * Builds the wake probe for one cap-driven wait (FP-3). Which branch engaged the cap decides
     * what "returned" means: the unfocused branch wakes when the window takes focus back, the idle
     * branch when input arrives - its timestamp was stale by the delay when the cap engaged, so any
     * change is the return. The branch is read once, at the wait's start.
     */
    private static WakeProbe facet$capWakeProbe() {
        if (windowUnfocused()) {
            return () -> !windowUnfocused();
        }
        long inputAtStart = lastInputNanos;
        return () -> lastInputNanos != inputAtStart;
    }

    /**
     * Sleeps out {@code waitNanos} in slices of at most {@link #MAX_PARK_SLICE_NANOS} (FP-3). Between
     * slices the SDL event queue is pumped - the input watch fires from the pump, so a returning
     * keystroke lands in {@link #lastInputNanos} here rather than at the next frame - and
     * {@code probe} is sampled.
     *
     * @return whether the probe ended the wait early; a null probe sleeps the wait out in full
     */
    static boolean facet$parkSliced(long waitNanos, WakeProbe probe) {
        long deadline = System.nanoTime() + waitNanos;
        while (true) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0L) {
                return false;
            }
            java.util.concurrent.locks.LockSupport.parkNanos(Math.min(remaining, MAX_PARK_SLICE_NANOS));
            if (Thread.currentThread().isInterrupted()) {
                return false;
            }
            if (probe == null) {
                continue;
            }
            try {
                org.lwjgl.sdl.SDLEvents.SDL_PumpEvents();
            } catch (RuntimeException | LinkageError ignored) {
                // No SDL event queue on this build: the probe's direct reads still apply.
            }
            if (probe.wakeRequested()) {
                return true;
            }
        }
    }

    /**
     * Test seam: restores the pacing schedule and the pushed configuration to their initial state,
     * with the refresh interval pinned to the 60 Hz default, so a contract test's calls start from
     * the same clean state a first frame has. Production code never calls this.
     */
    static void facet$resetForTest() {
        intervalNanos = 1_000_000_000L / 60L;
        lastRefreshQueryNanos = System.nanoTime();
        nextFrameNanos = 0L;
        cachedTargetFps = Integer.MIN_VALUE;
        cachedTargetIntervalNanos = 0L;
        fifoPacing = false;
        idleCapEnabled = false;
        idleCapUnfocusedFps = 0;
        idleCapIdleFps = 0;
        idleCapDelayNanos = 0L;
        lastInputNanos = 0L;
        lastSwitchResolveNanos = 0L;
        pacingSwitchDirty = true;
        divisor = 1;
        divisorCostEmaNanos = 0L;
        divisorDownStreak = 0;
        divisorUpStreak = 0;
        lastDivisorCallNanos = 0L;
        divisorChangedOnLastUpdate = false;
        measuredRefresh = true; // Simulate a display returning the pinned test interval.
        peakDivisor = 1;
        dividedFrames = 0L;
        divisorFifoOverride = null;
    }
}
