package org.soutalab.facet.vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;

/**
 * The clear coordinator of {@link Lane2ImmediateRecorder}: the game clear entry, the main-target
 * clear carried inside the immediate queue, the routed target clear consumption, the game-clear
 * latch at target changes and the recording of queued clears inside a pass. Extracted from the
 * recorder (monolith split Phase B2, pure extraction: no behaviour change); the recorder keeps
 * one-line delegations under the original signatures. The clear log counters and the carried /
 * latched clear colours are owned here; the game-clear census counters the backend diagnostics
 * line reads, the group queue, the frame state and every shared target state stay on the host
 * and are reached through it.
 */
final class Lane2ClearCoordinator {

    final Lane2ImmediateRecorder host;

    Lane2ClearCoordinator(Lane2ImmediateRecorder host) {
        this.host = host;
    }

    int gameClearLatchLog;

    int sharedDepthClearRefusalLogs;

    /**
     * Scratch for the colour the carried clear was issued with, read out of the stub's own
     * record before it can be reused; the reservation itself (mask, colour, depth, draw
     * framebuffer, group) lives in the ClearState, which copies the values out of this
     * scratch when the queue takes the clear.
     */
    final float[] mainClearCarriedRgba = new float[4];

    /**
     * {@return whether the main framebuffer's clear can ride the queue}, the predicate behind
     * {@link #MAIN_CLEAR_IN_QUEUE}.
     * <p>
     * Every term is a reason the queue cannot carry it:
     * <ul>
     * <li>the switch is off, or the mask names neither colour nor depth (nothing to carry);</li>
     * <li>a window is being recorded - the bridge's GL state restore must not recurse into the queue;</li>
     * <li>a scissor is active - {@code vkCmdClearAttachments} is clipped by it, and GL's {@code glClear} is clipped by
     *     the same rectangle, so the two agree only when the rectangle is the whole attachment. The measured scene
     *     never enables the scissor ({@code scissorCalls=0}), so this refuses rather than reproduces the clip;</li>
     * <li>the GL bridge has no pair queue, or coalesced raw writes are pending (the flush records those, and a copy
     *     into the texture the clear covers is an ordering the queue does not express);</li>
     * <li>no group of the main image is queued - then there is nothing to carry the clear and the latch is the route.</li>
     * </ul>
     */
    boolean facet$queueCanCarryMainClear(int mask) {
        if (!Lane2ImmediateRecorder.MAIN_CLEAR_IN_QUEUE) {
            return false;
        }
        if ((mask & Lane2ImmediateRecorder.CLEAR_ORDER_MASK) == 0) {
            this.host.mainClearRefusedNoMask++;
            return false;
        }
        if (this.host.immediateWindowBusy) {
            this.host.mainClearRefusedBusy++;
            return false;
        }
        if (!FramebufferBindings.current().drawIsMain()) {
            // Only the main framebuffer's clear has the frame image as its target. A mod's framebuffer clear is carried
            // by its own group (facet$gameClear), and carrying it here would record it against the frame image.
            this.host.mainClearRefusedForeign++;
            return false;
        }
        if (this.host.rasterState.scissorTest() && this.host.rasterState.scissorCalled()) {
            this.host.mainClearRefusedScissor++;
            return false;
        }
        if (host.offTargetTarget() == null) {
            this.host.mainClearRefusedNoTarget++;
            return false;
        }
        if (Lane2ImmediateRecorder.COALESCE_RAW_WRITES && !this.host.pendingRawWrites.isEmpty()) {
            this.host.mainClearRefusedRawWrites++;
            return false;
        }
        // The frame image is the main identity and identity 0 alike: `routeLabelForBinding` sends both into it, and a
        // group's target is whichever of the two was current when it opened. Matching only the main identity missed
        // every group opened under 0 - measured as `mainClearsQueued=0` on the first leg with the route enabled.
        long main = this.host.targetRegistry.mainIdentity();
        if (this.host.currentGroupUsed && (this.host.currentGroupTarget == main || this.host.currentGroupTarget == 0L)) {
            return true;
        }
        for (int i = this.host.immediateGroups.size() - 1; i >= 0; i--) {
            long target = this.host.immediateGroups.get(i).target;
            if (target == main || target == 0L) {
                return true;
            }
        }
        this.host.mainClearRefusedNoGroup++;
        return false;
    }

    /**
     * Attaches the main framebuffer's clear to the last queued group of the main image, so the window that records
     * that group records the clear after its draws.
     * <p>
     * The values are the ones the clear was issued with (the clear seat's mainClearValues), not the live
     * {@code glClearColor}: the frame machinery learned that lesson already - a {@code framebufferClear} sets its own
     * colour before clearing another target, so the live read gave the world frame a black clear.
     *
     * @return whether the clear was carried
     */
    boolean facet$carryMainClearInQueue(int mask) {
        int effective = FramebufferClearState.effectiveClearMask(mask);
        int reserved = host.facet$carriedReservationMask();
        if (reserved != 0) {
            if (reserved == effective) {
                // The same glClear reaches this method twice (GlStateManager.clear's own hook and the glClear it
                // issues), and the first call already attached it. Attaching it again would record two clears.
                return true;
            }
            // A reservation no clear consumed: carrying this one with the earlier clear's values would erase the wrong
            // colour, so it is dropped and the decision is made again.
            host.facet$dropCarriedReservation();
        }
        if (!facet$queueCanCarryMainClear(effective)) {
            return false;
        }
        long main = this.host.targetRegistry.mainIdentity();
        if (this.host.currentGroupUsed && (this.host.currentGroupTarget == main || this.host.currentGroupTarget == 0L)) {
            // The clear's queue position is "after everything offered so far", and an open group has no place in the
            // queue to carry it yet - the same close the non-main route performs.
            host.closeCurrentImmediateGroup();
        }
        float[] rgba = this.mainClearCarriedRgba;
        double depth = FramebufferClearState.current().mainClearValues(rgba);
        if (Double.isNaN(depth)) {
            depth = FramebufferClearState.current().depth();
        }
        for (int i = this.host.immediateGroups.size() - 1; i >= 0; i--) {
            ImmediateGroup group = this.host.immediateGroups.get(i);
            if (group.target == main || group.target == 0L) {
                if (group.postClears == null) {
                    group.postClears = new java.util.ArrayList<QueuedClear>(2);
                }
                // The channel mask pairs with the values: both are the issue-time snapshot
                // (mainClearValues / lastMainChannelMask), never the live mask a later draw set.
                int channelMask = FramebufferClearState.current().lastMainChannelMask();
                group.postClears.add(new QueuedClear(effective, rgba, depth, channelMask));
                // The owner a discard hands the clear back under: the framebuffer this clear was issued
                // against, which the predicate above has just shown to be the main one. Read now, while
                // the stub still names it - the pending-mask record of it is only written at record time.
                int drawFbo = FramebufferBindings.current().drawFramebuffer();
                // S2-2: the reservation lives in the ClearState, its values copied out of
                // the shared scratch above; the group keeps carrying the clear itself, and
                // the issue is counted where the queue takes ownership of it.
                this.host.glsmFrameState.clearState().reserveCarried(effective, rgba, depth,
                        drawFbo, group.target, channelMask);
                this.host.glsmFrameState.clearState().noteQueuedCarried();
                this.host.mainClearsQueued++;
                return true;
            }
        }
        return false;
    }

    /**
     * Consumes the clear a routed pass owes before its pass begins, outside the pass.
     * <p>
     * Same three arms as the window path's clear (self-test, latched game clear, ordinary once-per-frame clear) minus
     * the in-pass deferral: a routed pass defers nothing, because the deferred clear's only consumer is a window's
     * begin, and a clear that waited for the next window would erase the depth this pass is about to write.
     * <p>
     * The one rule this site adds is the shared depth's: a family of framebuffers attaching one depth texture shares
     * one image here, so the depth is cleared <b>once per frame per depth key</b>. A second member whose pair was
     * created later in the same frame would otherwise clear what the first member already drew, and the depth copy
     * that follows would serve a cleared image. A refused depth clear is named, and the colour half still runs.
     * A pair on its own depth (key 0) stands under the per-identity rule alone; the depth half's allowance for
     * both shapes is {@link #facet$routedDepthClearAllowed}.
     */
    void facet$consumeRoutedTargetClear(GllessFrameTarget owner, long identity, long depthKey) {
        if (!host.facet$pairClearNeeded(RenderTargetRegistry.ImageSlot.CHAIN_PAIR, owner.chainPairAcquired(identity),
                this.host.targetRegistry.chainPairClearContentIdentity(identity), identity)) {
            return;
        }
        GlsmFrameState.PendingClear pending = host.facet$pendingClear(identity);
        boolean latched = pending != null;
        int mask = latched ? pending.mask : (0x4000 | 0x0100);
        boolean depthAllowed = Lane2ImmediateRecorder.facet$routedDepthClearAllowed(depthKey,
                owner.sharedDepthClearedFrameSerial(depthKey), host.facet$frameSerial());
        if ((mask & 0x0100) != 0 && !depthAllowed) {
            mask &= ~0x0100;
            if (this.sharedDepthClearRefusalLogs < 8) {
                this.sharedDepthClearRefusalLogs++;
                System.out.println("[Facet] FACET_SHARED_DEPTH_CLEAR_REFUSED depthKey=0x"
                        + Long.toHexString(depthKey) + " identity=0x" + Long.toHexString(identity)
                        + " frame=" + this.host.frame.frameId + " site=" + this.host.immediateDrawSite);
            }
        }
        if (mask == 0) {
            return;
        }
        boolean applied;
        if (!latched && owner.chainPairNeedsSelfTest(identity) && depthAllowed) {
            // The pair's one-shot first legal-use clear; it clears both images, so it may only stand in for the
            // ordinary clear where the shared depth's guard allows a depth clear at all.
            this.host.reports.record(owner.chainPairSelfTest(identity, this.host.frame.commandBuffer));
            applied = true;
        } else {
            float[] colour;
            double depth;
            int channelMask;
            if (latched) {
                colour = new float[] {pending.red, pending.green, pending.blue, pending.alpha};
                depth = pending.depth;
                channelMask = pending.channelMask;
            } else {
                colour = new float[4];
                FramebufferClearState.current().clearColor(colour);
                depth = FramebufferClearState.current().depth();
                // The ordinary arm reads its values live; the channel mask follows the same
                // rule (this clear is Facet's own once-per-frame form, not an issued clear).
                channelMask = NativeRasterState.current().colorMask();
            }
            applied = owner.applyGameClearToChainPair(identity, this.host.frame.commandBuffer, mask, colour, depth,
                    channelMask);
        }
        if (!applied) {
            // The pair went away between the decision and the clear; nothing was recorded and nothing is recorded as
            // consumed, so the next pass of this identity asks the same question again.
            return;
        }
        if ((mask & 0x0100) != 0) {
            owner.noteSharedDepthCleared(depthKey, host.facet$frameSerial());
        }
        host.facet$noteClearApplied(identity, RenderTargetRegistry.ImageSlot.CHAIN_PAIR,
                (mask & 0x4000) != 0, latched);
        this.host.targetRegistry.noteChainPairCleared(identity, host.facet$frameSerial(), identity);
        host.facet$noteChainPairClear("routed-terrain-pass");
    }

    /** {@return whether the clear-attribution latch is enabled for this process}, defaulting to on. */
    static boolean facet$gameClearLatchEnabled() {
        return Lane2ImmediateRecorder.GAME_CLEAR_LATCH;
    }

    /** Scratch for the clear colour a latch reads; copied out before anything can reuse it. */
    final float[] gameClearLatchRgba = new float[4];

    /**
     * Attributes the game's pending {@code glClear} request to the framebuffer that was bound when it was issued.
     * <p>
     * A GL clear belongs to the framebuffer bound at the moment it is called, and the game clears three of them every
     * glow frame: its own main framebuffer (this delivered image) with the fog colour
     * ({@code EntityRenderer.updateFogColor} then {@code clear(16640)} at EntityRenderer.java:1326-1327), the
     * entity-outline framebuffer (the chain pair) with transparent black
     * ({@code RenderGlobal.java:679} {@code entityOutlineFramebuffer.framebufferClear()}, whose
     * {@code Framebuffer.java:276-288} sets {@code glClearColor(this.framebufferColor)} - (0,0,0,0) - before its own
     * clear), and the default framebuffer (the default pair). Only the first is this image, and until this latch
     * existed nothing downstream could tell them apart: the stub keeps one buffer mask and one live colour, and
     * {@code GllessFrameTarget.applyGameClears} read both at the <em>next</em> frame's acquire, when the last
     * {@code glClearColor} of the previous frame is the outline framebuffer's transparent black. Every glow frame
     * therefore cleared the delivered image black, and the sky - which no pass redraws, because the sky draws are
     * gated by {@code facet.glstub.skyFrameGate} while fog is on - kept that black. That is the black region:
     * measured at 0.18984 of the presented frame in run {@code glow688} (scene terrain + glowEntities), 0.335 in
     * {@code glow}, and 0.006 in the same terrain scene without glow entities, where no outline framebuffer is
     * cleared.
     * <p>
     * The other route needs no clear here at all: a clear addressed to the default framebuffer or to a framebuffer of
     * the game's own is a clear of the pair that stands for it, and both pairs are cleared once per frame by
     * {@code clearOffTarget} / {@code clearChainPair} with exactly those values (transparent black, depth 1). What
     * this method must not do is let that request reach the frame image, which is what it did.
     */
    void facet$latchGameClearAtTargetChange() {
        if (!facet$gameClearLatchEnabled()) {
            // Control leg: leave the request pending, exactly as it was before this latch existed, so the live read
            // in applyGameClears makes the decision at the next acquire.
            return;
        }
        GllessFrameTarget glless = host.offTargetTarget();
        if (glless == null) {
            return;
        }
        int mask = FramebufferClearState.current().consumePending();
        if (mask == 0) {
            return;
        }
        float[] rgba = this.gameClearLatchRgba;
        // The values the main clear was issued with, not the live ones: see the clear seat's mainClearValues.
        double depth = FramebufferClearState.current().mainClearValues(rgba);
        if (Double.isNaN(depth)) {
            depth = FramebufferClearState.current().depth();
        }
        if (!this.host.targetRegistry.currentIsMain()) {
            // The non-main clear was already recorded into the pair's command stream when the game issued it
            // (the entrance's clear recording -> facet$gameClear); this consume keeps the pending mask honest.
            this.host.gameClearsRoutedToPairs++;
            facet$reportGameClearLatch("pair", mask, rgba, depth);
            return;
        }
        // S2-2: the frame latch is the ClearState's pending record under the main
        // identity; GllessFrameTarget.applyGameClears consumes it from there.
        this.host.glsmFrameState.clearState().latch(this.host.targetRegistry.mainIdentity(), mask,
                rgba[0], rgba[1], rgba[2], rgba[3], depth,
                FramebufferClearState.current().pendingDrawFbo(),
                FramebufferClearState.current().lastMainChannelMask());
        this.host.targetStatistics.noteGameClearsLatchedForFrame();
        facet$reportGameClearLatch("frame", mask, rgba, depth);
    }

    /**
     * The stub's route for a {@code glClear} against a non-main framebuffer: the clear the game issued, placed in the
     * draw queue at the position it was issued - after the draws already queued for that framebuffer and before the
     * ones that follow.
     * <p>
     * Recording it into the command buffer at the call does not work: nothing is recorded at that moment (the groups
     * are still queued, measured as {@code recording=false} on the fixture's clear-order phase), so the clear would
     * land before the very draws it must erase. It rides the queue instead: the currently-filling group is closed so
     * the queue position is exact, the last queued group of the same target carries it, and the group's pass replays
     * it as {@code vkCmdClearAttachments} between the draws before and after - GL's own ordering. A clear that finds
     * no queued draw for its framebuffer is an *early* clear and latches for the pass-begin site instead.
     *
     * @param mask the GL clear mask (0x4000 colour, 0x0100 depth)
     * @param drawFbo the GL framebuffer name that was bound for drawing when the clear ran
     */
    public void facet$gameClear(int mask, int drawFbo) {
        GllessFrameTarget glless = host.offTargetTarget();
        if (glless == null) {
            return;
        }
        if (mask == 0) {
            // glClear(0) clears nothing: no marker is worth a queue entry, a latch, or a submission.
            return;
        }
        float[] rgba = new float[4];
        FramebufferClearState.current().clearColor(rgba);
        double depth = FramebufferClearState.current().depth();
        // The channel mask this clear was issued under. The live read is the issue-time value
        // here - this method runs synchronously inside the game's glClear, the same rule the
        // colour read above follows; every route below carries it with the clear from here.
        int channelMask = NativeRasterState.current().colorMask();
        long resolved = drawFbo <= 0 ? Long.MIN_VALUE
                : this.host.targetRegistry.identityForFramebufferName(drawFbo);
        boolean fixtureClear = resolved != Long.MIN_VALUE && resolved != 0L
                && resolved != this.host.targetRegistry.mainIdentity() && mask == 0x4100;
        if ((fixtureClear && this.gameClearApplyLogs < 400)
                || (!fixtureClear && drawFbo != 0 && resolved != this.host.targetRegistry.mainIdentity()
                        && this.gameClearApplyLogs < 400)) {
            this.gameClearApplyLogs++;
            StackTraceElement[] stack = Thread.currentThread().getStackTrace();
            ImmediateGroup lastGroup = this.host.immediateGroups.isEmpty() ? null
                    : this.host.immediateGroups.get(this.host.immediateGroups.size() - 1);
            System.out.println("[Facet] FACET_GAME_CLEAR fbo=" + drawFbo
                    + " mask=0x" + Integer.toHexString(mask)
                    + " entry currentUsed=" + this.host.currentGroupUsed
                    + " currentTarget=0x" + Long.toHexString(this.host.currentGroupTarget)
                    + " queued=" + this.host.immediateGroups.size()
                    + " lastQueuedTarget=" + (lastGroup == null ? "none" : "0x" + Long.toHexString(lastGroup.target))
                    + " recorded=" + this.host.frame.recordedImmediateGroups.size()
                    + " retired=" + this.host.frame.retiredImmediateGroups.size()
                    + " pendingNow=" + this.host.immediateExecutionCounters()[4]
                    + " mesh=" + (this.host.currentImmediateMesh == null ? "null" : "present")
                    + " windowBusy=" + this.host.immediateWindowBusy
                    + " currentIdentity=0x" + Long.toHexString(this.host.targetRegistry.currentIdentity())
                    + Lane2ImmediateRecorder.callers(stack));
        }
        long identity = drawFbo <= 0 ? Long.MIN_VALUE
                : this.host.targetRegistry.identityForFramebufferName(drawFbo);
        if (identity == Long.MIN_VALUE && drawFbo > 0) {
            // Raw-GL framebuffer: no object identity was ever reported, so resolve through the colour texture its
            // attach call recorded, then the identity that texture was reported under.
            int colorTexture = FramebufferAttachmentTable.current().colorTexture(drawFbo);
            if (colorTexture != 0) {
                identity = host.facet$framebufferIdentityForColorTexture(colorTexture);
            }
        }
        if (identity == Long.MIN_VALUE) {
            identity = this.host.targetRegistry.currentIdentity();
        }
        if (identity == 0L || identity == this.host.targetRegistry.mainIdentity()) {
            // The window/main framebuffer's clear route is the frame path (the latch's main branch and the frame's
            // own clear machinery), not the pair queue.
            return;
        }
        // Close the batch still being filled first: the clear's queue position is "after everything offered so far",
        // and an open group has no place in the queue to carry the marker yet.
        if (this.host.currentGroupUsed && this.host.currentGroupTarget == identity) {
            host.closeCurrentImmediateGroup();
        }
        for (int i = this.host.immediateGroups.size() - 1; i >= 0; i--) {
            ImmediateGroup group = this.host.immediateGroups.get(i);
            if (group.target == identity) {
                if (group.postClears == null) {
                    group.postClears = new java.util.ArrayList<QueuedClear>(2);
                }
                group.postClears.add(new QueuedClear(mask, rgba, depth, channelMask));
                this.host.gameClearsQueued++;
                this.host.glsmFrameState.clearState()
                        .noteRoute(GlsmFrameState.ClearRoute.QUEUED);
                return;
            }
        }
        // Nothing is queued for this framebuffer - but that is not always "the clear is early". The
        // GlStateManager.clear ordering flush (flushBeforeClear, the S10 boundary) submits this framebuffer's pending
        // draws before glClear reaches the stub, so an empty queue here also means "the draws the clear must erase
        // are already in the pair's image". The clear then has to be recorded against that image, ordered after the
        // submitted draws: inside the pair's own open pass it is vkCmdClearAttachments, and outside a pass it is a
        // one-off submission carrying vkCmdClearColorImage/vkCmdClearDepthStencilImage - GL's own ordering for a
        // clear issued after the draws it covers, which is the fixture's clear-order phase (the blue quad was
        // submitted by the flush and then survived the latched clear that only ran at the next pass-begin).
        if (this.host.frame.commandState.inRenderPass() && this.host.activeImmediateTarget == identity) {
            java.util.List<QueuedClear> single =
                    java.util.Collections.singletonList(new QueuedClear(mask, rgba, depth, channelMask));
            facet$recordQueuedClearsInPass(single, identity);
            this.host.gameClearsInPassArm++;
            this.host.glsmFrameState.clearState().noteRoute(GlsmFrameState.ClearRoute.IN_PASS);
            facet$noteGameClearRoute(drawFbo, mask, "inPass", identity);
            return;
        }
        // vkCmdClearColorImage/vkCmdClearDepthStencilImage cannot be recorded inside a render pass, and the unified
        // frame buffer may still be mid-pass for a different target: only a fresh buffer or an open frame buffer
        // between passes may carry the image-level clear. An in-pass clear for another target's pass latches as
        // before (rare: the clear-order flush draws for the pass's own target, which the in-pass arm above covers).
        if (Lane2ImmediateRecorder.GAME_CLEAR_STANDALONE && !this.host.immediateWindowBusy && !this.host.frame.commandState.inRenderPass()
                && (!this.host.frame.commandState.recording() || this.host.frame.frameBufferOpen)) {
            GllessFrameTarget pairOwner = host.offTargetTarget();
            if (pairOwner != null && pairOwner.chainPairColorImage(identity) != 0L) {
                boolean submitted = false;
                try {
                    this.host.frame.beginFrame(false);
                    // Outside a render pass by construction: vkCmdClearColorImage/vkCmdClearDepthStencilImage plus
                    // the pair's own acquire/clear-attachment barriers.
                    if (pairOwner.applyGameClearToChainPair(identity, this.host.frame.commandBuffer, mask, rgba, depth,
                            channelMask)) {
                        // A mid-frame ordering point: the recording is accepted and stays open until the
                        // frame boundary submits it, exactly as submitOpenFrameBuffer's rule says.
                        this.host.frame.submitCommands();
                        this.host.gameClearsSubmittedStandalone++;
                        this.host.glsmFrameState.clearState()
                                .noteRoute(GlsmFrameState.ClearRoute.STANDALONE);
                        submitted = true;
                        facet$noteGameClearRoute(drawFbo, mask, "standalone", identity);
                    } else if (!this.host.frame.frameBufferOpen && this.host.frame.commandState.recording()) {
                        // The pair refused (exists() was false between the check above and the call): the buffer we
                        // opened is abandoned rather than submitted, so the recording state has to unwind here.
                        this.host.frame.commandState.reset();
                        // The unwind discards the recording: a new recording epoch (INV-2c).
                        this.host.recordingEpoch++;
                    }
                } catch (RuntimeException | LinkageError error) {
                    if (!this.host.frame.frameBufferOpen && this.host.frame.commandState.recording()) {
                        this.host.frame.commandState.reset();
                        // The unwind discards the recording: a new recording epoch (INV-2c).
                        this.host.recordingEpoch++;
                    }
                    this.host.reports.record("standalone game clear failed for identity=0x" + Long.toHexString(identity)
                            + ": " + Lane2ImmediateRecorder.describe(error));
                }
                if (submitted) {
                    return;
                }
            }
        }
        // No queued draw for this framebuffer and none submitted it can erase: the clear still runs at the pair's
        // pass-begin site, where the registry latch keeps the colour the game asked for rather than whatever the
        // stub state says then.
        // S2-2: the pair latch joins the same per-identity pending table as the frame
        // latch - the registry's single record could be overwritten by another pair's
        // latch before this one was consumed; keyed by identity, it cannot.
        this.host.glsmFrameState.clearState().latch(identity, mask, rgba[0], rgba[1], rgba[2],
                rgba[3], depth, drawFbo, channelMask);
        this.host.gameClearsLatchedForPairs++;
        facet$noteGameClearRoute(drawFbo, mask, "latch", identity);
    }

    /** Bounded route log for {@link #facet$gameClear}: which arm each non-main clear took. */
    void facet$noteGameClearRoute(int drawFbo, int mask, String route, long identity) {
        if (this.gameClearRouteLogs++ >= 200) {
            return;
        }
        System.out.println("[Facet] FACET_GAME_CLEAR_ROUTE route=" + route
                + " fbo=" + drawFbo + " mask=0x" + Integer.toHexString(mask)
                + " identity=0x" + Long.toHexString(identity)
                + " inPass=" + this.host.frame.commandState.inRenderPass()
                + " recording=" + this.host.frame.commandState.recording()
                + " activeTarget=0x" + Long.toHexString(this.host.activeImmediateTarget));
    }

    /**
     * Replays the {@code glClear}s a group carries, inside the pass that just drew it.
     * <p>
     * {@code vkCmdClearAttachments} is the primitive a render pass answers for a clear of its own attachments, over
     * the framebuffer's own extent - the pair is created at the framebuffer's size, and GL's clear names every texel
     * of it. Called for drawn groups and for retired ones alike: a dropped group still leaves the clear that followed
     * it to apply.
     */
    void facet$recordQueuedClearsInPass(java.util.List<QueuedClear> clears, long identity) {
        if (clears == null || clears.isEmpty() || !this.host.frame.commandState.inRenderPass()) {
            return;
        }
        GllessFrameTarget glless = host.offTargetTarget();
        if (glless == null) {
            return;
        }
        long[] extent = glless.chainPairExtent(identity);
        int w = extent == null ? this.host.targetWidth : (int) extent[0];
        int h = extent == null ? this.host.targetHeight : (int) extent[1];
        try (MemoryStack stack = MemoryStack.stackPush()) {
            for (QueuedClear clear : clears) {
                boolean colorBit = (clear.mask & 0x4000) != 0;
                boolean depthBit = (clear.mask & 0x0100) != 0;
                if (!colorBit && !depthBit) {
                    continue;
                }
                int maskedAttachments = colorBit
                        ? facet$maskedQueuedClearAttachments(this.host.openPassRenderPass) : 0;
                if (maskedAttachments > 0 && MaskedClearDraw.requiresMaskedForm(clear.channelMask)) {
                    // A partial channel mask cannot ride vkCmdClearAttachments - it would
                    // erase the channels GL masked off. The masked form draws the colour
                    // through a pipeline whose write mask is the channel mask, over the same
                    // extent, naming attachment 0 exactly as the native clear does; the depth
                    // half (if any) stays native beside it.
                    host.facet$maskedClearDraw().recordInPass(this.host.frame.commandBuffer, stack,
                            this.host.openPassRenderPass, maskedAttachments, 0,
                            clear.channelMask, clear.rgba, 0, 0, w, h);
                    facet$restorePassViewportScissor(stack);
                    if (depthBit) {
                        facet$recordNativeQueuedClear(stack, clear, false, true, w, h);
                    }
                    this.gameClearsMaskedInPass++;
                } else {
                    facet$recordNativeQueuedClear(stack, clear, colorBit, depthBit, w, h);
                }
                this.host.gameClearsAppliedInPass++;
                if (identity == this.host.targetRegistry.mainIdentity() || identity == 0L) {
                    // S2-2: a main group's queued clears are the carried main clears (the
                    // facet$gameClear route returns before the queue for the main identity),
                    // so each replay moves one carried issue to applied.
                    this.host.glsmFrameState.clearState().noteCarriedApplied();
                }
            }
        }
    }

    /**
     * {@return how many colour attachments a masked queued clear may name in {@code renderPass},
     * or 0 when the count is not known exactly}. The masked form's pipeline must declare the
     * pass' own attachment count, so only the passes whose count this recorder knows take it:
     * a chain-pair pass answers its count, and every other window pass here is a one-colour
     * frame pass by construction (the native clear beside it names attachment 0 the same way).
     * The pure half of the rule is factored out so it can be pinned without a device:
     * {@link #facet$maskedClearAttachmentCount(boolean, int)}.
     */
    int facet$maskedQueuedClearAttachments(long renderPass) {
        if (renderPass == 0L) {
            return 0;
        }
        return Lane2ImmediateRecorder.facet$maskedClearAttachmentCount(host.isChainPairRenderPass(renderPass),
                host.chainPairRenderPassColorCount(renderPass));
    }

    /** Records one queued clear (or one buffer half of it) as a native {@code vkCmdClearAttachments}. */
    private void facet$recordNativeQueuedClear(MemoryStack stack, QueuedClear clear,
                                               boolean colorBit, boolean depthBit, int w, int h) {
        int attachmentCount = (colorBit ? 1 : 0) + (depthBit ? 1 : 0);
        org.lwjgl.vulkan.VkClearAttachment.Buffer attachments =
                org.lwjgl.vulkan.VkClearAttachment.calloc(attachmentCount, stack);
        int at = 0;
        if (colorBit) {
            org.lwjgl.vulkan.VkClearAttachment a = attachments.get(at++);
            a.aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT).colorAttachment(0);
            a.clearValue().color().float32(0, clear.rgba[0]).float32(1, clear.rgba[1])
                    .float32(2, clear.rgba[2]).float32(3, clear.rgba[3]);
        }
        if (depthBit) {
            org.lwjgl.vulkan.VkClearAttachment a = attachments.get(at);
            a.aspectMask(VK10.VK_IMAGE_ASPECT_DEPTH_BIT);
            a.clearValue().depthStencil().depth((float) clear.depth).stencil(0);
        }
        org.lwjgl.vulkan.VkClearRect.Buffer rect = org.lwjgl.vulkan.VkClearRect.calloc(1, stack);
        rect.get(0).rect().offset().set(0, 0);
        rect.get(0).rect().extent().set(w, h);
        rect.get(0).baseArrayLayer(0).layerCount(1);
        VK10.vkCmdClearAttachments(this.host.frame.commandBuffer, attachments, rect);
    }

    /**
     * Re-emits the dynamic viewport and scissor the pass trackers hold, after a masked clear
     * draw replaced them with the clear rect. The trackers are the record of what the buffer
     * has, and the masked draw is the one writer that does not go through them - so the
     * values are emitted unconditionally here and the trackers stay truthful.
     */
    private void facet$restorePassViewportScissor(MemoryStack stack) {
        if (this.host.passVpW <= 0 || this.host.passScW <= 0) {
            // The trackers hold their never-matching sentinels: no pass state was ever set
            // through them, so there is nothing to restore - the next group emits its own.
            return;
        }
        org.lwjgl.vulkan.VkViewport.Buffer viewport = org.lwjgl.vulkan.VkViewport.calloc(1, stack);
        viewport.get(0).x(this.host.passVpX).y(this.host.passVpY).width(this.host.passVpW).height(this.host.passVpH)
                .minDepth(0.0f).maxDepth(1.0f);
        VK10.vkCmdSetViewport(this.host.frame.commandBuffer, 0, viewport);
        org.lwjgl.vulkan.VkRect2D.Buffer scissor = org.lwjgl.vulkan.VkRect2D.calloc(1, stack);
        scissor.get(0).offset().set(this.host.passScX, this.host.passScY);
        scissor.get(0).extent().set(this.host.passScW, this.host.passScH);
        VK10.vkCmdSetScissor(this.host.frame.commandBuffer, 0, scissor);
    }

    /** Bounded log for {@link #facet$gameClear}: which route each non-main clear took. */
    int gameClearApplyLogs;

    /** Queued clears whose colour half took the masked form (a partial channel mask), of the host's {@code gameClearsAppliedInPass}. */
    long gameClearsMaskedInPass;

    /** Bounded log counter for {@link #facet$noteGameClearRoute}. */
    int gameClearRouteLogs;

    /** Bounded, so a run states the attribution a few times instead of once per bind. */
    void facet$reportGameClearLatch(String route, int mask, float[] rgba, double depth) {
        if (this.gameClearLatchLog >= Lane2ImmediateRecorder.GAME_CLEAR_LATCH_LINES) {
            return;
        }
        this.gameClearLatchLog++;
        System.out.println("[Facet] FACET_CLEAR_LATCH route=" + route
                + " boundIdentity=0x" + Long.toHexString(this.host.targetRegistry.currentIdentity())
                + " boundIsMain=" + this.host.targetRegistry.currentIsMain()
                + " mask=0x" + Integer.toHexString(mask)
                + " colour=(" + Lane2ImmediateRecorder.round3(rgba[0]) + "," + Lane2ImmediateRecorder.round3(rgba[1]) + "," + Lane2ImmediateRecorder.round3(rgba[2])
                + "," + Lane2ImmediateRecorder.round3(rgba[3]) + ") depth=" + (float) depth
                + " meaning=[" + ("frame".equals(route)
                        ? "the game cleared its own main framebuffer; the delivered image is cleared with this colour"
                        : "the game cleared another framebuffer; its owned pair carries this clear, not the frame image")
                + "]");
    }
}
