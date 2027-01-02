package org.soutalab.facet.vulkan;

/** Texture-mirror announcements, invalidation and GL-name reallocation, moved out of
 * {@link Lane2ImmediateRecorder} unchanged (#7452 split); owner fields via the back-reference. */
final class TextureMirrorAnnouncer {
    private final Lane2ImmediateRecorder b;

    TextureMirrorAnnouncer(Lane2ImmediateRecorder backend) { this.b = backend; }

    /**
     * Announces a whole-texture {@code int[]} upload, the {@code TextureUtil.uploadTexture} / DynamicTexture path.
     * <p>
     * The id comes from the caller, not from the bound texture: these upload methods carry the texture they write as a
     * parameter, and the bound texture at hook time is whatever the frame had bound before - which is where the light
     * map's pixels were being aimed (at a 1x1 placeholder), leaving its mirror to be read back on every update.
     */
    public void announceDynamicTexture(int glTextureId, int[] pixels, int width, int height) {
        /**
         * Announces a dynamic texture's write, which arrives as a flat pixel array.
         * <p>
         * The light map's write does not pass through either hooked texture utility method, so this is the only announcement it ever
         * makes. The id and the size are asked of GL because the method that performs the write takes neither.
         */
        announceDynamicTexture(glTextureId, pixels, width, height, false);
    }

    /**
     * As the four-argument form, with the caller's own verdict on whether this upload came from the splash.
     * <p>
     * The stack is walked in the mixin, not here: the census line {@code FACET_UPLOAD_CALLER} shows
     * {@code SplashProgress.drawVanillaScreen} in the frames when it is built there, while the same walk inside this
     * class did not see it (the flag never fired in two legs), so the fact is passed in rather than re-derived.
     */
    public void announceDynamicTexture(int glTextureId, int[] pixels, int width, int height, boolean fromSplash) {
        if (pixels == null || glTextureId == 0 || width <= 0 || height <= 0 || pixels.length < width * height) {
            return;
        }
        if (LightmapMirrorCensus.enabled() && glTextureId == LightmapIdSource.lightmapTextureId()) {
            LightmapMirrorCensus.noteAnnounce(pixels);
        }
        if (width == 1 && height == 1) {
            Lane2ImmediateRecorder.recordUnit1SinglePixel(b.unit1SinglePixelTextures, b.unit1SinglePixelLeaseGenerations,
                    glTextureId, pixels[0], GlsmNameLedger.current().leaseGeneration(glTextureId));
        } else {
            Lane2ImmediateRecorder.forgetUnit1SinglePixel(b.unit1SinglePixelTextures, b.unit1SinglePixelLeaseGenerations,
                    glTextureId);
        }
        // The panorama's owner fix. The vanilla splash screen's white 256x256 canvas was uploaded for GL id 8 by
        // `Minecraft.drawSplashScreen <- SplashProgress.drawVanillaScreen`, and when that texture is deleted the
        // always-forget path removes the mirror - but an int[] upload that follows the delete recreated it, so the
        // skybox's faces kept sampling white (`FACET_UPLOAD_CALLER id=8 first=0xffffffff`, `mirrorSource=
        // announced-int[]@256x256`, `splashSourcedGroups` non-zero, `FACET_TEX_COPY_SERVED … mean=255,255,255`).
        // An upload from the splash path for an id a delete has already forgotten is that stale announcement: it is
        // refused and counted instead of re-filling the mirror. Any other upload clears the forgotten mark, so a
        // legitimate re-creation of the same id is unaffected.
        // The splash's own uploads are remembered by id, so their mirrors can be dropped when the splash ends:
        // the vanilla loading screen's white 256x256 canvas is what the menu's skybox faces were sampling
        // (`FACET_UPLOAD_CALLER id=8 first=0xffffffff`, `mirrorSource=announced-int[]@256x256`,
        // `FACET_TEX_COPY_SERVED … mean=255,255,255`). Dropping them is what stops a white canvas from standing in
        // for the panorama's texture. A later legitimate upload of the same id is unaffected: it is not from the
        // splash, so it clears the mark and fills the mirror again.
        if (fromSplash) {
            b.splashCanvasIds.add(glTextureId);
            b.splashUploadsThisFrame = true;
        } else {
            b.splashCanvasIds.remove(glTextureId);
            b.forgottenByDelete.remove(glTextureId);
        }
        if (b.textureRegistry == null) {
            b.textureRegistry = b.owner.facet$registry();
        }
        int pixelCount = width * height;
        boolean dedupEligible = !fromSplash && pixelCount <= Lane2ImmediateRecorder.DYNAMIC_TEXTURE_DEDUP_MAX_PIXELS;
        int liveVersion = (dedupEligible && b.textureRegistry != null)
                ? b.textureRegistry.freshMirrorContentVersion(glTextureId, width, height)
                : -1;
        if (Lane2ImmediateRecorder.isDynamicTextureDedupHit(b.dynamicTexturePixelCache, glTextureId, pixels, width, height,
                fromSplash, liveVersion)) {
            b.dynamicTextureDedupHits++;
            return;
        }
        // Timed as passes: the light map's upload is the largest single tick-frame item (l1split-amd: 74-308 us inside
        // "lightmap"); dynFlush and dynMirror say whether it is the ordering flush or the mirror update.
        FramePassTimings.begin("dynAnnounce");
        if (!b.immediateWindowBusy && queuedGroupUsesTexture(glTextureId)) {
            FramePassTimings.begin("dynFlush");
            try {
                b.facet$flushPendingForTextureAnnounce(glTextureId);
            } finally {
                FramePassTimings.end("dynFlush");
            }
        }
        // One int[] holding the whole of level 0, which is the shape announceFullPixels documents: its data[0] is
        // the entire base level, not its first row. Splitting the flat array into one int[] per row made data[0] a
        // single row, so every texel past the first row fell outside the array the consumer reads and was written as
        // transparent - measured as a light map whose row 0 held the noon gradient and whose rows 1..15 were black,
        // which is the black terrain this replaces.
        b.textureStats.noteAnnouncedDynamicTexture();
        b.facet$awaitFullFrameWorkerIdleIfActive("announce-dynamic-texture");
        FramePassTimings.begin("dynMirror");
        try {
            if (b.textureRegistry.announceFullPixels(glTextureId, new int[][] { pixels }, width, height, 0, 0)) {
                b.textureStats.noteAnimatedImageFill();
                b.textureStats.noteDynamicTextureFill();
                if (dedupEligible) {
                    int version = b.textureRegistry.freshMirrorContentVersion(glTextureId, width, height);
                    Lane2ImmediateRecorder.recordDynamicTexturePixels(b.dynamicTexturePixelCache, glTextureId, pixels, width, height, version);
                }
            } else {
                b.dynamicTexturePixelCache.remove(glTextureId);
            }
        } finally {
            FramePassTimings.end("dynMirror");
            FramePassTimings.end("dynAnnounce");
        }
    }

    /** {@return whether a queued batch for this target samples the published outline image}. */
    private boolean isReplayWorker() {
        return b.replayExplicitGroups != null
                && b.frame != null
                && b.frame.fullFrameRenderThread != null
                && b.frame.fullFrameRenderThread.isCurrentThreadWorker();
    }

    boolean facet$queuedForTargetUsesPublished(long target) {
        if (b.presentSwapchain.publishedChainOutput == null || b.presentSwapchain.publishedChainTexture == 0) {
            return false;
        }
        java.util.List<ImmediateGroup> list = isReplayWorker() ? b.replayExplicitGroups : b.immediateGroups;
        for (int i = 0, n = list.size(); i < n; i++) {
            ImmediateGroup group = list.get(i);
            if (group.target == target && group.texture == b.presentSwapchain.publishedChainTexture) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@return whether a queued group still has to draw a batch that samples this GL texture}.
     * <p>
     * A texture mutation only threatens queued work when a queued group actually references the texture: the group holds the
     * descriptor prepared for it, so replacing the image behind it would swap what those batches sample. When no group
     * references it, flushing would open a window - four full-screen blits and two depth conversions - to protect nothing.
     */
    boolean queuedGroupUsesTexture(int glTextureId) {
        if (b.immediateGroups.isEmpty()) {
            return false;
        }
        for (ImmediateGroup group : b.immediateGroups) {
            if (group.texture == glTextureId || (group.modelRun != null && group.modelRun.usesTexture(glTextureId))) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@return whether a queued group this point's window would draw - one offered for the target now
     * bound - samples this GL texture}. The target-filtered twin of {@link #queuedGroupUsesTexture}:
     * a window draws only the current target's groups, so those are the only groups an ordering flush
     * here can protect, which is what the E2 exemption's texture-announce case reads.
     */
    boolean queuedDrawableGroupUsesTexture(int glTextureId) {
        long current = b.targetRegistry.currentIdentity();
        for (ImmediateGroup group : b.immediateGroups) {
            if (group.target == current
                    && (group.texture == glTextureId
                            || (group.modelRun != null && group.modelRun.usesTexture(glTextureId)))) {
                return true;
            }
        }
        return false;
    }

    /** Called by the upload hook with the image the game is uploading, so the mirror need not read GL back. */
    public void announceTextureUpload(int glTextureId, java.awt.image.BufferedImage image) {
        // A queued group sampling this texture is drawn before its mirror changes: an ordering
        // flush, not a draw boundary (the window census' stamp).
        if (!b.immediateWindowBusy && queuedGroupUsesTexture(glTextureId)) {
            b.pendingWindowTrigger = FramePassTimings.WINDOW_TRIGGER_ORDER;
            b.facet$flushPendingForTextureAnnounce(glTextureId);
        }
        if (b.textureRegistry == null) {
            b.textureRegistry = b.owner.facet$registry();
        }
        b.dynamicTexturePixelCache.remove(glTextureId);
        b.textureRegistry.announceImage(glTextureId, image);
        // Filing census v2 (#1608): the announcement's own extent is the texture's announced identity,
        // which the announced-skip gate reads instead of the capture store's recorded extent.
        VulkanTextureRegistry.captureStore().facet$noteAnnouncedExtent(glTextureId, image.getWidth(), image.getHeight());
        b.textureStats.noteAnnouncedUpload();
    }

    /** How many animated sprite uploads flushed the queued immediate groups because one samples the atlas. */
    long animatedUploadFlushes;

    /** In-world animated sprite mirror updates: count, total and worst nanoseconds (see announceAnimatedUpload). */
    long inWorldAnimMirrorCalls;

    long inWorldAnimMirrorNanos;

    long inWorldAnimMirrorWorstNanos;

    /**
     * Diagnostic only: {@code -Dfacet.vulkan.skipAnimatedUploads=true} drops every animated sprite frame, so the
     * atlas keeps its first frame. It measures the ceiling of the animation path on tick frames (the aligned profile
     * r69prof put it at 85 samples against Celeritas's 31); never an acceptance configuration.
     */
    static final String SKIP_ANIMATED = org.soutalab.facet.core.FacetDebugFlags.probeString("facet.vulkan.skipAnimatedUploads", "");

    /** {@code true} or {@code all}: return before anything. */
    static final boolean SKIP_ANIMATED_UPLOADS = "true".equals(SKIP_ANIMATED) || "all".equals(SKIP_ANIMATED);

    /** {@code flush}: everything but the flush of a queued group that samples the atlas. */
    static final boolean SKIP_ANIMATED_FLUSH = "flush".equals(SKIP_ANIMATED);

    /** {@code upload}: the checks and the flush, but not the mirror update (conversion, staging, copies). */
    static final boolean SKIP_ANIMATED_MIRROR = "upload".equals(SKIP_ANIMATED);

    /**
     * {@code load} / {@code world}: the whole path, but only before / only after the first world pass. Splits the
     * ~17,000 resource-loading uploads from the few hundred in-world ones (r79-source, r79-time).
     */
    static final boolean SKIP_ANIMATED_BEFORE_WORLD = "load".equals(SKIP_ANIMATED);

    static final boolean SKIP_ANIMATED_IN_WORLD = "world".equals(SKIP_ANIMATED);

    /** The mirror whose patch batch {@link #beginAnimationUploads(int)} opened, closed by the matching end. */
    VulkanGlTexture animationBatchTexture;

    /**
     * The GL id {@link #beginAnimationUploads(int)} was handed, kept beside the mirror it opened:
     * inside the batch this id is authoritative for {@link #announceAnimatedUpload} - the batch
     * was opened on the atlas the sprites belong to, whatever the binding ledger happens to say
     * by the time each sprite's upload announces (the seam NEON-PORTAL-B2-RULING-2026-11-30
     * section 4.2 closes; the ruling rejected the seam as R-161's cause, and it is closed as
     * hygiene, with divergences recorded on the ring). Zero outside a batch, where the binding
     * is the only name an upload has.
     */
    int animationBatchGlId;
    /** True while an upload batch bracket is open, even if the mirror has not been created yet (initial atlas stitch). */
    private boolean animationBatchPending;

    public void beginAnimationUploads(int glTextureId) {
        PortalRingTrace.noteAnimBatch();
        if (this.animationBatchTexture != null || this.animationBatchPending || glTextureId <= 0) {
            return;
        }
        if (b.textureRegistry == null) {
            b.textureRegistry = b.owner.facet$registry();
        }
        this.animationBatchGlId = glTextureId;
        this.animationBatchPending = true;
        VulkanGlTexture texture = b.textureRegistry.existing(glTextureId);
        if (texture != null && texture.hasPendingAsyncPatchBatch() && b.frame != null) {
            b.frame.flushDeferredFrameAndAwaitIdle("anim-async-overlap");
        }
        if (texture != null && texture.beginPatchBatch()) {
            this.animationBatchTexture = texture;
        }
    }

    public void endAnimationUploads() {
        VulkanGlTexture texture = this.animationBatchTexture;
        this.animationBatchTexture = null;
        this.animationBatchGlId = 0;
        this.animationBatchPending = false;
        if (texture != null) {
            // Wave 20: when FullFrameRenderThread is enabled and the batch is purely deferred
            // (no VkCommandBuffer opened on Client thread), detach the tiny region snapshot and
            // hand recording/submission to FullFrameRenderThread. Eliminates the 20Hz client-thread
            // awaitIdle stall while preserving strict FIFO queue ordering before the next frame.
            if (b.frame != null && FullFrameRenderThread.ENABLED
                    && b.frame.fullFrameRenderThread != null
                    && !b.frame.fullFrameRenderThread.isCurrentThreadWorker()) {
                VulkanGlTexture.DeferredPatchBatch detached = texture.tryDetachDeferredPatchBatch();
                if (detached != null) {
                    if (detached.count > 0) {
                        b.frame.submitAsyncTexturePatchBatch(texture, detached);
                    }
                    return;
                }
            }
            // Fallback when a command buffer was already opened on Client thread or async render is off.
            if (b.frame != null) {
                b.frame.flushDeferredFrameAndAwaitIdle("anim-upload");
            }
            FramePassTimings.begin("animBatchEnd");
            try {
                texture.endPatchBatch();
            } finally {
                FramePassTimings.end("animBatchEnd");
            }
        }
    }

    /**
     * The id an animated upload is filed under. Inside the batch
     * {@link #beginAnimationUploads(int)} opened, the id that call was handed is authoritative:
     * the batch's mirror is the texture the sprites' pixels belong to, so an interposed
     * {@code bindTexture2d} or unit switch between the batch's open and this announce cannot
     * file the patch under another name. Outside a batch - a mod calling the upload entry
     * directly - there is no batch id, and the binding is the only name there is, exactly as
     * before. Package-private as the contract test's seam.
     */
    int animationAnnounceTarget(int bound) {
        return this.animationBatchGlId > 0 && this.animationBatchTexture != null
                ? this.animationBatchGlId : bound;
    }

    /**
     * Announces a whole-texture write made through the animation path, which writes into whatever texture is bound.
     * <p>
     * The id has to be asked of GL because the method that performs the write takes no id - it is the one place in this
     * renderer where a GL query buys something a hook cannot supply.
     */
    public void announceAnimatedUpload(int[][] data, int width, int height, int x, int y) {
        if (SKIP_ANIMATED_UPLOADS || (SKIP_ANIMATED_BEFORE_WORLD && !b.worldPassSeen)
                || (SKIP_ANIMATED_IN_WORLD && b.worldPassSeen)) {
            return;
        }
        int bound = NativeTextureBindings.current().texture2d();
        int boundUnit = NativeTextureBindings.current().activeUnit();
        int target = animationAnnounceTarget(bound);
        if (target != bound) {
            // The binding left the batch this upload belongs to: the patch is still filed
            // under the batch's authoritative id, and the divergence is on the ring's record
            // rather than silently absorbed (ruling section 4.2).
            PortalRingTrace.noteBatchDivergence(bound, target);
        }
        b.compareBoundTextureWithGl(bound);
        if (!SKIP_ANIMATED_FLUSH && !b.immediateWindowBusy && queuedGroupUsesTexture(bound)) {
            this.animatedUploadFlushes++;
            FramePassTimings.begin("animFlush");
            try {
                b.facet$flushPendingForTextureAnnounce(bound);
            } finally {
                FramePassTimings.end("animFlush");
            }
        }
        if (SKIP_ANIMATED_MIRROR) {
            return;
        }
        if (b.textureRegistry == null) {
            b.textureRegistry = b.owner.facet$registry();
        }
        // Which id the animation announces, and which id the light map has: if those differ, the light map's writes are being
        // announced against something else and its refreshes will keep reading back.
        if (b.animatedAnnounceDiagnostics < 5) {
            b.animatedAnnounceDiagnostics++;
            System.out.println("[Facet] FACET_ANIM_ANNOUNCE bound=" + bound + " target=" + target
                    + " region=" + width + "x" + height
                    + " at " + x + "," + y + " lightmapGlId=" + b.lightmapSourceGlId
                    + " atlasGlId=" + b.atlasSourceGlId);
        }
        // The mirror update alone (conversion, staging, copies): =upload skipped exactly this and lowered the client
        // tick by ~0.24 ms (n4upload), so its own bracket names the cost on tick frames.
        // The animation runs in runTick, outside the frame bracket, so it is counted here rather than as a pass: in-world
        // calls only (after the first world pass), with their total and worst time.
        long mirrorStart = b.worldPassSeen ? System.nanoTime() : 0L;
        boolean announced = false;
        FramePassTimings.begin("animMirror");
        try {
            b.dynamicTexturePixelCache.remove(target);
            if (b.frame != null && this.animationBatchTexture != null && target == this.animationBatchGlId) {
                long estBytes = (long) width * (long) height * 6L;
                if (this.animationBatchTexture.hasPendingAsyncPatchBatch()
                        || this.animationBatchTexture.wouldStagingWrap(estBytes)) {
                    b.frame.flushDeferredFrameAndAwaitIdle("anim-staging-wrap");
                }
            }
            announced = b.textureRegistry.announceFullPixels(target, data, width, height, x, y);
            if (announced) {
                if (this.animationBatchPending && this.animationBatchTexture == null
                        && target == this.animationBatchGlId) {
                    VulkanGlTexture created = b.textureRegistry.existing(target);
                    if (created != null && created.beginPatchBatch()) {
                        this.animationBatchTexture = created;
                    }
                }
                b.textureStats.noteAnimatedImageFill();
                // The original body of func_147955_a issues the glTexSubImage2D for every mip level of this region next,
                // and the stub would convert those pixels a second time to write captures the mirror no longer needs.
                // Arm every applied mip level (0..appliedLevels-1) so levels 1..4 skip as well as level 0.
                if (!b.textureRegistry.isExternalImage(target)) {
                    int appliedLevels = Math.max(1, b.textureRegistry.lastAnnouncedAppliedLevels());
                    VulkanTextureRegistry.captureStore().facet$noteAnnouncedPatchLevels(
                            appliedLevels, x, y, width, height);
                }
            }
        } finally {
            FramePassTimings.end("animMirror");
        }
        if (PortalRingTrace.ENABLED) {
            // The R-161 ring's announce seat: which name this portal upload was filed under, which
            // registry instance that name resolves to now, and the patch's own answer - the three
            // values candidate 1 separates, joined by the batch's authoritative identity and the
            // patch seat's own result (ruling section 3). Filtered to the portal rect inside
            // the trace.
            PortalRingTrace.announce(bound, boundUnit, b.atlasSourceGlId,
                    b.textureRegistry.existing(target), b.textureRegistry.isExternalImage(target),
                    announced, x, y, width, height,
                    this.animationBatchGlId,
                    this.animationBatchTexture == null ? -1L : this.animationBatchTexture.instanceSerial(),
                    b.textureRegistry.lastAnnouncePatchResult());
        }
        if (mirrorStart != 0L) {
            long took = System.nanoTime() - mirrorStart;
            this.inWorldAnimMirrorCalls++;
            this.inWorldAnimMirrorNanos += took;
            if (took > this.inWorldAnimMirrorWorstNanos) this.inWorldAnimMirrorWorstNanos = took;
        }
    }

    public void invalidateTexture(int glTextureId) {
        b.lastInvalidationOrigin = "invalidateTexture";
        // Who invalidates what, named once per texture. Three hooks have failed to catch the light map's writes, and the
        // alternative to naming a fourth is asking the code that performs the invalidation to say where it came from.
        if (b.invalidationOrigins.size() < 12 && b.invalidationOrigins.add(glTextureId)) {
            StringBuilder stack = new StringBuilder();
            StackTraceElement[] frames = Thread.currentThread().getStackTrace();
            for (int i = 2; i < Math.min(frames.length, 9); i++) {
                StackTraceElement frame = frames[i];
                stack.append(frame.getClassName().replaceAll(".*\\.", "")).append('.')
                        .append(frame.getMethodName()).append(" (").append(frame.getLineNumber()).append(") <- ");
            }
            System.out.println("[Facet] FACET_INVALIDATE_ORIGIN glTexture=" + glTextureId
                    + " lightmapGlId=" + b.lightmapSourceGlId + " atlasGlId=" + b.atlasSourceGlId
                    + " stack=" + stack);
        }
        // Animated sprites re-upload every frame; dropping the mirror makes the next draw re-read the GL texture.
        // The registry is created lazily, and Minecraft uploads textures - it registers them - before any world draw:
        // invalidating through a registry that does not exist yet is what made the first attempt crash during
        // "Registering texture".
        //
        // That contract assumes there is a GL texture to re-read, and in the GL-less configuration there is not: the
        // registry's image is the only source of pixels, so dropping it leaves every draw that samples the texture with
        // nothing. It was measured rather than reasoned about - the GUI panels and slot backgrounds were submitted and
        // accepted (the per-format histogram has id6 accepted, the group bounds put the JEI slot cells at the panel's
        // own NDC) and produced no pixels, because the upload hook announces the image and then invalidates it, and the
        // re-read the invalidation relies on cannot happen. Keeping the mirror is the correct behaviour there: the
        // announcement that arrives with the upload is the new content.
        // Textures are uploaded while the game registers them, which is before any frame target exists, so the
        // registry's image is the only source of pixels for the uploads that matter.
        b.textureInvalidationsKeptGlless++;
        // The upload hook announces the image it just wrote, so the raw-write check owes this texture nothing.
        b.facet$noteMirrorCurrent(glTextureId);
        b.facet$reportGllessInvalidation(glTextureId);
    }

    /**
     * Handles a GL texture id being fully (re)allocated: a resource reload, a re-stitch, or an id that came back for
     * different content.
     * <p>
     * The mirror for the id is dropped before the new pixels are announced, so an image can never outlive the content it
     * was built from. The directly sampled textures release their reference and are re-established on the next frame from
     * the fresh image the registry creates; a descriptor is keyed by the image it samples, so it is recomputed rather
     * than reused.
     */
    public void onGlTextureReallocated(int glTextureId) {
        // A deleted name is no framebuffer's colour attachment any more; its next owner must not inherit the record.
        b.publishedTextures.forgetColorTexture(glTextureId);
        onGlTextureReallocated(glTextureId, -1, -1);
    }

    /**
     * As {@link #onGlTextureReallocated(int)}, with the incoming content's size so a same-size write keeps its mirror.
     * <p>
     * A full upload is only a new texture identity when the storage changed: {@code DynamicTexture.updateDynamicTexture}
     * reaches this method on every light-map refresh with the same id and the same 16x16, and forgetting the mirror each
     * time meant a new image, a new view and new descriptor keys per update - and a readback whenever the announce then
     * missed. A same-size write is a content replace instead: the entry is kept, marked stale, and the announcement that
     * follows fills it in place.
     */
    public void onGlTextureReallocated(int glTextureId, int width, int height) {
        b.glTextureDeletions++;
        // A reallocated id is a new identity: the lazy supply owes it a fresh attempt whatever the last serial was.
        if (glTextureId >= 0 && glTextureId < b.lazySupplySerialRecorded.length) {
            b.lazySupplySerialRecorded[glTextureId] = false;
            b.lazySupplySerialByTexture[glTextureId] = 0L;
        }
        b.dynamicTexturePixelCache.remove(glTextureId);
        boolean sameSize = width > 0 && height > 0 && b.textureRegistry != null
                && b.textureRegistry.hasEntry(glTextureId, width, height);
        if (sameSize) {
            // Marked stale, not refreshed: invalidateTexture would run the direct refresh path now, before the
            // announcement below lands, and read the texture back - the very cost this branch exists to avoid. The
            // stale mark alone keeps an unannounced write honest: the next lookup refreshes it if nothing arrives.
            b.textureRegistry.invalidate(glTextureId);
            return;
        }
        if (b.textureRegistry != null) {
            // A queued group that samples this id would resolve whatever mirror replaces it at draw time, or sample a view
            // whose image is about to be dropped. Drawing it first, against the state it was recorded with, keeps the
            // delete's ordering (the same rule the announcement path already follows for the same reason).
            if (!b.immediateWindowBusy && queuedGroupUsesTexture(glTextureId)) {
                b.facet$flushPendingForGlDrawCause(GlDrawWindowCensus.CAUSE_TEXTURE_LIFETIME);
            }
            b.textureRegistry.forgetTexture(glTextureId);
        }
        // Remembered so a later upload for a deleted id can be told from a re-creation (see announceDynamicTexture).
        b.forgottenByDelete.add(glTextureId);
        Lane2ImmediateRecorder.forgetUnit1SinglePixel(b.unit1SinglePixelTextures, b.unit1SinglePixelLeaseGenerations,
                glTextureId);
        if (b.owner.atlasTexture != null && glTextureId == b.atlasSourceGlId) {
            b.owner.atlasTexture = null;
            b.atlasSourceGlId = 0;
            b.atlasGlId = 0;
            b.atlasRefreshCountdown = 0;
            b.atlasReestablished++;
        }
        if (b.lightmapTexture != null && glTextureId == b.lightmapSourceGlId) {
            b.lightmapTexture = null;
            b.lightmapSourceGlId = 0;
            b.lightmapGlId = 0;
            b.lightmapRefreshCountdown = 0;
            b.lightmapReestablished++;
        }
    }
}
