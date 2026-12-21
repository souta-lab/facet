package org.soutalab.facet.vulkan.hud;

import org.soutalab.facet.vulkan.VulkanContext;
import org.soutalab.facet.vulkan.VulkanDepthFormat;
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

    private static boolean enabled;
    private static int refreshHz = 20;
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
    private static boolean backFaceNeedsClear;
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
    private static boolean screenActive;
    private static long screenBypassFrames;
    private static final Map<Invalidation, Long> INVALIDATIONS = new EnumMap<>(Invalidation.class);

    private HudCacheRuntime() {
    }

    /** Pushes the config values in. Disabling releases the target's images at the next frame head. */
    public static synchronized void configure(boolean useHudCache, int hudCacheRefreshHz) {
        boolean was = enabled;
        enabled = useHudCache;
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
            if (target != null) {
                target.releaseImages();
            }
            passInFlight = false;
        }
    }

    private static long budgetNanos() {
        // One pass per frame at most the refresh slice of a frame: the budget is the
        // per-frame redraw allowance the partition plans against.
        return DEFAULT_BUDGET_NANOS;
    }

    /**
     * The production binding seat, called once from {@code VulkanBackendAdapter}'s constructor.
     * Only the context is kept; the target (and its slab) is created lazily at the first enabled
     * frame head, when the frame colour format is settled rather than provisional.
     */
    public static synchronized void bind(VulkanContext vulkanContext) {
        context = vulkanContext;
        if (scheduler == null) {
            scheduler = new HudScheduler(FALLBACK_GROUP_NANOS, budgetNanos(), MAX_PASSES);
        }
    }

    /** Test seat: installs a scheduler without any device, so cycles can be driven head-less. */
    static synchronized void bindForTest(HudScheduler testScheduler) {
        scheduler = testScheduler;
        context = null;
        target = null;
        presentableGeneration = -1L;
    }

    /** Test seat: installs a scheduler and a device-free target (e.g. backed by a recording fake). */
    static synchronized void bindForTest(HudScheduler testScheduler, HudCacheTarget testTarget) {
        scheduler = testScheduler;
        context = null;
        target = testTarget;
        // The fake may already stand allocated; its generation is only recorded when a cycle
        // completes into it, never assumed from the bind.
        presentableGeneration = -1L;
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
        compositeSeat = seat;
    }

    /** Unregisters {@code seat} if it is the currently bound composite seat (idempotent teardown). */
    public static synchronized void unregisterCompositeSeat(CompositeSeat seat) {
        if (seat != null && compositeSeat == seat) {
            if (redirectActive) {
                seat.setHudCacheRedirect(false);
                redirectActive = false;
            }
            compositeSeat = null;
        }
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
    /**
     * Per-category counts indexed by {@link HudGroupClass.Category#ordinal()}. Incremented once per gui
     * group, so it is a primitive array: an EnumMap merge boxed a fresh {@code Long} per group once a
     * category's count left the {@code Long.valueOf} cache.
     */
    private static final long[] GROUP_CLASSES = new long[HudGroupClass.Category.values().length];
    private static long postAllSkipped;
    private static long postAllCaptured;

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

    /**
     * The recorder's per-group feed: the classification gate's verdict for one gui group.
     * Every category is counted, not just the cacheable total: leg1071b read
     * {@code groupsClassified=9298 groupsCacheable=0} with no way to tell which exclusion rule
     * took the population, so the seat question had to be re-argued from the census design
     * instead of read off the line.
     */
    public static synchronized void noteGuiGroupClass(HudGroupClass.Category category) {
        groupsClassified++;
        if (category != null) {
            GROUP_CLASSES[category.ordinal()]++;
            if (category.cacheable()) {
                groupsCacheable++;
            }
        }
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
        if (!enabled || scheduler == null || screenActive) {
            return null;
        }
        framesHeaded++;
        ensureTarget(width, height);
        if (compositeSeat != null) {
            // #1608 world-stage readback (q-facet-v040-1788): this head seat is the
            // boundary between the frame's main render and its HUD draws.
            compositeSeat.worldStageReadback();
        }
        HudPassPartition.Range range = scheduler.beginFrame(Math.max(1, groupCountHint), null);
        passInFlight = range != null;
        currentRange = range;
        // Only the cycle's first pass clears the back face: later passes load what the earlier
        // passes of this same cycle already drew into it.
        backFaceNeedsClear = passInFlight && range.startInclusive() == 0;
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
        passInFlight = false;
        backFaceNeedsClear = false;
        long cyclesBefore = scheduler.cyclesCompleted();
        scheduler.completePass(guiNanos);
        if (scheduler.cyclesCompleted() != cyclesBefore) {
            // The faces just flipped: the new front face belongs to the target's current
            // allocation generation. A later realloc replaces it with undefined images and
            // moves the generation on, which is what closes presentable() again.
            presentableGeneration = target != null && target.allocated()
                    ? target.allocationsMade() : -1L;
        }
        passesCompleted++;
    }

    /** {@return whether the current frame is rebuilding the back face (MISS frame)}. */
    public static synchronized boolean rebuilding() {
        return enabled && passInFlight;
    }

    /**
     * {@return whether cached overlay elements may be skipped on this frame}.
     * <p>
     * True only when the cache is enabled, this frame is a HIT frame (not rebuilding), a completed
     * front face is allocated, and a real recorder-side composite seat is bound.
     */
    public static synchronized boolean canSkipCachedElements() {
        return enabled && !screenActive && !passInFlight && presentable() && compositeSeat != null;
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
        redirectActive = next;
        redirectTransitions++;
        compositeSeat.setHudCacheRedirect(next);
    }

    /**
     * Composites the completed front face onto the frame image if the cache is enabled, a
     * composite seat is wired, and a completed front face stands allocated. No-op when OFF.
     */
    public static synchronized void compositeFrontIfReady() {
        if (!enabled || ridingActive || screenActive || compositeSeat == null || !presentable()) {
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
     * Consumes the one-shot clear flag for the current rebuild frame's first back-face pass.
     * Returns {@code true} once per rebuild frame so the first attach clears to transparent black
     * and depth 1.0 while later passes in the same frame load what earlier elements drew.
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
        if (!enabled || screenActive || width <= 0 || height <= 0) {
            return false;
        }
        ensureTarget(width, height);
        HudCacheTarget current = target;
        if (current == null || !current.allocated()
                || current.width() != width || current.height() != height
                || current.colorFormat() != colorFormat || current.depthFormat() != depthFormat) {
            return false;
        }
        int face = scheduler == null ? HudCacheTarget.BACK : scheduler.backFace();
        if (current.faceImage(face) == 0L || current.faceView(face) == 0L
                || current.depthImage() == 0L || current.depthView() == 0L) {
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

    /**
     * #2547: Records a screen-open bypass frame and guarantees no stale back-face redirect
     * or in-flight rebuild pass remains active while a screen supersedes the HUD. The front
     * face is retained for the rebuild that follows the screen closing; nothing captures,
     * skips, or composites until {@link #noteScreenClosed()}.
     */
    public static synchronized void onScreenBypass() {
        screenActive = true;
        screenBypassFrames++;
        passInFlight = false;
        backFaceNeedsClear = false;
        currentRange = null;
        if (redirectActive && compositeSeat != null) {
            compositeSeat.setHudCacheRedirect(false);
            redirectTransitions++;
        }
        redirectActive = false;
    }

    /** Clears the screen bypass flag once no screen is open. */
    public static synchronized void noteScreenClosed() {
        screenActive = false;
    }

    /** {@return total frames where HUD caching was bypassed while a screen was open}. */
    public static synchronized long screenBypassFrames() {
        return screenBypassFrames;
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
        if (scheduler != null) {
            if (kind == Invalidation.VANILLA) {
                scheduler.invalidateCoalesced();
            } else {
                scheduler.invalidate();
            }
        }
    }

    /** The bounded periodic refresh (tick-synced) from the forge control point. */
    public static synchronized void requestRefresh() {
        count(Invalidation.REFRESH);
        if (scheduler != null) {
            scheduler.requestRefresh();
        }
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
                + " groupsMask=" + GROUP_CLASSES[HudGroupClass.Category.MASK.ordinal()]
                + " groupsTarget=" + GROUP_CLASSES[HudGroupClass.Category.TARGET.ordinal()]
                + " groupsBlend=" + GROUP_CLASSES[HudGroupClass.Category.BLEND.ordinal()]
                + " groupsNoState=" + GROUP_CLASSES[HudGroupClass.Category.NO_STATE.ordinal()]
                + " postAllSkipped=" + postAllSkipped
                + " postAllCaptured=" + postAllCaptured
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
                + " screen=" + screenActive
                + " screenBypassFrames=" + screenBypassFrames;
    }

    /** Test/reset seat: clears every static so one test cannot leak state into the next. */
    static synchronized void resetForTest() {
        enabled = false;
        refreshHz = 20;
        context = null;
        target = null;
        presentableGeneration = -1L;
        scheduler = null;
        compositeSeat = null;
        passInFlight = false;
        currentRange = null;
        redirectActive = false;
        backFaceNeedsClear = false;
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
        screenActive = false;
        screenBypassFrames = 0L;
        groupsClassified = 0L;
        groupsCacheable = 0L;
        java.util.Arrays.fill(GROUP_CLASSES, 0L);
        postAllSkipped = 0L;
        postAllCaptured = 0L;
        INVALIDATIONS.clear();
    }
}
