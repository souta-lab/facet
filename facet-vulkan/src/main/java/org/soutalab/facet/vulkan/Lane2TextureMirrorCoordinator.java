package org.soutalab.facet.vulkan;

/**
 * The texture-mirror coordinator of {@link Lane2ImmediateRecorder}: texture announcements
 * (dynamic, uploaded and animated), invalidation, the lightmap mirror establishment and the
 * lazy mirror supply, plus the debug mirror census. Extracted from the recorder (monolith split
 * Phase A4, pure extraction: no behaviour change); the recorder keeps one-line delegations under
 * the original signatures. The animation batch pair, the lightmap stage counter and the debug
 * census state are owned here; the registries, the lightmap fields and every counter the
 * verification summary reads stay on the host and are reached through it.
 */
final class Lane2TextureMirrorCoordinator {

    final Lane2ImmediateRecorder host;

    Lane2TextureMirrorCoordinator(Lane2ImmediateRecorder host) {
        this.host = host;
    }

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

    int facet$lightmapStages;

    boolean debugAnnounceDone;

    int debugGrowthStep;

    int debugRepeatDone;

    static java.awt.image.BufferedImage debugRepeatImage;

    boolean debugAtlasQuadDone;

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
     * The stack is walked in the mixin, not here: the census line {@code Lane2ImmediateRecorder.FACET_UPLOAD_CALLER} shows
     * {@code SplashProgress.drawVanillaScreen} in the frames when it is built there, while the same walk inside this
     * class did not see it (the flag never fired in two legs), so the fact is passed in rather than re-derived.
     */
    public void announceDynamicTexture(int glTextureId, int[] pixels, int width, int height, boolean fromSplash) {
        if (pixels == null || glTextureId == 0 || width <= 0 || height <= 0 || pixels.length < width * height) {
            return;
        }
        // The panorama's owner fix. The vanilla splash screen's white 256x256 canvas was uploaded for GL id 8 by
        // `Minecraft.drawSplashScreen <- SplashProgress.drawVanillaScreen`, and when that texture is deleted the
        // always-forget path removes the mirror - but an int[] upload that follows the delete recreated it, so the
        // skybox's faces kept sampling white (`Lane2ImmediateRecorder.FACET_UPLOAD_CALLER id=8 first=0xffffffff`, `mirrorSource=
        // announced-int[]@256x256`, `splashSourcedGroups` non-zero, `Lane2ImmediateRecorder.FACET_TEX_COPY_SERVED … mean=255,255,255`).
        // An upload from the splash path for an id a delete has already forgotten is that stale announcement: it is
        // refused and counted instead of re-filling the mirror. Any other upload clears the forgotten mark, so a
        // legitimate re-creation of the same id is unaffected.
        // The splash's own uploads are remembered by id, so their mirrors can be dropped when the splash ends:
        // the vanilla loading screen's white 256x256 canvas is what the menu's skybox faces were sampling
        // (`Lane2ImmediateRecorder.FACET_UPLOAD_CALLER id=8 first=0xffffffff`, `mirrorSource=announced-int[]@256x256`,
        // `Lane2ImmediateRecorder.FACET_TEX_COPY_SERVED … mean=255,255,255`). Dropping them is what stops a white canvas from standing in
        // for the panorama's texture. A later legitimate upload of the same id is unaffected: it is not from the
        // splash, so it clears the mark and fills the mirror again.
        if (fromSplash) {
            this.host.splashCanvasIds.add(glTextureId);
            this.host.splashUploadsThisFrame = true;
        } else {
            this.host.splashCanvasIds.remove(glTextureId);
            this.host.forgottenByDelete.remove(glTextureId);
        }
        if (this.host.textureRegistry == null) {
            this.host.textureRegistry = this.host.owner.facet$registry();
        }
        // Timed as passes: the light map's upload is the largest single tick-frame item (l1split-amd: 74-308 us inside
        // "lightmap"); dynFlush and dynMirror say whether it is the ordering flush or the mirror update.
        FramePassTimings.begin("dynAnnounce");
        if (!this.host.immediateWindowBusy && queuedGroupUsesTexture(glTextureId)) {
            FramePassTimings.begin("dynFlush");
            try {
                this.host.facet$flushPendingForTextureAnnounce(glTextureId);
            } finally {
                FramePassTimings.end("dynFlush");
            }
        }
        // One int[] holding the whole of level 0, which is the shape announceFullPixels documents: its data[0] is
        // the entire base level, not its first row. Splitting the flat array into one int[] per row made data[0] a
        // single row, so every texel past the first row fell outside the array the consumer reads and was written as
        // transparent - measured as a light map whose row 0 held the noon gradient and whose rows 1..15 were black,
        // which is the black terrain this replaces.
        this.host.textureStats.noteAnnouncedDynamicTexture();
        FramePassTimings.begin("dynMirror");
        try {
            if (this.host.textureRegistry.announceFullPixels(glTextureId, new int[][] { pixels }, width, height, 0, 0)) {
                this.host.textureStats.noteAnimatedImageFill();
                this.host.textureStats.noteDynamicTextureFill();
            }
        } finally {
            FramePassTimings.end("dynMirror");
            FramePassTimings.end("dynAnnounce");
        }
    }

    /**
     * {@return whether a queued group still has to draw a batch that samples this GL texture}.
     * <p>
     * A texture mutation only threatens queued work when a queued group actually references the texture: the group holds the
     * descriptor prepared for it, so replacing the image behind it would swap what those batches sample. When no group
     * references it, flushing would open a window - four full-screen blits and two depth conversions - to protect nothing.
     */
    boolean queuedGroupUsesTexture(int glTextureId) {
        if (this.host.immediateGroups.isEmpty()) {
            return false;
        }
        for (ImmediateGroup group : this.host.immediateGroups) {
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
        long current = this.host.targetRegistry.currentIdentity();
        for (ImmediateGroup group : this.host.immediateGroups) {
            if (group.target == current
                    && (group.texture == glTextureId
                            || (group.modelRun != null && group.modelRun.usesTexture(glTextureId)))) {
                return true;
            }
        }
        return false;
    }

    public void announceTextureUpload(int glTextureId, java.awt.image.BufferedImage image) {
        // A queued group sampling this texture is drawn before its mirror changes: an ordering
        // flush, not a draw boundary (the window census' stamp).
        if (!this.host.immediateWindowBusy && queuedGroupUsesTexture(glTextureId)) {
            this.host.pendingWindowTrigger = FramePassTimings.WINDOW_TRIGGER_ORDER;
            this.host.facet$flushPendingForTextureAnnounce(glTextureId);
        }
        if (this.host.textureRegistry == null) {
            this.host.textureRegistry = this.host.owner.facet$registry();
        }
        this.host.textureRegistry.announceImage(glTextureId, image);
        this.host.textureStats.noteAnnouncedUpload();
    }

    public void beginAnimationUploads(int glTextureId) {
        PortalRingTrace.noteAnimBatch();
        if (this.animationBatchTexture != null || glTextureId <= 0) {
            return;
        }
        if (this.host.textureRegistry == null) {
            this.host.textureRegistry = this.host.owner.facet$registry();
        }
        VulkanGlTexture texture = this.host.textureRegistry.existing(glTextureId);
        if (texture != null && texture.beginPatchBatch()) {
            this.animationBatchTexture = texture;
            this.animationBatchGlId = glTextureId;
        }
    }

    public void endAnimationUploads() {
        VulkanGlTexture texture = this.animationBatchTexture;
        if (texture != null) {
            this.animationBatchTexture = null;
            this.animationBatchGlId = 0;
            // The patch batch's submission: one submit per tick, and the only Vulkan call the animation pass makes
            // that can block. `anim` holds the whole pass, so this name says whether the submit is the pass's cost.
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
        if (Lane2ImmediateRecorder.SKIP_ANIMATED_UPLOADS || (Lane2ImmediateRecorder.SKIP_ANIMATED_BEFORE_WORLD && !this.host.worldPassSeen)
                || (Lane2ImmediateRecorder.SKIP_ANIMATED_IN_WORLD && this.host.worldPassSeen)) {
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
        this.host.compareBoundTextureWithGl(bound);
        if (!Lane2ImmediateRecorder.SKIP_ANIMATED_FLUSH && !this.host.immediateWindowBusy && queuedGroupUsesTexture(bound)) {
            this.host.animatedUploadFlushes++;
            FramePassTimings.begin("animFlush");
            try {
                this.host.facet$flushPendingForTextureAnnounce(bound);
            } finally {
                FramePassTimings.end("animFlush");
            }
        }
        if (Lane2ImmediateRecorder.SKIP_ANIMATED_MIRROR) {
            return;
        }
        if (this.host.textureRegistry == null) {
            this.host.textureRegistry = this.host.owner.facet$registry();
        }
        // Which id the animation announces, and which id the light map has: if those differ, the light map's writes are being
        // announced against something else and its refreshes will keep reading back.
        if (this.host.animatedAnnounceDiagnostics < 5) {
            this.host.animatedAnnounceDiagnostics++;
            System.out.println("[Facet] FACET_ANIM_ANNOUNCE bound=" + bound + " target=" + target
                    + " region=" + width + "x" + height
                    + " at " + x + "," + y + " lightmapGlId=" + this.host.lightmapSourceGlId
                    + " atlasGlId=" + this.host.atlasSourceGlId);
        }
        // The mirror update alone (conversion, staging, copies): =upload skipped exactly this and lowered the client
        // tick by ~0.24 ms (n4upload), so its own bracket names the cost on tick frames.
        // The animation runs in runTick, outside the frame bracket, so it is counted here rather than as a pass: in-world
        // calls only (after the first world pass), with their total and worst time.
        long mirrorStart = this.host.worldPassSeen ? System.nanoTime() : 0L;
        boolean announced = false;
        FramePassTimings.begin("animMirror");
        try {
            announced = this.host.textureRegistry.announceFullPixels(target, data, width, height, x, y);
            if (announced) {
                this.host.textureStats.noteAnimatedImageFill();
                // The original body of func_147955_a issues the glTexSubImage2D for this same region next, and the
                // stub would convert those pixels a second time to write a capture the mirror no longer needs. The
                // token is one shot and matched on the region, so a body that uploads something else drops it. A
                // published image is excluded: announceFullPixels answers true for one without applying anything,
                // and skipping the capture there would lose the only copy of the pixels. The exclusion
                // asks about the id the patch was filed under - the target - not the binding's
                // possibly-stale reading.
                if (!this.host.textureRegistry.isExternalImage(target)) {
                    VulkanTextureRegistry.captureStore().facet$noteAnnouncedPatch(0, x, y, width, height);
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
            PortalRingTrace.announce(bound, boundUnit, this.host.atlasSourceGlId,
                    this.host.textureRegistry.existing(target), this.host.textureRegistry.isExternalImage(target),
                    announced, x, y, width, height,
                    this.animationBatchGlId,
                    this.animationBatchTexture == null ? -1L : this.animationBatchTexture.instanceSerial(),
                    this.host.textureRegistry.lastAnnouncePatchResult());
        }
        if (mirrorStart != 0L) {
            long took = System.nanoTime() - mirrorStart;
            this.host.inWorldAnimMirrorCalls++;
            this.host.inWorldAnimMirrorNanos += took;
            if (took > this.host.inWorldAnimMirrorWorstNanos) this.host.inWorldAnimMirrorWorstNanos = took;
        }
    }

    public void invalidateTexture(int glTextureId) {
        this.host.lastInvalidationOrigin = "invalidateTexture";
        // Who invalidates what, named once per texture. Three hooks have failed to catch the light map's writes, and the
        // alternative to naming a fourth is asking the code that performs the invalidation to say where it came from.
        if (this.host.invalidationOrigins.size() < 12 && this.host.invalidationOrigins.add(glTextureId)) {
            StringBuilder stack = new StringBuilder();
            StackTraceElement[] frames = Thread.currentThread().getStackTrace();
            for (int i = 2; i < Math.min(frames.length, 9); i++) {
                StackTraceElement frame = frames[i];
                stack.append(frame.getClassName().replaceAll(".*\\.", "")).append('.')
                        .append(frame.getMethodName()).append(" (").append(frame.getLineNumber()).append(") <- ");
            }
            System.out.println("[Facet] FACET_INVALIDATE_ORIGIN glTexture=" + glTextureId
                    + " lightmapGlId=" + this.host.lightmapSourceGlId + " atlasGlId=" + this.host.atlasSourceGlId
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
        // The control switch is what separates the two candidate causes of a missing format-6 draw; see
        // Lane2ImmediateRecorder.GLESS_KEEPS_INVALIDATIONS.
        if (Lane2ImmediateRecorder.GLESS_KEEPS_INVALIDATIONS) {
            this.host.textureInvalidationsKeptGlless++;
            // The upload hook announces the image it just wrote, so the raw-write check owes this texture nothing.
            facet$noteMirrorCurrent(glTextureId);
            facet$reportGllessInvalidation(glTextureId);
            return;
        }
        if (this.host.textureRegistry != null) {
            this.host.textureRegistry.invalidate(glTextureId);
        }
        // The terrain atlas and the light map are held directly rather than through the registry, so an animation that
        // re-uploads one of them would leave this renderer drawing the old content forever (audit S16). They are refreshed
        // here, in place, which keeps their view and generation - and therefore every descriptor key - unchanged.
        if (this.host.owner.atlasTexture != null && glTextureId == this.host.atlasSourceGlId) {
            try {
                // The announcement first: if the write that triggered this invalidation handed its pixels over, the mirror can
                // be filled from them and the readback is unnecessary - which is the whole stream this path was. The backlog
                // check is what keeps an over-budget texture from starving here: while any glTexSubImage2D patch waits
                // unapplied, skipping the re-read would leave those writes on the floor forever - the case that held the
                // E2E atlas's mirror at the announced 40% while 37,143 captured patches sat pending.
                if (this.host.textureRegistry != null && this.host.textureRegistry.canSkipReadback(glTextureId)
                        && !VulkanTextureRegistry.captureStore().textureHasPendingPatches(glTextureId, 0)) {
                    // The write that invalidated this mirror handed its pixels over, and they went into this image.
                    this.host.textureRegistry.consumeReadback(glTextureId);
                    this.host.textureStats.noteDirectMirrorFromAnnouncement();
                    this.host.readbackSkippedAfterAnnouncement++;
                } else if (this.host.textureRegistry != null
                        && !VulkanTextureRegistry.captureStore().textureHasPendingPatches(glTextureId, 0)
                        && this.host.textureRegistry.applyAnnouncedTo(this.host.owner.atlasTexture, glTextureId)) {
                    this.host.textureStats.noteDirectMirrorFromAnnouncement();
                } else {
                    this.host.owner.atlasTexture.uploadFromGlTexture(glTextureId, org.lwjgl.opengl.GL11C.GL_TEXTURE_2D);
                    if (this.host.textureRegistry != null) {
                        this.host.textureRegistry.markFullyInitialized(glTextureId);
                    }
                }
                this.host.directMirrorRefreshes++;
            } catch (RuntimeException | LinkageError error) {
                this.host.reports.record("atlas re-upload failed: " + Lane2ImmediateRecorder.describe(error));
            }
        }
        if (this.host.lightmapTexture != null && glTextureId == this.host.lightmapSourceGlId) {
            try {
                if (this.host.textureRegistry != null && this.host.textureRegistry.canSkipReadback(glTextureId)) {
                    this.host.textureRegistry.consumeReadback(glTextureId);
                    this.host.textureStats.noteDirectMirrorFromAnnouncement();
                    this.host.readbackSkippedAfterAnnouncement++;
                } else if (this.host.textureRegistry != null
                        && this.host.textureRegistry.applyAnnouncedTo(this.host.lightmapTexture, glTextureId)) {
                    this.host.textureStats.noteDirectMirrorFromAnnouncement();
                } else {
                    this.host.lightmapTexture.uploadFromGlTexture(glTextureId, org.lwjgl.opengl.GL11C.GL_TEXTURE_2D);
                    if (this.host.textureRegistry != null) {
                        this.host.textureRegistry.markFullyInitialized(glTextureId);
                    }
                }
                this.host.directMirrorRefreshes++;
            } catch (RuntimeException | LinkageError error) {
                this.host.reports.record("light map re-upload failed: " + Lane2ImmediateRecorder.describe(error));
            }
        }
        if (this.host.textureRegistry != null) {
            this.host.textureRegistry.origin(this.host.lastInvalidationOrigin);
        }
        this.host.immediateTextureInvalidations++;
    }

    /**
     * Names what the GL-less invalidation did, on a gate that can actually fire there.
     * <p>
     * The texture summary line ({@code FACET_ANIM}) is gated on {@code directMirrorRefreshes} changing, and this
     * branch is what stops that counter from moving: with the stub installed the line prints once at startup, when the
     * registry does not exist yet, so everything it says about mirrors - the kept-invalidation count, the fills by
     * source and the stub's own capture census - was unreachable in exactly the configuration it was written for. This
     * prints the same facts from the branch itself, bounded to the first and then every five hundredth invalidation so
     * an animated texture cannot flood the log.
     * <p>
     * {@code unconverted} in the capture census is the number that matters here: it counts uploads the stub could not
     * turn into pixels (a compressed payload, a format/type pair it does not model), and each of those is a texture
     * whose mirror has no source except the announcement. A non-zero value is the measurement that justifies keeping
     * announcements alive across a delete-and-reallocate.
     * <p>
     * The mirror economy is on the same line, because the question the GUI raised is answered by three numbers and not
     * by one: {@code cost}'s {@code glLess[fromAnnouncement, fromCapture, noContent]} says which source filled a
     * mirror and how often none could, {@code lazySupply} says how often a batch had to hand the whole image over
     * before the preflight (a mirror that never reports whole content is supplied again and again), and
     * {@code partialRefusals} is the format-5 gate that refuses exactly that state. Printed on the first and then
     * every hundredth kept invalidation, so a run that reaches the world carries them without an animated texture
     * flooding the log.
     */
    void facet$reportGllessInvalidation(int glTextureId) {
        int kept = this.host.textureInvalidationsKeptGlless;
        if (kept != 1 && (!PeriodicLog.enabled() || kept % 100 != 0)) {
            return;
        }
        System.out.println("[Facet] FACET_GLESS_INVALIDATE kept=" + kept + " glTexture=" + glTextureId
                + " atlasGlId=" + this.host.atlasSourceGlId + " lightmapGlId=" + this.host.lightmapSourceGlId
                + " lazySupply=" + this.host.lazyMirrorSupplies + "/" + this.host.lazyMirrorFailures
                + " lazyDeferred=" + this.host.lazyMirrorDeferrals
                + " rawWriteRefreshes=" + this.host.rawWriteRefreshes
                + "/" + this.host.lazyMirrorRetrySkips
                + " lastLazyFailure=[" + this.host.lastLazyMirrorFailure + "]"
                + " partialRefusals=" + this.host.immediateStatistics.partialMirrorRefusals() + " partialCompleted=" + this.host.immediateStatistics.partialMirrorsCompleted()
                + (this.host.textureRegistry == null ? " registry=none"
                        : " retainedAnnouncements=" + this.host.textureRegistry.retainedAnnouncements()
                        + " fills=[" + this.host.textureRegistry.mirrorSourceSummary() + "]"
                        + " cost=[" + this.host.textureRegistry.patchCostSummary() + "]")
                + " " + VulkanTextureRegistry.captureStore().textureCaptureSummary()
                + " (no GL readback exists under the stub: a mirror is refreshed from the announced image the game"
                + " handed over, which now survives the texture's own delete-and-reallocate, and otherwise from the"
                + " upload the stub captured)");
    }

    void facet$noteMirrorCurrent(int texture) {
        if (texture <= 0) {
            return;
        }
        if (texture >= Lane2ImmediateRecorder.RAW_WRITE_TRACKED_IDS) {
            return;
        }
        if (texture >= this.host.rawWriteSerialApplied.length) {
            int grown = Math.min(Lane2ImmediateRecorder.RAW_WRITE_TRACKED_IDS, Math.max(texture + 1, this.host.rawWriteSerialApplied.length * 2));
            this.host.rawWriteEpochChecked = java.util.Arrays.copyOf(this.host.rawWriteEpochChecked, grown);
            this.host.rawWriteSerialApplied = java.util.Arrays.copyOf(this.host.rawWriteSerialApplied, grown);
        }
        this.host.rawWriteSerialApplied[texture] = VulkanTextureRegistry.captureStore().textureUploadSerial(texture, 0);
    }

    /**
     * Takes the light map mirror again when its GL id is known but the mirror is missing.
     * <p>
     * One full supply per id, the same rule the textures follow: the mirror is dropped when its id is reallocated, and a
     * batch arriving before the next announcement had no way to take it again. Both the batch preparation and the
     * descriptor decision call this, because the decision runs first and used to refuse instead (measured: 798 format-5
     * refusals per run, with the light map supply sitting below the decision that turned the batch away).
     */
    void ensureLightmapMirror() {
        // "The field holds an image" is not "the mirror is established". The other route to this field (refreshTextures)
        // used to assign the image before its supply ran, and the supply it used cannot succeed for the light map: the
        // stub's captured level is the NULL-data allocation, which readCapturedLevel refuses as "allocated with no data
        // and no upload ever wrote pixels". The content-less image it left behind switched this method off - it is the
        // only route with the owner's pixels as a source - while the terrain pass, which tests the same field for null,
        // kept drawing with it. Testing the content, not the object, is what reopens the one route that can fill it.
        if (this.host.lightmapTexture != null && this.host.lightmapTexture.hasFullContent()) {
            return;
        }
        int resource = LightmapIdSource.lightmapTextureId();
        if (resource > 0) this.host.lightmapGlId = resource;
        if (this.host.lightmapGlId <= 0) {
            return;
        }
        // The registry may already hold this name's whole content without this backend ever having supplied it: the
        // light map's DynamicTexture announces its pixels on every update, and announceFullPixels establishes and fills
        // the mirror from them. Adopting that image is the same economy the direct supply's "announcement-skip" arm
        // uses, and it is the only source left when the owner's pixel supplier is not installed. It is checked before
        // the content gate below, because an announcement is a registry write that moves no stub serial - a gate
        // recorded against "nothing can fill this" would otherwise hide the very pixels it is waiting for.
        org.soutalab.facet.vulkan.VulkanGlTexture announced = this.host.owner.facet$registry().get(this.host.lightmapGlId);
        if (announced != null && announced.hasFullContent()) {
            this.host.lightmapTexture = announced;
            this.host.lightmapSourceGlId = this.host.lightmapGlId;
            this.host.lightmapSupplyAttempts.forget(this.host.lightmapGlId);
            this.host.lightmapReestablished++;
            this.host.lightmapSuppliedOnDemand++;
            return;
        }
        long contentSerial = VulkanTextureRegistry.captureStore()
                .textureUploadSerial(this.host.lightmapGlId, 0);
        if (this.host.lightmapSupplyAttempts.isCurrent(this.host.lightmapGlId, contentSerial)) {
            // The same answer about the same content. This is what keeps a name nothing can fill from costing a refused
            // readback on every pass: a write to the level moves the serial and the question is asked again.
            this.host.lightmapSupplyRetrySkips++;
            return;
        }
        try {
            int[] stubSize = this.host.textureSize(this.host.lightmapGlId);
            int[] ownerPixels = LightmapIdSource.lightmapPixels();
            int ownerSide = LightmapExtent.squareSide(ownerPixels);
            int[] size = LightmapExtent.resolve(stubSize[0], stubSize[1], ownerSide);
            if (ownerSide > 0 && stubSize[0] < LightmapExtent.MINIMUM_SIDE) {
                // The size came from the pixels, not from a recorded allocation: the light map's write path is the one
                // the state manager can skip, so a leg has to be able to tell this from the ordinary case.
                if (this.host.lightmapExtentFromOwner++ == 0) {
                    System.out.println("[Facet] FACET_LIGHTMAP_EXTENT id=" + this.host.lightmapGlId
                            + " owner=" + ownerSide + "x" + ownerSide
                            + " stubRecorded=" + stubSize[0] + "x" + stubSize[1]
                            + " (the level's own pixels answer what the stub did not record)");
                }
            }
            // Bounded report of the decision this block makes. Leg gv-cohort-lm2 learned the id (18) and still left
            // lightmapSuppliedOnDemand at zero with no failure recorded, which means one of the silent conditions here
            // is the one that fires; the size, the source that answered it and the id together say which.
            if (this.host.facet$lightmapReports++ < 8) {
                System.out.println("[Facet] FACET_LIGHTMAP id=" + this.host.lightmapGlId
                        + " size=" + size[0] + "x" + size[1]
                        + " stub=" + stubSize[0] + "x" + stubSize[1]
                        + " ownerSide=" + ownerSide
                        + " texture=" + (this.host.lightmapTexture == null ? "null"
                                : this.host.lightmapTexture.width() + "x" + this.host.lightmapTexture.height()
                                        + " full=" + this.host.lightmapTexture.hasFullContent()));
            }
            if (size[0] < LightmapExtent.MINIMUM_SIDE || size[1] < LightmapExtent.MINIMUM_SIDE) {
                // Nothing answers the size: no record and no whole-level array. The decision is recorded against this
                // content so the pass does not ask again until a write lands; the mirror stays absent, which is what
                // the caller's pass-skip guard reads, instead of an image created at a placeholder extent.
                this.host.lastLightmapSupplyFailure = "no extent for the light map: the stub recorded " + stubSize[0] + "x"
                        + stubSize[1] + " and the owner's array " + (ownerPixels == null ? "was absent"
                                : "is " + ownerPixels.length + " texels, not a square level-0 image");
                this.host.lightmapSupplyAttempts.note(this.host.lightmapGlId, contentSerial);
                return;
            }
            boolean captureHasPixels = VulkanTextureRegistry.captureStore()
                    .textureLevelHasGamePixels(this.host.lightmapGlId, 0);
            if (!captureHasPixels && ownerSide < LightmapExtent.MINIMUM_SIDE) {
                // No source at all: the stub's level holds only the NULL-data allocation and the owner has no whole
                // image to offer. Creating the mirror anyway is what rounds 5 and 6 removed from the registry's own
                // door - an image nothing can fill existed, so every later lookup was a plain hit that never asked
                // again, and the pixels that arrived later stayed invisible.
                this.host.lastLightmapSupplyFailure = "no source for the light map: the captured level has no game pixels"
                        + " and the owner's array " + (ownerPixels == null ? "was absent"
                                : "is " + ownerPixels.length + " texels, not a square level-0 image");
                this.host.lightmapSupplyAttempts.note(this.host.lightmapGlId, contentSerial);
                return;
            }
            // Bounded stage marker. Leg gv-cohort-lm3 showed valid inputs (id=18, size=256x256) and still left the
            // mirror null with no failure recorded, so the question is which of these four calls is where it stops -
            // the report's counters are a single early heartbeat and cannot say.
            facet$lightmapStage("imageFor");
            org.soutalab.facet.vulkan.VulkanGlTexture established =
                    this.host.owner.facet$registry().imageFor(this.host.lightmapGlId, size[0], size[1], false);
            boolean supplied = false;
            if (captureHasPixels) {
                facet$lightmapStage("upload");
                try {
                    established.uploadFromGlTexture(this.host.lightmapGlId, org.lwjgl.opengl.GL11C.GL_TEXTURE_2D);
                } catch (IllegalStateException captureMiss) {
                    // The level has game pixels but the capture still cannot deliver them (a partial record, a level
                    // re-allocated under the same name). The owner's array describes the whole image either way.
                }
                supplied = established.hasFullContent();
            }
            if (!supplied) {
                // The level exists only as the NULL-data allocation, which is the light map's documented shape: there
                // is nothing to read, and asking would throw on every establishment. The DynamicTexture's array is the
                // same content GL is given, so it is supplied directly instead of through a rejection known in advance
                // (measured on leg gv-cohort-lm5, where the readback threw on every attempt).
                supplied = facet$uploadLightmapOwnerPixels(established, ownerPixels, ownerSide);
            }
            if (!supplied) {
                this.host.lastLightmapSupplyFailure = "no source for the light map: the captured level "
                        + (captureHasPixels ? "could not be read" : "has no game pixels")
                        + " and the owner's array did not fill the mirror";
                this.host.lightmapSupplyAttempts.note(this.host.lightmapGlId, contentSerial);
                return;
            }
            facet$lightmapStage("markInitialized");
            this.host.owner.facet$registry().markFullyInitialized(this.host.lightmapGlId);
            facet$lightmapStage("assigned");
            this.host.lightmapTexture = established;
            // The id the mirror was taken for, so the per-write refresh path recognises it. It used to be set only by
            // refreshTextures, which is the route that could not establish this mirror at all.
            this.host.lightmapSourceGlId = this.host.lightmapGlId;
            this.host.lightmapSupplyAttempts.forget(this.host.lightmapGlId);
            this.host.lightmapReestablished++;
            this.host.lightmapSuppliedOnDemand++;
        } catch (RuntimeException | LinkageError error) {
            this.host.lastLightmapSupplyFailure = String.valueOf(error);
            this.host.lightmapSupplyAttempts.note(this.host.lightmapGlId, contentSerial);
            // The failure was only ever readable through the heartbeat, which prints once, so leg gv-cohort-lm4
            // showed the upload being entered and the loop restarting without ever naming the exception. Bounded,
            // and at the moment it happens.
            if (this.host.facet$lightmapFailures++ < 4) {
                System.out.println("[Facet] FACET_LIGHTMAP_FAILURE id=" + this.host.lightmapGlId
                        + " error=" + error);
                error.printStackTrace(System.out);
            }
        }
    }

    /**
     * {@return the game's ARGB light map pixels as the RGBA bytes the mirror's upload takes}.
     * <p>
     * 1.12.2's DynamicTexture keeps its pixels as ARGB ints, and every Vulkan upload here is RGBA8, so the two
     * channels swap. The alpha byte is left as the game's own: the light map is opaque, and inventing an alpha
     * would change what the shader multiplies.
     */
    static java.nio.ByteBuffer facet$argbToRgba(int[] pixels) {
        java.nio.ByteBuffer buffer = org.lwjgl.BufferUtils.createByteBuffer(pixels.length * 4);
        for (int pixel : pixels) {
            buffer.put((byte) ((pixel >> 16) & 0xFF));
            buffer.put((byte) ((pixel >> 8) & 0xFF));
            buffer.put((byte) (pixel & 0xFF));
            buffer.put((byte) ((pixel >>> 24) & 0xFF));
        }
        buffer.flip();
        return buffer;
    }

    void facet$lightmapStage(String stage) {
        if (facet$lightmapStages++ < 12) {
            System.out.println("[Facet] FACET_LIGHTMAP_STAGE stage=" + stage
                    + " id=" + this.host.lightmapGlId + " count=" + facet$lightmapStages);
        }
    }

    /**
     * Uploads the owner's whole-level pixels into the light map mirror.
     * <p>
     * The upload's size is the array's own square side, not a hardcoded 16: the image was created at exactly this
     * extent (see {@link LightmapExtent}), so the copy cannot recreate its resources behind the registry entry's
     * record. A {@code false} return from {@code uploadFromImage} is not a failure - it means the image already holds
     * these exact pixels, which is the state a second attempt in the same frame finds (leg gv-cohort-lm7) - so the
     * image's own content flag is what answers.
     *
     * @return whether the mirror now holds the light map's whole content
     */
    boolean facet$uploadLightmapOwnerPixels(org.soutalab.facet.vulkan.VulkanGlTexture image,
            int[] pixels, int side) {
        boolean usable = image != null && side >= LightmapExtent.MINIMUM_SIDE
                && image.width() == side && image.height() == side;
        if (usable) {
            try {
                image.uploadFromImage(side, side, facet$argbToRgba(pixels));
            } catch (RuntimeException | LinkageError error) {
                this.host.lastLightmapSupplyFailure = "the owner's light map pixels would not upload: " + error;
                usable = false;
            }
        }
        if (this.host.facet$lightmapFallbacks++ < 4) {
            System.out.println("[Facet] FACET_LIGHTMAP_FALLBACK pixels="
                    + (pixels == null ? "null" : String.valueOf(pixels.length))
                    + " side=" + side + " usable=" + usable
                    + " image=" + (image == null ? "none" : image.width() + "x" + image.height())
                    + " full=" + (image != null && image.hasFullContent()));
        }
        return image != null && image.hasFullContent();
    }

    /**
     * Supplies a full mirror for a texture no upload hook announced, at most once per content change.
     * <p>
     * The immediate path has always done this before its refusal; the model replay, which samples skins and mod atlases
     * bound around a display list, refused instead - and a model whose texture no hook saw was therefore invisible. The
     * per-texture write serial is the change signal: an attempt that failed keeps failing until new content arrives.
     *
     * @return whether a mirror exists for the texture after the attempt
     */
    boolean facet$supplyMirrorForModel(int glTextureId) {
        if (glTextureId <= 0 || this.host.textureRegistry == null) {
            return false;
        }
        return facet$supplyMirror(glTextureId, this.host.textureRegistry.get(glTextureId));
    }

    /**
     * The supply itself, for callers that already resolved {@code existing}. {@return whether a mirror exists for the
     * texture afterwards}.
     */
    boolean facet$supplyMirror(int glTextureId, VulkanGlTexture existing) {
        if (existing != null && existing.hasFullContent()) {
            return true;
        }
        long writeSerial = VulkanTextureRegistry.captureStore().textureUploadSerial(glTextureId, 0);
        if (glTextureId < this.host.lazySupplySerialByTexture.length && this.host.lazySupplySerialRecorded[glTextureId]
                && this.host.lazySupplySerialByTexture[glTextureId] == writeSerial) {
            this.host.lazyMirrorRetrySkips++;
            // Nothing between the caller's lookup and here mutates the registry, so the answer is the one the caller
            // already holds. It used to be asked again - a full registry lookup (memo miss included) per retry skip,
            // on a path the accept census puts at 1.8 us per slow-path offer.
            return existing != null;
        }
        if (glTextureId >= this.host.lazySupplySerialByTexture.length) {
            int grown = Math.max(glTextureId + 1, this.host.lazySupplySerialByTexture.length * 2);
            this.host.lazySupplySerialByTexture = java.util.Arrays.copyOf(this.host.lazySupplySerialByTexture, grown);
            this.host.lazySupplySerialRecorded = java.util.Arrays.copyOf(this.host.lazySupplySerialRecorded, grown);
        }
        this.host.lazySupplySerialByTexture[glTextureId] = writeSerial;
        this.host.lazySupplySerialRecorded[glTextureId] = true;
        // One pass over the two capture maps for the whole decision. The three predicates this replaces read the same
        // two records - the level's capture and its patch backlog - through nine map lookups between them.
        int decision = VulkanTextureRegistry.captureStore().facet$supplyDecision(glTextureId, 0);
        // The registry defers a name that stands for a framebuffer's colour attachment in both of its lookup branches;
        // this direct imageFor() was the one path that built the empty mirror first, then asked the capture for pixels
        // the stub does not hold. The image and its sampler are superseded (and retired) when the owner publishes, and
        // the failed upload was counted as a supply failure although there was nothing a supply could read. Deferring
        // here makes the answer the same one the lookups give; the serial recorded above means the decision is asked
        // once per content change, and a real game upload or patch backlog still supplies as before.
        if (decision == TextureCaptureStore.SUPPLY_WAIT_FRAMEBUFFER) {
            this.host.lazyMirrorDeferrals++;
            facet$noteMirrorDeferred(glTextureId,
                    "the stub holds no captured pixels for it; the owner publishes it");
            return existing != null;
        }
        // The same decision for the name that is not a known framebuffer attachment: no captured record and no patch
        // backlog means the upload has nothing to read, and asking anyway throws the capture-miss. The serial recorded
        // above makes the question once per content change, so a real upload or a patch backlog still supplies.
        if (decision == TextureCaptureStore.SUPPLY_NOTHING_TO_READ) {
            this.host.lazyMirrorEmptyDeferrals++;
            facet$noteMirrorDeferred(glTextureId,
                    "the stub holds no captured record and no patch backlog for level 0");
            return existing != null;
        }
        int[] size = this.host.textureSize(glTextureId);
        if (size[0] > 0 && size[1] > 0) {
            // Read before imageFor can create the entry: whether this attempt is the one that creates the name's
            // mirror decides what a failure below may undo. The registry half of the check stays inside the try, so
            // a caller that reaches here before the registry exists fails exactly as the imageFor below it would.
            boolean entryPreExisted = existing != null;
            VulkanGlTexture created = null;
            try {
                entryPreExisted |= this.host.textureRegistry.hasMirrorEntry(glTextureId);
                created = this.host.textureRegistry.imageFor(glTextureId, size[0], size[1], true);
                created.uploadFromGlTexture(glTextureId, org.lwjgl.opengl.GL11C.GL_TEXTURE_2D);
                this.host.textureRegistry.markFullyInitialized(glTextureId);
                facet$noteMirrorCurrent(glTextureId);
                this.host.lazyMirrorSupplies++;
                if (existing != null) {
                    this.host.immediateStatistics.notePartialMirrorsCompleted();
                }
                // The upload succeeded, so the registry holds this name: the lookup that used to follow is the answer
                // this branch already has.
                return true;
            } catch (RuntimeException | LinkageError error) {
                this.host.lazyMirrorFailures++;
                this.host.lazyMirrorSupplyFailures++;
                this.host.lastLazyMirrorFailure = glTextureId + ": " + error;
                if (created != null
                        && facet$supplyFailureDropsMirror(entryPreExisted, created.hasFullContent())) {
                    // The entry this attempt created must not stay behind as an empty mirror: left in place it
                    // answers every later lookup as a plain hit, the preflight refuses with "no complete native
                    // image" forever, and the retry above stays gated on a write serial that never moves for a
                    // name whose content arrives by announcement. Dropping it returns the name to the unmirrored
                    // state, where the lookup defers and a later announcement or upload fills it as designed.
                    this.host.textureRegistry.dropUnfilledMirror(glTextureId, created);
                }
            }
        }
        return existing != null;
    }

    /**
     * The bounded deferred-mirror notice, with the extent read only when the line will print.
     * <p>
     * The deferral creates nothing, so the size is not part of the decision - it is a column of a line that prints six
     * times in a run. Reading it on every attempt cost two stub map lookups and a fresh {@code int[2]} on the accept
     * path's supply bracket.
     */
    void facet$noteMirrorDeferred(int glTextureId, String why) {
        if (this.host.textureRegistry == null || !this.host.textureRegistry.wantsMirrorDeferredLine()) {
            return;
        }
        int[] size = this.host.textureSize(glTextureId);
        this.host.textureRegistry.noteMirrorDeferred(glTextureId, size[0], size[1], why);
    }

    /**
     * {@return whether a failed lazy supply must drop the mirror it just created}.
     * <p>
     * The supply creates the registry entry before it reads the capture, and the read can refuse (the capture-miss
     * for a level no upload ever wrote game pixels into). A mirror that was already there holds real partial state
     * its owner may still complete, and one the failed upload nevertheless filled is not the failure's to undo; only
     * the entry this attempt created, still holding no full content, goes back, so the name returns to the
     * unmirrored state the lookup's deferral describes instead of answering every later lookup with an empty
     * wrapper. Package-private and static so the rule can be pinned without a device, like
     * {@link #facet$supplyMayReplaceWrapper}.
     */
    static boolean facet$supplyFailureDropsMirror(boolean entryPreExisted, boolean mirrorHasFullContent) {
        return !entryPreExisted && !mirrorHasFullContent;
    }

    void facet$debugMirrorRequest() {
        if (!Lane2ImmediateRecorder.DEBUG_ANNOUNCE_ANY && Lane2ImmediateRecorder.DEBUG_MIRROR_GL_ID <= 0) {
            return;
        }
        String repeat = Lane2ImmediateRecorder.DEBUG_ANNOUNCE_REPEAT;
        if (repeat != null && !repeat.isEmpty()) {
            // Memory pressure: announce one atlas-sized image a frame until N of them exist, so the mirror path runs
            // while the device's memory is short. -Dfacet.debug.announceRepeat=32
            int target;
            try {
                target = Integer.parseInt(repeat.trim());
            } catch (NumberFormatException ignored) {
                target = 0;
            }
            if (this.debugRepeatDone < target) {
                this.debugRepeatDone++;
                try {
                    // One image, reused: a fresh 66 MiB BufferedImage a frame exhausted the Java heap before the device
                    // saw any pressure (measured: heap space, exit 255), which would make this probe measure the JVM.
                    if (debugRepeatImage == null) {
                        debugRepeatImage = new java.awt.image.BufferedImage(4096, 4224,
                                java.awt.image.BufferedImage.TYPE_INT_ARGB);
                    }
                    java.awt.image.BufferedImage image = debugRepeatImage;
                    System.out.println("[Facet] FACET_DEBUG_REPEAT n=" + this.debugRepeatDone);
                    this.host.owner.facet$registry().announceImage(9000 + this.debugRepeatDone, image);
                } catch (RuntimeException | LinkageError error) {
                    System.out.println("[Facet] FACET_DEBUG_REPEAT refused n=" + this.debugRepeatDone + ": " + error);
                }
            }
        }
        String growth = Lane2ImmediateRecorder.DEBUG_ANNOUNCE_GROWTH;
        if (growth != null && !growth.isEmpty()) {
            // The tester's atlas is announced once at its final size, but the mirror that loses the device may be the one
            // recreated from an earlier, smaller image. This grows one texture across frames (small first, then the
            // atlas size) so the recreate-while-frames-are-queued window is exercised.
            //   -Dfacet.debug.announceGrowth=512x512,4096x4224
            String[] steps = growth.toLowerCase(java.util.Locale.ROOT).split(",");
            if (this.debugGrowthStep < steps.length) {
                String[] parts = steps[this.debugGrowthStep].trim().split("x");
                this.debugGrowthStep++;
                try {
                    int width = Integer.parseInt(parts[0].trim());
                    int height = Integer.parseInt(parts[1].trim());
                    java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(width, height,
                            java.awt.image.BufferedImage.TYPE_INT_ARGB);
                    System.out.println("[Facet] FACET_DEBUG_GROWTH step=" + this.debugGrowthStep + " size=" + width
                            + "x" + height);
                    this.host.owner.facet$registry().announceImage(9998, image);
                    System.out.println("[Facet] FACET_DEBUG_GROWTH step=" + this.debugGrowthStep + " done");
                } catch (RuntimeException | LinkageError error) {
                    System.out.println("[Facet] FACET_DEBUG_GROWTH refused: " + error);
                }
            }
        }
        String large = Lane2ImmediateRecorder.DEBUG_ANNOUNCE_LARGE;
        if (large != null && !large.isEmpty() && !this.debugAnnounceDone) {
            // The tester's atlas arrives as an announced image; this is the same announcement, at the same 4096x4224 the
            // font atlas has, so the 66 MiB transfer and its image can be exercised on a leg whose menus never sample
            // the atlas. -Dfacet.debug.announceLarge=4096x4224
            this.debugAnnounceDone = true;
            try {
                String[] parts = large.toLowerCase(java.util.Locale.ROOT).split("x");
                int width = Integer.parseInt(parts[0].trim());
                int height = Integer.parseInt(parts[1].trim());
                java.awt.image.BufferedImage image =
                        new java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_ARGB);
                System.out.println("[Facet] FACET_DEBUG_ANNOUNCE id=9999 size=" + width + "x" + height);
                this.host.owner.facet$registry().announceImage(9999, image);
                System.out.println("[Facet] FACET_DEBUG_ANNOUNCE done");
            } catch (RuntimeException | LinkageError error) {
                System.out.println("[Facet] FACET_DEBUG_ANNOUNCE refused: " + error);
            }
        }
        int id = Lane2ImmediateRecorder.DEBUG_MIRROR_GL_ID;
        if (id <= 0) {
            return;
        }
        Lane2ImmediateRecorder.DEBUG_MIRROR_GL_ID = 0;
        if (Lane2ImmediateRecorder.DEBUG_ATLAS_QUAD && !this.debugAtlasQuadDone) {
            // The tester's crash needs a draw that samples the atlas through the guest path. This is that draw, once:
            // the atlas name is bound and one screen-space quad is submitted through the stub, so the same group is
            // captured, the same mirror resolved, and the same texture sampled. -Dfacet.debug.drawAtlasQuad=true
            this.debugAtlasQuadDone = true;
            try {
                org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, id);
                org.lwjgl.opengl.GL11.glBegin(org.lwjgl.opengl.GL11.GL_QUADS);
                org.lwjgl.opengl.GL11.glTexCoord2f(0.0F, 0.0F);
                org.lwjgl.opengl.GL11.glVertex2f(-1.0F, -1.0F);
                org.lwjgl.opengl.GL11.glTexCoord2f(1.0F, 0.0F);
                org.lwjgl.opengl.GL11.glVertex2f(1.0F, -1.0F);
                org.lwjgl.opengl.GL11.glTexCoord2f(1.0F, 1.0F);
                org.lwjgl.opengl.GL11.glVertex2f(1.0F, 1.0F);
                org.lwjgl.opengl.GL11.glTexCoord2f(0.0F, 1.0F);
                org.lwjgl.opengl.GL11.glVertex2f(-1.0F, 1.0F);
                org.lwjgl.opengl.GL11.glEnd();
                System.out.println("[Facet] FACET_DEBUG_ATLAS_QUAD drawn texture=" + id);
            } catch (RuntimeException | LinkageError error) {
                System.out.println("[Facet] FACET_DEBUG_ATLAS_QUAD refused: " + error);
            }
        }
        try {
            VulkanGlTexture texture = this.host.owner.facet$registry().get(id, false);
            if (texture == null) {
                System.out.println("[Facet] FACET_DEBUG_MIRROR id=" + id + " no wrapper");
                return;
            }
            System.out.println("[Facet] FACET_DEBUG_MIRROR id=" + id + " size=" + texture.width() + "x"
                    + texture.height() + " image=" + Long.toHexString(texture.image()));
            texture.uploadFromGlTexture(id, org.lwjgl.opengl.GL11C.GL_TEXTURE_2D);
            System.out.println("[Facet] FACET_DEBUG_MIRROR id=" + id + " uploaded");
        } catch (RuntimeException | LinkageError error) {
            System.out.println("[Facet] FACET_DEBUG_MIRROR id=" + id + " refused: " + error);
        }
    }

    int lastReportedDirectRefreshes = -1;

    /** Reports the animation-driven mirror refreshes on stdout: the debug list is capped and would drop them. */
    void reportDirectMirrorRefreshes() {
        if (this.host.directMirrorRefreshes != this.lastReportedDirectRefreshes) {
            this.lastReportedDirectRefreshes = this.host.directMirrorRefreshes;
            System.out.println("[Facet] FACET_GROUPS queued=" + this.host.immediateGroups.size()
                    + " recorded=" + this.host.frame.recordedImmediateGroups.size()
                    + " retired=" + this.host.frame.retiredImmediateGroups.size()
                    + " staleTargetGeneration=" + this.host.immediateStatistics.groupsStaleTargetGeneration()
                    + " targetGeneration=" + this.host.targetRegistry.generation()
                    + " staleWorldEpoch=" + this.host.immediateStatistics.groupsStaleWorldEpoch()
                    + " worldEpoch=" + this.host.worldEpoch
                    + " worldTeardownDiscards=" + this.host.immediateStatistics.groupsDiscardedAtWorldTeardown()
                    + " fullTeardownDiscards=" + this.host.immediateStatistics.groupsDiscardedAtFullTeardown()
                    + " submitted=" + this.host.immediateStatistics.immediateSubmittedBatches() + " completed=" + this.host.immediateStatistics.immediateCompletedBatches()
                    + " discarded=" + this.host.immediateStatistics.immediateGroupsDiscarded()
                    + " keptForOtherTargets=" + this.host.immediateStatistics.immediateGroupsKeptForOtherTargets()
                    + " presentSucceeded=" + (this.host.swapchain != null && this.host.swapchain.lastPresentSucceeded())
                    + " lightmapSuppliedOnDemand=" + this.host.lightmapSuppliedOnDemand
                    + " lightmapExtentFromOwner=" + this.host.lightmapExtentFromOwner
                    + " lightmapSupplyRetrySkips=" + this.host.lightmapSupplyRetrySkips
                    + " lightmapSupplyFailure=[" + this.host.lastLightmapSupplyFailure + "]"
                    + " lineBatchesNative=" + this.host.lineBatchesNative
                    + " lineBatchesRefusedForWidth=" + this.host.lineBatchesRefusedForWidth
                    + " maxLineWidth=" + this.host.maxLineWidth
                    + " presentHookCalls=" + this.host.frame.presentHookCalls
                    + " presentSkipReason=[" + this.host.presentSkipReason + "]"
                    + " presentedFromVulkan=" + this.host.owner.framePresentedFromVulkan
                    + " glCompositesSkipped=" + this.host.glCompositesSkipped
                    + " defaultFramebufferCompositesTaken=" + this.host.defaultFramebufferCompositesTaken
                    + " gameFramebufferIsShared=" + this.host.gameFramebufferIsShared
                    + " gameFramebufferAdopted=" + this.host.gameFramebufferAdopted
                    + " firstGlError=[" + this.host.firstGlErrorWhere + ":0x"
                    + Integer.toHexString(this.host.firstGlErrorCode) + "]"
                    + " frameEntryGlError=[" + (this.host.frameTarget == null ? "no-target"
                    : String.valueOf(this.host.frameTarget.firstEntryGlError())) + "]"
                    + " glSwapsSkipped=" + this.host.glSwapsSkipped
                    // Why the present path last declined, on a line that is known to surface. The resize left the counter
                    // at a third of its usual rate with no refusal naming a size anywhere, so the reason has to be read
                    // where it is set rather than inferred from the outcome.
                    + " presentSkipReason=[" + this.host.presentSkipReason + "]"
                    + " presentAttempts=" + this.host.presentAttempts
                    + " presentFailures=" + this.host.presentFailures
                    + " presentResult=[" + this.host.lastPresentResult + "]"
                    + " lazyMirrorSupplies=" + this.host.lazyMirrorSupplies
                    + " lazyMirrorFailures=" + this.host.lazyMirrorFailures
                    + " lazyMirrorDeferrals=" + this.host.lazyMirrorDeferrals
                    + " lazyMirrorRetrySkips=" + this.host.lazyMirrorRetrySkips
                    + " prepareDescriptorFailures=" + this.host.prepareDescriptorFailures
                    + " unknownIdentityMirrorFallbacks=" + this.host.unknownIdentityMirrorFallbacks
                    + " noPassRefusals=" + this.host.prepareNoPassRefusals
                    + " noPassFrames=" + this.host.prepareNoPassFirstFrame + ".." + this.host.prepareNoPassLastFrame
                    + " slotPublishRefusals=" + this.host.slotPublishRefusals
                    + " publishFrameTextureRefusals=" + this.host.publishFrameTextureRefusals
                    + " lastPrepareFailure=[" + this.host.lastPrepareFailure + "]"
                    + " publishFrameDepthTextureRefusals=" + this.host.publishFrameDepthTextureRefusals
                    + " publishRegistryRefusals=" + this.host.publishRegistryRefusals);
            System.out.println("[Facet] FACET_ANIM directMirrorRefreshes=" + this.host.directMirrorRefreshes
                    + " readbacksSkipped=" + this.host.readbackSkippedAfterAnnouncement
                    + " invalidations=" + this.host.immediateTextureInvalidations + " atlasGlId=" + this.host.atlasSourceGlId
                    + " lightmapGlId=" + this.host.lightmapSourceGlId
                    + " deletions=" + this.host.glTextureDeletions + " reestablished=" + this.host.atlasReestablished
                    + "/" + this.host.lightmapReestablished
                    + (this.host.textureRegistry == null ? ""
                            : " invalidationsKeptNoGl=" + this.host.textureInvalidationsKeptGlless
                            + " " + org.soutalab.facet.vulkan.lane2.Lane2ImmediateState.perUnitBindCensus()
                            + " mirrorSources=[" + this.host.textureRegistry.mirrorSourceSummary() + "]"
                            + " " + VulkanTextureRegistry.captureStore().textureCaptureSummary()
                            + " cost=[" + this.host.textureRegistry.patchCostSummary() + "]"));
        }
    }
}
