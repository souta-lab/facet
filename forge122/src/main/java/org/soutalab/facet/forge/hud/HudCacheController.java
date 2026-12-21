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
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import org.soutalab.facet.forge.ui.ShaderPackAccess;
import org.soutalab.facet.vulkan.hud.HudCacheRuntime;
import org.soutalab.facet.vulkan.hud.HudPassPartition;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

/**
 * The HUD cache's single control point on the forge side (ruling §2.2.1): it wraps
 * {@code GuiIngameForge.renderGameOverlay} (through the existing {@code GuiIngameMixin} head/tail
 * seats - no second mixin on that method), evaluates the three invalidation layers at the frame
 * head, classifies overlay elements into the ruling's Live set and the cached set, and drives
 * {@link HudCacheRuntime}'s measured scheduler with the real gui wall time.
 * <p>
 * Element classification (§2.2.2): CROSSHAIRS, VIGNETTE, HELMET, PORTAL, DEBUG and FPS_GRAPH are
 * always Live, as is anything the user names in {@code hudCacheLiveExclusions}; the first-person
 * hand is not an overlay element at all and is never touched. A cached element's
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
        void setRedirectToBackFace(boolean active);
        void onFrameEnd(long guiNanos);
        void compositeFrontIfReady();
        /** The pass range the scheduler handed out at this frame's head, or null on a HIT frame. */
        HudPassPartition.Range currentPassRange();
        /** Whether a completed front face exists to cover elements this pass suppresses. */
        boolean presentable();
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
        public void setRedirectToBackFace(boolean active) {
            HudCacheRuntime.setRedirectToBackFace(active);
        }

        @Override
        public void onFrameEnd(long guiNanos) {
            HudCacheRuntime.onFrameEnd(guiNanos);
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

    public static void setLiveExclusionsOverride(java.util.List<String> exclusions) {
        exclusionsOverride = exclusions;
        LIVE_BY_NAME.clear();
        if (exclusions != null) {
            for (String name : exclusions) {
                if (name != null && !name.isBlank()) {
                    LIVE_BY_NAME.add(name.trim().toUpperCase(java.util.Locale.ROOT));
                }
            }
        }
    }

    private static void pushConfig() {
        HudCacheRuntime.configure(Boolean.TRUE.equals(enabledOverride),
                refreshHzOverride == null ? 20 : refreshHzOverride.intValue());
    }

    private static final Set<String> LIVE_BY_NAME = new HashSet<>();

    private final VanillaHudFingerprint fingerprint = new VanillaHudFingerprint();
    private final VanillaHudFingerprint.Fields fields = new VanillaHudFingerprint.Fields();

    private boolean active;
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
     * The default 20 Hz interval (50 ms) is one tick, so default behaviour is unchanged;
     * vanilla state changes are still caught immediately by layer 2's fingerprint.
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
     * capture, never a hole. A slot with no range (HIT frame) or no slot at all (-1) is never
     * gated.
     */
    private boolean slotGatedOut(int slot) {
        if (slot < 0 || !this.bridge.rebuilding() || !this.bridge.presentable()) {
            return false;
        }
        HudPassPartition.Range range = this.bridge.currentPassRange();
        return range != null && !range.contains(slot);
    }

    public boolean shouldSkipPostAll() {
        boolean skip = this.active && isPostAllCached()
                && (this.bridge.canSkipCachedElements() || slotGatedOut(POST_ALL_SLOT));
        if (skip) {
            HudCacheRuntime.notePostAllSkipped();
        }
        return skip;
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
        boolean capture = isPostAllCached() && this.bridge.rebuilding() && !slotGatedOut(POST_ALL_SLOT);
        if (capture) {
            HudCacheRuntime.notePostAllCaptured();
        }
        this.bridge.setRedirectToBackFace(capture);
    }

    /**
     * The element gate: on a HIT frame behind a presentable, wired front face, cached elements are
     * skipped outright; on a MISS frame, cached elements are redirected into the cache's back face
     * while Live elements always draw to main. Consecutive cached elements stay redirected across
     * element boundaries without toggling back to main on every {@code Post} event, avoiding
     * redundant immediate-pass window splits during HUD cache rebuilds.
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
            // (shouldSkipPostAll / beforePostAll) owns the ALL decision.
            return;
        }
        if (isLiveElement(event.getType(), LIVE_BY_NAME)) {
            this.bridge.setRedirectToBackFace(false);
            return;
        }
        if (this.bridge.canSkipCachedElements()) {
            event.setCanceled(true);
        } else if (this.bridge.rebuilding()) {
            if (slotGatedOut(captureSlot(event.getType()))) {
                // Not this pass's element: suppress it for this frame. The completed front
                // face keeps presenting it (slotGatedOut only engages behind one), and the
                // pass that owns its slot captures it later in this same cycle.
                event.setCanceled(true);
                this.bridge.setRedirectToBackFace(false);
            } else {
                this.bridge.setRedirectToBackFace(true);
            }
        }
    }

    /**
     * Per-element Post boundary: deliberately does not restore the main target. Consecutive
     * cached elements batch into a single back-face window, and since the 2026-12-07 ruling
     * {@code Post(ALL)} is itself a cached element - its redirect state is decided by
     * {@link #beforePostAll()} immediately before the bus post, and {@link #frameEnd(long)}
     * (the tail of {@code func_175180_a}) always restores main-target recording afterwards.
     */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onOverlayPost(RenderGameOverlayEvent.Post event) {
        // No-op by design; see class contract above.
    }

    /** Frame head, called from GuiIngameMixin at the head of func_175180_a. */
    public void frameHead() {
        this.active = false;
        if (!Boolean.TRUE.equals(enabledOverride)) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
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
        ScaledResolution resolution = new ScaledResolution(mc);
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
        HudCacheRuntime.noteScreenOpen(screenOpen);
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
        int refreshHz = refreshHzOverride == null ? 20 : refreshHzOverride.intValue();
        if (refreshDue(this.lastRefreshNanos, now, refreshHz)) {
            HudCacheRuntime.requestRefresh();
            this.lastRefreshNanos = now;
        }

        HudCacheRuntime.onFrameHead(fbWidth, fbHeight, CAPTURE_SLOT_COUNT);
    }

    /** Frame tail, called from GuiIngameMixin at the return of func_175180_a. */
    public void frameEnd(long guiNanos) {
        if (this.active) {
            this.bridge.setRedirectToBackFace(false);
            this.bridge.onFrameEnd(guiNanos);
            this.bridge.compositeFrontIfReady();
        }
        this.active = false;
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
            } else {
                f.slotItem[slot] = Item.getIdFromItem(stack.getItem());
                f.slotCount[slot] = stack.getCount();
                f.slotDamage[slot] = stack.getItemDamage();
                f.slotCooldown[slot] = player.getCooldownTracker().hasCooldown(stack.getItem()) ? 1 : 0;
            }
        }
        java.util.Arrays.fill(f.potionId, 0);
        java.util.Arrays.fill(f.potionAmplifier, 0);
        Collection<PotionEffect> effects = player.getActivePotionEffects();
        int[] ids = new int[effects.size()];
        int[] amps = new int[effects.size()];
        int n = 0;
        for (PotionEffect effect : effects) {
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
        for (int i = 0; i < Math.min(n, VanillaHudFingerprint.POTION_SLOTS); i++) {
            f.potionId[i] = ids[i];
            f.potionAmplifier[i] = amps[i];
        }
        f.scoreboardSignature = scoreboardSignature(mc);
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
    }

    private static int scoreboardSignature(Minecraft mc) {
        Scoreboard board = mc.world.getScoreboard();
        if (board == null) {
            return 0;
        }
        ScoreObjective sidebar = board.getObjectiveInDisplaySlot(1);
        if (sidebar == null) {
            return 0;
        }
        Collection<Score> scores = board.getSortedScores(sidebar);
        int[] values = new int[scores.size()];
        int[] entries = new int[scores.size()];
        int i = 0;
        for (Score score : scores) {
            values[i] = score.getScorePoints();
            entries[i] = score.getPlayerName() == null ? 0 : score.getPlayerName().hashCode();
            i++;
        }
        return VanillaHudFingerprint.foldScoreboard(System.identityHashCode(sidebar.getName()), values, entries);
    }
}
