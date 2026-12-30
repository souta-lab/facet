package org.soutalab.facet.vulkan;

/**
 * The present and swapchain cluster, extracted from {@code VulkanBackendAdapter} (refactoring plan R10,
 * seam 4 of item 704: the head and tail partial cluster of the frame-target region, about 870 lines).
 * <p>
 * What lives here is the swapchain's life cycle at the head of the region - the rebuild handover, the
 * lost-surface drop, the held presented-image dumps' forwarding, the lazy creation and its escalation
 * verdict, and the one-shot probe - and the present path at its tail: the window's render-pass begin
 * info, the present entry and its body, the frame dumps the present writes, the event poll that replaces
 * the game's own swap, and the presented-image accessors. The region's middle (the target state, the
 * statistics and census summaries, the push census and the debug mirrors) is not a unit and stays on the
 * backend, as do the present counters and the swapchain field itself: their readers are the whole
 * renderer, so this class reads them through the backend. The state that was already local to this
 * cluster (the kept surface, the cached window-begin struct) moved with the code. Every entry the rest
 * of the renderer calls keeps its name and signature on the backend as a delegating door, so no caller
 * changed. The swap-point accounting ({@code swapPoint*}) also lives here: it measures this present path,
 * and its one writer outside it (the boundary flush's share) reaches it through the backend's S3-b E6 added the published-frame-texture machinery
 * (publication, the layout transition walk, the stale-name prune, the pair-recreation scan) and the swapchain
 * seat supply to this cluster; the backend keeps delegating doors for the publication entries.
 * {@code presentSwapchain} field.
 */
final class PresentSwapchain {

    private final FrameCoordinator frame;
    private final Lane2ImmediateRecorder funnel;
    private GllessFrameTarget preAcquireHookTarget;
    VulkanBackendAdapter seatOwner;

    PresentSwapchain(FrameCoordinator frame, Lane2ImmediateRecorder funnel) {
        this.frame = frame;
        this.funnel = funnel;
    }

    /**
     * Swap-point wall-clock accounting, in nanos: {@code facet$presentFrame} runs between updateRenderer's end and
     * the window swap, outside every {@code FramePassTimings} bracket. A frame-interval gap that survives the bracket
     * split needs these to say whether the present (acquire, blit submit, queue present) or the boundary flush owns
     * the time.
     */
    long swapPointNanos;
    long swapPointFlushNanos;
    long swapPointWorstNanos;
    long swapPointCalls;
    /** The three blocks inside a present call that are not the swapchain stages themselves. */
    long swapPointImageNanos;
    /** The image ring of the swap-point accounting; its size is the backend's {@code DISTRIBUTION_SAMPLES}, shared with the submit-to-fence ring that stayed there. */
    final long[] swapPointImageRing = new long[FrameCoordinator.DISTRIBUTION_SAMPLES];
    private int swapPointImageRingAt;
    int swapPointImageRingCount;
    long swapPointDumpNanos;
    long swapPointPollNanos;

    private void facet$noteSwapPointImage(long nanos) {
        this.swapPointImageRing[this.swapPointImageRingAt] = nanos;
        this.swapPointImageRingAt = (this.swapPointImageRingAt + 1) % FrameCoordinator.DISTRIBUTION_SAMPLES;
        if (this.swapPointImageRingCount < FrameCoordinator.DISTRIBUTION_SAMPLES) {
            this.swapPointImageRingCount++;
        }
    }

    /** A surface kept across a rebuild: it belongs to the window, and recreating it breaks Wayland's explicit sync. */
    private long reusableSurface;

    /** Slow-present println budget (see FrameCoordinator.SLOW_FRAME_PRINT_LIMIT): FACET_PRESENT_SLOW
     * fires on every present past 50 ms during a sustained stall, and the stdout write amplifies the
     * tail frames it reports. The present timing itself stays measured and summarised elsewhere. */
    private int presentSlowPrints;
    private long reusableSurfaceWindow;
    /** The swapchain last shown on {@link #reusableSurface}; it keeps its picture up until the next one presents. */
    private long replacedSwapchain;

    /** The surface of a window without a size, waiting to be given one. */
    private final SizelessSurface sizelessSurface = new SizelessSurface();
    private SizelessSurface.Driver sizelessSurfaceDriver;

    private SizelessSurface.Driver sizelessSurfaceDriver() {
        if (this.sizelessSurfaceDriver == null) {
            this.sizelessSurfaceDriver = VulkanSwapchain.sizelessSurfaceDriver(frame.context);
        }
        return this.sizelessSurfaceDriver;
    }

    /** Destroys a surface still waiting for its window's size; the device is going away. */
    void releaseSizelessSurface() {
        this.sizelessSurface.release(sizelessSurfaceDriver());
    }

    /**
     * A surface-lost drop is waiting for its recreation: set by the drop, cleared by the creation
     * that lands. While it stands, a creation that stops on the in-use result is waiting for the
     * window the system is still tearing down, not refused (see
     * {@link VulkanSwapchain#creationWaitsForWindow(boolean, boolean)}).
     */
    private boolean surfaceRecreationPending;

    /**
     * When the open surface-loss episode began (nanoTime), or 0 when none is open. Set by the
     * creation that waits on SURFACE_LOST, cleared by the creation that lands. While it stands,
     * a terminal supported=0 waits with it instead of refusing: issue #950's #957 retest showed
     * the loss lands in exactly one creation and the next nineteen read supported=0 on every
     * attempt, so keying the wait on the loss and the supported=0 sharing one creation let the
     * escalation tear the session down about 21 s in. The wait is bounded by
     * {@link VulkanSwapchain#SURFACE_LOSS_EPISODE_WAIT_MILLIS}; past it the refusal resumes.
     */
    private long surfaceLossEpisodeStartNanos;

    /** A request is owned by the window, not the replaceable swapchain wrapper. */
    private void releaseSwapchainForRebuild() {
        frame.context.facet$awaitAsyncPresentIdle();
        funnel.pendingPresentedDumps.addAll(funnel.swapchain.takePendingPresentedImageDumps());
        long window = FacetWindow.sdl() ? FacetWindow.sdlWindowPointer() : 0L;
        if (window != 0L && funnel.swapchain.nativeWindowHandle() == window) {
            // Same window: hand the surface over instead of destroying it. Destroying and recreating it on the same
            // wl_surface is what produced wp_linux_drm_syncobj_surface_v1 error 4 on the first present after a resize,
            // and sway closes the connection on it.
            this.reusableSurface = funnel.swapchain.detachSurface();
            this.reusableSurfaceWindow = window;
            this.replacedSwapchain = funnel.swapchain.detachSwapchain();
        }
        funnel.swapchain.delete();
        funnel.swapchain = null;
        // Write serials are local to the old wrapper. Retain completed frame bindings,
        // but do not mistake the new wrapper's serial 1 for an already observed write.
        funnel.seenDumpWriteSerialByName.clear();
    }

    /**
     * Drops the swapchain WITHOUT handing its surface over to the next one.
     * <p>
     * The counterpart of {@link #releaseSwapchainForRebuild()} for a lost surface: the handover exists because a
     * surface belongs to its window, but a lost surface is dead - adopting it would rebuild every new swapchain on
     * the same dead handle and fail forever (bughunt LANE-05 #5). The recreation teardown
     * ({@link VulkanSwapchain#deleteForSurfaceRecreation()}) destroys the surface with the swapchain even when the
     * queue drain cannot be confirmed - the plain {@code delete()} preserves both behind this discarded reference
     * in that case, and a preserved surface stays connected to the window, so the recreation below could only ever
     * be refused as in use. The creation below builds a fresh surface from the window, and until it lands the
     * recreation is pending: an in-use answer in that window is the lost window still being torn down, not a
     * refusal (the 2026-12-03 15:03 run, where 124 such answers inside one second reached the escalation).
     */
    private void dropSwapchainAndSurface() {
        funnel.pendingPresentedDumps.addAll(funnel.swapchain.takePendingPresentedImageDumps());
        funnel.swapchain.deleteForSurfaceRecreation();
        funnel.swapchain = null;
        this.surfaceRecreationPending = true;
        funnel.seenDumpWriteSerialByName.clear();
    }

    private void forwardPendingPresentedDumps() {
        if (funnel.swapchain == null) {
            return;
        }
        java.util.Iterator<java.nio.file.Path> requests = funnel.pendingPresentedDumps.iterator();
        while (requests.hasNext()) {
            java.nio.file.Path held = requests.next();
            funnel.swapchain.requestPresentedImageDump(held);
            funnel.presentedDumpPath = held;
            requests.remove();
            System.out.println("[Facet] FACET_PRESENTED_DUMP_HELD path=" + held
                    + " (forwarded after swapchain creation/rebuild)");
        }
    }

    /**
     * Creates the swapchain if it does not exist yet, and reports why when it cannot.
     * <p>
     * It used to be created as a side effect of the diagnostic probe, which meant turning the probe off silently turned
     * the frame present off with it - a run that looked validation-clean because it presented nothing. Anything that
     * needs to present calls this instead, so the probe is only a probe.
     * <p>
     * This is the full form - rebuild consumption, then existence - and its callers are the ones that run before any
     * borrow is taken (the borrow path, the probe), where consuming a generation change is safe because the borrow is
     * acquired after it. The swap point splits the two halves instead ({@link #ensureSwapchainForPresent()} at its
     * head, {@link #consumeSwapchainRebuild()} after its present attempt): the frame it presents already holds its
     * borrow by then.
     */
    boolean ensureSwapchain() {
        consumeSwapchainRebuildVerdicts();
        return ensureSwapchainExists(true);
    }

    /**
     * The swap point's own ensure, at the head of {@code facet$presentFrameBody}: existence only, no rebuild
     * consumption. The frame that body is about to present holds a borrow of the current generation, so consuming a
     * generation change here would drop that generation under the borrow before the drain, the frame-buffer finish
     * and the present attempt have run - the ordering R-06 removes (VUID-vkQueueSubmit-pCommandBuffers-00070, and
     * the transition frame's VUID-vkCmdDrawIndexed-renderPass-02684). The consumption runs at the end of the same
     * body instead, after the present attempt ({@link #consumeSwapchainRebuild()}).
     */
    private boolean ensureSwapchainForPresent() {
        return ensureSwapchainExists(false);
    }

    /**
     * Consumes the swapchain's own rebuild verdicts: the present-mode staleness and the {@code rebuildDecision}
     * verdicts. The drops are idempotent - a verdict whose swapchain is already gone consumes nothing - so a
     * consumption that follows one in the same frame is a no-op.
     */
    private void consumeSwapchainRebuildVerdicts() {
        stopLoadingBackground();
        // The VSync option changed since this swapchain was built (task-56): the present mode is a creation parameter,
        // so the only way to honour it is a new swapchain. Dropping it here routes the rebuild through exactly the
        // path an out-of-date surface takes - the acquire semaphores, the per-image render-finished semaphores and the
        // image ownership all belong to the swapchain object and are recreated with it, which is why this is safe to
        // do between frames and not mid-acquire.
        if (funnel.swapchain != null && funnel.swapchain.presentModeStale()) {
            frame.reports.record("the VSync option changed: dropping the swapchain so the present mode is rebuilt"
                    + " requested=" + org.soutalab.facet.vulkan.VulkanSwapchain.vsyncRequested()
                    + " previous=[" + funnel.swapchain.presentModeSummary() + "]");
            releaseSwapchainForRebuild();
            frame.submissionStatistics.notePresentModeRebuilds();
        }
        // The swapchain's own verdicts, consumed by the places that own the drop (the ensure, and the swap point's
        // end step): an out-of-date acquire or present, a retired acquisition and a presenter failure all
        // used to set a flag no production code read, so the rebuild they asked for never happened - an out-of-date
        // whose cause was not an extent change presented-failed every frame forever, and retired acquisitions
        // leaked an image each until the acquire blocked for good (bughunt LANE-05 #1). A lost surface is the
        // stronger verdict and is decided first: its surface must not be handed over to the next swapchain.
        if (funnel.swapchain != null) {
            String decision = org.soutalab.facet.vulkan.VulkanSwapchain.rebuildDecision(
                    funnel.swapchain.surfaceLost(), funnel.swapchain.rebuildNeeded());
            if ("recreate-surface".equals(decision)) {
                frame.reports.record("the surface was lost (VK_ERROR_SURFACE_LOST_KHR): dropping the swapchain and its"
                        + " surface so both are recreated");
                dropSwapchainAndSurface();
                frame.submissionStatistics.noteSurfaceLostRebuilds();
            } else if ("rebuild".equals(decision)) {
                frame.reports.record("the swapchain asked for a rebuild (" + funnel.swapchain.rebuildReason()
                        + "): dropping it so it is rebuilt");
                releaseSwapchainForRebuild();
                frame.submissionStatistics.noteOutOfDateRebuilds();
            }
        }
    }

    /**
     * The swap point's rebuild consumption (R-06): the verdict drops and the extent drop, in the ensure's own
     * order, run by {@code facet$presentFrameBody} after the present attempt and before the next frame's borrow
     * is taken. A swapchain dropped here is not recreated here - the borrow that follows in the same body creates
     * it through the full ensure, and a swap point that takes no borrow leaves it to the next ensure, exactly as a
     * rebuild consumed inside {@link #ensureSwapchain()} leaves it to that call's own creation step.
     */
    private void consumeSwapchainRebuild() {
        if (frame != null) {
            frame.workerDetectedSwapchainRebuild = false;
        }
        if (funnel.swapchain == null) {
            return;
        }
        if (frame != null) {
            frame.flushDeferredFrameAndAwaitIdle("swapchain-rebuild");
        }
        consumeSwapchainRebuildVerdicts();
        if (funnel.swapchain == null) {
            return;
        }
        int[] drawable = funnel.cachedWindowFramebufferSize();
        if (drawable[0] > 0 && drawable[1] > 0) {
            dropSwapchainOnExtentMismatch(drawable[0], drawable[1]);
        }
    }

    /** Drops the swapchain when the surface would give a fresh one a different extent. The caller guarantees one exists. */
    private void dropSwapchainOnExtentMismatch(int framebufferWidth, int framebufferHeight) {
        // The size the surface would give a fresh swapchain is the authority, not the driver's out-of-date report.
        // The check used to be gated on frameId, which only advances at a world frame boundary
        // (captureWorldSnapshot) - so a window that was resized while the menu was up (which is what a real launch
        // does: the window is created small and then sized to the display) kept the swapchain from its first
        // present. The present blit is bottom-anchored and never scaled, so it then showed the frame's lower left
        // clipped by the smaller swapchain: measured on the user's own session, the menu appeared shifted with its
        // right side and logo cut off, and going fullscreen did not change it. A present-time check costs one
        // surface-capabilities query per presented frame and is what makes the swapchain follow the window.
        // The rebuild is back to unconditional: the Wayland rejection was not the new swapchain but SDL's own
        // window swap presenting on the same wl_surface (stubbed in FacetGllessSdlSwapTransformer), so a resize
        // can keep following the window at full resolution.
        if (!funnel.swapchain.matchesSurfaceExtent(framebufferWidth, framebufferHeight)) {
            frame.reports.record("the surface extent no longer matches the " + funnel.swapchain.width() + "x"
                    + funnel.swapchain.height() + " swapchain (window framebuffer is " + framebufferWidth
                    + "x" + framebufferHeight + "), rebuilding it");
            releaseSwapchainForRebuild();
        }
    }

    private void stopLoadingBackground() {
        if (this.seatOwner != null) {
            this.seatOwner.loadingSurface.stopBackground();
        }
    }

    private static volatile boolean displayGetWindowResolved;
    private static volatile java.lang.reflect.Method displayGetWindowMethod;

    /**
     * Resolves and caches {@code org.lwjgl.opengl.Display.getWindow()} so swapchain creation does not
     * pay {@code Class.forName} + {@code getMethod} repeatedly.
     */
    static java.lang.reflect.Method cachedDisplayGetWindowMethod() {
        if (!displayGetWindowResolved) {
            java.lang.reflect.Method resolved = null;
            try {
                Class<?> display = Class.forName("org.lwjgl.opengl.Display");
                resolved = display.getMethod("getWindow");
            } catch (ReflectiveOperationException | LinkageError ignored) {
                // Fall through: Display is absent or lacks getWindow in this environment.
            }
            displayGetWindowMethod = resolved;
            displayGetWindowResolved = true;
        }
        return displayGetWindowMethod;
    }

    private static long resolveCurrentWindowHandle() {
        // Under the GL-less window there is no current context to ask, so the handle comes from Display - the same
        // GLFW window either way. Reflective because facet-vulkan does not depend on the lwjglxx shim.
        //
        // On Cleanroom 0.7 the window is SDL's and the GLFW class is not on the runtime classpath at all: the call
        // below is a NoClassDefFoundError there, so SDL answers first and the GLFW branch is never reached.
        long window = FacetWindow.sdl() ? FacetWindow.sdlWindowPointer()
                : org.lwjgl.glfw.GLFW.glfwGetCurrentContext();
        if (window == 0L) {
            java.lang.reflect.Method getWindow = cachedDisplayGetWindowMethod();
            if (getWindow != null) {
                try {
                    window = ((Long) getWindow.invoke(null)).longValue();
                } catch (ReflectiveOperationException | LinkageError ignored) {
                    // Fall through: no window means no swapchain.
                }
            }
        }
        return window;
    }

    private boolean ensureSwapchainExists(boolean consumeExtentMismatch) {
        // Every client-thread present starts here, and the loading screen's worker may hold the window.
        stopLoadingBackground();
        // Steady-state fast path: when a live swapchain already exists, skip the per-frame window-handle
        // lookup (and its reflective Display.getWindow() fallback under GL-less mode) unless an extent
        // mismatch actually drops the swapchain and forces recreation below.
        if (funnel.swapchain != null) {
            int[] drawable = funnel.cachedWindowFramebufferSize();
            int framebufferWidth = drawable[0];
            int framebufferHeight = drawable[1];
            if (framebufferWidth <= 0 || framebufferHeight <= 0) {
                // A minimised window has no drawable: the swapchain stays as it is and the frame swaps through GL.
                funnel.presentSkipReason = "window has no drawable size";
                return false;
            }
            if (consumeExtentMismatch) {
                dropSwapchainOnExtentMismatch(framebufferWidth, framebufferHeight);
            }
            if (funnel.swapchain != null) {
                forwardPendingPresentedDumps();
                return true;
            }
        }
        long window = resolveCurrentWindowHandle();
        if (window == 0L) {
            frame.reports.record("swapchain unavailable: no current " + (FacetWindow.sdl() ? "SDL" : "GLFW") + " window");
            return false;
        }
        // Through the cached read: this runs on every present (and every frame that ensures the swapchain), and
        // glfwGetFramebufferSize on X11 is a server round-trip - JFR put it at 1.4% of the client thread's samples with
        // this as one of its two callers. The cache is dropped when the game's own framebuffer reports a different size,
        // and the surface capabilities below remain the authority on what a fresh swapchain would be given, so a resize
        // is still seen on the first frame after it.
        int[] drawable = funnel.cachedWindowFramebufferSize();
        int framebufferWidth = drawable[0];
        int framebufferHeight = drawable[1];
        if (framebufferWidth <= 0 || framebufferHeight <= 0) {
            // A minimised window has no drawable: the swapchain stays as it is and the frame swaps through GL.
            funnel.presentSkipReason = "window has no drawable size";
            return false;
        }
        if (this.sizelessSurface.stillWaiting(window, sizelessSurfaceDriver())) {
            funnel.presentSkipReason = "surface reports no size yet";
            return false;
        }
        java.util.List<String> reasons = new java.util.ArrayList<String>();
        long adopt = window == this.reusableSurfaceWindow ? this.reusableSurface : this.sizelessSurface.take();
        this.reusableSurface = 0L;
        this.reusableSurfaceWindow = 0L;
        VulkanSwapchain.CreationOutcome creationOutcome = new VulkanSwapchain.CreationOutcome();
        if (adopt != 0L) {
            creationOutcome.previousSwapchain = this.replacedSwapchain;
            this.replacedSwapchain = 0L;
        }
        funnel.swapchain = VulkanSwapchain.create(frame.context, window, framebufferWidth, framebufferHeight, reasons, adopt,
                creationOutcome);
        if (funnel.swapchain != null) {
            this.surfaceRecreationPending = false;
            this.surfaceLossEpisodeStartNanos = 0L;
            funnel.swapchainCreationEscalation.recordSuccess();
            org.soutalab.facet.vulkan.FacetFramePacing.setFifoPacing(funnel.swapchain.presentModeIsFifo());
        }
        forwardPendingPresentedDumps();
        if (funnel.swapchain == null) {
            if (org.soutalab.facet.vulkan.VulkanSwapchain.creationWaitsForWindow(creationOutcome.windowInUse,
                    this.surfaceRecreationPending)) {
                // A wait, not a refused creation, for the same reason as the surface-size wait below:
                // the surface-lost teardown has released everything this process holds on the window,
                // so the in-use result names the window itself, which the system is still tearing
                // down (the 2026-12-03 15:03 run: the app paused, the surface was lost, and every
                // recreation attempt inside the same second answered in-use with the EGL release
                // reporting its surface already dead). Feeding those answers to the escalation
                // crashed the process about a second after the surface loss, before the window
                // could come back; the frame is skipped, creation is retried on the next present,
                // and the escalation is left untouched.
                funnel.presentSkipReason = "window still in use after the surface loss";
                if (!funnel.pendingPresentedDumps.isEmpty()) {
                    // Held, as on the other wait path: the next successful creation still serves the request.
                    frame.reports.record("presented-image dump held while swapchain creation waits for the window: "
                            + funnel.pendingPresentedDumps + " (" + reasons + ")");
                }
                frame.reports.record("swapchain creation waiting: the window is still in use after the surface loss: "
                        + reasons);
                return false;
            }
            if (creationOutcome.surfaceLost) {
                // A wait, not a refused creation (issue #950): vkCreateSwapchainKHR answered
                // SURFACE_LOST even after create()'s pump-and-recreate retry, so the compositor is
                // still replacing the window's surface. The state clears by itself; feeding it to
                // the escalation would crash a session whose window is about to come back. Retry on
                // the next present, escalation untouched - the awaitingSurfaceSize shape.
                funnel.presentSkipReason = "surface lost at swapchain creation";
                if (!funnel.pendingPresentedDumps.isEmpty()) {
                    frame.reports.record("presented-image dump held while swapchain creation waits out "
                            + "the surface loss: " + funnel.pendingPresentedDumps + " (" + reasons + ")");
                }
                frame.reports.record("swapchain creation waiting: the surface was lost at creation: " + reasons);
                if (this.surfaceLossEpisodeStartNanos == 0L) {
                    this.surfaceLossEpisodeStartNanos = System.nanoTime();
                }
                System.out.println("[Facet] FACET_SWAPCHAIN_SURFACE_LOST_WAIT " + reasons);
                return false;
            }
            long surfaceLossEpisodeAgeMillis = this.surfaceLossEpisodeStartNanos == 0L ? -1L
                    : (System.nanoTime() - this.surfaceLossEpisodeStartNanos) / 1_000_000L;
            if (org.soutalab.facet.vulkan.VulkanSwapchain.creationWaitsInSurfaceLossEpisode(
                    creationOutcome.presentUnsupported, surfaceLossEpisodeAgeMillis)) {
                // The sticky half of the wait above (issue #950, #957 retest): this creation met no
                // loss of its own - every attempt read supported=0 on a surface the compositor had
                // already left behind - but the episode the loss opened is still running, so this
                // is the same dead-surface state, not the BH-19 refusal. Creation is retried on the
                // next present and the escalation is left untouched until the episode ages out or
                // a creation lands.
                funnel.presentSkipReason = "present unsupported inside a surface-loss episode";
                if (!funnel.pendingPresentedDumps.isEmpty()) {
                    frame.reports.record("presented-image dump held while swapchain creation waits out "
                            + "the surface-loss episode: " + funnel.pendingPresentedDumps + " (" + reasons + ")");
                }
                frame.reports.record("swapchain creation waiting: present unsupported inside a "
                        + "surface-loss episode (ageMs=" + surfaceLossEpisodeAgeMillis + "): " + reasons);
                System.out.println("[Facet] FACET_SWAPCHAIN_SURFACE_LOST_WAIT episodeAgeMs="
                        + surfaceLossEpisodeAgeMillis + " " + reasons);
                return false;
            }
            if (surfaceLossEpisodeAgeMillis > org.soutalab.facet.vulkan.VulkanSwapchain
                    .SURFACE_LOSS_EPISODE_WAIT_MILLIS) {
                // The episode aged out without a creation landing: the supported=0 below is the
                // refusal again, and the next loss opens a fresh episode.
                this.surfaceLossEpisodeStartNanos = 0L;
            }
            if (creationOutcome.awaitingSurfaceSize) {
                this.sizelessSurface.keep(creationOutcome.waitingSurface, window);
                // A wait, not a refused creation: the surface pins a 0x0 extent (a minimised window, or one
                // mid-resize), so no caller could have created a swapchain against it and nothing about the
                // surface's fitness was decided. The escalation below counts refused creations only, and
                // feeding it waits is what killed a healthy shipped v0.3.0 session: the surface pinned 0x0
                // while a world loaded, the loading screen's present loop retried unthrottled, and 120 waits
                // in about two seconds reached the limit. The frame is skipped exactly as the pre-attempt
                // returns above skip it, creation is retried on the next present, and the escalation is left
                // untouched - neither fed nor reset, because a wait is neither a refusal nor a success. The
                // first present after the surface reports a size lands the creation and its recordSuccess.
                funnel.presentSkipReason = "surface reports no size yet";
                if (!funnel.pendingPresentedDumps.isEmpty()) {
                    // Held, as on the refusal path: the next successful creation still serves the request.
                    frame.reports.record("presented-image dump held while swapchain creation waits for a surface size: "
                            + funnel.pendingPresentedDumps + " (" + reasons + ")");
                }
                frame.reports.record("swapchain creation waiting: the surface reports no size yet: " + reasons);
                return false;
            }
            // Only this branch is a refused creation: the returns above it (no window handle, no drawable
            // size) attempted nothing, so they never reach the latch. The refusal is latched with its
            // reasons for the escalation the swap point polls; the recording is all that changes here -
            // the skip this returns for is counted and reported exactly as before.
            if (creationOutcome.formatNotSupported) {
                // Issue #1881: a -11 refusal is deterministic for this device and surface, so it
                // feeds the escalation's short format bound instead of the general run - bring-up
                // stops after a few identical attempts with the device named, rather than retrying
                // the same create-info until the general limit (188 retries in the incident).
                funnel.swapchainCreationEscalation.recordFormatRefusal(reasons.toString());
            } else {
                funnel.swapchainCreationEscalation.recordRefusal(reasons.toString());
            }
            if (!funnel.pendingPresentedDumps.isEmpty()) {
                // Not dropped: the request stays held and is named, so the next creation attempt can still serve it and
                // a leg can tell "no frame was presented" from "the request was thrown away".
                frame.reports.record("presented-image dump held across a failed swapchain creation: "
                        + funnel.pendingPresentedDumps + " (" + reasons + ")");
            }
            frame.reports.record("swapchain unavailable at surface and swapchain creation: " + reasons);
            // BH-19 evidence: this list is what names *why* the swapchain was refused - the present-support contract,
            // a surface usage/alpha/format refusal, or a vkCreateSwapchainKHR result. record()'s line reaches the
            // report but not the process stdout, so the leg that exercises the refusal (the synthetic
            // -Dfacet.vulkan.assumeNoPresentSupport=true contract test, or a real non-presenting family) had no
            // reason string in its artifact - only the present hook's lastSkip=[swapchain unavailable]. Printed once
            // per failed creation, where the run's own log keeps it.
            System.out.println("[Facet] FACET_SWAPCHAIN_FAILED " + reasons);
            return false;
        }
        frame.reports.record(funnel.swapchain.describe());
        return true;
    }

    /**
     * The swapchain creation escalation's verdict, for the swap point to poll: the crash line once
     * {@link SwapchainCreationEscalation#FAILURE_LIMIT} creations in a row have been refused, or
     * {@code null} while creation is merely failing transiently (or landing).
     * <p>
     * Polled rather than thrown from here, for two measured reasons: the swap point's hook wraps the
     * present in a catch that swallows {@code RuntimeException | LinkageError}, so a throw from the
     * backend would never reach a crash report; and this module is not compiled against Minecraft, so the
     * {@code displayCrashReport} the escalation ends in cannot be called from here. The mixin polls this
     * beside the window-renderer escalation, outside that catch, and owns the report and the throw - the
     * same split as the renderer's, whose reasons are likewise produced on this side and reported there.
     *
     * @return the failure line for the crash report, or {@code null} when no escalation is due
     */
    public String facet$swapchainCreationFailure() {
        if (!funnel.swapchainCreationEscalation.escalationDue()) {
            return null;
        }
        if (funnel.swapchainCreationEscalation.formatEscalationDue()) {
            // Issue #1881: the -11 run gets its own line because the remedy is different - not a
            // driver check in the abstract, but the device selection itself: the selected GPU
            // refused every offered format for this window's surface, and retrying it cannot
            // change that, so the user is pointed at the pin that overrides the selection.
            return "Facet could not create the Vulkan swapchain on the selected graphics device: "
                    + "vkCreateSwapchainKHR returned VK_ERROR_FORMAT_NOT_SUPPORTED (-11) on "
                    + funnel.swapchainCreationEscalation.consecutiveFormatRefusals()
                    + " consecutive bring-up attempts, and retrying the same device cannot change "
                    + "that answer. Last failure: " + funnel.swapchainCreationEscalation.lastRefusal()
                    + ". If this machine has more than one GPU, set presentation.gpu_device in the "
                    + "Facet config to the GPU that drives this display (a restart is required), "
                    + "or update the graphics driver.";
        }
        return "Facet could not create the Vulkan swapchain after "
                + funnel.swapchainCreationEscalation.consecutiveRefusals()
                + " consecutive attempts. Last failure: " + funnel.swapchainCreationEscalation.lastRefusal()
                + ". Check the Vulkan driver and Facet's bundled LWJGL Vulkan bindings.";
    }

    /**
     * S2 probe: builds the surface and swapchain for the window GLFW currently owns, reports what the surface
     * advertises, and presents one cleared image. GL still presents this window in the hybrid build, so this runs
     * only when invoked explicitly; nothing calls it automatically at startup.
     */
    /**
     * Establishes the frame target's borrow of the next swapchain image, when none is live (direct
     * present path, lanechat #8830 (3)(4)).
     * <p>
     * Called from the render path when the frame target is (re)made ready and from the end of the present
     * body, so a frame's borrow exists before its first pass records - the passes attach the borrowed
     * image through the target's ordinary colour accessors. A borrow abandoned unpresented (its owner
     * died holding it) leaves its image acquired until the generation is retired, so the generation is
     * retired here before borrowing again. Never called while a recording is open: an acquire is a queue
     * operation, not a recording, and the frame being recorded already holds its borrow.
     */
    /** Bounded FACET_BORROW_BYPASS lines per reason; the bypasses themselves are not bounded. */
    private int borrowBypassLines;

    /** Bounded FACET_BLOOM_CENSUS lines (issue #1560 diagnostic, q-facet-v040-1952). */
    private int BLOOM_CENSUS_LINES;

    /**
     * The borrow census's arming value, latched once at class init. The borrow
     * decision consults it on every {@code facet$ensureBorrowedFrameImage} call
     * (render path, per frame that reaches the borrow conditions), so re-reading
     * {@code facet.debug.bloomCensus} there paid a synchronized
     * {@code System.getProperty} lookup plus the switch parse on every call,
     * flag off and line budget spent included. Arming is a launch-time
     * {@code -D} switch, so the latched value is the value every call would
     * have read; while off the only cost is this static-final read, the same
     * shape as {@code BloomContentCensus.ENABLED}.
     */
    private static final boolean BLOOM_CENSUS_ARMED =
            org.soutalab.facet.core.DebugProps.bool("facet.debug.bloomCensus");

    /** Prints why a borrow was bypassed, a bounded number of times per run (see the conditions above). */
    private void facet$noteBorrowBypass(String reason) {
        if (this.borrowBypassLines < 4) {
            this.borrowBypassLines++;
            System.out.println("[Facet] FACET_BORROW_BYPASS reason=" + reason
                    + " (the frame keeps its own image and takes the composed present)");
        }
    }

    /**
     * The extent gate's rule (D1 L4): a borrow is offered only while the swapchain generation's
     * extent equals the frame target's extent. Pure and stateless, and consulted with the target's
     * current extent on every borrow attempt, so a target remade at the generation's extent
     * re-enables the borrow by itself - nothing latches in either direction.
     */
    static boolean facet$extentAllowsBorrow(int swapchainWidth, int swapchainHeight,
            int targetWidth, int targetHeight) {
        return swapchainWidth == targetWidth && swapchainHeight == targetHeight;
    }

    /**
     * The borrow's recording guard (#1494): a borrow is refused only while a recording is
     * actually open - the frame's unified buffer open, or its command buffer recording.
     * Pure and stateless, like the extent gate above. The guard used to consult
     * {@code Lane2ImmediateRecorder.facet$recordingOpen()}, whose predicate is the retire
     * guard's, not the borrow's: it also keys on the GL-side {@code immediateWindowBusy}
     * batching flag, which the HUD-cache composite, the panorama/sink composite and
     * {@code drawPendingImmediate} all raise before they open the frame's recording head.
     * Keying the borrow on it made the verdict depend on which path happened to open the
     * frame's recording, and the refusal was silent (it precedes every bypass note in the
     * borrow seat), so consecutive frames could alternate between the borrowed image with
     * the direct present and the owned image with the composed present.
     */
    static boolean facet$borrowBlockedByOpenRecording(boolean frameBufferOpen,
            boolean commandBufferRecording) {
        return frameBufferOpen || commandBufferRecording;
    }

    /** Bounded FACET_PRESENT_OWNED_UNTOUCHED lines; the refusals themselves are not bounded. */
    private int ownedUntouchedPresentLines;

    /**
     * #1494: whether this present may serve the frame target's owned colour image. The
     * direct present has the untouched-borrow gate ({@code facet$borrowPresentUntouched} in
     * {@code VulkanSwapchain}); the composed present had no counterpart, so it blitted
     * whatever the owned image still held - and while frames borrow, nothing overwrites
     * that image, so a frame the current frame never wrote could be served indefinitely.
     * A non-GL-less target keeps the historical behaviour (it has no borrow, so its image
     * is written by every frame that presents it).
     */
    private boolean facet$ownedImageWrittenThisFrame(String seat) {
        if (!(funnel.frameTarget instanceof GllessFrameTarget ownedTarget)) {
            return true;
        }
        if (ownedTarget.facet$ownedColorWritten()) {
            return true;
        }
        if (this.ownedUntouchedPresentLines < 4) {
            this.ownedUntouchedPresentLines++;
            System.out.println("[Facet] FACET_PRESENT_OWNED_UNTOUCHED seat=" + seat
                    + " frame=" + frame.frameId
                    + " (the composed present is refused: this frame did not write its owned"
                    + " image, so the previous image stays on screen)");
        }
        return false;
    }

    void facet$ensureBorrowedFrameImage() {
        if (!(funnel.frameTarget instanceof GllessFrameTarget)) {
            return;
        }
        if (frame != null && frame.fullFrameRenderThread != null
                && !frame.fullFrameRenderThread.isCurrentThreadWorker()) {
            if (frame.deferredFrameActive) {
                return;
            }
            if (!frame.fullFrameRenderThread.isIdle()) {
                frame.flushDeferredFrameAndAwaitIdle("borrow-present-image");
            }
        }
        GllessFrameTarget target = (GllessFrameTarget) funnel.frameTarget;
        if (target.hasLivePresentBorrow()) {
            return;
        }
        // #1494: refuse only on a recording that is actually open - the invariant this
        // seat's contract names - not on the retire guard's wider predicate, whose
        // immediateWindowBusy term flips with the path that opens the frame's recording
        // head and silently alternated the borrow verdict between frames (see
        // facet$borrowBlockedByOpenRecording).
        if (facet$borrowBlockedByOpenRecording(frame.frameBufferOpen,
                frame.commandState != null && frame.commandState.recording())) {
            return;
        }
        // #1494: a frame head starts with an unwritten owned image; the composed present
        // may only serve what this frame writes into it (facet$ownedImageWrittenThisFrame).
        target.facet$resetOwnedColorWritten();
        // 0. The game is still loading. Mods open a frame recording while they initialise and the game
        //    submits it seconds later; a resize in between rebuilds the swapchain, and the submission would then
        //    draw into, and wait on the acquire of, an image that no longer exists.
        if (LoadingScreenSurface.loading()) {
            facet$noteBorrowBypass("loading");
            return;
        }
        // Borrow bypass conditions (designer audit 2026-11-25, section 1 Stage 1): a borrowed image is
        // the swapchain's own - it was created without SAMPLED usage - so a frame whose colour must be
        // sampled keeps its own image and takes the composed present. The conditions are named here, at
        // the one place that decides, rather than left to emerge from the paths that would break. Each
        // refusal is printed a bounded number of times: a bypass that fires silently forever is
        // indistinguishable from the path never existing (the fallback-visibility rule).
        // 1. A shader pack is active. The pack's own passes sample the frame colour and write through
        //    their targets; the frame they compose must be an image those passes can sample.
        //    The built-in pack runtime is not this condition (D7 seat ruling, NEON 2026-11-28): its
        //    intermediates all live on its own attachment slab and its final pass writes only the
        //    swapchain image, so a built-in pack frame keeps the direct-present borrow - the probe
        //    below names the external pack path this bypass was written for.
        if (org.soutalab.facet.vulkan.ShaderPackBridge.areShadersEnabled()
                && !org.soutalab.facet.vulkan.pack.ShaderPackRuntime.builtInPackActive()) {
            facet$noteBorrowBypass("shader-pack");
            return;
        }
        // 2. (Retired with VulkanPostChain, ruling step 5.) This condition keyed on the old chain
        //    executor's existence: a chain that had run natively samples the frame image, so its
        //    frames kept their own image. The vanilla chain's seat is now the FrameCoordinator's
        //    VanillaPostExecutor, which is handed the borrowed state of the main image and refuses
        //    a run whose main input is borrowed - the hazard is closed at the chain's own entry,
        //    so no borrow condition remains here.
        // 3. A presented-image readback is outstanding (a diagnostics dump requested of the backend or
        //    already handed to the swapchain): the dump reads the presented image back, which the borrow
        //    contract does not offer. Costs nothing outside a leg - no fixture, no dump requests.
        if (!funnel.pendingPresentedDumps.isEmpty()
                || (funnel.swapchain != null && funnel.swapchain.hasPendingPresentedImageDumps())) {
            facet$noteBorrowBypass("readback");
            return;
        }
        // 4. The frame's own colour has been sampled through the "frame-image" publication route (a mod
        //    program's main input, or an immediate batch bound to the main colour name). The retired
        //    condition 2 could not see the measured case: GTCEu's bloom chain runs through the immediate
        //    path, not ShaderGroup, so no post chain is ever adopted while the chain samples main every
        //    frame. The sampling side
        //    notes the demand on the backend when the frame image is published (or refused), and while
        //    the latch stands the frame keeps its own SAMPLED image and takes the composed present. The
        //    one frame the demand first arrives on can still hold a borrow taken before it existed; that
        //    frame is closed at the publication entry instead (the backend refuses the one publication,
        //    and ModPrograms refuses that frame's blend-off pass into main).
        // Diagnostic census (issue #1560, q-facet-v040-1952): H2 asks whether, once the
        // main-sampled demand latch stands, the frame target keeps drawing into its owned
        // image while the present side stays on the borrow chain. Name the latch and the
        // target's colour image per borrow decision. Default OFF; bounded.
        if (BLOOM_CENSUS_ARMED && BLOOM_CENSUS_LINES++ < 1024) {
            System.out.println("[Facet] FACET_BLOOM_CENSUS src=borrow"
                    + " mainColorSampled=" + funnel.mainColorSampled
                    + " targetColor=0x" + Long.toHexString(target.colorImage()));
        }
        if (funnel.mainColorSampled) {
            facet$noteBorrowBypass("main-sampled");
            return;
        }
        if (funnel.swapchain != null && frame.context.presentEngine().borrowAbandoned()) {
            releaseSwapchainForRebuild();
        }
        if (!ensureSwapchain()) {
            return;
        }
        // 5. The swapchain generation's extent differs from the frame target's extent (D1 L4). This
        //    condition stands after the ensure because the generation extent exists only once the
        //    swapchain does: the swapchain follows the surface at the end of the present body, and
        //    this seat itself creates the new generation before borrowing, while the frame target
        //    is remade only on the draw path - and a resize during a recording is deferred there -
        //    so a borrow can be offered while the target still declares the old extent. The
        //    framebuffer seats declare the target's extent while attaching its colour view, which
        //    under a live borrow is the borrowed image's view, so borrowing across the mismatch
        //    built framebuffers whose declared extent disagreed with their attachment
        //    (VUID-VkFramebufferCreateInfo-04533/04534, one pair on the D1 L4 leg). The refusal
        //    takes the format gate's shape at the borrow's other end (GllessFrameTarget): the frame
        //    keeps its own image and takes the composed present, and once the target has been
        //    remade at the generation's extent the borrow resumes on its own.
        if (funnel.swapchain != null && !facet$extentAllowsBorrow(
                funnel.swapchain.width(), funnel.swapchain.height(),
                target.width(), target.height())) {
            facet$noteBorrowBypass("extent");
            return;
        }
        // 6. The Lane 1 sampled-texel capture is armed (P21 section 3.3): the capture fragment
        //    reads gl_FragCoord as an SSBO texel address, and the borrowed image's display-order
        //    rows would mirror the captured band. The diagnostic keeps the owned image and the
        //    composed present while it is armed - it is a leg instrument, never a shipping frame.
        if (org.soutalab.facet.vulkan.terrain.lane1.SampledTexelCapture.armed()) {
            facet$noteBorrowBypass("sample-capture");
            return;
        }
        // 7. The swapchain generation is transfer-only (issue #422 (a)): its images were created
        //    without colour-attachment usage - the AMD proprietary driver's default shape, or the
        //    facet.vulkan.presentTransferOnly override - and carry no views, so there is nothing
        //    a frame could render into. The frame keeps its own image and the composed blit
        //    present serves it, which is the only present form a transfer-only image admits.
        //    Consulted after the ensure, like the extent gate, because the generation's usage
        //    exists only once the generation does (the lender records it at adoption).
        if (funnel.swapchain != null
                && frame.context.presentEngine().swapchain() != org.lwjgl.vulkan.VK10.VK_NULL_HANDLE
                && !org.soutalab.facet.vulkan.hal.PresentEngine.usageAllowsBorrow(
                        frame.context.presentEngine().swapchainUsage())) {
            facet$noteBorrowBypass("transfer-only");
            return;
        }
        if (GllessFrameTarget.ASYNC_PRE_ACQUIRE_ENABLED && this.preAcquireHookTarget != target) {
            this.preAcquireHookTarget = target;
            final GllessFrameTarget hookTarget = target;
            frame.context.setAsyncPreAcquireHook(
                    () -> hookTarget.tryPreAcquireNextPresentImage(frame.context.presentEngine()));
        }
        long acquireStartNanos = FrameBudgetTimings.enabled() ? System.nanoTime() : 0L;
        target.borrowNextPresentImage(frame.context.presentEngine(), (int) (frame.recordingFrameId() & 1L));
        if (funnel.swapchain != null && target.borrowedPresentImage() != null) {
            // #1494: settle a pending black audit against the just-borrowed image, before any
            // pass records into it (see VulkanSwapchain.facet$settleBlackAuditsOnAcquire).
            funnel.swapchain.facet$settleBlackAuditsOnAcquire(target.borrowedPresentImage().image(),
                    target.borrowedPresentImage().index(), target.borrowedPresentImage().initialLayout(),
                    target, org.lwjgl.vulkan.VK10.VK_NULL_HANDLE, null);
        }
        if (acquireStartNanos != 0L) {
            FrameBudgetTimings.addAcquireWait(System.nanoTime() - acquireStartNanos);
        }
        // The borrow's fatal verdict (DP-16): the call's boolean used to be the only output, so an
        // out-of-date or lost-surface acquire latched nothing here - the rebuild the composed
        // present's own acquire would have asked for was incidental, and a frame whose present was
        // skip-gated after this dropped the verdict outright. The verdict is consumed on the spot and
        // latched on the wrapper it names, through the wrapper's own recording, so the consumption at
        // the end of the present body acts on it exactly as on the composed path's verdicts. A device
        // loss goes through the context's loss funnel, once.
        int borrowVerdict = target.facet$takeBorrowAcquireVerdict();
        if (borrowVerdict == org.lwjgl.vulkan.KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR
                && funnel.swapchain != null) {
            funnel.swapchain.facet$noteBorrowOutOfDate();
        } else if (borrowVerdict == org.lwjgl.vulkan.KHRSurface.VK_ERROR_SURFACE_LOST_KHR
                && funnel.swapchain != null) {
            funnel.swapchain.facet$noteBorrowSurfaceLost();
        } else if (borrowVerdict == org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST
                && !frame.context.facet$isDeviceLost()) {
            frame.context.facet$reportDeviceLost("the borrow acquire", borrowVerdict);
        }
    }

    void runSwapchainProbe() {
        if (frame.gpuStalled) {
            // A stalled GPU closes every entry that touches the frame target or the bridge: the injected timeout showed a
            // barrier recorded into a buffer that was never begun, and a framebuffer destroyed while a stale command buffer
            // still referenced it, both from paths that assumed the frame had been recorded.
            return;
        }
        if (funnel.swapchainProbeDone) {
            return;
        }
        funnel.swapchainProbeDone = true;
        String step = "window handle";
        try {
            if (!ensureSwapchain()) {
                return;
            }
            frame.reports.record(funnel.swapchain.describe());
            step = "clear and present";
            frame.reports.record(funnel.swapchain.clearAndPresent(0.2f, 0.4f, 0.8f, 1.0f));
            // Then present the frame's own content rather than a cleared image. Minecraft draws its final composite
            // through Framebuffer.func_178038_a - a shader over a full-screen quad - and this is the step that replaces
            // it: the shared colour image is where this frame's content lives. It runs after the clear probe so both
            // are visible in one run and neither can hide the other.
            step = "present the frame content";
            // The frame content is only readable while the game's framebuffer is bound: at the probe's moment the
            // default framebuffer is, which is exactly what beginFrame() refuses with
            // "the bound draw framebuffer is the default framebuffer". So this step is skipped and said so, rather
            // than reported as a failure of the mechanism.
            if (org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER_BINDING) == 0) {
                frame.reports.record("presenting the frame skipped: the default framebuffer is bound, so there is no frame content"
                        + " to present here");
            } else if (seatOwner.ensureFrameTarget()) {
                frame.frameSubmitReachedQueue = false;
                funnel.frameTarget.beginFrame();
                facet$ensureBorrowedFrameImage();
                funnel.lastPresentResult = funnel.frameTarget.borrowedPresentImage() != null
                        ? funnel.swapchain.presentDirect(funnel.frameTarget)
                        : funnel.swapchain.presentImage(funnel.frameTarget.colorImage(),
                                org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                                funnel.targetWidth, funnel.targetHeight);
                frame.reports.record(funnel.lastPresentResult);
                funnel.frameTarget.endFrame();
            } else {
                frame.reports.record("presenting the frame skipped: no frame target");
            }
        } catch (RuntimeException | LinkageError error) {
            // The failing step and the deepest frame inside this module are what make an NPE diagnosable here: the
            // probe runs once, so a bare message would leave the next attempt guessing.
            StackTraceElement[] trace = error.getStackTrace();
            StringBuilder where = new StringBuilder();
            for (int i = 0; i < Math.min(4, trace.length); i++) {
                if (i > 0) {
                    where.append(" <- ");
                }
                where.append(trace[i].getClassName().substring(trace[i].getClassName().lastIndexOf('.') + 1))
                        .append(':').append(trace[i].getLineNumber());
            }
            String arguments = funnel.swapchain == null ? "" : " args[" + funnel.swapchain.argumentSummary() + "]";
            frame.reports.record("swapchain probe failed at " + step + ": " + funnel.describe(error) + " [" + where + "]" + arguments);
        }
    }

    /**
     * Presents this frame's content from Vulkan, and says whether it reached the queue.
     * <p>
     * The frame's colour image is the one the game's own rendering and the native passes both wrote into (it is the shared
     * image the GL side draws through), so presenting it puts this frame on the swapchain without a GL swap. The sequence
     * is the one the probe already used: beginFrame, presentImage, endFrame.
     * <p>
     * Called once per frame from {@code Minecraft.updateDisplay}. A false return leaves the caller to swap through GL as
     * before, so a failure here cannot leave the window without a frame.
     */
    public boolean facet$presentFrame() {
        long presentStartedNanos = System.nanoTime();
        boolean presented = false;
        try {
            presented = facet$presentFrameImpl();
            return presented;
        } finally {
            // The present side of the pack frame correspondence (Q9-6): the frame whose
            // work was last queued is the frame this present shows.
            org.soutalab.facet.vulkan.pack.PackFrameCorrespondence.notePresent(
                    frame.queuedFrameId,
                    funnel.swapchain == null ? -1L : funnel.swapchain.facet$swapGeneration(),
                    funnel.swapchain == null ? -1 : funnel.swapchain.facet$lastPresentedImageIndex(),
                    presented);
            // Swap-point accounting: this call and the boundary flush before it are the renderer's work between the
            // end of updateRenderer and the window swap - outside every FramePassTimings bracket, so a leg's
            // wall-vs-CPU gap cannot attribute them without a dedicated counter.
            long spentNanos = System.nanoTime() - presentStartedNanos;
            this.swapPointNanos += spentNanos;
            FrameBudgetTimings.addPresent(spentNanos);
            // The cadence mark: a menu presents frames without ever reaching the frame boundary, so this is the only
            // place the frame period is measured there (-Dfacet.vulkan.frameBudget=true; a no-op otherwise).
            FrameBudgetTimings.markPresent();
            this.swapPointCalls++;
            if (spentNanos > this.swapPointWorstNanos) {
                this.swapPointWorstNanos = spentNanos;
            }
        }
    }

    private void facet$debugMaybeGoFullscreen() {
        if (Lane2ImmediateRecorder.DEBUG_FULLSCREEN_AFTER_FRAMES < 0 || funnel.debugFullscreenAsked) {
            return;
        }
        if (++funnel.debugFramesPresented < Lane2ImmediateRecorder.DEBUG_FULLSCREEN_AFTER_FRAMES) {
            return;
        }
        funnel.debugFullscreenAsked = true;
        long window = FacetWindow.sdlWindowPointer();
        if (window != 0L) {
            boolean ok = org.lwjgl.sdl.SDLVideo.SDL_SetWindowFullscreen(window, true);
            System.out.println("[Facet] FACET_DEBUG_FULLSCREEN frames=" + funnel.debugFramesPresented
                    + " window=0x" + Long.toHexString(window) + " ok=" + ok
                    + " (the launcher's fatal transition, asked for deliberately)");
        }
    }

    private static volatile boolean displayProcessMessagesResolved;
    private static java.lang.invoke.MethodHandle displayProcessMessagesHandle;

    private static void facet$invokeDisplayProcessMessages() {
        java.lang.invoke.MethodHandle handle = displayProcessMessagesHandle;
        if (!displayProcessMessagesResolved) {
            try {
                Class<?> display = Class.forName("org.lwjgl.opengl.Display");
                java.lang.reflect.Method m = display.getMethod("processMessages");
                handle = java.lang.invoke.MethodHandles.publicLookup().unreflect(m);
                displayProcessMessagesHandle = handle;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                handle = null;
            }
            displayProcessMessagesResolved = true;
        }
        if (handle != null) {
            try {
                handle.invokeExact();
            } catch (Throwable ignored) {
                // A pump that fails must not stop the frame from being presented.
            }
        }
    }

    private boolean facet$presentFrameImpl() {
        org.soutalab.facet.vulkan.FacetSdlEventTrace.installOnce();
        funnel.facet$noteFrameBoundary("present");
        frame.reports.facet$reportWindowState();
        funnel.facet$debugMaybeResize();
        facet$debugMaybeGoFullscreen();
        // Isolation switch for the Wayland fault: with the swapchain out of the picture the frame is recorded and
        // submitted but never presented, which separates "the swapchain's own wl_display use is the fault" from
        // "something else in the present path is". Off by default; a leg that sets it draws nothing to the window.
        if (FrameCoordinator.SKIP_PRESENT) {
            return true;
        }
        if (Lane2ImmediateRecorder.PUMP_BEFORE_PRESENT) {
            // Serialise the two users of the wayland display: SDL services its queue here, on this thread, immediately
            // before the swapchain's own dispatch runs. The fault measured on Wayland happens inside SDL's dispatch
            // reached from SDL itself, and it disappears when the present is skipped, so the experiment is whether
            // having nothing pending for SDL while the WSI works removes it.
            facet$invokeDisplayProcessMessages();
        }
        // Issue #1117 remainder: the swap point also presents during the loading phase
        // (drawSplashScreen and LoadingScreenRenderer.setLoadingProgress both end in
        // updateDisplay), and this path never pumped SDL or refreshed the live drawable
        // size - its ensure reads the cached size, which falls back to Cleanroom's
        // dispatch-updated pixelWidth/Height, so a first swap-point present before any
        // splash entry ran could create the swapchain at the creation-time size and
        // present the splash composite at it. While loading is still in progress, give
        // this path the splash entries' own pump-and-refresh before it ensures. After
        // loading the game loop's own frame loop owns the pump, so nothing changes there.
        if (LoadingScreenSurface.loading() && FacetWindow.sdl()) {
            FacetWindow.sdlPumpEvents();
            CopyReadSide.refreshLoadingSize(FacetWindow.liveSdlPixels());
        }
        long presentStart = System.nanoTime();
        try {
            return facet$presentFrameBody();
        } finally {
            long presentNanos = System.nanoTime() - presentStart;
            if (presentNanos > 50_000_000L && this.presentSlowPrints < FrameCoordinator.SLOW_FRAME_PRINT_LIMIT) {
                this.presentSlowPrints++;
                System.out.println("[Facet] FACET_PRESENT_SLOW millis=" + (presentNanos / 1_000_000L)
                        + " frame=" + frame.frameId);
            }
        }
    }

    /**
     * Wave 15: executes the Vulkan present half of a deferred frame on FullFrameRenderThread
     * immediately after {@code seatOwner.facet$finishFrameBuffer()} submits the frame CB.
     */
    void facet$presentDeferredFrameOnWorker(long packetFrameId) {
        if (!frame.lastFrameReachedQueue) {
            return;
        }
        frame.lastFrameReachedQueue = false;
        if (frame.queuedFrameId >= 0L) {
            long lag = packetFrameId - frame.queuedFrameId;
            if (lag > funnel.presentLagMax) {
                funnel.presentLagMax = lag;
            }
            if (lag <= 1L) {
                funnel.presentLagOne++;
            } else {
                funnel.presentLagMore++;
            }
        }
        boolean reached = false;
        boolean ownedUntouched = false;
        try {
            if (funnel.frameTarget == null || funnel.swapchain == null) {
                return;
            }
            long presentImageStartedNanos = System.nanoTime();
            // One validity-checked snapshot decides this present (#2087): a handle a swapchain
            // recreation retired stays in the raw field until the present thread releases it,
            // and the raw read would serve that retired image directly while the flip latch -
            // which reads through the validity lens - already answered for the composed path.
            org.soutalab.facet.vulkan.hal.PresentEngine.BorrowedImage presentBorrow =
                    funnel.frameTarget.liveBorrowedPresentImage();
            long presentedCandidateImage = presentBorrow != null
                    ? presentBorrow.image()
                    : funnel.frameTarget.colorImage();
            int presentedCandidateLayout = presentBorrow != null
                    ? org.lwjgl.vulkan.KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR
                    : GllessFrameTarget.COLOR_RENDER_LAYOUT;
            boolean presentedCandidateBorrowed = presentBorrow != null;
            ownedUntouched = presentBorrow == null
                    && !facet$ownedImageWrittenThisFrame("worker");
            Lane3FrameTargetCensus.notePresent(presentedCandidateImage, presentedCandidateBorrowed,
                    funnel.frameTarget.colorImage());
            Lane3ArmCensus.notePresent(packetFrameId, presentedCandidateImage);
            Discrim1494PresentProbe.logPresent(packetFrameId, presentedCandidateImage,
                    presentedCandidateBorrowed,
                    presentBorrow != null ? presentBorrow.image() : 0L,
                    funnel.frameTarget.colorImage(),
                    funnel.frameTarget instanceof GllessFrameTarget presentTarget
                            ? presentTarget.facet$ownedColorImage() : 0L,
                    funnel.frameTarget instanceof GllessFrameTarget borrowTarget
                            && borrowTarget.hasLivePresentBorrow());
            if (presentBorrow != null) {
                funnel.lastPresentResult = funnel.swapchain.presentDirect(funnel.frameTarget);
            } else if (ownedUntouched) {
                // #1494: the composed present would serve an owned image this frame never
                // wrote; the previous image stays on screen, as with a dropped borrow.
                funnel.lastPresentResult = "present image: the frame did not write its owned"
                        + " image, so the composed present is refused (the previous image stays"
                        + " on screen; the frame is dropped)";
            } else {
                int presentSourceLayout = funnel.frameTarget.colorImageLayout();
                funnel.lastPresentResult = funnel.swapchain.presentImage(funnel.frameTarget.colorImage(),
                        presentSourceLayout, funnel.targetWidth, funnel.targetHeight,
                        org.lwjgl.vulkan.VK10.VK_NULL_HANDLE, org.lwjgl.vulkan.VK10.VK_NULL_HANDLE,
                        GllessFrameTarget.COLOR_RENDER_LAYOUT);
                funnel.frameTarget.noteColorImageLayout(GllessFrameTarget.COLOR_RENDER_LAYOUT);
                if (funnel.swapchain.lastPresentSubmitDone()) {
                    VulkanGlTexture.noteExternalConfirmedForeignLayout(
                            funnel.frameTarget.colorImage(), GllessFrameTarget.COLOR_RENDER_LAYOUT);
                }
            }
            long presentImageNanos = System.nanoTime() - presentImageStartedNanos;
            this.swapPointImageNanos += presentImageNanos;
            facet$noteSwapPointImage(presentImageNanos);
            funnel.presentAttempts++;
            funnel.presentSkipReason = ownedUntouched
                    ? "owned image not written this frame" : "presented";
            reached = !ownedUntouched && funnel.swapchain.lastPresentSucceeded();
            if (reached) {
                funnel.frameTarget.facet$notePresentedFrame(presentedCandidateImage,
                        presentedCandidateLayout, presentedCandidateBorrowed);
                seatOwner.framePresentedFromVulkan++;
                java.util.Map<String, Long> writes = funnel.swapchain.dumpWriteSerialByPath();
                if (!writes.isEmpty()) {
                    for (java.util.Map.Entry<String, Long> write : writes.entrySet()) {
                        Long seen = funnel.seenDumpWriteSerialByName.get(write.getKey());
                        if (seen == null || seen.longValue() != write.getValue().longValue()) {
                            funnel.seenDumpWriteSerialByName.put(write.getKey(), write.getValue());
                            funnel.presentedDumpWrittenFrames.put(write.getKey(),
                                    Integer.valueOf(seatOwner.framePresentedFromVulkan));
                        }
                    }
                }
                long dumpStartedNanos = System.nanoTime();
                dumpFrameIfRequested(seatOwner.framePresentedFromVulkan);
                this.swapPointDumpNanos += System.nanoTime() - dumpStartedNanos;
            } else {
                funnel.presentFailures++;
            }
        } catch (RuntimeException | LinkageError error) {
            funnel.presentFailures++;
            funnel.lastPresentResult = "present threw: " + error;
            reached = false;
        }
        if ((!reached && !ownedUntouched)
                || (funnel.swapchain != null && funnel.swapchain.rebuildNeeded())) {
            frame.workerDetectedSwapchainRebuild = true;
        }
        funnel.facet$noteStalledOnDeviceLoss();
    }

    private boolean facet$presentFrameBody() {
        // A device loss an earlier path routed into the context latches the backend's stall before this
        // frame's gates read it (DP-17): the gates below key on the backend's own latch, not the
        // context's fact, and without the sync a loss observed by a submit kept presenting.
        funnel.facet$noteStalledOnDeviceLoss();
        // The present must not order after work still sitting in the frame buffer: paths that reach here without
        // the swap-point flush (the bridge's world-pass present) still need the frame's submission queued first.
        seatOwner.facet$finishFrameBuffer();
        funnel.facet$dropSplashCanvasesAtSplashEnd();
        // Fourth trigger for the counter summary, and the one a screen-open leg needs: frameId advances on the world
        // render path, which a GUI screen skips, so a leg that opens a screen never reached the frame-120 print and
        // read every counter as absent. Presents keep happening with a screen up, so counting them gives such a leg a
        // print too. Bounded like the others: once per process, at the 120th present.
        funnel.facet$presentCount++;
        if (funnel.facet$presentCount == 120) {
            funnel.facet$printVerificationSummary("present 120", true);
        }
        // Counted before any condition: the entry counter is what says whether the per-frame call arrives at all, which the
        // attempt counter cannot (it is only reached after the early returns).
        frame.presentHookCalls++;
        // The counters below are otherwise only printed by event-driven reports, which say what happened the first time
        // something changed rather than where the session ended up. This heartbeat is what makes the present path
        // readable at the end of a run: whether the per-frame call arrives, and if it does not present, which gate
        // returned it.
        if (frame.presentHookCalls <= 3 || (frame.presentHookCalls % 300 == 0 && PeriodicLog.enabled())) {
            System.out.println("[Facet] FACET_PRESENT hookCalls=" + frame.presentHookCalls
                    + " attempts=" + funnel.presentAttempts + " presented=" + seatOwner.framePresentedFromVulkan
                    + " failures=" + funnel.presentFailures + " swapsSkipped=" + funnel.glSwapsSkipped
                    + " drainFailures=" + funnel.presentFlushFailures
                    + " drainUnfinished=" + funnel.presentDrainUnfinished
                    + " waiting=" + frame.lastFrameReachedQueue + " lastSkip=[" + funnel.presentSkipReason
                    + "] lastResult=[" + funnel.lastPresentResult + "] skips=" + funnel.presentSkips
                    + " skipsByReason=[noTarget/stalled="
                    + funnel.presentSkipsByReason[0] + " noSwapchain=" + funnel.presentSkipsByReason[1]
                    + " noCompletedFrame=" + funnel.presentSkipsByReason[2] + " targetUnavailable="
                    + funnel.presentSkipsByReason[3] + "]");
        }
        if (funnel.frameTarget == null || frame.gpuStalled) {
            funnel.presentSkipReason = "no frame target, or stalled";
            funnel.presentSkips++;
            funnel.presentSkipsByReason[0]++;
            return false;
        }
        if (!ensureSwapchainForPresent()) {
            // Existence only (R-06): this call must not consume a pending rebuild - the frame being presented
            // holds a borrow of the current generation, and dropping that generation here, before the drain and
            // the present below have run, is the ordering the end-of-body consumption exists to prevent. The
            // swapchain is still created here rather than only by the diagnostic probe: "anything that needs to
            // present calls this" is what the ensure contract says, and this is the second caller it was written
            // for.
            funnel.presentSkipReason = "swapchain unavailable";
            funnel.presentSkips++;
            funnel.presentSkipsByReason[1]++;
            return false;
        }
        // GL's updateDisplay presents everything drawn since the last swap, but this renderer defers immediate
        // draws to the next bind or texture boundary - which can be arbitrarily later. Measured at startup: the
        // splash's composite sat in the queue while its own updateDisplay presented a still-white frame image, and
        // the presented loading frames stayed one update behind for the whole phase. Drawing the bound target's
        // pending work here restores the swap-point ordering; groups for other targets stay queued for their own
        // pass, exactly as at a bind boundary, and an empty queue costs one list check.
        if (frame.deferredFrameActive && frame.activeDeferredPacket != null) {
            if (!funnel.immediateWindowBusy) {
                try {
                    funnel.pendingWindowTrigger = FramePassTimings.WINDOW_TRIGGER_FRAME_END;
                    funnel.flushPendingBeforeGlDraw();
                } catch (RuntimeException | LinkageError error) {
                    funnel.presentFlushFailures++;
                }
            }
            if (frame.deferredFrameActive && frame.activeDeferredPacket != null
                    && !frame.activeDeferredPacket.isEmpty()
                    && !frame.workerDetectedSwapchainRebuild
                    && !funnel.swapchain.rebuildNeeded()) {
                FullFrameRenderThread.DeferredFramePacket packet = frame.activeDeferredPacket;
                frame.activeDeferredPacket = null;
                frame.deferredFrameActive = false;
                packet.addOp(new FullFrameRenderThread.Op(FullFrameRenderThread.OP_FINISH_AND_PRESENT));
                frame.nextProducerSlot = (packet.slot + 1) % FrameCoordinator.FRAME_SLOTS;
                frame.fullFrameRenderThread.submit(packet);
                long pollStartedNanos = System.nanoTime();
                facet$pollEvents();
                this.swapPointPollNanos += System.nanoTime() - pollStartedNanos;
                funnel.swapPendingFromVulkan = true;
                return true;
            }
            frame.flushDeferredFrameAndAwaitIdle("present-sync");
        }
        if (!funnel.immediateWindowBusy) {
            boolean frameBufferOpenBeforeDrain = frame.frameBufferOpen;
            try {
                FramePassTimings.begin("flush");
                try {
                    // The swap-point drain is the frame-end trigger for the window census.
                    funnel.pendingWindowTrigger = FramePassTimings.WINDOW_TRIGGER_FRAME_END;
                    funnel.flushPendingBeforeGlDraw();
                } finally {
                    FramePassTimings.end("flush");
                }
                // If the present-time drain opened and recorded into the unified frame buffer,
                // close and queue it before the lastFrameReachedQueue gate and presentDirect().
                seatOwner.facet$finishFrameBuffer();
            } catch (RuntimeException | LinkageError error) {
                // A failed drain must not stop the present: the queued work keeps its owner, and whatever
                // completed earlier is still worth showing.
                funnel.presentFlushFailures++;
                if (funnel.presentFlushFailures <= 3) {
                    frame.reports.record("present-time immediate drain failed; the queue keeps its work: "
                            + funnel.describeWithOrigin(error));
                }
            }
            // B4 census: the drain opened the unified frame buffer and it is still open here, so the
            // drained groups were recorded but not queued and miss this present. The pre-drain
            // snapshot keeps the count to windows this drain opened, not a buffer left open by an
            // earlier path. Structurally zero while the post-drain finish above runs.
            if (!frameBufferOpenBeforeDrain && frame.frameBufferOpen) {
                funnel.presentDrainUnfinished++;
            }
        }
        if (!frame.lastFrameReachedQueue) {
            funnel.presentSkipReason = "no completed frame waiting";
            funnel.presentSkips++;
            funnel.presentSkipsByReason[2]++;
            // No completed frame's content is waiting in the shared image. frameSubmitReachedQueue cannot be used here:
            // it is cleared when the next frame begins, and this call happens after that.
            return false;
        }
        // Consumed: the next call presents the frame after this one. What is worth measuring is how far the frame
        // being presented is from the one the game is drawing: a still picture cannot show a trail, but a present that
        // serves a frame two or more behind is exactly what a moving camera looks like when it lags.
        frame.lastFrameReachedQueue = false;
        if (frame.queuedFrameId >= 0L) {
            long lag = frame.frameId - frame.queuedFrameId;
            if (lag > funnel.presentLagMax) {
                funnel.presentLagMax = lag;
            }
            if (lag <= 1L) {
                funnel.presentLagOne++;
            } else {
                funnel.presentLagMore++;
            }
        }
        boolean reached;
        try {
            if (!seatOwner.ensureFrameTarget()) {
                funnel.presentSkipReason = "frame target not available";
                funnel.presentSkips++;
                funnel.presentSkipsByReason[3]++;
                return false;
            }
            funnel.facet$hudFrontFaceReadbackPostIfPending();
            // Direct present (lanechat #8830 (3)(4)): the frame rendered into a swapchain image it
            // borrowed at frame start, so there is nothing to copy and no source layout to declare -
            // the target's own bookkeeping names the layout the borrowed image rests in, and the
            // swapchain's presentDirect takes it from there to PRESENT_SRC and presents it through
            // the lender. A frame that holds no borrow (direct present not opted in, which is the
            // default since the opt-in landing; a failed borrow acquire; or a target that is not the
            // GL-less one) takes the composite fallback below and is blitted from the owned image,
            // exactly as before this stage.
            // The image is handed back in GENERAL whatever it was found in, because UNDEFINED is a legal oldLayout for
            // the source transition and an illegal newLayout for the hand-back: passing the found layout through as the
            // restore target produced VUID-VkImageMemoryBarrier-newLayout-01198 on a freshly rebuilt target (the
            // present's restore barrier asked for newLayout=UNDEFINED). Content is not claimed by saying GENERAL here -
            // a fresh image has none either way, and the next frame's acquire barrier is what gives it a layout it can
            // be drawn into.
            // What the present is about to serve, and what the pair held for it: the loading screen's frame image is a
            // flat white field while the pair holds the game's picture, and the question is whether that is already
            // true when the frame is presented or whether the image is whitened after the composite. The patch is the
            // logo's own region, so a flat value is "no picture" and a dark one is "picture".
            if (Lane2ImmediateRecorder.PRESENT_PATCH_TRACE && funnel.presentPatchLogs < Lane2ImmediateRecorder.PRESENT_PATCH_LINES
                    && seatOwner.framePresentedFromVulkan + 1 >= Lane2ImmediateRecorder.PRESENT_PATCH_MIN_PRESENT
                    && funnel.targetWidth > 512 && funnel.targetHeight > 512) {
                funnel.presentPatchLogs++;
                String presentLine = "FACET_PRESENT_PATCH present=" + (seatOwner.framePresentedFromVulkan + 1)
                        + " frame=" + frame.frameId
                        + " windows=" + funnel.immediateStatistics.immediateWindows()
                        + " windowsThisFrame=" + funnel.immediateStatistics.immediateWindowsThisFrame()
                        + " frameCentre=" + funnel.facet$patchMean(funnel.frameTarget.colorImage(), 928, 516, 64)
                        // Issue #955: the main-menu logo/button rectangles in image order (row 0 is
                        // the picture's bottom, so the logo's picture-top band reads at high rows),
                        // beside the menu probe mode that produced this frame.
                        + " probeMode=" + Lane2ImmediateRecorder.facet$menuGuiProbeMode()
                        + " menuLogo=" + funnel.facet$patchMean(funnel.frameTarget.colorImage(), 400, 540, 64)
                        + " menuButton=" + funnel.facet$patchMean(funnel.frameTarget.colorImage(), 500, 340, 64)
                        + " pairMenuLogo=" + (funnel.facet$livePairImage() == 0L ? "none"
                                : funnel.facet$patchMean(funnel.facet$livePairImage(), 400, 540, 64))
                        // The hotbar's own band, in the frame image the present is about to blit. A flat band means the
                        // GUI stage's draws are not in that image at all; a textured one means they are and the blit or
                        // the swapchain loses them. Two statements, two different fixes.
                        //
                        // Row 0 of an owned image is the picture's BOTTOM (the readback is in image order; the present
                        // flips once), so the hotbar - the bottom of the picture - is y = 0, not y = targetHeight - 32.
                        // The earlier form read the picture's top: measured on leg r212-world-hud16 at presents 40-47,
                        // "hotbarBand" was (111,145,207) - the sky - while the pair read (32,23,16). Both labels were
                        // read as being about the hotbar in the rounds before that.
                        + " hotbarBand=" + funnel.facet$patchMean(funnel.frameTarget.colorImage(),
                                Math.max(0, funnel.targetWidth / 2 - 120), 0, 32)
                        // The same coordinates on the picture's other end, so the two are told apart in one line.
                        + " topBand=" + funnel.facet$patchMean(funnel.frameTarget.colorImage(),
                                Math.max(0, funnel.targetWidth / 2 - 120), Math.max(0, funnel.targetHeight - 32), 32)
                        + " pairCentre=" + (funnel.facet$livePairImage() == 0L ? "none"
                                : funnel.facet$patchMean(funnel.facet$livePairImage(), 928, 516, 64))
                        // The same hotbar band in the chain pair. The teammate's round-240 census puts the HUD family
                        // on its own target identity, not on the frame image's; if that identity routes to the pair,
                        // the HUD is in the pair and the present serves the frame image - a routing fault, not a lost
                        // draw. Pixels, not bounds: the bounds reader collapses these groups to NDC (0,0), so its
                        // geometry evidence cannot answer this.
                        + " pairHotbarBand=" + (funnel.facet$livePairImage() == 0L ? "none"
                                : funnel.facet$patchMean(funnel.facet$livePairImage(),
                                        Math.max(0, funnel.targetWidth / 2 - 120), 0, 32))
                        // And the default pair, which the routing table sends a non-main, non-zero identity's draws to.
                        // The HUD's stage carries an identity of its own in this leg, and that identity's image has to be
                        // looked at directly: the chain pair was checked and holds the world, so the default pair is the
                        // remaining candidate - it is black in the splash legs, and nothing presents it.
                        + " defaultPairHotbarBand=" + (funnel.offTargetTarget() == null
                                || funnel.offTargetTarget().offTargetColorImage() == 0L ? "none"
                                : funnel.facet$patchMean(funnel.offTargetTarget().offTargetColorImage(),
                                        Math.max(0, funnel.targetWidth / 2 - 120), 0, 32));
                System.out.println("[Facet] " + presentLine);
                frame.reports.record(presentLine);
            }
            long presentImageStartedNanos = System.nanoTime();
            // The frame image as the blit is about to read it, in the present that serves it: the boundary probe reads
            // the same image one frame later, and a difference between the two is the frame's own draws landing after
            // the present rather than before it.
            if (Lane2ImmediateRecorder.SKY_FRAME_PROBE >= 0L && frame.frameId >= Lane2ImmediateRecorder.SKY_FRAME_PROBE
                    && funnel.skyPresentProbeLines < Lane2ImmediateRecorder.SKY_FRAME_PROBE_LIMIT
                    && funnel.frameTarget.colorImage() != 0L) {
                funnel.skyPresentProbeLines++;
                int[] presentFramePixels = seatOwner.facet$readImageRectangle(funnel.frameTarget.colorImage(), 0, 0,
                        funnel.targetWidth, funnel.targetHeight, funnel.frameTarget.colorImageLayout());
                System.out.println("[Facet] FACET_SKY_PRESENT_PROBE present=" + (seatOwner.framePresentedFromVulkan + 1)
                        + " frame=" + frame.frameId
                        + " skyDraws=" + funnel.skyDrawsThisFrame
                        + " " + PixelSignatures.facet$skyBandSignature(presentFramePixels, funnel.targetWidth, funnel.targetHeight));
            }
            // The C-03 main-target dump (q-facet-v040-1617): the frame target's own image at
            // this same seat, written as a PNG plus a pure-colour census line. The presented
            // dump of the same frame is the fixture's screenshot; shapes present here but
            // absent there place the loss in the present/composition, shapes absent here
            // place it in the draws themselves or a clear after them.
            if (Lane2ImmediateRecorder.C03_MAIN_TARGET_DUMP_DIR != null
                    && funnel.frameTarget != null && funnel.frameTarget.colorImage() != 0L
                    && funnel.c03MainTargetDumps < Lane2ImmediateRecorder.C03_MAIN_TARGET_DUMP_COUNT) {
                int presentNumber = seatOwner.framePresentedFromVulkan + 1;
                int start = Lane2ImmediateRecorder.C03_MAIN_TARGET_DUMP_START;
                int every = Math.max(1, Lane2ImmediateRecorder.C03_MAIN_TARGET_DUMP_EVERY);
                if (presentNumber >= start && (presentNumber - start) % every == 0) {
                    int[] targetPixels = seatOwner.facet$readImageRectangle(funnel.frameTarget.colorImage(), 0, 0,
                            funnel.targetWidth, funnel.targetHeight, funnel.frameTarget.colorImageLayout());
                    funnel.c03MainTargetDumps++;
                    long pureRed = 0L, pureGreen = 0L, pureCyan = 0L, pureYellow = 0L, pureWhite = 0L, pureMagenta = 0L;
                    if (targetPixels != null) {
                        for (int pixel : targetPixels) {
                            int rgb = pixel & 0xFFFFFF;
                            if (rgb == 0xFF0000) { pureRed++; }
                            else if (rgb == 0x00FF00) { pureGreen++; }
                            else if (rgb == 0x00FFFF) { pureCyan++; }
                            else if (rgb == 0xFFFF00) { pureYellow++; }
                            else if (rgb == 0xFFFFFF) { pureWhite++; }
                            else if (rgb == 0xFF00FF) { pureMagenta++; }
                        }
                    }
                    String fileName = "maintarget-present-" + presentNumber + ".png";
                    boolean written = false;
                    if (targetPixels != null && funnel.targetWidth > 0 && funnel.targetHeight > 0) {
                        try {
                            java.awt.image.BufferedImage out = new java.awt.image.BufferedImage(
                                    funnel.targetWidth, funnel.targetHeight,
                                    java.awt.image.BufferedImage.TYPE_INT_ARGB);
                            int[] argb = new int[targetPixels.length];
                            for (int i = 0; i < targetPixels.length; i++) {
                                argb[i] = 0xFF000000 | (targetPixels[i] & 0xFFFFFF);
                            }
                            out.setRGB(0, 0, funnel.targetWidth, funnel.targetHeight, argb, 0, funnel.targetWidth);
                            java.nio.file.Path path = java.nio.file.Paths.get(
                                    Lane2ImmediateRecorder.C03_MAIN_TARGET_DUMP_DIR, fileName);
                            java.nio.file.Files.createDirectories(path.getParent());
                            written = javax.imageio.ImageIO.write(out, "png", path.toFile());
                        } catch (java.io.IOException | RuntimeException | LinkageError error) {
                            written = false;
                        }
                    }
                    System.out.println("[Facet] FACET_C03_MAIN_TARGET_DUMP present=" + presentNumber
                            + " frame=" + frame.frameId
                            + " pixels=" + (targetPixels == null ? -1 : targetPixels.length)
                            + " pureRed=" + pureRed + " pureGreen=" + pureGreen + " pureCyan=" + pureCyan
                            + " pureYellow=" + pureYellow + " pureWhite=" + pureWhite + " pureMagenta=" + pureMagenta
                            + " written=" + written + " file=" + fileName);
                }
            }
            // Record the image identity before releasing the borrow. A borrowed
            // handle is diagnostic only after present. F2 captures before this point.
            // One validity-checked snapshot decides this present (#2087): a handle a swapchain
            // recreation retired stays in the raw field until the present thread releases it,
            // and the raw read would serve that retired image directly while the flip latch -
            // which reads through the validity lens - already answered for the composed path.
            org.soutalab.facet.vulkan.hal.PresentEngine.BorrowedImage presentBorrow =
                    funnel.frameTarget.liveBorrowedPresentImage();
            long presentedCandidateImage = presentBorrow != null
                    ? presentBorrow.image()
                    : funnel.frameTarget.colorImage();
            int presentedCandidateLayout = presentBorrow != null
                    ? org.lwjgl.vulkan.KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR
                    : GllessFrameTarget.COLOR_RENDER_LAYOUT;
            boolean presentedCandidateBorrowed = presentBorrow != null;
            boolean ownedUntouched = presentBorrow == null
                    && !facet$ownedImageWrittenThisFrame("sync");
            // The C-03 composition census's present seat (q-facet-v040-1613): the image
            // this present serves, beside the frame target's own colour image, so a leg
            // can separate "draws landed in the target" from "the present showed it".
            Lane3FrameTargetCensus.notePresent(presentedCandidateImage, presentedCandidateBorrowed,
                    funnel.frameTarget.colorImage());
            // The C-03 arm census's present seat: this present consumes frame's own
            // id, so the per-frame pairing (draws -> submit -> present, and the
            // recorded image against the served image) closes on the frame itself.
            Lane3ArmCensus.notePresent(frame.frameId, presentedCandidateImage);
            Discrim1494PresentProbe.logPresent(frame.frameId, presentedCandidateImage,
                    presentedCandidateBorrowed,
                    presentBorrow != null ? presentBorrow.image() : 0L,
                    funnel.frameTarget.colorImage(),
                    funnel.frameTarget instanceof GllessFrameTarget presentTarget
                            ? presentTarget.facet$ownedColorImage() : 0L,
                    funnel.frameTarget instanceof GllessFrameTarget borrowTarget
                            && borrowTarget.hasLivePresentBorrow());
            // #1494 K19b/K19c: the post-content readback of the presented image
            // and the census of the content draw's sampled source, taken at
            // this same pre-present seat immediately before RB-A (the
            // PREREG-K19 fallback seat; the primary seat is a recording-time
            // window begin, where no synchronous readback can execute). Only
            // an interval whose content window's draw was identified pays the
            // readbacks, and only inside the K17 present window.
            if (presentedCandidateBorrowed
                    && Discrim1494PresentProbe.k17ShouldReadback(seatOwner.framePresentedFromVulkan + 1)
                    && Discrim1494PresentProbe.k19bDue()) {
                int[] k19Pixels = seatOwner.facet$readImageRectangle(presentedCandidateImage, 0, 0,
                        funnel.targetWidth, funnel.targetHeight, funnel.frameTarget.colorImageLayout());
                Discrim1494PresentProbe.logK19PostContentReadback(k19Pixels);
                long k19SourceImage = Discrim1494PresentProbe.k19SampledImage();
                int k19SourceWidth = Discrim1494PresentProbe.k19SampledWidth();
                int k19SourceHeight = Discrim1494PresentProbe.k19SampledHeight();
                if (k19SourceImage != 0L && k19SourceWidth > 0 && k19SourceHeight > 0) {
                    int[] k19SourcePixels = seatOwner.facet$readImageRectangle(k19SourceImage, 0, 0,
                            k19SourceWidth, k19SourceHeight);
                    Discrim1494PresentProbe.logK19SourceCensus(k19SourcePixels);
                }
            }
            // #1494 K28 M2b: the published image's readback at this present
            // seat, after the frame's arms consumed it (the declared fallback
            // seat for the PREREG's call-site point; see the probe's K28 note).
            if (Discrim1494PresentProbe.k17ShouldReadback(seatOwner.framePresentedFromVulkan + 1)) {
                long[] k28Pub = Discrim1494PresentProbe.k28PublishedImageForReadback();
                if (k28Pub != null && k28Pub[2] > 0 && k28Pub[3] > 0) {
                    int[] k28Pixels = seatOwner.facet$readImageRectangle(k28Pub[1], 0, 0,
                            (int) k28Pub[2], (int) k28Pub[3]);
                    Discrim1494PresentProbe.noteK28CallSiteReadback((int) k28Pub[0], k28Pixels);
                }
                // #1494 K32 B2: post-submit re-readback of the K32 target handle
                // at this safe point (all frame CBs already submitted, no extra
                // flush in production), separating pre-submit M32-A misreads
                // from genuinely full-black Pair memory.
                long[] k32Post = Discrim1494PresentProbe.k32PostSubmitTargetForReadback();
                if (k32Post != null && k32Post[1] != 0L && k32Post[2] > 0 && k32Post[3] > 0) {
                    int[] k32PostPixels = seatOwner.facet$readImageRectangle(k32Post[1], 0, 0,
                            (int) k32Post[2], (int) k32Post[3], (int) k32Post[4]);
                    Discrim1494PresentProbe.noteK32PostSubmitReadback(
                            (int) k32Post[0], k32Post[1], k32PostPixels);
                }
            }
            // #1494 K17 RB-A: the pre-present readback census of the image this
            // direct present is about to serve, taken at the last seat before
            // presentDirect transitions it to PRESENT_SRC. Direct presents
            // only (a borrowed image is what the present serves); the probe
            // fires only inside the leg-fixed present window, so an unarmed
            // or out-of-window present pays one boolean check.
            if (presentedCandidateBorrowed
                    && Discrim1494PresentProbe.k17ShouldReadback(seatOwner.framePresentedFromVulkan + 1)) {
                int[] k17Pixels = seatOwner.facet$readImageRectangle(presentedCandidateImage, 0, 0,
                        funnel.targetWidth, funnel.targetHeight, funnel.frameTarget.colorImageLayout());
                Discrim1494PresentProbe.logK17Readback(seatOwner.framePresentedFromVulkan + 1,
                        frame.frameId, presentedCandidateImage, k17Pixels);
            }
            if (presentBorrow != null) {
                funnel.lastPresentResult = funnel.swapchain.presentDirect(funnel.frameTarget);
            } else if (ownedUntouched) {
                // #1494: the composed present would serve an owned image this frame never
                // wrote; the previous image stays on screen, as with a dropped borrow.
                funnel.lastPresentResult = "present image: the frame did not write its owned"
                        + " image, so the composed present is refused (the previous image stays"
                        + " on screen; the frame is dropped)";
            } else {
                int presentSourceLayout = funnel.frameTarget.colorImageLayout();
                funnel.lastPresentResult = funnel.swapchain.presentImage(funnel.frameTarget.colorImage(),
                        presentSourceLayout, funnel.targetWidth, funnel.targetHeight,
                        org.lwjgl.vulkan.VK10.VK_NULL_HANDLE, org.lwjgl.vulkan.VK10.VK_NULL_HANDLE,
                        GllessFrameTarget.COLOR_RENDER_LAYOUT);
                funnel.frameTarget.noteColorImageLayout(GllessFrameTarget.COLOR_RENDER_LAYOUT);
                if (funnel.swapchain.lastPresentSubmitDone()) {
                    VulkanGlTexture.noteExternalConfirmedForeignLayout(
                            funnel.frameTarget.colorImage(), GllessFrameTarget.COLOR_RENDER_LAYOUT);
                }
            }
            long presentImageNanos = System.nanoTime() - presentImageStartedNanos;
            this.swapPointImageNanos += presentImageNanos;
            facet$noteSwapPointImage(presentImageNanos);
            funnel.presentAttempts++;
            funnel.presentSkipReason = ownedUntouched
                    ? "owned image not written this frame" : "presented";
            reached = !ownedUntouched && funnel.swapchain.lastPresentSucceeded();
            if (reached) {
                funnel.frameTarget.facet$notePresentedFrame(presentedCandidateImage,
                        presentedCandidateLayout, presentedCandidateBorrowed);
                seatOwner.framePresentedFromVulkan++;
                // Attribute the dumps this present wrote to this presented frame. The fixture can only observe
                // the file once per render tick and several presents can pass in that window (measured: the
                // startup request's file first existed while the counter read 16), which is why the frame is
                // named from the write rather than from the observation. Several requests can be pending at
                // once, so the attribution is kept per file name rather than as one "last write".
                java.util.Map<String, Long> writes = funnel.swapchain.dumpWriteSerialByPath();
                if (!writes.isEmpty()) {
                    for (java.util.Map.Entry<String, Long> write : writes.entrySet()) {
                        Long seen = funnel.seenDumpWriteSerialByName.get(write.getKey());
                        if (seen == null || seen.longValue() != write.getValue().longValue()) {
                            funnel.seenDumpWriteSerialByName.put(write.getKey(), write.getValue());
                            funnel.presentedDumpWrittenFrames.put(write.getKey(),
                                    Integer.valueOf(seatOwner.framePresentedFromVulkan));
                        }
                    }
                }
                long dumpStartedNanos = System.nanoTime();
                dumpFrameIfRequested(seatOwner.framePresentedFromVulkan);
                this.swapPointDumpNanos += System.nanoTime() - dumpStartedNanos;
                // The caller skips the game's own Display.update when this returns true, and that call is also what polls
                // the window's events, so they are polled here instead: input keeps working without the GL swap. Done in
                // this module because the GLFW classes are on its classpath and not on the game module's.
                long pollStartedNanos = System.nanoTime();
                facet$pollEvents();
                this.swapPointPollNanos += System.nanoTime() - pollStartedNanos;
                // The game's own Display.update runs after this and would swap through GL as well. The frame that swap
                // would show is the one just presented, so it is skipped once, at the swap point itself.
                funnel.swapPendingFromVulkan = true;
            } else {
                funnel.presentFailures++;
            }
        } catch (RuntimeException | LinkageError error) {
            funnel.presentFailures++;
            funnel.lastPresentResult = "present threw: " + error;
            reached = false;
        }
        // R-06: the present attempt is complete - the drain, the frame-buffer finish and the present itself
        // have all been submitted against the generation this frame borrowed - so the generation change the
        // swapchain's verdicts asked for is consumed now, before the next frame's borrow is taken at its
        // head. Consuming it at the head of this body instead dropped the generation under the live borrow,
        // which is the ordering VUID-vkQueueSubmit-pCommandBuffers-00070 and the transition frame's
        // VUID-vkCmdDrawIndexed-renderPass-02684 were measured on.
        // DP-18: this tail used to sit inside the try, so a present that threw skipped it entirely - the
        // rebuild the failed present's own verdicts had asked for was never consumed (the stale
        // generation stayed, and every later frame failed the same way). It runs after the catch now:
        // the consumption is idempotent (a verdict whose swapchain is already gone consumes nothing),
        // so the exception path takes the same shape as the return path.
        consumeSwapchainRebuild();
        // FP-1 (plan 8.3 item 8): the next frame's present image is no longer borrowed here, in
        // the present body's tail. The borrow is decided at the frame head, in the backend's
        // beginCommands before the recording opens, where the native pack frame seat is built
        // from the by-then-active target - the tail borrow sat one frame early and outside the
        // frame it served, so a frame whose present was skipped or abandoned carried a borrow
        // decision made for a different frame.
        // A device loss this attempt itself observed (DP-17, routed into the context by the swapchain)
        // latches the backend's stall before the next frame records anything.
        funnel.facet$noteStalledOnDeviceLoss();
        return reached;
    }

    /**
     * Writes the presented image out every N frames when a directory is named, which is how the window's content is
     * inspected over a run: one image at the fixture's capture cannot say whether what is on screen is a loading
     * screen, the world, or a frame that never got drawn.
     */

    private void dumpFrameIfRequested(int presented) {
        if (Lane2ImmediateRecorder.DUMP_PAIRS_AT_PRESENT > 0 && presented == Lane2ImmediateRecorder.DUMP_PAIRS_AT_PRESENT) {
            funnel.dumpChainPairs("present" + presented);
        }
        // Keep the fixture's own dump fresh as well. It asks for it once, and the write happens at the next present;
        // when the run ends before that present - which is what a capture followed by a shutdown does - the file on
        // disk is still the early one, and the picture assertions measure a frame from before the world existed.
        // Re-asking on a cadence bounds the age instead of depending on where the run happens to stop.
        int dumpEvery = Lane2ImmediateRecorder.PRESENTED_DUMP_EVERY;
        if (funnel.presentedDumpPath != null && dumpEvery > 0 && presented % dumpEvery == 0) {
            funnel.swapchain.requestPresentedImageDump(funnel.presentedDumpPath);
        }
        String directory = Lane2ImmediateRecorder.FRAME_DUMP_DIR;
        if (directory == null) {
            return;
        }
        if (Lane2ImmediateRecorder.FRAME_DUMP_EVERY <= 0 || presented % Lane2ImmediateRecorder.FRAME_DUMP_EVERY != 0) {
            return;
        }
        if (funnel.frameDumpsWritten >= Lane2ImmediateRecorder.FRAME_DUMP_COUNT) {
            return;
        }
        funnel.frameDumpsWritten++;
        facet$dumpPresentedImage(java.nio.file.Paths.get(directory, "frame-" + presented + ".png"));
    }

    /** Polls the window's events. The caller skips Display.update when a frame was presented, and that call polls them. */
    public void facet$pollEvents() {
        // The loop span's event-pump part (q-facet-v040-0713): this pump belongs to the present it runs
        // inside, which is the present that opens the outside interval filed at the next boundary.
        long outsideStarted = FrameBudgetTimings.outsidePartStarted();
        try {
            if (!FacetWindow.sdl()) {
                // SDL pumps its own events in the loader's frame loop; calling GLFW there would be a
                // NoClassDefFoundError on 0.7.
                org.lwjgl.glfw.GLFW.glfwPollEvents();
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Polling is not worth failing a frame over.
        } finally {
            FrameBudgetTimings.outsideEventsEnded(outsideStarted);
        }
    }

    /**
     * {@return whether a presented frame is still waiting for the game's swap point, consuming that fact}.
     * <p>
     * True at most once per presented frame: the caller uses it to skip the GL swap for a frame Vulkan already showed,
     * and the answer is cleared here so that a frame which was not presented still swaps through GL.
     */
    public boolean facet$consumeSwapPendingFromVulkan() {
        boolean pending = funnel.swapPendingFromVulkan;
        funnel.swapPendingFromVulkan = false;
        if (pending) {
            funnel.glSwapsSkipped++;
        }
        return pending;
    }

    /**
     * {@return the mean of the last image presented to the swapchain}, or -1 when it was not read back.
     * <p>
     * Exposed so the fixture can record it at the capture: an earlier comparison of this mean against the GL screenshot's
     * was wrong because the two were taken at different moments, and a value recorded at the capture is the same frame.
     * It is only meaningful with {@code -Dfacet.vulkan.presentReadback=true}.
     */
    public double facet$presentedImageMean() {
        return funnel.swapchain == null ? -1.0D : funnel.swapchain.lastPresentedMean();
    }

    /**
     * Requests a PNG of the next acquired/presented image, not the last-presented image.
     * <p>
     * Readback and frame attribution belong to the present path. Requests survive lazy creation and wrapper replacement;
     * accepting one does not mean its PNG has been written. Never read a swapchain image after presentation released it.
     */
    public boolean facet$dumpPresentedImage(java.nio.file.Path path) {
        if (path == null) {
            return false;
        }
        if (funnel.swapchain == null) {
            // The loading phase's request: accepted and held, because the swapchain is created on the present path and
            // the splash's own last updateDisplay() is this run's first present. Returning false here made the fixture
            // record "could not be requested" for a frame that was about to be presented - the request was possible,
            // it just had no object to write through yet.
            funnel.pendingPresentedDumps.add(path);
            funnel.presentedImageDumpRequested = true;
            return true;
        }
        funnel.swapchain.requestPresentedImageDump(path);
        funnel.presentedDumpPath = path;
        funnel.presentedImageDumpRequested = true;
        return true;
    }

    // ---- The published-frame-texture machinery and the swapchain seat supply (S3-b E6) ----
    // Moved from VulkanBackendAdapter: the publication census's image half (the wrapper half stays in
    // PublishedFrameTextures), the publish/unpublish entries, the layout transition walk, the stale-name
    // prune, the pair-recreation scan and the seat supply. Backend state the machinery reads (the frame
    // target, the registry, the command buffer, the pass attachments) is reached through the backend,
    // exactly as the present path above reaches the swapchain field.

    /**
     * The published wrapper for the chain's adopted output: the renderer's off-target colour image under the GL name
     * the game's composite binds, plus the name and the image handle it was published for.
     * <p>
     * The pair is published from the chain's adoption, the one place that knows both the identity -&gt; GL name
     * association (reported by the game's own framebuffer bind) and the image the chain actually runs on. Publishing
     * is idempotent for the same handles, so a per-frame call returns the same wrapper and the descriptor keys the
     * immediate path cached stay valid. The image handle is kept so a pair recreated at a new size - whose wrapper
     * would name a destroyed image - is unpublished instead of transitioned.
     */
    VulkanGlTexture publishedChainOutput;
    int publishedChainTexture;
    long publishedChainImage;
    /** The framebuffer identity whose chain pair the published chain output is the image of. */
    long publishedChainIdentity;
    /**
     * Every game colour texture name published over the chain pair's image, as its *image handle*, so a pair
     * recreated at a new size can be unpublished from every name it stood for instead of only from the outline's.
     * <p>
     * The name-to-wrapper half of this census is `PublishedFrameTextures.published` (refactoring plan R1b); the
     * backend's own `Map<Integer, VulkanGlTexture> publishedFrameTextures` stood beside it and was read by nothing -
     * the plan's R8 item "the duplicated publication display". It is removed here, and the image-handle map below
     * stays because it is read at :10453/:10492/:10539.
     */
    final it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap publishedFrameImages =
            new it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap();

    /**
     * The shared depth store key each depth-published GL name stands for, beside {@link #publishedFrameImages}.
     * <p>
     * A depth publication's layout record lives in the frame target's shared depth store, not in a pair, so the
     * transition walk needs the key to report the wrapper's moves back into the store - the report the owner's
     * next attachment acquire reads its source layout from (SHADOW-NATIVE-DESIGN section 3.4). Colour names are
     * absent here; presence in this map is what makes a published name a depth publication.
     */
    final it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap publishedFrameDepthKeys =
            new it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap();

    /** The published GL names, formatted like the boxed key set it replaced so log readers see the same text. */
    String publishedFrameNames() {
        return java.util.Arrays.toString(this.publishedFrameImages.keySet().toIntArray());
    }

    /**
     * Name-to-image resolution cached for the transition loop, rebuilt only when the publication set or a chain pair
     * changes. The loop runs once per window (about fifty a frame on a world scene), and it used to prune and rebuild
     * its map views on every one of them.
     */
    private long publishedCacheVersion = Long.MIN_VALUE;
    private long publishedCachePairs = Long.MIN_VALUE;
    /**
     * The frame target's colour image as of the last prune and cache rebuild. The prune's liveness rule
     * for a name published over the frame image compares against the live {@code frameTarget.colorImage()},
     * but neither the publication version nor the pair generation moves when that image does - the
     * borrowed swapchain image rotates every frame, and a borrow bypass swaps in the owned image - so
     * without this component the prune never re-ran once the chain pairs settled, and the main name
     * stayed published over a single already-presented swapchain image.
     */
    private long publishedCacheFrameImage = Long.MIN_VALUE;
    /**
     * Whether any entry in the current published-texture cache actually stands for the frame target's
     * colour image. On direct present, {@code frameTarget.colorImage()} rotates every frame with the
     * borrowed swapchain image; when no published name points at the frame image, that rotation
     * cannot make any cached name stale, so skipping the frame-image key component avoids a
     * per-frame false miss, stale-name prune scan, and 6-array cache reallocation.
     */
    private boolean publishedCacheHasFrameImage;

    // Sampling-side published-walk deduplication (prodscan18): when a window's sampling walk
    // has already run on this command buffer and neither any foreign layout, publication set,
    // chain-pair generation, frame target image (if published), nor pass-attached target has
    // changed since, repeating the 38-name loop is a pure no-op.
    private boolean sampledWalkValid;
    private long sampledWalkCmdAddr;
    private long sampledWalkFrameId = Long.MIN_VALUE;
    private long sampledWalkLayoutEpoch = Long.MIN_VALUE;
    private long sampledWalkVersion = Long.MIN_VALUE;
    private long sampledWalkPairs = Long.MIN_VALUE;
    private long sampledWalkFrameImage = Long.MIN_VALUE;
    private long sampledWalkAttachedColor;
    private long sampledWalkAttachedDepth;


    private int[] cachedNames = new int[0];
    private VulkanGlTexture[] cachedWrappers = new VulkanGlTexture[0];
    private long[] cachedImages = new long[0];
    /**
     * The chain-pair identity each cached name's image stands for, resolved once per cache rebuild.
     * <p>
     * The transition loop used to ask {@code chainPairIdentityForImage} for every name on every window - a hash lookup
     * per name per window, and the loop runs once per window (35.8 a frame on the measured world scene). The answer
     * only changes when the pair generation changes, which is already part of the cache key, so it is resolved here
     * with the rest of the cache instead of 35.8 times a frame.
     */
    private long[] cachedPairIdentities = new long[0];

    /**
     * The chain-pair colour slot each cached name's image fills, resolved with the rest of the cache.
     * <p>
     * The walk used to re-resolve this per name per pass through
     * {@code chainPairColorSlotForImage} - a pair lookup plus a slot scan - although the answer only
     * changes when the pair generation changes, which is already part of the cache key (the same
     * argument as {@link #cachedPairIdentities}). -1 for a name that fills no slot.
     */
    private int[] cachedPairSlots = new int[0];

    /**
     * The shared depth store key each cached name stands for, 0 for a colour name, resolved with the rest of the
     * cache: the walk reports a depth wrapper's layout moves into the store under this key, and resolving it per
     * window would be the same per-name lookup the pair-identity cache exists to avoid.
     */
    private long[] cachedDepthKeys = new long[0];

    /**
     * The pair generation each identity's stale-name scan last completed for, and the publication version it saw.
     * <p>
     * The scan re-points names whose image died with a recreated pair, so it can only find one when that identity's
     * pair was recreated or the publication set moved. The key used to be the identity and the pair's colour image,
     * which is the same thing only while one identity is bound: the measured world scene binds thirteen of
     * GregTech's post-chain framebuffers a frame, so the key missed on every window and the scan walked all published
     * names (38) with two boxed-key lookups each, thirteen times a frame. That is the whole of {@code winHead}'s
     * 0.1 ms a frame, and it is a scan that could not have found anything - no pair was recreated between those
     * windows. The generation is the counter that moves when one is, and it is per identity, so a window for one
     * framebuffer cannot consume the scan another framebuffer still needs.
     */
    private final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap syncScanGenerations =
            new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();
    private long syncScanVersion = Long.MIN_VALUE;
    /** The frame target's pair-generation total when the memo was last used, so a new target clears it. */
    private long syncScanTotal = Long.MIN_VALUE;

    /**
     * GL name -> the slot of the owner's chain pair its published image fills (0 = the pair's own, absent = 0). A
     * name over a tuple slot must be re-published over that slot's live image, not over slot 0's.
     */
    final it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap publishedFrameImageSlots =
            new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();

    /** Follows a chain pair handed over to another identity: its names now belong to that one. */
    void facet$notePairHandedOver(long from, long to) {
        for (it.unimi.dsi.fastutil.ints.Int2LongMap.Entry entry
                : this.publishedFrameImageIdentities.int2LongEntrySet()) {
            if (entry.getLongValue() == from) {
                entry.setValue(to);
            }
        }
        if (this.publishedChainOutput != null && this.publishedChainIdentity == from) {
            this.publishedChainIdentity = to;
        }
    }

    /** GL name -> the chain-pair identity its published image belongs to. MIN_VALUE/absent = not a chain image. */
    final it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap publishedFrameImageIdentities =
            createPublishedFrameImageIdentities();

    private static it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap createPublishedFrameImageIdentities() {
        it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap map =
                new it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap();
        map.defaultReturnValue(Long.MIN_VALUE);
        return map;
    }

    // The published-frame-texture machinery the PostChainBridge used to house, seated in the
    // backend with the bridge's retirement (ruling step 5) and moved here in S3-b E6: publication,
    // the layout transition walk, the stale-name prune and the pair-recreation scan all operate
    // on the publication state below; the backend keeps delegating doors under the same names.
    // to FrameCoordinator ownership at E7.
    /**
     * Publishes a game framebuffer's colour texture name over the chain pair's image, and keeps it current.
     * <p>
     * One entry per GL texture name, holding the image that name currently stands for. The same name is published
     * again only when the pair has been recreated (a new size makes a new image); a recreated pair's old image is
     * destroyed, so the wrapper that named it is unpublished first - the rule {@code facet$syncPublishedChainOutput}
     * follows for the outline's name. Called from the off-target pass that draws the game's own framebuffer into the
     * pair, which is the moment both facts are true: the identity being drawn is known, and the image its draws land in
     * is the pair.
     */
    /**
     * {@return the layout a published wrapper is born declaring for the image it stands for}.
     * <p>
     * Pair images rest in {@code GENERAL} under the pair contract, so GENERAL is their true declaration. The
     * frame colour image rests in {@link GllessFrameTarget#COLOR_RENDER_LAYOUT} since PR #551, and a wrapper
     * born declaring GENERAL for it made every descriptor path that reads the wrapper's recorded layout
     * declare a layout the image was not in - the title-screen VUID-vkCmdDraw-None-09600 of
     * q-facet-v040-0403/0404 (declaration GENERAL, image in COLOR_ATTACHMENT_OPTIMAL). Static and pure so
     * the decision is pinned by contract test without a device.
     */
    static int facet$publishedDeclaredLayout(boolean frameImage) {
        return frameImage ? GllessFrameTarget.COLOR_RENDER_LAYOUT
                : org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL;
    }

    /**
     * {@return the reason this publication's arguments refuse it}, or {@code null} when the
     * publication may proceed: {@code name-zero} and {@code image-zero} can only arrive past
     * the recorder doors' own loud refusals (an internal inconsistency), while
     * {@code extent-nonpositive} is a state a caller can legitimately be in - the slot-0 and
     * extra-slot doors resolve an unreported extent to the target's size, which is still 0
     * before the first frame entry sizes it. Static and pure so the split is pinned without
     * a device.
     */
    static String facet$publishFrameTextureRefusal(int glTextureName, long image, int width, int height) {
        if (glTextureName == 0) {
            return "name-zero";
        }
        if (image == 0L) {
            return "image-zero";
        }
        return width <= 0 || height <= 0 ? "extent-nonpositive" : null;
    }

    // #1494 K32 (PREREG-K32, issue #1494 comment 7869542968): the
    // M32-C provenance snapshot - the off target's live pairs, the
    // owned image and the live borrow, registered in the probe when
    // the audit interval's first census entry lands. Recording only;
    // no production allocation path is touched.
    private void k32SnapshotProvenance(GllessFrameTarget offTarget) {
        if (!Discrim1494PresentProbe.k32ProvSnapshotPending()) {
            return;
        }
        if (offTarget != null) {
            long defaultImage = offTarget.offTargetColorImage();
            if (defaultImage != 0L) {
                Discrim1494PresentProbe.noteK32Provenance(defaultImage,
                        Discrim1494PresentProbe.K32_DEFAULT_PAIR, Long.MIN_VALUE, 0,
                        funnel.targetWidth, funnel.targetHeight,
                        offTarget.colorFormat(), -1L);
            }
            for (long identity : offTarget.chainPairIdentities()) {
                int slots = Math.max(1, offTarget.chainPairColorCount(identity));
                for (int slot = 0; slot < slots; slot++) {
                    long image = slot == 0 ? offTarget.chainPairColorImage(identity)
                            : offTarget.chainPairColorImageAt(identity, slot);
                    if (image == 0L) continue;
                    Discrim1494PresentProbe.noteK32Provenance(image,
                            slot > 0 ? Discrim1494PresentProbe.K32_CHAIN_PAIR_SLOT
                                    : Discrim1494PresentProbe.K32_CHAIN_PAIR,
                            identity, slot, offTarget.chainPairWidth(identity),
                            offTarget.chainPairHeight(identity),
                            offTarget.chainPairFormatClass(identity).vkFormat(),
                            offTarget.chainPairGeneration(identity));
                }
            }
        }
        if (funnel.frameTarget instanceof GllessFrameTarget gft) {
            long owned = gft.facet$ownedColorImage();
            if (owned != 0L) {
                Discrim1494PresentProbe.noteK32Provenance(owned,
                        Discrim1494PresentProbe.K32_FRAME_OWNED, Long.MIN_VALUE, 0,
                        funnel.targetWidth, funnel.targetHeight,
                        gft.colorFormat(), -1L);
            }
            if (gft.hasLivePresentBorrow()) {
                long borrowed = funnel.frameTarget.colorImage();
                if (borrowed != 0L) {
                    Discrim1494PresentProbe.noteK32Provenance(borrowed,
                            Discrim1494PresentProbe.K32_FRAME_BORROWED, Long.MIN_VALUE, 0,
                            funnel.targetWidth, funnel.targetHeight,
                            gft.colorFormat(), -1L);
                }
            }
        }
        Discrim1494PresentProbe.noteK32ProvSnapshotDone();
    }

    // #1494 K32 M32-A: one door census entry - route class and true
    // resting layout computed from the same comparisons the door
    // itself makes below, then a readback under the true layout.
    // Recording only; the K29 seat above stays for continuity but is
    // excluded from the K32 verdict.
    private void k32CensusDoor(int glTextureName, long image, long view, int width, int height,
            boolean earlyReturn) {
        if (!Discrim1494PresentProbe.k32ShouldCensus()) {
            return;
        }
        GllessFrameTarget offTarget = funnel.offTargetTarget();
        k32SnapshotProvenance(offTarget);
        boolean borrowed = funnel.frameTarget instanceof GllessFrameTarget gft
                && gft.hasLivePresentBorrow() && image == funnel.frameTarget.colorImage();
        boolean owned = funnel.frameTarget instanceof GllessFrameTarget gft2
                && image == gft2.facet$ownedColorImage();
        long identity = offTarget == null ? Long.MIN_VALUE : offTarget.chainPairIdentityForImage(image);
        int slot = identity == Long.MIN_VALUE ? 0 : offTarget.chainPairColorSlotForImage(identity, image);
        String route;
        int trueLayout;
        if (borrowed) {
            route = Discrim1494PresentProbe.K32_FRAME_BORROWED;
            trueLayout = funnel.frameTarget.colorImageLayout();
        } else if (owned) {
            route = Discrim1494PresentProbe.K32_FRAME_OWNED;
            trueLayout = ((GllessFrameTarget) funnel.frameTarget).facet$ownedColorImageLayout();
        } else if (offTarget != null && image == offTarget.offTargetColorImage()) {
            route = Discrim1494PresentProbe.K32_DEFAULT_PAIR;
            trueLayout = org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL;
        } else if (identity != Long.MIN_VALUE) {
            route = slot > 0 ? Discrim1494PresentProbe.K32_CHAIN_PAIR_SLOT
                    : Discrim1494PresentProbe.K32_CHAIN_PAIR;
            trueLayout = slot > 0 ? offTarget.chainPairColorLayoutAt(identity, slot)
                    : offTarget.chainPairColorLayout(identity);
        } else {
            route = Discrim1494PresentProbe.K32_UNKNOWN;
            trueLayout = facet$publishedDeclaredLayout(false);
        }
        int[] pixels = seatOwner.facet$readImageRectangle(image, 0, 0, width, height, trueLayout);
        Discrim1494PresentProbe.noteK32Census(glTextureName, image, view, width, height, route,
                identity, slot, facet$publishedDeclaredLayout(borrowed || owned), trueLayout,
                earlyReturn, pixels,
                identity != Long.MIN_VALUE && offTarget.isChainPairClearedTransparentBlack(identity));
    }

    // #1494 K32 M32-B: one republication census entry, same form as
    // the door census, at a direct publishExternalImage seat.
    private void k32CensusRepublish(String route, int name, long image, long view,
            long identity, int slot) {
        if (!Discrim1494PresentProbe.k32ShouldCensus()) {
            return;
        }
        GllessFrameTarget offTarget = funnel.offTargetTarget();
        if (offTarget == null || identity == Long.MIN_VALUE) {
            return;
        }
        k32SnapshotProvenance(offTarget);
        int trueLayout = slot > 0 ? offTarget.chainPairColorLayoutAt(identity, slot)
                : offTarget.chainPairColorLayout(identity);
        int[] pixels = seatOwner.facet$readImageRectangle(image, 0, 0,
                funnel.targetWidth, funnel.targetHeight, trueLayout);
        Discrim1494PresentProbe.noteK32Census(name, image, view,
                funnel.targetWidth, funnel.targetHeight, route, identity, slot,
                org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL, trueLayout, false, pixels,
                offTarget.isChainPairClearedTransparentBlack(identity));
    }

    void facet$publishFrameTexture(int glTextureName, long image, long view, int width, int height) {
        String refusal = facet$publishFrameTextureRefusal(glTextureName, image, width, height);
        if (refusal != null) {
            funnel.facet$notePublishFrameTextureRefusal(glTextureName, image, width, height, refusal);
            return;
        }
        // #1494 K29: the colour image's own device readback at this publish
        // door's entry - after the sink pass completed for the frame and
        // before publishExternalImage runs, and before the same-image early
        // return below (which the K28 M2a publish seat could not observe).
        // Probe gated and capped in the probe; the layout is the image's
        // declared resting layout at this seat.
        if (Discrim1494PresentProbe.k29ShouldReadbackPrePublish()) {
            boolean k29FrameImage = funnel.frameTarget != null && (image == funnel.frameTarget.colorImage()
                    || (funnel.frameTarget instanceof GllessFrameTarget gft && image == gft.facet$ownedColorImage()));
            int[] k29Pixels = seatOwner.facet$readImageRectangle(image, 0, 0, width, height,
                    facet$publishedDeclaredLayout(k29FrameImage));
            Discrim1494PresentProbe.noteK29PrePublish(glTextureName, image, k29Pixels);
        }
        // #1494 K31 M31-C: the same door's readback corrected to the
        // image's true resting layout - the owned image rests in
        // SHADER_READ_ONLY_OPTIMAL after materialization, not in the
        // declared COLOR_ATTACHMENT_OPTIMAL the K29 seat passes, so in
        // the materialized shape the K29 barrier oldLayout disagrees
        // with the image. Recording only.
        if (Discrim1494PresentProbe.k31ShouldReadbackPublishCorrected()) {
            int k31Layout;
            if (funnel.frameTarget instanceof GllessFrameTarget k31Gft
                    && image == k31Gft.facet$ownedColorImage()) {
                k31Layout = k31Gft.facet$ownedColorImageLayout();
            } else if (funnel.frameTarget != null && image == funnel.frameTarget.colorImage()) {
                k31Layout = funnel.frameTarget.colorImageLayout();
            } else {
                k31Layout = facet$publishedDeclaredLayout(false);
            }
            int[] k31Pixels = seatOwner.facet$readImageRectangle(image, 0, 0, width, height,
                    k31Layout);
            Discrim1494PresentProbe.noteK31Publish(glTextureName, image, k31Pixels);
        }
        // #1494 K32 M32-A: census every door call in the interval,
        // including the same-image early return below.
        k32CensusDoor(glTextureName, image, view, width, height,
                funnel.publishedTextures.published(glTextureName) != null
                        && this.publishedFrameImages.get(glTextureName) == image);
        VulkanGlTexture current = funnel.publishedTextures.published(glTextureName);
        // One lookup: image is non-zero here (the guard above), so 0 is the absent sentinel.
        if (current != null && this.publishedFrameImages.get(glTextureName) == image) {
            return;
        }
        if (current != null) {
            seatOwner.facet$registry().unpublishExternalImage(glTextureName);
        }
        // The frame colour image is the one published image whose resting layout is not GENERAL: it rests in
        // COLOR_RENDER_LAYOUT, so its wrapper must be born declaring that layout (q-facet-v040-0404). Every
        // other publication here is a pair or pair-adjacent image under the GENERAL contract.
        boolean frameImage = funnel.frameTarget != null && (image == funnel.frameTarget.colorImage()
                || (funnel.frameTarget instanceof GllessFrameTarget gft && image == gft.facet$ownedColorImage()));
        VulkanGlTexture published = seatOwner.facet$registry().publishExternalImage(glTextureName, image, view,
                width, height, facet$publishedDeclaredLayout(frameImage));
        if (published == null) {
            funnel.facet$notePublishRegistryRefusal(glTextureName, image, width, height, false);
            return;
        }
        funnel.publishedTextures.putPublished(glTextureName, published);
        this.publishedFrameImages.put(glTextureName, image);
        // #1494 K28 M2a: the published image's own device readback, taken at
        // this publish seat immediately after the publish succeeded (probe
        // gated and capped in the probe). The declared layout is the image's
        // resting layout at this seat.
        if (Discrim1494PresentProbe.k28ShouldReadbackPublish()) {
            int[] k28Pixels = seatOwner.facet$readImageRectangle(image, 0, 0, width, height,
                    facet$publishedDeclaredLayout(frameImage));
            Discrim1494PresentProbe.noteK28Publish(glTextureName, image, width, height, k28Pixels);
        }
        funnel.publishedTextures.noteCreated();
        // Which image this name stands for decides the layout a descriptor from it declares: a pair image is attached
        // by a pass that declares GENERAL, and pair images stay in GENERAL, so it must declare GENERAL too.
        GllessFrameTarget offTarget = funnel.offTargetTarget();
        // The frame image is NOT pair-marked: the pair mark is the standing GENERAL declaration, and it is
        // only true for images that rest in GENERAL. Since the frame colour image came to rest in
        // COLOR_ATTACHMENT_OPTIMAL, a GENERAL declaration for its published name is a falsehood the first
        // window that samples the name exposes (VUID-vkCmdDraw-None-09600: descriptor GENERAL, image in the
        // render layout, and the walk's pair arm serving no transition). Unmarked, the name is a normal
        // sampled name: its descriptor declares SHADER_READ_ONLY_OPTIMAL and the walk's sampling side
        // serves that transition, like every other published texture. The owner's own acquire names the
        // tracked layout it restores from, so a sampling move in between is the same lag every published
        // name's owner already lives with.
        published.notePairImage(!frameImage && offTarget != null && (offTarget.isChainPairColorImage(image)
                || image == offTarget.offTargetColorImage()));
        if (frameImage && funnel.frameTarget instanceof GllessFrameTarget gft) {
            published.noteExternalFormat(gft.colorFormat());
        }
        if (offTarget != null) {
            long owner = offTarget.chainPairIdentityForImage(image);
            if (!frameImage) {
                published.noteExternalFormat(owner != Long.MIN_VALUE
                        ? offTarget.chainPairFormatClass(owner).vkFormat() : offTarget.colorFormat());
            }
            if (owner != Long.MIN_VALUE) {
                this.publishedFrameImageIdentities.put(glTextureName, owner);
                int slot = offTarget.chainPairColorSlotForImage(owner, image);
                if (slot > 0) {
                    this.publishedFrameImageSlots.put(glTextureName, slot);
                } else {
                    this.publishedFrameImageSlots.remove(glTextureName);
                }
            } else {
                this.publishedFrameImageIdentities.remove(glTextureName);
                this.publishedFrameImageSlots.remove(glTextureName);
            }
        }
    }

    /**
     * The depth twin of {@link #facet$publishFrameTexture}: one GL depth texture name over the shared depth
     * image that stands for it (SHADOW-NATIVE-DESIGN section 3.4).
     * <p>
     * The name's store key is recorded beside the publication ({@code publishedFrameDepthKeys}), because the
     * shared depth store - not a pair - holds this image's layout record, and the transition walk reports the
     * wrapper's moves back into it. No pair identity is recorded: the pair owner map names colour images only,
     * and the stale-name prune reads the store for depth names instead.
     */
    /**
     * {@return the reason this depth publication's arguments refuse it}, or {@code null}
     * when the publication may proceed, in the source guard's own order:
     * {@code name-zero}, {@code image-zero}, {@code view-zero}, {@code depthkey-zero},
     * {@code extent-nonpositive}. Every arm can only arrive past the recorder door's own
     * loud refusals - {@code facet$publishDepthFromSharedStore} checks the image, the view,
     * the extent record and the layout record with named reasons before calling, and the
     * depth key it passes is {@code RenderTargetRegistry.rawColorTextureIdentity}, a
     * synthesized identity that is never zero - so each one counted is an internal
     * inconsistency, not a state a caller can legitimately be in. Static and pure so the
     * split is pinned without a device.
     */
    static String facet$publishFrameDepthTextureRefusal(int glTextureName, long image, long view,
            long depthKey, int width, int height) {
        if (glTextureName == 0) {
            return "name-zero";
        }
        if (image == 0L) {
            return "image-zero";
        }
        if (view == 0L) {
            return "view-zero";
        }
        if (depthKey == 0L) {
            return "depthkey-zero";
        }
        return width <= 0 || height <= 0 ? "extent-nonpositive" : null;
    }

    void facet$publishFrameDepthTexture(int glTextureName, long image, long view, int width, int height,
            int declaredLayout, long depthKey) {
        String refusal = facet$publishFrameDepthTextureRefusal(glTextureName, image, view, depthKey, width, height);
        if (refusal != null) {
            funnel.facet$notePublishFrameDepthTextureRefusal(glTextureName, image, width, height, refusal);
            return;
        }
        VulkanGlTexture current = funnel.publishedTextures.published(glTextureName);
        if (current != null && current.isDepthExternal()
                && this.publishedFrameImages.get(glTextureName) == image
                && this.publishedFrameDepthKeys.get(glTextureName) == depthKey) {
            return;
        }
        if (current != null) {
            seatOwner.facet$registry().unpublishExternalImage(glTextureName);
        }
        VulkanGlTexture published = seatOwner.facet$registry().publishExternalDepthImage(glTextureName, image, view,
                width, height, declaredLayout);
        if (published == null) {
            funnel.facet$notePublishRegistryRefusal(glTextureName, image, width, height, true);
            return;
        }
        funnel.publishedTextures.putPublished(glTextureName, published);
        this.publishedFrameImages.put(glTextureName, image);
        this.publishedFrameDepthKeys.put(glTextureName, depthKey);
        funnel.publishedTextures.noteCreated();
    }

    /** Drop wrappers for a deleted target before its owner retires the image and view. */
    void facet$forgetPublishedTarget(long identity) {
        it.unimi.dsi.fastutil.objects.ObjectIterator<it.unimi.dsi.fastutil.ints.Int2LongMap.Entry> it =
                this.publishedFrameImageIdentities.int2LongEntrySet().fastIterator();
        while (it.hasNext()) {
            it.unimi.dsi.fastutil.ints.Int2LongMap.Entry entry = it.next();
            if (entry.getLongValue() != identity) continue;
            int name = entry.getIntKey();
            seatOwner.facet$registry().unpublishExternalImage(name);
            funnel.publishedTextures.removePublished(name);
            this.publishedFrameImages.remove(name);
            this.publishedFrameImageSlots.remove(name);
            it.remove();
        }
        if (this.publishedChainOutput != null && this.publishedChainIdentity == identity) {
            seatOwner.facet$registry().unpublishExternalImage(this.publishedChainTexture);
            this.publishedChainOutput = null;
            this.publishedChainTexture = 0;
            this.publishedChainImage = 0L;
            this.publishedChainIdentity = 0L;
        }
        // Depth publications record no pair identity, so they are matched through the depth record instead -
        // which the caller still holds at this point (it clears the identity's depth binding after this
        // returns). A name whose depth texture belongs to the forgotten identity is unpublished with the
        // colour names, before the shared depth store entry it stands for is retired.
        it.unimi.dsi.fastutil.objects.ObjectIterator<it.unimi.dsi.fastutil.ints.Int2LongMap.Entry> depthIt =
                this.publishedFrameDepthKeys.int2LongEntrySet().fastIterator();
        while (depthIt.hasNext()) {
            it.unimi.dsi.fastutil.ints.Int2LongMap.Entry entry = depthIt.next();
            int name = entry.getIntKey();
            if (funnel.publishedTextures.identityForDepthTexture(name) != identity) continue;
            seatOwner.facet$registry().unpublishExternalImage(name);
            funnel.publishedTextures.removePublished(name);
            this.publishedFrameImages.remove(name);
            depthIt.remove();
        }
    }

    /**
     * Whether the published-name walk has to visit one name.
     * <p>
     * The sampling side always does: it is the direction that has to cover every name a draw in the pass might sample,
     * and that set is not known at the walk. The attach side only has to visit the names whose image the pass is about
     * to attach, so the hand-back skips names over other images. {@code attachImage == 0} means the caller did not name an
     * image, and the walk keeps its old, unconditional behaviour.
     * <p>
     * Static and package-private so the rule is testable without a device: the walk itself needs a GPU, but "which
     * names may be skipped" is arithmetic, and a green test here is not evidence that a transition happened.
     *
     * @param general     {@code true} for the attach-side hand-back
     * @param attachImage the image the pass attaches, or 0 when the caller did not narrow
     * @param publishedImage the image the published name stands for, 0 when it has none
     */
    static boolean facet$attachHandBackNeeded(boolean general, long attachImage, long publishedImage) {
        return !general || attachImage == 0L || publishedImage == attachImage;
    }

    /**
     * The same rule for a pass that attaches several images (a multi-target window's whole tuple): the name is
     * visited when any attached image is the one it stands for. A null array is the unnarrowed walk, as
     * {@code attachImage == 0} is above.
     */
    static boolean facet$attachHandBackNeeded(boolean general, long[] attachImages, long publishedImage) {
        if (!general || attachImages == null) {
            return true;
        }
        for (long attachImage : attachImages) {
            if (facet$attachHandBackNeeded(true, attachImage, publishedImage)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Zero-allocation attach hand-back predicate covering a pass's color target(s) AND its borrowed shared depth
     * target (shadow §3.4). When {@code general == false} (sampling side) or all attach arguments are unset
     * (unnarrowed walk), returns {@code true}; otherwise returns {@code true} iff {@code publishedImage} matches
     * {@code attachColor}, {@code attachDepth}, or any element of {@code attachColors}.
     */
    static boolean facet$attachHandBackNeeded(boolean general, long attachColor, long attachDepth,
            long[] attachColors, long publishedImage) {
        if (!general) {
            return true;
        }
        if (attachColor == 0L && attachDepth == 0L && attachColors == null) {
            return true;
        }
        if (attachColor != 0L && publishedImage == attachColor) {
            return true;
        }
        if (attachDepth != 0L && publishedImage == attachDepth) {
            return true;
        }
        if (attachColors != null) {
            for (long candidate : attachColors) {
                if (candidate != 0L && candidate == publishedImage) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * {@return the layout the published-name walk moves one name's image to, and the layout it reports to the
     * image's owner afterwards}.
     * <p>
     * One decision for both the transition and the report, so the two cannot disagree: the walk records a barrier
     * to this value and then reports this value (read back as the wrapper's recorded destination). The sampling
     * side ({@code general == false}) is {@code SHADER_READ_ONLY_OPTIMAL} for every published image - the layout
     * the sampling descriptors declare. The attach side differs by kind: a colour image's owner attaches it in
     * {@code GENERAL}, the layout its pass declares, but a depth image's owner attaches it in its own layout
     * ({@code ownerLayout}, normally {@code DEPTH_STENCIL_ATTACHMENT_OPTIMAL}) - {@code GENERAL} is a value the
     * depth owner's records never use, and handing a depth image back there left the owner's store record naming
     * a layout the next draw's descriptor did not declare (item 537 wall (c): the two
     * {@code VUID-vkCmdDraw-None-09600} on the published depth image).
     * <p>
     * Static and package-private so the rule is testable without a device, like
     * {@link #facet$attachHandBackNeeded}: a green test here pins the decision table, not a recorded barrier.
     *
     * @param depth       {@code true} when the published name stands for a depth image (it carries a depth key)
     * @param general     {@code true} for the attach-side hand-back, {@code false} for the sampling side
     * @param ownerLayout the layout the depth image's owner attaches it in; ignored for colour names and on the
     *                    sampling side
     */
    static int facet$publishedHandBackLayout(boolean depth, boolean general, int ownerLayout) {
        if (!general) {
            return org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        }
        return depth ? ownerLayout : org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL;
    }

    /**
     * Pure cache-invalidation predicate for {@link #facet$transitionPublishedFrameTextures}: the
     * frame colour image only invalidates the cache when at least one cached publication actually
     * stands for it ({@code hasFrameImage}), so direct-present swapchain rotation does not trigger
     * a false miss on frames where only chain-pair or shared-depth names are published.
     */
    /**
     * Pure predicate for the sampling-side walk (#1494): a published name stands for the frame
     * target's owned colour image while a present borrow is live. The owned image receives no
     * draws while borrowed, so sampling it as-is presents its bootstrap clear (pure black).
     */
    static boolean facet$walkSamplesOwnedUnderLiveBorrow(
            long publishedImage, long ownedImage, boolean borrowLive) {
        return borrowLive && publishedImage != 0L && ownedImage != 0L && publishedImage == ownedImage;
    }

    static boolean facet$publishedCacheNeedsRebuild(
            long publications, long cachedVersion,
            long pairs, long cachedPairs,
            boolean hasFrameImage, long frameColorImage, long cachedFrameImage) {
        return publications != cachedVersion
                || pairs != cachedPairs
                || (hasFrameImage && frameColorImage != cachedFrameImage);
    }

    /**
     * Pure deduplication predicate for the sampling-side ({@code general == false}) walk of
     * {@link #facet$transitionPublishedFrameTextures}: returns {@code true} only when every
     * input that can change a published texture's layout or attach-skip decision stands
     * unchanged on the same command buffer and frame.
     */
    static boolean facet$sampledWalkStillValid(
            boolean valid,
            long cmdAddr, long lastCmdAddr,
            long frameId, long lastFrameId,
            long layoutEpoch, long lastLayoutEpoch,
            long publications, long lastVersion,
            long pairs, long lastPairs,
            boolean hasFrameImage, long frameColorImage, long lastFrameImage,
            long attachedColor, long lastAttachedColor,
            long attachedDepth, long lastAttachedDepth,
            boolean hasMultiAttach) {
        return valid
                && !hasMultiAttach
                && cmdAddr == lastCmdAddr
                && frameId == lastFrameId
                && layoutEpoch == lastLayoutEpoch
                && publications == lastVersion
                && pairs == lastPairs
                && (!hasFrameImage || frameColorImage == lastFrameImage)
                && attachedColor == lastAttachedColor
                && attachedDepth == lastAttachedDepth;
    }

    private void facet$rebuildPublishedCache(long frameColorImage) {
        int size = funnel.publishedTextures.publishedCount();
        GllessFrameTarget pairOwner = funnel.offTargetTarget();
        this.cachedNames = new int[size];
        this.cachedWrappers = new VulkanGlTexture[size];
        this.cachedImages = new long[size];
        this.cachedPairIdentities = new long[size];
        this.cachedPairSlots = new int[size];
        this.cachedDepthKeys = new long[size];
        boolean hasFrameImage = false;
        for (int i = 0; i < size; i++) {
            int name = funnel.publishedTextures.publishedKeyAt(i);
            VulkanGlTexture wrapper = funnel.publishedTextures.publishedValueAt(i);
            long image = this.publishedFrameImages.get(name);
            this.cachedNames[i] = name;
            this.cachedWrappers[i] = wrapper;
            this.cachedImages[i] = image;
            this.cachedPairIdentities[i] = pairOwner == null || image == 0L
                    ? Long.MIN_VALUE : pairOwner.chainPairIdentityForImage(image);
            this.cachedPairSlots[i] = pairOwner == null || this.cachedPairIdentities[i] == Long.MIN_VALUE
                    ? -1 : pairOwner.chainPairColorSlotForImage(this.cachedPairIdentities[i], image);
            this.cachedDepthKeys[i] = this.publishedFrameDepthKeys.get(name);
            if (image != 0L && frameColorImage != 0L && image == frameColorImage) {
                hasFrameImage = true;
            }
        }
        this.publishedCacheHasFrameImage = hasFrameImage;
    }

    /**
     * Moves every published frame texture to the layout its next use needs.
     * <p>
     * Two uses alternate on the same image: the pass that draws the game's framebuffer into the pair attaches it, which
     * declares GENERAL, and the pass that samples it through the published name has a descriptor declaring
     * SHADER_READ_ONLY_OPTIMAL. {@code general} picks which one is next; the sampling side is the transition that was
     * missing, and its absence is the VUID-vkCmdDraw-None-09600 the vsync leg reported at vkQueueSubmit.
     */
    void facet$transitionPublishedFrameTextures(boolean general) {
        facet$transitionPublishedFrameTextures(general, 0L);
    }

    /**
     * Records a layout move in the pair that owns the image, at the slot the cache resolved for it:
     * slot 0's record is the pair's own, a tuple slot's record is what that slot's acquire barrier
     * reads as its source layout.
     *
     * @return whether the pair's record changed - a settled name (the record already names this
     *         layout) writes nothing, and its caller skips the layout report for it too
     */
    private boolean notePairColorLayout(GllessFrameTarget pairOwner, long identity, int slot, int layout) {
        return pairOwner.noteChainPairColorLayoutAtSlotIfChanged(identity, slot, layout);
    }

    /**
     * The same walk, narrowed on the attach side to the names that stand for the image the pass is about to attach.
     * <p>
     * The hand-back exists for one reason: the pass declares {@code GENERAL} for attachment 0, so every published name
     * whose image that pass attaches has to be moved back before dynamic rendering begins. A name published over a <em>different</em> image is not
     * attached by this pass and is not moved by it, so handing it back is a transition nothing asked for - and the walk
     * that records it runs once per off-target window, over every published name (38 at the end of the measured run).
     * <p>
     * The sampling side ({@code general == false}) is unchanged: it is the direction that has to cover every name a
     * draw in the pass might sample, and that set is not known here.
     *
     * @param general     {@code true} for the attach-side hand-back, {@code false} for the sampling-side transition
     * @param attachImage the image the pass is about to attach, or 0 to hand back every published name as before
     */
    void facet$transitionPublishedFrameTextures(boolean general, long attachImage) {
        facet$transitionPublishedFrameTextures(general, attachImage, 0L, null);
    }

    /** Zero-allocation overload for a single-color pass that may also attach a borrowed shared depth image. */
    void facet$transitionPublishedFrameTextures(boolean general, long attachColor, long attachDepth) {
        facet$transitionPublishedFrameTextures(general, attachColor, attachDepth, null);
    }

    /**
     * The same walk for a pass that attaches several images at once (a multi-target window's tuple): the
     * hand-back covers every attached slot's names, and the sampling side skips every attached slot's names.
     *
     * @param attachImages the images the pass is about to attach, or null to hand back every published name
     */
    void facet$transitionPublishedFrameTextures(boolean general, long[] attachImages) {
        facet$transitionPublishedFrameTextures(general, 0L, 0L, attachImages);
    }

    void facet$transitionPublishedFrameTextures(boolean general, long attachColor, long attachDepth,
            long[] attachImages) {
        if (funnel.publishedTextures.isEmptyPublished() || frame.commandBuffer == null) {
            return;
        }
        long publications = funnel.publishedTextures.publishedVersion();
        GllessFrameTarget cachePairsOwner = funnel.offTargetTarget();
        long pairs = cachePairsOwner == null ? -1L : cachePairsOwner.chainPairGenerationTotal();
        long frameColorImage = funnel.frameTarget == null ? 0L : funnel.frameTarget.colorImage();
        long cmdAddr = frame.commandBuffer.address();
        long layoutEpoch = VulkanGlTexture.foreignLayoutEpoch();
        long attachedColor = funnel.passAttachedColorImage;
        long attachedDepth = funnel.passAttachedDepthImage;
        boolean hasMultiAttach = funnel.passAttachedColorImages != null;
        if (!general && facet$sampledWalkStillValid(
                this.sampledWalkValid,
                cmdAddr, this.sampledWalkCmdAddr,
                frame.frameId, this.sampledWalkFrameId,
                layoutEpoch, this.sampledWalkLayoutEpoch,
                publications, this.sampledWalkVersion,
                pairs, this.sampledWalkPairs,
                this.publishedCacheHasFrameImage, frameColorImage, this.sampledWalkFrameImage,
                attachedColor, this.sampledWalkAttachedColor,
                attachedDepth, this.sampledWalkAttachedDepth,
                hasMultiAttach)) {
            Discrim1494WalkProbe.logWalkSkipped(frame.frameId, cmdAddr);
            return;
        }
        if (general) {
            this.sampledWalkValid = false;
        }
        if (publications != this.publishedCacheVersion || pairs != this.publishedCachePairs
                || (this.publishedCacheHasFrameImage && frameColorImage != this.publishedCacheFrameImage)) {
            this.sampledWalkValid = false;
            // The prune re-publishes a name whose pair image was recreated; it is the reason a stale resolution cannot
            // simply be cached forever, and the generation is part of the key for exactly that case. The frame
            // image is part of the key for the twin case: a name published over it goes stale when the image
            // rotates or is swapped, which neither of the other two components can see — gated on
            // publishedCacheHasFrameImage so direct-present swapchain rotation does not falsely miss when no
            // frame-image name is published.
            facet$pruneStalePublishedNames();
            this.publishedCacheVersion = funnel.publishedTextures.publishedVersion();
            this.publishedCachePairs = pairs;
            this.publishedCacheFrameImage = frameColorImage;
            facet$rebuildPublishedCache(frameColorImage);
            if (funnel.publishedTextures.isEmptyPublished()) {
                return;
            }
        }
        GllessFrameTarget pairOwner = funnel.offTargetTarget();
        // discrim1494walk (#1494, q-facet-v040-2043): the frame target's owned image and borrow
        // state, read once per sampling walk for the non-borrow path instrument. Zero cost unless
        // the probe token is enabled.
        long probeOwnedImage = 0L;
        boolean probeBorrowLive = false;
        if (!general && Discrim1494WalkProbe.enabled()
                && funnel.frameTarget instanceof GllessFrameTarget probeTarget) {
            probeOwnedImage = probeTarget.facet$ownedColorImage();
            probeBorrowLive = probeTarget.hasLivePresentBorrow();
        }
        for (int cachedIndex = 0; cachedIndex < this.cachedNames.length; cachedIndex++) {
            int entryKey = this.cachedNames[cachedIndex];
            VulkanGlTexture entryValue = this.cachedWrappers[cachedIndex];
            long publishedImageHandleValue = this.cachedImages[cachedIndex];
            long publishedImageIdentity = this.cachedPairIdentities[cachedIndex];
            boolean pairImageName = publishedImageIdentity != Long.MIN_VALUE;
            if (!facet$attachHandBackNeeded(general, attachColor, attachDepth, attachImages,
                    publishedImageHandleValue)) {
                // The hand-back is the attach's own precondition: only the names that stand for the image this pass
                // attaches have to be in GENERAL / DEPTH_STENCIL_ATTACHMENT_OPTIMAL for it. A name over another
                // image is not attached here and is not moved here, so the transition would be one nothing asked for.
                continue;
            }
            // The sampling side must not move an image (color OR depth) that this pass is about to attach: the pass
            // declares GENERAL for color attachments and DEPTH_STENCIL_ATTACHMENT_OPTIMAL for depth attachments, so
            // it must stay in the declared attachment layout until the window closes.
            if (!general && (funnel.passAttachedColorImage != 0L || funnel.passAttachedDepthImage != 0L)) {
                if (publishedImageHandleValue != 0L
                        && funnel.facet$passAttachesImage(publishedImageHandleValue)) {
                    funnel.publishedTextures.noteSkippedForAttach();
                    if (funnel.publishedTextures.skippedForAttach() == 1) {
                        frame.reports.record("published name " + entryKey + " stands for the image this pass attaches (0x"
                                + Long.toHexString(funnel.passAttachedColorImage) + "); the sampling-side transition"
                                + " would leave it in SHADER_READ_ONLY under a pass that declares GENERAL, so it is"
                                + " skipped and the attach-side hand-back keeps it in GENERAL");
                    }
                    if (funnel.pairSkipLogs < 8) {
                        // Whether the refusal leaves a draw without the layout its descriptor declares: the count is
                        // of groups that sampled a published chain-pair name, this frame and cumulatively.
                        funnel.pairSkipLogs++;
                        System.out.println("[Facet] FACET_PAIR_SKIP frame=" + frame.frameId
                                + " name=" + entryKey + " attached=0x"
                                + Long.toHexString(funnel.passAttachedColorImage)
                                + " identity=0x" + Long.toHexString(funnel.targetRegistry.currentIdentity())
                                + " samplingDrawsThisRun=" + funnel.pairNameSamplingDraws
                                + " samplingDrawsLastFrame=" + funnel.pairNameSamplingDrawsFrame
                                + " (0 means nothing sampled this name before the skip)");
                    }
                    Discrim1494WalkProbe.logWalkPath(frame.frameId, entryKey,
                            Discrim1494WalkProbe.PATH_ATTACH_SKIP, publishedImageHandleValue,
                            frameColorImage, probeOwnedImage, probeBorrowLive, false,
                            publishedImageHandleValue == 0L
                                    ? org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED
                                    : VulkanGlTexture.foreignLayoutOf(publishedImageHandleValue),
                            -1, cmdAddr);
                    continue;
                }
            }
            // A depth publication is decided apart from the colour names (item 537 wall (c)): its owner's
            // vocabulary has no GENERAL in it, so the hand-back target comes from the same decision the report
            // below uses, with the owner's own attachment layout as the depth answer.
            long depthKey = this.cachedDepthKeys[cachedIndex];
            int pairSlot = this.cachedPairSlots[cachedIndex];
            // Whether this name's pair record actually moves below: a settled name writes nothing
            // and earns no layout report (the report's summary cannot have changed through it).
            boolean pairRecordChanged = false;
            if (general) {
                if (depthKey != 0L) {
                    entryValue.ensureHandBackLayout(frame.commandBuffer, facet$publishedHandBackLayout(true, true,
                            GllessFrameTarget.DEPTH_RENDER_LAYOUT));
                } else if (publishedImageHandleValue != 0L && publishedImageHandleValue == frameColorImage) {
                    entryValue.ensureHandBackLayout(frame.commandBuffer, GllessFrameTarget.COLOR_RENDER_LAYOUT);
                    if (funnel.frameTarget != null) {
                        funnel.frameTarget.noteColorImageLayout(GllessFrameTarget.COLOR_RENDER_LAYOUT);
                    }
                } else {
                    entryValue.ensureGeneralLayout(frame.commandBuffer);
                }
            } else if (pairImageName) {
                // The pair is never moved out of the layout its pass declares, so its sampling transition is not
                // served. Counted, so "the transition was skipped" is a measurement; and the pair's own record follows,
                // because the image is still in GENERAL and a record left at SHADER_READ_ONLY would be stale.
                funnel.publishedTextures.noteSkippedForAttach();
                Discrim1494WalkProbe.logWalkPath(frame.frameId, entryKey,
                        Discrim1494WalkProbe.PATH_PAIR_SKIP, publishedImageHandleValue,
                        frameColorImage, probeOwnedImage, probeBorrowLive, depthKey != 0L,
                        publishedImageHandleValue == 0L
                                ? org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED
                                : VulkanGlTexture.foreignLayoutOf(publishedImageHandleValue),
                        org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL, cmdAddr);
                if (pairOwner != null && publishedImageIdentity != Long.MIN_VALUE) {
                    pairRecordChanged = notePairColorLayout(pairOwner, publishedImageIdentity, pairSlot,
                            org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL);
                }
            } else {
                // discrim1957 (issue #1494, spec facet1954 section 4): walk instrument.
                // Fires before the sampling transition so the pre-transition ledger state is recorded.
                if (funnel.frameTarget instanceof GllessFrameTarget discrimTarget
                        && publishedImageHandleValue != 0L
                        && (publishedImageHandleValue == frameColorImage
                                || publishedImageHandleValue == discrimTarget.facet$ownedColorImage())) {
                    boolean borrowLive = discrimTarget.hasLivePresentBorrow();
                    Discrim1957Probe.logWalk(frame.frameId, publishedImageHandleValue, frameColorImage,
                            discrimTarget.facet$ownedColorImage(), borrowLive,
                            discrimTarget.colorImageLayout(),
                            discrimTarget.facet$ownedColorImageLayout(),
                            VulkanGlTexture.foreignLayoutOf(publishedImageHandleValue),
                            frame.commandBuffer.address());
                    if (publishedImageHandleValue == discrimTarget.facet$ownedColorImage()) {
                        // #1494, VUID-VkImageMemoryBarrier-oldLayout-01197: this name stands for the
                        // frame target's owned colour image, whose layout the owner tracks in its own
                        // fields while the ledger's confirmed fact is written by the present path -
                        // and present stops writing it once presents borrow the swapchain image, so
                        // confirmed can name COLOR_ATTACHMENT_OPTIMAL over an image resting in
                        // SHADER_READ_ONLY_OPTIMAL. Drive this name's transition from the owner's
                        // record instead: reconcile confirmed with the owner's layout (the saved
                        // owned layout while a borrow is live, the live tracked layout otherwise)
                        // before ensureSampledLayout decides the barrier's oldLayout below.
                        int ownerLayout = borrowLive
                                ? discrimTarget.facet$ownedColorImageLayout()
                                : discrimTarget.colorImageLayout();
                        Discrim1957Probe.logOwnedDivergence(frame.frameId, publishedImageHandleValue,
                                VulkanGlTexture.foreignLayoutOf(publishedImageHandleValue), ownerLayout,
                                frame.commandBuffer.address());
                        VulkanGlTexture.syncForeignConfirmedFromOwner(
                                publishedImageHandleValue, ownerLayout);
                    }
                    if (borrowLive && Discrim1957Probe.claimContentProbe()
                            && this.seatOwner != null && this.seatOwner.textureCopyService != null) {
                        try {
                            float mean = this.seatOwner.textureCopyService.facet$sampleImageMean(
                                    discrimTarget.facet$ownedColorImage(),
                                    discrimTarget.width(), discrimTarget.height());
                            Discrim1957Probe.logContentProbe(
                                    discrimTarget.facet$ownedColorImage(), mean);
                        } catch (Throwable probeError) {
                            Discrim1957Probe.logContentProbe(
                                    discrimTarget.facet$ownedColorImage(), -1.0f);
                        }
                    }
                }
                // #1494: a name over the owned frame image sampled while a present borrow is
                // live reads an image no draw has reached since the borrow began - its content
                // is still the bootstrap clear, so the sampling frame presents pure black (the
                // pause-open black frame PR #1863's publish-route guard cannot see, because
                // this walk never re-enters that route). Materialize the borrowed image into
                // the owned one first, exactly as the publish route does; when that is not
                // possible on this buffer, skip this name's transition and latch the sampling
                // demand so the borrow is bypassed from the next frame instead.
                if (funnel.frameTarget instanceof GllessFrameTarget walkTarget
                        && facet$walkSamplesOwnedUnderLiveBorrow(publishedImageHandleValue,
                                walkTarget.facet$ownedColorImage(), walkTarget.hasLivePresentBorrow())) {
                    funnel.mainColorSampled = true;
                    boolean walkHasCommandState = frame.commandState != null;
                    boolean walkRecording = walkHasCommandState && frame.commandState.recording();
                    boolean walkInRenderPass = walkHasCommandState && frame.commandState.inRenderPass();
                    boolean walkCanMaterialize = walkHasCommandState
                            && walkTarget.canMaterializeBorrowToOwned(walkRecording, walkInRenderPass);
                    boolean walkMaterialized = walkCanMaterialize
                            && walkTarget.materializeBorrowedColorToOwned(frame.commandBuffer);
                    // #1494 K31 M31-B: the paired readbacks at materialize
                    // exit, at this walk seat as at the publish route's seat
                    // (the borrowed input under its tracked layout, the
                    // owned output under its true resting layout).
                    // Recording only.
                    if (walkMaterialized && Discrim1494PresentProbe.k31ShouldReadbackPair()) {
                        long k31BorrowedImage = walkTarget.colorImage();
                        int[] k31BorrowedPixels = seatOwner.facet$readImageRectangle(
                                k31BorrowedImage, 0, 0, funnel.targetWidth, funnel.targetHeight,
                                walkTarget.colorImageLayout());
                        long k31OwnedImage = walkTarget.facet$ownedColorImage();
                        int[] k31OwnedPixels = seatOwner.facet$readImageRectangle(
                                k31OwnedImage, 0, 0, funnel.targetWidth, funnel.targetHeight,
                                walkTarget.facet$ownedColorImageLayout());
                        Discrim1494PresentProbe.noteK31Pair(k31BorrowedImage, k31BorrowedPixels,
                                k31OwnedImage, k31OwnedPixels);
                    }
                    Discrim1494Probe.logBorrowBranch(frame.frameId, entryKey,
                            publishedImageHandleValue, walkTarget.facet$ownedColorImage(),
                            walkHasCommandState, walkRecording, walkInRenderPass,
                            walkCanMaterialize, walkMaterialized, !walkMaterialized,
                            frame.commandBuffer.address());
                    if (!walkMaterialized) {
                        funnel.mainColorSampledBorrowClosedFrame = frame.frameId;
                        continue;
                    }
                }
                Discrim1494WalkProbe.logWalkPath(frame.frameId, entryKey,
                        Discrim1494WalkProbe.PATH_NORMAL_SAMPLE, publishedImageHandleValue,
                        frameColorImage, probeOwnedImage, probeBorrowLive, depthKey != 0L,
                        publishedImageHandleValue == 0L
                                ? org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED
                                : VulkanGlTexture.foreignLayoutOf(publishedImageHandleValue),
                        entryValue.samplingLayout(), cmdAddr);
                entryValue.ensureSampledLayout(frame.commandBuffer);
                if (publishedImageHandleValue != 0L && publishedImageHandleValue == frameColorImage
                        && funnel.frameTarget != null) {
                    funnel.frameTarget.noteColorImageLayout(entryValue.samplingLayout());
                }
            }
            // The pair's own record of the image's layout follows the wrapper's barrier, but only for the names that
            // stand for the pair image on the hand-back side: on the sampling side (!general), pairImageName already
            // skipped the transition and recorded GENERAL above, so writing SHADER_READ_ONLY_OPTIMAL here would
            // overwrite the true GENERAL layout with a stale sampling layout.
            if (general && pairOwner != null && publishedImageIdentity != Long.MIN_VALUE) {
                pairRecordChanged = notePairColorLayout(pairOwner, publishedImageIdentity, pairSlot,
                        facet$publishedHandBackLayout(false, true, 0));
            }
            // A depth publication's layout record is the shared depth store, not a pair, so the wrapper's move is
            // reported into it under the name's key: the owner's next attachment acquire reads the store for its
            // barrier's source layout, and the native depth copy reads it too. Without the report the store would
            // keep naming the attachment layout while the image sits in the read layout the sampling side left it
            // in, and the next acquire would name a source layout the image is not in. This is the report
            // SHADOW-NATIVE-DESIGN section 3.4 requires of the publication.
            // The reported value is the destination the wrapper's recording actually leaves the image in, read
            // back from the wrapper - not a value synthesised from `general`. The two agreed for colour, but for
            // depth the binary synthesis wrote GENERAL on the hand-back side: a layout the depth owner never
            // uses, over an image the hand-back above moved to the owner's attachment layout (item 537 wall (c)).
            if (depthKey != 0L && pairOwner != null) {
                // The destination is the value the transition above was told to reach, on both
                // deterministic routes: the hand-back names DEPTH_RENDER_LAYOUT, the sampling side
                // names the wrapper's sampling layout. Reading it back through foreignLayoutIn -
                // a synchronized lookup over two shared maps - per depth name per pass bought
                // nothing on those routes. The pair-name sampling route is the exception: it
                // records no transition, so the image stays wherever it was, and only the read-back
                // knows that value. The store write itself is skipped when it already names the
                // destination (a settled depth name).
                int depthDestination;
                if (general) {
                    depthDestination = GllessFrameTarget.DEPTH_RENDER_LAYOUT;
                } else if (pairImageName) {
                    depthDestination = entryValue.foreignLayoutIn(frame.commandBuffer);
                } else {
                    depthDestination = entryValue.samplingLayout();
                }
                pairOwner.noteSharedDepthLayoutIfChanged(depthKey, depthDestination);
            }
        }
        if (!general && !hasMultiAttach) {
            this.sampledWalkCmdAddr = cmdAddr;
            this.sampledWalkFrameId = frame.frameId;
            this.sampledWalkLayoutEpoch = VulkanGlTexture.foreignLayoutEpoch();
            this.sampledWalkVersion = this.publishedCacheVersion;
            this.sampledWalkPairs = pairs;
            this.sampledWalkFrameImage = frameColorImage;
            this.sampledWalkAttachedColor = attachedColor;
            this.sampledWalkAttachedDepth = attachedDepth;
            this.sampledWalkValid = true;
        }
    }

    /**
     * Drops every published name whose image is no longer the pair's live image.
     * <p>
     * A name is published over the renderer's own image so the game's composite can sample it by the name it binds. That
     * image is destroyed and replaced when the pair is recreated (a size change, the first real frame after the splash),
     * and the wrapper then names freed memory. Recording a barrier on it is not a validation warning: the menu leg
     * measured `vkCmdPipelineBarrier(): pImageMemoryBarriers[0].image Invalid VkImage Object 0x300000000030` and then a
     * <b>SIGSEGV inside libvulkan_radeon</b> — the driver dereferenced the freed handle. The unpublish-on-recreation rule
     * already existed ({@code facet$syncPublishedChainOutput}), but it only ran on the chain-identity branch, so a
     * frame that samples the name before that branch runs used the stale wrapper. This is the same rule at the point of
     * use, so a recreated pair cannot be sampled through a name that still points at the old image.
     */
    void facet$pruneStalePublishedNames() {
        if (funnel.publishedTextures.isEmptyPublished()) {
            return;
        }
        GllessFrameTarget offTarget = funnel.offTargetTarget();
        if (offTarget == null) {
            // Only the owned target carries the chain pairs the published names stand for; without one there is
            // nothing here to judge.
            return;
        }
        for (int idx = funnel.publishedTextures.publishedCount() - 1; idx >= 0; idx--) {
            int name = funnel.publishedTextures.publishedKeyAt(idx);
            long image = this.publishedFrameImages.get(name);
            long owner = this.publishedFrameImageIdentities.get(name);
            long depthKey = this.publishedFrameDepthKeys.get(name);
            long live;
            if (depthKey != 0L) {
                // A depth publication stands for the shared depth store's image for its key, not a pair's colour
                // image: the store is its liveness record, and a recreated store entry re-points the name the
                // same way a recreated pair re-points a colour name.
                live = offTarget.sharedDepthImage(depthKey);
            } else if (owner != Long.MIN_VALUE) {
                // The name stands for the slot it was published over: a tuple slot's live image is not slot 0's
                // (comparing against slot 0 re-published colortex4/5 and shadowcolor1 over the pair's own image).
                live = offTarget.chainPairColorImageAt(owner, this.publishedFrameImageSlots.get(name));
            } else if (image != 0L && (image == funnel.frameTarget.colorImage()
                    || image == offTarget.offTargetColorImage())) {
                live = image;
            } else {
                live = 0L;
            }
            if (image != 0L && live != 0L && image == live) {
                continue;
            }
            if (live != 0L) {
                VulkanGlTexture republished;
                if (depthKey != 0L) {
                    long liveView = offTarget.sharedDepthView(depthKey);
                    int liveWidth = offTarget.sharedDepthWidth(depthKey);
                    int liveHeight = offTarget.sharedDepthHeight(depthKey);
                    int liveLayout = offTarget.sharedDepthLayout(depthKey);
                    republished = liveView == 0L
                            || !GllessFrameTarget.facet$sharedDepthExtentPresent(liveWidth, liveHeight)
                            || liveLayout == org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED ? null
                                    : seatOwner.facet$registry().publishExternalDepthImage(name, live, liveView,
                                            liveWidth, liveHeight, liveLayout);
                } else {
                    // The name went stale because its pair was recreated, and a recreated pair's
                    // image is born UNDEFINED: the wrapper below is marked as a pair image, whose
                    // descriptor declares GENERAL, so the pair's one-time bootstrap completes
                    // before the name is re-pointed at the fresh image - the first-publication
                    // discipline, owed at republish too (VUID-vkCmdDraw-None-09600). A name whose
                    // image merely moved seats republishes a transitioned image and pays nothing.
                    offTarget.initializeChainPairColorForSampling(owner,
                            this.publishedFrameImageSlots.get(name));
                    republished = seatOwner.facet$registry().publishExternalImage(name, live,
                            offTarget.chainPairColorViewAt(owner, this.publishedFrameImageSlots.get(name)),
                            funnel.targetWidth, funnel.targetHeight);
                    // A republished wrapper is a fresh wrapper: without the flag it declares SHADER_READ_ONLY over an
                    // image the pair keeps in GENERAL (09600/00344 colour form, 00900 on the next attach).
                    if (republished != null) {
                        republished.notePairImage(true);
                        republished.noteExternalFormat(offTarget.chainPairFormatClass(owner).vkFormat());
                    }
                }
                if (republished != null) {
                    funnel.publishedTextures.setPublishedValueAt(idx, republished);
                    this.publishedFrameImages.put(name, live);
                    funnel.publishedTextures.noteRepublished();
                    if (depthKey == 0L) {
                        k32CensusRepublish(Discrim1494PresentProbe.K32_REPUBLISH_PRUNE, name, live,
                                offTarget.chainPairColorViewAt(owner,
                                        this.publishedFrameImageSlots.get(name)),
                                owner, this.publishedFrameImageSlots.get(name));
                    }
                    continue;
                }
            }
            seatOwner.facet$registry().unpublishExternalImage(name);
            this.publishedFrameImages.remove(name);
            this.publishedFrameImageIdentities.remove(name);
            this.publishedFrameImageSlots.remove(name);
            this.publishedFrameDepthKeys.remove(name);
            funnel.publishedTextures.noteUnpublished();
            funnel.publishedTextures.noteStalePruned();
            if (funnel.publishedTextures.stalePruned() == 1) {
                frame.reports.record("published name " + name + " named image 0x"
                        + (image == 0L ? "unknown" : Long.toHexString(image))
                        + " which is no longer the pair's image (0x" + Long.toHexString(live)
                        + " for identity 0x" + Long.toHexString(owner)
                        + "); unpublished before any barrier could be recorded on it");
            }
            funnel.publishedTextures.removePublishedAt(idx);
        }
    }

    /**
     * Follows a pair re-creation for every published name whose image died with it.
     * <p>
     * With per-identity pairs the caller names <em>which</em> identity's pair was recreated: only names published over
     * that identity's image can be stale; the others name living images and are left alone. The name's owner is the
     * identity recorded at publish time.
     *
     * @param identity the framebuffer identity whose pair was (re)created
     * @param chainPairColorImage the pair's live colour image now
     */
    void facet$syncPublishedChainOutput(long identity, long chainPairColorImage) {
        if (!funnel.publishedTextures.isEmptyPublished()) {
            // The scan below walks every published name and asks two boxed-key lookups of each, and it runs on every
            // off-target window (13 a frame on the measured world scene) - which is where winHead's 0.1 ms a frame
            // comes from. What it looks for is a name whose image died with a recreated pair, so it can only find one
            // when that identity's pair was recreated or the publication set moved. Both are counters, and both are in
            // the key; when neither has moved the scan would find nothing again and is skipped. The key used to be the
            // identity and the pair's colour image, which misses on every window of a frame that binds thirteen
            // different framebuffers - the scan then ran thirteen times for a question whose answer could not change.
            long publications = funnel.publishedTextures.publishedVersion();
            GllessFrameTarget scanTarget = funnel.offTargetTarget();
            long generation = scanTarget == null ? -1L : scanTarget.chainPairGeneration(identity);
            long total = scanTarget == null ? -1L : scanTarget.chainPairGenerationTotal();
            if (total < this.syncScanTotal) {
                // A new frame target: its generations start over, so a memo from the previous one would say "already
                // scanned" for a pair that has just been created. The total is monotonic within one target.
                this.syncScanGenerations.clear();
            }
            this.syncScanTotal = total;
            if (this.syncScanGenerations.get(identity) == generation
                    && publications == this.syncScanVersion) {
                if (this.publishedChainOutput == null) {
                    return;
                }
                if (this.publishedChainIdentity == identity && this.publishedChainImage != chainPairColorImage) {
                    seatOwner.facet$registry().unpublishExternalImage(this.publishedChainTexture);
                    this.publishedChainOutput = null;
                    this.publishedChainImage = 0L;
                    return;
                }
                this.publishedChainOutput.ensureGeneralLayout(frame.commandBuffer);
                return;
            }
            this.syncScanGenerations.put(identity, generation);
            this.syncScanVersion = publications;
            GllessFrameTarget liveTarget = funnel.offTargetTarget();
            long liveImage = liveTarget == null ? 0L : liveTarget.chainPairColorImage(identity);
            long liveView = liveTarget == null ? 0L : liveTarget.chainPairColorView(identity);
            for (int idx = funnel.publishedTextures.publishedCount() - 1; idx >= 0; idx--) {
                int name = funnel.publishedTextures.publishedKeyAt(idx);
                long image = this.publishedFrameImages.get(name);
                long owner = this.publishedFrameImageIdentities.get(name);
                if (owner != identity) {
                    continue;
                }
                int nameSlot = this.publishedFrameImageSlots.get(name);
                long slotImage = nameSlot == 0 || liveTarget == null ? liveImage
                        : liveTarget.chainPairColorImageAt(identity, nameSlot);
                long slotView = nameSlot == 0 || liveTarget == null ? liveView
                        : liveTarget.chainPairColorViewAt(identity, nameSlot);
                if (image != 0L && image == (nameSlot == 0 ? chainPairColorImage : slotImage)) {
                    continue;
                }
                if (slotImage != 0L && slotView != 0L) {
                    // The prune's republish discipline, owed here too: following a recreation
                    // means pointing the name at an image born UNDEFINED, and the wrapper below
                    // declares GENERAL for it - the bootstrap completes first, and is a no-op
                    // when the slot's image was already transitioned.
                    liveTarget.initializeChainPairColorForSampling(identity, nameSlot);
                    VulkanGlTexture republished = seatOwner.facet$registry().publishExternalImage(name,
                            slotImage, slotView, funnel.targetWidth, funnel.targetHeight);
                if (republished != null) {
                    republished.notePairImage(true);
                    republished.noteExternalFormat(liveTarget.chainPairFormatClass(identity).vkFormat());
                    funnel.publishedTextures.setPublishedValueAt(idx, republished);
                    this.publishedFrameImages.put(name, slotImage);
                    funnel.publishedTextures.noteRepublished();
                    k32CensusRepublish(Discrim1494PresentProbe.K32_REPUBLISH_SYNC, name,
                            slotImage, slotView, identity, nameSlot);
                    continue;
                }
                }
                seatOwner.facet$registry().unpublishExternalImage(name);
                this.publishedFrameImages.remove(name);
                this.publishedFrameImageIdentities.remove(name);
                this.publishedFrameImageSlots.remove(name);
                funnel.publishedTextures.noteUnpublished();
                funnel.publishedTextures.removePublishedAt(idx);
            }
        }
        if (this.publishedChainOutput == null) {
            return;
        }
        if (this.publishedChainIdentity == identity && this.publishedChainImage != chainPairColorImage) {
            seatOwner.facet$registry().unpublishExternalImage(this.publishedChainTexture);
            this.publishedChainOutput = null;
            this.publishedChainImage = 0L;
            return;
        }
        this.publishedChainOutput.ensureGeneralLayout(frame.commandBuffer);
    }

    /**
     * The native pack frame seat's swapchain supply for this frame (D7 seat ruling,
     * NEON 2026-11-28, construction spec): a single colour attachment naming the
     * frame's active colour target - the borrowed present image's view while a
     * borrow is live, the target's own view on a bypass frame - with no depth
     * attachment (the executor's depth-format-0 contract) and the target's real
     * extent. The target's accessors are borrow-aware and its format is the
     * borrow's own gate, so the view and format named here always describe the
     * image the frame actually renders into.
     *
     * @return the targets, or null when this frame opens no seat: no live target,
     *         or a minimized 0x0 target (FP-4 - no borrow, no seat)
     */
    /** L5: per-present-swapchain cache for the immutable seat swapchain targets. */
    private final SeatTargetsCache seatTargetsCache = new SeatTargetsCache();

    org.soutalab.facet.core.frame.ActiveRenderTargets facet$seatSwapchainTargets() {
        if (!(funnel.frameTarget instanceof GllessFrameTarget target)) {
            return null;
        }
        int width = target.width();
        int height = target.height();
        if (width <= 0 || height <= 0) {
            return null;
        }
        return this.seatTargetsCache.getOrCreate(target.colorView(), target.colorFormat(), width, height);
    }

    /**
     * Small fixed-size associative cache for {@link #facet$seatSwapchainTargets()} keyed by every
     * non-constant input {@code (colorView, colorFormat, width, height)}. Holds all swapchain borrow
     * images plus the owned fallback image across frames; any resize, swapchain rebuild, or format
     * change misses and builds a fresh immutable {@link org.soutalab.facet.core.frame.ActiveRenderTargets}.
     */
    static final class SeatTargetsCache {
        static final int CAPACITY = 8;

        private final long[] colorViews = new long[CAPACITY];
        private final int[] colorFormats = new int[CAPACITY];
        private final int[] widths = new int[CAPACITY];
        private final int[] heights = new int[CAPACITY];
        private final org.soutalab.facet.core.frame.ActiveRenderTargets[] values =
                new org.soutalab.facet.core.frame.ActiveRenderTargets[CAPACITY];
        private int count;
        private int cursor;

        org.soutalab.facet.core.frame.ActiveRenderTargets getOrCreate(
                long colorView, int colorFormat, int width, int height) {
            for (int i = 0; i < this.count; i++) {
                if (this.colorViews[i] == colorView
                        && this.widths[i] == width
                        && this.heights[i] == height
                        && this.colorFormats[i] == colorFormat) {
                    return this.values[i];
                }
            }
            org.soutalab.facet.core.frame.ActiveRenderTargets created =
                    new org.soutalab.facet.core.frame.ActiveRenderTargets(
                            java.util.List.of(new org.soutalab.facet.core.frame.ActiveRenderTargets.RenderTargetView(
                                    colorView, colorFormat,
                                    org.soutalab.facet.core.frame.ActiveRenderTargets.LoadOp.DONT_CARE,
                                    org.soutalab.facet.core.frame.ActiveRenderTargets.StoreOp.STORE)),
                            null, width, height);
            int slot = this.count < CAPACITY ? this.count++ : this.cursor;
            this.cursor = (slot + 1) % CAPACITY;
            this.colorViews[slot] = colorView;
            this.colorFormats[slot] = colorFormat;
            this.widths[slot] = width;
            this.heights[slot] = height;
            this.values[slot] = created;
            return created;
        }
    }

}
