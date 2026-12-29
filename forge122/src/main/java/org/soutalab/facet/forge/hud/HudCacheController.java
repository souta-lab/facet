package org.soutalab.facet.forge.hud;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.potion.PotionEffect;
import net.minecraft.scoreboard.Score;
import net.minecraft.scoreboard.ScoreObjective;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.world.World;
import net.minecraftforge.client.GuiIngameForge;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import org.soutalab.facet.forge.gui.GuiItemBakeController;
import org.soutalab.facet.forge.ui.ShaderPackAccess;
import org.soutalab.facet.vulkan.hud.HudCacheRuntime;
import org.soutalab.facet.vulkan.hud.HudPassPartition;

import java.util.Collection;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/**
 * The HUD cache's single control point on the forge side (ruling §2.2.1): it wraps
 * {@code GuiIngameForge.renderGameOverlay} (through the existing {@code GuiIngameMixin} head/tail
 * seats - no second mixin on that method), evaluates the three invalidation layers at the frame
 * head, classifies overlay elements into the ruling's Live set and the cached set, and drives
 * {@link HudCacheRuntime}'s measured scheduler with the real gui wall time.
 * <p>
 * Element classification (§2.2.2): CROSSHAIRS, VIGNETTE, HELMET, PORTAL, DEBUG and FPS_GRAPH are
 * always Live, as is anything the user names in {@code hudCacheLiveExclusions}. HOTBAR is also
 * dynamically Live while an actual hotbar-element item draw glints or uses an animated sprite
 * (#2844 seat 1), so animation runs at its intended rate instead of the bounded-refresh rate;
 * the whole element is the granularity because the front face composites after live elements.
 * The first-person hand is not an overlay element at all and is never touched. A cached element's
 * {@code RenderGameOverlayEvent.Pre} is cancelled - the actual CPU skip, the whole point of the
 * cache - only while the runtime reports a completed front face <em>and</em> the recorder-side
 * composite seat is wired ({@link HudCacheRuntime#compositeWired()}). Until that seat exists the
 * gate stays closed, every element draws live every frame, and the cache's cycles run on the
 * real measured costs so the day the composite lands, the skip engages with a warm cost model
 * and a proven invalidation layer. Presentation can therefore never hole in the current build.
 * <p>
 * Invalidation layers: (1) structural - display size, gui scale, world/dimension identity,
 * screen open state, hideGUI, shader-pack identity - immediate; (2) the vanilla fingerprint
 * ({@link VanillaHudFingerprint}) - immediate; (3) the bounded refresh - world tick advance or
 * the configured {@code hudCacheRefreshHz} interval, whichever first.
 */
public final class HudCacheController {

    /** Package-private seam so unit tests can drive the event gates without a live Vulkan device. */
    interface RuntimeBridge {
        boolean canSkipCachedElements();
        boolean rebuilding();
        /** Whether a rebuild cycle is active, including between its pass frames. */
        boolean cycleActive();
        void setRedirectToBackFace(boolean active);
        void onFrameEnd(long guiNanos);
        /** Abandons this frame's pass without completing it (Pre(ALL) was cancelled). */
        void abandonPass();
        void compositeFrontIfReady();
        /** The pass range the scheduler handed out at this frame's head, or null on a HIT frame. */
        HudPassPartition.Range currentPassRange();
        /** Whether a completed front face exists to cover elements this pass suppresses. */
        boolean presentable();
        /** Whether a recorder-side composite seat will actually present the front face. */
        boolean compositeWired();
        long cyclesCompleted();
        void invalidateStructural();
        void noteLiveElementDraw();
        /** Opens an element draw window for the per-element DEPTH-live census (q-2510). */
        default void noteCurrentElement(int slot, String name) {
        }
        /** Closes the element draw window opened by {@link #noteCurrentElement}. */
        default void clearCurrentElement() {
        }
        /** Opens an overlay dispatch surround (q-2580, see HudCacheRuntime). */
        default void noteOverlayDispatchBegin() {
        }
        /** Closes an overlay dispatch surround opened by {@link #noteOverlayDispatchBegin}. */
        default void noteOverlayDispatchEnd() {
        }
        /** Resets a leaked overlay dispatch surround at the frame boundary. */
        default void resetOverlayDispatch() {
        }
        void noteCachedElementCapture();
        void noteCachedElementSkip();
        void noteGatedElementSkip();
        void noteHotbarTransitionSkip();
        void notePostAllSkipped();
        void notePostAllCaptured();
        void notePostAllLiveDraw();
        void noteHotbarLiveState(boolean liveAnimated, Boolean transitionPending);

        /** Forge's running offset for the bars stacked on the left (hearts, armour). */
        default int leftBarOffset() {
            return GuiIngameForge.left_height;
        }

        /** Forge's running offset for the bars stacked on the right (food, mount, air). */
        default int rightBarOffset() {
            return GuiIngameForge.right_height;
        }

        /** Advances both running offsets by what a suppressed element would have added. */
        default void advanceBarOffsets(int left, int right) {
            GuiIngameForge.left_height += left;
            GuiIngameForge.right_height += right;
        }
    }

    private static final RuntimeBridge PRODUCTION_BRIDGE = new RuntimeBridge() {
        @Override
        public boolean canSkipCachedElements() {
            return HudCacheRuntime.canSkipCachedElements();
        }

        @Override
        public boolean rebuilding() {
            return HudCacheRuntime.rebuilding();
        }

        @Override
        public boolean cycleActive() {
            return HudCacheRuntime.cycleActive();
        }

        @Override
        public void setRedirectToBackFace(boolean active) {
            HudCacheRuntime.setRedirectToBackFace(active);
        }

        @Override
        public void onFrameEnd(long guiNanos) {
            HudCacheRuntime.onFrameEnd(guiNanos);
        }

        @Override
        public void abandonPass() {
            HudCacheRuntime.abandonFramePass();
        }

        @Override
        public void compositeFrontIfReady() {
            HudCacheRuntime.compositeFrontIfReady();
        }

        @Override
        public HudPassPartition.Range currentPassRange() {
            return HudCacheRuntime.currentPassRange();
        }

        @Override
        public boolean presentable() {
            return HudCacheRuntime.presentable();
        }

        @Override
        public boolean compositeWired() {
            return HudCacheRuntime.compositeWired();
        }

        @Override
        public long cyclesCompleted() {
            return HudCacheRuntime.snapshot().cyclesCompleted();
        }

        @Override
        public void invalidateStructural() {
            HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.STRUCTURAL);
        }

        @Override
        public void noteLiveElementDraw() {
            HudCacheRuntime.noteLiveElementDraw();
        }

        @Override
        public void noteCurrentElement(int slot, String name) {
            HudCacheRuntime.noteCurrentElement(slot, name);
        }

        @Override
        public void clearCurrentElement() {
            HudCacheRuntime.clearCurrentElement();
        }

        @Override
        public void noteOverlayDispatchBegin() {
            HudCacheRuntime.noteOverlayDispatchBegin();
        }

        @Override
        public void noteOverlayDispatchEnd() {
            HudCacheRuntime.noteOverlayDispatchEnd();
        }

        @Override
        public void resetOverlayDispatch() {
            HudCacheRuntime.resetOverlayDispatch();
        }

        @Override
        public void noteCachedElementCapture() {
            HudCacheRuntime.noteCachedElementCapture();
        }

        @Override
        public void noteCachedElementSkip() {
            HudCacheRuntime.noteCachedElementSkip();
        }

        @Override
        public void noteGatedElementSkip() {
            HudCacheRuntime.noteGatedElementSkip();
        }

        @Override
        public void noteHotbarTransitionSkip() {
            HudCacheRuntime.noteHotbarTransitionSkip();
        }

        @Override
        public void notePostAllSkipped() {
            HudCacheRuntime.notePostAllSkipped();
        }

        @Override
        public void notePostAllCaptured() {
            HudCacheRuntime.notePostAllCaptured();
        }

        @Override
        public void notePostAllLiveDraw() {
            HudCacheRuntime.notePostAllLiveDraw();
        }

        @Override
        public void noteHotbarLiveState(boolean liveAnimated, Boolean transitionPending) {
            HudCacheRuntime.noteHotbarLiveState(liveAnimated, transitionPending);
        }
    };

    /**
     * The capture slots one HUD redraw is partitioned over (q-facet-v040-1365): every cached
     * element type in the fixed order below, plus one trailing slot for the {@code Post(ALL)} bus
     * post. The scheduler's partition ranges index these slots, so a pass boundary is a statement
     * about elements, not about the recorder's gui groups. The order is fixed so a slot names the
     * same element in every cycle; an element a user exclusion turns Live keeps its slot (the
     * pass that owns it simply captures one element less).
     */
    static final java.util.List<RenderGameOverlayEvent.ElementType> CAPTURE_SLOTS = java.util.List.of(
            RenderGameOverlayEvent.ElementType.HOTBAR,
            RenderGameOverlayEvent.ElementType.HEALTH,
            RenderGameOverlayEvent.ElementType.ARMOR,
            RenderGameOverlayEvent.ElementType.FOOD,
            RenderGameOverlayEvent.ElementType.AIR,
            RenderGameOverlayEvent.ElementType.EXPERIENCE,
            RenderGameOverlayEvent.ElementType.BOSSHEALTH,
            RenderGameOverlayEvent.ElementType.TEXT,
            RenderGameOverlayEvent.ElementType.HEALTHMOUNT,
            RenderGameOverlayEvent.ElementType.JUMPBAR,
            RenderGameOverlayEvent.ElementType.CHAT,
            RenderGameOverlayEvent.ElementType.PLAYER_LIST,
            RenderGameOverlayEvent.ElementType.POTION_ICONS,
            RenderGameOverlayEvent.ElementType.SUBTITLES);

    /** The capture slot of the {@code Post(ALL)} bus post: the last slot of every cycle. */
    static final int POST_ALL_SLOT = CAPTURE_SLOTS.size();

    /** How many capture slots one cycle is partitioned over, Post(ALL) included. */
    static final int CAPTURE_SLOT_COUNT = POST_ALL_SLOT + 1;

    /** {@return the capture slot of {@code type}, or -1 when the type holds no slot}. */
    static int captureSlot(RenderGameOverlayEvent.ElementType type) {
        return CAPTURE_SLOTS.indexOf(type);
    }

    /** The one instance: registered on the event bus by FacetMod, driven by GuiIngameMixin. */
    public static final HudCacheController INSTANCE = new HudCacheController(PRODUCTION_BRIDGE);

    private final RuntimeBridge bridge;

    HudCacheController(RuntimeBridge bridge) {
        this.bridge = bridge;
    }

    void setActiveForTest(boolean active) {
        this.active = active;
    }

    private static volatile Boolean enabledOverride;
    private static volatile Integer refreshHzOverride;
    private static volatile Boolean redrawGateOverride;
    private static volatile java.util.List<String> exclusionsOverride;

    /** Settings-bridge seats (same override pattern as FacetF3Overlay). */
    public static void setEnabledOverride(Boolean enabled) {
        enabledOverride = enabled;
        pushConfig();
    }

    public static void setRefreshHzOverride(Integer refreshHz) {
        refreshHzOverride = refreshHz;
        pushConfig();
    }

    public static void setRedrawGateOverride(Boolean capAtRefresh) {
        redrawGateOverride = capAtRefresh;
        pushConfig();
    }

    public static void setLiveExclusionsOverride(java.util.List<String> exclusions) {
        INSTANCE.applyLiveExclusionsOverride(exclusions);
    }

    /**
     * Instance seat behind {@link #setLiveExclusionsOverride}: applying the set through the
     * controller (rather than purely static state) lets the change reach the runtime bridge,
     * and lets tests drive it with a recording bridge.
     */
    void applyLiveExclusionsOverride(java.util.List<String> exclusions) {
        exclusionsOverride = exclusions;
        Set<String> next = new HashSet<>();
        if (exclusions != null) {
            for (String name : exclusions) {
                String normalized = normalizeLiveExclusion(name);
                if (normalized != null) {
                    next.add(normalized);
                }
            }
        }
        boolean classificationChanged = !canonicalExclusions(LIVE_BY_NAME)
                .equals(canonicalExclusions(next));
        LIVE_BY_NAME.clear();
        LIVE_BY_NAME.addAll(next);
        // #3377: HOTBAR reclassifies through its transition seat, but every
        // other element and Post(ALL) flip instantly while the completed
        // front face was built under the old set - adding an exclusion would
        // double-draw over the captured copy, removing one would hole the
        // element behind a face that excludes it, until a bounded-refresh
        // cycle happened to rebuild (and an in-flight cycle captured some
        // slots under the old classification, so its mixed face could flip
        // first). Spend one structural invalidation, which abandons any
        // mixed cycle and rebuilds under the new set at once. The cycle test
        // is cycleActive(), not rebuilding(): between pass frames no pass is
        // in flight, yet earlier passes already captured under the old set
        // (and on a first/resize/seat cycle nothing is presentable yet), so
        // rebuilding() alone would let the mixed face flip. With no front
        // face presentable and no cycle active (the startup push, cache
        // disabled, faces released, a merely pending cycle) the next cycle
        // already builds under the new set, so invalidating would be
        // spurious; an unchanged re-push (settings Apply) never invalidates
        // either.
        if (classificationChanged && (this.bridge.presentable() || this.bridge.cycleActive())) {
            this.bridge.invalidateStructural();
        }
    }

    /**
     * One configured live-exclusion name in its canonical spelling, or
     * {@code null} when the entry names nothing. Token whitespace is
     * ASCII: {@code String.trim} would also strip control pads and land
     * a control-padded {@code POST_ALL} as the canonical exclusion,
     * even though an em-space pad already keeps its pad and misses
     * every element. Case folding is ASCII-only too:
     * {@code String.toUpperCase} also folds the long s to {@code S} and
     * the dotless i to {@code I}, so a {@code po\u017ft_all} or
     * {@code v\u0131gnette} entry landed as the canonical exclusion
     * instead of missing like any other non-ASCII spelling.
     */
    static String normalizeLiveExclusion(String name) {
        if (name == null) {
            return null;
        }
        String trimmed = asciiTrim(name);
        return trimmed.isEmpty() ? null : asciiUpper(trimmed);
    }

    private static String asciiUpper(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            out.append(c >= 'a' && c <= 'z' ? (char) (c - ('a' - 'A')) : c);
        }
        return out.toString();
    }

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
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000b' || c == '\f' || c == '\r';
    }

    /**
     * The exclusion set reduced to what reclassifies instantly: HOTBAR is
     * dropped (its transition seat owns that change) and the {@code ALL} /
     * {@code POST_ALL} spellings of the Post(ALL) seat are folded together,
     * so swapping spellings does not read as a classification change.
     */
    private static Set<String> canonicalExclusions(Set<String> exclusions) {
        Set<String> canonical = new HashSet<>(exclusions);
        canonical.remove(RenderGameOverlayEvent.ElementType.HOTBAR.name());
        if (canonical.remove("ALL")) {
            canonical.add("POST_ALL");
        }
        return canonical;
    }

    private static void pushConfig() {
        HudCacheRuntime.configure(Boolean.TRUE.equals(enabledOverride),
                refreshHzOverride == null ? 10 : refreshHzOverride.intValue());
        HudCacheRuntime.setRedrawGateEnabled(!Boolean.FALSE.equals(redrawGateOverride));
    }

    private static final Set<String> LIVE_BY_NAME = new HashSet<>();

    private final HudBarOffsets barOffsets = new HudBarOffsets();
    private final VanillaHudFingerprint fingerprint = new VanillaHudFingerprint();
    private final VanillaHudFingerprint.Fields fields = new VanillaHudFingerprint.Fields();
    /** Controller-owned potion scratch, reused across frames; render-thread only. */
    private int[] potionIdsScratch = new int[VanillaHudFingerprint.POTION_SLOTS];
    private int[] potionAmpsScratch = new int[VanillaHudFingerprint.POTION_SLOTS];
    /** Cached {@link ScaledResolution}, rebuilt only when its inputs change; render-thread only. */
    private ScaledResolution cachedResolution;
    private Minecraft cachedResolutionMc;
    private int cachedResolutionDisplayWidth = -1;
    private int cachedResolutionDisplayHeight = -1;
    private int cachedResolutionGuiScale = Integer.MIN_VALUE;
    private boolean cachedResolutionUnicode;

    private boolean active;
    /** A later listener cancelled Pre(ALL): Forge skipped the whole overlay this frame. */
    private boolean frameAborted;
    private int lastWidth = -1;
    private int lastHeight = -1;
    private int lastScale = -1;
    private int lastDisplayWidth = -1;
    private int lastDisplayHeight = -1;
    private World lastWorld;
    private int lastDimension = Integer.MIN_VALUE;
    private boolean lastScreenOpen;
    private boolean lastHideGui;
    private int lastPackIdentity;
    private int lastRidingEntityId;
    private long lastRefreshNanos;
    private boolean hotbarLiveAnimated;
    private boolean observedHotbarAnimated;
    private Boolean pendingHotbarLive;
    private boolean hotbarTransitionInvalidationPending;
    private boolean hotbarTransitionStarted;
    private long hotbarTransitionCycleBaseline = -1L;
    private boolean lastUserHotbarExcluded;
    private int hotbarDrawDepth;
    private boolean hotbarDrawAnimated;
    private boolean hotbarStatePublished;
    private boolean publishedHotbarLiveAnimated;
    private Boolean publishedHotbarTransitionPending;

    static boolean isLiveElement(RenderGameOverlayEvent.ElementType type, Set<String> userExclusions) {
        // ALL is deliberately absent: it is the frame bracket marker, not a drawable
        // element. Post(ALL) listeners (Xaero et al.) are governed solely by the
        // Post(ALL) contract (isPostAllCached + user exclusions); classifying ALL as
        // Live here made the element table contradict that contract and forced the
        // redirect back to main at the ALL boundary (item 18, FIX0841-2026-12-08).
        switch (type) {
            case CROSSHAIRS:
            case VIGNETTE:
            case HELMET:
            case PORTAL:
            case DEBUG:
            case FPS_GRAPH:
                return true;
            default:
                return userExclusions != null && !userExclusions.isEmpty() && userExclusions.contains(type.name());
        }
    }

    /**
     * Layer-3 bounded refresh, judged on the configured interval alone (ruling 2026-12-07,
     * finding 2). The previous form OR-ed in world-tick advance, and since the world tick runs
     * at 20 Hz, any {@code hudCacheRefreshHz} below 20 was silently overwritten to 20 Hz.
     * The default interval is 10 Hz (100 ms): the periodic refresh is only the safety net
     * for mod HUD elements, and vanilla state changes are still caught immediately by
     * layer 2's fingerprint, so the net no longer needs the 20 Hz tick rate (see
     * FacetConfig's hudCacheRefreshHz note for the measured cycle attribution).
     */
    static boolean refreshDue(long lastRefreshNanos, long now, int refreshHz) {
        long intervalNanos = 1_000_000_000L / Math.max(10, Math.min(60, refreshHz));
        return lastRefreshNanos == 0L || now - lastRefreshNanos >= intervalNanos;
    }

    /** Post(ALL) is Cached by default; only an explicit POST_ALL / ALL exclusion makes it Live. */
    static boolean isPostAllCached(Set<String> userExclusions) {
        return userExclusions == null || userExclusions.isEmpty()
                || (!userExclusions.contains("POST_ALL") && !userExclusions.contains("ALL"));
    }

    public boolean isPostAllCached() {
        return isPostAllCached(LIVE_BY_NAME);
    }

    boolean hotbarLiveAnimated() {
        return this.hotbarLiveAnimated;
    }

    Boolean pendingHotbarLive() {
        return this.pendingHotbarLive;
    }

    private void publishHotbarLiveState() {
        if (this.hotbarStatePublished
                && this.publishedHotbarLiveAnimated == this.hotbarLiveAnimated
                && Objects.equals(this.publishedHotbarTransitionPending,
                        this.pendingHotbarLive)) {
            return;
        }
        this.hotbarStatePublished = true;
        this.publishedHotbarLiveAnimated = this.hotbarLiveAnimated;
        this.publishedHotbarTransitionPending = this.pendingHotbarLive;
        this.bridge.noteHotbarLiveState(this.hotbarLiveAnimated, this.pendingHotbarLive);
    }

    private void clearPendingHotbarTransition() {
        this.pendingHotbarLive = null;
        this.hotbarTransitionInvalidationPending = false;
        this.hotbarTransitionStarted = false;
        this.hotbarTransitionCycleBaseline = -1L;
        publishHotbarLiveState();
    }

    private void schedulePendingHotbarTransition(boolean targetLive) {
        this.pendingHotbarLive = Boolean.valueOf(targetLive);
        this.hotbarTransitionInvalidationPending = true;
        this.hotbarTransitionStarted = false;
        this.hotbarTransitionCycleBaseline = -1L;
        publishHotbarLiveState();
    }

    /**
     * Commits one actual HOTBAR element draw's animated/glint observation. The applied
     * classification does not flip in the same frame: the front face still contains the
     * opposite hotbar state, so a transition cycle has to complete first (see
     * {@link #beginHotbarTransitionFrame()}).
     */
    void noteHotbarObservation(boolean animated) {
        this.observedHotbarAnimated = animated;
        if (LIVE_BY_NAME.contains(RenderGameOverlayEvent.ElementType.HOTBAR.name())) {
            // User-live: HOTBAR already draws live and capture cycles exclude it
            // from the front face, so the observation is absorbed into the
            // applied classification at once. Scheduling a toggle-on here would
            // survive an exclusion removal that happens before the next active
            // frame head (settings screen bypass) and then suppress HOTBAR
            // behind a front face that already excludes it.
            this.hotbarLiveAnimated = animated;
            if (this.pendingHotbarLive != null) {
                clearPendingHotbarTransition();
            } else {
                publishHotbarLiveState();
            }
            return;
        }
        if (this.pendingHotbarLive != null) {
            if (animated == this.pendingHotbarLive.booleanValue()) {
                publishHotbarLiveState();
                return;
            }
            if (animated == this.hotbarLiveAnimated) {
                if (this.hotbarTransitionStarted
                        && (this.pendingHotbarLive.booleanValue()
                                || (this.bridge.rebuilding() && finalPass()))) {
                    // The content flipped back, but the started cycle still flips
                    // to a face built for the pending classification: toggle-on
                    // cycles exclude HOTBAR on every pass, and a toggle-off cycle
                    // has just captured it on the final pass. Clearing pending
                    // here would leave the applied classification opposite the
                    // flipped face (missing or double-drawn HOTBAR). Keep the
                    // transition; it applies on completion and the next
                    // observation schedules the reverse.
                    publishHotbarLiveState();
                    return;
                }
                // The content flipped back before the cycle captured or excluded
                // HOTBAR. The front face still matches the applied
                // classification, so no transition is owed.
                clearPendingHotbarTransition();
                return;
            }
            if (this.hotbarTransitionStarted && this.bridge.rebuilding() && finalPass()) {
                // User-exclusion removal's capture transition just captured
                // HOTBAR on the final pass; the flipped face will contain it, so
                // going live at once would double-draw. Keep the pending cached
                // transition; the next capture observation schedules toggle-on.
                publishHotbarLiveState();
                return;
            }
            // User-exclusion removal had scheduled a capture transition while the
            // applied dynamic state was cached; animated content appearing instead
            // means the already-excluded front face is correct and HOTBAR can go
            // live at once.
            this.hotbarLiveAnimated = true;
            clearPendingHotbarTransition();
            return;
        }
        if (animated != this.hotbarLiveAnimated) {
            schedulePendingHotbarTransition(animated);
        } else {
            publishHotbarLiveState();
        }
    }

    private void maybeApplyPendingHotbarTransition() {
        if (this.pendingHotbarLive != null && this.hotbarTransitionStarted
                && this.bridge.cyclesCompleted() > this.hotbarTransitionCycleBaseline) {
            this.hotbarLiveAnimated = this.pendingHotbarLive.booleanValue();
            clearPendingHotbarTransition();
        }
    }

    /**
     * Frame-head half of the HOTBAR transition. Toggle-on suppresses HOTBAR behind the
     * old front face during the transition cycle (or draws it live, excluded from
     * capture, when no front face can cover it), so the old face never composites a
     * second hotbar over the live one. Toggle-off keeps HOTBAR live until the final
     * pass captures it; that pass flips and composites in the same frame, so there is
     * no missing-hotbar frame. Exactly one structural invalidation is spent to start
     * the transition cycle.
     */
    void beginHotbarTransitionFrame() {
        boolean userExcluded = LIVE_BY_NAME.contains(RenderGameOverlayEvent.ElementType.HOTBAR.name());
        if (userExcluded) {
            if (!this.lastUserHotbarExcluded) {
                // The front face may still contain HOTBAR; rebuild without it. The
                // intermediate double-draw is the pre-existing user-exclusion-change
                // shape, bounded by this one cycle.
                this.bridge.invalidateStructural();
            }
            this.lastUserHotbarExcluded = true;
            this.hotbarLiveAnimated = this.observedHotbarAnimated;
            if (this.pendingHotbarLive != null) {
                clearPendingHotbarTransition();
            } else {
                publishHotbarLiveState();
            }
            return;
        }
        if (this.lastUserHotbarExcluded && !this.observedHotbarAnimated
                && this.pendingHotbarLive == null) {
            // While user-live, capture cycles excluded HOTBAR from the front face.
            // Removing the exclusion therefore owes the same final-pass capture
            // transition as animated content disappearing, even though the applied
            // dynamic classification is already cached.
            schedulePendingHotbarTransition(false);
        }
        this.lastUserHotbarExcluded = false;
        if (this.pendingHotbarLive == null) {
            publishHotbarLiveState();
            return;
        }
        if (!this.hotbarTransitionStarted) {
            if (this.hotbarTransitionInvalidationPending) {
                this.bridge.invalidateStructural();
                this.hotbarTransitionInvalidationPending = false;
            }
            this.hotbarTransitionCycleBaseline = this.bridge.cyclesCompleted();
            this.hotbarTransitionStarted = true;
            publishHotbarLiveState();
        } else {
            maybeApplyPendingHotbarTransition();
        }
    }

    private boolean finalPass() {
        HudPassPartition.Range range = this.bridge.currentPassRange();
        return range != null && range.endExclusive() == CAPTURE_SLOT_COUNT;
    }

    private void beginHotbarDraw() {
        if (this.hotbarDrawDepth == 0) {
            this.hotbarDrawAnimated = false;
        }
        this.hotbarDrawDepth++;
    }

    /**
     * RenderItem GUI-draw feed. Only item draws inside an actual HOTBAR element count;
     * inventory/screen item draws cannot change the classification. Detection is
     * piggybacked on draws that already happen and uses GuiItemBakeController's
     * identity-memoized detector, so there is no per-frame model scan. Once one
     * animated/glinting stack is seen, the rest of this hotbar draw pays no
     * detection cost.
     * <p>
     * The predicate mirrors what vanilla {@code RenderItem.renderItem} actually
     * draws: a built-in-renderer model goes to its TEISR and neither its quads nor
     * the enchantment foil are ever rendered (the foil call sits in the
     * non-built-in branch), and {@code renderEffect} draws the foil by re-rendering
     * the model's quads, so a quad-less model glints nothing. An enchanted
     * shield/chest or an animated-quad TEISR model therefore does not live-exclude
     * the hotbar. TEISR animation itself remains undetected (separate proposal).
     * Each half is contained separately so a throwing {@code hasEffect} cannot
     * suppress the animated check, or vice versa.
     */
    public void noteGuiItemDraw(ItemStack stack,
                                net.minecraft.client.renderer.block.model.IBakedModel model) {
        if (!this.active || this.hotbarDrawDepth == 0 || this.hotbarDrawAnimated
                || stack == null || stack.isEmpty()) {
            return;
        }
        boolean builtIn = false;
        if (model != null) {
            try {
                builtIn = model.isBuiltInRenderer();
            } catch (RuntimeException error) {
                // Unknown: fall through to the quad/glint checks below.
            }
        }
        if (builtIn) {
            return;
        }
        boolean animated = false;
        try {
            animated = GuiItemBakeController.INSTANCE.hasAnimatedSprite(model);
        } catch (RuntimeException error) {
            // Detection must never break the draw it observes.
        }
        boolean glint = false;
        try {
            glint = stack.hasEffect()
                    && (model == null || GuiItemBakeController.INSTANCE.hasAnyQuad(model));
        } catch (RuntimeException error) {
            // A throwing hasEffect must not suppress the animated half above.
        }
        if (animated || glint) {
            this.hotbarDrawAnimated = true;
        }
    }

    /**
     * True on a HIT frame when the {@code Post(ALL)} bus post itself may be skipped wholesale:
     * {@code GuiIngameMixin} cancels {@code GuiIngameForge.post(ALL)} before the event bus runs,
     * so Post(ALL) listeners (Xaero, JourneyMap, WAILA, ...) pay no Java CPU, no self-FBO
     * switching and no GPU draw at all on cached frames.
     */
    /**
     * Whether the pass split gates slot {@code slot} on this frame. Gating engages only on a
     * rebuilding frame behind a completed front face: the front face is what covers a suppressed
     * element's presentation, so while no cycle has completed yet (the first cycle after the
     * cache enables) nothing is gated and every pass captures every element - a slower first
     * capture, never a hole. The same holds while no composite seat is wired: a front face
     * nobody composites covers nothing, so nothing is gated (the redirect no-ops unwired and
     * elements draw on main). A slot with no range (HIT frame) or no slot at all (-1) is
     * never gated.
     */
    private boolean slotGatedOut(int slot) {
        if (slot < 0 || !this.bridge.rebuilding() || !this.bridge.presentable()
                || !this.bridge.compositeWired()) {
            return false;
        }
        HudPassPartition.Range range = this.bridge.currentPassRange();
        return range != null && !range.contains(slot);
    }

    public boolean shouldSkipPostAll() {
        if (this.active) {
            // Every element is done here; Post(ALL) rows belong to no element.
            this.barOffsets.close(this.bridge.leftBarOffset(), this.bridge.rightBarOffset());
        }
        // Post(ALL) was reached, so the overlay proceeded past Pre(ALL) after all
        // (a still-later listener un-cancelled it): no abort to honour at frame end.
        this.frameAborted = false;
        boolean skip = this.active && isPostAllCached()
                && (this.bridge.canSkipCachedElements() || slotGatedOut(POST_ALL_SLOT));
        if (skip) {
            this.bridge.notePostAllSkipped();
        }
        return skip;
    }

    /**
     * Overlay dispatch surround, opened by {@code GuiIngameMixin} at the head of
     * every {@code GuiIngameForge.pre} / {@code post} bus dispatch (q-2580): the
     * element window opens before the dispatch's first listener runs - a Pre
     * listener at HIGHEST registered before this controller previously drew
     * before {@link #onOverlayPre} opened it - and, through the runtime's
     * deferred clear, stays open until the dispatch returns, so a Post listener
     * running after {@link #onOverlayPostClose}'s LOWEST seat still attributes
     * to the element it post-processes instead of NONE. The census leg of
     * 2026-12-24 (facet-4564census-leg-0523) showed the entire NONE population
     * (75,057 groups, {@code MiniMapOverlayHandler@EVENTBUS_OVERLAY}) lives in
     * an overlay dispatch the old window did not cover whole. Attribution
     * only: no cancel, redirect or skip decision changes here. BOSSINFO is
     * nested inside BOSSHEALTH's dispatch and must not re-surround it.
     */
    public void overlayDispatchBegin(RenderGameOverlayEvent.ElementType type) {
        if (type == RenderGameOverlayEvent.ElementType.BOSSINFO) {
            return;
        }
        this.bridge.noteOverlayDispatchBegin();
        if (this.active) {
            this.bridge.noteCurrentElement(type.ordinal(), type.name());
        }
    }

    /** The closing half of {@link #overlayDispatchBegin}. */
    public void overlayDispatchEnd(RenderGameOverlayEvent.ElementType type) {
        if (type == RenderGameOverlayEvent.ElementType.BOSSINFO) {
            return;
        }
        this.bridge.noteOverlayDispatchEnd();
    }

    /**
     * Called by {@code GuiIngameMixin} immediately before a non-skipped {@code Post(ALL)} bus
     * post: on a MISS (rebuilding) frame the redirect (re-)enters the back face so Post(ALL)
     * listeners drawing to the main target are captured; when Post(ALL) is user-excluded or the
     * cache is not rebuilding, recording stays on / returns to the main target (Live draw).
     */
    public void beforePostAll() {
        if (!this.active) {
            return;
        }
        this.frameAborted = false;
        // Post(ALL) listeners draw under the ALL type: attribute their groups to it.
        this.bridge.noteCurrentElement(
                RenderGameOverlayEvent.ElementType.ALL.ordinal(),
                RenderGameOverlayEvent.ElementType.ALL.name());
        boolean capture = isPostAllCached() && this.bridge.rebuilding() && !slotGatedOut(POST_ALL_SLOT);
        if (capture) {
            this.bridge.notePostAllCaptured();
        } else {
            this.bridge.notePostAllLiveDraw();
        }
        this.bridge.setRedirectToBackFace(capture);
    }

    /**
     * The element gate: on a HIT frame behind a presentable, wired front face, cached elements are
     * skipped outright; on a MISS frame, cached elements are redirected into the cache's back face
     * while Live elements always draw to main. Consecutive cached elements stay redirected across
     * element boundaries without toggling back to main on every {@code Post} event, avoiding
     * redundant immediate-pass window splits during HUD cache rebuilds. Every active element
     * decision (the ALL bracket and the nested BOSSINFO adjunct excluded) is counted exactly
     * once as live, captured, HIT-skipped, pass-gated, or HOTBAR-transition-skipped for
     * Souta's before/after measurement (#2844).
     */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onOverlayPre(RenderGameOverlayEvent.Pre event) {
        if (!this.active) {
            return;
        }
        if (event.getType() == RenderGameOverlayEvent.ElementType.ALL) {
            // Bracket marker, not an element: never cancels (Forge's pre(ALL)
            // gate would skip the whole overlay, Live elements included) and
            // never forces the redirect to main. The Post(ALL) contract below
            // (shouldSkipPostAll / beforePostAll) owns the ALL decision. Another
            // mod cancelling Pre(ALL) is the whole-HUD-hide seat; that is observed
            // by onOverlayPreAllCancelled below, after every ordinary listener ran.
            return;
        }
        if (event.getType() == RenderGameOverlayEvent.ElementType.BOSSINFO) {
            // Nested adjunct, not an element (#3365): GuiBossOverlay posts one
            // BOSSINFO Pre per bar inside BOSSHEALTH, which already made the
            // decision (capture, HIT-skip, or user-excluded Live). Re-deciding
            // here inflated the capture counter per bar and defeated a
            // BOSSHEALTH exclusion (redirect back on rebuild, cancel on HIT);
            // classifying BOSSINFO Live instead would force main mid-capture.
            // Inherit the outer decision: no cancel, redirect, or count change.
            return;
        }
        // An element event proves the overlay proceeded past Pre(ALL), so any abort
        // mark from a cancellation a still-later listener undid no longer applies.
        this.frameAborted = false;
        // Per-element DEPTH-live census (q-2510): this element's draw window runs until
        // its Post event; groups closed inside it are attributed to this element.
        this.bridge.noteCurrentElement(event.getType().ordinal(), event.getType().name());
        decideElement(event);
        // Forge's bars stack on running offsets that a cancelled bar never advances:
        // measure what a drawn element adds, and add it back for a suppressed one so
        // the bars after it keep their row.
        RenderGameOverlayEvent.ElementType type = event.getType();
        int left = this.bridge.leftBarOffset();
        int right = this.bridge.rightBarOffset();
        this.barOffsets.close(left, right);
        if (event.isCanceled()) {
            int leftAdded = this.barOffsets.leftAdded(type);
            int rightAdded = this.barOffsets.rightAdded(type);
            if (leftAdded != 0 || rightAdded != 0) {
                this.bridge.advanceBarOffsets(leftAdded, rightAdded);
            }
        } else {
            this.barOffsets.open(type, left, right);
        }
    }

    /** The draw, capture or suppress decision for one element (see {@link #onOverlayPre}). */
    private void decideElement(RenderGameOverlayEvent.Pre event) {
        boolean hotbar = event.getType() == RenderGameOverlayEvent.ElementType.HOTBAR;
        boolean classifiedLive = isLiveElement(event.getType(), LIVE_BY_NAME);
        if (hotbar && !classifiedLive && this.pendingHotbarLive != null) {
            if (this.pendingHotbarLive.booleanValue()) {
                if (this.bridge.presentable() && this.bridge.compositeWired()
                        && !(this.bridge.rebuilding() && finalPass())) {
                    // Transition cycle: the old front face still presents HOTBAR
                    // and composites this frame. Suppress the element until a
                    // cycle excluding it completes; drawing it live now would
                    // double-draw under the composite.
                    event.setCanceled(true);
                    this.bridge.setRedirectToBackFace(false);
                    this.bridge.noteHotbarTransitionSkip();
                    return;
                }
                // No old front face will composite this frame: either none can
                // cover a suppression, no composite seat is wired, or this is
                // the cycle's final pass, whose frame-end flip composites the
                // new face (which excludes HOTBAR) in this same frame. Draw
                // live while still excluding HOTBAR from capture, so the
                // transition never drops the hotbar for a frame.
                this.bridge.setRedirectToBackFace(false);
                this.bridge.noteLiveElementDraw();
                beginHotbarDraw();
                return;
            }
            if (this.bridge.rebuilding() && finalPass()) {
                // Transition cycle's final pass: capture HOTBAR into the back face.
                // Frame end flips and composites it in this same frame.
                this.bridge.setRedirectToBackFace(true);
                this.bridge.noteCachedElementCapture();
                beginHotbarDraw();
                return;
            }
            // Non-final transition pass: the front face excludes HOTBAR, so it
            // stays live until the final pass captures it.
            this.bridge.setRedirectToBackFace(false);
            this.bridge.noteLiveElementDraw();
            beginHotbarDraw();
            return;
        }
        if (classifiedLive || (hotbar && this.hotbarLiveAnimated)) {
            this.bridge.setRedirectToBackFace(false);
            this.bridge.noteLiveElementDraw();
            if (hotbar) {
                beginHotbarDraw();
            }
            return;
        }
        if (this.bridge.canSkipCachedElements()) {
            event.setCanceled(true);
            this.bridge.noteCachedElementSkip();
        } else if (this.bridge.rebuilding()) {
            if (slotGatedOut(captureSlot(event.getType()))) {
                // Not this pass's element: suppress it for this frame. The completed front
                // face keeps presenting it (slotGatedOut only engages behind one), and the
                // pass that owns its slot captures it later in this same cycle.
                event.setCanceled(true);
                this.bridge.setRedirectToBackFace(false);
                this.bridge.noteGatedElementSkip();
            } else {
                this.bridge.setRedirectToBackFace(true);
                this.bridge.noteCachedElementCapture();
                if (hotbar) {
                    beginHotbarDraw();
                }
            }
        } else {
            // No HIT skip and no rebuild pass (first cycle not presentable, composite
            // unwired, or cache warming): the element draws live on main.
            this.bridge.setRedirectToBackFace(false);
            this.bridge.noteLiveElementDraw();
            if (hotbar) {
                beginHotbarDraw();
            }
        }
    }

    /**
     * The whole-HUD-hide seat: if a later listener cancelled {@code Pre(ALL)}, Forge
     * returns from {@code renderGameOverlay} before any element or {@code Post(ALL)}
     * runs, but {@code frameHead} already started this frame's pass and the RETURN
     * seat still fires {@link #frameEnd(long)}. Mark the frame aborted so frame end
     * neither composites the cached HUD over the hidden frame nor completes the pass
     * as if captured (completing a final pass would flip to a back face missing that
     * pass's elements). LOWEST + {@code receiveCanceled} is load-bearing: default
     * handlers never run on a cancelled event, and the mark must observe the final
     * cancellation state. An element or Post(ALL) event afterwards proves a
     * still-later listener un-cancelled it and clears the mark again.
     */
    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void onOverlayPreAllCancelled(RenderGameOverlayEvent.Pre event) {
        if (this.active && event.getType() == RenderGameOverlayEvent.ElementType.ALL
                && event.isCanceled()) {
            this.frameAborted = true;
        }
    }

    /**
     * Per-element Post boundary: deliberately does not restore the main target. Consecutive
     * cached elements batch into a single back-face window, and since the 2026-12-07 ruling
     * {@code Post(ALL)} is itself a cached element - its redirect state is decided by
     * {@link #beforePostAll()} immediately before the bus post, and {@link #frameEnd(long)}
     * (the tail of {@code func_175180_a}) always restores main-target recording afterwards.
     * HOTBAR Post additionally commits the animated/glint observation gathered from the
     * element's actual item draws; redirect behaviour is unchanged.
     * <p>
     * This seat deliberately no longer closes the element draw window: the window
     * stays open for the whole Post dispatch and is closed by
     * {@link #onOverlayPostClose} at LOWEST, after every other mod's Post listener
     * for this element has drawn. Closing here at HIGHEST attributed all of those
     * draws to NONE instead of the element they post-process: the q-2569 census
     * leg attributed all 63,682 depth-live NONE groups to a single Post listener
     * (Xaero's Minimap {@code MiniMapOverlayHandler}, gate condition 2, q-2571).
     * The redirect is untouched by either seat, so Post listeners observe exactly
     * the same redirect state as before; only the attribution window moved.
     */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onOverlayPost(RenderGameOverlayEvent.Post event) {
        if (event.getType() == RenderGameOverlayEvent.ElementType.HOTBAR
                && this.hotbarDrawDepth > 0) {
            this.hotbarDrawDepth--;
            if (this.hotbarDrawDepth == 0) {
                noteHotbarObservation(this.hotbarDrawAnimated);
            }
        }
    }

    /**
     * The closing half of the per-element Post boundary (see {@link #onOverlayPost}):
     * runs at LOWEST, after every other Post listener for this element has drawn, so
     * groups those listeners open are attributed to this element (the recorder
     * snapshots the element slot at group open) instead of NONE. A listener that
     * itself runs at LOWEST and was registered before this controller may still
     * close its groups after this seat; the next element's {@code Pre} overwrites
     * the slot and {@link #frameHead()} clears it at the frame boundary, so no
     * attribution can leak across elements or frames.
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onOverlayPostClose(RenderGameOverlayEvent.Post event) {
        // BOSSINFO posts nest inside BOSSHEALTH's window; clearing there would
        // re-attribute the outer element's remaining groups to NONE.
        if (event.getType() != RenderGameOverlayEvent.ElementType.BOSSINFO) {
            this.bridge.clearCurrentElement();
        }
    }

    /**
     * Releases the client world reference held for structural-change detection.
     * Called at every client world boundary and when a frame observes no world, so
     * leaving a world (disconnect, dimension switch, shutdown) cannot pin the old
     * {@code WorldClient} (or keep its dimension bit) until the next join.
     */
    public void resetWorldState() {
        this.lastWorld = null;
        this.lastDimension = Integer.MIN_VALUE;
    }

    /** Frame head, called from GuiIngameMixin at the head of func_175180_a. */
    public void frameHead() {
        this.active = false;
        this.frameAborted = false;
        // Exception hardening (#3386): if the previous frame's overlay draw threw,
        // its RETURN seat never ran frameEnd, so the hotbar draw depth/animated
        // flag and the back-face redirect can still be set. Clear them before any
        // bypass early return (disabled / riding / screen) so a bypass frame
        // cannot perpetuate the leak into later draws. On a clean frame all three
        // are already clear and setRedirectToBackFace(false) no-ops in the runtime.
        this.barOffsets.discard();
        this.hotbarDrawDepth = 0;
        this.hotbarDrawAnimated = false;
        this.bridge.setRedirectToBackFace(false);
        this.bridge.resetOverlayDispatch();
        this.bridge.clearCurrentElement();
        if (!Boolean.TRUE.equals(enabledOverride)) {
            // A disable defers the face-image release to the next frame head; this
            // seat is that head, and it must still run while disabled or the
            // release would never happen. One volatile read per HUD frame while
            // off, and only while a release is actually owed.
            if (HudCacheRuntime.hasPendingRelease()) {
                HudCacheRuntime.onFrameHead(0, 0, 0);
            }
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.world == null) {
            // No client world on this frame: record the unload so the retired
            // WorldClient cannot stay pinned behind a bypass return.
            resetWorldState();
        }
        if (mc == null || mc.player == null || mc.world == null || mc.ingameGUI == null) {
            return;
        }
        net.minecraft.entity.Entity ridingEntity = mc.player.getRidingEntity();
        int ridingId = ridingEntity == null ? 0 : ridingEntity.getEntityId();
        if (ridingId != this.lastRidingEntityId) {
            this.lastRidingEntityId = ridingId;
            HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.STRUCTURAL);
            System.out.println("[Facet] FACET_HUD_CACHE_RIDING_BYPASS active=" + (ridingEntity != null)
                    + " ridingEntityId=" + ridingId);
        }
        // #1130: mod vehicle HUDs (GVCR2, Flan's, etc.) draw live per-frame telemetry on
        // RenderGameOverlayEvent.Pre / Post(ALL) while riding non-living or modded mounts.
        // Keep the HUD live while riding so cached-frame event cancellation never hides them.
        if (ridingEntity != null) {
            HudCacheRuntime.onRidingBypass();
            return;
        }
        HudCacheRuntime.noteNotRiding();
        this.active = true;
        beginHotbarTransitionFrame();
        ScaledResolution resolution = scaledResolution(mc);
        int width = resolution.getScaledWidth();
        int height = resolution.getScaledHeight();
        int fbWidth = mc.displayWidth > 0 ? mc.displayWidth : width;
        int fbHeight = mc.displayHeight > 0 ? mc.displayHeight : height;

        boolean structural = false;
        if (width != this.lastWidth || height != this.lastHeight
                || resolution.getScaleFactor() != this.lastScale
                || fbWidth != this.lastDisplayWidth || fbHeight != this.lastDisplayHeight) {
            structural = true;
        }
        if (mc.world != this.lastWorld || mc.player.dimension != this.lastDimension) {
            structural = true;
        }
        boolean screenOpen = mc.currentScreen != null;
        if (screenOpen != this.lastScreenOpen || mc.gameSettings.hideGUI != this.lastHideGui) {
            structural = true;
        }
        int packIdentity = System.identityHashCode(ShaderPackAccess.activePackDirectives());
        if (packIdentity != this.lastPackIdentity) {
            structural = true;
        }
        this.lastWidth = width;
        this.lastHeight = height;
        this.lastScale = resolution.getScaleFactor();
        this.lastDisplayWidth = fbWidth;
        this.lastDisplayHeight = fbHeight;
        this.lastWorld = mc.world;
        this.lastDimension = mc.player.dimension;
        this.lastScreenOpen = screenOpen;
        this.lastHideGui = mc.gameSettings.hideGUI;
        this.lastPackIdentity = packIdentity;
        if (structural) {
            HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.STRUCTURAL);
        }

        fillFields(mc);
        if (this.fingerprint.changed(this.fields)) {
            HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.VANILLA);
        }

        long now = System.nanoTime();
        int refreshHz = refreshHzOverride == null ? 10 : refreshHzOverride.intValue();
        if (refreshDue(this.lastRefreshNanos, now, refreshHz)) {
            HudCacheRuntime.requestRefresh();
            this.lastRefreshNanos = now;
        }

        HudCacheRuntime.onFrameHead(fbWidth, fbHeight, CAPTURE_SLOT_COUNT);
    }

    /**
     * The frame's {@link ScaledResolution}, rebuilt only when one of the inputs the
     * vanilla constructor reads changes: the Minecraft instance, display dimensions,
     * GUI scale, or Unicode font state. Render-thread only; a cached instance is never
     * reused across Minecraft instances.
     */
    private ScaledResolution scaledResolution(Minecraft mc) {
        int guiScale = mc.gameSettings.guiScale;
        boolean unicode = mc.isUnicode();
        if (this.cachedResolution == null
                || this.cachedResolutionMc != mc
                || this.cachedResolutionDisplayWidth != mc.displayWidth
                || this.cachedResolutionDisplayHeight != mc.displayHeight
                || this.cachedResolutionGuiScale != guiScale
                || this.cachedResolutionUnicode != unicode) {
            this.cachedResolution = new ScaledResolution(mc);
            this.cachedResolutionMc = mc;
            this.cachedResolutionDisplayWidth = mc.displayWidth;
            this.cachedResolutionDisplayHeight = mc.displayHeight;
            this.cachedResolutionGuiScale = guiScale;
            this.cachedResolutionUnicode = unicode;
        }
        return this.cachedResolution;
    }

    /** Frame tail, called from GuiIngameMixin at the return of func_175180_a. */
    public void frameEnd(long guiNanos) {
        try {
            // Redirect restore is unconditional (#3386): on an inactive bypass
            // frame a leaked back-face redirect must still return to main, while
            // the runtime frame end and composite stay gated on active so bypass
            // frames never composite. setRedirectToBackFace(false) no-ops when
            // the redirect is already clear.
            this.bridge.setRedirectToBackFace(false);
            if (this.active) {
                if (this.frameAborted) {
                    // Pre(ALL) was cancelled by another mod: nothing drew, so present
                    // nothing cached and abandon the pass instead of completing it.
                    this.bridge.abandonPass();
                } else {
                    this.bridge.onFrameEnd(guiNanos);
                    this.bridge.compositeFrontIfReady();
                    maybeApplyPendingHotbarTransition();
                }
            }
        } finally {
            // A HOTBAR Pre cancelled by a later listener may never pair with a
            // Post, and a throwing composite must not skip the reset: never let
            // draw depth, the animated flag, the abort mark, or active leak
            // into the next frame.
            this.frameAborted = false;
            this.barOffsets.discard();
            this.hotbarDrawDepth = 0;
            this.hotbarDrawAnimated = false;
            this.active = false;
        }
    }

    private void fillFields(Minecraft mc) {
        EntityPlayerSP player = mc.player;
        VanillaHudFingerprint.Fields f = this.fields;
        f.health = player.getHealth();
        f.maxHealth = player.getMaxHealth();
        f.absorption = player.getAbsorptionAmount();
        f.hurtTime = player.hurtTime;
        f.foodLevel = player.getFoodStats().getFoodLevel();
        f.saturation = player.getFoodStats().getSaturationLevel();
        f.armor = player.getTotalArmorValue();
        f.air = player.getAir();
        f.experience = player.experience;
        f.experienceLevel = player.experienceLevel;
        f.currentItem = player.inventory.currentItem;
        for (int slot = 0; slot < VanillaHudFingerprint.SLOT_COUNT; slot++) {
            ItemStack stack = slot < 9
                    ? player.inventory.mainInventory.get(slot)
                    : player.inventory.offHandInventory.get(0);
            if (stack == null || stack.isEmpty()) {
                f.slotItem[slot] = 0;
                f.slotCount[slot] = 0;
                f.slotDamage[slot] = 0;
                f.slotCooldown[slot] = 0;
                f.slotGlint[slot] = 0;
            } else {
                f.slotItem[slot] = Item.getIdFromItem(stack.getItem());
                f.slotCount[slot] = stack.getCount();
                f.slotDamage[slot] = stack.getItemDamage();
                f.slotCooldown[slot] = player.getCooldownTracker().hasCooldown(stack.getItem()) ? 1 : 0;
                // #2844 gap 3: glint appearing or disappearing on an otherwise unchanged
                // stack must invalidate immediately instead of waiting for bounded refresh.
                // Contained like noteGuiItemDraw: a throwing hasEffect must not break the fill.
                int glint = 0;
                try {
                    glint = stack.hasEffect() ? 1 : 0;
                } catch (RuntimeException error) {
                    // Unknown glint state: keep 0; bounded refresh still covers the slot.
                }
                f.slotGlint[slot] = glint;
            }
        }
        fillPotionSignature(player.getActivePotionEffects());
        f.scoreboardSignature = scoreboardSignature(mc.world.getScoreboard());
        net.minecraft.entity.Entity riding = player.getRidingEntity();
        f.mountHealthTimes100 = riding instanceof net.minecraft.entity.EntityLivingBase living
                ? Math.round(living.getHealth() * 100.0f) : -1;
        f.ridingEntityId = riding == null ? 0 : riding.getEntityId();
        int mode = 0;
        if (player.isSpectator()) {
            mode |= 1;
        }
        if (player.capabilities.isCreativeMode) {
            mode |= 2;
        }
        if (mc.gameSettings.hideGUI) {
            mode |= 4;
        }
        f.modeBits = mode;
        fillLookTarget(mc, f);
    }

    /**
     * Fills the crosshair look target (#6237) from {@code objectMouseOver}: look-at tooltips
     * in the cached {@code Post(ALL)} seat follow it, so a target change must invalidate
     * through the fingerprint instead of waiting for the bounded refresh. Identity only
     * (block position + hit side, or entity id), allocation-free: {@code getBlockPos}
     * returns the hit's own position. A null hit, a miss, or a hit missing its block
     * position / entity records no target; a missing hit side records -1.
     */
    private static void fillLookTarget(Minecraft mc, VanillaHudFingerprint.Fields f) {
        net.minecraft.util.math.RayTraceResult hit = mc.objectMouseOver;
        if (hit != null && hit.typeOfHit == net.minecraft.util.math.RayTraceResult.Type.BLOCK) {
            net.minecraft.util.math.BlockPos pos = hit.getBlockPos();
            if (pos != null) {
                f.setLookBlock(pos.getX(), pos.getY(), pos.getZ(),
                        hit.sideHit == null ? -1 : hit.sideHit.getIndex());
                return;
            }
        } else if (hit != null && hit.typeOfHit == net.minecraft.util.math.RayTraceResult.Type.ENTITY
                && hit.entityHit != null) {
            f.setLookEntity(hit.entityHit.getEntityId());
            return;
        }
        f.clearLookTarget();
    }

    /**
     * Fills the potion signature from the controller-owned scratch arrays, cleared
     * and copied prefix-first into {@link #fields}. Render-thread only; steady-state
     * frames allocate nothing, while a larger effect set grows the scratch once.
     */
    void fillPotionSignature(Collection<PotionEffect> effects) {
        VanillaHudFingerprint.Fields f = this.fields;
        java.util.Arrays.fill(f.potionId, 0);
        java.util.Arrays.fill(f.potionAmplifier, 0);
        ensurePotionScratch(effects.size());
        int[] ids = this.potionIdsScratch;
        int[] amps = this.potionAmpsScratch;
        int n = 0;
        for (PotionEffect effect : effects) {
            if (n == ids.length) {
                ensurePotionScratch(n + 1);
                ids = this.potionIdsScratch;
                amps = this.potionAmpsScratch;
            }
            ids[n] = net.minecraft.potion.Potion.getIdFromPotion(effect.getPotion());
            amps[n] = effect.getAmplifier();
            n++;
        }
        // Order-independent: sort by id so the same set in another iteration order reads unchanged.
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                if (ids[j] < ids[i]) {
                    int t = ids[i]; ids[i] = ids[j]; ids[j] = t;
                    t = amps[i]; amps[i] = amps[j]; amps[j] = t;
                }
            }
        }
        int copy = Math.min(n, VanillaHudFingerprint.POTION_SLOTS);
        for (int i = 0; i < copy; i++) {
            f.potionId[i] = ids[i];
            f.potionAmplifier[i] = amps[i];
        }
    }

    /**
     * Grows the controller-owned potion scratch to at least {@code needed} pairs,
     * copying the existing prefix so a mid-iteration grow keeps entries already
     * written. It never shrinks, keeping steady-state frames allocation-free.
     * Render-thread only.
     */
    private void ensurePotionScratch(int needed) {
        if (needed <= this.potionIdsScratch.length) {
            return;
        }
        int capacity = this.potionIdsScratch.length;
        while (capacity < needed) {
            capacity = capacity < 8 ? 8 : capacity << 1;
        }
        int[] ids = new int[capacity];
        int[] amps = new int[capacity];
        System.arraycopy(this.potionIdsScratch, 0, ids, 0, this.potionIdsScratch.length);
        System.arraycopy(this.potionAmpsScratch, 0, amps, 0, this.potionAmpsScratch.length);
        this.potionIdsScratch = ids;
        this.potionAmpsScratch = amps;
    }

    /**
     * Folds the sidebar scoreboard into its signature in one pass, without the
     * per-frame value/entry arrays. Order, objective identity, score values, and
     * null-name handling match {@link VanillaHudFingerprint#foldScoreboard}.
     */
    static int scoreboardSignature(Scoreboard board) {
        if (board == null) {
            return 0;
        }
        ScoreObjective sidebar = board.getObjectiveInDisplaySlot(1);
        if (sidebar == null) {
            return 0;
        }
        Collection<Score> scores = board.getSortedScores(sidebar);
        int folded = VanillaHudFingerprint.foldScoreboardStart(
                System.identityHashCode(sidebar.getName()), scores.size());
        for (Score score : scores) {
            String playerName = score.getPlayerName();
            int entry = playerName == null ? 0 : playerName.hashCode();
            folded = VanillaHudFingerprint.foldScoreboardEntry(folded,
                    score.getScorePoints(), entry);
        }
        return folded;
    }
}
