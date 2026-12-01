package org.soutalab.facet.vulkan;

import java.nio.FloatBuffer;
import org.lwjgl.system.MemoryUtil;
import org.soutalab.facet.vulkan.lane2.Lane2ImmediateState;

/**
 * The pack capture bridge of {@link Lane2ImmediateRecorder}: the frame boundary and the world
 * pass end, the world snapshot, the Lane 2 input capture and its replay flush, the native pass
 * execution at the world end and the GL matrix capture. Extracted from the recorder (monolith
 * split Phase B3, pure extraction: no behaviour change); the recorder keeps one-line delegations
 * under the original signatures. The snapshot matrices, the sky census scratch and the frame
 * boundary bookkeeping are owned here; the group queue, the capture session state and every
 * shared frame state stay on the host and are reached through it.
 */
final class Lane2PackCaptureBridge {

    final Lane2ImmediateRecorder host;

    Lane2PackCaptureBridge(Lane2ImmediateRecorder host) {
        this.host = host;
    }

    int skyCensusLastCount = -1;

    int skyCensusLines;

    String skyCensusLastState = "none";

    String skyGroupStateLast = "none";

    int skyGroupLines;

    String skyFanLastState = "none";

    int skyFrameProbeLines;

    /** Matrices for the frame's world pass, captured once at the camera boundary and used for drawing. */
    final float[] worldSnapshotProjection = new float[16];

    final float[] worldSnapshotModelView = new float[16];

    long nativeSolidStageFrame = -1L;

    long nativeTranslucentStageFrame = -1L;

    void facet$executeNativePasses(NativePassRegistry.PassStage stage) {
        if (!this.host.nativePassRegistry.hasPassesFor(stage) || this.host.frame.gpuStalled
                || this.host.targetWidth <= 0 || this.host.targetHeight <= 0) {
            return;
        }
        long[] bindCache = new long[6];
        try {
            if (this.host.frame.frameBufferOpen && this.host.frame.commandState.recording()) {
                this.host.owner.nativePassExecutor.executeStage(stage, this.host.frame.commandBuffer, this.host.targetWidth, this.host.targetHeight,
                        host.facet$frameSerial(), bindCache);
            } else if (this.host.owner.ensureFrameTarget()) {
                this.host.frameTarget.beginFrame();
                this.host.frame.beginFrame(false);
                this.host.frameTarget.recordAcquireBarriers(this.host.frame.commandBuffer);
                this.host.owner.nativePassExecutor.executeStage(stage, this.host.frame.commandBuffer, this.host.targetWidth, this.host.targetHeight,
                        host.facet$frameSerial(), bindCache);
                this.host.frameTarget.recordReleaseBarriers(this.host.frame.commandBuffer);
                FrameCoordinator.Submission progress = this.host.frame.submitCommands();
                if (progress.canCloseTarget()) {
                    this.host.frameTarget.endFrame();
                }
            }
        } catch (RuntimeException | LinkageError error) {
            this.host.reports.record("native pass stage " + stage + " failed: " + Lane2ImmediateRecorder.describe(error));
        }
    }

    int frameClearsAtLastBoundary = -1;

    long countersFrameId = -1;

    /**
     * The frame boundary, called before this frame's render pass starts. A world pass that was cancelled or threw
     * before its RETURN bracket leaves {@code worldPassActive} true, and every GUI/HUD batch after it would then be
     * classified as inside the pass - wrong routing, depth and ordering for the menu and the inventory. Clearing here
     * is a no-op when the bracket was balanced.
     */
    public void facet$frameBoundary() {
        this.host.worldPassActive = false;
        this.host.derivedProjectionPending = false;
        // Retained glyph runs must not survive into this frame: updateCameraAndRender runs in menus too, where
        // captureWorldSnapshot does not. Only the retained deque is dropped here - the open run keeps its existing
        // flush points (window and world boundaries), because offering it here would use the previous frame's target.
        this.host.fontBatch.facet$dropRetainedAtFrameBoundary();
        // The same rule for accepted groups. updateCameraAndRender opens the frame before any draw of it, so whatever is
        // still open or queued belongs to the frame that just ended - a menu-only session never reaches
        // captureWorldSnapshot, where these drops live, and a target that never returned would keep its groups for the
        // whole session. The open group is closed first so the next frame's first batch cannot merge into it.
        if (this.host.currentImmediateMesh != null) {
            host.closeCurrentImmediateGroup();
        }
        // Serve before drop (G2-21, the branch form of the XA row-8 prescription). A group can reach this
        // boundary already closed yet never drained: the screen phase's production - a fullscreen GUI's
        // composite and its own UI - closes after the frame's last drain opportunity (the present drain
        // included), so the drop below was its first receiver and the picture never reached the frame
        // image. Measured on the XA fullscreen map: the map target's tiles were drawn by the raw windows,
        // while the composite group, closed for the main target inside the screen phase, was counted by
        // this drop at ~269 batches a frame for the whole open interval. So the queue is served first,
        // in the frame-end form the swap-point drain uses: the window the flush opens draws the bound
        // target's groups and leaves every other target's groups queued, so what the drain cannot draw
        // is still dropped below, under the same per-target count as before - the drop's safety purpose
        // (no group outlives the frame it was accepted in) is kept for exactly the remainder. The
        // entrance stamps no cause, so it reads as other, which the E2 exemption never exempts: this
        // drain always attempts its window.
        if (!this.host.immediateWindowBusy) {
            this.host.pendingWindowTrigger = FramePassTimings.WINDOW_TRIGGER_FRAME_END;
            host.flushPendingBeforeGlDraw();
        }
        // BH-15's drain: the serve above draws the bound target's groups; the groups of every other target
        // still queued get a pass of their own here, and only what no pass could draw reaches the drop.
        host.facet$drainUnflushedTargetGroups();
        host.facet$dropUnflushedTargetGroups("menu frame boundary");
        // The run the replay appends to may be in the dropped set; the replay's extend check already rejects a group
        // that is not the last live one, but dropping the reference keeps the field from pinning a recycled object.
        this.host.openModelRunGroup = null;
        // No open group survived the boundary, so the "this group has batches" flag cannot still be true. It is a
        // one-line invariant, and a stale true would make the next accept believe it is extending a group that is gone.
        if (this.host.currentImmediateMesh == null) {
            this.host.currentGroupUsed = false;
        }
        // OPT-05's arena frame: one slot per frame, reclaimed only where GPU completion allows. It has to advance here,
        // because a menu-only frame never reaches captureWorldSnapshot - the main menu kept one slot in use forever and
        // appended every frame's menu geometry to it.
        this.host.frame.arenaFrameId++;
        if (this.host.frame.frameArena != null) {
            this.host.frame.frameArena.beginFrame(this.host.frame.arenaFrameId, VulkanContext.completedEpoch());
        }
        // Only a frame without a world snapshot needs these reset here: with one, captureWorldSnapshot performs the
        // exact swap a few milliseconds later, and doing it twice would clear the previous frame's hashes before the
        // census compares against them.
        boolean snapshotSinceBoundary = this.host.frame.frameSnapshotSinceBoundary;
        this.host.frame.frameSnapshotSinceBoundary = false;
        if (!snapshotSinceBoundary) {
            this.host.immediateOffersLastFrame = this.host.immediateOffersThisFrame;
            this.host.immediateOffersThisFrame = 0;
            host.facet$swapBatchReuseFrames();
        }
    }

    public void endWorldPass() {
        // Pass boundary for the font batching (task-59): a held glyph run belongs to the pass it was started in, so it
        // goes out here rather than being appended to whatever the next pass submits.
        if (this.host.fontBatch.facet$hasPendingWork()) {
            host.facet$flushPendingFontBatch("boundary");
        }
        this.host.worldPassActive = false;
        // The world-to-GUI ordering rule (task-14/37). A group offered inside the world pass tests against the depth
        // the terrain pass wrote, and that depth is only valid until the GUI stage draws. One of the GUI stage's quads
        // is a full-screen ortho quad with the depth test and the depth write both on at z = 0.50 (measured,
        // FACET_GROUP_BOUNDS: `fmt=2 worldPass=false vertices=4 ndc x[-1.00..1.00] y[-1.00..1.00] z[0.50..0.50]
        // state=[depthTest=1 depthWrite=1]`); once it has run, every pending world group fails its LEQUAL test
        // against 0.5 while its draw is still counted. That is exactly what the POSITION_NORMAL box measured: the
        // group accepted, closed and drawn 62/62 with no pixels, and the same group in the picture (3,909 px) when it
        // was the first thing drawn after the terrain pass. GL never sees this because the world is drawn before the
        // GUI; the window path had left the group pending across two later windows.
        //
        // So the boundary is where the order is restored: whatever is still pending here was offered for this world
        // pass (or is a leftover for another target, which the window's own target filter keeps out of this pass), and
        // it is drawn now, in a window whose depth is the terrain's. Groups offered after this point belong to the GUI
        // stage and still defer exactly as before - the rule adds an ordering boundary, it does not stop deferral.
        if (!this.host.immediateGroups.isEmpty()) {
            int pending = this.host.immediateGroups.size();
            this.host.endWorldPassFlush = true;
            try {
                this.host.flushPendingBeforeGlDraw();
            } finally {
                this.host.endWorldPassFlush = false;
            }
            if (this.host.immediateGroups.size() < pending) {
                // Counted only when the flush actually drew something: the ordering call also returns early for an
                // empty queue, a framebuffer replacement and a stall, and a counter that moved on those would not
                // describe the rule. Measured with the full default mask: 1 per world frame, and the box is then in
                // the picture at the isolation leg's coordinates.
                this.host.terrainStatistics.noteWorldPassBoundaryFlushes();
            }
        }
        if (this.nativeSolidStageFrame != this.host.frame.frameId) {
            this.nativeSolidStageFrame = this.host.frame.frameId;
            facet$executeNativePasses(NativePassRegistry.PassStage.AFTER_TERRAIN_SOLID);
        }
        if (this.nativeTranslucentStageFrame != this.host.frame.frameId) {
            this.nativeTranslucentStageFrame = this.host.frame.frameId;
            facet$executeNativePasses(NativePassRegistry.PassStage.AFTER_TERRAIN_TRANSLUCENT);
        }
    }

    /** Reports the swapchain's out-of-date state on stdout whenever it changes: the debug list is capped. */
    void reportOutOfDateState() {
        int outOfDate = this.host.swapchain != null && this.host.swapchain.outOfDate() ? 1 : 0;
        int acquireOutOfDate = this.host.swapchain != null ? this.host.swapchain.acquireOutOfDate() : -1;
        if (outOfDate != this.host.lastReportedOutOfDate || acquireOutOfDate != this.host.lastReportedAcquireOutOfDate) {
            this.host.lastReportedOutOfDate = outOfDate;
            this.host.lastReportedAcquireOutOfDate = acquireOutOfDate;
            System.out.println("[Facet] FACET_OOD outOfDate=" + outOfDate + " acquireOutOfDate=" + acquireOutOfDate
                    + " presentFailures=" + this.host.immediatePresentFailures);
        }
    }

    /**
     * Captures the projection and camera transform for this frame, once, at the camera boundary.
     * <p>
     * This is the per-frame snapshot the world pass draws from: the projection is the one derived from Minecraft's own
     * numbers, and the camera transform is the modelview as the camera setup left it. It replaces the per-batch
     * {@code glGetFloatv} pairs that used to be read at every matrix change, and it is the read the plan records as still
     * present - one per frame, at a boundary, rather than two per batch anywhere.
     */
    public void captureWorldSnapshot() {
        // Frame boundary for the font batching (task-59): a held run must not survive into the next frame.
        if (this.host.fontBatch.facet$hasPendingWork()) {
            host.facet$flushPendingFontBatch("boundary");
        }
        // Nothing retained survives the boundary either: a run whose target did not come back this frame would
        // otherwise be drawn at the previous frame's positions when that target appears again.
        this.host.fontBatch.facet$dropRetainedAtFrameBoundary();
        // BH-15, the safe half of BH-14/15/16. The flush draws the groups of whichever target is bound when it runs
        // (`flushImmediateWindow`'s binding-driven filter), so a group accepted for a target that is never bound again
        // would sit in this queue for the rest of the session and the image it was meant for would stay empty - which
        // is what the menu panorama and the loading screen's white window are. Such a group is dropped here, at the
        // frame boundary it was accepted in, and counted per identity, rather than left queued or silently re-routed
        // into another target's pass. The drain that draws them per target runs first
        // (`facet$drainUnflushedTargetGroups`, through the registry's bind seat - the field-swapping form was
        // reverted in e30a23cd6 because retargeting the same command buffer lost the device); the drop below
        // counts only what no target's pass could draw.
        // An open group is not in immediateGroups, so the drop below never sees it. Close it first: a group left open
        // at the boundary carried its mesh into the next frame, whose first batch could then merge into last frame's
        // vertices and draw them again (the ghost/flicker shape). A closed group joins the queue and is dropped with
        // the rest of this frame's unfunded targets.
        if (this.host.currentImmediateMesh != null) {
            host.closeCurrentImmediateGroup();
        }
        host.facet$drainUnflushedTargetGroups();
        if (!this.host.immediateGroups.isEmpty()) {
            host.facet$dropUnflushedTargetGroups("world frame boundary");
        }
        // Frame boundary: reconcile what the frame that just ended accepted and drew, then start a new one. Everything
        // that is per frame - the window budget, these counters - is reset here and nowhere else.
        if (this.countersFrameId >= 0) {
            this.host.immediateStatistics.setLastFrameAccepted(this.host.immediateStatistics.frameAccepted());
            this.host.immediateStatistics.setLastFrameDrawn(this.host.frameDrawn);
        }
        // A frame whose image was never cleared keeps the previous frame's picture under whatever this one draws,
        // which is what a ghosted moving picture looks like. Counted once per frame, at the boundary that starts it:
        // the per-window counter cannot answer it, because only the first window of a frame can carry the clear.
        if (this.host.frameTarget instanceof GllessFrameTarget gllessFrame) {
            int clears = gllessFrame.clearsApplied();
            if (clears == this.frameClearsAtLastBoundary) {
                this.host.framesWithNoClearAtAll++;
            }
            this.frameClearsAtLastBoundary = clears;
            gllessFrame.setFramesWithNoClear(this.host.framesWithNoClearAtAll);
            gllessFrame.setPresentLag(this.host.presentLagMax, this.host.presentLagOne, this.host.presentLagMore);
        }
        this.host.frame.frameSnapshotSinceBoundary = true;
        // The frame image as the frame that just ended left it, before the next frame's clear can touch it. Read here
        // rather than at the present because the present reads the swapchain image: the two together are what says
        // whether a flat picture was already flat in the image the blit copies from.
        if (Lane2ImmediateRecorder.SKY_FRAME_PROBE >= 0L && this.host.frame.frameId >= Lane2ImmediateRecorder.SKY_FRAME_PROBE
                && this.skyFrameProbeLines < Lane2ImmediateRecorder.SKY_FRAME_PROBE_LIMIT
                && this.host.frameTarget != null && this.host.frameTarget.colorImage() != 0L) {
            this.skyFrameProbeLines++;
            int[] framePixels = this.host.owner.facet$readImageRectangle(this.host.frameTarget.colorImage(), 0, 0,
                    this.host.targetWidth, this.host.targetHeight);
            System.out.println("[Facet] FACET_SKY_FRAME_PROBE frame=" + this.host.frame.frameId
                    + " skyDraws=" + this.host.skyDrawsThisFrame
                    + " windows=" + this.host.immediateStatistics.immediateWindowsThisFrame()
                    + " colourClears=" + (host.offTargetTarget() == null ? -1 : host.offTargetTarget().colourClearsApplied())
                    + " " + PixelSignatures.facet$skyBandSignature(framePixels, this.host.targetWidth, this.host.targetHeight));
            // The first probed frame as a picture, so the band's numbers can be checked against the image they came
            // from: a row mean cannot say whether the sky is a gradient, a flat field, or a picture shifted vertically.
            if (this.skyFrameProbeLines == 1 && framePixels != null) {
                java.nio.ByteBuffer rgba = org.lwjgl.system.MemoryUtil.memAlloc(
                        this.host.targetWidth * this.host.targetHeight * 4);
                try {
                    for (int index = 0; index < framePixels.length; index++) {
                        int value = framePixels[index];
                        rgba.put(index * 4, (byte) ((value >> 16) & 0xFF));
                        rgba.put(index * 4 + 1, (byte) ((value >> 8) & 0xFF));
                        rgba.put(index * 4 + 2, (byte) (value & 0xFF));
                        rgba.put(index * 4 + 3, (byte) ((value >>> 24) & 0xFF));
                    }
                    VulkanGlTexture.dumpStageImageAsPicture("skyprobe-frame-" + this.host.frame.frameId, rgba,
                            this.host.targetWidth, this.host.targetHeight);
                } finally {
                    org.lwjgl.system.MemoryUtil.memFree(rgba);
                }
            }
        }
        this.host.skyDrawsThisFrame = 0;
        // The counter's one advance, owned by the coordinator: the snapshot
        // boundary falls inside the seated pack frame, and the advance
        // re-stamps the seat family to the id the pass' return will read.
        this.host.frame.advanceFrameIdAtSnapshot();
        // A main-clear reservation that no clear consumed must not survive into the next frame: the clear it named was
        // attached to a group of the frame that just ended, and carrying a later clear with its values would erase the
        // wrong colour. Before stage 5 stage 7 this reset the legacy reservation fields directly; the drop now goes
        // through the same helper every other drop uses, so the ClearState reservation obeys the same frame rule.
        host.facet$dropCarriedReservation();
        FrameCoordinator.lastFinishedFrameId = this.host.frame.frameId;
        // The frame that just ended is priced here, at the one place every per-frame counter is reset
        // (-Dfacet.vulkan.frameBudget=true; a no-op otherwise).
        FrameBudgetTimings.frameBoundary();
        if (Lane2ImmediateRecorder.SKY_CENSUS) {
            // Printed only when the count moved: a frame that offers the same sky-sized batches as the one before it
            // says nothing new, and the transition is the whole question (drawn every frame, or only sometimes).
            // Printed when the count moved *or* the state the batch was offered under moved: the count alone said the
            // dome is offered every frame, so the frame-to-frame difference has to be in the fog or the colour.
            if ((this.host.skyCensusBatches != this.skyCensusLastCount
                    || !this.host.skyCensusFirst.equals(this.skyCensusLastState))
                    && this.skyCensusLines < Lane2ImmediateRecorder.SKY_CENSUS_LIMIT) {
                this.skyCensusLines++;
                System.out.println("[Facet] FACET_SKY_FRAME frame=" + this.host.frame.frameId
                        + " skySizedPositionBatches=" + this.host.skyCensusBatches
                        + " first=[" + this.host.skyCensusFirst + "]");
                this.skyCensusLastCount = this.host.skyCensusBatches;
                this.skyCensusLastState = this.host.skyCensusFirst;
            }
            this.host.skyCensusBatches = 0;
            this.host.skyCensusFirst = "none";
            // The fan's count and first state, on the same change rule: the band is one of these two draws, and the
            // count says whether the fan is offered every frame or only sometimes.
            String fanState = "count=" + this.host.skyFanBatches + " first=[" + this.host.skyFanFirst + "]";
            if (!fanState.equals(this.skyFanLastState) && this.skyCensusLines < Lane2ImmediateRecorder.SKY_CENSUS_LIMIT) {
                this.skyCensusLines++;
                System.out.println("[Facet] FACET_SKY_FAN frame=" + this.host.frame.frameId + " " + fanState);
                this.skyFanLastState = fanState;
            }
            this.host.skyFanBatches = 0;
            this.host.skyFanFirst = "none";
            // The plane's group as drawn: the matrices it was closed with and whether it reached a draw. Printed on a
            // change of that state, which is exactly the frame-to-frame difference the picture shows.
            if (this.host.skyGroupStateThisFrame != null) {
                if (!this.host.skyGroupStateThisFrame.equals(this.skyGroupStateLast)
                        && this.skyGroupLines < Lane2ImmediateRecorder.SKY_GROUP_LIMIT) {
                    this.skyGroupLines++;
                    System.out.println("[Facet] FACET_SKY_GROUP frame=" + this.host.frame.frameId + " "
                            + this.host.skyGroupStateThisFrame);
                    this.skyGroupStateLast = this.host.skyGroupStateThisFrame;
                }
                this.host.skyGroupStateThisFrame = null;
            }
        }
        if (GroupDecayCensus.ENABLED) {
            // Before the offers reset below, and after frameId advanced: the frame that just ended is frameId - 1,
            // the number GROUP_BOUNDS printed for its closures while it ran.
            GroupDecayCensus.frameEnd(this.host.frame.frameId - 1, this.host.immediateOffersThisFrame,
                    this.host.immediateGroups.size(), this.host.prepareDescriptorFailures,
                    this.host.targetStatistics.unflushedTargetGroupsDropped(),
                    this.host.frame.submissionStatistics.frameArenaFallbackGroups(),
                    this.host.immediateLastRefusal, this.host.immediateStatistics);
        }
        if (UpstreamArrivalCensus.ENABLED) {
            // The upstream stages of the same ended frame (item 727), printed from this same point with the
            // same frame number so the FACET_UPSTREAM and FACET_GROUP_DECAY lines align frame for frame.
            UpstreamArrivalCensus.frameEnd(this.host.frame.frameId - 1);
        }
        this.host.immediateOffersLastFrame = this.host.immediateOffersThisFrame;
        this.host.immediateOffersThisFrame = 0;
        // Third trigger for the counter summary: a fixture that exits without tearing its world down never reaches the
        // teardown print, and the overlay trigger needs the Celeritas F3 section to be drawn. One bounded print at a
        // frame every leg reaches makes the counters visible in any leg that runs at all.
        if (this.host.frame.frameId == 120) {
            host.facet$printVerificationSummary("frame 120", true);
        }
        this.countersFrameId = this.host.frame.frameId;
        // OPT-05's arena frame is opened at the true frame boundary (facet$frameBoundary): a menu-only frame never
        // reaches this method, and the arena slot then stayed in use for the whole session. modelInstances still keys
        // off the diagnostic frameId below.
        if (this.host.modelInstances != null) {
            this.host.modelInstances.beginFrame(this.host.frame.frameId);
        }
        host.facet$swapBatchReuseFrames();
        host.facet$swapPushComponentFrame();
        // The parity arms: even frames use the cached answer, odd frames the live lookup. Only with the property set,
        // so a normal run never splits its counters.
        if (!Lane2ImmediateRecorder.AB_PARITY_LABEL.isEmpty()) {
            long boundary = System.nanoTime();
            if (this.abLastFrameBoundaryNanos != 0L) {
                int previousArm = this.abPreviousFrameBaseline ? 1 : 0;
                long interval = boundary - this.abLastFrameBoundaryNanos;
                this.host.abFrameIntervalNanos[previousArm] += interval;
                this.host.abFrameIntervals[previousArm]++;
                int millis = (int) (interval / 1000000L);
                if (millis >= 0 && millis < Lane2ImmediateRecorder.AB_INTERVAL_BUCKETS) {
                    this.host.abIntervalHistogram[previousArm][millis]++;
                } else {
                    this.abIntervalOverflow[previousArm]++;
                }
            }
            this.abLastFrameBoundaryNanos = boundary;
            this.abPreviousFrameBaseline = this.host.abBaselineArm;
        }
        this.host.abBaselineArm = !Lane2ImmediateRecorder.AB_PARITY_LABEL.isEmpty() && (this.host.frame.frameId & 1L) == 1L;
        if (!Lane2ImmediateRecorder.AB_PARITY_LABEL.isEmpty()) {
            // The label selects what the non-baseline (even-frame) arm changes. Every arm keeps the picture wrong by
            // construction only where the property says so, and no leg with one of these on is evidence of anything
            // except timing.
            boolean skipArm = !this.host.abBaselineArm;
            if ("skipDraw".equals(Lane2ImmediateRecorder.AB_PARITY_LABEL)) {
                org.soutalab.facet.vulkan.VulkanDynamicMesh.abSkipDraw = skipArm;
            }
        }
        if (Lane2ImmediateRecorder.PUSH_BLOCK_CACHE && this.host.pushBlocks.size() >= Lane2ImmediateRecorder.PUSH_BLOCK_LIMIT) {
            // The map is full: start over at a frame boundary, where no group is holding a reference to a block.
            this.host.pushBlocks.clear();
            this.host.pushBlockClears++;
        }
        this.host.immediateStatistics.setFrameAccepted(0);
        this.host.frameDrawn = 0;
        reportOutOfDateState();
        host.reportDirectMirrorRefreshes();
        this.host.immediateStatistics.setImmediateWindowsThisFrame(0);
        if (!this.host.worldPassActive) {
            return;
        }
        float[] derived = this.host.immediateState.matrix(Lane2ImmediateState.MATRIX_MODE_PROJECTION);
        System.arraycopy(derived, 0, this.worldSnapshotProjection, 0, 16);
        // The camera transform is mirrored from the hooked GlStateManager matrix calls, so it is already here: the
        // GL read would answer zeros, and a zeroed camera transform degenerates every world draw.
        System.arraycopy(this.host.immediateState.peekMatrix(Lane2ImmediateState.MATRIX_MODE_MODELVIEW), 0,
                this.worldSnapshotModelView, 0, 16);
        this.host.worldSnapshotValid = true;
        // Seed the mirror's base: the projection derived from Minecraft's numbers and the camera transform as the camera
        // setup left it. Everything the pass then does through the hooked matrix calls - per-model, per-entity, per-TESR
        // pushes, translates, rotates and pops - accumulates on top of this base. Copying the snapshot into every batch's
        // matrices instead would throw those local transforms away and draw every model at the camera origin.
        this.host.immediateState.setMatrix(Lane2ImmediateState.MATRIX_MODE_PROJECTION, this.worldSnapshotProjection);
        this.host.immediateState.setMatrix(Lane2ImmediateState.MATRIX_MODE_MODELVIEW, this.worldSnapshotModelView);
        this.host.immediateStatistics.noteSnapshotCaptures();
        if (Lane2ImmediateRecorder.GROUP_BOUNDS_DIAGNOSTICS) {
            // The base every group of this pass is measured against, printed once per camera boundary: with the group's
            // own model-view and the rotations that arrived in between, the whole chain from the camera to the quad is
            // in the log, and "the base is wrong" can be told from "the rotation never arrived" without a second run.
            int cleared = this.host.rotationLog.size();
            this.host.rotationLog.clear();
            this.host.currentGroupRotations = "";
            System.out.println("[Facet] FACET_FRAME_BASE frame=" + this.host.frame.frameId
                    + " mv=" + matrixText(this.worldSnapshotModelView)
                    + " proj=" + matrixText(this.worldSnapshotProjection)
                    + " rotationsCleared=" + cleared);
        }
    }

    /**
     * Registers one offered batch into the open capture, when the batch is a
     * main-target draw of the world pass. The fixed path proceeds untouched either
     * way; this seat only observes and copies.
     */
    void facet$captureLane2Input(int formatId, long vertexAddress,
                                           int vertexCount, int drawMode) {
        if (!this.host.frame.captureActive() || !this.host.worldPassActive || vertexCount <= 0
                || !this.host.targetRegistry.currentIsMain()) {
            return;
        }
        org.soutalab.facet.vulkan.pack.Lane2CaptureSession session = this.host.frame.captureSession();
        if (session == null) {
            return;
        }
        // The payload's matrices must be this draw's own: refresh them from GL
        // before the snapshot clones below (see facet$refreshMatricesIfDirty).
        facet$refreshMatricesIfDirty();
        var layout = org.soutalab.facet.core.shader.GlVertexLayout.layout(formatId);
        int stride = layout != null ? layout.strideBytes() : 0;
        byte[] bytes = new byte[0];
        if (stride > 0 && vertexAddress != 0L
                && (long) vertexCount * stride <= 64L * 1024L * 1024L) {
            bytes = new byte[vertexCount * stride];
            org.lwjgl.system.MemoryUtil.memByteBuffer(vertexAddress, bytes.length).get(bytes);
        }
        org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind kind;
        // The sky sub-stage (render-stage subdivision, EXE-08): read beside the
        // kind, from the sub-section open at this submit. Only a SKY input carries
        // it - the window side maps it onto the pack's renderStage ordinal, and
        // every other kind keeps NONE so the fact cannot leak across kinds.
        org.soutalab.facet.core.shader.Lane2CaptureLedger.SkySubStage skySubStage =
                org.soutalab.facet.core.shader.Lane2CaptureLedger.SkySubStage.NONE;
        int boundTextureName = this.host.immediateState.boundTextureName();
        boolean texture2dEnabled = this.host.immediateState.texture2dEnabled();
        // GL semantics: a draw samples only while texturing is enabled - a texture
        // name merely left bound is not sampling. Vanilla draws the sky dome with
        // texturing disabled, so a bound-name-only signal routed it to
        // gbuffers_skytextured, whose fragment stage samples texel (0,0) at the
        // dome's constant texCoord and paints the whole dome that one colour.
        boolean samplesTexture = texture2dEnabled && boundTextureName != 0;
        if (org.soutalab.facet.vulkan.FramePassTimings.skySectionActive()) {
            kind = org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind.SKY;
            skySubStage = org.soutalab.facet.vulkan.FramePassTimings.skySubStage();
        } else if (formatId == 5
                || org.soutalab.facet.vulkan.FramePassTimings.particlesSectionActive()) {
            kind = org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind.PARTICLE;
        } else if (org.soutalab.facet.vulkan.FramePassTimings.blockEntitiesSectionActive()) {
            // Ahead of the entities section: TESR rendering nests inside the
            // entity phase, and a batch submitted through the dispatcher is a
            // block entity draw whatever phase surrounds it (diagnosis T1-1 (1e)).
            kind = org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind.TESR;
        } else if (org.soutalab.facet.vulkan.FramePassTimings.entitiesSectionActive()) {
            kind = org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind.ENTITY;
        } else if (org.soutalab.facet.vulkan.FramePassTimings.cloudsSectionActive()) {
            kind = org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind.CLOUD;
        } else if (org.soutalab.facet.vulkan.FramePassTimings.handSectionActive()) {
            kind = org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind.HAND;
        } else if (org.soutalab.facet.vulkan.FramePassTimings.weatherSectionActive()) {
            kind = org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind.WEATHER;
        } else if (org.soutalab.facet.vulkan.FramePassTimings.destroyProgressSectionActive()) {
            // The destroy-progress tail (drawBlockDamageTexture) sits outside
            // every section above; unclassified, its batches vanished from
            // pack frames as counted UNCLASSIFIED skips (BH10-2). Iris gives
            // the phase its own render condition and program.
            kind = org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind.DESTROY;
        } else if (org.soutalab.facet.vulkan.FramePassTimings.worldBorderSectionActive()) {
            kind = org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind.WORLD_BORDER;
        } else if (org.soutalab.facet.vulkan.FramePassTimings.renderLastSectionActive()) {
            // Forge's RenderWorldLast handlers: a mod's own world draws inside
            // the pass. Iris has no program family for the dispatch - the
            // draws inherit whatever phase surrounds them - so the honest
            // home here is the generic world-draw kind; its translucency
            // split still routes blended draws to the tail, keeping vanilla
            // order for the common form (BH10-2).
            kind = org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind.ENTITY;
        } else {
            kind = org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind.OTHER;
        }
        long textureView = 0L;
        long textureSampler = 0L;
        int boundTexture = boundTextureName;
        if (boundTexture != 0) {
            if (this.host.textureRegistry == null) {
                this.host.textureRegistry = this.host.owner.facet$registry();
            }
            VulkanGlTexture texture = this.host.textureRegistry != null
                    ? this.host.textureRegistry.existing(boundTexture) : null;
            if (texture != null) {
                textureView = texture.view();
                textureSampler = texture.sampler();
            }
        }
        // The lightmap constant is the value the repack adopts for every format
        // without a LIGHTMAP field of its own (only BLOCK and PARTICLE carry
        // one), so it has to be this draw's own coordinate: the same live
        // decision the group seat makes for the fixed path - the captured
        // world light while the light-map unit is enabled, the full-bright
        // pair while it is disabled (BH10-1; the same seat hunt L-E D-5 fixed
        // through the group supply's read). The pair travels in Minecraft's
        // raw light space (0..240), the space the repack emits per-vertex
        // values in; a null read (no coordinate captured yet) or a short one
        // falls back to full bright, the model seat's discipline for the same
        // case. The pair is copied out of the read: the read can hand back
        // the shared full-bright constant, and a captured payload must not
        // alias it.
        float[] capturedLightmap = this.host.owner.facet$lightmapForCapture();
        float[] lightmap = capturedLightmap != null && capturedLightmap.length >= 2
                ? new float[]{capturedLightmap[0], capturedLightmap[1]}
                : new float[]{240.0f, 240.0f};
        var constants = new org.soutalab.facet.core.shader.PackVertexRepack.DrawConstants(
                new float[]{this.host.immediateState.colorRed(), this.host.immediateState.colorGreen(),
                        this.host.immediateState.colorBlue(), this.host.immediateState.colorAlpha()},
                new float[]{0.0f, 0.0f},
                lightmap);
        session.capture(kind, this.host.rasterState.blendEnabled(), samplesTexture,
                boundTextureName, texture2dEnabled, skySubStage,
                new org.soutalab.facet.vulkan.pack.Lane2CaptureSession.Payload(
                        bytes, formatId, drawMode,
                        this.host.glModelView.clone(), this.host.glProjection.clone(),
                        textureView, textureSampler, this.host.facet$currentEntityId(), constants,
                        this.host.facet$currentEntityIsPlayer(), this.host.facet$currentRenderedItemId()));
    }

    /**
     * The bounded flush of a failed settle: draws the queued main groups up to
     * {@code watermark} through the ordinary funnel, holding back any main groups
     * past it (they belong to a later marker). A flush that draws fewer than the
     * watermark held - the funnel is binding-driven and the settle's current target
     * may not be the main one - is counted, and the undrawn groups stay queued in
     * order for the next ordinary flush rather than being lost.
     */
    /** Bounded replays whose flush drew fewer main groups than the watermark held. */
    long lane2ReplayMisses;

    /**
     * Refreshes the mirrored matrices from GL when a matrix change marked them dirty; the
     * recorder's private seat delegates here (the full rationale rides the recorder's copy).
     */
    void facet$refreshMatricesIfDirty() {
        if (this.host.matricesDirty) {
            captureGlMatrices();
            this.host.matricesDirty = false;
            this.host.compareMirroredAndLiveMatrices();
        }
    }

    void facet$flushCapturedUpTo(int watermark) {
        long main = this.host.targetRegistry.mainIdentity();
        java.util.List<ImmediateGroup> stashed = new java.util.ArrayList<>();
        java.util.Iterator<ImmediateGroup> it = this.host.immediateGroups.iterator();
        int seen = 0;
        while (it.hasNext()) {
            ImmediateGroup group = it.next();
            if (group.target == 0L || group.target == main) {
                seen++;
                if (seen > watermark) {
                    it.remove();
                    stashed.add(group);
                }
            }
        }
        if (!stashed.isEmpty()) {
            // BH3-3: the stash is a queue membership change and owes the mutation stamp the
            // same advance facet$queueImmediateGroup / facet$retainQueuedImmediateGroups pair
            // with theirs. The nested flush below evaluates countGroupsForTarget against this
            // stamp while the stashed groups are out of the queue; an unadvanced stamp would
            // keep the count it caches there (0 for the main target) valid after the restore,
            // and the restored groups would stay invisible to every later flush gate until an
            // unrelated queue change - the frame boundary then drops them undrawn.
            this.host.groupQueueMutation++;
        }
        int held = Math.min(watermark, seen);
        int before = 0;
        for (ImmediateGroup group : this.host.immediateGroups) {
            if (group.target == 0L || group.target == main) {
                before++;
            }
        }
        host.flushPendingBeforeGlDraw();
        int remaining = 0;
        for (ImmediateGroup group : this.host.immediateGroups) {
            if (group.target == 0L || group.target == main) {
                remaining++;
            }
        }
        if (before - remaining < held) {
            this.lane2ReplayMisses += held - (before - remaining);
        }
        this.host.immediateGroups.addAll(stashed);
        if (!stashed.isEmpty()) {
            // BH3-3: the restore is the second membership change; it advances the stamp for
            // the same reason the stash did.
            this.host.groupQueueMutation++;
        }
    }

    /** A column-major matrix or vector as one bracketed, comma-separated line, for the diagnostic prints. */
    static String matrixText(float[] values) {
        StringBuilder text = new StringBuilder("[");
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                text.append(',');
            }
            text.append(Lane2ImmediateRecorder.round3(values[i]));
        }
        return text.append(']').toString();
    }

    /**
     * The frame interval, measured at the frame boundary and accumulated per arm.
     * <p>
     * The interval is the number the KPI is about, and it is also the noisiest: two legs of the same jar differed by
     * 2x this session. Alternating the arm by frame parity puts both arms in the same leg, so the per-arm means are
     * comparable - the baseline arm is a built-in control for whatever the other arm changes.
     */
    long abLastFrameBoundaryNanos;

    boolean abPreviousFrameBaseline;

    /** Intervals at or past the last bucket, counted separately so the median cannot be dragged. */
    final int[] abIntervalOverflow = new int[2];

    /**
     * Reads the matrices OpenGL is currently using. Called on the render thread while the GL context is current, so
     * the values are the ones Minecraft itself would draw with - no class needs to cooperate, which matters because
     * the projection is installed by a utility class outside the transforming loader.
     */
    void captureGlMatrices() {
        if (this.host.worldPassActive && this.host.worldSnapshotValid) {
            // No GL read on this path. The matrices are the mirror's: the camera base seeded at the boundary plus whatever
            // local transforms the pass applied through the hooked calls since. The GL readback that used to run here was
            // the per-batch cost the plan calls dominant, and it is replaced rather than disabled.
            System.arraycopy(this.host.immediateState.peekMatrix(Lane2ImmediateState.MATRIX_MODE_PROJECTION), 0, this.host.glProjection, 0, 16);
            System.arraycopy(this.host.immediateState.peekMatrix(Lane2ImmediateState.MATRIX_MODE_MODELVIEW), 0, this.host.glModelView, 0, 16);
            this.host.immediateStatistics.noteSnapshotServedCaptures();
            return;
        }
        if (!Lane2ImmediateRecorder.MATRIX_DIAGNOSTICS) {
            // Minecraft's overlay/FBO setup uses the mirrored GlStateManager ortho/model-view stacks. These batches ARE
            // accepted: returning without capturing them left the previous world's perspective here and clipped real GUI
            // geometry. Snapshot the local pass matrices, never borrow another pass's camera.
            System.arraycopy(this.host.immediateState.peekMatrix(Lane2ImmediateState.MATRIX_MODE_PROJECTION), 0, this.host.glProjection, 0, 16);
            System.arraycopy(this.host.immediateState.peekMatrix(Lane2ImmediateState.MATRIX_MODE_MODELVIEW), 0, this.host.glModelView, 0, 16);
            return;
        }
        try {
            FloatBuffer projection = MemoryUtil.memAllocFloat(16);
            FloatBuffer modelView = MemoryUtil.memAllocFloat(16);
            try {
                org.lwjgl.opengl.GL11.glGetFloatv(org.lwjgl.opengl.GL11.GL_PROJECTION_MATRIX, projection);
                org.lwjgl.opengl.GL11.glGetFloatv(org.lwjgl.opengl.GL11.GL_MODELVIEW_MATRIX, modelView);
                projection.get(this.host.glProjection);
                modelView.get(this.host.glModelView);
                // Compare here, where both sides are in hand: the mirrored stack against what OpenGL reports. The
                // comparison existed but sat on a path that did not run, so the reported delta stayed at its initial -1
                // and no one could tell "the mirror is exact" from "the mirror was never checked".
                host.compareMirroredAndLiveMatrices();
            } finally {
                MemoryUtil.memFree(projection);
                MemoryUtil.memFree(modelView);
            }
        } catch (RuntimeException | LinkageError error) {
            this.host.reports.record("could not read the OpenGL matrices for an immediate batch: " + Lane2ImmediateRecorder.describe(error));
        }
    }
}
