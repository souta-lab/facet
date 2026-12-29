package org.soutalab.facet.vulkan.hud;

import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.vulkan.FacetFramePacing;
import org.soutalab.facet.vulkan.VulkanContext;
import org.soutalab.facet.vulkan.VulkanDepthFormat;
import org.soutalab.facet.vulkan.VulkanSwapchain;
import org.soutalab.facet.vulkan.hal.TransientAttachmentSlab;

import java.util.EnumMap;
import java.util.Map;

/**
 * The live owner of the HUD cache machinery: one {@link HudScheduler} and one
 * {@link HudCacheTarget}, plus the static bridge the forge122 control point
 * ({@code HudCacheController}) drives and the Lane 2 recorder feeds.
 * <p>
 * The split of responsibilities is the ruling's §2.2.1 seat map made literal. The forge side owns
 * the decisions that need Minecraft state (the vanilla fingerprint, the structural invalidations,
 * the element classification); this class owns the Vulkan-side state (the measured scheduler and
 * the slab-backed target) and nothing else. The recorder's part is measurement only: it reports
 * how many {@code gui}-bracket groups a finished frame actually closed, which becomes the next
 * frame's group-count hint, because the group sequence of a frame is only known once it has been
 * drawn.
 * <p>
 * OFF guarantee: until {@link #configure(boolean, int)} enables the cache, every entry point is a
 * no-op, the target is never created and {@link Snapshot#allocatedBytes()} reads 0 - the ruling's
 * "0 MB when OFF, zero lines executed" stated as numbers a test can read.
 * <p>
 * The recorder-side composite and redirect seat ({@link CompositeSeat}) is registered by
 * {@code VulkanBackendAdapter} when {@code Lane2ImmediateRecorder} is constructed, and
 * unregistered on teardown. {@link #compositeWired()} reports whether a live seat is currently
 * registered — never a hard-coded {@code true} — and {@link #canSkipCachedElements()} ANDs it
 * with {@link #presentable()} and {@code !rebuilding()}, so element skipping can only engage on
 * a HIT frame behind a real, bound composite seat and a completed front face.
 */
public final class HudCacheRuntime {

    /**
     * The recorder-side seat owning the two GPU operations the HUD cache needs:
     * redirecting cached-element draws into {@link HudCacheTarget}'s back face on a MISS frame,
     * and compositing {@link HudCacheTarget}'s completed front face onto the frame image with
     * premultiplied-over blending (depth off).
     */
    public interface CompositeSeat {
        /**
         * Switches the recorder's immediate-draw target between main ({@code active == false}) and
         * the HUD cache's back face ({@code active == true}), flushing pending font/immediate draws
         * at the boundary so groups never bleed across targets.
         */
        void setHudCacheRedirect(boolean active);

        /**
         * Composites the completed front face onto the frame image with premultiplied-over
         * ({@code ONE, ONE_MINUS_SRC_ALPHA}, depth off).
         */
        void compositeHudCacheFront(HudCacheTarget target, int frontFace);

        /**
         * #1608 world-stage readback seat (q-facet-v040-1788): fired at the frame head,
         * after the world/main render and before the first HUD element draws. Default
         * no-op so seats without the instrument pay nothing.
         */
        default void worldStageReadback() {
        }
    }

    /** Why the cache was invalidated, counted for the instrument line. */
    public enum Invalidation {
        STRUCTURAL,
        VANILLA,
        REFRESH,
        CONFIG
    }

    /** An immutable read of the runtime's counters, for the instrument line and tests. */
    public record Snapshot(boolean enabled, int refreshHz, boolean bound, boolean allocated,
                           long allocatedBytes, int frontFace, long cyclesCompleted,
                           long cyclesAbandoned, HudScheduler.StartReason lastStartReason,
                           long invalidations, long passesCompleted, long framesHeaded) {
    }

    private static final long FALLBACK_GROUP_NANOS = 20_000L;
    private static final long DEFAULT_BUDGET_NANOS = 1_500_000L;
    /**
     * Pass cap per cycle (q-facet-v040-1365). The partition range now gates which elements draw:
     * the forge controller captures only the cached elements whose capture slot lies inside the
     * range {@link #onFrameHead} handed out, and suppresses the cycle's other cached elements for
     * that frame (the completed front face covers their presentation, exactly as on a HIT frame).
     * A multi-pass cycle therefore captures each element exactly once, spread over the cycle's
     * frames, instead of re-capturing the whole HUD once per pass - the leg1071b failure mode
     * (passes=287 of 287 frames headed, postAllSkipped=0, gui p50 roughly doubled against cache
     * OFF) that forced the single-pass cap while the range was unenforced. Two guards keep the
     * split honest: gating engages only while a completed front face is presentable (the first
     * cycle after enable captures everything in as many passes as the partition plans, with no
     * element suppressed, because there is no front face to cover a suppressed element yet), and
     * {@link HudScheduler#requestRefresh()} never re-pends a cycle behind one already in flight,
     * so HIT frames open again between cycles. This measured, cost-model-driven split is also the
     * remaining difference from Gnetum's arrangement: Gnetum rotates a fixed three buckets at a
     * fixed rate, while here the boundaries follow the measured per-slot cost against the frame
     * budget, recomputed at every cycle start.
     */
    private static final int MAX_PASSES = 4;

    // Volatile so the recorder's per-group census gate can read it without the runtime lock;
    // every write still happens under that lock (configure/resetForTest).
    private static volatile boolean enabled;
    private static int refreshHz = 10;
    private static VulkanContext context;
    private static HudCacheTarget target;
    /**
     * The allocation generation ({@link HudCacheTarget#allocationsMade()}) the completed front
     * face was captured into, or -1 when no completed front face stands. A resize or format
     * change reallocates both faces as undefined images, so a front face completed against an
     * older generation no longer exists even though the scheduler still counts its cycle and
     * the target stands allocated; {@link #presentable()} therefore requires the generation to
     * still match. Recorded when a cycle completes in {@link #onFrameEnd(long)} and cleared
     * whenever the faces are released or replaced.
     */
    private static long presentableGeneration = -1L;
    private static HudScheduler scheduler;
    private static CompositeSeat compositeSeat;
    private static boolean passInFlight;
    private static HudPassPartition.Range currentRange;
    private static boolean redirectActive;
    /**
     * A face-image release owed by a disable, performed at the next frame head. Disabling
     * closes presentation synchronously (presentable cleared, redirect off) but must not
     * destroy the images on the settings thread: a deferred composite captured earlier
     * replays on the render thread against the target and face index it captured, and
     * submitted GPU work may still read the front face. By the next frame head the
     * deferred packet has been flushed at the frame boundary, so the destroy no longer
     * races the replay. Re-enabling before that head cancels the release; the cleared
     * presentable generation is not restored, so only a fresh cycle presents again.
     * Volatile so the forge controller can cheaply ask whether the head seat must be
     * poked while disabled (its frame head otherwise returns before reaching here).
     */
    private static volatile boolean releasePending;
    /**
     * Clear owed to the back face by the in-progress cycle: armed when a cycle's first
     * pass is handed out, consumed by the cycle's first capture window whenever it
     * opens, and dropped when the cycle flips or is abandoned. It is per-cycle, not
     * per-frame: a pass-0 frame whose slots all draw live or not at all (creative mode
     * with a glinting hotbar, user live-exclusions over the early slots) opens no
     * capture window, and dropping the clear at that frame's end would let later
     * passes capture over the face's two-cycles-ago contents, flipping ghosts of the
     * elements this cycle never redrew into the front face.
     */
    private static boolean backFaceNeedsClear;
    private static boolean cycleRedirected;
    private static boolean passCaptureFailed;
    /** Whether anything was handed to the renderer for the back face during this cycle. */
    private static boolean cycleDrew;
    /**
     * Whether the last completed cycle never opened a back-face capture window. Its one-shot clear was
     * never consumed, so its face was never written and may still hold an older HUD (from two cycles
     * ago, or undefined on the first cycle); it is presented by drawing nothing instead of compositing
     * it. A cycle that activated the redirect but never acquired the back face is just as unwritten as
     * one that never activated it, so this follows the unconsumed clear rather than the redirect.
     */
    private static boolean frontFaceEmpty;
    private static int lastGuiGroupCount;
    private static long passesCompleted;
    private static long framesHeaded;
    private static long compositesRecorded;
    private static final java.util.concurrent.atomic.AtomicLong compositesDisplayOrder = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.concurrent.atomic.AtomicLong compositesGlOrder = new java.util.concurrent.atomic.AtomicLong();
    private static long captureWindows;
    private static long captureFlipSuppressed;
    private static long redirectTransitions;
    private static boolean ridingActive;
    private static long ridingBypassFrames;
    private static final Map<Invalidation, Long> INVALIDATIONS = new EnumMap<>(Invalidation.class);
    /**
     * The #3410 redraw gate: with vsync off and the world uncapped, cached-element rebuild
     * initiation (fingerprint invalidation and the bounded refresh) is capped at the measured
     * monitor refresh. The invalidation is recorded at once; only the repaint waits for the
     * next display interval, and the completed front face keeps presenting meanwhile, so no
     * frame holes. Structural/config changes bypass the gate and anchor the next window.
     * Always-Live elements and open GUI screens draw straight to the main target with no
     * retained face and are deliberately not gated here - skipping their draw would hole
     * the frame; capping them needs the retained-face work staged in #2844.
     */
    private static final HudRefreshGate REDRAW_GATE = new HudRefreshGate();
    private static boolean pendingVanillaRedraw;
    private static boolean pendingRefreshRedraw;
    /** Whether the pending repaint was held past its request frame (census honesty). */
    private static boolean pendingRedrawDeferred;
    private static long redrawGateDeferred;
    private static long redrawGateReleased;
    // Test seams for the gate's three inputs; null means read production state.
    private static Boolean redrawGateVsyncOverride;
    private static Long redrawGateIntervalOverride;
    private static Long redrawGateNowOverride;

    private HudCacheRuntime() {
    }

    /**
     * Pushes the config values in. Disabling closes presentation at once and releases
     * the target's images at the next frame head (see {@link #releasePending});
     * re-enabling before that head cancels the pending release.
     */
    public static synchronized void configure(boolean useHudCache, int hudCacheRefreshHz) {
        boolean was = enabled;
        enabled = useHudCache;
        if (was != enabled) {
            // A lifecycle restart owes no deferred repaint and the first rebuild is due
            // at once, never held behind a window anchored before the toggle.
            pendingVanillaRedraw = false;
            pendingRefreshRedraw = false;
            pendingRedrawDeferred = false;
            REDRAW_GATE.reset();
        }
        if (enabled) {
            releasePending = false;
        }
        refreshHz = Math.max(10, Math.min(60, hudCacheRefreshHz));
        if (scheduler != null) {
            scheduler.setBudgetNanos(budgetNanos());
        }
        if (was && !enabled) {
            count(Invalidation.CONFIG);
            if (redirectActive && compositeSeat != null) {
                compositeSeat.setHudCacheRedirect(false);
            }
            redirectActive = false;
            backFaceNeedsClear = false;
            presentableGeneration = -1L;
            releasePending = target != null && target.allocated();
            passInFlight = false;
            currentRange = null;
            // Abandon any cycle in flight: its earlier passes captured before the
            // disable, and the owed back-face clear is dropped above. Re-enabling
            // before the release head cancels the release into the retained
            // allocation, so no realloc invalidates the scheduler either - without
            // this, that path resumes mid-cycle and presents the stale back face
            // for the passes captured (or skipped) before the disable.
            if (scheduler != null) {
                scheduler.invalidate();
            }
        }
    }

    /** {@return whether the cache is enabled; a lock-free read for per-group recorder gates}. */
    public static boolean enabled() {
        return enabled;
    }

    private static long budgetNanos() {
        // One pass per frame at most the refresh slice of a frame: the budget is the
        // per-frame redraw allowance the partition plans against.
        return DEFAULT_BUDGET_NANOS;
    }

    /**
     * The production binding seat, called once from {@code VulkanBackendAdapter}'s constructor.
     * Only the context is kept; the target (and its slab) is created lazily at the first enabled
     * frame head, when the frame colour format is settled rather than provisional. Binding a
     * different context (or binding none) releases the previous target first: its images and slab
     * belong to the device that created them and must never be reused or reallocated by another
     * device.
     */
    public static synchronized void bind(VulkanContext vulkanContext) {
        if (vulkanContext == null) {
            unbind();
            return;
        }
        if (context != vulkanContext) {
            releaseBoundState(context);
        }
        context = vulkanContext;
        if (scheduler == null) {
            scheduler = new HudScheduler(FALLBACK_GROUP_NANOS, budgetNanos(), MAX_PASSES);
        }
    }

    /**
     * The production unbind seat, called from {@code VulkanBackendAdapter.facet$deleteSettled}
     * after the device settled and before it is torn down. Releases the target's images and closes
     * its slab while the context's device is still live, then clears every bound reference so no
     * later frame can reach images from the retired device.
     * <p>
     * Idempotent and identity-guarded: when a successor backend has already rebound the runtime,
     * an older backend's teardown leaves the new binding untouched; a null owner unbinds
     * unconditionally (the device-free test seat).
     */
    public static synchronized void unbind(VulkanContext owner) {
        if (owner != null && context != owner) {
            return;
        }
        releaseBoundState(context);
    }

    /** Unconditionally unbinds and releases the bound target (idempotent). */
    public static synchronized void unbind() {
        releaseBoundState(context);
    }

    /**
     * Releases the bound target while its device is still live and drops the runtime's device
     * and cycle state. The target's close retires its image destruction and slab free through
     * the device's retire queue, so the slab's memory is freed only after the images bound into
     * it are destroyed; when the device is already gone or being destroyed the native release
     * is skipped (the handles die with the device/process) and only the references are cleared.
     */
    private static void releaseBoundState(VulkanContext bound) {
        if (redirectActive && compositeSeat != null) {
            compositeSeat.setHudCacheRedirect(false);
        }
        redirectActive = false;
        HudCacheTarget oldTarget = target;
        target = null;
        context = null;
        presentableGeneration = -1L;
        releasePending = false;
        scheduler = null;
        passInFlight = false;
        currentRange = null;
        backFaceNeedsClear = false;
        cycleRedirected = false;
        passCaptureFailed = false;
        cycleDrew = false;
        frontFaceEmpty = false;
        pendingVanillaRedraw = false;
        pendingRefreshRedraw = false;
        pendingRedrawDeferred = false;
        REDRAW_GATE.reset();
        if (oldTarget == null) {
            return;
        }
        if (bound == null) {
            oldTarget.close();
            return;
        }
        bound.facet$runWhileDeviceLive(() -> oldTarget.close());
    }

    /** Test seat: installs a scheduler without any device, so cycles can be driven head-less. */
    static synchronized void bindForTest(HudScheduler testScheduler) {
        scheduler = testScheduler;
        context = null;
        target = null;
        presentableGeneration = -1L;
        releasePending = false;
    }

    /** Test seat: installs a scheduler and a device-free target (e.g. backed by a recording fake). */
    static synchronized void bindForTest(HudScheduler testScheduler, HudCacheTarget testTarget) {
        scheduler = testScheduler;
        context = null;
        target = testTarget;
        // The fake may already stand allocated; its generation is only recorded when a cycle
        // completes into it, never assumed from the bind.
        presentableGeneration = -1L;
        releasePending = false;
    }

    /**
     * Registers the live recorder-side composite seat. Called by {@code VulkanBackendAdapter}
     * once {@code Lane2ImmediateRecorder} is constructed. Passing {@code null} unregisters it.
     */
    public static synchronized void registerCompositeSeat(CompositeSeat seat) {
        if (redirectActive && compositeSeat != null && compositeSeat != seat) {
            compositeSeat.setHudCacheRedirect(false);
            redirectActive = false;
        }
        if (compositeSeat != seat) {
            compositeSeat = seat;
            dropFrontFaceForSeatChange();
        }
    }

    /** Unregisters {@code seat} if it is the currently bound composite seat (idempotent teardown). */
    public static synchronized void unregisterCompositeSeat(CompositeSeat seat) {
        if (seat != null && compositeSeat == seat) {
            if (redirectActive) {
                seat.setHudCacheRedirect(false);
                redirectActive = false;
            }
            compositeSeat = null;
            dropFrontFaceForSeatChange();
        }
    }

    /**
     * A composite seat change (register, unregister, or replacement) drops the front face.
     * Capture only reaches the back face through a wired seat, so a cycle that ran unwired
     * flipped to a face nothing was captured into, and a face captured before the change is
     * stale by the time a new seat composites it. Clearing the presentable generation and
     * invalidating the scheduler keeps {@link #presentable()} closed until a fresh cycle
     * completes through the currently wired seat. With nothing captured yet there is no face
     * to drop and the pending first cycle already is the fresh capture.
     */
    private static void dropFrontFaceForSeatChange() {
        if (scheduler != null && (presentableGeneration != -1L
                || scheduler.cyclesCompleted() > 0 || scheduler.cycleActive())) {
            count(Invalidation.STRUCTURAL);
            scheduler.invalidate();
        }
        presentableGeneration = -1L;
    }

    /** {@return whether a disable owes the target's images a release at the next frame head}. */
    public static boolean hasPendingRelease() {
        return releasePending;
    }

    /** {@return the last finished frame's gui group count, the next frame's hint}. */
    public static synchronized int groupCountHint() {
        return lastGuiGroupCount;
    }

    /** The recorder's feed: how many gui-bracket groups the finished frame closed. */
    public static synchronized void noteGuiFrameGroups(int groupCount) {
        if (groupCount >= 0) {
            lastGuiGroupCount = groupCount;
        }
    }

    private static long groupsClassified;
    private static long groupsCacheable;
    private static long groupsDepthLive;
    private static long groupsDepthCaptured;
    /**
     * Per-element DEPTH-live counts (q-2510): the route split alone showed live DEPTH is
     * 31.17/frame across only 4.00 live element draws/frame, but could not say which element
     * owns the groups, so no reduction could be sized. The forge controller publishes the
     * element whose draw is in flight (its {@code ElementType} ordinal + name) and every live
     * DEPTH group closed in that window lands in that element's slot. Primitive arrays again:
     * the per-group feed must not box. Slot {@link #NO_ELEMENT} collects groups closed outside
     * any element window (frame head/tail draws).
     */
    static final int MAX_ELEMENT_SLOTS = 32;
    public static final int NO_ELEMENT = MAX_ELEMENT_SLOTS - 1;
    private static final long[] DEPTH_LIVE_BY_ELEMENT = new long[MAX_ELEMENT_SLOTS];
    private static final String[] ELEMENT_NAMES = new String[MAX_ELEMENT_SLOTS];
    private static int currentElement = NO_ELEMENT;

    /**
     * Call-site census for the NONE bucket (q-2517): the per-element split attributed
     * 99.4% of live DEPTH groups to NONE at both attribution points (close time and
     * group-open snapshot), so the population is not drawn inside any overlay element
     * window at all. This split says where a NONE group opened instead, from three
     * coarse facts snapshotted by the recorder at group open: whether an element
     * window had already opened this frame (MID) or not (HEAD), whether the back-face
     * redirect was active (REDIR), and whether a GuiScreen bracket was open (SCREEN).
     * HEAD_MAIN/MID_MAIN groups are the direct-draw population (mod hooks that bypass
     * the element event, or GuiIngameForge draws outside its element loop); REDIR
     * groups opened under the redirect but still closed live on main, which is the
     * capture/composite-adjacent population. Primitive array again, indexed by tag.
     */
    static final int SITE_TAG_COUNT = 8;
    private static final long[] DEPTH_LIVE_NONE_BY_SITE = new long[SITE_TAG_COUNT];
    private static final String[] SITE_TAG_NAMES = {
            "HEAD_MAIN", "MID_MAIN", "HEAD_SCREEN", "MID_SCREEN",
            "HEAD_REDIR", "MID_REDIR", "HEAD_SCREEN_REDIR", "MID_SCREEN_REDIR"};
    private static boolean elementWindowOpened;

    static {
        ELEMENT_NAMES[NO_ELEMENT] = "NONE";
    }

    /** The forge controller's feed: an overlay element's draw window opens. */
    public static synchronized void noteCurrentElement(int slot, String name) {
        if (slot < 0 || slot >= MAX_ELEMENT_SLOTS - 1) {
            currentElement = NO_ELEMENT;
            return;
        }
        currentElement = slot;
        elementWindowOpened = true;
        if (name != null) {
            ELEMENT_NAMES[slot] = name;
        }
    }

    /**
     * Overlay dispatch surround (q-2580): the depth of {@code GuiIngameForge.pre} /
     * {@code post} bus dispatches currently in flight, driven by the forge
     * controller from the mixin seats on those funnels. The 2026-12-24 census leg
     * (facet-4564census-leg-0523) proved the whole NONE live DEPTH population
     * (75,057 groups) opens under one overlay Post listener
     * ({@code MiniMapOverlayHandler@EVENTBUS_OVERLAY}), yet the per-element
     * window closed mid-dispatch at the controller's LOWEST Post seat, so any
     * listener running after that seat in the same dispatch attributed to NONE.
     * While a dispatch surround is open, an element clear is therefore deferred
     * until the outermost dispatch ends: the window covers the whole dispatch,
     * not just the part before the LOWEST seat.
     */
    private static int overlayDispatchDepth;
    private static boolean pendingElementClear;

    /** The forge controller's feed: one overlay bus dispatch began. */
    public static synchronized void noteOverlayDispatchBegin() {
        overlayDispatchDepth++;
    }

    /** The forge controller's feed: one overlay bus dispatch ended. */
    public static synchronized void noteOverlayDispatchEnd() {
        if (overlayDispatchDepth > 0) {
            overlayDispatchDepth--;
        }
        if (overlayDispatchDepth == 0 && pendingElementClear) {
            pendingElementClear = false;
            clearCurrentElementNow();
        }
    }

    /**
     * Frame-boundary reset of the dispatch surround: a dispatch whose end seat
     * never ran (a cancelled Post(ALL), a throwing listener) must not leak its
     * depth or a deferred clear into the next frame.
     */
    public static synchronized void resetOverlayDispatch() {
        overlayDispatchDepth = 0;
        pendingElementClear = false;
    }

    /** The forge controller's feed: the element draw window closed (or a frame boundary). */
    public static synchronized void clearCurrentElement() {
        if (overlayDispatchDepth > 0) {
            // Inside a dispatch surround the close is deferred to the surround's
            // end (see noteOverlayDispatchBegin): listeners still to run in this
            // dispatch draw under the element they post-process.
            pendingElementClear = true;
            return;
        }
        clearCurrentElementNow();
    }

    private static void clearCurrentElementNow() {
        if (currentElement == NO_ELEMENT) {
            // A clear with no window open is the frame-head clear (the controller
            // calls this at the head of func_175180_a as well as at each Post):
            // the next NONE group opens before this frame's first element window.
            elementWindowOpened = false;
        }
        currentElement = NO_ELEMENT;
    }

    /**
     * {@return the call-site tag for a gui group opening now}: bit 0 MID (an element
     * window already opened this frame), bit 1 SCREEN (a GuiScreen bracket is open),
     * bit 2 REDIR (the back-face redirect is active). The recorder snapshots this at
     * group open alongside the element slot, for the same reason: the facts at close
     * time describe the flush, not the draw.
     */
    public static synchronized int currentSiteTag(boolean redirect, boolean screenSection) {
        return (elementWindowOpened ? 1 : 0) | (screenSection ? 2 : 0) | (redirect ? 4 : 0);
    }

    /** {@return how many live DEPTH groups attributed to NONE opened under {@code siteTag}}. */
    public static synchronized long groupsDepthLiveNoneForSite(int siteTag) {
        return siteTag < 0 || siteTag >= SITE_TAG_COUNT ? 0L : DEPTH_LIVE_NONE_BY_SITE[siteTag];
    }

    /** {@return the census rendering of the NONE call-site split, nonzero tags only}. */
    static synchronized String depthLiveNoneBySiteLine() {
        StringBuilder out = new StringBuilder();
        for (int tag = 0; tag < SITE_TAG_COUNT; tag++) {
            if (DEPTH_LIVE_NONE_BY_SITE[tag] == 0L) {
                continue;
            }
            if (out.length() > 0) {
                out.append(',');
            }
            out.append(SITE_TAG_NAMES[tag]).append(':').append(DEPTH_LIVE_NONE_BY_SITE[tag]);
        }
        return out.toString();
    }

    /**
     * Caller census for the NONE bucket (q-2522): the site split (q-2517) proved
     * MID_MAIN dominates the NONE live DEPTH population (68,264 of 83,679, 81.6%),
     * but a site tag cannot tell (a) a mod HUD hook that draws without going through
     * an element event from (b) a direct draw inside GuiIngameForge outside its
     * element loop. This split snapshots the calling stack at group open (the
     * recorder's two open sites, same seat as the site tag) and reduces it to a
     * coarse key: the first non-infrastructure frame's simple class name, plus a
     * context flag derived from the whole stack. EVENTBUS means an event-bus
     * dispatch frame is on the stack (a listener drew: case (a)); FORGE_DIRECT
     * means GuiIngameForge is on the stack with no bus dispatch (its own code
     * drew outside the element loop: case (b)); SCREEN / DIRECT are the residue.
     * Keys are bounded in practice by the set of drawing callers; the split is only
     * touched for NONE live DEPTH groups and only while the caller census is armed.
     * The stack snapshot and key build are opt-in ({@code -Dfacet.debug.hudCallerCensus=true},
     * default off): while off, {@link #currentCallerKey} returns the stable
     * {@code UNKNOWN@DIRECT} key without walking the stack and nothing is recorded here.
     * Counts are a primitive array parallel to the key list, for the same reason
     * as {@code GROUP_CLASSES}: this counter is incremented once per gui group,
     * so a {@code Map<String, Long>} merge would box a fresh {@code Long} per
     * group once a key's count left the {@code Long.valueOf} cache, violating
     * the per-group no-allocation contract. A repeated key therefore allocates
     * nothing; only the first sight of a new key touches the heap.
     */
    static final String CALLER_CENSUS_PROPERTY = "facet.debug.hudCallerCensus";
    private static final String UNKNOWN_CALLER_KEY = "UNKNOWN@DIRECT";
    private static volatile boolean callerCensus = callerCensusFromProperty();
    private static final java.util.List<String> DEPTH_LIVE_NONE_CALLER_KEYS =
            new java.util.ArrayList<>();
    private static long[] depthLiveNoneCallerCounts = new long[16];
    private static int depthLiveNoneCallerSize;

    /** Increments the NONE caller split for {@code key} without allocating for a known key. */
    private static void incrementDepthLiveNoneByCaller(String key) {
        for (int i = 0; i < depthLiveNoneCallerSize; i++) {
            if (DEPTH_LIVE_NONE_CALLER_KEYS.get(i).equals(key)) {
                depthLiveNoneCallerCounts[i]++;
                return;
            }
        }
        if (depthLiveNoneCallerSize == depthLiveNoneCallerCounts.length) {
            depthLiveNoneCallerCounts = java.util.Arrays.copyOf(
                    depthLiveNoneCallerCounts, depthLiveNoneCallerCounts.length * 2);
        }
        DEPTH_LIVE_NONE_CALLER_KEYS.add(key);
        depthLiveNoneCallerCounts[depthLiveNoneCallerSize++] = 1L;
    }

    /** Infrastructure frames skipped when picking the caller frame of a stack. */
    private static boolean isCallerInfraFrame(String className) {
        return className.startsWith("java.")
                || className.startsWith("jdk.")
                || className.startsWith("sun.")
                || className.equals("java.lang.Thread")
                || className.endsWith("HudCacheRuntime")
                || className.contains("Lane2ImmediateRecorder");
    }

    /**
     * {@return the coarse caller key for {@code stack}}: {@code <CallerSimpleName>@<CONTEXT>}
     * where CONTEXT is EVENTBUS_OVERLAY if a Forge event-bus dispatch frame is
     * present and the stack also passes through GuiIngameForge /
     * RenderGameOverlayEvent, EVENTBUS_OTHER for any other bus dispatch, else
     * FORGE_DIRECT if GuiIngameForge / RenderGameOverlayEvent frames are
     * present, else SCREEN if a GuiScreen frame is present, else DIRECT.
     */
    /** Simple class name of {@code className}, with any nested-class suffix stripped. */
    private static String simpleCallerName(String className) {
        int dot = className.lastIndexOf('.');
        String caller = dot >= 0 ? className.substring(dot + 1) : className;
        int dollar = caller.lastIndexOf('$');
        return dollar > 0 ? caller.substring(0, dollar) : caller;
    }

    /**
     * Plumbing frames between the recorder and an event listener: Facet's own
     * funnel (the backend adapter and the vertex-upload mixin), the vanilla GL
     * pipeline and draw helpers the listener drew through, and LWJGL. In
     * production every immediate batch reaches the recorder through
     * {@code VulkanBackendAdapter.submitImmediateBatch}, so the first
     * non-infrastructure frame of a raw stack is always the adapter and an
     * EVENTBUS key built from it names no listener at all (the 2026-12-24
     * census leg read {@code VulkanBackendAdapter@EVENTBUS:63521} for the
     * whole NONE population). Skipping the plumbing leaves the listener's
     * own frames, whose outermost one is the listener entry.
     */
    private static boolean isEventBusPlumbingFrame(String className) {
        return isCallerInfraFrame(className)
                || className.startsWith("org.soutalab.facet.")
                || className.startsWith("net.minecraft.")
                || className.startsWith("net.minecraftforge.")
                || className.startsWith("org.lwjgl.")
                || className.startsWith("com.mojang.");
    }

    static String callerKeyForStack(StackTraceElement[] stack) {
        boolean eventBus = false;
        boolean forge = false;
        boolean screen = false;
        String caller = "UNKNOWN";
        if (stack != null) {
            for (StackTraceElement frame : stack) {
                String className = frame.getClassName();
                if (className.contains("eventhandler") || className.contains("EventBus")) {
                    eventBus = true;
                }
                if (className.contains("GuiIngameForge")
                        || className.contains("RenderGameOverlayEvent")) {
                    forge = true;
                }
                if (className.contains("client.gui.GuiScreen")
                        || className.contains("client.gui.GuiIngame")) {
                    screen = true;
                }
                if (caller.equals("UNKNOWN") && !isCallerInfraFrame(className)) {
                    caller = simpleCallerName(className);
                }
            }
            if (eventBus) {
                // The listener the bus dispatched to sits on the caller side of
                // the first dispatch frame: take the outermost non-plumbing
                // frame before it (the listener entry, past any helper frames
                // of the listener's own that the draw went through first).
                String listener = null;
                for (StackTraceElement frame : stack) {
                    String className = frame.getClassName();
                    if (className.contains("eventhandler") || className.contains("EventBus")) {
                        break;
                    }
                    if (!isEventBusPlumbingFrame(className)) {
                        listener = simpleCallerName(className);
                    }
                }
                if (listener != null) {
                    caller = listener;
                }
            }
        }
        // EVENTBUS keys carry a phase suffix (q-2575): the 2026-12-24 census
        // legs proved the whole NONE population sits under one Post listener
        // (MiniMapOverlayHandler), yet the Post(ALL) seat never runs live
        // (postAllLiveDraws=0 while postAllSkipped+postAllCaptured covered
        // every headed frame), so that listener's live draws cannot be
        // inside the overlay dispatch at all. OVERLAY marks a bus stack that
        // passes through GuiIngameForge / RenderGameOverlayEvent (an overlay
        // Pre/Post dispatch); OTHER marks any other bus dispatch (tick,
        // render-last, ...). The suffix is what separates those two seats on
        // the next census leg without another instrument round.
        String context = eventBus ? (forge ? "EVENTBUS_OVERLAY" : "EVENTBUS_OTHER")
                : forge ? "FORGE_DIRECT" : screen ? "SCREEN" : "DIRECT";
        return caller + "@" + context;
    }

    private static boolean callerCensusFromProperty() {
        return DebugProps.bool(CALLER_CENSUS_PROPERTY, false);
    }

    /**
     * {@return the caller key for a gui group opening now}, snapshotted from the
     * current thread's stack while the caller census is armed
     * ({@code -Dfacet.debug.hudCallerCensus=true}), or the stable {@code UNKNOWN@DIRECT}
     * key while it is off. The recorder calls this at group open; the stack then
     * describes the draw, not the flush that closes the group.
     * <p>
     * Also {@code null}, without walking the stack, while the cache is off or for a
     * group the caller split never files: one that opens outside the gui section
     * ({@code guiSection} false), or one an element window already names. The cache
     * is on by default and the recorder asks for every group it opens, the world's
     * included, so the default path pays no walk and arms a stack walk only for the
     * NONE live DEPTH population.
     */
    public static synchronized String currentCallerKey(boolean guiSection, int elementSlot) {
        if (!enabled || !guiSection || elementSlot != NO_ELEMENT) {
            return null;
        }
        if (!callerCensus) {
            return UNKNOWN_CALLER_KEY;
        }
        return callerKeyForStack(Thread.currentThread().getStackTrace());
    }

    /** {@return how many NONE live DEPTH groups opened under {@code callerKey}}. */
    public static synchronized long groupsDepthLiveNoneForCaller(String callerKey) {
        for (int i = 0; i < depthLiveNoneCallerSize; i++) {
            if (DEPTH_LIVE_NONE_CALLER_KEYS.get(i).equals(callerKey)) {
                return depthLiveNoneCallerCounts[i];
            }
        }
        return 0L;
    }

    /** {@return the census rendering of the NONE caller split, largest first}. */
    static synchronized String depthLiveNoneByCallerLine() {
        java.util.List<Integer> order = new java.util.ArrayList<>();
        for (int i = 0; i < depthLiveNoneCallerSize; i++) {
            order.add(i);
        }
        order.sort((a, b) -> {
            int byCount = Long.compare(depthLiveNoneCallerCounts[b], depthLiveNoneCallerCounts[a]);
            return byCount != 0 ? byCount
                    : DEPTH_LIVE_NONE_CALLER_KEYS.get(a).compareTo(DEPTH_LIVE_NONE_CALLER_KEYS.get(b));
        });
        StringBuilder out = new StringBuilder();
        for (int i : order) {
            if (out.length() > 0) {
                out.append(',');
            }
            out.append(DEPTH_LIVE_NONE_CALLER_KEYS.get(i)).append(':').append(depthLiveNoneCallerCounts[i]);
        }
        return out.toString();
    }

    /**
     * {@return the element slot whose draw window is currently open}. The recorder
     * snapshots this when a gui group opens: groups routinely close after the element's
     * Post event (the frame-boundary flush drains them), so reading the window at close
     * time attributed 99.4% of live DEPTH groups to NONE in the q-2510 first leg.
     */
    public static synchronized int currentElementSlot() {
        return currentElement;
    }

    /** {@return how many live DEPTH groups closed inside {@code slot}'s element window}. */
    public static synchronized long groupsDepthLiveForElement(int slot) {
        return slot < 0 || slot >= MAX_ELEMENT_SLOTS ? 0L : DEPTH_LIVE_BY_ELEMENT[slot];
    }

    /** {@return the census rendering of the per-element live DEPTH split, nonzero slots only}. */
    static synchronized String depthLiveByElementLine() {
        StringBuilder out = new StringBuilder();
        for (int slot = 0; slot < MAX_ELEMENT_SLOTS; slot++) {
            if (DEPTH_LIVE_BY_ELEMENT[slot] == 0L) {
                continue;
            }
            if (out.length() > 0) {
                out.append(',');
            }
            out.append(ELEMENT_NAMES[slot] == null ? "slot" + slot : ELEMENT_NAMES[slot])
                    .append(':').append(DEPTH_LIVE_BY_ELEMENT[slot]);
        }
        return out.toString();
    }
    /**
     * Per-category counts indexed by {@link HudGroupClass.Category#ordinal()}. Incremented once per gui
     * group, so it is a primitive array: an EnumMap merge boxed a fresh {@code Long} per group once a
     * category's count left the {@code Long.valueOf} cache.
     */
    private static final long[] GROUP_CLASSES = new long[HudGroupClass.Category.values().length];
    private static long postAllSkipped;
    private static long postAllCaptured;
    private static long postAllLiveDraws;
    private static long liveElementDraws;
    /** Per-element split of {@link #liveElementDraws} with redraw rates (#3410 slice 1). */
    private static final HudLiveDrawCensus LIVE_DRAW_CENSUS = new HudLiveDrawCensus();
    private static long cachedElementCaptures;
    private static long cachedElementSkips;
    private static long gatedElementSkips;
    private static long hotbarTransitionSkips;
    private static boolean hotbarLiveAnimated;
    private static Boolean hotbarTransitionPending;

    /** The forge controller's feed: one HIT frame skipped the Post(ALL) bus post (item 18 instrument). */
    public static synchronized void notePostAllSkipped() {
        postAllSkipped++;
    }

    /** The forge controller's feed: one MISS frame captured Post(ALL) into the back face. */
    public static synchronized void notePostAllCaptured() {
        postAllCaptured++;
    }

    public static synchronized long postAllSkipped() {
        return postAllSkipped;
    }

    public static synchronized long postAllCaptured() {
        return postAllCaptured;
    }

    /** The forge controller's feed: one active frame drew Post(ALL) live on main. */
    public static synchronized void notePostAllLiveDraw() {
        postAllLiveDraws++;
    }

    public static synchronized long postAllLiveDraws() {
        return postAllLiveDraws;
    }

    /** One overlay element decision drew live on main (always-live, user-excluded,
     *  dynamically live HOTBAR, or cached element with no skip/capture gate open). */
    public static synchronized void noteLiveElementDraw() {
        liveElementDraws++;
        // Attributed to the element window open now: the forge controller publishes it
        // before decideElement, so every live route notes inside its element's window.
        LIVE_DRAW_CENSUS.noteDraw(currentElement, System.nanoTime());
    }

    /** {@return live draws noted for {@code slot} in the per-element census (#3410)}. */
    public static synchronized long liveDrawsForElement(int slot) {
        return LIVE_DRAW_CENSUS.drawsForSlot(slot);
    }

    public static synchronized long liveElementDraws() {
        return liveElementDraws;
    }

    /** One cached overlay element decision redirected the element into the back face. */
    public static synchronized void noteCachedElementCapture() {
        cachedElementCaptures++;
    }

    public static synchronized long cachedElementCaptures() {
        return cachedElementCaptures;
    }

    /** One cached overlay element was skipped on a HIT frame behind the front face. */
    public static synchronized void noteCachedElementSkip() {
        cachedElementSkips++;
    }

    public static synchronized long cachedElementSkips() {
        return cachedElementSkips;
    }

    /** One cached overlay element was suppressed because its slot was outside this pass. */
    public static synchronized void noteGatedElementSkip() {
        gatedElementSkips++;
    }

    public static synchronized long gatedElementSkips() {
        return gatedElementSkips;
    }

    /** HOTBAR was suppressed behind the old front face while live exclusion was pending. */
    public static synchronized void noteHotbarTransitionSkip() {
        hotbarTransitionSkips++;
    }

    public static synchronized long hotbarTransitionSkips() {
        return hotbarTransitionSkips;
    }

    /** Publishes the forge controller's dynamic HOTBAR classification for the census line. */
    public static synchronized void noteHotbarLiveState(boolean liveAnimated, Boolean transitionPending) {
        hotbarLiveAnimated = liveAnimated;
        hotbarTransitionPending = transitionPending;
    }

    public static synchronized boolean hotbarLiveAnimated() {
        return hotbarLiveAnimated;
    }

    public static synchronized Boolean hotbarTransitionPending() {
        return hotbarTransitionPending;
    }

    /**
     * The recorder's per-group feed: the classification gate's verdict for one gui group.
     * Every category is counted, not just the cacheable total: leg1071b read
     * {@code groupsClassified=9298 groupsCacheable=0} with no way to tell which exclusion rule
     * took the population, so the seat question had to be re-argued from the census design
     * instead of read off the line.
     * <p>
     * Counted only while the cache is enabled: the census population is the groups the cache
     * was actually running for, so an OFF period (including before a mid-session enable) does
     * not dilute the cacheable share. The frame-group hint ({@link #noteGuiFrameGroups}) is
     * deliberately not gated, so the scheduler still has a current hint at enable.
     */
    public static synchronized void noteGuiGroupClass(HudGroupClass.Category category) {
        noteGuiGroupClass(category, false);
    }

    /**
     * Route-aware form of {@link #noteGuiGroupClass(HudGroupClass.Category)}: a DEPTH group
     * closed while the back-face redirect is active is a capture-cycle redraw of a cached
     * element, while one closed on the main target is a live element's per-frame draw. The
     * q-2502 seat analysis showed DEPTH is ~71% of all classified groups, but the aggregate
     * counter could not separate those two populations, so no live-element reduction could
     * be sized from the census line. Only DEPTH is split: it is the only live-by-class
     * category whose population mixes both routes at scale.
     */
    public static synchronized void noteGuiGroupClass(HudGroupClass.Category category,
                                                      boolean capturedRoute) {
        noteGuiGroupClass(category, capturedRoute, currentElement);
    }

    /**
     * Element-attributed form: {@code elementSlot} is the element window that was open
     * when the group opened (snapshotted by the recorder), not the window open now.
     */
    public static synchronized void noteGuiGroupClass(HudGroupClass.Category category,
                                                      boolean capturedRoute, int elementSlot) {
        // No recorder snapshot: fall back to the facts readable now (the runtime's own
        // redirect state; the screen bracket is the recorder's to know).
        noteGuiGroupClass(category, capturedRoute, elementSlot,
                currentSiteTag(redirectActive, false));
    }

    /**
     * Call-site form: {@code siteTag} is the tag snapshotted by the recorder when the
     * group opened (see {@link #currentSiteTag}). Only live DEPTH groups attributed to
     * NONE are split by site: they are the population the element split could not name.
     */
    public static synchronized void noteGuiGroupClass(HudGroupClass.Category category,
                                                      boolean capturedRoute, int elementSlot,
                                                      int siteTag) {
        noteGuiGroupClass(category, capturedRoute, elementSlot, siteTag, null);
    }

    /**
     * Caller form: {@code callerKey} is the key snapshotted by the recorder when
     * the group opened (see {@link #currentCallerKey}). Only live DEPTH groups
     * attributed to NONE are split by caller: they are the population the site
     * split left between a mod HUD hook and a direct GuiIngameForge draw.
     * The caller split is recorded only while {@code -Dfacet.debug.hudCallerCensus=true}
     * is armed (default off); while off no key is filed and the caller line stays empty.
     */
    public static synchronized void noteGuiGroupClass(HudGroupClass.Category category,
                                                      boolean capturedRoute, int elementSlot,
                                                      int siteTag, String callerKey) {
        if (!enabled) {
            return;
        }
        groupsClassified++;
        if (category != null) {
            GROUP_CLASSES[category.ordinal()]++;
            if (category.cacheable()) {
                groupsCacheable++;
            }
            if (category == HudGroupClass.Category.DEPTH) {
                if (capturedRoute) {
                    groupsDepthCaptured++;
                } else {
                    groupsDepthLive++;
                    int slot = elementSlot >= 0 && elementSlot < MAX_ELEMENT_SLOTS
                            ? elementSlot : NO_ELEMENT;
                    DEPTH_LIVE_BY_ELEMENT[slot]++;
                    if (slot == NO_ELEMENT) {
                        DEPTH_LIVE_NONE_BY_SITE[siteTag >= 0 && siteTag < SITE_TAG_COUNT
                                ? siteTag : 0]++;
                        if (callerCensus) {
                            incrementDepthLiveNoneByCaller(
                                    callerKey == null ? UNKNOWN_CALLER_KEY : callerKey);
                        }
                    }
                }
            }
        }
    }

    /** {@return how many DEPTH groups closed on the main target (live element draws)}. */
    public static synchronized long groupsDepthLive() {
        return groupsDepthLive;
    }

    /** {@return how many DEPTH groups closed under the back-face redirect (capture redraws)}. */
    public static synchronized long groupsDepthCaptured() {
        return groupsDepthCaptured;
    }

    /** {@return how many classified gui groups landed in {@code category}}. */
    public static synchronized long groupsInClass(HudGroupClass.Category category) {
        return category == null ? 0L : GROUP_CLASSES[category.ordinal()];
    }

    public static synchronized long groupsClassified() {
        return groupsClassified;
    }

    public static synchronized long groupsCacheable() {
        return groupsCacheable;
    }

    /**
     * Frame head, driven by the forge controller at the head of {@code GuiIngameForge.func_175180_a}.
     *
     * @return the pass range to build this frame, or null when no cycle is due
     */
    public static synchronized HudPassPartition.Range onFrameHead(int width, int height, int groupCountHint) {
        if (releasePending && !enabled) {
            // The deferred disable release: presentation has been closed since the
            // disable, and the frame boundary has flushed any deferred composite
            // that captured these faces, so releasing them here cannot race it. The
            // target frees the images only after the GPU has finished with them.
            releasePending = false;
            if (target != null) {
                target.releaseImages();
            }
            return null;
        }
        if (!enabled || scheduler == null) {
            return null;
        }
        framesHeaded++;
        ensureTarget(width, height);
        if (compositeSeat != null) {
            // #1608 world-stage readback (q-facet-v040-1788): this head seat is the
            // boundary between the frame's main render and its HUD draws.
            compositeSeat.worldStageReadback();
        }
        releasePendingRedraw();
        HudPassPartition.Range range = scheduler.beginFrame(Math.max(1, groupCountHint), null);
        passCaptureFailed = false;
        passInFlight = range != null;
        currentRange = range;
        // Only the cycle's first capture window clears the back face: later windows load
        // what earlier passes of this same cycle already drew into it. Arm the clear at
        // pass 0 and carry it across pass frames until a window consumes it; a HIT frame
        // (no cycle in flight) owes no clear.
        if (!passInFlight) {
            backFaceNeedsClear = false;
        } else if (range.startInclusive() == 0) {
            cycleRedirected = false;
            cycleDrew = false;
            backFaceNeedsClear = true;
        }
        return range;
    }

    /** {@return the pass range handed out at the current frame's head, or null on a HIT frame}. */
    public static synchronized HudPassPartition.Range currentPassRange() {
        return passInFlight ? currentRange : null;
    }

    /** Frame tail: files the measured gui wall time against the pass handed out at the head. */
    public static synchronized void onFrameEnd(long guiNanos) {
        if (redirectActive) {
            setRedirectToBackFace(false);
        }
        if (!enabled || scheduler == null || !passInFlight) {
            return;
        }
        // An unwritten face may still contain pixels from two cycles ago.
        // Allow empty early passes, but never publish a failed capture. A cycle that drew nothing did not
        // fail: retrying it would keep the previous HUD on screen for as long as the HUD stays empty.
        if (passCaptureFailed || (cycleDrew && backFaceNeedsClear && scheduler.lastPass())) {
            abandonFramePass();
            return;
        }
        passInFlight = false;
        long cyclesBefore = scheduler.cyclesCompleted();
        scheduler.completePass(guiNanos);
        if (scheduler.cyclesCompleted() != cyclesBefore) {
            // The cycle ended: an unconsumed clear means no pass opened a capture window,
            // so the back face was never written this cycle and may still hold pixels from
            // two cycles ago. Treat that face as empty instead of compositing it. Drop the
            // clear so it cannot outlive the flip and clear the next cycle's back face early.
            frontFaceEmpty = backFaceNeedsClear;
            backFaceNeedsClear = false;
            // The faces just flipped: the new front face belongs to the target's current
            // allocation generation. A later realloc replaces it with undefined images and
            // moves the generation on, which is what closes presentable() again.
            presentableGeneration = target != null && target.allocated()
                    ? target.allocationsMade() : -1L;
        }
        passesCompleted++;
    }

    /**
     * Frame tail for a frame another mod hid by cancelling {@code Pre(ALL)}: no element
     * drew, so the in-flight pass is abandoned rather than completed - completing it
     * could flip to a back face missing that pass's elements, and dropping the
     * back-face clear flag without a capture window consuming it would leave stale
     * content in the next cycle. The scheduler invalidation queues a fresh cycle for
     * the next frame head (whose first pass re-arms the clear); the front face keeps
     * presenting the last complete image. On a HIT frame no pass is in flight and
     * nothing was consumed that needs redoing, so this is a no-op beyond the redirect.
     */
    public static synchronized void abandonFramePass() {
        if (redirectActive) {
            setRedirectToBackFace(false);
        }
        if (!passInFlight) {
            return;
        }
        passInFlight = false;
        backFaceNeedsClear = false;
        currentRange = null;
        if (scheduler != null) {
            scheduler.invalidate();
        }
    }

    /** {@return whether the current frame is rebuilding the back face (MISS frame)}. */
    public static synchronized boolean rebuilding() {
        return enabled && passInFlight;
    }

    /**
     * {@return whether a multi-pass rebuild cycle is active, including between
     * its pass frames}. Unlike {@link #rebuilding()} (true only while a pass
     * frame is in flight), this stays true after a pass completes and before
     * the next pass frame begins, while the back face already holds the
     * earlier passes' captures. A merely pending cycle (no pass captured yet)
     * reads false: it will build entirely under whatever state holds when it
     * starts.
     */
    public static synchronized boolean cycleActive() {
        return scheduler != null && scheduler.cycleActive();
    }

    /**
     * {@return whether cached overlay elements may be skipped on this frame}.
     * <p>
     * True only when the cache is enabled, this frame is a HIT frame (not rebuilding), a completed
     * front face is allocated, and a real recorder-side composite seat is bound.
     */
    public static synchronized boolean canSkipCachedElements() {
        return enabled && !passInFlight && presentable() && compositeSeat != null;
    }

    /**
     * Switches the recorder's immediate-draw target between main and the HUD cache back face.
     * No-op when OFF, when no composite seat is wired, or when no rebuild pass is in flight.
     */
    public static synchronized void setRedirectToBackFace(boolean active) {
        if (!enabled || compositeSeat == null) {
            if (redirectActive && compositeSeat != null) {
                compositeSeat.setHudCacheRedirect(false);
                redirectTransitions++;
            }
            redirectActive = false;
            return;
        }
        boolean next = active && passInFlight && target != null && target.allocated();
        if (next == redirectActive) {
            return;
        }
        cycleRedirected |= next;
        redirectActive = next;
        redirectTransitions++;
        compositeSeat.setHudCacheRedirect(next);
    }

    /**
     * Records that a main-target draw was handed to the renderer while the redirect is on. If the back face is
     * still unwritten when the cycle ends, that draw was lost and the capture is retried.
     */
    public static synchronized void noteRedirectedDraw() {
        cycleDrew |= redirectActive;
    }

    /**
     * Composites the completed front face onto the frame image if the cache is enabled, a
     * composite seat is wired, and a completed front face stands allocated. No-op when OFF, and
     * when the completed cycle had nothing to draw.
     */
    public static synchronized void compositeFrontIfReady() {
        if (!enabled || ridingActive || compositeSeat == null || !presentable() || frontFaceEmpty) {
            return;
        }
        compositeSeat.compositeHudCacheFront(target, scheduler.frontFace());
        compositesRecorded++;
    }

    /** {@return the currently allocated HUD cache target, or {@code null} when OFF/unbound}. */
    public static synchronized HudCacheTarget target() {
        return target;
    }

    /** {@return the face index the in-progress rebuild writes into}. */
    public static synchronized int backFace() {
        return scheduler == null ? HudCacheTarget.BACK : scheduler.backFace();
    }

    /**
     * Consumes the one-shot clear flag for the current cycle's first back-face pass.
     * Returns {@code true} once per cycle so the first attach clears to transparent black
     * and depth 1.0 while later passes in the same cycle load what earlier elements drew.
     */
    public static synchronized boolean consumeBackFaceClear() {
        if (!backFaceNeedsClear) {
            return false;
        }
        backFaceNeedsClear = false;
        return true;
    }

    /**
     * Reusable single-lock handoff for {@code Lane2ImmediateRecorder.recordImmediateOnlyPass}:
     * acquires the allocated back-face target, active back-face index, and one-shot clear flag
     * under a single monitor entry with zero per-window heap allocation.
     */
    public static final class BackFacePass {
        public HudCacheTarget target;
        public int backFace;
        public boolean needsClear;
    }

    /**
     * Ensures the target matches {@code width x height} and, when allocated with matching shape
     * and formats and non-zero handles, populates {@code out} with the target, active back-face
     * index, and consumes the one-shot clear flag in one synchronized call.
     *
     * @return {@code true} when {@code out} holds a usable back-face target for this pass
     */
    public static synchronized boolean acquireBackFacePass(int width, int height,
                                                           int colorFormat, int depthFormat,
                                                           BackFacePass out) {
        out.target = null;
        out.backFace = HudCacheTarget.BACK;
        out.needsClear = false;
        if (!enabled || width <= 0 || height <= 0) {
            passCaptureFailed |= cycleRedirected && passInFlight;
            return false;
        }
        ensureTarget(width, height);
        HudCacheTarget current = target;
        if (current == null || !current.allocated()
                || current.width() != width || current.height() != height
                || current.colorFormat() != colorFormat || current.depthFormat() != depthFormat) {
            passCaptureFailed |= cycleRedirected && passInFlight;
            return false;
        }
        int face = scheduler == null ? HudCacheTarget.BACK : scheduler.backFace();
        if (current.faceImage(face) == 0L || current.faceView(face) == 0L
                || current.depthImage() == 0L || current.depthView() == 0L) {
            passCaptureFailed |= cycleRedirected && passInFlight;
            return false;
        }
        out.target = current;
        out.backFace = face;
        if (backFaceNeedsClear) {
            backFaceNeedsClear = false;
            out.needsClear = true;
        }
        return true;
    }

    /** Ensures the target matches the recorder's pixel extent (no-op when already equal or OFF). */
    public static synchronized boolean ensureTargetSize(int width, int height) {
        if (!enabled || width <= 0 || height <= 0) {
            return false;
        }
        ensureTarget(width, height);
        return target != null && target.allocated();
    }

    public static synchronized long compositesRecorded() {
        return compositesRecorded;
    }

    /** Row-order census of recorded composites (item 18, q-1134): display = borrowed destination. */
    public static void noteCompositeRowOrder(boolean displayOrder) {
        if (displayOrder) {
            compositesDisplayOrder.incrementAndGet();
        } else {
            compositesGlOrder.incrementAndGet();
        }
    }

    /** Capture-window census (item 18, q-1134): back-face windows, and those where a live
     *  present borrow would have flipped the capture viewport without the guard. */
    public static synchronized void noteCaptureWindow(boolean flipSuppressed) {
        captureWindows++;
        if (flipSuppressed) {
            captureFlipSuppressed++;
        }
    }

    public static synchronized long redirectTransitions() {
        return redirectTransitions;
    }

    /**
     * #1130: Records a riding bypass frame and guarantees no stale back-face redirect or
     * in-flight rebuild pass remains active while the player is riding a vehicle.
     */
    public static synchronized void onRidingBypass() {
        ridingActive = true;
        ridingBypassFrames++;
        passInFlight = false;
        backFaceNeedsClear = false;
        currentRange = null;
        if (redirectActive && compositeSeat != null) {
            compositeSeat.setHudCacheRedirect(false);
            redirectTransitions++;
        }
        redirectActive = false;
    }

    /** Clears the riding telemetry flag on non-riding frames. */
    public static synchronized void noteNotRiding() {
        ridingActive = false;
    }

    /** {@return total frames where HUD caching was bypassed while riding}. */
    public static synchronized long ridingBypassFrames() {
        return ridingBypassFrames;
    }

    /**
     * Immediate invalidation from the forge control point (structural or fingerprint).
     * Structural invalidation abandons any in-flight cycle at once: a resize, world, screen or
     * pack change invalidates the passes already captured. A vanilla-fingerprint invalidation
     * coalesces behind an in-flight cycle instead ({@link HudScheduler#invalidateCoalesced()}):
     * fingerprint fields such as air and hurt time change on consecutive ticks, and abandoning a
     * multi-pass cycle per tick starves it whenever a tick spans fewer frames than the cycle has
     * passes. With no cycle in flight the fingerprint path still restarts at the next frame head,
     * so the zero-delay guarantee holds wherever a single pass can honour it.
     */
    public static synchronized void invalidate(Invalidation kind) {
        count(kind);
        if (scheduler == null) {
            return;
        }
        if (kind == Invalidation.VANILLA) {
            if (redrawGateApplies()) {
                // Recorded now, repainted at the frame head once the display interval
                // arrives: the front face keeps presenting, and the cycle that
                // eventually runs captures the newest state, so coalescing several
                // changes into one repaint loses nothing the display could have
                // shown. Releasing at the head (not here) anchors the window to the
                // cycle's actual start frame, including a restart queued behind an
                // in-flight cycle's flip.
                pendingVanillaRedraw = true;
                if (!redrawGateDue()) {
                    pendingRedrawDeferred = true;
                    redrawGateDeferred++;
                }
                return;
            }
            REDRAW_GATE.markDrawn(redrawGateNow());
            // Coalesced behind the in-flight cycle, which keeps its owed clear.
            scheduler.invalidateCoalesced();
        } else {
            // Structural/config changes are never capped: the old face may not cover
            // the new geometry/world/screen at all. They also anchor the next capped
            // window, so a repaint cannot follow them inside the same display interval.
            pendingVanillaRedraw = false;
            pendingRefreshRedraw = false;
            pendingRedrawDeferred = false;
            REDRAW_GATE.markDrawn(redrawGateNow());
            // The cycle is abandoned; its owed clear dies with it and the fresh
            // cycle re-arms at its own pass 0.
            backFaceNeedsClear = false;
            scheduler.invalidate();
        }
    }

    /** The bounded periodic refresh (tick-synced) from the forge control point. */
    public static synchronized void requestRefresh() {
        count(Invalidation.REFRESH);
        if (scheduler == null) {
            return;
        }
        if (redrawGateApplies()) {
            pendingRefreshRedraw = true;
            if (!redrawGateDue()) {
                pendingRedrawDeferred = true;
                redrawGateDeferred++;
            }
            return;
        }
        REDRAW_GATE.markDrawn(redrawGateNow());
        scheduler.requestRefresh();
    }

    /**
     * Whether a cached-element repaint may start now (#3410). The cap applies only with
     * vsync off: with vsync on, presentation already runs at refresh and today's
     * zero-delay invalidation stands. An unknown or absurd measured interval is
     * uncapped, never a guessed cap ({@link HudRefreshGate#due}).
     */
    private static boolean redrawGateApplies() {
        boolean vsync = redrawGateVsyncOverride != null
                ? redrawGateVsyncOverride.booleanValue()
                : VulkanSwapchain.vsyncRequested();
        return !vsync && HudRefreshGate.facet$validInterval(redrawGateInterval());
    }

    private static long redrawGateInterval() {
        return redrawGateIntervalOverride != null
                ? redrawGateIntervalOverride.longValue()
                : FacetFramePacing.measuredRefreshIntervalNanos();
    }

    private static boolean redrawGateDue() {
        return !redrawGateApplies()
                || REDRAW_GATE.due(redrawGateNow(), redrawGateInterval());
    }

    private static long redrawGateNow() {
        return redrawGateNowOverride != null
                ? redrawGateNowOverride.longValue()
                : System.nanoTime();
    }

    /**
     * Releases a deferred repaint at the frame head once its display interval arrives,
     * before the scheduler hands out this frame's pass, so the released cycle starts on
     * this frame rather than the next. If the cap stopped applying meanwhile (vsync
     * turned on, refresh no longer measured), the repaint releases at once: deferring
     * under today's-behaviour conditions would only add latency.
     */
    private static void releasePendingRedraw() {
        if ((!pendingVanillaRedraw && !pendingRefreshRedraw) || scheduler == null) {
            return;
        }
        if (!redrawGateDue()) {
            return;
        }
        boolean vanilla = pendingVanillaRedraw;
        boolean refresh = pendingRefreshRedraw;
        boolean deferred = pendingRedrawDeferred;
        pendingVanillaRedraw = false;
        pendingRefreshRedraw = false;
        pendingRedrawDeferred = false;
        REDRAW_GATE.markDrawn(redrawGateNow());
        if (deferred) {
            redrawGateReleased++;
        }
        if (vanilla) {
            scheduler.invalidateCoalesced();
        }
        if (refresh) {
            scheduler.requestRefresh();
        }
    }

    /** Test seam: pins the redraw gate's vsync/interval/clock inputs; nulls restore production. */
    static synchronized void setRedrawGateInputsForTest(Boolean vsync, Long intervalNanos,
                                                       Long nowNanos) {
        redrawGateVsyncOverride = vsync;
        redrawGateIntervalOverride = intervalNanos;
        redrawGateNowOverride = nowNanos;
    }

    /** {@return repaint requests the #3410 gate deferred past their request frame}. */
    static synchronized long redrawGateDeferred() {
        return redrawGateDeferred;
    }

    /** {@return deferred repaints the #3410 gate has released at a frame head}. */
    static synchronized long redrawGateReleased() {
        return redrawGateReleased;
    }

    private static void count(Invalidation kind) {
        INVALIDATIONS.merge(kind, 1L, Long::sum);
    }

    /**
     * {@return whether a completed front face exists in the target's current allocation}.
     * The generation match is load-bearing: after a resize/format realloc the scheduler still
     * counts the completed cycle and the new faces stand allocated, but their contents are
     * undefined, so neither the composite nor element skipping may treat them as a front face
     * until a fresh cycle completes into them.
     */
    public static synchronized boolean presentable() {
        return scheduler != null && scheduler.cyclesCompleted() > 0
                && target != null && target.allocated()
                && presentableGeneration == target.allocationsMade();
    }

    /**
     * {@return whether a live recorder-side composite seat is currently registered}.
     * The forge controller ANDs this into its skip gate ({@link #canSkipCachedElements()}), so
     * element skipping can never engage unless a real composite seat is bound.
     */
    public static synchronized boolean compositeWired() {
        return compositeSeat != null;
    }

    private static void ensureTarget(int width, int height) {
        if (context == null || width <= 0 || height <= 0) {
            return;
        }
        if (target == null) {
            int memoryType = context.memoryTypeIndex(0xFFFFFFFF,
                    org.lwjgl.vulkan.VK13.VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, "hud cache target");
            TransientAttachmentSlab slab = new TransientAttachmentSlab(context.device(), memoryType);
            target = new HudCacheTarget(new HudCacheTarget.VulkanImages(context.device()), slab,
                    context.facet$frameColorFormat(), VulkanDepthFormat.chosen());
        }
        long generationBefore = target.allocationsMade();
        target.allocate(width, height, context.facet$frameColorFormat(), VulkanDepthFormat.chosen());
        if (target.allocationsMade() != generationBefore && scheduler != null
                && (presentableGeneration != -1L || scheduler.cyclesCompleted() > 0
                        || scheduler.cycleActive())) {
            // The faces were replaced (resize, format change, or realloc after a release):
            // both now hold undefined contents. Abandon any cycle captured against the old
            // faces and drop the completed front face's generation so nothing composites or
            // skips against the new images until a fresh cycle completes into them. The
            // first-ever allocation skips this: no cycle has run against any faces yet, and
            // the scheduler's pending first cycle is already the fresh capture.
            presentableGeneration = -1L;
            backFaceNeedsClear = false;
            count(Invalidation.STRUCTURAL);
            scheduler.invalidate();
        }
    }

    public static synchronized Snapshot snapshot() {
        long invalidations = 0L;
        for (long value : INVALIDATIONS.values()) {
            invalidations += value;
        }
        return new Snapshot(enabled, refreshHz, context != null,
                target != null && target.allocated(),
                target == null ? 0L : target.allocatedBytes(),
                scheduler == null ? HudCacheTarget.FRONT : scheduler.frontFace(),
                scheduler == null ? 0L : scheduler.cyclesCompleted(),
                scheduler == null ? 0L : scheduler.cyclesAbandoned(),
                scheduler == null ? HudScheduler.StartReason.FIRST : scheduler.lastStartReason(),
                invalidations, passesCompleted, framesHeaded);
    }

    /** The instrument line (CELTIUM_HUD_CACHE seat of the ruling's §2.3 item 4). */
    public static synchronized String hudCacheLine() {
        Snapshot s = snapshot();
        return "FACET_HUD_CACHE enabled=" + s.enabled()
                + " allocated=" + s.allocated()
                + " allocatedBytes=" + s.allocatedBytes()
                + " frontFace=" + s.frontFace()
                + " cyclesCompleted=" + s.cyclesCompleted()
                + " cyclesAbandoned=" + s.cyclesAbandoned()
                + " lastStart=" + s.lastStartReason()
                + " invalidations=" + s.invalidations()
                + " structural=" + INVALIDATIONS.getOrDefault(Invalidation.STRUCTURAL, 0L)
                + " vanilla=" + INVALIDATIONS.getOrDefault(Invalidation.VANILLA, 0L)
                + " refresh=" + INVALIDATIONS.getOrDefault(Invalidation.REFRESH, 0L)
                + " passes=" + s.passesCompleted()
                + " groupsClassified=" + groupsClassified
                + " groupsCacheable=" + groupsCacheable
                + " groupsOver=" + GROUP_CLASSES[HudGroupClass.Category.OVER.ordinal()]
                + " groupsReplace=" + GROUP_CLASSES[HudGroupClass.Category.REPLACE.ordinal()]
                + " groupsDepth=" + GROUP_CLASSES[HudGroupClass.Category.DEPTH.ordinal()]
                + " groupsDepthLive=" + groupsDepthLive
                + " groupsDepthCaptured=" + groupsDepthCaptured
                + " depthLiveByElement=" + depthLiveByElementLine()
                + " depthLiveNoneBySite=" + depthLiveNoneBySiteLine()
                + " depthLiveNoneByCaller=" + depthLiveNoneByCallerLine()
                + " groupsMask=" + GROUP_CLASSES[HudGroupClass.Category.MASK.ordinal()]
                + " groupsTarget=" + GROUP_CLASSES[HudGroupClass.Category.TARGET.ordinal()]
                + " groupsBlend=" + GROUP_CLASSES[HudGroupClass.Category.BLEND.ordinal()]
                + " groupsNoState=" + GROUP_CLASSES[HudGroupClass.Category.NO_STATE.ordinal()]
                + " postAllSkipped=" + postAllSkipped
                + " postAllCaptured=" + postAllCaptured
                + " postAllLiveDraws=" + postAllLiveDraws
                + " liveElementDraws=" + liveElementDraws
                + " liveDrawsByElement=" + LIVE_DRAW_CENSUS.line(ELEMENT_NAMES, System.nanoTime())
                + " cachedElementCaptures=" + cachedElementCaptures
                + " cachedElementSkips=" + cachedElementSkips
                + " gatedElementSkips=" + gatedElementSkips
                + " hotbarTransitionSkips=" + hotbarTransitionSkips
                + " hotbarLiveAnimated=" + hotbarLiveAnimated
                + " hotbarTransitionPending=" + (hotbarTransitionPending == null
                        ? "none" : hotbarTransitionPending.toString())
                + " framesHeaded=" + s.framesHeaded()
                + " composites=" + compositesRecorded
                + " compositesDisplay=" + compositesDisplayOrder.get()
                + " compositesGl=" + compositesGlOrder.get()
                + " captureWindows=" + captureWindows
                + " captureFlipSuppressed=" + captureFlipSuppressed
                + " presentable=" + presentable()
                + " compositeWired=" + compositeWired()
                + " riding=" + ridingActive
                + " ridingBypassFrames=" + ridingBypassFrames
                + " redrawGateDeferred=" + redrawGateDeferred
                + " redrawGateReleased=" + redrawGateReleased
                + " redrawGatePending=" + (pendingVanillaRedraw || pendingRefreshRedraw);
    }

    // -- test seam (the caller census flag is a process property; tests drive the state directly) --
    static void setCallerCensusForTest(boolean enabled) {
        callerCensus = enabled;
    }

    /** Test/reset seat: clears every static so one test cannot leak state into the next. */
    static synchronized void resetForTest() {
        enabled = false;
        callerCensus = callerCensusFromProperty();
        refreshHz = 10;
        context = null;
        target = null;
        presentableGeneration = -1L;
        scheduler = null;
        compositeSeat = null;
        passInFlight = false;
        currentRange = null;
        redirectActive = false;
        releasePending = false;
        backFaceNeedsClear = false;
        cycleRedirected = false;
        passCaptureFailed = false;
        cycleDrew = false;
        frontFaceEmpty = false;
        lastGuiGroupCount = 0;
        passesCompleted = 0L;
        framesHeaded = 0L;
        compositesRecorded = 0L;
        compositesDisplayOrder.set(0L);
        compositesGlOrder.set(0L);
        captureWindows = 0L;
        captureFlipSuppressed = 0L;
        redirectTransitions = 0L;
        ridingActive = false;
        ridingBypassFrames = 0L;
        groupsClassified = 0L;
        groupsCacheable = 0L;
        groupsDepthLive = 0L;
        groupsDepthCaptured = 0L;
        java.util.Arrays.fill(DEPTH_LIVE_BY_ELEMENT, 0L);
        java.util.Arrays.fill(DEPTH_LIVE_NONE_BY_SITE, 0L);
        DEPTH_LIVE_NONE_CALLER_KEYS.clear();
        java.util.Arrays.fill(depthLiveNoneCallerCounts, 0L);
        depthLiveNoneCallerSize = 0;
        elementWindowOpened = false;
        overlayDispatchDepth = 0;
        pendingElementClear = false;
        java.util.Arrays.fill(ELEMENT_NAMES, null);
        ELEMENT_NAMES[NO_ELEMENT] = "NONE";
        currentElement = NO_ELEMENT;
        java.util.Arrays.fill(GROUP_CLASSES, 0L);
        postAllSkipped = 0L;
        postAllCaptured = 0L;
        postAllLiveDraws = 0L;
        liveElementDraws = 0L;
        LIVE_DRAW_CENSUS.reset();
        cachedElementCaptures = 0L;
        cachedElementSkips = 0L;
        gatedElementSkips = 0L;
        hotbarTransitionSkips = 0L;
        hotbarLiveAnimated = false;
        hotbarTransitionPending = null;
        pendingVanillaRedraw = false;
        pendingRefreshRedraw = false;
        pendingRedrawDeferred = false;
        redrawGateDeferred = 0L;
        redrawGateReleased = 0L;
        redrawGateVsyncOverride = null;
        redrawGateIntervalOverride = null;
        redrawGateNowOverride = null;
        REDRAW_GATE.reset();
        INVALIDATIONS.clear();
    }
}
