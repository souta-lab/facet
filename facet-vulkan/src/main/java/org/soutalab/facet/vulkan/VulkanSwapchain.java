package org.soutalab.facet.vulkan;

import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.harness.HarnessConfig;
import org.soutalab.facet.vulkan.hal.PresentEngine;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWNativeWayland;
import org.lwjgl.glfw.GLFWNativeX11;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRAndroidSurface;
import org.lwjgl.vulkan.KHRWin32Surface;
import org.lwjgl.vulkan.VkWin32SurfaceCreateInfoKHR;
import org.lwjgl.vulkan.KHRWaylandSurface;
import org.lwjgl.vulkan.KHRXlibSurface;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR;
import org.lwjgl.vulkan.VkSurfaceFormatKHR;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;
import org.lwjgl.vulkan.VkAndroidSurfaceCreateInfoKHR;
import org.lwjgl.vulkan.VkWaylandSurfaceCreateInfoKHR;
import org.lwjgl.vulkan.VkXlibSurfaceCreateInfoKHR;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.vulkan.KHRSurface.*;
import static org.lwjgl.vulkan.KHRSwapchain.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Native Vulkan presentation: the S2 foundation for the full-Vulkan goal.
 * <p>
 * Creates a {@code VkSurfaceKHR} from the window GLFW owns, picks a format, present mode and image count from what
 * the surface actually advertises, builds the swapchain and its views, and can acquire, clear and present an image.
 * Every choice is made from the queried capabilities - the platform is taken from {@code glfwGetPlatform()}, the
 * format from the surface's own list - never from a GPU name, and the Wayland and X11 paths are both implemented
 * because the validation harness runs Sway with Xwayland.
 * <p>
 * This class deliberately does not take over presentation from GL yet: in the current hybrid build GL still
 * presents the window, so the swapchain is used for capability evidence and a one-shot present probe until the
 * stages that replace Minecraft's framebuffers land. Threading: render thread only.
 */
public final class VulkanSwapchain {
    /** Startup constants: create() runs once per window, but the properties cannot change mid-run. */
    /**
     * The system property that overrides the transfer-only present decision:
     * {@code facet.vulkan.presentTransferOnly} - {@code "true"} forces the transfer-only shape on
     * any driver, {@code "false"} forbids it on any driver, and anything else (including unset)
     * leaves the decision to {@link #presentTransferOnlyFor(String, int)}'s automatic rule. Read
     * at swapchain creation, not class load: the automatic rule needs the live device's driver,
     * which does not exist yet when this class is initialised.
     */
    static final String PRESENT_TRANSFER_ONLY_PROPERTY = "facet.vulkan.presentTransferOnly";

    /**
     * {@return whether this swapchain generation should be created with transfer-only image
     * usage} - the issue #422 (a) remainder, restored in the current architecture's shape.
     * <p>
     * In the 0.3 line the transfer-only shape was the global default, because that line's only
     * present form wrote swapchain images by blit and clear, never as colour attachments, so
     * requesting {@code COLOR_ATTACHMENT} bought displayable DCC compression metadata on RDNA3
     * proprietary drivers for nothing and the {@code UNDEFINED -> TRANSFER_DST} presents collided
     * with it. The current line's default present form is the direct present, which renders
     * straight into the swapchain image and therefore requires colour-attachment usage - so the
     * 0.3 global default cannot be restored as-is without deleting the direct present on every
     * driver, including the RADV and Intel drivers the 0.3 legs themselves measured clean. The
     * automatic rule is therefore scoped to the seat the finding names: the AMD proprietary
     * driver ({@code VK_DRIVER_ID_AMD_PROPRIETARY_KHR}, the RDNA3 DCC seat). On that driver the
     * generation is created transfer-only, no views are created for it
     * ({@link #imageViewsWanted(int)}), the borrow gate refuses to lend its images as render
     * targets ({@code PresentSwapchain}'s transfer-only bypass), and every frame takes the
     * composed blit present - the 0.3 present shape, on exactly the driver that needs it. An
     * unidentified driver ({@code driverId < 0}, queried before the device contract ran) keeps
     * the direct shape: the seat is a named driver, not a guess.
     */
    static boolean presentTransferOnlyFor(String propertyValue, int driverId) {
        if (asciiEqualsIgnoreCase("true", propertyValue)) {
            return true;
        }
        if (asciiEqualsIgnoreCase("false", propertyValue)) {
            return false;
        }
        return driverId == org.lwjgl.vulkan.KHRDriverProperties.VK_DRIVER_ID_AMD_PROPRIETARY_KHR;
    }

    /**
     * ASCII-only case-insensitive equality for the written switch values
     * above and the SDL compositor names below. {@code String.equalsIgnoreCase}
     * also folds Unicode case, so a long-s spelling (fal\u017fe) of the
     * opt-out forced the direct shape instead of reading as an unrecognised
     * value, and a long-s/dotless-i compositor spelling folded onto the
     * WINDOWS/WIN32/ANDROID surface branches instead of missing like any
     * other unrecognised name.
     */
    static boolean asciiEqualsIgnoreCase(String expected, String value) {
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

    /** As {@link #presentTransferOnlyFor(String, int)}, for the live device and property. */
    private static boolean presentTransferOnly() {
        return presentTransferOnlyFor(System.getProperty(PRESENT_TRANSFER_ONLY_PROPERTY),
                VulkanContext.driverId());
    }
    private static final boolean ASSUME_NO_PRESENT_SUPPORT =
            org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.assumeNoPresentSupport");
    private final VulkanContext context;
    private long surface;
    private final String platform;

    private long swapchain = VK_NULL_HANDLE;
    private long[] images = new long[0];
    private long[] views = new long[0];
    private int format;
    private int colorSpace;
    private int presentMode;
    private int width;
    private int height;

    private String argumentSummary = "not attempted";

    /**
     * Whether the latest {@link #createSwapchain} attempt stopped as a wait - the surface pins a 0x0
     * extent, so no creation was possible - rather than as a refusal. Read by {@link #buildForSurface}
     * on the failure path and carried to the caller in {@link CreationOutcome}; the object itself is
     * deleted on that path, so the flag cannot travel on it.
     */
    private boolean creationAwaitingSurfaceSize;
    /** Whether the latest creation attempt met VK_ERROR_FORMAT_NOT_SUPPORTED from vkCreateSwapchainKHR (issue #1881). */
    private boolean creationFormatNotSupported;

    /** Whether the latest creation attempt met VK_ERROR_SURFACE_LOST_KHR from vkCreateSwapchainKHR (issue #950). */
    private boolean creationSurfaceLost;
    /** What the surface reported at the last creation attempt, and how the request differs from it (BH-18). */
    private String surfaceOffer = "surface-offer: not queried";
    /** The present modes the surface offered at that attempt, by name. */
    private String presentModesOffered = "not enumerated";
    private String reconciliation = "not reconciled";
    /** Whether this swapchain's images were given defined content at creation, and how (issue #422). */
    private String imageInitialization = "not attempted";
    /**
     * Per-image "given defined content inside an ownership period" flags for this generation (item 515, design
     * B2). Sized with {@link #images} when a generation's images are fixed and dropped with them in
     * {@link #delete()}; null means no generation has fixed its images yet. The lifetime is the swapchain
     * object's own - a rebuild is always a new object, so flags can never leak across generations. A flag is
     * set only when the image's initialization-variant present blit has been submitted successfully -
     * never at recording time.
     */
    private boolean[] imageInitialized;
    /** Per-image record that the initialization-variant submission failed; a later present retries the variant. */
    private boolean[] imageInitializationFailed;
    /** This generation's {@link #imageInitializationWanted(int)} verdict, fixed once at creation (condition (c)). */
    private boolean imageInitializationWanted;
    /** Initialization-variant submissions that failed this generation; the flag stays unset and the next present retries. */
    private int imageInitializationFailures;
    /** Initialization-variant submissions that completed this generation; the V3 gate reconciliation counts these. */
    private int imagesInitializedCount;
    /** Times the flag array disagreed with the acquired index - impossible by construction, counted if it happens. */
    private int imageInitializationAnomalies;
    /** Cap on per-event stdout lines for initialization failures and anomalies; the counters always keep counting. */
    private static final int MAX_IMAGE_INIT_LOG_LINES = 8;
    private long acquireSemaphore = VK_NULL_HANDLE;

    /**
     * One acquire semaphore per swapchain image, used round-robin.
     * <p>
     * A single semaphore cannot be reused while a previous wait on it is still pending, which the validation layer
     * reported as VUID-vkAcquireNextImageKHR-semaphore-01779 once this ran per frame instead of once in a probe. Cycling
     * through as many semaphores as there are images keeps the reuse distance at least one full set of images, which is
     * what the presentation engine guarantees.
     */
    private long[] acquireSemaphores;
    // A successful WSI acquire can return its image index before the previous GPU
    // wait completes. Track each synchronous blit submission through its own fence.
    private long[] acquireWaitFences = new long[0];
    private int acquireSemaphoreCursor;
    /**
     * Which image each acquire semaphore was last handed to, and the acquire count at which it happened (audit B12).
     * <p>
     * The semaphore is chosen by cursor <em>before</em> the acquire, because the acquire takes it as an argument, so
     * the code cannot index it by the image it will return. What it can do is remember the pairing: after an acquire
     * returns image {@code i} using semaphore {@code s}, this records that {@code s} belongs to {@code i}. A semaphore
     * whose image has not been acquired again is a semaphore whose previous signal the presentation engine has not
     * necessarily consumed, and handing it to another acquire is the reuse the spec forbids. The table is
     * diagnostic-only for now: it counts the hazard instead of asserting it away, so a leg says whether this machine
     * reaches it before any synchronisation is changed.
     */
    private long[] acquireSemaphoreOwnerImage;
    private long acquireSemaphoreReusesWhileOwned;
    private long acquiresRecorded;
    /** One render-finished semaphore per image, paired with the acquire ones: the presentation waits on these. */
    private long[] renderFinishedSemaphores;
    /** Times the render-finished pool was rebuilt because the swapchain's image count changed. */
    private int renderFinishedPoolRebuilds;
    private int renderFinishedCursor;
    private int presentTraces;
    private final long[] presentWaitSemaphores = new long[2];
    private final long[] presentSignalSemaphores = new long[2];
    /** Partly built semaphore pools that were rolled back instead of abandoned (BH-20), for the report. */
    private int semaphorePoolRollbacks;
    /** Present-support refusals, synthetic or real (BH-19): the count that says the branch is reachable. */
    private static final java.util.concurrent.atomic.AtomicLong PRESENT_SUPPORT_REFUSALS =
            new java.util.concurrent.atomic.AtomicLong();

    /** Counts one present-support refusal (BH-19), from whichever seat reaches it first. */
    static void notePresentSupportRefusal() {
        PRESENT_SUPPORT_REFUSALS.incrementAndGet();
    }

    /** {@return the present-support refusals counted so far (BH-19), synthetic or real}. */
    public static long presentSupportRefusals() {
        return PRESENT_SUPPORT_REFUSALS.get();
    }

    /** Whether the BH-19 synthetic hook forces every present query to answer "cannot present". */
    static boolean assumeNoPresentSupport() {
        return ASSUME_NO_PRESENT_SUPPORT;
    }

    // ---- the present-mode contract (task-56) ---------------------------------------------------------------------
    //
    // VSync is a swapchain *creation* parameter, so the contract says three things: which mode means VSync on (FIFO -
    // it queues, so the frame interval is the display's) and which means off (MAILBOX, which presents without tearing
    // and without the FIFO queue, or IMMEDIATE as the next best thing), what happens when the surface does not offer
    // what the player asked for (a fallback that is *named and counted*, never silently ignored), and that a change
    // rebuilds the swapchain - a new swapchain is the only way to change the mode, and it goes through the same
    // out-of-date path a surface change uses, so acquire and frame ownership are unchanged.
    //
    // The request comes from the game's own option (GameSettings.enableVsync) through the Sodium option page's setter,
    // because this module does not compile against Minecraft; no push at all is treated as VSync on, which is
    // Minecraft's own default.
    // `null` means "nothing has told us yet", which is a state of its own: the policy's own default (VSync on,
    // Minecraft's default) is what the swapchain is built with, but the FIRST push must always be applied and
    // logged even when it agrees with that default. Measured on the fixture's video-settings leg: it writes
    // `gameSettings.enableVsync = false` straight to the field at world launch, so the row's press pushed `true`
    // and an "is it different from the default" test swallowed it - `changes=0` with no request line, while the
    // row really had been pressed.
    private static volatile Boolean vsyncRequested;
    private static final java.util.concurrent.atomic.AtomicLong VSYNC_REQUEST_REVISION =
            new java.util.concurrent.atomic.AtomicLong();
    /** Mode changes asked for through the option, and requested modes the surface could not offer. */
    public static final java.util.concurrent.atomic.AtomicLong PRESENT_MODE_CHANGES =
            new java.util.concurrent.atomic.AtomicLong();
    public static final java.util.concurrent.atomic.AtomicLong PRESENT_MODE_FALLBACKS =
            new java.util.concurrent.atomic.AtomicLong();
    private static volatile String presentModeLine = "not attempted";
    /** The request revision this swapchain was created for; a mismatch means it must be rebuilt. */
    private long builtForRequestRevision;

    /** Records what the player's VSync option now asks for, from the option page's own setter. */
    public static void setVSyncRequested(boolean enabled) {
        // An explicit present-mode request (below) survives a boolean push that agrees with
        // its mapping (FIFO <-> on, MAILBOX/IMMEDIATE <-> off): the frame-drive mixin pushes
        // the game's flag whenever it changes, and the settings screen's own mode change
        // moves the flag with it. A push that contradicts the explicit request means the
        // flag was changed behind the mode's back (a leg, another mod), and the flag - the
        // older, wider contract - wins: the explicit request is dropped.
        boolean clearedExplicit = false;
        Integer explicit = presentModeRequested;
        if (explicit != null && (explicit.intValue() == VK_PRESENT_MODE_FIFO_KHR) != enabled) {
            presentModeRequested = null;
            clearedExplicit = true;
        }
        if (!clearedExplicit && vsyncRequested != null && vsyncRequested.booleanValue() == enabled) {
            return;
        }
        boolean first = vsyncRequested == null;
        vsyncRequested = Boolean.valueOf(enabled);
        VSYNC_REQUEST_REVISION.incrementAndGet();
        PRESENT_MODE_CHANGES.incrementAndGet();
        System.out.println("[Facet] FACET_PRESENT_MODE_REQUEST requested="
                + (enabled ? "vsync-on(FIFO)" : "vsync-off(MAILBOX|IMMEDIATE)") + " revision="
                + VSYNC_REQUEST_REVISION.get() + " changes=" + PRESENT_MODE_CHANGES.get()
                + (first ? " first=true (the option's own value now drives the policy)" : "")
                + " (the swapchain is rebuilt on the next present)");
    }

    // ---- the explicit present-mode request (video settings redesign) -------------------------------------------
    //
    // The settings screen's Present Mode is a three-way ask - FIFO (queued at the display's
    // rate), MAILBOX (newest frame wins, no tearing, no queue) or IMMEDIATE (present at
    // once, may tear) - which the boolean VSync contract cannot express: off meant "MAILBOX
    // if offered, else IMMEDIATE". An explicit request names one mode; the creation-time
    // choice honours it when the surface offers it and otherwise falls back along the
    // named, counted chain (MAILBOX -> IMMEDIATE -> FIFO, IMMEDIATE -> MAILBOX -> FIFO).
    // The boolean mirror above stays coherent with the request (on exactly for FIFO), so
    // every reader of vsyncRequested() keeps its meaning.

    /** The requestable present modes, as {@code VK_PRESENT_MODE_*} values. */
    public static final int PRESENT_FIFO = VK_PRESENT_MODE_FIFO_KHR;
    public static final int PRESENT_MAILBOX = VK_PRESENT_MODE_MAILBOX_KHR;
    public static final int PRESENT_IMMEDIATE = VK_PRESENT_MODE_IMMEDIATE_KHR;

    private static volatile Integer presentModeRequested;

    /** Records an explicit present-mode request from the video settings screen. */
    public static void setPresentModeRequested(int vkPresentMode) {
        if (vkPresentMode != VK_PRESENT_MODE_FIFO_KHR && vkPresentMode != VK_PRESENT_MODE_MAILBOX_KHR
                && vkPresentMode != VK_PRESENT_MODE_IMMEDIATE_KHR) {
            throw new IllegalArgumentException("not a requestable present mode: " + vkPresentMode);
        }
        boolean mirror = vkPresentMode == VK_PRESENT_MODE_FIFO_KHR;
        Integer current = presentModeRequested;
        if (current != null && current.intValue() == vkPresentMode
                && vsyncRequested != null && vsyncRequested.booleanValue() == mirror) {
            return;
        }
        presentModeRequested = Integer.valueOf(vkPresentMode);
        vsyncRequested = Boolean.valueOf(mirror);
        VSYNC_REQUEST_REVISION.incrementAndGet();
        PRESENT_MODE_CHANGES.incrementAndGet();
        System.out.println("[Facet] FACET_PRESENT_MODE_REQUEST requested=explicit("
                + presentModeName(vkPresentMode) + ") revision=" + VSYNC_REQUEST_REVISION.get()
                + " changes=" + PRESENT_MODE_CHANGES.get()
                + " (the swapchain is rebuilt on the next present)");
    }

    /** The explicit present-mode request, or null when only the boolean contract speaks. */
    public static Integer presentModeRequested() {
        return presentModeRequested;
    }

    private static volatile Integer imageCountOverride;

    /**
     * Records the settings screen's preferred swapchain image count (clamped to 1..4).
     * Bumps the request revision so the live swapchain is rebuilt with the new count on
     * the next present, through the same staleness path a mode change uses.
     */
    public static void setImageCountOverride(int count) {
        int clamped = Math.max(1, Math.min(4, count));
        Integer current = imageCountOverride;
        if (current != null && current.intValue() == clamped) {
            return;
        }
        imageCountOverride = Integer.valueOf(clamped);
        VSYNC_REQUEST_REVISION.incrementAndGet();
        System.out.println("[Facet] FACET_PRESENT_MODE_REQUEST images=" + clamped
                + " revision=" + VSYNC_REQUEST_REVISION.get()
                + " (the swapchain is rebuilt on the next present)");
    }

    /**
     * The VSync the game asked for, or a forced value from {@code -Dfacet.vulkan.vsync}.
     * <p>
     * With nothing set by the game the answer is "on", which is the safe default: presenting FIFO cannot tear. The
     * property exists because the request is measured rather than assumed - a leg whose scene reports VSync off but
     * whose renderer still chose FIFO is a leg measuring the wrong present path, and the two are worth comparing.
     */
    public static boolean vsyncRequested() {
        if (VSYNC_OVERRIDE != null) {
            return VSYNC_OVERRIDE.booleanValue();
        }
        Boolean requested = vsyncRequested;
        return requested == null ? true : requested.booleanValue();
    }

    /** {@code -Dfacet.vulkan.vsync=true|false} forces the request; unset means "whatever the game asked for". */
    private static final Boolean VSYNC_OVERRIDE = parseVsyncOverride();

    static Boolean parseVsyncOverride() {
        // Read the direct property first (#1396): this key was previously read only through
        // FacetDebugFlags.probeString, which searches the -Dfacet.debug.probes token list and
        // never the direct property, so a standalone -Dfacet.vulkan.vsync=false was silently
        // ignored. The key is registered in FacetDebugFlags.REGISTERED_PROPERTIES and read
        // directly here, like facet.vulkan.swapchainImages below and the flicker sizing keys;
        // the probes-token spelling stays as a fallback so existing leg args keep working.
        return parseVsyncOverride(System.getProperty("facet.vulkan.vsync"),
                org.soutalab.facet.core.FacetDebugFlags.probeString("facet.vulkan.vsync"));
    }

    /**
     * Pure parse for {@link #parseVsyncOverride()}: the direct property wins over the probes token.
     * Only an ASCII any-case {@code false} forces vsync off, through the same ASCII-only
     * comparison as the present-transfer-only switch above: {@code String.equalsIgnoreCase}
     * also folds Unicode case, so a long-s spelling (fal\u017fe) forced vsync off instead of
     * reading as an unrecognised value and forcing on like any other non-{@code false} value.
     */
    static Boolean parseVsyncOverride(String directValue, String probeValue) {
        String value = directValue != null ? directValue : probeValue;
        return value == null ? null : Boolean.valueOf(!asciiEqualsIgnoreCase("false", value));
    }

    /**
     * Item 393's measurement knob: the preferred swapchain image count from the
     * {@code facet.vulkan.swapchainImages} property, clamped to 1..4; unset, it is exactly the shipped three.
     * The surface's own min/max still bound the result inside {@link SwapchainCreateArguments#select}.
     */
    private static int desiredImageCount() {
        // The measurement property keeps the last word while it is named, over the
        // settings value the bridge pushes at startup.
        return desiredImageCount(System.getProperty("facet.vulkan.swapchainImages"), imageCountOverride);
    }

    /**
     * Pure form of {@link #desiredImageCount()}: a named property wins over the
     * settings override, both clamped to 1..4, unset both is the shipped three.
     * The property resolves through {@link DebugProps#parseInt} - the tree's
     * numeric-knob grammar, which keeps {@code Integer.getInteger}'s decode
     * values and ignores surrounding ASCII whitespace - so a padded
     * {@code " 2 "} is the count asked for instead of silently resolving to
     * the default three while still blocking the settings override. A named
     * but unrecognised value keeps resolving to three, as before.
     */
    static int desiredImageCount(String propertyValue, Integer override) {
        if (propertyValue != null) {
            return Math.max(1, Math.min(4, DebugProps.parseInt(propertyValue, 3)));
        }
        if (override != null) {
            return Math.max(1, Math.min(4, override.intValue()));
        }
        return 3;
    }

    /** {@return whether this swapchain was built for a different VSync request than the current one}. */
    public boolean presentModeStale() {
        return this.builtForRequestRevision != VSYNC_REQUEST_REVISION.get();
    }

    /** {@return the last present-mode decision}, for the report. */
    public static String presentModeSummary() {
        return presentModeLine;
    }


    /** How many presents between surface-size queries; the query costs about 0.13 ms. */
    private static final int CAPS_CHECK_INTERVAL = 8;
    private int capsCheckCountdown;
    /** At least this long between surface-size queries, whatever the present rate. */
    private static final long CAPS_CHECK_MIN_NANOS = 100_000_000L;
    private long capsCheckedNanos = Long.MIN_VALUE / 2;
    /**
     * Whether the last acquire or present said the swapchain no longer matches the surface.
     * <p>
     * {@code VK_SUBOPTIMAL_KHR} and {@code VK_ERROR_OUT_OF_DATE_KHR} were accepted silently: the frame still went out and
     * nothing recorded that the swapchain needed rebuilding, which the audit's lifetime notes ask to exist. This is the
     * signal it keys off. It is reset at the start of every present, so it describes the most recent present only, and
     * the backend reads it for its diagnostics line. The rebuild itself keys off {@link #rebuildNeeded}, which is
     * sticky: this flag alone was read by no production code (bughunt LANE-05 #1), so a verdict that arrived between
     * presents could be reset by the next present before anything acted on it.
     */
    private boolean outOfDate;
    private int acquireOutOfDate;
    /**
     * Whether this swapchain must be dropped and rebuilt before it can present again, and why.
     * <p>
     * Set by the verdicts that make the current swapchain unusable rather than merely stale: an out-of-date acquire
     * or present, a surface extent the periodic capabilities check caught changing, and an acquisition retired unpresented (whose image only a rebuild recovers, because core Vulkan has
     * no way to hand an acquired image back). A plain {@code VK_SUBOPTIMAL_KHR} whose frame still went out does not
     * set it: the backend's extent and present-mode checks already catch the persistent causes of suboptimality, and
     * rebuilding on every suboptimal verdict would recreate the swapchain every frame on a driver that reports it
     * persistently. Never reset by the present path; the backend's {@code ensureSwapchain} consumes it by dropping
     * this wrapper, and a fresh wrapper starts clear.
     */
    private boolean rebuildNeeded;
    /** Why {@link #rebuildNeeded} was first set, for the backend's rebuild record; the first cause is kept. */
    private String rebuildReason;
    /**
     * Whether the surface itself was lost ({@code VK_ERROR_SURFACE_LOST_KHR} from an acquire or a present).
     * <p>
     * Kept apart from {@link #rebuildNeeded} because the recovery differs: a lost surface must not be handed over
     * to the next swapchain the way a rebuild for a resize hands it over - the handle is dead, and rebuilding on it
     * fails forever. The backend drops the wrapper without detaching the surface, so both are recreated.
     */
    private boolean surfaceLost;

    /** Records that this swapchain must be rebuilt, keeping the first reason given. */
    private void facet$noteRebuildNeeded(String reason) {
        if (!this.rebuildNeeded) {
            this.rebuildNeeded = true;
            this.rebuildReason = reason;
        }
    }

    /** {@return whether the backend must drop and rebuild this swapchain before presenting again}. */
    public boolean rebuildNeeded() {
        return this.rebuildNeeded;
    }

    /** {@return why {@link #rebuildNeeded} was set, or null when it was not}. */
    public String rebuildReason() {
        return this.rebuildReason;
    }

    /** {@return whether the surface was lost, so the rebuild must recreate the surface as well}. */
    public boolean surfaceLost() {
        return this.surfaceLost;
    }

    /**
     * Records a borrow-path acquire's out-of-date verdict (drawpath audit DP-16). The direct-present
     * borrow acquires through the context's {@code PresentEngine}, not through this class's own
     * acquire, so its verdicts never reached the fields above: the borrow's caller saw only a boolean,
     * and the rebuild latched here by the composed present's acquire was incidental - a frame whose
     * present was skip-gated after a failed borrow dropped the verdict entirely and retried the same
     * stale generation next frame. The recording mirrors this class's own acquire branch exactly
     * (the stale flag, the census count, the sticky rebuild request), so the backend's consumption
     * cannot tell the two acquire paths apart.
     */
    void facet$noteBorrowOutOfDate() {
        this.outOfDate = true;
        this.acquireOutOfDate++;
        facet$noteRebuildNeeded("the borrow acquire reported the swapchain out of date");
    }

    /**
     * Records a borrow-path acquire's lost-surface verdict (DP-16), classified exactly as this class's
     * own acquire and present paths classify it: on its own flag, because the recovery recreates the
     * surface with the swapchain instead of handing the dead handle over.
     */
    void facet$noteBorrowSurfaceLost() {
        this.surfaceLost = true;
    }

    /**
     * Routes a present-path {@code VK_ERROR_DEVICE_LOST} through the context's loss funnel (drawpath
     * audit DP-17). The present paths used to classify only out-of-date and surface-lost; a device
     * loss fell into the generic failure return, so the context never learned of it, the backend's
     * stall latch - the flag every resource-owning path keys on - never synced, and the frame loop
     * kept recording and presenting into a dead device for the rest of the session. The funnel is the
     * one funnel every reported loss passes through (it latches the context unusable and leaves the
     * breadcrumb dump), and it is entered only on the transition: a session whose device is already
     * recorded lost does not dump again for every later present.
     */
    private void facet$notePresentDeviceLost(String operation) {
        if (!this.context.facet$isDeviceLost()) {
            this.context.facet$reportDeviceLost(operation, VK_ERROR_DEVICE_LOST);
        }
    }

    /**
     * {@return what the backend does with this swapchain at the next ensure}: {@code "recreate-surface"} when the
     * surface was lost (it wins over a plain rebuild, because reusing a dead surface is the failure being avoided),
     * {@code "rebuild"} when a rebuild was requested, {@code "keep"} otherwise. Pure and static so the decision the
     * production path takes is the one a test can pin.
     */
    static String rebuildDecision(boolean surfaceLost, boolean rebuildNeeded) {
        if (surfaceLost) {
            return "recreate-surface";
        }
        if (rebuildNeeded) {
            return "rebuild";
        }
        return "keep";
    }
    /** Presents a solid marker colour instead of the frame, so the screen can be attributed to this path. */
    private static final boolean PRESENT_MARKER = DebugProps.bool("facet.vulkan.presentMarker");
    /** Test-only ({@code -Dfacet.vulkan.forceOutOfDate=true}): report out-of-date once so the rebuild runs. */
    private static final boolean FORCE_OUT_OF_DATE = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.forceOutOfDate");
    /**
     * Injects the failure at the acquire itself (audit S18). The other flag forces the verdict after a successful acquire,
     * which never reaches the branch that matters - the one that must not submit or present an image the acquire refused.
     */
    private static final boolean FORCE_ACQUIRE_OUT_OF_DATE = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.forceAcquireOutOfDate");
    private boolean forcedOutOfDate;

    private void recordOutOfDateInjection() {
        System.out.println("facet swapchain: injecting an out-of-date result so the rebuild path runs");
    }

    public boolean outOfDate() {
        return this.outOfDate;
    }

    /** {@return how many presents stopped at the acquire because the swapchain was out of date} */
    public int acquireOutOfDate() {
        return this.acquireOutOfDate;
    }
    /** Freshly created semaphores awaiting destruction with the swapchain (the {@code FRESH_SEMAPHORES} experiment). */
    private final java.util.List<Long> freshSemaphorePool = new java.util.ArrayList<Long>();
    private int presentReadbacks;
    /** How many presented-image dumps have been written; printed so the dump tax can be measured. */
    private static int presentDumpWrites;
    /**
     * Whether the last {@code presentImage} submission reached the queue, and whether its present reached the screen.
     * <p>
     * Both are recorded for a caller that wants to fail closed - {@code endFrame} is only safe once the submission that
     * signals the bridge's done semaphore has been made, and GL's composite should only be cancelled once the frame
     * really reached the screen. A first attempt to have the caller act on them made the run fail (fixture FAILED,
     * four terrain passes), so they are reported without a caller relying on them yet; the attempt and its evidence are
     * in the history log.
     */
    private boolean lastPresentSubmitDone;
    /** Whether the last present actually reached the presentation engine; GL's composite may only be cancelled then. */
    private boolean lastPresentSucceeded;
    /** Direct presents whose diagnostics stage threw and was stepped over so the present could still run. */
    private long presentDiagnosticsFailures;
    private float lastPresentedMean = -1.0f;
    /**
     * The harness's {@code presentReadback} reads the presented image back and records its mean.
     * Opt-in only (q-facet-v040-0535): the readback costs a buffer, two barriers and a submit/wait on
     * every present, so a default of true taxed every harness leg's measurement. A leg that wants the
     * mean sets {@code presentReadback=true} in the harness file or via {@code -Dfacet.vulkan.presentReadback=true}.
     */
    private static final boolean PRESENT_READBACK = HarnessConfig.bool("presentReadback", false);
    /** {@code -Dfacet.debug.flickerSample=true}: compare two consecutive presented frames for temporal flicker. */
    private static final boolean FLICKER_SAMPLE = DebugProps.bool("facet.debug.flickerSample");
    private int[] flickerPrevious;
    private int flickerSamples;
    /** {@code -Dfacet.debug.flickerDump=true}: write the two frames the flicker count compares. */
    private static final boolean FLICKER_DUMP = DebugProps.bool("facet.debug.flickerDump");
    /** The present after which flicker pairs are sampled ({@code -Dfacet.debug.flickerFrom}, default 150). */
    private static final int FLICKER_FROM = flickerSizing(System.getProperty("facet.debug.flickerFrom"), 150);
    /**
     * How many consecutive-frame pairs are compared ({@code -Dfacet.debug.flickerPairs}, default 1).
     * Read as a direct property like the other sizing keys: these three were previously routed
     * through {@code FacetDebugFlags.probeInt}, which only looks inside
     * {@code -Dfacet.debug.probes}, so the direct {@code -Dfacet.debug.flicker*} spellings a leg
     * passes never reached here and the sampler silently kept the defaults (1 pair) - the
     * instrument ceiling recorded by leg q-facet-v040-1039 and removed by q-facet-v040-1082.
     */
    private static final int FLICKER_PAIRS = flickerSizing(System.getProperty("facet.debug.flickerPairs"), 1);
    /** Presents between sampled pairs ({@code -Dfacet.debug.flickerEvery}, default 30). */
    private static final int FLICKER_EVERY = flickerSizing(System.getProperty("facet.debug.flickerEvery"), 30);

    /**
     * One flicker sizing key ({@code flickerFrom}/{@code flickerPairs}/{@code flickerEvery})
     * through the tree's numeric-knob grammar ({@link DebugProps#parseInt}), like
     * {@code facet.vulkan.swapchainImages} above: surrounding ASCII whitespace is ignored, so a
     * padded {@code -Dfacet.debug.flickerPairs=" 64 "} is the pair count asked for instead of
     * {@code Integer.getInteger} silently resolving it to the default 1 and the sampler stopping
     * after a single pair. Unset and unrecognised values keep each key's default, the decode
     * grammar (hex/octal/sign) is unchanged, and no clamping is added - the due rule's own
     * {@code Math.max(1, every)} still bounds the interval.
     */
    static int flickerSizing(String raw, int defaultValue) {
        return DebugProps.parseInt(raw, defaultValue);
    }
    private long flickerWorstChanged = -1L;
    /** Whether the one-time flicker configuration line has printed (see {@link #facet$presentDiagnostics}). */
    private boolean flickerConfigLogged;
    /** How many due flicker readbacks returned no pixels; reported, never silently dropped. */
    private int flickerReadbackNulls;
    /**
     * #1494 black-frame audit: the swapchain image whose flicker readback measured pure black, kept
     * so its re-acquire can re-read the same image while it is legally held again. A re-read that is no
     * longer black proves the first readback did not see the image's presented content (an
     * instrument/ordering artefact); a re-read that is still black proves the image itself was
     * presented black (a frame-production seat). Zero when no audit is pending.
     */
    private long flickerBlackAuditImage;
    /** The finished-frame id the pending black audit was taken on. */
    private long flickerBlackAuditFrame = -1L;
    /** The swapchain image index the pending black audit was taken on; settlement waits for that index's re-acquire. */
    private int flickerBlackAuditIndex = -1;
    /**
     * #1494: the same audit for the pair's first member. The sampler kept only that member's pixels
     * (for the change count), never its image, so a pure-black first member could not be audited at
     * all: leg q-facet-v040-2119 measured the black frame on the first member (frame 103) and the
     * audit stayed silent. The first member's image is registered here when it is sampled, and the
     * next present settles it through the same deferred re-read as the second member's.
     */
    private long flickerBlackAuditPrevImage;
    /** The finished-frame id the pending first-member black audit was taken on. */
    private long flickerBlackAuditPrevFrame = -1L;
    /** The swapchain image index the pending first-member black audit was taken on. */
    private int flickerBlackAuditPrevIndex = -1;
    /**
     * #1494 separation (leg q-facet-v040-2128, preregistered): the present path that carried the
     * pending second-member audit's frame - {@code "composed"} (blit from the game's own frame
     * target) or {@code "direct"} (borrowed swapchain image presented as-is). The REREAD verdict
     * alone cannot separate (A) a composed frame whose source was already black from (B) a direct
     * present whose content never reached the image, so the path is recorded at registration and
     * printed at settle.
     */
    private String flickerBlackAuditPath;
    /**
     * #1494: for a composed audit, the blit source image (the game's own frame target) the audited
     * frame was copied from, re-read at settle alongside the swapchain image. Zero on the direct
     * path, which has no blit source. The source is a live frame target, so its settle-time content
     * is the newest frame written into it, not necessarily the audited frame's: the verdict is a
     * bound, read together with {@code stillBlack}, not a standalone proof.
     */
    private long flickerBlackAuditSourceImage;
    /** The present path that carried the pending first-member audit's frame. */
    private String flickerBlackAuditPrevPath;
    /** For a composed first-member audit, its blit source image; zero on the direct path. */
    private long flickerBlackAuditPrevSourceImage;

    /** {@return how many of the first {@code count} pixels have zero red, green and blue channels}. */
    static long facet$countPureBlackPixels(int[] pixels, int count) {
        long black = 0L;
        int bound = Math.min(count, pixels.length);
        for (int i = 0; i < bound; i++) {
            if ((pixels[i] & 0x00FFFFFF) == 0) {
                black++;
            }
        }
        return black;
    }

    /** {@return whether every one of the first {@code count} pixels is pure black (RGB all zero)}. */
    static boolean facet$isPureBlackFrame(int[] pixels, int count) {
        return count > 0 && facet$countPureBlackPixels(pixels, count) == count;
    }

    /**
     * Whether the present-count rule samples on this present: past {@code from}, a pair starts every
     * {@code every} presents and its second frame is the very next present. The start test is
     * {@code (seen - from - 1) % every == 0}, not {@code (seen - from) % every == 1}: the two agree
     * for {@code every > 1}, but at {@code every == 1} (sample consecutive presents, the spelling a
     * leg reaches for) the latter is {@code x % 1 == 1}, which is never true, so the first frame of
     * the first pair was never taken and the instrument produced no output at all on a run whose
     * prerequisites were complete (leg q-facet-v040-1070 arm1-r5; the armed path in
     * q-facet-v040-1091 bypassed this rule, which is why the same jar sampled there).
     */
    static boolean flickerPairDue(int seen, int from, int every, boolean hasPrevious) {
        return seen > from && (hasPrevious || (seen - from - 1) % Math.max(1, every) == 0);
    }

    /**
     * {@return the mean colour of one row of a presented frame}, in picture order (row 0 is the top).
     * <p>
     * The flicker pair's difference is the sky band, and the band's colour is what says which of the two shapes it is: a
     * row near the top of a frame that carries the plane's fog ramp is the sky colour mixed toward the fog colour, and
     * the same row of a frame whose plane's pixels are absent is the clear colour - which is the fog colour, so the
     * count alone cannot tell them apart and the colour can.
     */
    private static String skyRowMean(int[] pixels, int width, int height, int row) {
        if (pixels == null || width <= 0 || height <= 0 || pixels.length < width * height) {
            return "none";
        }
        int y = Math.max(0, Math.min(height - 1, row));
        long red = 0L;
        long green = 0L;
        long blue = 0L;
        for (int x = 0; x < width; x++) {
            int value = pixels[y * width + x];
            red += (value >> 16) & 0xFF;
            green += (value >> 8) & 0xFF;
            blue += value & 0xFF;
        }
        return "(" + (red / width) + "," + (green / width) + "," + (blue / width) + ")";
    }

    /** Writes an ARGB block to {@code <name>} in the game directory; diagnostic only. */
    private static void writeIndexedPng(int[] pixels, int width, int height, String name) {
        if (pixels == null || width <= 0 || height <= 0 || pixels.length < width * height) {
            return;
        }
        try {
            java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(width, height,
                    java.awt.image.BufferedImage.TYPE_INT_RGB);
            image.setRGB(0, 0, width, height, pixels, 0, width);
            javax.imageio.ImageIO.write(image, "png", new java.io.File(name));
        } catch (java.io.IOException | RuntimeException ignored) {
            // A diagnostic that cannot write says nothing; the count line above still reports.
        }
    }
    private int flickerSeen;
    /**
     * Whether the fixture has armed the flicker pair ({@code -Dfacet.debug.flickerArm}).
     * <p>
     * The present-count rule this replaces could not say which scene it sampled: the loading screen presents hundreds
     * of frames before the world exists, so the same count is the world on one pack and the splash on another. The
     * fixture sets the property at a world tick it chose, and the next two presents are the pair.
     */
    private boolean flickerArmed;
    /**
     * Whether this run arms the pair from the fixture ({@code -Dfacet.debug.flickerArm} is defined at all).
     * <p>
     * Defined-but-false means "the fixture will set it at a tick", and then the present-count rule must not sample
     * first: its two readbacks would be spent on the loading screen and its worst-pair count would suppress the armed
     * pair's dump. A run that does not define the property keeps the present-count rule exactly as it was.
     */
    private static final boolean FLICKER_ARM_ONLY = System.getProperty("facet.debug.flickerArm") != null;
    /** How many presented frames have been counted, for the arm line and the present-count rule. */
    private long presentCount;
    /**
     * Per-stage wall nanos inside {@link #presentImage}: the acquire, the diagnostic readback (whose own submit waits
     * on a fence) and the queue present. The present runs between updateRenderer and the swap, outside every frame
     * bracket, so a frame-interval gap needs these to say which stage the renderer's wait actually lives in.
     */
    private static long presentAcquireNanos;
    private static long presentReadbackNanos;
    /** How many readback phase reports have printed; the first few are enough to answer where the cost is. */
    private static int readbackPhasesPrinted;
    private static long presentQueueNanos;
    private static long presentStageCalls;
    private static long presentCapsNanos;
    private static long presentSubmitNanos;
    private static long presentDumpWriteNanos;
    private static long presentWholeNanos;

    /** {@return the accumulated per-stage present costs, as {@code acquire/readback/queue} milliseconds} */
    public static String presentStageSummary() {
        return "acquireMs=" + (presentAcquireNanos / 1000000L)
                + " readbackMs=" + (presentReadbackNanos / 1000000L)
                + " queueMs=" + (presentQueueNanos / 1000000L)
                + " capsMs=" + (presentCapsNanos / 1000000L)
                + " submitMs=" + (presentSubmitNanos / 1000000L)
                + " dumpWriteMs=" + (presentDumpWriteNanos / 1000000L)
                + " wholeMs=" + (presentWholeNanos / 1000000L)
                + " calls=" + presentStageCalls;
    }
    /** Bisection switch: present without recording anything, to separate the recording from the semaphores. */
    private static final boolean PRESENT_NO_RECORD = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.presentNoRecord");
    /** Experiment: a fresh semaphore pair per present, to test whether reuse is what validation objects to. */
    private static final boolean FRESH_SEMAPHORES = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.freshPresentSemaphores");
    /** {@return the mean of a centre patch of a swapchain image}, or -1 when it cannot be read. */
    public boolean lastPresentSubmitDone() {
        return this.lastPresentSubmitDone;
    }

    public boolean lastPresentSucceeded() {
        return this.lastPresentSucceeded;
    }

    // Do not retain a swapchain VkImage for later readback: after vkQueuePresentKHR the image is no
    // longer acquired, even when its handle stays the same. Any later copy/barrier would violate
    // UNASSIGNED-non-acquired-swapchain-image-used. Dump requests must be served by the next acquire.
    /**
     * The dumps waiting for the next present. A queue rather than one slot: the fixture's proof image and a
     * diagnostic run's periodic frames are both requested at moments only the present can serve, and a single slot
     * silently dropped whichever asked first.
     */
    private final java.util.List<java.nio.file.Path> pendingDumpPaths = new java.util.ArrayList<>();
    /** How many failed dump requests may be kept for a retry, so a permanently failing path cannot grow the list. */
    private static final int DUMP_RETRY_CAP = 8;
    /** The last reason a requested presented-image dump did not write, for the report. */
    private String lastDumpFailure = "none";
    /**
     * Increments once per successful {@link #writePresentedImage}, never resets. The backend reads the per-path
     * serials after each present so the presented-frame counter can name the frame each dump holds - the fixture
     * that requested the dump can only observe the file once per render tick, and several presents can pass in
     * that window (measured at startup: the request's file first existed while the counter read 16). A per-path
     * map rather than a single "last write": several requests can be pending at once, and a record that can only
     * name the most recent write misbinds an earlier file whose observation lands after it.
     */
    private long dumpWriteSerial;
    /** Write serial by file name for every successful presented-image dump, on the present path's thread. */
    private final java.util.Map<String, Long> dumpWriteSerialByPath = new java.util.LinkedHashMap<>();

    /**
     * {@return the last reason a requested presented-image dump did not write}.
     * <p>
     * Exposed because the bridge leg measured the case this exists for: the fixture recorded
     * {@code pictureRequested_world} with the right path at tick 200, the presented image was read back, and no dump
     * file existed in the run directory (leg r212-world-glref2). The write has four ways to fail - a zero image
     * handle, a null readback, a write error, a missing parent - and without this the report cannot say which.
     */
    public String lastDumpFailure() {
        return this.lastDumpFailure;
    }
    private boolean lastDumpWritten;

    /**
     * Asks for the next presented image to be written to this path.
     * <p>
     * The write has to happen at the moment the image is still the presenter's: reading it afterwards and transitioning it
     * from {@code PRESENT_SRC_KHR} is what the validation layer refused with "performs a layout transition on presentable
     * VkImage ... but the image has not been acquired" when the dump was driven from the fixture instead. So the request is
     * a flag the present path consumes, and the copy uses the same routine as the centre sample.
     */
    public void requestPresentedImageDump(java.nio.file.Path path) {
        if (path == null) {
            return;
        }
        // A previously presented image belongs to the presentation engine until it is acquired again.
        // Writing it immediately from this request (after vkQueuePresentKHR) produced a validation error
        // on every diagnostic frame. Only the present path, after a successful acquire and before its
        // vkQueuePresentKHR, is permitted to read it. Requests near shutdown may remain unfulfilled;
        // that is preferable to silently reading an image which Vulkan no longer owns.
        this.pendingDumpPaths.add(path);
    }


    /** {@return whether a presented-image dump request is still outstanding on this swapchain}. */
    public boolean hasPendingPresentedImageDumps() {
        return !this.pendingDumpPaths.isEmpty();
    }

    /** Transfers unfulfilled requests before this wrapper is replaced; completed dumps are not replayed. */
    public java.util.List<java.nio.file.Path> takePendingPresentedImageDumps() {
        java.util.List<java.nio.file.Path> pending = new java.util.ArrayList<>(this.pendingDumpPaths);
        this.pendingDumpPaths.clear();
        return pending;
    }

    /** Writes the image the present just handed over, while it is still ours to read. */
    private boolean writePresentedImage(java.nio.file.Path path, long image, int imageIndex) {
        // The window can be resized between the last present and this read: the fields below are written when the
        // swapchain is created, and a resize that the driver never reports as OUT_OF_DATE leaves them stale, which is
        // how a 1280x720 dump came out of a window that had already become 1024x640. Ask the surface what the size is
        // now and read back the image at that size instead of the remembered one. The size stays local to the dump:
        // writing it into this.width/height rewrote the swapchain's own extent behind the present path's back, and
        // the pre-recorded blit's key does not include the destination extent, so a re-record after a dump could
        // embed a size the swapchain's images do not have (bughunt LANE-05 #4).
        int dumpWidth = this.width;
        int dumpHeight = this.height;
        try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR current =
                    org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR.calloc(stack);
            if (vkGetPhysicalDeviceSurfaceCapabilitiesKHR(this.context.physicalDevice(), this.surface, current)
                    == VK_SUCCESS) {
                int currentWidth = current.currentExtent().width();
                int currentHeight = current.currentExtent().height();
                if (currentWidth > 0 && currentHeight > 0
                        && (currentWidth != dumpWidth || currentHeight != dumpHeight)) {
                    dumpWidth = currentWidth;
                    dumpHeight = currentHeight;
                }
            }
        }
        if (image == VK_NULL_HANDLE || dumpWidth <= 0 || dumpHeight <= 0) {
            return false;
        }
        long writeStartedNanos = System.nanoTime();
        int[] pixels = readBackBlock(this.context, image, this.format, dumpWidth, dumpHeight, 0, 0, dumpWidth,
                dumpHeight);
        presentDumpWrites++;
        if (presentDumpWrites <= 12 || presentDumpWrites % 50 == 0) {
            // alphaZero separates an untouched swapchain image (every pixel 0x00000000, q-1104) from a
            // frame that rendered black (alpha 255): the two need opposite fixes and the PNG alone,
            // read as RGB, cannot tell them apart.
            long alphaZero = -1L;
            if (pixels != null) {
                alphaZero = 0L;
                for (int pixel : pixels) {
                    if ((pixel >>> 24) == 0) {
                        alphaZero++;
                    }
                }
            }
            System.out.println("[Facet] FACET_DUMP_WRITE count=" + presentDumpWrites
                    + " path=" + path.getFileName()
                    + " imageIndex=" + imageIndex
                    + " alphaZero=" + alphaZero + "/" + (pixels == null ? 0 : pixels.length)
                    + " readbackMillis=" + ((System.nanoTime() - writeStartedNanos) / 1_000_000L));
        }
        if (pixels == null) {
            return false;
        }
        try {
            java.awt.image.BufferedImage imageOut =
                    new java.awt.image.BufferedImage(dumpWidth, dumpHeight, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            imageOut.setRGB(0, 0, dumpWidth, dumpHeight, pixels, 0, dumpWidth);
            java.nio.file.Files.createDirectories(path.getParent());
            boolean written = javax.imageio.ImageIO.write(imageOut, "png", path.toFile());
            if (written) {
                this.dumpWriteSerial++;
                this.dumpWriteSerialByPath.put(path.getFileName().toString(),
                        Long.valueOf(this.dumpWriteSerial));
            }
            return written;
        } catch (java.io.IOException | RuntimeException | LinkageError error) {
            return false;
        }
    }

    /** {@return whether the last dump request wrote its file}. */
    public boolean lastDumpWritten() {
        return this.lastDumpWritten;
    }

    /**
     * {@return the write serial by file name for every successful presented-image dump}.
     * <p>
     * Read by the present path's owner on the same thread, after a present: entries whose serial advanced since
     * last seen name the writes this present performed, which is how a dump file is bound to the presented-frame
     * counter rather than to whichever frame the fixture's next tick happens to run on.
     */
    public java.util.Map<String, Long> dumpWriteSerialByPath() {
        return this.dumpWriteSerialByPath;
    }

    public float lastPresentedMean() {
        return this.lastPresentedMean;
    }

    /** {@return the mean of the centre 8x8 block of this image}, or -1 when it could not be read. */
    private static float readBackMean(VulkanContext context, long image, int width, int height) {
        int size = 8;
        // -1 for the format: this call wants a mean, and a channel swap cannot move a mean. It is also why the order
        // below is irrelevant here and why this site does not have to know the swapchain's format.
        int[] pixels = readBackBlock(context, image, -1, width, height, Math.max(0, (width / 2) - (size / 2)),
                Math.max(0, (height / 2) - (size / 2)), size, size);
        if (pixels == null) {
            return -1.0f;
        }
        long sum = 0L;
        for (int pixel : pixels) {
            sum += (pixel >> 16) & 0xFF;
            sum += (pixel >> 8) & 0xFF;
            sum += pixel & 0xFF;
        }
        return pixels.length == 0 ? -1.0f : (float) ((double) sum / (pixels.length * 3));
    }

    /**
     * Reads a block of the presented image back as ARGB pixels.
     * <p>
     * One copy routine serves both the centre sample and the full-image dump: the barriers are the part that has to be
     * exactly right (presentable to transfer source and back, or the validation layer reports the present layout at the
     * next draw), so there is one place that does them.
     */
    private static int[] readBackBlock(VulkanContext context, long image, int format, int width, int height, int x, int y,
            int blockWidth, int blockHeight) {
        return readBackBlock(context, image, format, width, height, x, y, blockWidth, blockHeight,
                VK_NULL_HANDLE, null);
    }

    /**
     * As the nine-argument form, but the copy's one-shot submission waits on {@code waitSemaphore}
     * (the acquire semaphore of the image being read) before it transitions the image, and
     * {@code submittedFlag} (when non-null) is set once that submission has been queued. A readback
     * of a just-acquired swapchain image must use this form: the bare form's submission transitions
     * the image outside the acquire synchronization, which is the
     * UNASSIGNED-non-acquired-swapchain-image-used seat measured in leg q-facet-v040-2133b (#1494).
     */
    private static int[] readBackBlock(VulkanContext context, long image, int format, int width, int height, int x, int y,
            int blockWidth, int blockHeight, long waitSemaphore, boolean[] submittedFlag) {
        long buffer = VK_NULL_HANDLE;
        long memory = VK_NULL_HANDLE;
        long setupStartedNanos = System.nanoTime();
        long submitFinishedNanos = setupStartedNanos;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int rowBytes = blockWidth * blockHeight * 4;
            org.lwjgl.vulkan.VkBufferCreateInfo bufferInfo = org.lwjgl.vulkan.VkBufferCreateInfo.calloc(stack)
                    .sType$Default().size(rowBytes).usage(VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer handle = stack.mallocLong(1);
            if (vkCreateBuffer(context.device(), bufferInfo, null, handle) != VK_SUCCESS) {
                return null;
            }
            buffer = handle.get(0);
            org.lwjgl.vulkan.VkMemoryRequirements requirements =
                    org.lwjgl.vulkan.VkMemoryRequirements.calloc(stack);
            vkGetBufferMemoryRequirements(context.device(), buffer, requirements);
            org.lwjgl.vulkan.VkMemoryAllocateInfo allocate = org.lwjgl.vulkan.VkMemoryAllocateInfo.calloc(stack)
                    .sType$Default().allocationSize(requirements.size())
                    .memoryTypeIndex(context.memoryTypeIndex(requirements.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                            "the present readback buffer"));
            if (VulkanContext.allocateMemory(context.device(), allocate, handle, "swapchain") != VK_SUCCESS) {
                return null;
            }
            memory = handle.get(0);
            vkBindBufferMemory(context.device(), buffer, memory, 0);

            VkCommandBuffer commands = context.beginCommands();
            org.lwjgl.vulkan.VkBufferImageCopy.Buffer copy = org.lwjgl.vulkan.VkBufferImageCopy.calloc(1, stack);
            copy.get(0).bufferOffset(0).bufferRowLength(0).bufferImageHeight(0);
            copy.get(0).imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(0).baseArrayLayer(0)
                    .layerCount(1);
            copy.get(0).imageOffset().set(x, y, 0);
            copy.get(0).imageExtent().set(blockWidth, blockHeight, 1);
            // The pre-recorded blit has transitioned the acquired image to VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
            // but vkQueuePresentKHR has NOT been called yet: the application still owns the image. A transfer cannot read
            // it from there and the layout a descriptor was written with is checked at draw time: the validation layer
            // reported VUID-vkCmdDraw-None-09600 ("expects ... TRANSFER_SRC_OPTIMAL--instead, current layout is
            // VK_IMAGE_LAYOUT_PRESENT_SRC_KHR") for every readback this instrumentation made. The two barriers below are
            // what the copy needs: presentable -> transfer source, and back again so the next present is legal.
            // The source scope must cover every writer that can have produced the presented image, not only
            // the blit: the direct present (a shader pack's final pass, the HUD) and the composed present's
            // alpha fill write it as a colour attachment, and their transition to PRESENT_SRC ends at
            // BOTTOM_OF_PIPE with no destination access, so nothing else orders those writes before this
            // copy. A transfer-only source scope let the copy's layout transition race colour-attachment
            // writes still in flight on the same queue (found while bisecting issue #1606; the
            // hang itself was the alpha fill's pipeline lifetime, below).
            org.lwjgl.vulkan.VkImageMemoryBarrier.Buffer toTransfer =
                    org.lwjgl.vulkan.VkImageMemoryBarrier.calloc(1, stack);
            toTransfer.get(0).sType$Default()
                    .oldLayout(VK_IMAGE_LAYOUT_PRESENT_SRC_KHR).newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(image).srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT
                            | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
            toTransfer.get(0).subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).baseMipLevel(0).levelCount(1)
                    .baseArrayLayer(0).layerCount(1);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(commands,
                    VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, toTransfer);
            vkCmdCopyImageToBuffer(commands, image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, buffer, copy);
            org.lwjgl.vulkan.VkImageMemoryBarrier.Buffer backToPresent =
                    org.lwjgl.vulkan.VkImageMemoryBarrier.calloc(1, stack);
            backToPresent.get(0).sType$Default()
                    .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL).newLayout(VK_IMAGE_LAYOUT_PRESENT_SRC_KHR)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .image(image).srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT).dstAccessMask(0);
            backToPresent.get(0).subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).baseMipLevel(0).levelCount(1)
                    .baseArrayLayer(0).layerCount(1);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, null,
                    null, backToPresent);
            if (waitSemaphore != VK_NULL_HANDLE) {
                // #1494: the copy transitions a just-acquired swapchain image, so its submission
                // must wait the acquire semaphore (at the stages the copy's barrier covers) -
                // a bare submission here is the UNASSIGNED-non-acquired seat.
                context.endCommands(commands, waitSemaphore,
                        VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT);
            } else {
                context.endCommands(commands);
            }
            if (submittedFlag != null) {
                submittedFlag[0] = true;
            }
            submitFinishedNanos = System.nanoTime();

            long mapStarted = System.nanoTime();
            PointerBuffer mapped = stack.mallocPointer(1);
            if (vkMapMemory(context.device(), memory, 0, rowBytes, 0, mapped) != VK_SUCCESS) {
                return null;
            }
            long mapNanos = System.nanoTime() - mapStarted;
            long convertStarted = System.nanoTime();
            int[] pixels = new int[blockWidth * blockHeight];
            // One bulk copy instead of four reads per pixel. The byte-at-a-time loop was measured at 284 ms for a
            // 1280x720 dump (FACET_READBACK_PHASES: submit+wait 1 ms, map 0 ms, convert 284 ms), which is where the
            // ~300 ms a presented dump cost actually went - not the GPU wait it was assumed to be.
            java.nio.IntBuffer packed = org.lwjgl.system.MemoryUtil
                    .memByteBuffer(mapped.get(0), rowBytes).asIntBuffer();
            packed.get(pixels);
            // The channel order follows the swapchain's format, and only the R8G8B8A8 family needs the swap.
            //
            // B8G8R8A8 in memory is B, G, R, A, and an int read little-endian from those bytes is 0xAARRGGBB - which is
            // exactly what BufferedImage.setRGB wants. Swapping it turns a correct picture into its red/blue negative.
            // This code did swap unconditionally, on the reading that "no swap" had left 97.55% of pixels different from
            // the game's screenshot; comparing the two arms at the same camera and the same pinned world time
            // (-Dfacet.validation.fixedWorldTime=true, both reports worldTimeAtCapture=6000) showed the dumped sky at
            // (207,180,165) where the reference has (165,179,207) and a stone block at (36,45,61) where it has (61,45,36)
            // - the same picture with red and blue exchanged, which is this swap, not the renderer.
            boolean bgraInMemory = format < 0
                    || format == SwapchainCreateArguments.FORMAT_B8G8R8A8_UNORM
                    || format == SwapchainCreateArguments.FORMAT_B8G8R8A8_SRGB;
            if (!bgraInMemory) {
                for (int pixel = 0; pixel < pixels.length; pixel++) {
                    int rgba = pixels[pixel];
                    pixels[pixel] = 0xFF000000
                            | ((rgba & 0xFF) << 16)          // R -> B
                            | (rgba & 0x0000FF00)            // G stays
                            | ((rgba >>> 16) & 0xFF);        // B -> R
                }
            }
            long convertNanos = System.nanoTime() - convertStarted;
            vkUnmapMemory(context.device(), memory);
            if (readbackPhasesPrinted < 8) {
                readbackPhasesPrinted++;
                // Where the ~240 ms a presented dump costs actually goes. The copy is submitted behind the frame's own
                // work and waited for, so the suspect was the wait; these three numbers say whether it is the wait, the
                // map or the per-pixel conversion.
                System.out.println("[Facet] FACET_READBACK_PHASES submitPlusWaitMillis="
                        + ((submitFinishedNanos - setupStartedNanos) / 1_000_000L)
                        + " mapMillis=" + (mapNanos / 1_000_000L)
                        + " convertMillis=" + (convertNanos / 1_000_000L)
                        + " pixels=" + (blockWidth * blockHeight));
            }
            return pixels;
        } catch (RuntimeException | LinkageError error) {
            return null;
        } finally {
            if (buffer != VK_NULL_HANDLE) {
                vkDestroyBuffer(context.device(), buffer, null);
            }
            if (memory != VK_NULL_HANDLE) {
                VulkanContext.freeMemory(context.device(), memory);
            }
        }
    }

    /** The native window the surface was built from, so a rebuild only reuses it for the same window. */
    private final long nativeWindowHandle;

    /** Swapchain generations in construction order; a rebuild is always a new object (item 515). */
    private static final java.util.concurrent.atomic.AtomicLong GENERATIONS =
            new java.util.concurrent.atomic.AtomicLong();
    /** This object's swapchain generation, for the pack frame correspondence read (Q9-6). */
    private final long swapGeneration;
    /** The image index of the most recent present on this swapchain, or -1 before the first. */
    private volatile int lastPresentedImageIndex = -1;

    private VulkanSwapchain(VulkanContext context, long surface, String platform, long nativeWindowHandle) {
        this.nativeWindowHandle = nativeWindowHandle;
        this.swapGeneration = GENERATIONS.incrementAndGet();

        this.context = context;
        this.surface = surface;
        this.platform = platform;
    }

    /** {@return this swapchain's generation} (construction order across the process). */
    public long facet$swapGeneration() {
        return this.swapGeneration;
    }

    /** {@return the image index of the most recent present}, or -1 before the first one. */
    public int facet$lastPresentedImageIndex() {
        return this.lastPresentedImageIndex;
    }

    /**
     * The part of a creation attempt's outcome the {@code reasons} list cannot carry: whether a failed
     * attempt was refused, or stopped as a wait because the surface has not reported a size to create
     * against. The distinction is the caller's to act on - a refusal counts toward the swapchain creation
     * escalation, a wait does not - and it is decided at the arguments seam
     * ({@link SwapchainCreateArguments.Result#awaitingSurfaceSize}), so it travels as this typed outcome
     * rather than as a sentence the caller would have to re-read.
     */
    public static final class CreationOutcome {
        /** In: the swapchain being replaced on a reused surface. The creation owns it from here, whatever the outcome. */
        long previousSwapchain;

        /** Set when the attempt stopped because the surface pins a 0x0 extent (a minimised window). */
        public boolean awaitingSurfaceSize;
        /** Out: with {@link #awaitingSurfaceSize}, the surface that waits for the size. The caller owns it. */
        long waitingSurface;
        /** Set when the attempt stopped because the window is still in use (VK_ERROR_NATIVE_WINDOW_IN_USE_KHR). */
        public boolean windowInUse;
        /**
         * Set when vkCreateSwapchainKHR answered VK_ERROR_SURFACE_LOST_KHR (issue #950: Wayland/NVIDIA,
         * the compositor replaced the wl_surface under fractional scaling). A wait, not a refusal: the
         * surface the attempt built on is dead, but the window is not - re-reading the native handles
         * after an event pump and recreating is the recovery, so this must not feed the escalation.
         */
        public boolean surfaceLost;
        /**
         * Set when the chosen queue family reported supported=0 for the freshly built surface. On its
         * own that is the BH-19 refusal; directly after a surface loss it is the same dead-surface state
         * read through the support query (issue #950's 19 retries), so {@link #create} retries it once
         * against re-read handles before letting it stand as a refusal.
         */
        public boolean presentUnsupported;
        /**
         * Set when vkCreateSwapchainKHR answered VK_ERROR_FORMAT_NOT_SUPPORTED (-11, issue #1881).
         * Unlike the waits above this is a refusal, but a deterministic one: the selected device
         * cannot create a swapchain for this surface with any offered format, so re-entering the
         * identical creation on the same device can never land. The caller routes it to the
         * escalation's short format bound instead of the general refusal run, so bring-up stops
         * with the device named as the problem instead of retrying until the general limit.
         */
        public boolean formatNotSupported;
    }

    /**
     * {@return whether a failed creation attempt is retried once against re-read native handles}:
     * only the two dead-surface readings (SURFACE_LOST at creation, supported=0 on the rebuilt
     * surface), and only for the first attempt - a second identical answer is a refusal the
     * escalation exists to catch, not a state to spin on inside one present.
     */
    static boolean creationRetriesAfterSurfaceLoss(boolean surfaceLost, boolean presentUnsupported, int attempt) {
        // Two retries: attempt 0 is the SDL-owned surface on Wayland (the raw pointer beside it is dead
        // on the NVIDIA WSI), attempt 1 re-reads the hand-built pointers after a pump, and attempt 2
        // re-reads them once more in case the compositor finished the transition in between. The
        // reporter's retest of the one-retry form (issue #950, 2026-12-10) showed the wl_surface
        // pointer never changes on Cleanroom 0.7.17, which is why the SDL surface has to come first
        // rather than last. A third identical answer stands.
        return attempt <= 1 && (surfaceLost || presentUnsupported);
    }

    /**
     * {@return whether a terminal supported=0 is the post-loss wait rather than the BH-19 refusal}:
     * when this same creation already met SURFACE_LOST, the support query is reading the compositor's
     * surface replacement, not the queue family's capability (issue #950's retest: 1 SURFACE_LOST then
     * 19 supported=0, and the wait branch never fired because it keyed on SURFACE_LOST alone). A
     * supported=0 with no loss in this creation stays the refusal the escalation exists to catch.
     */
    static boolean creationWaitsAfterSurfaceLoss(boolean sawSurfaceLost, boolean presentUnsupported) {
        return sawSurfaceLost && presentUnsupported;
    }

    /**
     * How long a surface-loss episode keeps terminal supported=0 in the wait branch, in
     * milliseconds from the creation that met the loss. Bounded so a family that genuinely cannot
     * present still reaches the BH-19 escalation eventually; generous because the episode it covers
     * is a compositor replacing the window's wl_surface, and the reporter's session was torn down
     * by the escalation about 21 s in (issue #950 retest, 2026-12-10).
     */
    static final long SURFACE_LOSS_EPISODE_WAIT_MILLIS = 120_000L;

    /**
     * {@return whether a terminal supported=0 waits because a surface-loss episode is still open}:
     * the sticky form of {@link #creationWaitsAfterSurfaceLoss}. That classification keys on the
     * loss and the supported=0 landing in the same creation, but the reporter's #957 retest showed
     * the loss lands in exactly one creation - the next nineteen creations start with no loss of
     * their own and read supported=0 on every attempt (raw, re-read, SDL), so the refusal and the
     * escalation came straight back. The episode therefore lives on the presenter, not in one
     * creation: once a creation has waited on a loss, supported=0 keeps waiting until a creation
     * lands or the episode ages out. A negative age means no episode is open.
     */
    static boolean creationWaitsInSurfaceLossEpisode(boolean presentUnsupported, long episodeAgeMillis) {
        return presentUnsupported && episodeAgeMillis >= 0L
                && episodeAgeMillis <= SURFACE_LOSS_EPISODE_WAIT_MILLIS;
    }

    /**
     * {@return every queue family's present support for {@code surface}, as {@code [1,0,...]}}: the
     * census that separates the two readings of a terminal supported=0. All families at 0 is a dead
     * surface (issue #950: raw, re-read and SDL surfaces all answered 0 on the chosen family, and
     * nothing in the log said whether any other family could present); some other family at 1 is a
     * family-selection problem the BH-19 refusal exists to name. Diagnostic only - the refusal
     * itself is unchanged.
     */
    private static String presentSupportCensus(VulkanContext context, long surface) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer count = stack.mallocInt(1);
            vkGetPhysicalDeviceQueueFamilyProperties(context.physicalDevice(), count, null);
            int families = count.get(0);
            StringBuilder census = new StringBuilder("[");
            IntBuffer supported = stack.mallocInt(1);
            for (int family = 0; family < families; family++) {
                int result = vkGetPhysicalDeviceSurfaceSupportKHR(context.physicalDevice(), family,
                        surface, supported);
                if (family > 0) {
                    census.append(',');
                }
                census.append(result == VK_SUCCESS ? supported.get(0) : -1);
            }
            return census.append(']').toString();
        } catch (RuntimeException | LinkageError failed) {
            return "[census failed: " + failed.getClass().getSimpleName() + "]";
        }
    }

    /**
     * {@return the wl_surface to build on}: the loader wrapper's current native handle when it
     * disagrees with SDL's window property. The property is read after an event pump, but SDL can
     * still report the pre-replacement wl_surface while the wrapper already names the live one
     * (issue #950); building on the stale pointer is what answered supported=0 forever. When the
     * wrapper has nothing (0) or agrees, the property stands.
     */
    static long chooseWaylandSurface(long propertySurface, long nativeHandle) {
        return nativeHandle != 0L && nativeHandle != propertySurface ? nativeHandle : propertySurface;
    }

    /** {@return whether {@code compositor}, as SDL names it, is Wayland} */
    static boolean isWaylandCompositor(String compositor) {
        return compositor != null && compositor.toLowerCase(java.util.Locale.ROOT).contains("wayland");
    }

    /**
     * Creates a surface for the window and a swapchain for it.
     *
     * @param window the GLFW window handle Minecraft renders into
     * @return the swapchain, or {@code null} with a reason appended to {@code reasons} when the platform or the
     *         surface is not usable
     */
    public static VulkanSwapchain create(VulkanContext context, long window, int width, int height,
                                         List<String> reasons) {
        return create(context, window, width, height, reasons, VK_NULL_HANDLE, new CreationOutcome());
    }

    /**
     * Creates a swapchain, adopting {@code reusedSurface} when the caller kept one for this same window.
     *
     * @param reusedSurface a surface detached from the previous swapchain, or {@link VK_NULL_HANDLE} to build one
     */
    public static VulkanSwapchain create(VulkanContext context, long window, int width, int height,
                                         List<String> reasons, long reusedSurface) {
        return create(context, window, width, height, reasons, reusedSurface, new CreationOutcome());
    }

    /**
     * Creates a swapchain, adopting {@code reusedSurface} when the caller kept one for this same window,
     * and reports in {@code outcome} whether a failure was a refusal or a wait for the surface to report
     * a size.
     *
     * @param reusedSurface a surface detached from the previous swapchain, or {@link VK_NULL_HANDLE} to build one
     */
    public static VulkanSwapchain create(VulkanContext context, long window, int width, int height,
                                         List<String> reasons, long reusedSurface, CreationOutcome outcome) {
        if (context == null || window == 0L) {
            reasons.add("no window handle was available for a Vulkan surface");
            return null;
        }
        // Only the device contract gates creation: the extension is enabled unconditionally at device
        // creation, and this create() is reached from the window-backend present path, which runs on either
        // setting of presentFromComposite. Refusing here when neither the probe nor presentFromComposite was
        // set made presentFromComposite=false retry a creation that could never succeed until the bounded
        // escalation crashed the run.
        if (!context.hasDeviceExtension("VK_KHR_swapchain")) {
            reasons.add("the device was not created with VK_KHR_swapchain enabled");
            return null;
        }
        // SDL first: Cleanroom 0.7 owns the window through SDL 3 and has no GLFW on the runtime classpath at all, so
        // asking GLFW there is a NoClassDefFoundError rather than a fallback. SDL_Vulkan_CreateSurface takes the
        // SDL_Window directly and answers with the surface for whatever compositor it opened, which is why the two
        // hand-written compositor paths below are only needed for the GLFW line.
        if (reusedSurface != VK_NULL_HANDLE) {
            // Same window, same surface: nothing to create, and nothing for the compositor's explicit-sync state to
            // be re-initialised against.
            return buildForSurface(context, window, reusedSurface, "reused-surface", width, height, reasons, outcome);
        }
        boolean sawSurfaceLost = false;
        // Issue #950's seat, reproduced outside the game (a 30-line SDL3 + Vulkan probe, 2026-12-10):
        // Cleanroom's window carries a GL/EGL context, and on the NVIDIA Wayland WSI a VkSurfaceKHR
        // built by hand from that window's wl_surface is dead on arrival - present support reports 1,
        // then vkCreateSwapchainKHR answers VK_ERROR_SURFACE_LOST_KHR and every later query on the same
        // wl_surface reads supported=0. SDL_Vulkan_CreateSurface on the very same window presents
        // normally, but only when it is asked first: after the raw attempt has failed, the wl_surface
        // is dead for SDL too, which is why the #957 third-attempt fallback could not recover. So on
        // NVIDIA Wayland the SDL-owned surface is attempt zero and the hand-built one is the fallback.
        // The gate stays NVIDIA-only: the raw path is proven on the Intel/AMD Wayland stacks this
        // renderer runs on daily, and SDL_Vulkan_CreateSurface was measured to die inside SDL's
        // dispatch on one of those stacks, so the order only flips where the raw surface is proven
        // dead. Widen the gate when another vendor's WSI is measured dead the same way.
        boolean sdlOwnedFirst = context.isNvidiaGpu() && FacetWindow.sdl()
                && isWaylandCompositor(FacetWindow.sdlCompositor());
        for (int attemptIndex = 0; ; attemptIndex++) {
            SurfaceAttempt attempt = createSurfaceAttempt(context, window, reasons, outcome,
                    sdlOwnedFirst && attemptIndex == 0);
            if (attempt == null) {
                if (sdlOwnedFirst && attemptIndex == 0) {
                    // SDL could not build a surface for this window at all: the raw pointers are still
                    // worth one attempt, because the two sources fail for different reasons.
                    continue;
                }
                if (sawSurfaceLost) {
                    outcome.surfaceLost = true;
                }
                return null;
            }
            VulkanSwapchain built = buildForSurface(context, window, attempt.surface, attempt.platform,
                    width, height, reasons, outcome);
            if (built != null) {
                return built;
            }
            // Issue #950: the first creation met SURFACE_LOST (the compositor had replaced the
            // wl_surface) and every rebuild from the same pointers then read supported=0, so the
            // window froze at presented=0. The recovery is one retry inside this same present:
            // pump SDL's event queue so its stored window state catches up with the compositor,
            // then re-read the native handles and recreate surface and swapchain from the live
            // ones. A second identical answer stands as the refusal it is.
            sawSurfaceLost |= outcome.surfaceLost;
            if (!creationRetriesAfterSurfaceLoss(outcome.surfaceLost, outcome.presentUnsupported, attemptIndex)) {
                if (creationWaitsAfterSurfaceLoss(sawSurfaceLost, outcome.presentUnsupported)) {
                    outcome.surfaceLost = true;
                }
                return null;
            }
            System.out.println("[Facet] FACET_SWAPCHAIN_SURFACE_LOST_RETRY surfaceLost=" + outcome.surfaceLost
                    + " presentUnsupported=" + outcome.presentUnsupported
                    + " - pumping events and recreating from re-read native handles (issue #950)");
            FacetWindow.sdlPumpEvents();
            outcome.surfaceLost = false;
            outcome.presentUnsupported = false;
        }
    }

    /** A created surface and the platform name diagnostics call it by; the swapchain is built from it separately. */
    private static final class SurfaceAttempt {
        final long surface;
        final String platform;

        SurfaceAttempt(long surface, String platform) {
            this.surface = surface;
            this.platform = platform;
        }
    }

    /**
     * Creates the surface for the window - the whole platform dispatch, SDL first - without building a
     * swapchain on it. Split out of {@link #create} so device selection can create the same surface as a
     * present probe (BH-19): present support is a property of a (device, family, surface) triple, so the
     * probe and the swapchain must be asking about the same surface. Returns {@code null} with the
     * reason appended when no surface could be created; the caller owns a returned surface.
     */
    private static SurfaceAttempt createSurfaceAttempt(VulkanContext context, long window,
                                                       List<String> reasons, CreationOutcome outcome,
                                                       boolean viaSdlCreateSurface) {
        if (FacetWindow.sdl()) {
            String compositor = FacetWindow.sdlCompositor();
            String where = compositor == null ? "sdl" : compositor.toLowerCase(java.util.Locale.ROOT);
            // X11 goes through vkCreateXlibSurfaceKHR with the window id, exactly as the GLFW line does: the ids are what
            // Vulkan needs, and a Display opened here is a second connection to the same server. The alternative,
            // SDL_Vulkan_CreateSurface on Cleanroom's window, was measured to bring the process down - SIGSEGV inside
            // libSDL3, 15 seconds in - because that call runs against an SDL library instance the loader is still using
            // from its own thread. Wayland has no such detour: its surface must be SDL's own, so SDL stays in that path.
            long nativeWindow = FacetWindow.sdlNativeHandle();
            // On Cleanroom 0.7 SDL owns the HWND. Do not call SDL_Vulkan_CreateSurface
            // from here: after its surface-creation failures the reporter crashed in
            // SDL3.dll (Windows / Cleanroom 0.7.14 / Facet 0.1.2-alpha). A Win32
            // Vulkan surface only needs the existing HWND and its window-class HINSTANCE.
            if (asciiEqualsIgnoreCase("WIN32", compositor)
                    || asciiEqualsIgnoreCase("WINDOWS", compositor)) {
                if (!context.hasInstanceExtension("VK_KHR_surface")
                        || !context.hasInstanceExtension("VK_KHR_win32_surface")) {
                    reasons.add("Windows presentation requires enabled VK_KHR_surface and "
                            + "VK_KHR_win32_surface instance extensions");
                    return null;
                }
                long sdlWindow = FacetWindow.sdlWindowPointer();
                if (sdlWindow == 0L) {
                    reasons.add("SDL reported WIN32 but its SDL_Window pointer was unavailable");
                    return null;
                }
                // The SDL property is the authoritative HWND; nativeWindow from
                // Cleanroom's wrapper is only a fallback if SDL lacks this property.
                int properties = org.lwjgl.sdl.SDLVideo.SDL_GetWindowProperties(sdlWindow);
                long hwnd = properties == 0L ? 0L
                        : org.lwjgl.sdl.SDLProperties.SDL_GetPointerProperty(properties,
                                org.lwjgl.sdl.SDLVideo.SDL_PROP_WINDOW_WIN32_HWND_POINTER, 0L);
                if (hwnd == 0L) {
                    hwnd = nativeWindow;
                }
                if (hwnd == 0L) {
                    reasons.add("SDL reported WIN32 but the native HWND was unavailable");
                    return null;
                }
                long hinstance = org.lwjgl.system.windows.User32.GetWindowLongPtr(hwnd, -6); // GWLP_HINSTANCE
                if (hinstance == 0L) {
                    reasons.add("GetWindowLongPtr(GWLP_HINSTANCE) returned 0 for the SDL HWND");
                    return null;
                }
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    LongBuffer handle = stack.mallocLong(1);
                    VkWin32SurfaceCreateInfoKHR create = VkWin32SurfaceCreateInfoKHR.calloc(stack).sType$Default()
                            .hinstance(hinstance).hwnd(hwnd);
                    int result = KHRWin32Surface.vkCreateWin32SurfaceKHR(context.instance(), create, null, handle);
                    if (result != VK_SUCCESS) {
                        reasons.add("vkCreateWin32SurfaceKHR for the SDL HWND failed: VkResult " + result);
                        return null;
                    }
                    System.out.println("[Facet] FACET_SURFACE_WIN32 created=true hwnd=0x"
                            + Long.toHexString(hwnd) + " hinstance=0x" + Long.toHexString(hinstance));
                    return new SurfaceAttempt(handle.get(0), "win32-raw");
                }
            }
            if (asciiEqualsIgnoreCase("X11", compositor)) {
                if (nativeWindow == 0L) {
                    reasons.add("SDL reported X11 but no window id was available");
                    return null;
                }
                if (!context.hasInstanceExtension("VK_KHR_xlib_surface")) {
                    reasons.add("the device does not expose VK_KHR_xlib_surface");
                    return null;
                }
                long display = org.lwjgl.system.linux.X11.XOpenDisplay((java.nio.ByteBuffer) null);
                if (display == 0L) {
                    reasons.add("could not open an X11 display for the SDL window");
                    return null;
                }
                long surface;
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    LongBuffer handle = stack.mallocLong(1);
                    VkXlibSurfaceCreateInfoKHR create = VkXlibSurfaceCreateInfoKHR.calloc(stack).sType$Default()
                            .dpy(display).window(nativeWindow);
                    int result = KHRXlibSurface.vkCreateXlibSurfaceKHR(context.instance(), create, null, handle);
                    if (result != VK_SUCCESS) {
                        reasons.add("vkCreateXlibSurfaceKHR on the SDL window failed with VkResult " + result);
                        return null;
                    }
                    surface = handle.get(0);
                }
                return new SurfaceAttempt(surface, where);
            }
            long sdlWindow = FacetWindow.sdlWindowPointer();
            if (sdlWindow == 0L) {
                reasons.add("SDL reports no window handle for a Vulkan surface");
                return null;
            }
            long surface;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer handle = stack.mallocLong(1);
                // Wayland: build the surface from SDL's own wl_display and wl_surface instead of asking SDL to do it.
                // SDL_Vulkan_CreateSurface installs SDL-side handlers on that display, and on this stack the present then
                // dies inside SDL's dispatch (isolated by -Dfacet.vulkan.skipPresent, which does not crash). Taking the
                // two pointers from the window properties leaves the surface to Vulkan alone.
                long waylandDisplay = 0L;
                long waylandSurface = 0L;
                if (compositor != null && compositor.toLowerCase(java.util.Locale.ROOT).contains("wayland")) {
                    // Issue #950: SDL's stored wl_surface only follows a compositor-side replacement
                    // (fractional-scale mapping) once its event queue is pumped; reading the property
                    // before that hands back the dead pointer. Pump first, then read.
                    FacetWindow.sdlPumpEvents();
                    int properties = org.lwjgl.sdl.SDLVideo.SDL_GetWindowProperties(sdlWindow);
                    if (properties != 0) {
                        waylandDisplay = org.lwjgl.sdl.SDLProperties.SDL_GetPointerProperty(properties,
                                "SDL.window.wayland.display", 0L);
                        waylandSurface = org.lwjgl.sdl.SDLProperties.SDL_GetPointerProperty(properties,
                                "SDL.window.wayland.surface", 0L);
                    }
                }
                if (waylandDisplay != 0L || waylandSurface != 0L) {
                    // Which surface is the window's: SDL's own report and the property must agree, otherwise the
                    // swapchain is presenting to a surface the compositor never mapped. Issue #950 is
                    // exactly that disagreement left unacted-on: the property named the replaced
                    // wl_surface and every rebuild answered supported=0. When they disagree, the
                    // wrapper's current native handle is the live one - build on it.
                    long nativeHandle = FacetWindow.sdlNativeHandle();
                    long chosen = chooseWaylandSurface(waylandSurface, nativeHandle);
                    System.out.println("[Facet] FACET_SURFACE_WAYLAND display=0x"
                            + Long.toHexString(waylandDisplay) + " surface=0x" + Long.toHexString(waylandSurface)
                            + " sdlNative=0x" + Long.toHexString(nativeHandle)
                            + " chosen=0x" + Long.toHexString(chosen)
                            + " window=0x" + Long.toHexString(sdlWindow));
                    waylandSurface = chosen;
                }
                if (viaSdlCreateSurface && waylandDisplay != 0L) {
                    // #957 asked SDL only after the raw surface had already answered dead, and that is
                    // too late: the failed creation leaves the window's wl_surface dead for SDL as well.
                    // This attempt therefore runs first and the raw path is the fallback.
                    System.out.println("[Facet] FACET_SURFACE_WAYLAND_SDL_OWNED"
                            + " asking SDL_Vulkan_CreateSurface first for the live surface (issue #950)");
                }
                if (!viaSdlCreateSurface && waylandDisplay != 0L && waylandSurface != 0L
                        && context.hasInstanceExtension("VK_KHR_wayland_surface")) {
                    VkWaylandSurfaceCreateInfoKHR create = VkWaylandSurfaceCreateInfoKHR.calloc(stack).sType$Default()
                            .display(waylandDisplay).surface(waylandSurface);
                    int result = KHRWaylandSurface.vkCreateWaylandSurfaceKHR(context.instance(), create, null, handle);
                    if (result != VK_SUCCESS) {
                        reasons.add("vkCreateWaylandSurfaceKHR on SDL's display failed with VkResult " + result);
                        return null;
                    }
                    surface = handle.get(0);
                    return new SurfaceAttempt(surface, where + "-wayland-raw");
                }
                if (asciiEqualsIgnoreCase("COCOA", compositor)) {
                    // macOS: SDL builds the surface from the window's CAMetalLayer through
                    // VK_EXT_metal_surface, which is an instance extension. Without it enabled at
                    // instance creation SDL can only fail, and its error does not name the missing
                    // extension - name it here, in the same shape as the WIN32 branch above.
                    if (!context.hasInstanceExtension("VK_KHR_surface")
                            || !context.hasInstanceExtension("VK_EXT_metal_surface")) {
                        reasons.add("macOS presentation requires enabled VK_KHR_surface and "
                                + "VK_EXT_metal_surface instance extensions");
                        return null;
                    }
                }
                if (asciiEqualsIgnoreCase("ANDROID", compositor)) {
                    // Android: the surface wraps the window's ANativeWindow, which SDL exposes as a
                    // window property. Build it directly from that pointer, the way the Wayland path
                    // above takes SDL's two pointers and leaves the surface to Vulkan alone, instead
                    // of asking SDL_Vulkan_CreateSurface to install SDL-side state on the window.
                    // The extension check comes first for the same reason as the COCOA branch above:
                    // without VK_KHR_android_surface enabled at instance creation the creation can
                    // only fail, and SDL's error would not name the missing extension. When the
                    // property is absent (a launcher whose SDL does not surface it) this branch
                    // falls through to the SDL_Vulkan_CreateSurface call below, which is SDL's own
                    // Android backend path. The creation itself lives in createAndroidSurface: SDL
                    // connected this window to EGL at window-creation time, and that branch carries
                    // the release-and-retry for the in-use result the connection produces.
                    if (!context.hasInstanceExtension("VK_KHR_surface")
                            || !context.hasInstanceExtension("VK_KHR_android_surface")) {
                        reasons.add("Android presentation requires enabled VK_KHR_surface and "
                                + "VK_KHR_android_surface instance extensions");
                        return null;
                    }
                    int properties = org.lwjgl.sdl.SDLVideo.SDL_GetWindowProperties(sdlWindow);
                    long androidWindow = properties == 0 ? 0L
                            : org.lwjgl.sdl.SDLProperties.SDL_GetPointerProperty(properties,
                                    "SDL.window.android.window", 0L);
                    if (androidWindow != 0L) {
                        long created = createAndroidSurface(context, androidWindow, properties, stack, handle,
                                reasons, outcome);
                        if (created == VK_NULL_HANDLE) {
                            return null;
                        }
                        return new SurfaceAttempt(created, "android-raw");
                    }
                }
                if (!org.lwjgl.sdl.SDLVulkan.SDL_Vulkan_CreateSurface(sdlWindow, context.instance(), null, handle)) {
                    reasons.add("SDL_Vulkan_CreateSurface failed for compositor " + compositor
                            + ": " + org.lwjgl.sdl.SDLError.SDL_GetError());
                    return null;
                }
                surface = handle.get(0);
            }
            return new SurfaceAttempt(surface, where);
        }
        int platformId = GLFW.glfwGetPlatform();
        String platform;
        long surface;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer handle = stack.mallocLong(1);
            if (platformId == GLFW.GLFW_PLATFORM_WAYLAND) {
                platform = "wayland";
                long display = GLFWNativeWayland.glfwGetWaylandDisplay();
                long wlSurface = GLFWNativeWayland.glfwGetWaylandWindow(window);
                if (display == 0L || wlSurface == 0L) {
                    reasons.add("GLFW reported Wayland but no wl_display/wl_surface was available");
                    return null;
                }
                if (!context.hasInstanceExtension("VK_KHR_wayland_surface")) {
                    reasons.add("the device does not expose VK_KHR_wayland_surface");
                    return null;
                }
                VkWaylandSurfaceCreateInfoKHR create = VkWaylandSurfaceCreateInfoKHR.calloc(stack).sType$Default()
                        .display(display).surface(wlSurface);
                int result = KHRWaylandSurface.vkCreateWaylandSurfaceKHR(context.instance(), create, null, handle);
                if (result != VK_SUCCESS) {
                    reasons.add("vkCreateWaylandSurfaceKHR failed with VkResult " + result);
                    return null;
                }
                surface = handle.get(0);
            } else if (platformId == GLFW.GLFW_PLATFORM_X11) {
                platform = "x11";
                long display = GLFWNativeX11.glfwGetX11Display();
                long x11Window = GLFWNativeX11.glfwGetX11Window(window);
                if (display == 0L || x11Window == 0L) {
                    reasons.add("GLFW reported X11 but no Display/window was available");
                    return null;
                }
                if (!context.hasInstanceExtension("VK_KHR_xlib_surface")) {
                    reasons.add("the device does not expose VK_KHR_xlib_surface");
                    return null;
                }
                VkXlibSurfaceCreateInfoKHR create = VkXlibSurfaceCreateInfoKHR.calloc(stack).sType$Default()
                        .dpy(display).window(x11Window);
                int result = KHRXlibSurface.vkCreateXlibSurfaceKHR(context.instance(), create, null, handle);
                if (result != VK_SUCCESS) {
                    reasons.add("vkCreateXlibSurfaceKHR failed with VkResult " + result);
                    return null;
                }
                surface = handle.get(0);
            } else {
                reasons.add("GLFW platform " + platformId + " has no Vulkan surface path in this build");
                return null;
            }
        }

        return new SurfaceAttempt(surface, platform);
    }

    /**
     * The release decision for {@link #createAndroidSurface}, pure so the contract test can pin it:
     * SDL's EGL surface is released whenever the first creation answered
     * {@code VK_ERROR_NATIVE_WINDOW_IN_USE_KHR} - the one result that names the window's existing
     * connection as the blocker - and the window property reports an EGL surface handle. There is
     * deliberately no "already released" suppression. Across an Android surface recreation cycle
     * (the surface-lost path: the system tears the window's surface down and creates it again) SDL
     * attaches a fresh EGL surface to the window, and the property cannot tell that surface from
     * the stale handle of the one destroyed earlier: the 2026-12-03 12:51 run reported the same
     * handle for the surface destroyed at startup and for the holder that then blocked every one
     * of the 123 recreation attempts, because the first version of this decision latched after its
     * first success and answered "not-needed" for the rest of the process. Releasing a stale
     * handle is harmless - eglDestroySurface answers EGL_FALSE with EGL_BAD_SURFACE and nothing
     * changes, which the release summary reports honestly as destroy=0 - while releasing a
     * re-attached live surface is the only way the recreation can proceed. Any other failure keeps
     * the EGL surface: it is not what stands in the way, and destroying the window layer's surface
     * over an unrelated failure would trade a named refusal for a stranger one.
     */
    static boolean androidEglReleaseApplies(int firstResult, long sdlEglSurface) {
        return firstResult == VK_ERROR_NATIVE_WINDOW_IN_USE_KHR && sdlEglSurface != 0L;
    }

    /**
     * {@return whether a creation that stopped on the in-use result is a wait for the window rather
     * than a refused creation}. The distinction is the one {@code awaitingSurfaceSize} already draws
     * for a surface pinning a 0x0 extent: a wait must not feed the creation escalation, because the
     * state it names clears by itself. After a surface-lost drop the recreation's own teardown has
     * released everything this process holds on the window - the dropped swapchain's surface is
     * destroyed by the recreation teardown (see {@link #deleteForSurfaceRecreation()}), and the EGL
     * release has answered for SDL's surface - so an in-use result that remains names the window
     * itself still being torn down by the system, which is the state the 2026-12-03 15:03 run met:
     * the app paused, the surface was lost, and all 124 recreation attempts inside the same second
     * answered VK_ERROR_NATIVE_WINDOW_IN_USE_KHR with the EGL release reporting destroy=0 (SDL's
     * surface already dead), until the escalation crashed the process before the window could come
     * back. Before any surface was lost the same result is a refusal: at startup it names a holder
     * the release exists to clear, and a holder that survives the release is a defect to surface,
     * not a state to wait out.
     */
    static boolean creationWaitsForWindow(boolean windowInUse, boolean surfaceRecreationPending) {
        return windowInUse && surfaceRecreationPending;
    }

    /**
     * Creates the Android surface for the window's ANativeWindow, releasing SDL's EGL surface
     * first when that is what blocks creation.
     * <p>
     * SDL creates an EGLSurface on the ANativeWindow at window-creation time whenever the window
     * carries SDL_WINDOW_OPENGL - SDL_androidwindow.c says so in as many words: "Do not create
     * EGLSurface for Vulkan window since it will then make the window incompatible with
     * vkCreateAndroidSurfaceKHR". The loader's window always carries that flag (its GL context is
     * created with the window), so on Android the native window reaches this branch already
     * connected to EGL, and vkCreateAndroidSurfaceKHR answers VK_ERROR_NATIVE_WINDOW_IN_USE_KHR
     * on every attempt (measured on device: the BH-19 probe and all 166 swapchain attempts of the
     * 2026-12-03 12:07 run). The GL surface is dead weight in this build - every GL entry point is
     * answered by the GL-less layer and the window-layer swap/make-current are guarded - so when
     * the in-use result names it as the blocker, this branch unbinds and destroys it through SDL's
     * own EGL entry points and retries the creation once. The release is attempted on every
     * in-use answer, not only the first: a surface loss recreates the window's surface and SDL
     * re-attaches its EGL surface with it, so a recreation attempt meets the same blocker the
     * startup attempt did (measured on device, 2026-12-03 12:51 run). The FACET_SURFACE_ANDROID
     * line records each step's own result, so a run where the window is still in use after a
     * release that reports destroy=1 names a different holder than SDL's EGL surface instead of
     * guessing.
     *
     * @return the surface handle, or {@code VK_NULL_HANDLE} with the reason appended
     */
    private static long createAndroidSurface(VulkanContext context, long androidWindow, int properties,
                                             MemoryStack stack, LongBuffer handle, List<String> reasons,
                                             CreationOutcome outcome) {
        long sdlEglSurface = org.lwjgl.sdl.SDLProperties.SDL_GetPointerProperty(properties,
                "SDL.window.android.surface", 0L);
        VkAndroidSurfaceCreateInfoKHR create = VkAndroidSurfaceCreateInfoKHR.calloc(stack)
                .sType$Default().window(androidWindow);
        int firstResult = KHRAndroidSurface.vkCreateAndroidSurfaceKHR(context.instance(), create, null, handle);
        int result = firstResult;
        String release = "not-needed";
        String retry = "none";
        if (androidEglReleaseApplies(firstResult, sdlEglSurface)) {
            release = releaseSdlEglSurface(sdlEglSurface);
            result = KHRAndroidSurface.vkCreateAndroidSurfaceKHR(context.instance(), create, null, handle);
            retry = Integer.toString(result);
        }
        System.out.println("[Facet] FACET_SURFACE_ANDROID nativeWindow=0x" + Long.toHexString(androidWindow)
                + " sdlEglSurface=0x" + Long.toHexString(sdlEglSurface)
                + " firstResult=" + firstResult + " eglRelease=" + release + " retryResult=" + retry);
        if (result != VK_SUCCESS) {
            if (result == VK_ERROR_NATIVE_WINDOW_IN_USE_KHR) {
                // The release above has answered for SDL's EGL surface, so a still-in-use window
                // is held by the window's own state; the caller classifies it through
                // creationWaitsForWindow (a wait while a surface recreation is pending).
                outcome.windowInUse = true;
            }
            reasons.add("vkCreateAndroidSurfaceKHR on SDL's ANativeWindow failed with VkResult " + result);
            return VK_NULL_HANDLE;
        }
        return handle.get(0);
    }

    /**
     * Unbinds and destroys the EGLSurface SDL created for the Android window, through the EGL
     * entry points SDL itself loaded (SDL_EGL_GetProcAddress), so the calls land in the same EGL
     * implementation that holds the surface. Returns a one-line summary of each call's own result
     * and EGL error for the FACET_SURFACE_ANDROID line; a step that cannot be taken is named in the
     * summary rather than thrown, because the surface creation that follows is the caller's
     * verdict to make. SDL keeps its own (now stale) copy of the handle and destroys it again at
     * window teardown, where eglDestroySurface answers EGL_BAD_SURFACE and is ignored - the same
     * shape as any double-destroy EGL absorbs.
     */
    private static String releaseSdlEglSurface(long eglSurface) {
        long destroySurface = org.lwjgl.sdl.SDLVideo.SDL_EGL_GetProcAddress("eglDestroySurface");
        long makeCurrent = org.lwjgl.sdl.SDLVideo.SDL_EGL_GetProcAddress("eglMakeCurrent");
        long getError = org.lwjgl.sdl.SDLVideo.SDL_EGL_GetProcAddress("eglGetError");
        long display = org.lwjgl.sdl.SDLVideo.SDL_EGL_GetCurrentDisplay();
        if (display == 0L) {
            long getDisplay = org.lwjgl.sdl.SDLVideo.SDL_EGL_GetProcAddress("eglGetDisplay");
            if (getDisplay != 0L) {
                display = org.lwjgl.system.JNI.callPP(0L, getDisplay); // EGL_DEFAULT_DISPLAY
            }
        }
        if (display == 0L || destroySurface == 0L || makeCurrent == 0L) {
            return "unavailable(display=0x" + Long.toHexString(display)
                    + " destroySurface=0x" + Long.toHexString(destroySurface)
                    + " makeCurrent=0x" + Long.toHexString(makeCurrent) + ")";
        }
        // Unbind first: a surface still current on this thread is only marked for deletion by
        // eglDestroySurface, and the native window stays connected until the deletion lands.
        int unbound = org.lwjgl.system.JNI.callPPPPI(display, 0L, 0L, 0L, makeCurrent);
        int unbindError = getError != 0L ? org.lwjgl.system.JNI.callI(getError) : -1;
        int destroyed = org.lwjgl.system.JNI.callPPI(display, eglSurface, destroySurface);
        int destroyError = getError != 0L ? org.lwjgl.system.JNI.callI(getError) : -1;
        return "display=0x" + Long.toHexString(display)
                + " unbind=" + unbound + " unbindEglError=" + unbindError
                + " destroy=" + destroyed + " destroyEglError=" + destroyError;
    }

    /**
     * Creates a surface for the window without building a swapchain, for the BH-19 present probe at
     * device-selection time. The caller owns the returned surface and destroys it with
     * {@code vkDestroySurfaceKHR} once selection has read its answers.
     *
     * @return the surface handle, or {@code VK_NULL_HANDLE} with the reason appended to {@code reasons}
     */
    static long createProbeSurface(VulkanContext context, long window, List<String> reasons) {
        SurfaceAttempt attempt = createSurfaceAttempt(context, window, reasons, new CreationOutcome(), false);
        return attempt == null ? VK_NULL_HANDLE : attempt.surface;
    }

    /**
     * The window the present path presents to, resolved exactly the way {@code PresentSwapchain}
     * resolves it (SDL's own pointer when SDL owns the window, else the current GLFW context, else the
     * LWJGL2 Display window), so a selection-time probe surface is created for the window the frames
     * will actually reach. Zero when no window can be resolved - headless and probe contexts - which
     * is a normal state, not a failure: selection then proceeds unprobed.
     */
    static long currentWindowHandle() {
        // On Cleanroom 0.7 the window is SDL's and the GLFW class is not on the runtime classpath at
        // all: SDL answers first and the GLFW branch is never reached there.
        long window = FacetWindow.sdl() ? FacetWindow.sdlWindowPointer()
                : org.lwjgl.glfw.GLFW.glfwGetCurrentContext();
        if (window == 0L) {
            try {
                Class<?> display = Class.forName("org.lwjgl.opengl.Display");
                window = ((Long) display.getMethod("getWindow").invoke(null)).longValue();
            } catch (ReflectiveOperationException | LinkageError ignored) {
                // Fall through: no window means no probe surface.
            }
        }
        return window;
    }

    /** {@return the driver calls a kept surface needs}; see {@link SizelessSurface}. */
    static SizelessSurface.Driver sizelessSurfaceDriver(VulkanContext context) {
        return new SizelessSurface.Driver() {
            @Override
            public boolean hasNoSize(long surface) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    VkSurfaceCapabilitiesKHR capabilities = VkSurfaceCapabilitiesKHR.calloc(stack);
                    return vkGetPhysicalDeviceSurfaceCapabilitiesKHR(context.physicalDevice(), surface, capabilities)
                            == VK_SUCCESS
                            && (capabilities.currentExtent().width() == 0 || capabilities.currentExtent().height() == 0);
                }
            }

            @Override
            public void destroy(long surface) {
                vkDestroySurfaceKHR(context.instance(), surface, null);
            }
        };
    }

    /** Builds the swapchain for an already-created surface; the platform name is for diagnostics. */
    private static VulkanSwapchain buildForSurface(VulkanContext context, long window, long surface, String platform,
                                                   int width,
            int height, List<String> reasons, CreationOutcome outcome) {
        // BH-19: the present-support contract, and the ownership/sharing decision behind it.
        //
        // The decision, written down because the audit asks for a decision rather than an omission: **one queue is
        // used for both submission and presentation, and a configuration where the chosen family cannot present is
        // refused, not worked around.** The reasons, in the order they matter:
        //   1. `VulkanBackendAdapter` submits through `context.queue()` and presents through the same `VkQueue`
        //      from `VulkanSwapchain`. A second, present-only family would mean either a separate present queue whose
        //      submissions must be externally synchronised against the submit queue (semaphores on both sides, and the
        //      frame's render-finished signal re-pointed), or `VK_SHARING_MODE_CONCURRENT` images with two queue
        //      family indices - and the current design deliberately declares `EXCLUSIVE` with one index because the
        //      spec requires CONCURRENT to list at least two *distinct* families.
        //   2. The failure this refusal prevents is silent: a swapchain created against a family that cannot present
        //      fails at `vkQueuePresentKHR` (or returns OUT_OF_DATE forever), which under GL-less is a black window
        //      with every counter reporting a complete frame - the shape the audit's whole travel is about.
        //   3. What it costs: a device whose *only* present-capable family is not the graphics+transfer family is
        //      refused. Measured on this workspace, no such device exists among the three enumerated (AMD RADV family
        //      0 presents, Intel ANV family 0 presents, and the third device is refused earlier), so the cost is
        //      currently zero here and is named rather than assumed elsewhere.
        // The device/queue *selection* half is folded into candidate choice at context creation: when a window
        // can be resolved there, selection probes with a surface built by this same dispatch and passes over
        // devices and families that cannot present to it, so the configuration this check refuses is one
        // selection could not see (no window at creation time) or the synthetic contract hook's. On this
        // machine the branch is otherwise unreachable, because the chosen family presents on every
        // enumerated device.
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer supported = stack.mallocInt(1);
            boolean forcedUnsupported = ASSUME_NO_PRESENT_SUPPORT;
            int result = forcedUnsupported ? VK_SUCCESS : vkGetPhysicalDeviceSurfaceSupportKHR(context.physicalDevice(),
                    context.queueFamilyIndex(), surface, supported);
            if (forcedUnsupported) {
                supported.put(0, VK_FALSE);
            }
            if (result != VK_SUCCESS || supported.get(0) != VK_TRUE) {
                if (forcedUnsupported) {
                    notePresentSupportRefusal();
                }
                reasons.add("queue family " + context.queueFamilyIndex() + " cannot present to the surface"
                        + " (VkResult " + result + ", supported=" + (result == VK_SUCCESS ? supported.get(0) : -1)
                        + (forcedUnsupported ? ", forced by -Dfacet.vulkan.assumeNoPresentSupport=true (BH-19 contract"
                                + " test; not a device result)"
                                : ", familySupport=" + presentSupportCensus(context, surface)) + ")");
                // BH-20: this is the one refusal that happens *after* the surface exists and *before* a swapchain
                // object owns it. Returning null here left the surface - and with it the platform connection - alive
                // for a caller that has nothing to delete it with, on exactly the configuration the audit names
                // (present unsupported on the chosen queue family), which is also the path BH-19 will make reachable
                // when another candidate is considered. Released here so the next candidate starts clean.
                if (outcome.previousSwapchain != VK_NULL_HANDLE) {
                    vkDestroySwapchainKHR(context.device(), outcome.previousSwapchain, null);
                }
                vkDestroySurfaceKHR(context.instance(), surface, null);
                if (!forcedUnsupported) {
                    outcome.presentUnsupported = true;
                }
                return null;
            }
        }

        VulkanSwapchain swapchain = new VulkanSwapchain(context, surface, platform, window);
        swapchain.previous = outcome.previousSwapchain;
        try {
            if (!swapchain.createSwapchain(width, height, reasons)) {
                if (swapchain.creationAwaitingSurfaceSize) {
                    outcome.awaitingSurfaceSize = true;
                    outcome.waitingSurface = swapchain.detachSurface();
                }
                if (swapchain.creationSurfaceLost) {
                    outcome.surfaceLost = true;
                }
                if (swapchain.creationFormatNotSupported) {
                    outcome.formatNotSupported = true;
                }
                swapchain.delete();
                return null;
            }
        } catch (RuntimeException | LinkageError error) {
            // Fail closed with the reasons intact: an exception that escaped here would take the argument summary
            // with it, and the summary is the only thing that makes the next attempt diagnosable.
            reasons.add("swapchain creation threw " + error.getClass().getSimpleName() + ": " + error.getMessage());
            if (swapchain.argumentSummary != null && !"not attempted".equals(swapchain.argumentSummary)) {
                reasons.add("arguments: " + swapchain.argumentSummary);
            }
            swapchain.delete();
            return null;
        }
        return swapchain;
    }

    public long swapchain() {
        return this.swapchain;
    }

    /** {@return the argument values of the last swapchain creation attempt}, for diagnostics */
    public String argumentSummary() {
        return this.argumentSummary;
    }

    public long surface() {
        return this.surface;
    }

    public String platform() {
        return this.platform;
    }

    public int format() {
        return this.format;
    }

    /** {@return the present mode's name}, so the contract line is readable without the numeric enum. */
    private static String presentModeName(int mode) {
        switch (mode) {
            case VK_PRESENT_MODE_IMMEDIATE_KHR: return "IMMEDIATE";
            case VK_PRESENT_MODE_MAILBOX_KHR: return "MAILBOX";
            case VK_PRESENT_MODE_FIFO_KHR: return "FIFO";
            case VK_PRESENT_MODE_FIFO_RELAXED_KHR: return "FIFO_RELAXED";
            default: return "mode" + mode;
        }
    }

    /** {@return whether this swapchain queues frames at the display's rate}, which is what VSync on means. */
    public boolean presentModeIsFifo() {
        return this.presentMode == VK_PRESENT_MODE_FIFO_KHR;
    }

    public int presentMode() {
        return this.presentMode;
    }

    public int imageCount() {
        return this.images.length;
    }

    public int width() {
        return this.width;
    }

    public int height() {
        return this.height;
    }

    /** {@return a one-line description of what the surface advertised and what was chosen} */
    public String describe() {
        return "swapchain: platform=" + this.platform + " format=" + this.format + " colourSpace="
                + this.colorSpace + " presentMode=" + this.presentMode + " images=" + this.images.length + " size="
                + this.width + "x" + this.height + " " + offeredVersusRequested()
                + " init=[" + describeImageInitialization() + "]";
    }

    /**
     * The {@code init=[...]} text: the creation-time declaration while no clear has run, then the running
     * aggregate built from the counters at display time (design section 3.8). A skipped generation keeps the
     * creation wording, which names why no clear could be recorded.
     */
    private String describeImageInitialization() {
        if (!this.imageInitializationWanted) {
            return this.imageInitialization;
        }
        boolean[] flags = this.imageInitialized;
        int total = flags == null ? this.images.length : flags.length;
        String text = "deferred per-image initialized=" + this.imagesInitializedCount + "/" + total
                + " failures=" + this.imageInitializationFailures;
        if (this.imageInitializationAnomalies > 0) {
            text += " anomalies=" + this.imageInitializationAnomalies;
        }
        return text;
    }

    /**
     * Acquires an image, clears it to {@code argb} through a transfer-to-present transition and presents it.
     * <p>
     * This is the present path in miniature: it proves the surface, the swapchain, the acquire/present semaphores
     * and the layout transition work on the real window. It is not the final frame path - the full-Vulkan stages
     * will render into these images instead of clearing them.
     *
     * @return a description of the outcome, or a diagnostic when the cycle could not complete
     */
    public String clearAndPresent(float red, float green, float blue, float alpha) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer index = stack.mallocInt(1);
            // One semaphore for the life of the swapchain, reused by every acquire: a semaphore waited by a present
            // must not be destroyed while that present is pending, and reusing it means the next acquire also orders
            // against the previous present.
            long acquire = acquireSemaphore(stack);
            if (acquire == VK_NULL_HANDLE) {
                return "present probe: could not create the acquire semaphore";
            }
            long renderFinished = VK_NULL_HANDLE;
            {
                // Named immediately before the call: the validation layer does not print the semaphore handle in
                // VUID-vkAcquireNextImageKHR-semaphore-01286, so printing the one this call hands over is the only way to
                // know which semaphore it objected to.
                System.out.println("facet acquire: probe uses semaphore=0x" + Long.toHexString(acquire));
                int result = acquireNextImage(acquire, index);
                // Fires whatever the acquire returned. Gating it on VK_SUCCESS made the injection depend on what a
                // headless swapchain happened to answer: it fired in one run and not in the next, and a run where it did
                // not fire looked like an acceptance of a path nothing had exercised. An injection meant to test the
                // rebuild has to be deterministic.
                if (FORCE_ACQUIRE_OUT_OF_DATE) {
                    recordOutOfDateInjection();
                    result = VK_ERROR_OUT_OF_DATE_KHR;
                }
                if (result == VK_ERROR_SURFACE_LOST_KHR) {
                    // Classified as in the frame path, so a probe that meets a dead surface still leaves the
                    // verdict the backend's recovery keys off (bughunt LANE-05 #5).
                    this.surfaceLost = true;
                }
                if (result != VK_SUCCESS && result != VK_SUBOPTIMAL_KHR) {
                    replaceAcquireSemaphore(stack, acquire);
                    return "present probe: vkAcquireNextImageKHR returned " + result;
                }
                // The probe's semaphore is owned like any other until its image comes back (see acquireSemaphore).
                facet$noteAcquireOwner(stack, acquire, index.get(0));
                long image = this.images[index.get(0)];
                // Item 515 (design section 3.3): the probe clears the image it presents, so the image is defined -
                // but the probe deliberately does not set the per-image initialization flag. The first real
                // presentImage of this image uses the initialization-variant blit once, whose extra clear is
                // redundant, not wrong, and keeps the flag's only writer in the present path.
                VkCommandBuffer commands = this.context.beginCommands();
                try {
                    transitionToTransferDst(stack, commands, image);
                    org.lwjgl.vulkan.VkClearColorValue color = org.lwjgl.vulkan.VkClearColorValue.calloc(stack);
                    color.float32(0, red);
                    color.float32(1, green);
                    color.float32(2, blue);
                    color.float32(3, alpha);
                    org.lwjgl.vulkan.VkImageSubresourceRange.Buffer range =
                            org.lwjgl.vulkan.VkImageSubresourceRange.calloc(1, stack);
                    range.get(0).aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
                    vkCmdClearColorImage(commands, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, color, range);
                    transitionToPresent(stack, commands, image);
                } finally {
                    // The wait/signal pair is the shape the frame present uses, because a submission that
                    // writes the acquired image has to wait for the acquire. The probe has no bridge: it
                    // presents a cleared image, so only the window-system acquire is waited and only its
                    // own render-finished semaphore is signalled.
                    this.context.submitWithSemaphores(commands, new long[] {acquire},
                            new long[] {renderFinishedFor(stack, index.get(0))});
                }
                VkPresentInfoKHR present = VkPresentInfoKHR.calloc(stack).sType$Default()
                        // No explicit waitSemaphoreCount here: unlike VkSubmitInfo, LWJGL's
                        // VkPresentInfoKHR.pWaitSemaphores does set the count (verified in the 3.4.1 bytecode).
                        .pWaitSemaphores(stack.longs(renderFinishedFor(stack, index.get(0))))
                        .swapchainCount(1)
                        .pSwapchains(stack.longs(this.swapchain))
                        .pImageIndices(index);
                int presented = this.context.queueAccess().present(this.context.queue(), present);
                if (presented == VK_SUBOPTIMAL_KHR || presented == VK_ERROR_OUT_OF_DATE_KHR) {
                    // Classified as in the frame paths (BH16-2): the probe used to name only the
                    // two losses, so an out-of-date verdict left no rebuild request behind and
                    // the swapchain entered normal service stale.
                    this.outOfDate = true;
                    if (presented == VK_ERROR_OUT_OF_DATE_KHR) {
                        facet$noteRebuildNeeded("the present probe reported the swapchain out of date");
                    }
                }
                if (presented == VK_ERROR_SURFACE_LOST_KHR) {
                    this.surfaceLost = true;
                }
                if (presented == VK_ERROR_DEVICE_LOST) {
                    // Classified like the frame paths' losses (DP-17): through the context's funnel.
                    facet$notePresentDeviceLost("the present probe");
                }
                if (presentWaitSemaphoreStranded(presented)) {
                    // BH16-2: no verdict above owns this error, so no rebuild is coming to
                    // destroy the pool - replace the semaphore this present waited on and never
                    // consumed.
                    replaceRenderFinishedSemaphore(stack, renderFinishedFor(stack, index.get(0)));
                }
                if (presented != VK_SUCCESS && presented != VK_SUBOPTIMAL_KHR) {
                    return "present probe: vkQueuePresentKHR returned " + presented;
                }
                return "present probe: cleared and presented image " + index.get(0) + " (" + presented + ")";
            }
        }
    }

    /**
     * Blits a Vulkan image into the swapchain and presents it - the mechanism that will replace Minecraft's
     * {@code Framebuffer.func_178038_a} shader blit.
     * <p>
     * That method was identified by capturing its stack: it is the game framebuffer's composite onto the screen,
     * implemented as a shader program over a full-screen quad with white vertices and uv 0..1, which is exactly the
     * batch the immediate path used to take and flatten the picture with. Presenting the shared colour image is what
     * replaces it.
     * <p>
     * The synchronisation follows the verified clear-and-present probe, which the validation layer accepts: the image is
     * acquired with the reusable semaphore and the presentation waits on it, so presentation is ordered after the
     * acquire. Wired to the frame path only when the backend asks for it, so this can be measured before it is trusted
     * with the frame.
     */
    public String presentImage(long sourceImage, int sourceLayout, int width, int height) {
        return presentImage(sourceImage, sourceLayout, width, height, VK_NULL_HANDLE, VK_NULL_HANDLE);
    }

    /**
     * Presents an image that the GL-to-Vulkan bridge wrote, honouring the bridge's contract as well as the swapchain's.
     * <p>
     * The caller may name one extra semaphore for the present submission to wait (the bridge's content-ready
     * signal) and one for it to signal (the bridge's done signal); the same submission satisfies both
     * contracts: it waits the acquire and the bridge wait, and signals its own render-finished semaphore and
     * the bridge's done semaphore. Callers with no bridge pass null handles, which the submission compacts
     * away. (The frame target's own wait/done pair is gone - Stage 2 submit unification - so nothing here
     * asks the target for a semaphore any more.)
     */
    public String presentImage(long sourceImage, int sourceLayout, int width, int height, long bridgeWaitSemaphore,
            long bridgeDoneSemaphore) {
        return presentImage(sourceImage, sourceLayout, width, height, bridgeWaitSemaphore, bridgeDoneSemaphore,
                sourceLayout);
    }

    /**
     * Presents an image and hands it back in {@code sourceLayoutAfter}.
     * <p>
     * The audit's B asks for the source to be returned in the layout its owner expects: the frame target keeps using the
     * shared colour image as a colour attachment, so leaving it in the transfer layout would force the next frame to
     * guess. The layout it goes back to is passed in rather than assumed here.
     */
    public String presentImage(long sourceImage, int sourceLayout, int width, int height, long bridgeWaitSemaphore,
            long bridgeDoneSemaphore, int sourceLayoutAfter) {
        // The present path is the largest bucket of the frame that our brackets do not cover (the interval p50 is
        // 40.69 ms against a 19.2 ms renderer bracket on the candidate leg), so it is timed here, per present, and
        // folded into the FACET_PRESENT line the backend already prints. Bounded: four counters.
        long presentStarted = System.nanoTime();
        String presentResult = facet$presentImage(sourceImage, sourceLayout, width, height, bridgeWaitSemaphore,
                bridgeDoneSemaphore, sourceLayoutAfter);
        long presentSpent = System.nanoTime() - presentStarted;
        facet$notePresentTime(presentSpent);
        presentWholeNanos += presentSpent;
        return presentResult;
    }

    /**
     * The loading screen's present (its only caller is {@link LoadingScreenSurface}): the same scaled blit
     * as {@link #presentImage} - the pre-recorded blit stretches the source image over the whole swapchain
     * extent ({@link #presentBlitDestinationOffsets}), never a 1:1 lower-left-anchored copy - plus the one
     * check the game path deliberately throttles, run unthrottled here.
     * <p>
     * Inside {@code facet$presentImage} the surface-extent check runs once every eight presents and at
     * most once per 100 ms: right for a path that presents hundreds of times a second, wrong for the
     * splash, which presents about ten times a second while the window is still settling into its real
     * size (the settings-file fullscreen is applied only at the end of {@code Minecraft.init()}, and a
     * tiling compositor can hand the window a different size than the one the first swapchain was built
     * from). A stale extent there lasted up to eight splash presents, and the frame shown in the meantime
     * was the older, differently-sized picture, its overflow clipped at the window's edge - the reported
     * launch whose Mojang logo, progress text and memory bar ran off the right edge of a tiled (sway)
     * window. So after the present this entry asks the surface for its live extent on every loading
     * present (one capabilities query, the price the game path declined to pay per frame) and a
     * difference raises the sticky rebuild verdict, so the caller's next ensure rebuilds the swapchain
     * and the very next splash frame is laid out at - and blitted over - the window's real extent. This
     * runs on every loading present, not just the first: the second reported photo shows the resize
     * arriving mid-load (at the CCL ModelLoading step) with the picture still clipped afterwards, so a
     * one-shot extent fix at the first present would not have closed the report. The game frame's
     * present keeps the throttled check; its semantics are unchanged.
     */
    public String presentLoadingImage(long sourceImage, int sourceLayout, int width, int height) {
        String presentResult = presentImage(sourceImage, sourceLayout, width, height);
        facet$noteLoadingExtentDrift();
        return presentResult;
    }

    /**
     * Raises the sticky rebuild verdict when the surface's live extent has moved away from this
     * swapchain's, for the loading present's unthrottled check. The fresh extent is decided by the same
     * pure decision creation uses ({@link SwapchainCreateArguments#extentOf}, fed the cached window
     * framebuffer size), so "what a fresh swapchain would get" cannot disagree here with what creation
     * would build. A failed query or an unusable answer records nothing: the throttled in-present check
     * and the caller's ensure remain the fallback, exactly as when this entry did not exist.
     */
    boolean loadingExtentDrifted() {
        releasePreviousWhenReplaced();
        facet$noteLoadingExtentDrift();
        return this.rebuildNeeded || this.surfaceLost;
    }

    void noteLoadingRebuildNeeded() {
        this.outOfDate = true;
        facet$noteRebuildNeeded("the loading screen's present reported the swapchain out of date");
    }

    long[] loadingImages() {
        return this.images.clone();
    }

    private void facet$noteLoadingExtentDrift() {
        if (this.swapchain == VK_NULL_HANDLE) {
            return;
        }
        int[] fresh = liveSurfaceExtent();
        if (loadingDrawableDrift(fresh)) {
            this.outOfDate = true;
            this.acquireOutOfDate++;
            facet$noteRebuildNeeded("the loading present found the surface extent changed to "
                    + fresh[0] + "x" + fresh[1] + " (drawable candidate in "
                    + "SwapchainCreateArguments.loadingExtentDrift)");
        }
    }

    /**
     * The composed drift decision for the loading present: the capabilities candidate (already in
     * {@code fresh}, via {@link #liveSurfaceExtent}) plus the drawable candidate, decided by the
     * pure composition {@link SwapchainCreateArguments#loadingExtentDrift}. The drawable vote is
     * what closes the item 5 remainder: {@code extentOf} discards the drawable whenever
     * {@code currentExtent} is concrete, so a WSI that keeps reporting the creation-time extent
     * makes the fresh check compare the swapchain against itself. A failed query casts no vote.
     */
    private boolean loadingDrawableDrift(int[] fresh) {
        if (loadingExtentDiffers(fresh[0], fresh[1], this.width, this.height)) {
            return true;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            SwapchainCreateArguments.Surface offer = surfaceOffer(stack);
            if (offer == null) {
                return false;
            }
            int[] drawable = CopyReadSide.cachedWindowFramebufferSize();
            return SwapchainCreateArguments.loadingExtentDrift(offer, drawable[0], drawable[1],
                    this.width, this.height);
        }
    }

    /**
     * {@return whether a live surface extent disagrees with the swapchain's}: only a usable (positive)
     * fresh extent can disagree - a zero or negative answer is a query failure or a minimised window,
     * neither of which is a resize.
     */
    static boolean loadingExtentDiffers(int freshWidth, int freshHeight, int swapchainWidth,
            int swapchainHeight) {
        return freshWidth > 0 && freshHeight > 0
                && (freshWidth != swapchainWidth || freshHeight != swapchainHeight);
    }

    /** {@return the extent a fresh swapchain would be given right now, or {0, 0} when it cannot be asked}. */
    private int[] liveSurfaceExtent() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            SwapchainCreateArguments.Surface offer = surfaceOffer(stack);
            if (offer == null) {
                return new int[] {0, 0};
            }
            int[] drawable = CopyReadSide.cachedWindowFramebufferSize();
            int[] extent = SwapchainCreateArguments.extentOf(offer, drawable[0], drawable[1]);
            return new int[] {extent[0], extent[1]};
        }
    }

    private long presentCalls;
    private long presentNanos;
    private long presentWorstNanos;
    /**
     * The present blit, recorded once per (swapchain image, source, size, layout) key instead of per frame.
     * <p>
     * The blit the present path emits is identical every present - same source image, same source layouts, same
     * four transition calls and the same 1:1 flip region; only the destination swapchain image index varies, and
     * that is exactly what the array dimension covers. Recording it once at first use (and re-recording when the
     * key changes - a new frame target, a resize, a layout change) removes the per-frame command-pool alloc,
     * {@code vkBeginCommandBuffer}, two barrier struct fills, a blit struct fill and {@code vkEndCommandBuffer},
     * and it removes the deferred-submit bookkeeping the per-frame buffer needed, because a pre-recorded buffer
     * carries {@code SIMULTANEOUS_USE} and is never freed until the pool dies.
     */
    private long presentBlitPool = VK_NULL_HANDLE;
    private long[] preRecordedBlits = new long[0];
    /**
     * The initialization variant of each pre-recorded blit (item 515, design B2): the same recording with an
     * opaque-black clear of the destination inserted after its transition to TRANSFER_DST and before the
     * blit, so an image's first present defines its content inside the present submission itself instead of
     * in a separate one-shot submit. Sized like {@link #preRecordedBlits} and recorded in the same pool;
     * empty in a skipped generation, which records no variants. Dropped together with the normal set by
     * {@link #discardPreRecorded()}.
     */
    private long[] preRecordedInitBlits = new long[0];
    /**
     * The alpha-only masked draw the composed present fills the presented image's alpha with after
     * its blit (issue #1178), created on first use. See {@link #recordPresentBlit}.
     */
    private MaskedClearDraw presentAlphaFillDraw;
    private long preRecordedSourceImage = VK_NULL_HANDLE;
    private int preRecordedSourceLayout = -1;
    private int preRecordedSourceLayoutAfter = -1;
    private int preRecordedWidth = -1;
    private int preRecordedHeight = -1;
    private long preRecordedSwapchain = VK_NULL_HANDLE;
    private long preRecordedBlitPresents;
    private long preRecordedBlitRecords;

    /** {@return the present path's own cost}, so the outside-the-bracket time has a number rather than a guess. */
    public String presentTimingSummary() {
        return "presentCalls=" + this.presentCalls + " presentMillis=" + (this.presentNanos / 1000000L)
                + " presentWorstMillis=" + (this.presentWorstNanos / 1000000L)
                + " presentPerCallMicros=" + (this.presentCalls == 0 ? 0 : this.presentNanos / this.presentCalls / 1000L)
                + " preRecordedBlitPresents=" + this.preRecordedBlitPresents
                + " preRecordedBlitRecords=" + this.preRecordedBlitRecords
                + " transitionBatchedJoins=" + this.transitionBatchedJoins
                + " transitionSoloFlushes=" + this.transitionSoloFlushes
                + " foldedPresentTransitions=" + this.foldedPresentTransitions
                + " preRecordedTransitionPresents=" + this.preRecordedTransitionPresents
                + " abandonedAcquisitions=" + this.abandonedAcquisitions
                + " renderFinishedReplacements=" + this.renderFinishedReplacements
                + " " + this.context.facet$asyncPresentTimingSummary();
    }

    private void facet$notePresentTime(long nanos) {
        this.presentCalls++;
        this.presentNanos += nanos;
        if (nanos > this.presentWorstNanos) {
            this.presentWorstNanos = nanos;
        }
        // Opt-in periodic line (PeriodicLog, default off): one line every 300 presents, so the
        // outside-the-bracket split has an artifact when asked for. Counters accumulate either way.
        if (this.presentCalls % 300 == 0 && PeriodicLog.enabled()) {
            System.out.println("[Facet] FACET_PRESENT_TIMING " + presentTimingSummary()
                    + " " + presentStageSummary());
        }
    }

    private String facet$presentImage(long sourceImage, int sourceLayout, int width, int height,
            long bridgeWaitSemaphore, long bridgeDoneSemaphore, int sourceLayoutAfter) {
        // Reset per present, so a caller reading them after a failure cannot see the previous present's verdict.
        this.lastPresentSubmitDone = false;
        this.lastPresentSucceeded = false;
        // Reset rather than accumulated (audit S18): this describes the present that is about to happen. Left set, a single
        // out-of-date acquire would keep the caller rebuilding the swapchain for the rest of the session.
        this.outOfDate = false;
        // Consume any non-success verdicts reported asynchronously by the submit/present worker for THIS
        // swapchain generation; verdicts from an already-retired generation are discarded cleanly.
        facet$consumeAsyncPresentVerdicts();
        if (this.swapchain == VK_NULL_HANDLE || sourceImage == VK_NULL_HANDLE) {
            return "present image: no swapchain or no source image";
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer index = stack.mallocInt(1);
            long acquire;
            long renderFinished;
            if (FRESH_SEMAPHORES) {
                // Experiment: a new pair per present, never reused, so that "the acquire semaphore is reused before its
                // presentation retires" either shows up as zero messages or is eliminated. Written one handle per
                // mallocLong(1), the idiom the pool creation already uses: the LongBuffer-with-position shape made
                // javac itself fail under this module's -source 8.
                org.lwjgl.vulkan.VkSemaphoreCreateInfo semaphoreInfo =
                        org.lwjgl.vulkan.VkSemaphoreCreateInfo.calloc(stack).sType$Default();
                LongBuffer one = stack.mallocLong(1);
                if (vkCreateSemaphore(this.context.device(), semaphoreInfo, null, one) != VK_SUCCESS) {
                    return "present image: could not create the acquire semaphore";
                }
                acquire = one.get(0);
                // The diagnostic uses brand-new semaphore pairs instead of the normal fixed pool.
                // Both handles must be retained for delete(), including a partial first-only pair.
                // Otherwise every present (and a failure on the second allocation) leaks Vulkan handles.
                this.freshSemaphorePool.add(Long.valueOf(acquire));
                if (vkCreateSemaphore(this.context.device(), semaphoreInfo, null, one) != VK_SUCCESS) {
                    return "present image: could not create the render-finished semaphore";
                }
                renderFinished = one.get(0);
                this.freshSemaphorePool.add(Long.valueOf(renderFinished));
            } else {
                acquire = acquireSemaphore(stack);
                if (acquire == VK_NULL_HANDLE) {
                    return "present image: could not create the acquire semaphore";
                }
                // Chosen after the acquire, from the image it returned: a cursor can hand out a semaphore whose last
                // presentation has not retired, while the image index cannot - the presentation engine only returns an
                // image once its previous presentation is done, which is exactly the guarantee this needs.
                renderFinished = VK_NULL_HANDLE;
            }
            // A window resize that the driver never reports as OUT_OF_DATE leaves this swapchain stale, and the frame
            // it presents then disagrees with the window (measured: a 1280x720 image out of a 1024x640 window). Ask
            // the surface for its size and mark the swapchain out of date; the caller's existing rebuild handles it.
            // The query is not free (0.13 ms a present when measured), and a resize is a user gesture that the next
            // few presents catch just as well, so it is asked once every CAPS_CHECK_INTERVAL presents: a stale frame
            // that lasts a handful of presents is the worst case, against a fifth of a millisecond paid every frame.
            // Time-bounded as well: at several hundred presents a second, every eighth present was still ~16 us a
            // frame, while a resize the framebuffer size does not announce only needs catching within a blink.
            boolean checkCaps = false;
            if (this.capsCheckCountdown <= 0) {
                long capsNow = System.nanoTime();
                if (capsNow - this.capsCheckedNanos >= CAPS_CHECK_MIN_NANOS) {
                    checkCaps = true;
                    this.capsCheckCountdown = CAPS_CHECK_INTERVAL;
                    this.capsCheckedNanos = capsNow;
                }
            }
            this.capsCheckCountdown--;
            if (checkCaps) try (org.lwjgl.system.MemoryStack capStack = org.lwjgl.system.MemoryStack.stackPush()) {
                long capsStartedNanos = System.nanoTime();
                org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR current =
                        org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR.calloc(capStack);
                int capsResult = vkGetPhysicalDeviceSurfaceCapabilitiesKHR(this.context.physicalDevice(),
                        this.surface, current);
                presentCapsNanos += System.nanoTime() - capsStartedNanos;
                if (capsResult == VK_SUCCESS) {
                    int currentWidth = current.currentExtent().width();
                    int currentHeight = current.currentExtent().height();
                    if (currentWidth > 0 && currentHeight > 0
                            && (currentWidth != this.width || currentHeight != this.height)) {
                        this.outOfDate = true;
                        this.acquireOutOfDate++;
                        facet$noteRebuildNeeded("the surface extent changed to " + currentWidth + "x"
                                + currentHeight);
                    }
                }
            }
            long acquireStartedNanos = System.nanoTime();
            int result = acquireNextImage(acquire, index);
            presentAcquireNanos += System.nanoTime() - acquireStartedNanos;
            if (result == VK_SUBOPTIMAL_KHR || result == VK_ERROR_OUT_OF_DATE_KHR) {
                if (result == VK_ERROR_OUT_OF_DATE_KHR) {
                    // The image the acquire handed back cannot be used, so nothing is submitted and nothing is
                    // presented (audit S18). The caller sees the failure, and the sticky rebuild request makes the
                    // next ensureSwapchain drop and rebuild this swapchain (bughunt LANE-05 #1: the outOfDate flag
                    // alone had no production reader, so this return used to be the end of the recovery).
                    this.outOfDate = true;
                    this.acquireOutOfDate++;
                    facet$noteRebuildNeeded("the acquire reported the swapchain out of date");
                    return "present image: the swapchain is out of date at acquire";
                }
                // The frame can still be presented, but the swapchain no longer matches the surface. Only the
                // verdict is recorded: a rebuild keys off the extent and present-mode checks, which catch the
                // persistent causes, rather than off suboptimality itself (see rebuildNeeded).
                this.outOfDate = true;
            }
            if (FORCE_OUT_OF_DATE && !this.forcedOutOfDate) {
                // Test-only: the branch that rebuilds the swapchain cannot be reached on this harness, because the
                // window never changes size and neither driver reports sub-optimal here. Injecting the trigger shows
                // the mechanism - the same rebuild request a real out-of-date verdict sets, consumed by the lazy
                // ensureSwapchain() - rather than only compiling it.
                this.forcedOutOfDate = true;
                this.outOfDate = true;
                facet$noteRebuildNeeded("the forced out-of-date injection");
                recordOutOfDateInjection();
            }
            if (result == VK_ERROR_SURFACE_LOST_KHR) {
                // The surface is gone, not merely stale: no swapchain-only rebuild recovers it, so the verdict is
                // classified on its own flag and the backend recreates the surface with the swapchain (bughunt
                // LANE-05 #5). The semaphore is replaced as for any failed acquire - it may be left signaled.
                this.surfaceLost = true;
                replaceAcquireSemaphore(stack, acquire);
                return "present image: the surface was lost at acquire (VK_ERROR_SURFACE_LOST_KHR)";
            }
            if (result == VK_ERROR_DEVICE_LOST) {
                // The device itself is gone, not the surface (DP-17): classified through the context's
                // loss funnel instead of the generic failure return below, which recorded it nowhere.
                // The semaphore is replaced as for any failed acquire - it may be left signaled.
                facet$notePresentDeviceLost("the composed present's acquire");
                replaceAcquireSemaphore(stack, acquire);
                return "present image: the device was lost at acquire (VK_ERROR_DEVICE_LOST)";
            }
            if (result != VK_SUCCESS && result != VK_SUBOPTIMAL_KHR) {
                replaceAcquireSemaphore(stack, acquire);
                return "present image: vkAcquireNextImageKHR returned " + result;
            }
            long image = this.images[index.get(0)];
            // #1494: settle a pending black audit against this image now, while it is acquired
            // and still holds the content it presented (see facet$settleBlackAuditsOnAcquire).
            // The settle readback waits this acquire itself when it fires; if it consumed the
            // wait, every later wait on the same signal in this call is dropped (the flag).
            boolean[] settleConsumedAcquire = new boolean[1];
            facet$settleBlackAuditsOnAcquire(image, index.get(0),
                    this.imageInitialized != null && index.get(0) >= 0
                            && index.get(0) < this.imageInitialized.length
                            && this.imageInitialized[index.get(0)]
                            ? VK_IMAGE_LAYOUT_PRESENT_SRC_KHR : VK_IMAGE_LAYOUT_UNDEFINED,
                    null, acquire, settleConsumedAcquire);
            facet$noteAcquireOwner(stack, acquire, index.get(0));
            if (renderFinished == VK_NULL_HANDLE) {
                renderFinished = renderFinishedFor(stack, index.get(0));
                if (renderFinished == VK_NULL_HANDLE) {
                    abandonAcquiredImage("render-finished allocation failed after a successful acquire");
                    return "present image: could not create the render-finished semaphore";
                }
            }
            // Item 515 (design B2): the acquired image is given its defined content inside the recorded
            // present submission itself - an uninitialized image is presented through the initialization
            // variant of the pre-recorded blit (an opaque-black clear of the destination before the blit),
            // so no separate submission ever touches the image outside the present's own semaphore contract.
            // B1's separate one-shot clear at this point did exactly that and drew the acquire-semaphore
            // variant of UNASSIGNED-non-acquired-swapchain-image-used once per image (leg d515-b1), which is
            // the switch trigger design section 6.6 named. The variant is chosen below, where the recorded
            // buffer is picked; the flag is set when that submission succeeds. A bare present submits no
            // buffer at all, so it cannot initialize: it
            // refuses an image that is not initialized yet instead of presenting undefined content
            // (guarantee (a)). An initialized image's bare present is unchanged.
            if (PRESENT_NO_RECORD) {
                boolean[] initFlags = this.imageInitialized;
                boolean initialized = !this.imageInitializationWanted
                        || (initFlags != null && index.get(0) >= 0 && index.get(0) < initFlags.length
                                && initFlags[index.get(0)]);
                if (!initialized) {
                    // The refusal must retire the acquisition like every other post-acquire failure does: core
                    // Vulkan cannot hand an acquired image back, so returning without abandoning it leaked the
                    // image for the swapchain's whole life, and a refusal per image ended in an acquire that
                    // blocked forever (bughunt LANE-05 #6).
                    abandonAcquiredImage("the no-record present refused an uninitialized image");
                    return "present image (no record): refused image " + index.get(0)
                            + " because it has not been initialized yet and a bare present cannot define"
                            + " its content (initialization happens only inside a recorded present blit)";
                }
                // Bisection switch: present the acquired image without touching it or recording anything. If the
                // validation messages disappear, they come from the command recording (the layout transitions and the
                // blit); if they stay, they come from the acquire/present semaphore usage itself.
                VkPresentInfoKHR bare = VkPresentInfoKHR.calloc(stack).sType$Default()
                        .swapchainCount(1)
                        .pSwapchains(stack.longs(this.swapchain))
                        .pImageIndices(index);
                if (!settleConsumedAcquire[0]) {
                    bare.pWaitSemaphores(stack.longs(acquire));
                }
                int bareResult = this.context.queueAccess().present(this.context.queue(), bare);
                this.lastPresentedImageIndex = index.get(0);
                return "present image (no record): presented image " + index.get(0) + " (" + bareResult + ")";
            }
            boolean initVariant = initializationNeeded(this.imageInitialized, this.imageInitializationWanted,
                    index.get(0));
            long recorded = preRecordedPresentBlit(index.get(0), sourceImage, sourceLayout,
                    sourceLayoutAfter, width, height, initVariant);
            if (recorded == VK_NULL_HANDLE) {
                if (initVariant) {
                    recordImageInitializationFailure(index.get(0),
                            "the initialization-variant blit command buffer could not be recorded");
                }
                if ("retire".equals(presentStageDisposition(true, false, false))) {
                    abandonAcquiredImage("the blit command buffer could not be recorded after a successful acquire");
                }
                return "present image: could not record the blit command buffer";
            }
            // The pre-recorded buffer goes to the queue directly, on this thread - no vkEndCommandBuffer
            // (recording closed at build time) and no fence or deferred reclaim (the buffer lives for the
            // pool's life, so there is nothing to retire). The semaphore contract is the one the deferred
            // path satisfied: waits on the acquire and the bridge, signals renderFinished and the bridge's
            // done semaphore the caller named.
            boolean syncDiagnosticsDue = FLICKER_SAMPLE || PRESENT_READBACK
                    || !this.pendingDumpPaths.isEmpty() || this.presentTraces < 3;
            long submitStartedNanos = System.nanoTime();
            if (!FRESH_SEMAPHORES && !syncDiagnosticsDue
                    && !settleConsumedAcquire[0]
                    && bridgeWaitSemaphore == VK_NULL_HANDLE
                    && bridgeDoneSemaphore == VK_NULL_HANDLE
                    && this.context.facet$canAsyncComposedPresent()) {
                long fence = prepareAcquireWaitFence(stack, acquire);
                if (fence == -1L) {
                    if ("retire".equals(presentStageDisposition(true, false, false))) {
                        abandonAcquiredImage("acquire wait fence preparation failed before async composed present");
                    }
                    return "present image: could not prepare the acquire wait fence";
                }
                if (initVariant) {
                    markImageInitialized(index.get(0));
                }
                this.lastPresentedImageIndex = index.get(0);
                this.context.facet$enqueueAsyncComposedPresent(this.swapchain, recorded,
                        index.get(0), acquire, renderFinished, fence);
                presentSubmitNanos += System.nanoTime() - submitStartedNanos;
                presentStageCalls++;
                this.lastPresentSubmitDone = true;
                this.lastPresentSucceeded = true;
                return formatBlitPresentResult(width, height, index.get(0), VK_SUCCESS);
            }
            this.presentWaitSemaphores[0] = settleConsumedAcquire[0] ? VK_NULL_HANDLE : acquire;
            this.presentWaitSemaphores[1] = bridgeWaitSemaphore;
            this.presentSignalSemaphores[0] = renderFinished;
            this.presentSignalSemaphores[1] = bridgeDoneSemaphore;
            String submitError = submitPreRecorded(stack, recorded,
                    this.presentWaitSemaphores,
                    this.presentSignalSemaphores);
            presentSubmitNanos += System.nanoTime() - submitStartedNanos;
            if (submitError != null) {
                if (initVariant) {
                    recordImageInitializationFailure(index.get(0),
                            "the initialization-variant submission failed: " + submitError);
                }
                if ("retire".equals(presentStageDisposition(true, true, false))) {
                    abandonAcquiredImage("the present submission failed after a successful acquire");
                }
                return submitError;
            }
            if (initVariant) {
                // Design section 3.6: on the synchronous path the flag's confirmation point is
                // submitPreRecorded's success - the variant's clear is part of that submission, so the image
                // is defined from here on and later presents use the normal buffer.
                markImageInitialized(index.get(0));
            }
            this.lastPresentSubmitDone = true;
            this.lastPresentSucceeded = false;
            VkPresentInfoKHR present = VkPresentInfoKHR.calloc(stack).sType$Default()
                    .pWaitSemaphores(stack.longs(renderFinished))
                    .swapchainCount(1)
                    .pSwapchains(stack.longs(this.swapchain))
                    .pImageIndices(index);
            // #1494 K3: the composed path never folds a present signal; say so on its audit lines.
            if (Discrim1494PresentProbe.enabled()) {
                Discrim1494PresentProbe.noteFoldOutcome(false, -1);
            }
            facet$presentDiagnostics(image, index.get(0), acquire, renderFinished, "composed", sourceImage);
            long queueStartedNanos = System.nanoTime();
            int presented = this.context.queueAccess().present(this.context.queue(), present);
            this.lastPresentedImageIndex = index.get(0);
            presentQueueNanos += System.nanoTime() - queueStartedNanos;
            presentStageCalls++;
            if (presented == VK_SUBOPTIMAL_KHR || presented == VK_ERROR_OUT_OF_DATE_KHR) {
                this.outOfDate = true;
                if (presented == VK_ERROR_OUT_OF_DATE_KHR) {
                    facet$noteRebuildNeeded("the present reported the swapchain out of date");
                }
            }
            if (presented == VK_ERROR_SURFACE_LOST_KHR) {
                // Classified like the acquire-side loss (bughunt LANE-05 #5): the frame is gone either way, and
                // the backend recreates the surface with the swapchain instead of retrying on a dead handle.
                this.surfaceLost = true;
            }
            if (presented == VK_ERROR_DEVICE_LOST) {
                // The device itself is gone (DP-17): routed through the context's loss funnel, where
                // the generic failure return below left it unrecorded.
                facet$notePresentDeviceLost("the composed present");
            }
            if (presentWaitSemaphoreStranded(presented)) {
                // BH16-2: no verdict above owns this error, so no rebuild is coming to destroy
                // the pool - replace the semaphore this present waited on and never consumed,
                // before the next frame's submission signals it again.
                replaceRenderFinishedSemaphore(stack, renderFinished);
            }
            if (presented != VK_SUCCESS && presented != VK_SUBOPTIMAL_KHR) {
                return "present image: vkQueuePresentKHR returned " + presented;
            }
            this.lastPresentSucceeded = true;
            return formatBlitPresentResult(width, height, index.get(0), presented);
        }
    }

    /** L8 (PERF-SCOUT6 F-3): pre-built present success strings so steady-state presents allocate nothing. */
    private static final int CACHED_PRESENT_IMAGE_INDICES = 8;
    private static final String[] DIRECT_ASYNC_RESULT_STRINGS = buildDirectAsyncResultStrings();
    private static final String[] DIRECT_SUCCESS_RESULT_STRINGS = buildDirectSuccessResultStrings();
    private int cachedBlitResultWidth = -1;
    private int cachedBlitResultHeight = -1;
    private final String[] cachedBlitSuccessResults = new String[CACHED_PRESENT_IMAGE_INDICES];

    private static String[] buildDirectAsyncResultStrings() {
        String[] table = new String[CACHED_PRESENT_IMAGE_INDICES];
        for (int i = 0; i < table.length; i++) {
            table[i] = "present image: direct image " + i + " (async)";
        }
        return table;
    }

    private static String[] buildDirectSuccessResultStrings() {
        String[] table = new String[CACHED_PRESENT_IMAGE_INDICES];
        for (int i = 0; i < table.length; i++) {
            table[i] = "present image: direct image " + i + " (" + VK_SUCCESS + ")";
        }
        return table;
    }

    static String formatDirectAsyncResult(int imageIndex) {
        if (imageIndex >= 0 && imageIndex < CACHED_PRESENT_IMAGE_INDICES) {
            return DIRECT_ASYNC_RESULT_STRINGS[imageIndex];
        }
        return "present image: direct image " + imageIndex + " (async)";
    }

    static String formatDirectPresentResult(int imageIndex, int presented) {
        if (presented == VK_SUCCESS && imageIndex >= 0 && imageIndex < CACHED_PRESENT_IMAGE_INDICES) {
            return DIRECT_SUCCESS_RESULT_STRINGS[imageIndex];
        }
        return "present image: direct image " + imageIndex + " (" + presented + ")";
    }

    String formatBlitPresentResult(int width, int height, int imageIndex, int presented) {
        if (presented == VK_SUCCESS && imageIndex >= 0 && imageIndex < CACHED_PRESENT_IMAGE_INDICES) {
            if (this.cachedBlitResultWidth != width || this.cachedBlitResultHeight != height) {
                java.util.Arrays.fill(this.cachedBlitSuccessResults, null);
                this.cachedBlitResultWidth = width;
                this.cachedBlitResultHeight = height;
            }
            String cached = this.cachedBlitSuccessResults[imageIndex];
            if (cached == null) {
                cached = "present image: blitted " + width + "x" + height + " onto image " + imageIndex
                        + " (" + VK_SUCCESS + ")";
                this.cachedBlitSuccessResults[imageIndex] = cached;
            }
            return cached;
        }
        return "present image: blitted " + width + "x" + height + " onto image " + imageIndex + " (" + presented + ")";
    }

    /**
     * The direct present's pre-recorded final transitions, one per (swapchain image, resting layout): the
     * frame rendered into the borrowed image itself, so all that is left at present time is the single
     * barrier that takes the image from the layout the frame left it in to
     * {@code VK_IMAGE_LAYOUT_PRESENT_SRC_KHR}. Recorded once per swapchain generation in their own pool
     * and dropped with the blit set by {@link #discardPreRecorded()}.
     */
    private long presentTransitionPool = VK_NULL_HANDLE;
    private long[] preRecordedPresentTransitions = new long[0];
    /**
     * The {@link VkCommandBuffer} wrappers for {@link #preRecordedPresentTransitions}, cached at record
     * time (S5-D1): the deferred-submit ledger names buffers by wrapper, and wrapping per present
     * would allocate on the frame's hottest path.
     */
    private VkCommandBuffer[] preRecordedPresentTransitionBuffers = new VkCommandBuffer[0];
    private long preRecordedTransitionSwapchain = VK_NULL_HANDLE;
    private long preRecordedTransitionPresents;
    /** S5-D1 census: direct presents whose transition entry joined a batch that already held entries. */
    private long transitionBatchedJoins;
    /** S5-D1 census: direct presents whose transition entry flushed as its batch's only entry. */
    private long transitionSoloFlushes;

    /** {@return the transition slot for a resting layout}, or -1 for a layout no frame rests in. */
    private static int facet$presentTransitionSlot(int fromLayout) {
        if (fromLayout == VK_IMAGE_LAYOUT_UNDEFINED) {
            return 0;
        }
        if (fromLayout == VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL) {
            return 1;
        }
        if (fromLayout == VK_IMAGE_LAYOUT_PRESENT_SRC_KHR) {
            return 2;
        }
        return -1;
    }

    /**
     * {@return the pre-recorded final transition for {@code imageIndex} out of {@code fromLayout}}, or
     * {@code VK_NULL_HANDLE} when the layout has no transition or the recording failed. The whole set is
     * recorded at first use, keyed by the swapchain handle like the blit set.
     */
    private long preRecordedPresentTransition(int imageIndex, int fromLayout) {
        int slot = facet$presentTransitionSlot(fromLayout);
        if (slot < 0 || imageIndex < 0 || imageIndex >= this.images.length) {
            return VK_NULL_HANDLE;
        }
        if (this.preRecordedTransitionSwapchain == this.swapchain
                && this.preRecordedPresentTransitions.length == this.images.length * 3) {
            long recorded = this.preRecordedPresentTransitions[imageIndex * 3 + slot];
            if (recorded != VK_NULL_HANDLE) {
                this.preRecordedTransitionPresents++;
                return recorded;
            }
        }
        discardPreRecordedTransitions();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkCommandPoolCreateInfo poolInfo =
                    org.lwjgl.vulkan.VkCommandPoolCreateInfo.calloc(stack).sType$Default()
                            .queueFamilyIndex(this.context.queueFamilyIndex());
            LongBuffer poolOut = stack.mallocLong(1);
            if (vkCreateCommandPool(this.context.device(), poolInfo, null, poolOut) != VK_SUCCESS) {
                return VK_NULL_HANDLE;
            }
            this.presentTransitionPool = poolOut.get(0);
            int bufferCount = this.images.length * 3;
            org.lwjgl.vulkan.VkCommandBufferAllocateInfo alloc =
                    org.lwjgl.vulkan.VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                            .commandPool(this.presentTransitionPool)
                            .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                            .commandBufferCount(bufferCount);
            PointerBuffer handles = stack.mallocPointer(bufferCount);
            if (vkAllocateCommandBuffers(this.context.device(), alloc, handles) != VK_SUCCESS) {
                return VK_NULL_HANDLE;
            }
            int[] layouts = {VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                    VK_IMAGE_LAYOUT_PRESENT_SRC_KHR};
            this.preRecordedPresentTransitions = new long[bufferCount];
            this.preRecordedPresentTransitionBuffers = new VkCommandBuffer[bufferCount];
            for (int i = 0; i < this.images.length; i++) {
                for (int s = 0; s < layouts.length; s++) {
                    long handle = handles.get(i * layouts.length + s);
                    if (!recordPresentTransition(stack, handle, this.images[i], layouts[s])) {
                        return VK_NULL_HANDLE;
                    }
                    this.preRecordedPresentTransitions[i * layouts.length + s] = handle;
                    this.preRecordedPresentTransitionBuffers[i * layouts.length + s] =
                            new VkCommandBuffer(handle, this.context.device());
                }
            }
            this.preRecordedTransitionSwapchain = this.swapchain;
            this.preRecordedTransitionPresents++;
            return this.preRecordedPresentTransitions[imageIndex * 3 + slot];
        }
    }

    /**
     * Records one final transition: {@code fromLayout -> VK_IMAGE_LAYOUT_PRESENT_SRC_KHR} on one swapchain
     * image. Out of the render layout ({@code COLOR_ATTACHMENT_OPTIMAL}, where the frame image rests) the
     * barrier flushes only the colour-attachment accesses a frame can leave pending in that layout, at the
     * attachment-output stage they complete in - in GENERAL the source stage had to be ALL_COMMANDS, because
     * any stage could have written there; out of UNDEFINED or PRESENT_SRC there
     * is nothing of ours to flush - the acquire semaphore the frame's submissions waited on is the ordering
     * fact for the presentation engine's side.
     *
     * @return whether the buffer was begun and ended successfully
     */
    private boolean recordPresentTransition(MemoryStack stack, long handle, long image, int fromLayout) {
        VkCommandBuffer commands = new VkCommandBuffer(handle, this.context.device());
        org.lwjgl.vulkan.VkCommandBufferBeginInfo begin =
                org.lwjgl.vulkan.VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                        .flags(VK_COMMAND_BUFFER_USAGE_SIMULTANEOUS_USE_BIT);
        if (vkBeginCommandBuffer(commands, begin) != VK_SUCCESS) {
            return false;
        }
        int srcAccess = 0;
        int srcStage = VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
        if (fromLayout == VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL) {
            srcAccess = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_COLOR_ATTACHMENT_READ_BIT;
            srcStage = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
        }
        VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
        barrier.get(0).sType$Default()
                .srcAccessMask(srcAccess)
                .dstAccessMask(0)
                .oldLayout(fromLayout)
                .newLayout(VK_IMAGE_LAYOUT_PRESENT_SRC_KHR)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .image(image);
        barrier.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
        BackendCallCounters.noteBarrier();
        vkCmdPipelineBarrier(commands, srcStage, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, null, null, barrier);
        return vkEndCommandBuffer(commands) == VK_SUCCESS;
    }

    /**
     * {@return the cached {@link VkCommandBuffer} wrapper for the transition
     * {@link #preRecordedPresentTransition} names}, or null when there is none. The handle lookup
     * drives the recording, so the two never disagree about whether a transition exists.
     */
    private VkCommandBuffer preRecordedPresentTransitionBuffer(int imageIndex, int fromLayout) {
        if (preRecordedPresentTransition(imageIndex, fromLayout) == VK_NULL_HANDLE) {
            return null;
        }
        int slot = facet$presentTransitionSlot(fromLayout);
        if (slot < 0 || imageIndex < 0
                || imageIndex * 3 + slot >= this.preRecordedPresentTransitionBuffers.length) {
            return null;
        }
        return this.preRecordedPresentTransitionBuffers[imageIndex * 3 + slot];
    }

    /**
     * Submits whatever the batched ledger still holds before a destroy-side drain (S5-D1, review
     * condition 1): since the frame boundary holds its flush for the present while a borrow is live,
     * a swapchain rebuild or teardown can be reached with frame entries - and the present's own
     * transition entry - still pending against this generation's images and transition pool.
     * {@code vkQueueWaitIdle} only waits for work already submitted, so without this flush the held
     * entries would be submitted after the destruction, against destroyed objects.
     * <p>
     * A failed flush does not change the outcome: it latches the context device-lost and quarantines
     * its entries (nothing stays pending), and the drain that follows reads that verdict and governs
     * whether destruction proceeds.
     */
    private void facet$flushBatchedBeforeDestroy() {
        try {
            this.context.facet$flushBatchedSubmits();
        } catch (RuntimeException flushFailure) {
            // The context latched the failure as device loss; the drain below is the authority on
            // whether the handles may be destroyed, exactly as for a drain that fails on its own.
        }
    }

    /** Drops the recorded transition set; the queue is drained first, as for the blit set. */
    private void discardPreRecordedTransitions() {
        this.preRecordedTransitionSwapchain = VK_NULL_HANDLE;
        this.preRecordedPresentTransitions = new long[0];
        this.preRecordedPresentTransitionBuffers = new VkCommandBuffer[0];
        facet$flushBatchedBeforeDestroy();
        if (this.presentTransitionPool != VK_NULL_HANDLE && drainForCleanup("present transition pool")) {
            vkDestroyCommandPool(this.context.device(), this.presentTransitionPool, null);
            this.presentTransitionPool = VK_NULL_HANDLE;
        }
    }

    /**
     * Presents the frame {@code target} rendered into a borrowed swapchain image - the direct present path
     * (design section 2.5; lanechat #8830 (3)(4)).
     * <p>
     * There is no copy left to make: the frame's passes attached the swapchain image itself, so the present
     * is the image's final layout transition (pre-recorded per image and resting layout), the shared
     * diagnostics while the image rests in {@code PRESENT_SRC}, and the lender's own
     * {@code vkQueuePresentKHR}. The borrow's acquire semaphore is waited by the frame's first submission
     * (see {@code FrameCoordinator}); when no submission consumed it - a frame that reached the queue
     * without touching the image - the transition submission waits it instead, so the transition never
     * races the presentation engine's release of the image. The async-presenter route is not taken here:
     * its hand-off presents by (swapchain, index) and cannot release the lender's borrow handle, so the
     * direct present is synchronous and its verdict is final when this returns.
     * <p>
     * {@link #presentImage} survives only for the loading screen's standalone texture present, whose
     * source is not a frame the target rendered.
     * <p>
     * Shape debt D1 (designer audit 2026-11-25, section 1 Stage 1) is resolved by the S5-D1 slice:
     * the final transition no longer submits as its own {@code vkQueueSubmit}. The pre-recorded
     * transition buffer joins the frame's batched deferred ledger as an external entry (see
     * {@code VulkanContext.facet$submitDeferredExternal}) and the flush below is the frame's one
     * submission; the frame boundary holds its own flush for this present while a borrow is live, so
     * the transition and the frame's entries arrive together. The plan's render-pass finalLayout
     * variant was not adopted: the layout ledger, not a render pass, is the resting-layout authority
     * here, and the last writer of a frame is not knowable at record time (D1 design section 2).
     * {@link #submitPreRecorded} survives for the blit present, which is outside D1's scope.
     */
    public String presentDirect(FrameImageTarget target) {
        long presentStarted = System.nanoTime();
        String presentResult = facet$presentDirect(target);
        long presentSpent = System.nanoTime() - presentStarted;
        facet$notePresentTime(presentSpent);
        presentWholeNanos += presentSpent;
        return presentResult;
    }

    private String facet$presentDirect(FrameImageTarget target) {
        // Reset per present, as in facet$presentImage: a caller reading them after a failure must not see
        // the previous present's verdict.
        this.lastPresentSubmitDone = false;
        this.lastPresentSucceeded = false;
        this.outOfDate = false;
        // Consume any non-success verdicts reported asynchronously by the submit/present worker for THIS
        // swapchain generation; verdicts from an already-retired generation are discarded cleanly.
        facet$consumeAsyncPresentVerdicts();
        if (this.swapchain == VK_NULL_HANDLE || target == null) {
            return "present image: no swapchain or no frame target for the direct present";
        }
        PresentEngine.BorrowedImage borrowed = target.borrowedPresentImage();
        if (borrowed == null) {
            return "present image: the frame holds no borrowed swapchain image (it rendered into the owned"
                    + " image, which the direct path does not present)";
        }
        if (!borrowed.isValid()) {
            target.releasePresentBorrow();
            return "present image: the borrowed swapchain image's generation was retired before the present"
                    + " (the frame is dropped; the next frame borrows from the live generation)";
        }
        int imageIndex = borrowed.index();
        long image = borrowed.image();
        if (imageIndex < 0 || imageIndex >= this.images.length || this.images[imageIndex] != image) {
            target.releasePresentBorrow();
            return "present image: the borrowed image does not belong to this swapchain (the frame is"
                    + " dropped)";
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long renderFinished = renderFinishedFor(stack, imageIndex);
            if (renderFinished == VK_NULL_HANDLE) {
                abandonAcquiredImage("render-finished allocation failed for a borrowed image");
                target.releasePresentBorrow();
                return "present image: could not create the render-finished semaphore";
            }
            int restingLayout = target.colorImageLayout();
            // Consume-on-read: the semaphore comes back only when the frame's submissions did not already
            // wait the borrow's acquire, in which case the fallback transition submission takes the wait.
            long unconsumedAcquire = target.presentAcquireSemaphore();
            boolean borrowedWritten = target.facet$borrowedColorWritten();
            // #1494 instruments, gated with the rest of the present probe (default off):
            // ungated, these two lines printed on every present and flooded the log
            // (~40 MB in a 2.5-minute session, #2516).
            if (Discrim1494PresentProbe.enabled()) {
                System.out.println("[Facet] FACET_PRESENT_TOUCH_AUDIT imageIndex=" + imageIndex
                        + " unconsumedAcquire=" + (unconsumedAcquire != VK_NULL_HANDLE)
                        + " borrowedWritten=" + borrowedWritten
                        + " restingLayout=" + restingLayout);
                // Identity of the image about to be presented, so a black presented frame can
                // be discriminated in the log: the presented handle is the borrow's own image, and a
                // successor leg can compare it against the image the frame's passes attached.
                System.out.println("[Facet] FACET_PRESENT_IDENTITY imageIndex=" + imageIndex
                        + " presentedImage=0x" + Long.toHexString(image)
                        + " restingLayout=" + restingLayout);
            }
            // #1494 instr: join attach-declaration / real pass-begin / clear facts with
            // the gate reading above (no-op unless the discrim1494present probe is on).
            Discrim1494PresentProbe.logPresentInstr(imageIndex, borrowedWritten, restingLayout);
            if (facet$borrowPresentUntouched(true, unconsumedAcquire, borrowedWritten)) {
                // #1494 gate: no frame submission waited the borrow's acquire, so this frame never
                // touched the borrowed image - presenting it would put a freshly acquired image's
                // undefined content on screen (measured as the one pure-black frame at pause-open,
                // q-1104 / facet-1494discrim3). Do not present it: the previous image stays on
                // screen, and the acquisition is retired through the same recovery as every other
                // unpresentable acquired image (core Vulkan cannot hand it back unpresented).
                System.out.println("[Facet] FACET_PRESENT_UNTOUCHED imageIndex=" + imageIndex
                        + " restingLayout=" + restingLayout
                        + " (the untouched borrow is not presented; the frame is dropped)");
                abandonAcquiredImage("the frame never touched the borrowed swapchain image (#1494)");
                target.releasePresentBorrow();
                return "present image: the frame never touched the borrowed swapchain image, so it is"
                        + " not presented (the previous image stays on screen; the frame is dropped)";
            }
            boolean foldedIntoFrame = restingLayout == VK_IMAGE_LAYOUT_PRESENT_SRC_KHR
                    && unconsumedAcquire == VK_NULL_HANDLE
                    && this.context.facet$attachPresentSignalToLastPending(renderFinished);
            // #1494 K3: join this present's fold outcome to the BLACK_AUDIT lines below.
            // K4: the presented frame's recording generation joins it there too.
            if (Discrim1494PresentProbe.enabled()) {
                Discrim1494PresentProbe.noteFoldOutcome(foldedIntoFrame, this.context.directGlFrameSlot(),
                        org.soutalab.facet.vulkan.FrameCoordinator.lastFinishedFrameId);
            }
            VkCommandBuffer transition = null;
            if (!foldedIntoFrame) {
                transition = preRecordedPresentTransitionBuffer(imageIndex, restingLayout);
                if (transition == null) {
                    abandonAcquiredImage("the direct present transition could not be recorded from layout "
                            + restingLayout);
                    target.releasePresentBorrow();
                    return "present image: could not record the direct present transition from layout "
                            + restingLayout;
                }
            }
            boolean syncDiagnosticsDue = FLICKER_SAMPLE || PRESENT_READBACK
                    || !this.pendingDumpPaths.isEmpty() || this.presentTraces < 3;
            long submitStartedNanos = System.nanoTime();
            String submitError;
            try {
                if (foldedIntoFrame) {
                    this.transitionBatchedJoins++;
                    this.foldedPresentTransitions++;
                } else {
                    // Fallback when the frame did not fold the transition (e.g. solo flush or
                    // unconsumed acquire): enqueue the pre-recorded transition as an external entry.
                    // VulkanContext.planSubmitGroupsInto still coalesces [wait-only, signal-only]
                    // into ONE VkSubmitInfo when it joins a batch.
                    // Scalar fast path (PERF-SCOUT6 E-2): one wait at most (the unconsumed acquire,
                    // VK_NULL_HANDLE when there is none) and one signal - no one-element arrays here.
                    boolean joined = this.context.facet$submitDeferredExternal(transition,
                            unconsumedAcquire, renderFinished);
                    if (joined) {
                        this.transitionBatchedJoins++;
                    } else {
                        this.transitionSoloFlushes++;
                    }
                }
                if (!syncDiagnosticsDue && this.context.facet$canAsyncPresent()) {
                    // Async direct-present path: pre-allocate timeline value on render thread and hand
                    // vkQueueSubmit + vkQueuePresentKHR to the single-threaded FIFO worker.
                    this.presentCount++;
                    this.lastPresentedImageIndex = imageIndex;
                    this.context.facet$enqueueAsyncBatchAndPresent(this.swapchain, borrowed, renderFinished);
                    presentSubmitNanos += System.nanoTime() - submitStartedNanos;
                    presentStageCalls++;
                    target.releasePresentBorrow();
                    this.lastPresentSubmitDone = true;
                    this.lastPresentSucceeded = true;
                    return formatDirectAsyncResult(imageIndex);
                }
                this.context.facet$flushBatchedSubmits(VulkanContext.FlushSubmitCaller.PRESENT);
                submitError = null;
            } catch (RuntimeException submitFailure) {
                // Error-semantics contract (S5-D1 design section 3.1, review condition 5): a batched
                // flush failure latches the context unusable / device-lost, so the retire below is
                // teardown bookkeeping for the acquired image, not a recovery the next frame undoes.
                submitError = "present image: the direct present transition submission failed: "
                        + submitFailure.getMessage();
            }
            presentSubmitNanos += System.nanoTime() - submitStartedNanos;
            if (submitError != null) {
                if ("retire".equals(presentStageDisposition(true, true, false))) {
                    abandonAcquiredImage("the direct present transition submission failed");
                }
                target.releasePresentBorrow();
                return submitError;
            }
            this.lastPresentSubmitDone = true;
            this.lastPresentSucceeded = false;
            try {
                facet$presentDiagnostics(image, imageIndex, VK_NULL_HANDLE, renderFinished, "direct", VK_NULL_HANDLE);
            } catch (RuntimeException diagnosticsFailure) {
                // The diagnostics only observe the submitted image; they must never decide the present.
                // A throw here would escape with renderFinished already signalled by the transition
                // submission above and no present left to wait it, so the signal would linger and the
                // next present of this image would signal it again
                // (VUID-vkQueueSubmit-pSignalSemaphores-00067). Count it and present anyway.
                this.presentDiagnosticsFailures++;
                if (this.presentDiagnosticsFailures <= 4) {
                    System.out.println("[Facet] FACET_PRESENT_DIAGNOSTICS_FAILED " + diagnosticsFailure
                            + " (the present continues)");
                }
            }
            long queueStartedNanos = System.nanoTime();
            int presented;
            this.lastPresentedImageIndex = imageIndex;
            try {
                presented = this.context.presentEngine().present(borrowed, renderFinished);
            } catch (IllegalStateException stale) {
                // The lender refused the handle (not live in its registry): the borrow bookkeeping and the
                // lender disagree, which is a dropped frame, not a crash of the frame loop. The transition
                // submission above already signalled renderFinished, though, and the refused present never
                // waits it: a binary semaphore's signal cannot be withdrawn, so the acquisition is retired
                // like every other post-acquire failure (audit #367) - the rebuild destroys the semaphore
                // pool and recreates it unsignalled, which is the only disposal the 1.2 baseline offers.
                if ("retire".equals(presentStageDisposition(true, true, true, false))) {
                    abandonAcquiredImage("the lender refused the borrowed image at present, after the"
                            + " transition submission had already signalled render-finished");
                }
                target.releasePresentBorrow();
                return "present image: the lender refused the borrowed image at present (" + stale.getMessage()
                        + "; the frame is dropped)";
            }
            presentQueueNanos += System.nanoTime() - queueStartedNanos;
            presentStageCalls++;
            // #1494 K10: sample the frame timeline's GPU-completed value
            // immediately after the direct present returns, before any
            // readback submission can advance it.
            if (Discrim1494PresentProbe.enabled()) {
                Discrim1494PresentProbe.notePresentReturned(
                        this.context.facet$frameTimelineCompletedValue());
            }
            target.releasePresentBorrow();
            if (presented == VK_SUBOPTIMAL_KHR || presented == VK_ERROR_OUT_OF_DATE_KHR) {
                this.outOfDate = true;
                if (presented == VK_ERROR_OUT_OF_DATE_KHR) {
                    facet$noteRebuildNeeded("the direct present reported the swapchain out of date");
                }
            }
            if (presented == VK_ERROR_SURFACE_LOST_KHR) {
                this.surfaceLost = true;
            }
            if (presented == VK_ERROR_DEVICE_LOST) {
                // The device itself is gone (DP-17): routed through the context's loss funnel, where
                // the generic failure return below left it unrecorded - the backend's stall latch keys
                // off the context's loss fact, so without this the frame loop kept presenting into the
                // dead device.
                facet$notePresentDeviceLost("the direct present");
            }
            if (presentWaitSemaphoreStranded(presented)) {
                // BH16-2: as on the composed path - the transition submission already signalled
                // render-finished and this present never waited it, and no verdict above owns
                // the error, so replace the semaphore before the next frame signals it again.
                replaceRenderFinishedSemaphore(stack, renderFinished);
            }
            if (presented != VK_SUCCESS && presented != VK_SUBOPTIMAL_KHR) {
                return "present image: the direct present returned " + presented;
            }
            this.lastPresentSucceeded = true;
            return formatDirectPresentResult(imageIndex, presented);
        }
    }

    /**
     * #1494: settles one pending black audit by re-reading the audited image at its re-acquire,
     * while that image still holds the content it presented. {@code member} is
     * {@code null} for the pair's second member (the original audit) and {@code "prev"} for the
     * first member, and is printed on the re-read lines so a leg can tell the two apart; the
     * {@code stillBlack} verdict separates "the image was presented black" (a frame-production
     * seat) from "the first readback saw no content" (an instrument/ordering artefact).
     */
    /**
     * {@return whether a pending black audit settles on this acquire}: the acquired image is the
     * audited image itself (same handle, same index) and it comes back in
     * {@code VK_IMAGE_LAYOUT_PRESENT_SRC_KHR}, i.e. it was presented at least once and not yet
     * re-recorded, so its content is still the audited frame's. Pure, so the contract test can
     * execute the decision device-free.
     */
    static boolean blackAuditSettlesOnAcquire(long auditImage, int auditIndex, long acquiredImage,
            int acquiredIndex, int acquiredInitialLayout) {
        return auditImage != VK_NULL_HANDLE && auditImage == acquiredImage && auditIndex == acquiredIndex
                && acquiredInitialLayout == VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
    }

    /**
     * #1494: settles any pending black audit whose image this acquire just handed back, called
     * from the acquire sites (the composed present's own acquire and the direct present's borrow)
     * before anything records into the image. This is the only legal seat for the re-read: the
     * previous shape re-read the image at the NEXT present, after vkQueuePresentKHR had returned
     * it to the presentation engine - a copy from an image that has not been acquired, which is
     * exactly the UNASSIGNED-non-acquired-swapchain-image-used this class's own dump rule (see
     * {@link #requestPresentedImageDump}) forbids, and which leg q-facet-v040-2124 measured in the
     * black frame's own second. That made the instrument a suspect in its own measurement: the
     * error could no longer be attributed to frame production. Settling at re-acquire keeps the
     * verdict (the image still holds the presented content; an acquire does not clear) and removes
     * the instrument from the error census.
     */
    /**
     * {@return the semaphore the settle readback's submission must wait}: the acquire semaphore of
     * the image being settled, when a settle actually fires and one was offered. Pure, so the
     * contract test can execute the decision device-free.
     */
    static long blackAuditSettleWaitSemaphore(boolean settleFires, long acquireSemaphore) {
        return settleFires ? acquireSemaphore : VK_NULL_HANDLE;
    }

    /**
     * {@return whether a settle consumed the acquire wait}: a settle fired, an acquire semaphore
     * was offered, and the readback submission that waits it was actually queued. Only then may
     * the caller drop its own wait on the same signal (a binary semaphore signal is waited once).
     * Pure, so the contract test can execute the decision device-free.
     */
    static boolean blackAuditSettleConsumesAcquire(boolean settleFires, long acquireSemaphore,
            boolean readbackSubmitted) {
        return settleFires && acquireSemaphore != VK_NULL_HANDLE && readbackSubmitted;
    }

    void facet$settleBlackAuditsOnAcquire(long acquiredImage, int acquiredIndex, int acquiredInitialLayout) {
        facet$settleBlackAuditsOnAcquire(acquiredImage, acquiredIndex, acquiredInitialLayout,
                null, VK_NULL_HANDLE, null);
    }

    /**
     * #1494: as the three-argument form, but the settle readback is kept inside the acquire
     * synchronization. The image being settled was just acquired and no submission has waited its
     * acquire semaphore yet, so the readback's own submission must wait it - the bare readback
     * submission that used to run here transitioned the image outside the acquire synchronization
     * and drew UNASSIGNED-non-acquired-swapchain-image-used on the audited image (leg
     * q-facet-v040-2133b: the error fired on the audited image in the line immediately before the
     * REREAD verdict). The wait is consumed exactly once: {@code borrowTarget} (the direct path)
     * hands its pending acquire wait out consume-on-read and takes it back if the readback never
     * reached the queue; {@code ownAcquire} (the composed path) is this caller's own semaphore,
     * and {@code ownAcquireConsumed} reports a consumption so the caller drops its later wait on
     * the same signal. A second settle on the same acquire offers no semaphore: the first
     * settle's submission waited the signal and this path waits for its completion, so queue
     * order already covers it.
     */
    void facet$settleBlackAuditsOnAcquire(long acquiredImage, int acquiredIndex, int acquiredInitialLayout,
            GllessFrameTarget borrowTarget, long ownAcquire, boolean[] ownAcquireConsumed) {
        long pendingOwnAcquire = ownAcquire;
        boolean borrowWaitTaken = false;
        if (this.flickerBlackAuditImage != VK_NULL_HANDLE
                && blackAuditSettlesOnAcquire(this.flickerBlackAuditImage, this.flickerBlackAuditIndex,
                        acquiredImage, acquiredIndex, acquiredInitialLayout)) {
            long auditImage = this.flickerBlackAuditImage;
            long auditFrame = this.flickerBlackAuditFrame;
            String auditPath = this.flickerBlackAuditPath;
            long auditSource = this.flickerBlackAuditSourceImage;
            this.flickerBlackAuditImage = VK_NULL_HANDLE;
            this.flickerBlackAuditFrame = -1L;
            this.flickerBlackAuditIndex = -1;
            this.flickerBlackAuditPath = null;
            this.flickerBlackAuditSourceImage = VK_NULL_HANDLE;
            long offered = borrowTarget != null
                    ? (borrowWaitTaken ? VK_NULL_HANDLE : borrowTarget.presentAcquireSemaphore())
                    : pendingOwnAcquire;
            if (borrowTarget != null && offered != VK_NULL_HANDLE) {
                borrowWaitTaken = true;
            }
            boolean[] submitted = new boolean[1];
            facet$settleBlackAudit(auditImage, auditFrame, null, auditPath, auditSource,
                    blackAuditSettleWaitSemaphore(true, offered), submitted);
            if (blackAuditSettleConsumesAcquire(true, offered, submitted[0])) {
                if (borrowTarget == null) {
                    pendingOwnAcquire = VK_NULL_HANDLE;
                    if (ownAcquireConsumed != null) {
                        ownAcquireConsumed[0] = true;
                    }
                }
            } else if (borrowTarget != null && offered != VK_NULL_HANDLE && !submitted[0]) {
                borrowTarget.facet$restorePresentAcquireWait();
                borrowWaitTaken = false;
            }
        }
        if (this.flickerBlackAuditPrevImage != VK_NULL_HANDLE
                && blackAuditSettlesOnAcquire(this.flickerBlackAuditPrevImage, this.flickerBlackAuditPrevIndex,
                        acquiredImage, acquiredIndex, acquiredInitialLayout)) {
            long auditImage = this.flickerBlackAuditPrevImage;
            long auditFrame = this.flickerBlackAuditPrevFrame;
            String auditPath = this.flickerBlackAuditPrevPath;
            long auditSource = this.flickerBlackAuditPrevSourceImage;
            this.flickerBlackAuditPrevImage = VK_NULL_HANDLE;
            this.flickerBlackAuditPrevFrame = -1L;
            this.flickerBlackAuditPrevIndex = -1;
            this.flickerBlackAuditPrevPath = null;
            this.flickerBlackAuditPrevSourceImage = VK_NULL_HANDLE;
            long offered = borrowTarget != null
                    ? (borrowWaitTaken ? VK_NULL_HANDLE : borrowTarget.presentAcquireSemaphore())
                    : pendingOwnAcquire;
            if (borrowTarget != null && offered != VK_NULL_HANDLE) {
                borrowWaitTaken = true;
            }
            boolean[] submitted = new boolean[1];
            facet$settleBlackAudit(auditImage, auditFrame, "prev", auditPath, auditSource,
                    blackAuditSettleWaitSemaphore(true, offered), submitted);
            if (blackAuditSettleConsumesAcquire(true, offered, submitted[0])) {
                if (borrowTarget == null && ownAcquireConsumed != null) {
                    ownAcquireConsumed[0] = true;
                }
            } else if (borrowTarget != null && offered != VK_NULL_HANDLE && !submitted[0]) {
                borrowTarget.facet$restorePresentAcquireWait();
            }
        }
    }

    private void facet$settleBlackAudit(long auditImage, long auditFrame, String member) {
        facet$settleBlackAudit(auditImage, auditFrame, member, null, VK_NULL_HANDLE);
    }

    /**
     * #1494 separation settle: as the three-argument form, plus the audited frame's present path.
     * Reading table (preregistered in leg q-facet-v040-2128): {@code composed} with a pure-black
     * blit source is (A) the composed source was already black; {@code composed} with a non-black
     * source puts the seat in the blit/present itself; {@code direct} with {@code stillBlack=true}
     * is (B) the direct present's content never reached the image. The REREAD line also carries
     * the running count of UNASSIGNED-non-acquired validation messages, which the re-acquire
     * settle (PR #1988) was expected to leave at zero; a non-zero count is a production seat, not
     * an instrument artefact.
     */
    private void facet$settleBlackAudit(long auditImage, long auditFrame, String member,
            String path, long sourceImage) {
        facet$settleBlackAudit(auditImage, auditFrame, member, path, sourceImage, VK_NULL_HANDLE, null);
    }

    private void facet$settleBlackAudit(long auditImage, long auditFrame, String member,
            String path, long sourceImage, long waitSemaphore, boolean[] submittedFlag) {
        String memberTag = member == null ? "" : " member=" + member;
        String pathTag = " path=" + (path == null ? "unknown" : path)
                + " unassignedNonAcquired=" + ValidationSupport.facet$unassignedNonAcquiredCount();
        int[] reread = readBackBlock(this.context, auditImage, this.format, this.width,
                this.height, 0, 0, this.width, this.height, waitSemaphore, submittedFlag);
        if (reread == null) {
            System.out.println("[Facet] FACET_FLICKER_BLACK_REREAD" + memberTag + " frame=" + auditFrame
                    + " image=0x" + Long.toHexString(auditImage) + " readback=null" + pathTag);
        } else {
            long black = facet$countPureBlackPixels(reread, reread.length);
            System.out.println("[Facet] FACET_FLICKER_BLACK_REREAD" + memberTag + " frame=" + auditFrame
                    + " image=0x" + Long.toHexString(auditImage)
                    + " blackPixels=" + black + "/" + reread.length
                    + " stillBlack=" + facet$isPureBlackFrame(reread, reread.length)
                    + pathTag);
        }
        if ("composed".equals(path) && sourceImage != VK_NULL_HANDLE) {
            int[] source = readBackBlock(this.context, sourceImage, this.format, this.width,
                    this.height, 0, 0, this.width, this.height);
            if (source == null) {
                System.out.println("[Facet] FACET_FLICKER_BLACK_SOURCE" + memberTag + " frame=" + auditFrame
                        + " sourceImage=0x" + Long.toHexString(sourceImage) + " readback=null");
            } else {
                long sourceBlack = facet$countPureBlackPixels(source, source.length);
                System.out.println("[Facet] FACET_FLICKER_BLACK_SOURCE" + memberTag + " frame=" + auditFrame
                        + " sourceImage=0x" + Long.toHexString(sourceImage)
                        + " sourceBlackPixels=" + sourceBlack + "/" + source.length
                        + " sourceStillBlack=" + facet$isPureBlackFrame(source, source.length));
            }
        }
    }

    /**
     * Runs the present diagnostics against an image that is in {@code VK_IMAGE_LAYOUT_PRESENT_SRC_KHR}
     * and still owned by this thread (submitted, not yet presented): the flicker pair, the pending
     * presented-image dumps, the readback mean and the first presents' handle traces. Shared by the
     * blit present (which reaches this state through its pre-recorded blit) and the direct present
     * (which reaches it through its pre-recorded final transition), so a leg's verification instruments
     * measure the same thing on both paths.
     */
    private void facet$presentDiagnostics(long image, int imageIndex, long acquire, long renderFinished,
            String presentPath, long presentSourceImage) {
        // Read the blitted image back before it is presented, so "the screen shows the frame" becomes a
        // measurement instead of an inference: the mean of a small centre patch of the presented image is compared
        // against the same patch of the game's frame in the caller's log.
        // Every present while the flag is on. It used to read back only the first three, which meant the value the
        // fixture recorded at its capture was from the run's third frame - the same "value from another moment" mistake
        // the recording was added to fix, one level down. The flag is a diagnostic, so its cost is acceptable; the
        // count stays for reporting and as a bound.
        // The dump the fixture asked for is not a diagnostic of the readback flag: it is the only picture a
        // GL-bridge run has, and it used to live inside the PRESENT_READBACK block below. Every bridge leg
        // therefore wrote no world dump at all while its report recorded pictureRequested_world and a
        // presented-image mean - the request was made, the image was there, and the write was skipped because a
        // diagnostic switch was off (legs hei005br and glref3: no dump file anywhere, presentedDumpFailure=none
        // because writePresentedImage was never called). It runs here unconditionally, and clears the list so the
        // block below cannot write the same path twice.
        // Temporal stability measured instead of argued: two consecutive presented frames are read back and
        // compared. A still camera whose two frames differ over large areas is the flicker a player reports, and it
        // can only come from something that changes between frames (draw order, a rebuilt mesh, an alternating
        // sample). Two full readbacks, so it is a diagnostic switch, not a default.
        this.presentCount++;
        // The first frames are the loading screen, where a difference says nothing about the world: sample after
        // the world has been up for a while (present count, not a timer, so two legs sample the same frames).
        //
        // A present count is not a scene, though. The loading screen presents hundreds of frames before the world
        // exists, and how many depends on the pack, so a fixed count lands in the world on one profile and on the
        // loading screen on another - and a pair taken on the loading screen measures the splash, not the world.
        // The fixture therefore arms the pair at a world tick it chooses (`-Dfacet.debug.flickerArm`, set from
        // the tick handler), and the next two presents are the pair. The property is read once per present, not
        // per offer, and only while the switch is on; without it the present-count rule above is unchanged.
        // One line stating the resolved configuration, so a run with no FACET_FLICKER lines says why
        // from its own log (arm-only and never armed, from past the run's presents, pairs exhausted)
        // instead of leaving the next leg to re-derive it (q-facet-v040-1101).
        if (FLICKER_SAMPLE && !this.flickerConfigLogged) {
            this.flickerConfigLogged = true;
            System.out.println("[Facet] FACET_FLICKER_CONFIG armOnly=" + FLICKER_ARM_ONLY
                    + " from=" + FLICKER_FROM + " pairs=" + FLICKER_PAIRS + " every=" + FLICKER_EVERY
                    + " dump=" + FLICKER_DUMP);
        }
        if (FLICKER_SAMPLE && !this.flickerArmed && DebugProps.bool("facet.debug.flickerArm")) {
            this.flickerArmed = true;
            this.flickerSeen = 0;
            this.flickerSamples = 0;
            this.flickerPrevious = null;
            // The dump writes the worst pair seen, and the present-count rule may already have sampled the loading
            // screen before the arm: leaving that pair's count here would suppress the armed pair's dump whenever
            // the world is quieter than the splash, which is the case this instrument exists for.
            this.flickerWorstChanged = -1L;
            System.out.println("[Facet] FACET_FLICKER_ARMED present=" + this.presentCount);
        }
        // #1494: a pending black audit is NOT settled here. After its present the audited image
        // belongs to the presentation engine, and re-reading it from this seat produced
        // UNASSIGNED-non-acquired-swapchain-image-used in leg q-facet-v040-2124. The audit settles
        // at the image's re-acquire instead (facet$settleBlackAuditsOnAcquire), where the content
        // is still the presented frame's and the access is legal.
        boolean flickerDue = FLICKER_SAMPLE && this.flickerSamples < 2 * FLICKER_PAIRS
                && (FLICKER_ARM_ONLY
                        ? this.flickerArmed
                        : this.flickerArmed || flickerPairDue(++this.flickerSeen, FLICKER_FROM, FLICKER_EVERY,
                                this.flickerPrevious != null));
        if (flickerDue) {
            int[] pixels = readBackBlock(this.context, image, this.format, this.width, this.height, 0, 0,
                    this.width, this.height);
            if (pixels == null) {
                // A due sample whose readback failed is a missing measurement, not a quiet frame:
                // count it and say so (first, then every 64th) instead of dropping it silently.
                this.flickerReadbackNulls++;
                if (this.flickerReadbackNulls == 1 || this.flickerReadbackNulls % 64 == 0) {
                    System.out.println("[Facet] FACET_FLICKER_READBACK_NULL present=" + this.flickerSeen
                            + " nulls=" + this.flickerReadbackNulls);
                }
            } else {
                this.flickerSamples++;
                // #1494 K4: the BLACK_AUDIT lines below carry the audit-time pending
                // count and the last submitted batch serial (via foldSummary).
                if (Discrim1494PresentProbe.enabled()) {
                    Discrim1494PresentProbe.noteAuditContext(
                            this.context.facet$pendingBatchedSubmitCount(),
                            this.context.facet$lastSubmittedBatchSerial());
                }
                if (this.flickerPrevious == null) {
                    this.flickerPrevious = pixels;
                    if (facet$isPureBlackFrame(pixels, pixels.length)) {
                        // #1494: the pair's first member can be the black one (leg
                        // q-facet-v040-2119: the black frame sat on the first member and the
                        // audit below, which only judges the second member, never fired).
                        // Register its image for the same deferred re-read, settled at the top
                        // of the next present.
                        this.flickerBlackAuditPrevImage = image;
                        this.flickerBlackAuditPrevIndex = imageIndex;
                        this.flickerBlackAuditPrevPath = presentPath;
                        this.flickerBlackAuditPrevSourceImage = presentSourceImage;
                        this.flickerBlackAuditPrevFrame =
                                org.soutalab.facet.vulkan.FrameCoordinator.lastFinishedFrameId;
                        System.out.println("[Facet] FACET_FLICKER_BLACK_AUDIT member=prev present="
                                + this.flickerSeen
                                + " frame=" + this.flickerBlackAuditPrevFrame
                                + " imageIndex=" + imageIndex
                                + " image=0x" + Long.toHexString(image)
                                + " path=" + presentPath
                                + " " + Discrim1494PresentProbe.foldSummary()
                                + " blackPixels=" + pixels.length + "/" + pixels.length);
                    }
                } else {
                    long changed = 0L;
                    int maxDelta = 0;
                    int count = Math.min(pixels.length, this.flickerPrevious.length);
                    for (int i = 0; i < count; i++) {
                        int a = pixels[i];
                        int b = this.flickerPrevious[i];
                        int dr = Math.abs(((a >> 16) & 0xFF) - ((b >> 16) & 0xFF));
                        int dg = Math.abs(((a >> 8) & 0xFF) - ((b >> 8) & 0xFF));
                        int db = Math.abs((a & 0xFF) - (b & 0xFF));
                        int delta = Math.max(dr, Math.max(dg, db));
                        if (delta > 8) {
                            changed++;
                        }
                        if (delta > maxDelta) {
                            maxDelta = delta;
                        }
                    }
                    if (facet$isPureBlackFrame(pixels, count)) {
                        // #1494: a sampled frame that reads back pure black. Name the image here so
                        // the audit can be tied to the present that carried it, and keep the image
                        // for the next present's re-read (see the audit block above), which separates
                        // "the image was presented black" from "the readback saw no content".
                        this.flickerBlackAuditImage = image;
                        this.flickerBlackAuditIndex = imageIndex;
                        this.flickerBlackAuditPath = presentPath;
                        this.flickerBlackAuditSourceImage = presentSourceImage;
                        this.flickerBlackAuditFrame =
                                org.soutalab.facet.vulkan.FrameCoordinator.lastFinishedFrameId;
                        System.out.println("[Facet] FACET_FLICKER_BLACK_AUDIT present=" + this.flickerSeen
                                + " frame=" + this.flickerBlackAuditFrame
                                + " imageIndex=" + imageIndex
                                + " image=0x" + Long.toHexString(image)
                                + " path=" + presentPath
                                + " " + Discrim1494PresentProbe.foldSummary()
                                + " blackPixels=" + count + "/" + count);
                    }
                    if (FLICKER_DUMP && changed > this.flickerWorstChanged) {
                        this.flickerWorstChanged = changed;
                        // The pair the count above is about, as images: where the differing pixels are says whether
                        // the flicker sits on one object's edges (ordering) or across its whole surface (shading).
                        writeIndexedPng(this.flickerPrevious, this.width, this.height, "facet-flicker-prev.png");
                        writeIndexedPng(pixels, this.width, this.height, "facet-flicker-cur.png");
                    }
                    System.out.println("[Facet] FACET_FLICKER present=" + this.flickerSeen
                            + " frame=" + org.soutalab.facet.vulkan.FrameCoordinator.lastFinishedFrameId
                            + " changed=" + changed + "/" + count
                            + " fraction=" + String.format(java.util.Locale.ROOT, "%.5f",
                                    (double) changed / (double) count)
                            + " maxDelta=" + maxDelta
                            // The band the difference is in, as a colour per frame: the two frames' own sky rows
                            // beside the count say whether the flat frame is the clear colour (the plane's pixels
                            // absent) or the fog colour of a plane drawn fully fogged, without a second leg.
                            + " prevSky=" + skyRowMean(this.flickerPrevious, this.width, this.height, 4)
                            + " curSky=" + skyRowMean(pixels, this.width, this.height, 4)
                            + " prevSkyMid=" + skyRowMean(this.flickerPrevious, this.width, this.height,
                                    this.height / 4)
                            + " curSkyMid=" + skyRowMean(pixels, this.width, this.height, this.height / 4));
                    this.flickerPrevious = null;
                }
            }
        }
        if (!this.pendingDumpPaths.isEmpty()) {
            java.util.List<java.nio.file.Path> pendingPaths =
                    new java.util.ArrayList<>(this.pendingDumpPaths);
            this.pendingDumpPaths.clear();
            boolean anyWritten = false;
            java.util.List<java.nio.file.Path> failedPaths = new java.util.ArrayList<>();
            for (java.nio.file.Path path : pendingPaths) {
                long writeStartedNanos = System.nanoTime();
                boolean wrote = writePresentedImage(path, image, imageIndex);
                presentDumpWriteNanos += System.nanoTime() - writeStartedNanos;
                if (wrote) {
                    anyWritten = true;
                } else {
                    failedPaths.add(path);
                }
            }
            this.lastDumpWritten = anyWritten;
            if (!failedPaths.isEmpty() && this.pendingDumpPaths.size() + failedPaths.size() <= DUMP_RETRY_CAP) {
                this.pendingDumpPaths.addAll(failedPaths);
                this.lastDumpFailure = "a presented-image dump did not write this present (image=0x"
                        + Long.toHexString(image) + ", size=" + this.width + "x" + this.height
                        + "); the request is kept for the next present";
            }
        }
        if (PRESENT_READBACK && this.presentReadbacks < 100000) {
            this.presentReadbacks++;
            long readbackStartedNanos = System.nanoTime();
            this.lastPresentedMean = readBackMean(this.context, image, this.width, this.height);
            presentReadbackNanos += System.nanoTime() - readbackStartedNanos;
            if (!this.pendingDumpPaths.isEmpty()) {
                java.util.List<java.nio.file.Path> paths =
                        new java.util.ArrayList<>(this.pendingDumpPaths);
                this.pendingDumpPaths.clear();
                boolean written = false;
                // A request whose write fails is put back rather than swallowed. Measured need (leg
                // r212-world-glref): the bridge run recorded presentedDumpRequestedAtCapture=True and
                // presentedImageMeanAtCapture=44.0 - the request was made and the presented image was read back -
                // and yet no world dump file existed anywhere in the run directory, because this loop cleared the
                // path before trying and the attempt did not write. The capture's dump is the only picture a
                // GL-bridge run has, so the retry belongs here, bounded so a permanently failing path cannot grow
                // the list without end.
                java.util.List<java.nio.file.Path> failed = new java.util.ArrayList<>();
                for (java.nio.file.Path path : paths) {
                    long writeStartedNanos = System.nanoTime();
                    boolean wrote = writePresentedImage(path, image, imageIndex);
                    presentDumpWriteNanos += System.nanoTime() - writeStartedNanos;
                    if (wrote) {
                        written = true;
                    } else {
                        failed.add(path);
                    }
                }
                this.lastDumpWritten = written;
                if (!failed.isEmpty() && this.pendingDumpPaths.size() + failed.size() <= DUMP_RETRY_CAP) {
                    this.pendingDumpPaths.addAll(failed);
                    this.lastDumpFailure = "a presented-image dump did not write this present (image=0x"
                            + Long.toHexString(image) + ", size=" + this.width + "x" + this.height
                            + "); the request is kept for the next present";
                }
            }
        }
        if (this.presentTraces < 4) {
            // One line per present with the handles involved: the validation messages named the acquire semaphore
            // in both a submit complaint and a present complaint, and with the handles in hand the pairing error is
            // arithmetic instead of inference.
            this.presentTraces++;
            System.out.println("facet present trace: image=" + imageIndex + " acquire=0x"
                    + Long.toHexString(acquire) + " renderFinished=0x" + Long.toHexString(renderFinished)
                    + " submitWaits=0x" + Long.toHexString(acquire) + " presentWaits=0x"
                    + Long.toHexString(renderFinished) + " acquireCursor=" + this.acquireSemaphoreCursor
                    + " renderCursor=" + this.renderFinishedCursor);
        }

    }

    /**
     * Replaces the acquire semaphore a failed acquire was handed with a fresh one.
     * <p>
     * A failed acquire may leave its semaphore signaled (the spec allows it), and rotating the cursor only postpones
     * the problem: with four semaphores the signaled one comes back into use four acquires later, which is exactly what
     * the log showed - the probe's failed acquire used 0x10, presentImage cycled 0x11, 0x12, 0x13 and then took 0x10
     * again, and VUID-vkAcquireNextImageKHR-semaphore-01286 was reported at that acquire. The old semaphore is retired
     * rather than destroyed, because a pending wait may still name it.
     */
    private void replaceAcquireSemaphore(MemoryStack stack, long used) {
        if (this.acquireSemaphores == null || used == VK_NULL_HANDLE) {
            return;
        }
        for (int i = 0; i < this.acquireSemaphores.length; i++) {
            if (this.acquireSemaphores[i] != used) {
                continue;
            }
            LongBuffer fresh = stack.mallocLong(1);
            if (vkCreateSemaphore(this.context.device(),
                    org.lwjgl.vulkan.VkSemaphoreCreateInfo.calloc(stack).sType$Default(), null,
                    fresh) != VK_SUCCESS) {
                return;
            }
            final long retired = this.acquireSemaphores[i];
            this.acquireSemaphores[i] = fresh.get(0);
            org.soutalab.facet.vulkan.VulkanRetireQueue.retire(this.context.device().address(),
                    () -> vkDestroySemaphore(this.context.device(), retired, null));
            return;
        }
    }

    /** Times a failed present's render-finished semaphore was replaced (BH16-2). */
    private long renderFinishedReplacements;

    /**
     * Replaces the render-finished semaphore a failed present waited on with a fresh one (BH16-2).
     * <p>
     * The frame's submission already signalled the semaphore and the failed present never waited
     * it, so it stays signalled - and unlike a failed acquire, no rebuild is coming to destroy
     * the pool, because an unclassified present error keeps the swapchain in service. The old
     * semaphore is retired rather than destroyed, because a pending submission may still name
     * it: the acquire side's discipline in {@link #replaceAcquireSemaphore}, applied to the
     * present side. A handle that is not a pool entry (the fresh-semaphore experiment's
     * per-present handles) is left alone: nothing ever waits or signals it again, so there is
     * no signal to strand.
     */
    private void replaceRenderFinishedSemaphore(MemoryStack stack, long used) {
        if (this.renderFinishedSemaphores == null || used == VK_NULL_HANDLE) {
            return;
        }
        for (int i = 0; i < this.renderFinishedSemaphores.length; i++) {
            if (this.renderFinishedSemaphores[i] != used) {
                continue;
            }
            LongBuffer fresh = stack.mallocLong(1);
            if (vkCreateSemaphore(this.context.device(),
                    org.lwjgl.vulkan.VkSemaphoreCreateInfo.calloc(stack).sType$Default(), null,
                    fresh) != VK_SUCCESS) {
                return;
            }
            final long retired = this.renderFinishedSemaphores[i];
            this.renderFinishedSemaphores[i] = fresh.get(0);
            org.soutalab.facet.vulkan.VulkanRetireQueue.retire(this.context.device().address(),
                    () -> vkDestroySemaphore(this.context.device(), retired, null));
            this.renderFinishedReplacements++;
            return;
        }
    }

    /**
     * Records which image the acquire semaphore was handed to, and counts a reuse that the ownership table says is
     * still owned (audit B12). One counter, no behaviour change: the point is to make the hazard visible in a leg
     * rather than to assume either that it happens or that it does not.
     */
    private void facet$noteAcquireOwner(MemoryStack stack, long semaphore, int imageIndex) {
        this.acquiresRecorded++;
        if (this.acquireSemaphores == null || semaphore == VK_NULL_HANDLE) {
            return;
        }
        int slot = -1;
        for (int i = 0; i < this.acquireSemaphores.length; i++) {
            if (this.acquireSemaphores[i] == semaphore) {
                slot = i;
                break;
            }
        }
        if (slot < 0) {
            return;
        }
        if (this.acquireSemaphoreOwnerImage == null) {
            this.acquireSemaphoreOwnerImage = new long[this.acquireSemaphores.length];
            java.util.Arrays.fill(this.acquireSemaphoreOwnerImage, -1L);
        }
        // A semaphore still owned by an image that has not been re-acquired is the reuse the spec forbids; the selection
        // in acquireSemaphore no longer hands one out, so this counter should stay 0.
        if (this.acquireSemaphoreOwnerImage[slot] >= 0L && this.acquireSemaphoreOwnerImage[slot] != imageIndex) {
            this.acquireSemaphoreReusesWhileOwned++;
        }
        // This image's previous semaphore is free now: acquiring the image again means its previous present - which
        // came after the submission that waited on that semaphore - has been consumed.
        assignAcquireOwner(this.acquireSemaphoreOwnerImage, slot, imageIndex);
    }

    /** {@return the acquire-semaphore ownership census}, for the present trace and the report. */
    public String acquireOwnershipSummary() {
        int owned = 0;
        if (this.acquireSemaphoreOwnerImage != null) {
            for (int i = 0; i < this.acquireSemaphoreOwnerImage.length; i++) {
                if (this.acquireSemaphoreOwnerImage[i] >= 0L) {
                    owned++;
                }
            }
        }
        return "acquires=" + this.acquiresRecorded + " acquireSemaphoresOwned=" + owned
                + " acquireSemaphoreReusesWhileOwned=" + this.acquireSemaphoreReusesWhileOwned
                + " acquireCursor=" + this.acquireSemaphoreCursor
                + " acquirePool=" + (this.acquireSemaphores == null ? 0 : this.acquireSemaphores.length)
                + " acquirePoolGrowths=" + this.acquireSemaphorePoolGrowths;
    }

    /** {@return the next acquire semaphore, creating the pool on first use}, or 0 when creation failed. */
    private long acquireSemaphore(MemoryStack stack) {
        int count = Math.max(2, this.images.length);
        if (this.acquireSemaphores == null) {
            long[] pool = new long[count];
            LongBuffer semaphore = stack.mallocLong(1);
            for (int i = 0; i < count; i++) {
                if (vkCreateSemaphore(this.context.device(), org.lwjgl.vulkan.VkSemaphoreCreateInfo.calloc(stack)
                        .sType$Default(), null, semaphore) != VK_SUCCESS) {
                    // BH-20: the pool is local until it is complete, so a failure at semaphore i used to leak the i-1
                    // that were already made - and this pool is rebuilt on every swapchain recreation, so a driver
                    // under memory pressure would accumulate them. Roll back in reverse and leave the field null, so
                    // the next attempt builds a fresh pool rather than a half one.
                    for (int made = 0; made < i; made++) {
                        vkDestroySemaphore(this.context.device(), pool[made], null);
                    }
                    semaphorePoolRollbacks++;
                    return VK_NULL_HANDLE;
                }
                pool[i] = semaphore.get(0);
            }
            this.acquireSemaphores = pool;
        }
        // A semaphore is handed out only when no image owns it. Round-robin over one semaphore per image reused a
        // semaphore whose waiting submission the GPU had not executed yet whenever the frames ran behind - leg
        // l8switch-amd, a slow title screen with readback on: VUID-vkAcquireNextImageKHR-semaphore-01779 ten times. The
        // ownership is released in facet$noteAcquireOwner when the image that holds it is acquired again: that acquire
        // returning means the image's previous present was consumed, and the submission that waited on the old
        // semaphore came before that present. When every semaphore is owned the pool grows by one.
        if (this.acquireSemaphoreOwnerImage == null || this.acquireSemaphoreOwnerImage.length != this.acquireSemaphores.length) {
            long[] owners = new long[this.acquireSemaphores.length];
            java.util.Arrays.fill(owners, -1L);
            if (this.acquireSemaphoreOwnerImage != null) {
                System.arraycopy(this.acquireSemaphoreOwnerImage, 0, owners, 0,
                        Math.min(owners.length, this.acquireSemaphoreOwnerImage.length));
            }
            this.acquireSemaphoreOwnerImage = owners;
        }
        int length = this.acquireSemaphores.length;
        for (int step = 0; step < length; step++) {
            int slot = (this.acquireSemaphoreCursor + step) % length;
            if (this.acquireSemaphoreOwnerImage[slot] >= 0L) continue;
            if (slot < this.acquireWaitFences.length && this.acquireWaitFences[slot] != VK_NULL_HANDLE) {
                int status = vkGetFenceStatus(this.context.device(), this.acquireWaitFences[slot]);
                if (status == VK_NOT_READY) continue;
                if (status != VK_SUCCESS) return VK_NULL_HANDLE;
            }
            this.acquireSemaphoreCursor = (slot + 1) % length;
            return this.acquireSemaphores[slot];
        }
        LongBuffer grown = stack.mallocLong(1);
        if (vkCreateSemaphore(this.context.device(), org.lwjgl.vulkan.VkSemaphoreCreateInfo.calloc(stack)
                .sType$Default(), null, grown) != VK_SUCCESS) {
            return VK_NULL_HANDLE;
        }
        this.acquireSemaphores = java.util.Arrays.copyOf(this.acquireSemaphores, length + 1);
        this.acquireSemaphores[length] = grown.get(0);
        this.acquireSemaphoreOwnerImage = java.util.Arrays.copyOf(this.acquireSemaphoreOwnerImage, length + 1);
        this.acquireSemaphoreOwnerImage[length] = -1L;
        this.acquireSemaphorePoolGrowths++;
        this.acquireSemaphoreCursor = 0;
        return this.acquireSemaphores[length];
    }

    /** {@return the first slot from {@code cursor} that no image owns}, or -1 when every slot is owned. Pure. */
    static int freeAcquireSlot(long[] owners, int cursor) {
        int length = owners.length;
        for (int step = 0; step < length; step++) {
            int slot = (cursor + step) % length;
            if (owners[slot] < 0L) {
                return slot;
            }
        }
        return -1;
    }

    /** Gives {@code slot} to {@code imageIndex} and frees the slot that image held before. Pure. */
    static void assignAcquireOwner(long[] owners, int slot, int imageIndex) {
        for (int i = 0; i < owners.length; i++) {
            if (i != slot && owners[i] == imageIndex) {
                owners[i] = -1L;
            }
        }
        owners[slot] = imageIndex;
    }

    /** Times the acquire-semaphore pool grew because every semaphore was still owned by an image. */
    private long acquireSemaphorePoolGrowths;

    /** {@return the render-finished semaphore for a swapchain image}, created alongside the acquire pool on first use. */
    private long renderFinishedFor(MemoryStack stack, int imageIndex) {
        // One semaphore per swapchain image, and the pool is rebuilt when that count changes: a pool sized for an
        // earlier swapchain makes imageIndex % length map two images onto one binary semaphore, and a semaphore
        // signalled while it is still signalled is VUID-vkQueueSubmit-pSignalSemaphores-00067 - measured as ten such
        // messages in one leg on the present path. The Vulkan guide names this exact shape: allocate one
        // submit-finished semaphore per swapchain image rather than per in-flight frame.
        if (this.renderFinishedSemaphores != null && this.renderFinishedSemaphores.length != this.images.length) {
            for (long semaphore : this.renderFinishedSemaphores) {
                vkDestroySemaphore(this.context.device(), semaphore, null);
            }
            this.renderFinishedSemaphores = null;
            this.renderFinishedPoolRebuilds++;
        }
        if (this.renderFinishedSemaphores == null) {
            int count = this.images.length;
            long[] pool = new long[count];
            LongBuffer semaphore = stack.mallocLong(1);
            for (int i = 0; i < count; i++) {
                if (vkCreateSemaphore(this.context.device(), org.lwjgl.vulkan.VkSemaphoreCreateInfo.calloc(stack)
                        .sType$Default(), null, semaphore) != VK_SUCCESS) {
                    // BH-20, same shape as the acquire pool: release what this attempt made before giving up.
                    for (int made = 0; made < i; made++) {
                        vkDestroySemaphore(this.context.device(), pool[made], null);
                    }
                    semaphorePoolRollbacks++;
                    return VK_NULL_HANDLE;
                }
                pool[i] = semaphore.get(0);
            }
            this.renderFinishedSemaphores = pool;
        }
        // The index is the acquired image index and the pool has one semaphore per image, so no modulo: a modulo here
        // is what let two images share a semaphore when the pool and the swapchain disagreed on the count.
        return this.renderFinishedSemaphores[imageIndex < this.renderFinishedSemaphores.length
                ? imageIndex : imageIndex % this.renderFinishedSemaphores.length];
    }

    /** Moves the source image out of the transfer layout, back to the layout its owner uses it in. */
    private void transitionForBlitSourceBack(MemoryStack stack, VkCommandBuffer commands, long image, int target) {
        if (target == VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL) {
            return;
        }
        org.lwjgl.vulkan.VkImageMemoryBarrier.Buffer barrier =
                org.lwjgl.vulkan.VkImageMemoryBarrier.calloc(1, stack);
        barrier.get(0).sType$Default()
                .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                .newLayout(target)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .image(image);
        barrier.get(0).subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
        barrier.get(0).srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT).dstAccessMask(VK_ACCESS_MEMORY_WRITE_BIT);
        BackendCallCounters.noteBarrier();
        vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, null, null,
                barrier);
        Discrim1957Probe.logOwner("presentBlitSourceBack", image, target, false, commands.address());
    }

    /** Moves the source image to the layout a blit reads from, from wherever the frame left it. */
    private void transitionForBlitSource(MemoryStack stack, VkCommandBuffer commands, long image, int currentLayout) {
        if (currentLayout == VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL) {
            return;
        }
        org.lwjgl.vulkan.VkImageMemoryBarrier.Buffer barrier =
                org.lwjgl.vulkan.VkImageMemoryBarrier.calloc(1, stack);
        barrier.get(0).sType$Default()
                .oldLayout(currentLayout)
                .newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .image(image);
        barrier.get(0).subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
        barrier.get(0).srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT).dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
        BackendCallCounters.noteBarrier();
        vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null,
                barrier);
        Discrim1957Probe.logOwner("presentBlitSource", image,
                VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, false, commands.address());
    }

    /**
     * {@return the pre-recorded blit command buffer for this swapchain image}, recording the whole set when the
     * key changed.
     * <p>
     * The key covers everything the recorded commands embed: the source image handle and the two source layouts,
     * the blit extent (the source and swapchain sizes) and the swapchain itself, whose images the commands write.
     * Any change - a recreated frame target, a resize, a layout contract change - re-records every buffer, because
     * a stale command stream writing the wrong handles is worse than the one-time record cost. The buffers are
     * allocated {@code SIMULTANEOUS}: the same image's buffer can be re-submitted while a previous present of it is
     * still on the queue (the presentation engine only returns an image after its last presentation retires, which
     * is exactly what makes re-submission legal).
     * <p>
     * Item 515, design B2: when {@code initVariant} is set the image's initialization variant is returned
     * instead - the same recording with an opaque-black clear of the destination inserted after its transition
     * to TRANSFER_DST and before the blit, and no extra barrier (the destination is already in TRANSFER_DST at
     * that point). Both variants of every image are recorded together in the same pool whenever this
     * generation wants initialization; a skipped generation records no variants at all and always takes the
     * normal buffer.
     */
    private long preRecordedPresentBlit(int imageIndex, long sourceImage, int sourceLayout,
            int sourceLayoutAfter, int width, int height, boolean initVariant) {
        boolean keyMatches = this.preRecordedSourceImage == sourceImage
                && this.preRecordedSourceLayout == sourceLayout
                && this.preRecordedSourceLayoutAfter == sourceLayoutAfter
                && this.preRecordedWidth == width
                && this.preRecordedHeight == height
                && this.preRecordedSwapchain == this.swapchain;
        if (keyMatches) {
            long[] set = initVariant ? this.preRecordedInitBlits : this.preRecordedBlits;
            if (imageIndex >= 0 && imageIndex < set.length && set[imageIndex] != VK_NULL_HANDLE) {
                this.preRecordedBlitPresents++;
                return set[imageIndex];
            }
            // The key matches but the wanted variant is missing - fall through and re-record the whole set
            // rather than submitting the wrong variant for an uninitialized image.
        }
        discardPreRecorded();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // The pool has to belong to the family the commands are submitted on. It defaulted to 0, which is only
            // right when the graphics queue happens to be family 0 - the portability/Intel case has its own family
            // (audit #366).
            org.lwjgl.vulkan.VkCommandPoolCreateInfo poolInfo =
                    org.lwjgl.vulkan.VkCommandPoolCreateInfo.calloc(stack).sType$Default()
                            .queueFamilyIndex(this.context.queueFamilyIndex());
            LongBuffer poolOut = stack.mallocLong(1);
            if (vkCreateCommandPool(this.context.device(), poolInfo, null, poolOut) != VK_SUCCESS) {
                return VK_NULL_HANDLE;
            }
            this.presentBlitPool = poolOut.get(0);
            boolean recordVariants = this.imageInitializationWanted;
            int bufferCount = recordVariants ? this.images.length * 2 : this.images.length;
            org.lwjgl.vulkan.VkCommandBufferAllocateInfo alloc =
                    org.lwjgl.vulkan.VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                            .commandPool(this.presentBlitPool)
                            .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                            .commandBufferCount(bufferCount);
            PointerBuffer handles = stack.mallocPointer(bufferCount);
            if (vkAllocateCommandBuffers(this.context.device(), alloc, handles) != VK_SUCCESS) {
                return VK_NULL_HANDLE;
            }
            // The frame image is blitted over the whole swapchain image rather than 1:1 - see
            // {@link #presentBlitSourceOffsets} for the orientation contract (the present flips once, there).
            // A 1:1 lower-left-anchored blit was what the GL composite did, but the
            // swapchain extent follows the *surface*, and the surface is resized before the game resizes its own
            // framebuffer: the transitional frames then blitted an 854x480 frame into a 1920x1080 image and showed it
            // in the lower left with its right side and bottom cut off - the shifted-and-clipped menu the launcher
            // reported, still shifted after going fullscreen. Scaling closes that gap; when both sizes agree the
            // scaling is the identity the old path performed.
            int blitWidth = width;
            int blitHeight = height;
            this.preRecordedBlits = new long[this.images.length];
            this.preRecordedInitBlits = recordVariants ? new long[this.images.length] : new long[0];
            for (int i = 0; i < this.images.length; i++) {
                if (!recordPresentBlit(stack, handles.get(i), sourceImage, sourceLayout, sourceLayoutAfter,
                        blitWidth, blitHeight, i, false)) {
                    return VK_NULL_HANDLE;
                }
                this.preRecordedBlits[i] = handles.get(i);
                if (recordVariants) {
                    long variantHandle = handles.get(this.images.length + i);
                    if (!recordPresentBlit(stack, variantHandle, sourceImage, sourceLayout, sourceLayoutAfter,
                            blitWidth, blitHeight, i, true)) {
                        return VK_NULL_HANDLE;
                    }
                    this.preRecordedInitBlits[i] = variantHandle;
                }
            }
            this.preRecordedSourceImage = sourceImage;
            this.preRecordedSourceLayout = sourceLayout;
            this.preRecordedSourceLayoutAfter = sourceLayoutAfter;
            this.preRecordedWidth = width;
            this.preRecordedHeight = height;
            this.preRecordedSwapchain = this.swapchain;
            this.preRecordedBlitRecords++;
            return initVariant ? this.preRecordedInitBlits[imageIndex] : this.preRecordedBlits[imageIndex];
        }
    }

    /**
     * {@return the present blit's source offsets as {x0, y0, x1, y1}}: the source Y is INVERTED -
     * srcOffsets (0, blitHeight) -&gt; (blitWidth, 0) - so the blit reads the frame image back to front.
     * <p>
     * This is the design contract for orientation, stated the same way everywhere else in the renderer
     * ({@code PresentSwapchain}: "the present flips once"; {@code TextureCopyService}: "VulkanSwapchain
     * flips once at present"; {@code Lane2ImmediateRecorder}: "the present blit reads it back to front to
     * leave the swapchain image upright"): every image this renderer owns is stored in GL texture order -
     * row 0 is the picture's BOTTOM - and the present flips exactly once, here, so the swapchain image
     * leaves upright (a display shows a swapchain image's row 0 at the top). Per the Vulkan blit scaling
     * equations the inverted source Y gives scalev = -1: destination row j samples source row
     * height-1-j.
     * <p>
     * History: the fp2 present-flip fix (main {@code 9f5c050b9}) removed this flip on the derivation that
     * the presented dump traverses this blit and proved it one flip too many. The re-derivation
     * (FP2-FLIP-REDERIVATION-2026-12-01) showed from the rerun #13 log originals that the dumps never
     * traverse the composed present at all - every presented frame went through the direct (borrow)
     * present, which has no transform - so the removal could not change the dump and instead regressed
     * this path's contract: composed-present frames (shader-pack frames among them) left bottom-up. This
     * form restores the design. The dump-vs-display orientation question (why the direct present's dump
     * reads mirrored against the game's screenshot) is deliberately NOT settled here and stays open
     * pending a grim capture of the real display; the dump/readback path is untouched by this decision.
     * Pinned by {@code PresentBlitOrientationContractTest}.
     */
    static int[] presentBlitSourceOffsets(int blitWidth, int blitHeight) {
        return new int[] {0, blitHeight, blitWidth, 0};
    }

    /**
     * {@return the present blit's destination offsets as {x0, y0, x1, y1}}: always the whole swapchain
     * extent, so the blit scales the source image onto the entire presented image - a source smaller
     * than the extent is enlarged to fill it, a larger one is shrunk, and equal sizes make the scaling
     * the identity. The blit is never a 1:1 lower-left-anchored copy: that was the GL composite's shape,
     * and under it a frame whose size disagreed with the swapchain (every transitional frame while the
     * window settles, the loading screen's stale-extent frames among them) showed only the part that
     * overlapped, the rest clipped at the window's edge. Pinned by
     * {@code LoadingPresentExtentContractTest}.
     */
    static int[] presentBlitDestinationOffsets(int swapchainWidth, int swapchainHeight) {
        return new int[] {0, 0, swapchainWidth, swapchainHeight};
    }

    /**
     * Records one pre-recorded present blit buffer for swapchain image {@code imageIndex}.
     * <p>
     * With {@code initVariant} set, an opaque-black clear of the destination is inserted right after the
     * destination's transition to TRANSFER_DST and before the blit - the only difference from the normal
     * recording, and the point where the destination is already in the layout a clear needs, so no barrier is
     * added (item 515, design B2).
     *
     * @return whether the buffer was begun and ended successfully
     */
    private boolean recordPresentBlit(MemoryStack stack, long handle, long sourceImage, int sourceLayout,
            int sourceLayoutAfter, int blitWidth, int blitHeight, int imageIndex, boolean initVariant) {
        VkCommandBuffer commands = new VkCommandBuffer(handle, this.context.device());
        org.lwjgl.vulkan.VkCommandBufferBeginInfo begin =
                org.lwjgl.vulkan.VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                        .flags(VK_COMMAND_BUFFER_USAGE_SIMULTANEOUS_USE_BIT);
        if (vkBeginCommandBuffer(commands, begin) != VK_SUCCESS) {
            return false;
        }
        transitionForBlitSource(stack, commands, sourceImage, sourceLayout);
        transitionToTransferDst(stack, commands, this.images[imageIndex]);
        if (initVariant) {
            recordOpaqueBlackClear(stack, commands, this.images[imageIndex]);
            // Order the clear write before the blit write on the same swapchain image (WAW hazard on RDNA3 fast
            // clear / DCC metadata if omitted; issue #422 (a)).
            recordTransferWriteToWriteBarrier(stack, commands, this.images[imageIndex]);
        }
        org.lwjgl.vulkan.VkImageBlit.Buffer region = org.lwjgl.vulkan.VkImageBlit.calloc(1, stack);
        region.get(0).srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(0).baseArrayLayer(0)
                .layerCount(1);
        int[] srcOffsets = presentBlitSourceOffsets(blitWidth, blitHeight);
        region.get(0).srcOffsets().get(0).set(srcOffsets[0], srcOffsets[1], 0);
        region.get(0).srcOffsets().get(1).set(srcOffsets[2], srcOffsets[3], 1);
        region.get(0).dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(0).baseArrayLayer(0)
                .layerCount(1);
        int[] dstOffsets = presentBlitDestinationOffsets(this.width, this.height);
        region.get(0).dstOffsets().get(0).set(dstOffsets[0], dstOffsets[1], 0);
        region.get(0).dstOffsets().get(1).set(dstOffsets[2], dstOffsets[3], 1);
        if (PRESENT_MARKER) {
            transitionToTransferDst(stack, commands, this.images[imageIndex]);
            org.lwjgl.vulkan.VkClearColorValue marker = org.lwjgl.vulkan.VkClearColorValue.calloc(stack);
            marker.float32(0, 1.0f);
            marker.float32(1, 0.0f);
            marker.float32(2, 0.0f);
            marker.float32(3, 1.0f);
            org.lwjgl.vulkan.VkImageSubresourceRange.Buffer markerRange =
                    org.lwjgl.vulkan.VkImageSubresourceRange.calloc(1, stack);
            markerRange.get(0).aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
            vkCmdClearColorImage(commands, this.images[imageIndex], VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    marker, markerRange);
        } else {
            vkCmdBlitImage(commands, sourceImage, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, this.images[imageIndex],
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region, VK_FILTER_NEAREST);
        }
        // Issue #1178: the blit copies the source frame image's alpha verbatim, so neither the
        // initialization variant's opaque clear (recorded before the blit) nor the frame target's
        // acquire-time alpha pin can guarantee the presented alpha: a frame whose source alpha is
        // 0 - the main menu's depth-only-clear frames are the measured case, presented through this
        // composed path whenever a readback bypasses the borrow - presents with alpha 0 on every
        // pixel. The guarantee therefore sits after the blit, as an alpha-only masked fill (channel
        // mask 8, alpha 1, RGB untouched) recorded over the swapchain image's own view. A generation
        // without views (transfer-only usage) cannot take the fill; see presentedAlphaFillWanted.
        boolean alphaFilled = false;
        if (!PRESENT_MARKER && presentedAlphaFillWanted(this.views, imageIndex)) {
            recordSwapchainLayoutBarrier(stack, commands, this.images[imageIndex],
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                    VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT);
            presentAlphaFillDraw().recordDynamic(commands, stack, new long[] {this.views[imageIndex]},
                    this.format, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, 8,
                    new float[] {0.0f, 0.0f, 0.0f, 1.0f}, this.width, this.height);
            alphaFilled = true;
        }
        transitionForBlitSourceBack(stack, commands, sourceImage, sourceLayoutAfter);
        if (alphaFilled) {
            recordSwapchainLayoutBarrier(stack, commands, this.images[imageIndex],
                    VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, VK_IMAGE_LAYOUT_PRESENT_SRC_KHR,
                    VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT, 0,
                    VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT);
        } else {
            transitionToPresent(stack, commands, this.images[imageIndex]);
        }
        return vkEndCommandBuffer(commands) == VK_SUCCESS;
    }

    /**
     * {@return whether the composed present can fill the presented alpha of the image at
     * {@code imageIndex}}: the fill is a masked draw over the image's view, so the generation must
     * have created one for this image (views exist exactly in colour-attachment generations, the
     * ones the direct present can borrow from - and the composed fallback within such a generation,
     * a borrow bypassed for a readback, is the measured #1178 seat). Pure, so the contract can be
     * checked without a device.
     */
    static boolean presentedAlphaFillWanted(long[] views, int imageIndex) {
        return views != null && imageIndex >= 0 && imageIndex < views.length
                && views[imageIndex] != VK_NULL_HANDLE;
    }

    /**
     * {@return the alpha-only masked draw for the composed present, created on first use}.
     * <p>
     * Its pipeline is recorded into the pre-recorded blit buffers, which are re-submitted
     * for the swapchain generation's whole life, so it must not ride the retire queue: an
     * idle drain destroying it left the next blit submit naming a destroyed (and by then
     * possibly reused) pipeline handle - the device-lost hang of issue #1606, which only
     * frames alternating direct and composed presents reproduced. It is destroyed in
     * {@link #delete(boolean)} instead, after the blit set is discarded.
     */
    private MaskedClearDraw presentAlphaFillDraw() {
        if (this.presentAlphaFillDraw == null) {
            this.presentAlphaFillDraw = new MaskedClearDraw(this.context, false);
        }
        return this.presentAlphaFillDraw;
    }

    /** Records one layout barrier on a swapchain image with caller-chosen access and stage masks. */
    private void recordSwapchainLayoutBarrier(MemoryStack stack, VkCommandBuffer commands, long image,
            int oldLayout, int newLayout, int srcAccess, int dstAccess, int srcStage, int dstStage) {
        VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
        barrier.get(0).sType$Default()
                .srcAccessMask(srcAccess)
                .dstAccessMask(dstAccess)
                .oldLayout(oldLayout)
                .newLayout(newLayout)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .image(image);
        barrier.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
        BackendCallCounters.noteBarrier();
        vkCmdPipelineBarrier(commands, srcStage, dstStage, 0, null, null, barrier);
    }

    /**
     * Submits a pre-recorded command buffer. The fence covers reuse of the acquire semaphore. Null handles are
     * compacted out of both lists, the same rule the deferred path applies.
     */
    private String submitPreRecorded(MemoryStack stack, long commandBuffer, long[] waitSemaphores,
            long[] signalSemaphores) {
        org.lwjgl.vulkan.VkSubmitInfo submit = org.lwjgl.vulkan.VkSubmitInfo.calloc(stack).sType$Default()
                .pCommandBuffers(stack.pointers(commandBuffer));
        int waitCount = 0;
        if (waitSemaphores != null) {
            for (long semaphore : waitSemaphores) {
                if (semaphore != VK_NULL_HANDLE) {
                    waitCount++;
                }
            }
        }
        if (waitCount > 0) {
            // Compact straight into the stack buffers (PERF-SCOUT6 E-2): the heap arrays this used to
            // stage through were per-call garbage on the present path.
            LongBuffer waits = stack.mallocLong(waitCount);
            IntBuffer stages = stack.mallocInt(waitCount);
            int slot = 0;
            for (long semaphore : waitSemaphores) {
                if (semaphore != VK_NULL_HANDLE) {
                    waits.put(slot, semaphore);
                    stages.put(slot, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT);
                    slot++;
                }
            }
            submit.waitSemaphoreCount(waitCount)
                    .pWaitSemaphores(waits)
                    .pWaitDstStageMask(stages);
        }
        int signalCount = 0;
        if (signalSemaphores != null) {
            for (long semaphore : signalSemaphores) {
                if (semaphore != VK_NULL_HANDLE) {
                    signalCount++;
                }
            }
        }
        if (signalCount > 0) {
            LongBuffer signals = stack.mallocLong(signalCount);
            int slot = 0;
            for (long semaphore : signalSemaphores) {
                if (semaphore != VK_NULL_HANDLE) {
                    signals.put(slot, semaphore);
                    slot++;
                }
            }
            submit.pSignalSemaphores(signals);
        }
        this.context.facet$flushBatchedSubmits(VulkanContext.FlushSubmitCaller.PRESENT);
        long fence = VK_NULL_HANDLE;
        if (!FRESH_SEMAPHORES && waitCount > 0) {
            fence = prepareAcquireWaitFence(stack, waitSemaphores[0]);
            if (fence == -1L) {
                return "present image: could not prepare the acquire wait fence";
            }
        }
        VulkanContext.rawPresentSubmits++;
        int result = this.context.queueAccess().submit(this.context.queue(), submit, fence);
        return result == VK_SUCCESS ? null : "present image: vkQueueSubmit failed with " + result;
    }

    /**
     * Looks up (creating if absent) and resets the fence tracking GPU completion of the submission
     * that waits on {@code acquireSemaphore}. Returns {@code VK_NULL_HANDLE} if the semaphore is not
     * in the pool, or {@code -1L} on Vulkan fence creation/reset failure.
     */
    private long prepareAcquireWaitFence(MemoryStack stack, long acquireSemaphore) {
        if (this.acquireSemaphores == null || acquireSemaphore == VK_NULL_HANDLE) {
            return VK_NULL_HANDLE;
        }
        if (this.acquireWaitFences.length < this.acquireSemaphores.length) {
            this.acquireWaitFences = java.util.Arrays.copyOf(this.acquireWaitFences, this.acquireSemaphores.length);
        }
        for (int slot = 0; slot < this.acquireSemaphores.length; slot++) {
            if (this.acquireSemaphores[slot] != acquireSemaphore) continue;
            long fence = this.acquireWaitFences[slot];
            if (fence == VK_NULL_HANDLE) {
                LongBuffer handle = stack.mallocLong(1);
                if (vkCreateFence(this.context.device(),
                        org.lwjgl.vulkan.VkFenceCreateInfo.calloc(stack).sType$Default(), null, handle) != VK_SUCCESS) {
                    return -1L;
                }
                this.acquireWaitFences[slot] = fence = handle.get(0);
            } else if (vkResetFences(this.context.device(), fence) != VK_SUCCESS) {
                return -1L;
            }
            return fence;
        }
        return VK_NULL_HANDLE;
    }

    /**
     * {@return how a queue drain before cleanup must be treated}: "destroy" when the queue confirmed idle, "destroy-
     * device-lost" when the device is gone (the objects went with it, and a wait cannot confirm anything), "preserve"
     * when the drain could not be confirmed.
     * <p>
     * Audit #368: {@code discardPreRecorded} and {@code delete} called {@code vkQueueWaitIdle} and destroyed the command
     * pool and semaphores whatever it returned, so a wait that failed - pending commands still pending - was followed by
     * freeing the objects those commands might be referenced from. A lost device is not the same case as a failed wait and
     * is not folded into it.
     */
    /**
     * {@return whether a present result leaves the semaphore it waited on signalled with no
     * disposal} (BH16-2). The successes consumed the wait, and each classified error hands the
     * semaphore to a disposal that destroys it - out-of-date and surface-lost to the rebuild /
     * surface recreation, device-lost to a dead device. Every other error keeps the swapchain
     * in service with the wait never enqueued, so the binary semaphore the frame's submission
     * signalled stays signalled; the branch that sees such a result must replace the semaphore
     * (see {@link #replaceRenderFinishedSemaphore}) before the next frame signals it again
     * (VUID-vkQueueSubmit-pSignalSemaphores-00067). Pure, so the boundary is the one the
     * contract tests pin.
     */
    static boolean presentWaitSemaphoreStranded(int presented) {
        return presented != VK_SUCCESS && presented != VK_SUBOPTIMAL_KHR
                && presented != VK_ERROR_OUT_OF_DATE_KHR && presented != VK_ERROR_SURFACE_LOST_KHR
                && presented != VK_ERROR_DEVICE_LOST;
    }

    /**
     * {@return what a present attempt must do when a stage after the acquire fails}: "present" only when every stage
     * succeeded, "retire" when the image was acquired but could not be presented.
     * <p>
     * Core Vulkan has no way to hand an acquired image back (the release entry points are extensions, and this renderer
     * holds to the 1.2 baseline), so the acquisition is recovered by retiring the swapchain: the next frame rebuilds it and
     * every image it handed out is reclaimed with it. Audit #367 found the failure branches simply returning, which leaks
     * one acquired image per occurrence and leaves the acquire semaphore's signal/wait ownership undecided.
     */
    /**
     * {@return whether a live present borrow is untouched by this frame}: no pass of this frame
     * recorded with the borrowed image attached, as the target's explicit borrowed-written fact
     * reports. The acquire semaphore's state is carried only for the audit line: it is consumed by
     * the first submission after the borrow whatever image that submission touches (an owned-image
     * sampling submission consumed it in the measured pause-open frame), so it must never decide
     * this predicate. Such an untouched image still holds a freshly
     * acquired swapchain image's undefined content and must never be presented (#1494: the
     * one pure-black frame measured at pause-open). Pure extraction of the decision the direct
     * present makes, so the contract test can execute it device-free.
     */
    static boolean facet$borrowPresentUntouched(boolean borrowLive, long unconsumedAcquireSemaphore,
            boolean borrowedWritten) {
        return borrowLive && !borrowedWritten;
    }

    static String presentStageDisposition(boolean acquired, boolean recorded, boolean submitted) {
        if (!acquired) {
            return "present";
        }
        return submitted && recorded ? "present" : "retire";
    }

    /**
     * The four-stage form of {@link #presentStageDisposition(boolean, boolean, boolean)}, for an attempt
     * whose submission succeeded and whose present call itself then failed (the direct present's lender
     * refusal): the submission has already signalled render-finished, and a present that never runs never
     * waits it, so the present stage counts as a failure like the earlier ones.
     */
    static String presentStageDisposition(boolean acquired, boolean recorded, boolean submitted,
            boolean presented) {
        if (!acquired) {
            return "present";
        }
        return recorded && submitted && presented ? "present" : "retire";
    }

    /** Acquisitions retired instead of presented because a later stage failed. */
    private long abandonedAcquisitions;

    /** {@return how many acquisitions were retired rather than presented, for the verification line}. */
    public long abandonedAcquisitions() {
        return this.abandonedAcquisitions;
    }

    /** Retires the swapchain after an acquired image could not be presented, so the leak does not accumulate. */
    private void abandonAcquiredImage(String why) {
        this.abandonedAcquisitions++;
        if (this.abandonedAcquisitions <= 4) {
            System.out.println("[Facet] FACET_SWAPCHAIN_ACQUIRE_ABANDONED " + why
                    + " (the swapchain is retired; the next frame rebuilds it)");
        }
        // The image cannot be presented, and core Vulkan cannot release it; retiring the swapchain recovers every image
        // it handed out, which is the only recovery the 1.2 baseline offers. The retirement is a rebuild request the
        // backend consumes at the next ensureSwapchain - the outOfDate flag alone was read by no production code, so
        // the "next frame rebuilds it" line above used to describe a mechanism that did not exist (bughunt LANE-05 #1).
        this.outOfDate = true;
        facet$noteRebuildNeeded("an acquired image was retired unpresented");
        drainForCleanup("abandoned acquired image");
    }

    static String cleanupDecision(int waitResult) {
        if (waitResult == VK_SUCCESS) {
            return "destroy";
        }
        if (waitResult == VK_ERROR_DEVICE_LOST) {
            return "destroy-device-lost";
        }
        return "preserve";
    }

    /** Direct presents whose layout transition was folded directly into the frame command buffer. */
    private long foldedPresentTransitions;

    /**
     * Applies any non-success verdicts produced asynchronously by the submit/present worker that
     * match this swapchain generation. Verdicts from an earlier, already-retired generation are
     * discarded cleanly so a stale out-of-date never triggers a spurious rebuild.
     */
    private void facet$consumeAsyncPresentVerdicts() {
        java.util.List<AsyncPresentSubmitter.Verdict> verdicts = this.context.facet$drainAsyncPresentVerdicts();
        if (verdicts.isEmpty()) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            for (AsyncPresentSubmitter.Verdict v : verdicts) {
                if (v.submitFailure != null) {
                    facet$notePresentDeviceLost("async direct present submit");
                    continue;
                }
                if (v.swapchainHandle != this.swapchain) {
                    continue;
                }
                int asyncPresented = v.presentResult;
                if (asyncPresented == VK_SUBOPTIMAL_KHR || asyncPresented == VK_ERROR_OUT_OF_DATE_KHR) {
                    this.outOfDate = true;
                    if (asyncPresented == VK_ERROR_OUT_OF_DATE_KHR) {
                        facet$noteRebuildNeeded("the async direct present reported the swapchain out of date");
                    }
                }
                if (asyncPresented == VK_ERROR_SURFACE_LOST_KHR) {
                    this.surfaceLost = true;
                }
                if (asyncPresented == VK_ERROR_DEVICE_LOST) {
                    facet$notePresentDeviceLost("the async direct present");
                }
                if (presentWaitSemaphoreStranded(asyncPresented) && v.renderFinishedSemaphore != VK_NULL_HANDLE) {
                    replaceRenderFinishedSemaphore(stack, v.renderFinishedSemaphore);
                }
            }
        }
    }

    /** Waits for the next image without keeping the present worker out of the swapchain while it waits. */
    private int acquireNextImage(long semaphore, IntBuffer index) {
        return this.context.presentEngine().swapchainAccess().acquire(timeout -> vkAcquireNextImageKHR(
                this.context.device(), this.swapchain, timeout, semaphore, VK_NULL_HANDLE, index));
    }

    /** Drains the queue before cleanup; a drain that is not confirmed idle is reported and the caller keeps its handles. */
    private boolean drainForCleanup(String what) {
        this.context.facet$awaitAsyncPresentIdle();
        int result = this.context.queueAccess().waitIdle(this.context.queue());
        String decision = cleanupDecision(result);
        if ("preserve".equals(decision)) {
            this.unconfirmedDrains++;
            if (this.unconfirmedDrains <= 4) {
                System.out.println("[Facet] FACET_SWAPCHAIN_DRAIN_UNCONFIRMED what=" + what + " result=" + result
                        + " - the handles are preserved rather than destroyed");
            }
            return false;
        }
        if ("destroy-device-lost".equals(decision)) {
            this.deviceLostDrains++;
        }
        return true;
    }

    /** Drains that could not confirm the queue idle, so their handles were preserved. */
    private long unconfirmedDrains;

    /** Drains that returned device-lost, where cleanup still proceeds because the device took the objects with it. */
    private long deviceLostDrains;

    /** {@return the drain counters, for the verification line}. */
    public String drainCensus() {
        return "unconfirmed=" + this.unconfirmedDrains + " deviceLost=" + this.deviceLostDrains;
    }

    /** Drops the recorded blit set - both the normal buffers and the initialization variants (item 515, B2):
     * the queue is drained first because a previous present may still read them. */
    private void discardPreRecorded() {
        discardPreRecordedTransitions();
        this.preRecordedSourceImage = VK_NULL_HANDLE;
        this.preRecordedSwapchain = VK_NULL_HANDLE;
        this.preRecordedBlits = new long[0];
        this.preRecordedInitBlits = new long[0];
        if (this.presentBlitPool != VK_NULL_HANDLE && drainForCleanup("present blit pool")) {
            vkDestroyCommandPool(this.context.device(), this.presentBlitPool, null);
            this.presentBlitPool = VK_NULL_HANDLE;
        }
    }

    /** {@return the VkSurfaceKHR this swapchain presents to}, or 0 once it has been detached or destroyed. */
    public long surfaceHandle() {
        return this.surface;
    }

    /** {@return the native window handle the surface was built from}; a rebuild may only reuse the surface for the same window. */
    public long nativeWindowHandle() {
        return this.nativeWindowHandle;
    }

    /**
     * Hands the surface to the caller without destroying it, so the next swapchain for the same window can adopt it.
     * <p>
     * Rebuilding used to destroy the surface and create an identical one on the same wl_surface. Under Wayland that
     * leaves Mesa's explicit-sync bookkeeping for the surface pointing at a destroyed protocol object, and the next
     * present attaches a buffer without an acquire point: sway answers with
     * {@code wp_linux_drm_syncobj_surface_v1 error 4} and closes the connection, which ends the session. The surface
     * belongs to the window, not to the swapchain, so it survives a rebuild.
     */
    public long detachSurface() {
        long detached = this.surface;
        this.surface = VK_NULL_HANDLE;
        return detached;
    }

    /**
     * Hands the swapchain itself to the next one, which names it as its {@code oldSwapchain} and keeps it until its own
     * first frames are out. Destroying it first leaves the window with nothing to show, which is a black flash.
     */
    long detachSwapchain() {
        long detached = this.swapchain;
        this.swapchain = VK_NULL_HANDLE;
        return detached;
    }

    /** The swapchain this one replaced, still holding the picture on the window; see {@link #detachSwapchain}. */
    private long previous;
    private int previousKeptFor;
    private static final int PREVIOUS_KEPT_FOR = 3;

    /** Once per presented frame or loading tick, on the client thread. */
    private void releasePreviousWhenReplaced() {
        if (this.previous != VK_NULL_HANDLE && ++this.previousKeptFor > PREVIOUS_KEPT_FOR) {
            releasePrevious();
        }
    }

    private void releasePrevious() {
        if (this.previous != VK_NULL_HANDLE) {
            vkDestroySwapchainKHR(this.context.device(), this.previous, null);
            this.previous = VK_NULL_HANDLE;
        }
    }

    public void delete() {
        delete(false);
    }

    /**
     * The surface-lost teardown: the form of {@link #delete()} the recreation path must use, because
     * its contract differs from cleanup's. The drain decision still gates everything a pending
     * submission may reference - the semaphores, the views and the pre-recorded blits are preserved
     * on an unconfirmed drain exactly as #368 requires - but the swapchain and its surface are
     * destroyed regardless of the drain's answer. On this path preserving them is not a safe
     * state: the caller discards this wrapper and recreates from the window, so a surface that
     * outlives the drop stays connected to the native window behind a discarded reference, and
     * every recreation attempt is refused VK_ERROR_NATIVE_WINDOW_IN_USE_KHR with nothing left
     * that could ever release it. The pair is safe to destroy on a lost surface:
     * VK_ERROR_SURFACE_LOST_KHR is the presentation engine's own statement that it has disengaged
     * from the surface - the present that returned it was the last one the engine accepted on it -
     * and submissions reference the images, the views and the semaphores, never the swapchain or
     * the surface; only presents do. The wait's non-success, non-device-lost results are memory
     * errors of the wait call itself, which has no timeout and answers success whenever the queue
     * is actually idle, so they do not evidence work still running against a surface the system
     * has already torn down.
     */
    public void deleteForSurfaceRecreation() {
        delete(true);
    }

    private void delete(boolean surfaceRecreation) {
        // The lending contract ends with the generation, drained or not: a handle lent from these images must
        // never be presented after this object starts tearing them down (lanechat #8830).
        if (this.context.presentEngine() != null) {
            this.context.presentEngine().retireSwapchain();
        }
        // S5-D1 (review condition 1): a batch the frame boundary held for the present must reach the
        // queue before the drain below - the drain only waits for submitted work, and the images,
        // views and transition pool destroyed past it are what the held entries name.
        facet$flushBatchedBeforeDestroy();
        boolean drained = drainForCleanup("delete");
        if (!drained && !surfaceRecreation) {
            // The queue could not be confirmed idle: destroying the pool, the semaphores or the views would free objects
            // a pending submission may still reference. They are held instead (#368), which is a leak at a moment the
            // device is already not answering, and never a use-after-free.
            return;
        }
        if (drained) {
            for (long fence : this.acquireWaitFences) {
                if (fence != VK_NULL_HANDLE) vkDestroyFence(this.context.device(), fence, null);
            }
            this.acquireWaitFences = new long[0];
            if (!this.freshSemaphorePool.isEmpty()) {
                for (Long semaphore : this.freshSemaphorePool) {
                    vkDestroySemaphore(this.context.device(), semaphore.longValue(), null);
                }
                this.freshSemaphorePool.clear();
            }
            if (this.renderFinishedSemaphores != null) {
                for (long semaphore : this.renderFinishedSemaphores) {
                    vkDestroySemaphore(this.context.device(), semaphore, null);
                }
                this.renderFinishedSemaphores = null;
            }
            if (this.acquireSemaphores != null) {
                for (long semaphore : this.acquireSemaphores) {
                    vkDestroySemaphore(this.context.device(), semaphore, null);
                }
                this.acquireSemaphores = null;
                this.acquireSemaphoreOwnerImage = null;
                this.acquireSemaphoreCursor = 0;
            }
            if (this.acquireSemaphore != VK_NULL_HANDLE) {
                // The queue is drained first: the semaphore may still be referenced by a pending present.
                vkDestroySemaphore(this.context.device(), this.acquireSemaphore, null);
                this.acquireSemaphore = VK_NULL_HANDLE;
            }
            for (long view : this.views) {
                if (view != VK_NULL_HANDLE) {
                    vkDestroyImageView(this.context.device(), view, null);
                }
            }
            this.views = new long[0];
            this.images = new long[0];
            // The per-image initialization flags live and die with the images they describe (item 515).
            this.imageInitialized = null;
            this.imageInitializationFailed = null;
        }
        releasePrevious();
        if (this.swapchain != VK_NULL_HANDLE) {
            vkDestroySwapchainKHR(this.context.device(), this.swapchain, null);
            this.swapchain = VK_NULL_HANDLE;
        }
        if (this.surface != VK_NULL_HANDLE) {
            vkDestroySurfaceKHR(this.context.instance(), this.surface, null);
            // Nulled like every other handle this method destroys: left set, a second delete() destroyed the same
            // surface again and a detachSurface() after delete() handed the dead handle back as reusable
            // (bughunt LANE-05 #2).
            this.surface = VK_NULL_HANDLE;
        }
        if (drained) {
            discardPreRecorded();
            // The alpha fill's pipeline outlives idle drains by design (see
            // presentAlphaFillDraw); with the blit buffers that name it discarded and the
            // queue drained, this is the one point destroying it is safe.
            if (this.presentAlphaFillDraw != null) {
                this.presentAlphaFillDraw.destroyIdle();
                this.presentAlphaFillDraw = null;
            }
        }
    }

    /**
     * {@code VkSurfaceCapabilitiesKHR.currentExtent} carries this value (as an unsigned 32-bit number) when the
     * surface does not dictate a size, and the swapchain then has to be created inside
     * {@code minImageExtent..maxImageExtent} from the application's own request. Named rather than written as
     * {@code -1} at the comparison, because the sentinel is a specific bit pattern and the next reader should not
     * have to know that a signed -1 means {@code 0xFFFFFFFF} here.
     */

    /**
     * {@return one line saying what the surface offered and what was requested, so a leg can reconcile the two}.
     * <p>
     * The acceptance for BH-18 is a measurement rather than a source reading: the numbers the surface reports and the
     * numbers that went into {@code vkCreateSwapchainKHR}, side by side, with every place they differ named.
     */
    public String offeredVersusRequested() {
        return this.surfaceOffer + " requested[" + this.reconciliation + "]";
    }

    /**
     * Cached answer of {@link #matchesSurfaceExtent}, with the inputs it was computed for.
     * <p>
     * The query is called once per frame from the present path and {@code vkGetPhysicalDeviceSurfaceCapabilitiesKHR}
     * measured as one of the client thread's larger native frames (JFR: 108 samples against 32 before the window-size
     * cache landed). The answer only changes when the window changes size, so it is recomputed when the framebuffer
     * size arguments differ from the cached ones - which is what a real resize changes, on the very next frame - and
     * otherwise at most every {@link #SURFACE_EXTENT_CACHE_NANOS}, so a compositor that resizes without touching the
     * framebuffer cannot leave the answer stale for more than that interval.
     */
    private static final long SURFACE_EXTENT_CACHE_NANOS = 100_000_000L;
    private int extentCacheFramebufferWidth = Integer.MIN_VALUE;
    private int extentCacheFramebufferHeight = Integer.MIN_VALUE;
    private long extentCacheNanos;
    private boolean extentCacheMatches;

    /**
     * Whether the extent a fresh swapchain would get still equals this one's.
     * <p>
     * Called once per frame from the present path: a real window resize changes the surface's current extent, and
     * relying on the driver to report out-of-date at an acquire leaves the stale extent on the window for frames or
     * forever - the resize harness's compositor never reports it. The framebuffer size arguments are only the
     * fallback for a surface that pins no extent; a pinned one answers for itself.
     */
    public boolean matchesSurfaceExtent(int framebufferWidth, int framebufferHeight) {
        releasePreviousWhenReplaced();
        long now = System.nanoTime();
        if (framebufferWidth == this.extentCacheFramebufferWidth
                && framebufferHeight == this.extentCacheFramebufferHeight
                && now - this.extentCacheNanos < SURFACE_EXTENT_CACHE_NANOS) {
            return this.extentCacheMatches;
        }
        boolean matches = queryMatchesSurfaceExtent(framebufferWidth, framebufferHeight);
        this.extentCacheFramebufferWidth = framebufferWidth;
        this.extentCacheFramebufferHeight = framebufferHeight;
        this.extentCacheNanos = now;
        this.extentCacheMatches = matches;
        return matches;
    }

    private boolean queryMatchesSurfaceExtent(int framebufferWidth, int framebufferHeight) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            SwapchainCreateArguments.Surface offer = surfaceOffer(stack);
            if (offer == null) {
                return true;
            }
            // The same pure decision the creation path uses, so "would a fresh swapchain get this extent" cannot
            // disagree with "what extent does a fresh swapchain get".
            int[] extent = SwapchainCreateArguments.extentOf(offer, framebufferWidth, framebufferHeight);
            return extent[0] == this.width && extent[1] == this.height;
        }
    }

    /**
     * {@return the surface's current offer (its pinned extent when it has one, and its extent limits), or
     * null when the capabilities query failed}. The one reader of the raw capabilities for the extent
     * decisions, so the cached per-frame check and the loading present's live check cannot drift apart.
     */
    private SwapchainCreateArguments.Surface surfaceOffer(MemoryStack stack) {
        VkSurfaceCapabilitiesKHR capabilities = VkSurfaceCapabilitiesKHR.calloc(stack);
        if (vkGetPhysicalDeviceSurfaceCapabilitiesKHR(this.context.physicalDevice(), this.surface,
                capabilities) != VK_SUCCESS) {
            return null;
        }
        SwapchainCreateArguments.Surface offer = new SwapchainCreateArguments.Surface();
        offer.currentExtentWidth = Integer.toUnsignedLong(capabilities.currentExtent().width());
        offer.currentExtentHeight = Integer.toUnsignedLong(capabilities.currentExtent().height());
        offer.minExtentWidth = capabilities.minImageExtent().width();
        offer.minExtentHeight = capabilities.minImageExtent().height();
        offer.maxExtentWidth = capabilities.maxImageExtent().width();
        offer.maxExtentHeight = capabilities.maxImageExtent().height();
        return offer;
    }

    private boolean createSwapchain(int requestedWidth, int requestedHeight, List<String> reasons) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSurfaceCapabilitiesKHR capabilities = VkSurfaceCapabilitiesKHR.calloc(stack);
            int result = vkGetPhysicalDeviceSurfaceCapabilitiesKHR(this.context.physicalDevice(), this.surface,
                    capabilities);
            if (result != VK_SUCCESS) {
                reasons.add("vkGetPhysicalDeviceSurfaceCapabilitiesKHR returned " + result);
                return false;
            }
            IntBuffer count = stack.mallocInt(1);
            // Both phases checked (audit #349): a failed count query leaves count undefined, so allocating from it is
            // a wild allocation; a failed or incomplete list query means the buffer is not the offer.
            result = vkGetPhysicalDeviceSurfaceFormatsKHR(this.context.physicalDevice(), this.surface, count, null);
            if (result != VK_SUCCESS) {
                reasons.add("vkGetPhysicalDeviceSurfaceFormatsKHR (count) returned " + result);
                return false;
            }
            int formatCount = count.get(0);
            if (formatCount <= 0) {
                reasons.add("the surface offered no formats to enumerate");
                return false;
            }
            VkSurfaceFormatKHR.Buffer formats = VkSurfaceFormatKHR.calloc(formatCount, stack);
            count.put(0, formatCount);
            result = vkGetPhysicalDeviceSurfaceFormatsKHR(this.context.physicalDevice(), this.surface, count, formats);
            if (result != VK_SUCCESS && result != VK_INCOMPLETE) {
                reasons.add("vkGetPhysicalDeviceSurfaceFormatsKHR (list) returned " + result);
                return false;
            }
            // VK_INCOMPLETE means the offer shrank mid-query: the written prefix is still the honest subset.
            int formatsWritten = Math.min(count.get(0), formatCount);
            if (formatsWritten <= 0) {
                reasons.add("the surface format query filled no entries");
                return false;
            }
            List<String> availableFormats = new ArrayList<>();
            // The surface's format list as (format, colourSpace) pairs, which is what the pure selection function
            // takes; the list itself is still enumerated into the argument summary below (BH-18: what was offered and
            // what was chosen, one line).
            int[] offeredFormats = new int[formatsWritten * 2];
            for (int i = 0; i < formatsWritten; i++) {
                offeredFormats[i * 2] = formats.get(i).format();
                offeredFormats[i * 2 + 1] = formats.get(i).colorSpace();
                availableFormats.add(String.valueOf(formats.get(i).format()));
            }

            result = vkGetPhysicalDeviceSurfacePresentModesKHR(this.context.physicalDevice(), this.surface, count, null);
            if (result != VK_SUCCESS) {
                reasons.add("vkGetPhysicalDeviceSurfacePresentModesKHR (count) returned " + result);
                return false;
            }
            int modeCount = count.get(0);
            if (modeCount <= 0) {
                reasons.add("the surface offered no present modes to enumerate");
                return false;
            }
            IntBuffer modes = stack.mallocInt(modeCount);
            count.put(0, modeCount);
            result = vkGetPhysicalDeviceSurfacePresentModesKHR(this.context.physicalDevice(), this.surface, count, modes);
            if (result != VK_SUCCESS && result != VK_INCOMPLETE) {
                reasons.add("vkGetPhysicalDeviceSurfacePresentModesKHR (list) returned " + result);
                return false;
            }
            int modesWritten = Math.min(count.get(0), modeCount);
            if (modesWritten <= 0) {
                reasons.add("the present-mode query filled no entries");
                return false;
            }
            boolean mailbox = false;
            boolean immediate = false;
            boolean fifo = false;
            StringBuilder supported = new StringBuilder();
            this.presentModesOffered = "";
            for (int i = 0; i < modesWritten; i++) {
                int mode = modes.get(i);
                if (mode == VK_PRESENT_MODE_MAILBOX_KHR) {
                    mailbox = true;
                } else if (mode == VK_PRESENT_MODE_IMMEDIATE_KHR) {
                    immediate = true;
                } else if (mode == VK_PRESENT_MODE_FIFO_KHR) {
                    fifo = true;
                }
                if (supported.length() > 0) {
                    supported.append(',');
                }
                supported.append(presentModeName(mode));
            }

            // The contract in one place. An explicit present-mode request (the settings
            // screen's three-way Present Mode) names one mode and falls back along its own
            // chain; without one, VSync on asks for FIFO (the only mode the spec requires
            // every surface to offer, and what VSync means) and VSync off asks for MAILBOX,
            // then IMMEDIATE, falling back to FIFO - every fallback named and counted
            // rather than silently ignored. The -Dfacet.vulkan.vsync override speaks the
            // boolean contract, so it suppresses the explicit request while it is set.
            String requested;
            String fallback = null;
            Integer explicitMode = VSYNC_OVERRIDE == null ? presentModeRequested : null;
            if (explicitMode != null && explicitMode.intValue() == VK_PRESENT_MODE_FIFO_KHR) {
                requested = "explicit(FIFO)";
                this.presentMode = VK_PRESENT_MODE_FIFO_KHR;
            } else if (explicitMode != null && explicitMode.intValue() == VK_PRESENT_MODE_MAILBOX_KHR) {
                requested = "explicit(MAILBOX)";
                if (mailbox) {
                    this.presentMode = VK_PRESENT_MODE_MAILBOX_KHR;
                } else if (immediate) {
                    this.presentMode = VK_PRESENT_MODE_IMMEDIATE_KHR;
                    fallback = "the surface does not offer MAILBOX, so the low-latency request"
                            + " presents immediately instead of dropping to the newest frame";
                    PRESENT_MODE_FALLBACKS.incrementAndGet();
                } else {
                    this.presentMode = VK_PRESENT_MODE_FIFO_KHR;
                    fallback = "the surface offers neither MAILBOX nor IMMEDIATE, so frames are queued"
                            + " at the display rate even though a low-latency mode was asked for";
                    PRESENT_MODE_FALLBACKS.incrementAndGet();
                }
            } else if (explicitMode != null && explicitMode.intValue() == VK_PRESENT_MODE_IMMEDIATE_KHR) {
                requested = "explicit(IMMEDIATE)";
                if (immediate) {
                    this.presentMode = VK_PRESENT_MODE_IMMEDIATE_KHR;
                } else if (mailbox) {
                    this.presentMode = VK_PRESENT_MODE_MAILBOX_KHR;
                    fallback = "the surface does not offer IMMEDIATE, so the unsynced request"
                            + " presents the newest frame instead of presenting at once";
                    PRESENT_MODE_FALLBACKS.incrementAndGet();
                } else {
                    this.presentMode = VK_PRESENT_MODE_FIFO_KHR;
                    fallback = "the surface offers neither IMMEDIATE nor MAILBOX, so frames are queued"
                            + " at the display rate even though an unsynced mode was asked for";
                    PRESENT_MODE_FALLBACKS.incrementAndGet();
                }
            } else if (vsyncRequested()) {
                requested = "vsync-on(FIFO)";
                this.presentMode = VK_PRESENT_MODE_FIFO_KHR;
            } else if (mailbox) {
                requested = "vsync-off(MAILBOX|IMMEDIATE)";
                this.presentMode = VK_PRESENT_MODE_MAILBOX_KHR;
            } else if (immediate) {
                requested = "vsync-off(MAILBOX|IMMEDIATE)";
                this.presentMode = VK_PRESENT_MODE_IMMEDIATE_KHR;
            } else {
                requested = "vsync-off(MAILBOX|IMMEDIATE)";
                this.presentMode = VK_PRESENT_MODE_FIFO_KHR;
                fallback = "the surface offers neither MAILBOX nor IMMEDIATE, so frames are queued at the display"
                        + " rate even though VSync is off";
                PRESENT_MODE_FALLBACKS.incrementAndGet();
            }
            this.builtForRequestRevision = VSYNC_REQUEST_REVISION.get();
            this.presentModesOffered = supported.toString().trim();
            presentModeLine = "requested=" + requested + " chosen=" + presentModeName(this.presentMode)
                    + " supported=[" + supported + "]" + (fallback == null ? "" : " fallback=[" + fallback + "]")
                    + " fallbacks=" + PRESENT_MODE_FALLBACKS.get()
                    + " changes=" + PRESENT_MODE_CHANGES.get()
                    + " vsyncOption=" + vsyncRequested() + " pushed=" + (vsyncRequested != null) + " fifoOffered=" + fifo
                    + " size=" + requestedWidth + "x" + requestedHeight;
            System.out.println("[Facet] FACET_PRESENT_MODE " + presentModeLine);

            // BH-18: the decision is one pure function of the surface's numbers (SwapchainCreateArguments.select),
            // so the contract can be checked with synthetic inputs and the checked function is the one that runs here.
            SwapchainCreateArguments.Surface surfaceOfferValues = new SwapchainCreateArguments.Surface();
            surfaceOfferValues.minImageCount = capabilities.minImageCount();
            surfaceOfferValues.maxImageCount = capabilities.maxImageCount();
            surfaceOfferValues.supportedUsage = capabilities.supportedUsageFlags();
            surfaceOfferValues.supportedCompositeAlpha = capabilities.supportedCompositeAlpha();
            surfaceOfferValues.currentExtentWidth = Integer.toUnsignedLong(capabilities.currentExtent().width());
            surfaceOfferValues.currentExtentHeight = Integer.toUnsignedLong(capabilities.currentExtent().height());
            surfaceOfferValues.minExtentWidth = capabilities.minImageExtent().width();
            surfaceOfferValues.minExtentHeight = capabilities.minImageExtent().height();
            surfaceOfferValues.maxExtentWidth = capabilities.maxImageExtent().width();
            surfaceOfferValues.maxExtentHeight = capabilities.maxImageExtent().height();
            surfaceOfferValues.supportedTransforms = capabilities.supportedTransforms();
            surfaceOfferValues.currentTransform = capabilities.currentTransform();
            // The Android answer is the runtime's, not the surface attempt's platform name: a swapchain
            // rebuilt on a reused surface is named "reused-surface" here, and the pre-transform rule must
            // not silently revert on exactly the rebuilds an orientation change produces. androidRuntime()
            // is the same detection instance creation used to enable VK_KHR_android_surface.
            surfaceOfferValues.androidSurface = VulkanContext.androidRuntime();
            surfaceOfferValues.formats = offeredFormats;
            // The transfer-only argument is the live #422 (a) decision (see presentTransferOnlyFor):
            // false on every driver but the AMD proprietary one, where the generation is created
            // transfer-only and the composed present serves it. The last argument is
            // preferFrameFormat: a direct-present generation in the frame's own format is the
            // only one whose images the frame may borrow as its render target.
            SwapchainCreateArguments.Result choice =
                    SwapchainCreateArguments.select(surfaceOfferValues, requestedWidth, requestedHeight,
                            desiredImageCount(), presentTransferOnly(), true);
            if (choice.refusal != null) {
                // The one classification the caller acts on: a pinned 0x0 extent is a wait, carried on the
                // outcome rather than in the reason text, so the creation escalation never has to re-read
                // the sentence to know a minimised window is not a refusing surface.
                this.creationAwaitingSurfaceSize = choice.awaitingSurfaceSize;
                reasons.add(choice.refusal + " (surface offered formats " + availableFormats + ")");
                return false;
            }
            // BH-18's measurement, assembled from the same surface values the decision used: what the surface offered
            // beside what was requested, with the reconciliation the pure function produced. Printed on stdout (a
            // leg's console survives when the diagnostics list is never dumped) and carried in describe() for the
            // report.
            this.surfaceOffer = "surface-offer: minImages=" + surfaceOfferValues.minImageCount
                    + " maxImages=" + (choice.imagesUnlimited
                            ? "unlimited(0)" : Integer.toString(surfaceOfferValues.maxImageCount))
                    + " usage=0x" + Integer.toHexString(surfaceOfferValues.supportedUsage)
                    + " compositeAlpha=0x" + Integer.toHexString(surfaceOfferValues.supportedCompositeAlpha)
                    + " currentExtent=" + (choice.extentFromSurface
                            ? choice.width + "x" + choice.height : "unspecified(0xFFFFFFFF)")
                    + " minExtent=" + surfaceOfferValues.minExtentWidth + "x" + surfaceOfferValues.minExtentHeight
                    + " maxExtent=" + surfaceOfferValues.maxExtentWidth + "x" + surfaceOfferValues.maxExtentHeight
                    + " transform=0x" + Integer.toHexString(capabilities.currentTransform())
                    + " supportedTransforms=0x" + Integer.toHexString(capabilities.supportedTransforms())
                    + " preTransform=0x" + Integer.toHexString(choice.preTransform)
                    + " presentModesOffered=[" + this.presentModesOffered + "]"
                    + " offeredFormats=" + availableFormats;
            this.reconciliation = choice.describe();
            this.format = choice.format;
            this.colorSpace = choice.colorSpace;
            this.width = choice.width;
            this.height = choice.height;
            int imageCount = choice.imageCount;
            boolean imageCountClamped = choice.imageCountClamped;
            boolean imagesUnlimited = choice.imagesUnlimited;
            int swapchainUsage = choice.usage;
            String droppedUsage = choice.droppedUsage;
            int compositeAlpha = choice.compositeAlpha;
            String alphaNote = choice.alphaNote;
            String formatNote = choice.formatNote;
            String imageCountNote = choice.imageCountNote;
            String extentNote = choice.extentNote;

            VkSwapchainCreateInfoKHR create = VkSwapchainCreateInfoKHR.calloc(stack).sType$Default()
                    .surface(this.surface)
                    .minImageCount(imageCount)
                    .imageFormat(this.format)
                    .imageColorSpace(this.colorSpace)
                    .imageExtent(e -> e.set(this.width, this.height))
                    .imageArrayLayers(1)
                    .imageUsage(swapchainUsage)
                    // Exclusive sharing: there is only one queue family here, and the spec requires CONCURRENT to
                    // list at least two distinct families (VUID-VkSwapchainCreateInfoKHR-imageSharingMode-01278).
                    .imageSharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .queueFamilyIndexCount(0)
                    .pQueueFamilyIndices(stack.mallocInt(1))
                    // The pure function's decision (BH-18's seat), not the raw capability: on the Android
                    // path this is IDENTITY when the surface offers it, so the compositor - not a
                    // declaration the unrotated frame cannot honour - carries the surface's rotation.
                    .preTransform(choice.preTransform)
                    .compositeAlpha(compositeAlpha)
                    .presentMode(this.presentMode)
                    .clipped(true)
                    .oldSwapchain(this.previous);
            LongBuffer handle = stack.mallocLong(1);
            // The argument values are recorded next to the call: LWJGL's generated checks throw a
            // NullPointerException when a buffer it considers required is null, and a bare frame list does not say
            // which one. Everything LWJGL could dereference is logged with its value here.
            this.argumentSummary = "create-info: surface=" + this.surface + " minImages=" + create.minImageCount()
                    + " imageCountClamped=" + imageCountClamped + " imageCountNote=[" + imageCountNote
                    + "] droppedOptionalUsage=[" + droppedUsage + "] surfaceAlphaNote=" + alphaNote
                    + " formatNote=[" + formatNote + "] extentNote=[" + extentNote + "]"
                    + " offeredFormats=" + availableFormats
                    + " format=" + create.imageFormat() + " colourSpace=" + create.imageColorSpace()
                    + " extent=" + create.imageExtent().width() + "x" + create.imageExtent().height()
                    + " layers=" + create.imageArrayLayers() + " usage=" + create.imageUsage()
                    + " sharing=" + create.imageSharingMode() + " queueFamilies=" + create.queueFamilyIndexCount()
                    + " queueFamilyPtr=" + (create.pQueueFamilyIndices() == null ? "null" : "set")
                    + " transform=" + create.preTransform() + " compositeAlpha=" + create.compositeAlpha()
                    + " presentMode=" + create.presentMode() + " clipped=" + create.clipped()
                    + " oldSwapchain=" + create.oldSwapchain() + " next=" + (create.pNext() == 0L ? "null" : "set")
                    + " swapchainOut=" + handle.remaining();
            // The summary goes into the reason list before the call: if the call throws (or fails), the swapchain
            // object is discarded and nothing else would carry the arguments the next attempt needs.
            reasons.add("arguments: " + this.argumentSummary);
            // A null allocator is the correct way to ask for the implementation's default; a zeroed
            // VkAllocationCallbacks is invalid (its function pointers must be non-null) and the driver dereferenced
            // them, which crashed the client.
            // BH-18: print the argument summary when the creation *succeeds*. It used to reach a log only inside the
            // probe-failure message, so the chosen image count, usage set, composite alpha and format were measurable
            // only when the call failed - and "the fields are set in the source" is not a measurement of the surface's
            // values. One line per swapchain, including the ones recreated by a VSync change or an out-of-date surface.
            // The stdout line carries the offer as well as the request (BH-18): a leg's console is the artifact that
            // survives even when the renderer's diagnostics list is never dumped, and "what the surface offered beside
            // what was requested" is the acceptance - the request alone cannot be reconciled with anything.
            System.out.println("[Facet] FACET_SWAPCHAIN " + offeredVersusRequested()
                    + " | " + this.argumentSummary + " semaphorePoolRollbacks=" + semaphorePoolRollbacks);
            result = vkCreateSwapchainKHR(this.context.device(), create, null, handle);
            if (result == VK_ERROR_SURFACE_LOST_KHR) {
                // Issue #950: classified on the outcome so create() retries once from re-read
                // native handles and the backend treats a repeat as a wait, not a refusal.
                this.creationSurfaceLost = true;
            }
            if (result == VK_ERROR_FORMAT_NOT_SUPPORTED) {
                // Issue #1881: classified on the outcome so the backend bounds this refusal
                // separately - the answer is a property of the selected device and this surface,
                // not a transient state the next present can outwait.
                this.creationFormatNotSupported = true;
            }
            if (result != VK_SUCCESS) {
                reasons.add("vkCreateSwapchainKHR returned " + result + " (formats " + availableFormats + ") ["
                        + this.argumentSummary + "]");
                return false;
            }
            this.swapchain = handle.get(0);

            // A dedicated count buffer: LWJGL's argument check requires a null image buffer to come with a count of
            // zero, and the buffer used for the format and present-mode queries still holds their count.
            IntBuffer actualImageCount = stack.mallocInt(1);
            result = vkGetSwapchainImagesKHR(this.context.device(), this.swapchain, actualImageCount, null);
            if (result != VK_SUCCESS) {
                reasons.add("vkGetSwapchainImagesKHR (count) returned " + result);
                return false;
            }
            int countImages = actualImageCount.get(0);
            if (countImages <= 0) {
                reasons.add("the new swapchain reported no images");
                return false;
            }
            LongBuffer imageHandles = stack.mallocLong(countImages);
            actualImageCount.put(0, countImages);
            result = vkGetSwapchainImagesKHR(this.context.device(), this.swapchain, actualImageCount, imageHandles);
            if (result != VK_SUCCESS && result != VK_INCOMPLETE) {
                reasons.add("vkGetSwapchainImagesKHR (list) returned " + result);
                return false;
            }
            int imagesWritten = Math.min(actualImageCount.get(0), countImages);
            if (imagesWritten <= 0) {
                reasons.add("the swapchain image query filled no handles");
                return false;
            }
            this.images = new long[imagesWritten];
            boolean createViews = imageViewsWanted(swapchainUsage);
            this.views = createViews ? new long[imagesWritten] : new long[0];
            for (int i = 0; i < this.images.length; i++) {
                this.images[i] = imageHandles.get(i);
                if (createViews) {
                    org.lwjgl.vulkan.VkImageViewCreateInfo view = org.lwjgl.vulkan.VkImageViewCreateInfo.calloc(stack)
                            .sType$Default()
                            .image(this.images[i])
                            .viewType(VK_IMAGE_VIEW_TYPE_2D)
                            .format(this.format);
                    view.subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
                    LongBuffer viewHandle = stack.mallocLong(1);
                    if (vkCreateImageView(this.context.device(), view, null, viewHandle) != VK_SUCCESS) {
                        reasons.add("could not create a view for swapchain image " + i);
                        return false;
                    }
                    this.views[i] = viewHandle.get(0);
                }
            }
            this.imageInitialization = beginDeferredImageInitialization(swapchainUsage);
            System.out.println("[Facet] FACET_SWAPCHAIN_INIT " + this.imageInitialization);
            // The generation is fixed: the present engine takes ownership of the lending contract from here
            // (lanechat #8830). It copies the arrays, so the fields above stay this class's own record; the
            // borrow handles it lends name these images and views without owning them.
            if (this.context.presentEngine() != null) {
                this.context.presentEngine().adoptSwapchain(this.swapchain, this.images, this.views, this.format,
                        swapchainUsage);
            }
            return true;
        }
    }

    /**
     * {@return whether a swapchain created with this usage may be given defined content at creation}.
     * <p>
     * The clear is a transfer, so it needs the same TRANSFER_DST bit the present blit itself needs: a surface that
     * does not offer it cannot be blitted to either, and the dropped bit is already named in the argument summary.
     * Pure, so the contract can be checked without a device.
     */
    static boolean imageInitializationWanted(int usage) {
        return (usage & VK_IMAGE_USAGE_TRANSFER_DST_BIT) != 0;
    }

    /**
     * Fixes this generation's initialization state now that its images are known: fresh all-false flags sized
     * to the real image count, the wanted verdict computed once from the usage, and the counters back at zero.
     * <p>
     * Item 515: until 2026-11-19 this point also submitted a bulk clear of every image. No image
     * has been acquired yet at creation, so touching them here is outside any ownership period - the
     * validation layer reported {@code UNASSIGNED-non-acquired-swapchain-image-used} once per image (item
     * 514). The clear itself moved into the present path: each image's first recorded present submits the
     * initialization variant of the pre-recorded blit (design B2, {@link #preRecordedPresentBlit}); this
     * method only declares the deferral.
     *
     * @return the declaration, for {@link #describe()} and the console line
     */
    private String beginDeferredImageInitialization(int usage) {
        this.imageInitialized = newInitializationFlags(this.images.length);
        this.imageInitializationFailed = newInitializationFlags(this.images.length);
        this.imageInitializationWanted = imageInitializationWanted(usage);
        this.imageInitializationFailures = 0;
        this.imagesInitializedCount = 0;
        this.imageInitializationAnomalies = 0;
        if (!this.imageInitializationWanted) {
            return "skipped: the surface offered no TRANSFER_DST usage, so no clear could be recorded";
        }
        return "deferred: per-image initialization at first acquire (images=" + this.images.length + ")";
    }

    /**
     * {@return a fresh flag array of {@code count} entries, all false; a non-positive count gives an empty
     * array}. Pure, so the generation setup can be checked without a device (design section 3.7).
     */
    static boolean[] newInitializationFlags(int count) {
        return new boolean[Math.max(0, count)];
    }

    /**
     * {@return whether the image at {@code imageIndex} still needs its initialization variant}. Pure. A skipped
     * generation ({@code wanted} false) never needs one - that is the creation-time skip semantics, kept
     * unchanged (condition (c)). A null array or an out-of-range index is not judged "needed": the present
     * path takes the normal buffer then instead of clearing on a guess, and the bare-present branch, which
     * cannot fall back to an overwriting blit, refuses such an image outright.
     */
    static boolean initializationNeeded(boolean[] flags, boolean wanted, int imageIndex) {
        if (!wanted || flags == null || imageIndex < 0 || imageIndex >= flags.length) {
            return false;
        }
        return !flags[imageIndex];
    }

    /**
     * {@return whether the initialization variant of the image at {@code imageIndex} has a recorded
     * failure}. Pure; a null array or an out-of-range index has no recorded failure.
     */
    static boolean initializationFailed(boolean[] failed, int imageIndex) {
        return failed != null && imageIndex >= 0 && imageIndex < failed.length && failed[imageIndex];
    }

    /**
     * Marks an image initialized at the moment its initialization variant is confirmed submitted (item 515,
     * design B2).
     * <p>
     * A swapchain image's content is undefined until something writes it. The present blit is normally that
     * something, but it writes the frame image's content - and a frame the renderer has not fully written (the
     * first frames after a rebuild at world join are the reported case) passes its own undefined regions through
     * to the screen. On AMD hardware undefined image content characteristically appears as purple blocks (issue
     * #422: random purple squares on the loading screen when joining a world). The variant's opaque-black
     * clear, recorded before the blit inside the same submission, means no image this swapchain owns can ever
     * be presented undefined, whatever the frame that later fills it does. The frame target's own images carry
     * the same rule at their first acquire ({@code GllessFrameTarget}'s {@code neverCleared}); the swapchain's
     * images were the ones without it.
     * <p>
     * The flag is set only at the confirmation point design section 3.6 fixes - {@code submitPreRecorded}'s
     * success - never at recording
     * time, so a recorded-but-unsubmitted variant cannot leave the flag claiming content the image does not
     * hold (the BH-26 lesson). The {@code FACET_SWAPCHAIN_IMAGE_INIT} line is printed here, at confirmation,
     * so the V3 gate reconciliation counts exactly the images whose initialization is confirmed.
     */
    private void markImageInitialized(int imageIndex) {
        boolean[] flags = this.imageInitialized;
        if (flags == null || imageIndex < 0 || imageIndex >= flags.length) {
            // Generation and array disagree, which the construction makes impossible; count it rather than
            // marking an image on a guess. The count reaches describe().
            this.imageInitializationAnomalies++;
            if (this.imageInitializationAnomalies <= MAX_IMAGE_INIT_LOG_LINES) {
                System.out.println("[Facet] FACET_SWAPCHAIN_IMAGE_INIT anomaly: image=" + imageIndex
                        + " flags=" + (flags == null ? "null" : Integer.toString(flags.length))
                        + " images=" + this.images.length);
            }
            return;
        }
        flags[imageIndex] = true;
        if (this.imageInitializationFailed != null
                && imageIndex < this.imageInitializationFailed.length) {
            this.imageInitializationFailed[imageIndex] = false;
        }
        this.imagesInitializedCount++;
        System.out.println("[Facet] FACET_SWAPCHAIN_IMAGE_INIT image=" + imageIndex
                + " initialized=" + this.imagesInitializedCount + "/" + flags.length);
    }

    /** Records a failed initialization variant: the flag stays unset, the failure is counted and bounded-logged. */
    private void recordImageInitializationFailure(int imageIndex, String reason) {
        this.imageInitializationFailures++;
        boolean[] failed = this.imageInitializationFailed;
        if (failed != null && imageIndex >= 0 && imageIndex < failed.length) {
            failed[imageIndex] = true;
        }
        if (this.imageInitializationFailures <= MAX_IMAGE_INIT_LOG_LINES) {
            System.out.println("[Facet] FACET_SWAPCHAIN_IMAGE_INIT failed image=" + imageIndex
                    + " failures=" + this.imageInitializationFailures + ": " + reason
                    + " (the flag stays unset; the variant is retried at the next present of this image)");
        }
    }

    /**
     * Records an opaque-black clear of a single image that is already in TRANSFER_DST - the clear the
     * initialization variant inserts before its blit (item 515, design B2). The colour is the one the retired
     * creation-time bulk clear and B1's one-shot clear used. No barrier is recorded here: the caller has just
     * transitioned the image to TRANSFER_DST, which is the layout the clear requires.
     */
    private void recordOpaqueBlackClear(MemoryStack stack, VkCommandBuffer commands, long image) {
        VkClearColorValue color = VkClearColorValue.calloc(stack);
        color.float32(0, 0.0f);
        color.float32(1, 0.0f);
        color.float32(2, 0.0f);
        color.float32(3, 1.0f);
        VkImageSubresourceRange.Buffer range = VkImageSubresourceRange.calloc(1, stack);
        range.get(0).aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
        vkCmdClearColorImage(commands, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, color, range);
    }

    /**
     * {@return whether VkImageViews should be created for swapchain images with {@code usage}}.
     * <p>
     * Per {@code VUID-VkImageViewCreateInfo-image-04441}, creating a {@code VkImageView} on an image whose usage
     * includes only transfer bits (no {@code COLOR_ATTACHMENT}/{@code SAMPLED}/{@code STORAGE}) is invalid. The
     * native present path only blits and clears swapchain images and never binds swapchain image views.
     */
    static boolean imageViewsWanted(int usage) {
        return (usage & VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT) != 0;
    }

    /**
     * {@return the source pipeline stage for {@link #transitionToTransferDst}}.
     * <p>
     * The acquire semaphore is waited at {@code ALL_COMMANDS_BIT} (which includes {@code TRANSFER_BIT} but does not
     * block {@code TOP_OF_PIPE_BIT}), so using {@code TRANSFER_BIT} chains the {@code UNDEFINED -> TRANSFER_DST}
     * layout transition strictly after acquire completes (issue #422 (a)).
     */
    static int transferDstEntrySrcStage() {
        return VK_PIPELINE_STAGE_TRANSFER_BIT;
    }

    /** Records a TRANSFER_WRITE -> TRANSFER_WRITE barrier on a swapchain image already in TRANSFER_DST_OPTIMAL. */
    private void recordTransferWriteToWriteBarrier(MemoryStack stack, VkCommandBuffer commands, long image) {
        VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
        barrier.get(0).sType$Default()
                .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                .newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .image(image);
        barrier.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
        BackendCallCounters.noteBarrier();
        vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null,
                null, barrier);
    }

    private void transitionToTransferDst(MemoryStack stack, VkCommandBuffer commands, long image) {
        VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
        barrier.get(0).sType$Default()
                .srcAccessMask(0)
                .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                .newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .image(image);
        barrier.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
        BackendCallCounters.noteBarrier();
        vkCmdPipelineBarrier(commands, transferDstEntrySrcStage(), VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null,
                null, barrier);
    }

    private void transitionToPresent(MemoryStack stack, VkCommandBuffer commands, long image) {
        VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
        barrier.get(0).sType$Default()
                .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                .dstAccessMask(0)
                .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                .newLayout(VK_IMAGE_LAYOUT_PRESENT_SRC_KHR)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .image(image);
        barrier.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
        BackendCallCounters.noteBarrier();
        vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, null,
                null, barrier);
    }
}
