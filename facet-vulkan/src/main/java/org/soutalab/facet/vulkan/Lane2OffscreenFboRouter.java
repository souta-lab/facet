package org.soutalab.facet.vulkan;

import org.soutalab.facet.vulkan.RenderTargetRegistry.TargetFormatClass;

/**
 * The offscreen-FBO router of {@link Lane2ImmediateRecorder}: raw framebuffer registration and
 * adoption, the framebuffer bind, colour/depth publication of raw targets and the terrain pass
 * routing onto a depth target. Extracted from the recorder (monolith split Phase B1, pure
 * extraction: no behaviour change); the recorder keeps one-line delegations under the original
 * signatures. The raw registration ledger and the publication/routing census counters are owned
 * here; the target registry, the published-textures ledger and every shared frame state stay on
 * the host and are reached through it.
 */
final class Lane2OffscreenFboRouter {

    final Lane2ImmediateRecorder host;

    Lane2OffscreenFboRouter(Lane2ImmediateRecorder host) {
        this.host = host;
    }

    /** Names the sampling side resolved through the framebuffer census, and the bounded log of them. */
    int framebufferColorTextureLogs;

    int framebufferCensusLogs;

    /** Bounded FACET_FBO_PUBLISH_REFUSED lines: which exit a framebuffer colour-texture publication took, and why. */
    int fboPublishRefusalLogs;

    /** Bounded FACET_FBO_DEPTH_PUBLISHED lines: which depth names the sampling publication reached. */
    int fboDepthPublishLogs;

    int fboTargetEnsureLogs;

    /** Distinct framebuffer identities the game has bound, for the bounded census the routing rule is read against. */
    final java.util.Set<Long> framebufferBindCensus =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Bounded census counters for the route and its refusals (see {@link #facet$routeTerrainToDepthTarget}). */
    int terrainDepthTargetLogs;

    int terrainDepthTargetRefusalLogs;

    int depthJudgeLogs;

    int depthJudgeLastNoted = Integer.MIN_VALUE;

    public void facet$rawAttachmentChanged(int framebuffer) {
        this.host.rawDeletedAttachmentTargets.remove(Long.valueOf(RenderTargetRegistry.rawFramebufferIdentity(framebuffer)));
        // The attach is also a registration: a framebuffer whose binds the raw-bind report never saw (GLSM's binds
        // go through its own state cache, and a bind made before this backend existed reports to nothing) still
        // needs its identity recorded and its pair borrowing the shared depth before the pass that draws into it.
        facet$registerRawFramebuffer(framebuffer, false);
    }

    /**
     * {@return whether an attach-side registration must move the current target to the identity the new
     * attachment implies}: only when the registration is not itself a bind, a previous registration of the
     * same framebuffer name exists, the identity it computed differs from this one, and the previous identity
     * is the one latched current — i.e. the framebuffer whose attachment just changed is the bound one.
     * <p>
     * GL semantics are the rule: {@code glFramebufferTexture2D} on the bound framebuffer re-points every
     * subsequent draw at the new attachment, while draws already accepted stay with the attachment they were
     * accepted under (the bind path's flush inside {@code bindFramebuffer} completes those first). An attach
     * on an unbound framebuffer (the DSA form, or a construction-time attach) never moves the current target,
     * and a bind-side registration latches by itself. Static and pure so the decision is pinned without a
     * device; the measured case is Xaero's atlas framebuffer in issue #440, which binds, then calls
     * {@code setFramebufferTexture} (the attach notification, {@code selectTarget = false}), then draws the
     * icon into the atlas - with the identity keyed by the attachment (the texture identity, or a colour+depth
     * pair), the unmoved latch sent every such draw to the previous attachment's image.
     */
    static boolean facet$attachRelatchApplies(boolean selectTarget, long previousIdentity, long newIdentity,
            long currentIdentity) {
        return !selectTarget
                && previousIdentity != Long.MIN_VALUE
                && newIdentity != previousIdentity
                && currentIdentity == previousIdentity;
    }

    /** Counts one attach re-latch and prints its bounded line: the named surface of the #440 fix. */
    private void noteRawAttachRelatch(int framebuffer, long previousIdentity, long newIdentity) {
        this.rawAttachRelatches++;
        if (this.rawAttachRelatchLogs < 8) {
            this.rawAttachRelatchLogs++;
            System.out.println("[Facet] FACET_RAW_ATTACH_RELATCH framebuffer=" + framebuffer
                    + " from=0x" + Long.toHexString(previousIdentity)
                    + " to=0x" + Long.toHexString(newIdentity)
                    + " (colour attachment replaced while bound; current target follows the new attachment)");
        }
    }

    /**
     * Registers a raw (non-vanilla-object) framebuffer with the renderer: identity + colour/depth records, and the
     * pair + shared-depth borrow that lets the window head and the native depth copy find it.
     * <p>
     * The registration the hint's raw-bind report used to make, moved here because that report only fires for binds
     * that reach {@code FacetGllessHint.glBindFramebuffer} with {@code vanillaFramebufferDepth == 0} — and the
     * measured leg-15 case is that GLSM's binds of the shadow framebuffers never produced a report at all (only the
     * game-alias binds of FBO 220 did), so no shadow identity ever became current, no pair ever borrowed the shared
     * depth, and the native depth copy refused every frame with served = 0. The stub's bind record is the
     * registration's trigger now: every raw bind lands in the stub, and the stub calls this (with
     * {@code selectTarget = true}) unless the hint suppressed it for a vanilla bracket. The case the old report was
     * written for still holds: a mod framebuffer whose class overrides the vanilla bind with raw GL (Xaero's
     * Minimap's ImprovedFramebuffer) reaches the stub's record, so its draws land under its own identity rather
     * than the game's image.
     * <p>
     * With {@code selectTarget = false} (attach and copy-time calls) the records and the pair are registered but the
     * current target is left alone — an attach is not a bind, and moving the current identity there would misroute
     * the next window. The one exception is an attach on the framebuffer that is bound right now whose identity
     * the new attachment changes: GL draws after {@code glFramebufferTexture2D} go to the new attachment, so the
     * current target follows it (the re-latch, {@link #facet$attachRelatchApplies}). Without it the draws land in
     * the previous attachment's pair while the new texture's samples resolve to its own - the seat of issue #440
     * (Xaero's atlas framebuffer binds first, then swaps its colour texture, then draws).
     */
    public void facet$registerRawFramebuffer(int framebuffer, boolean selectTarget) {
        if (framebuffer < 0 || this.host.frame.gpuStalled || this.host.context.facet$isDeviceLost()) return;
        if (framebuffer == 0) {
            if (selectTarget) facet$bindFromRawRegister(0L, false);
            return;
        }
        // The identity the previous registration of this name left, recomputed from the tuple it recorded:
        // the re-latch compares the identity this registration computes against it.
        long[] previousTuple = this.rawRegisteredTargets.get(framebuffer);
        long previousIdentity = previousTuple == null || previousTuple.length < 2 ? Long.MIN_VALUE
                : RenderTargetRegistry.rawTargetIdentity(framebuffer,
                        (int) previousTuple[0], (int) previousTuple[1]);
        int color = FramebufferAttachmentTable.current().colorTexture(framebuffer);
        if (color != 0) {
            long game = host.facet$gameIdentityForRawColorTexture(color);
            if (game != Long.MIN_VALUE) {
                // A raw bind of the game framebuffer draws into the main target: report the game identity, not a
                // raw one (the hint's report made the same call; this is its alias branch, relocated).
                if (selectTarget) facet$bindFromRawRegister(game, true);
                if (facet$attachRelatchApplies(selectTarget, previousIdentity, game,
                        this.host.targetRegistry.currentIdentity())) {
                    facet$bindFromRawRegister(game, true);
                    noteRawAttachRelatch(framebuffer, previousIdentity, game);
                }
                if (this.rawBindGameLogs < 4) {
                    this.rawBindGameLogs++;
                    System.out.println("[Facet] FACET_RAW_BIND_GAME_FRAMEBUFFER framebuffer=" + framebuffer
                            + " colorTexture=" + color + " identity=0x" + Long.toHexString(game)
                            + " (a raw bind of the game framebuffer draws into the main target)");
                }
                return;
            }
        }
        int depth = FramebufferAttachmentTable.current().depthTexture(framebuffer);
        long identity = RenderTargetRegistry.rawTargetIdentity(framebuffer, color, depth);
        boolean sharedColorDepth = RenderTargetRegistry.isRawColorDepthIdentity(identity);
        if (org.soutalab.facet.vulkan.CrashBreadcrumbs.enabled()) {
            // A raw framebuffer's registration is its creation-side record: item 414's window created two of them
            // (a mod's own FBO chain) with no breadcrumb code that could name the operation at all.
            org.soutalab.facet.vulkan.CrashBreadcrumbs.note3(
                    org.soutalab.facet.vulkan.CrashBreadcrumbs.RAW_FBO, identity, color, depth);
        }
        if (selectTarget) {
            facet$bindFromRawRegister(identity, false);
            // The latch has its own bounded line, separate from the tuple-gated depth-register print: leg 16
            // (item 333) carried the shadow copy on attach registration alone while its bind census showed no
            // raw identity ever becoming current, and whether a bind-side registration latched at all could not
            // be separated from the print bounds. This line answers that question directly.
            if (this.rawBindRegisterLogs < 4) {
                this.rawBindRegisterLogs++;
                System.out.println("[Facet] FACET_RAW_BIND_REGISTER framebuffer=" + framebuffer
                        + " identity=0x" + Long.toHexString(identity) + " via=bind (identity latched current)");
            }
        }
        if (facet$attachRelatchApplies(selectTarget, previousIdentity, identity,
                this.host.targetRegistry.currentIdentity())) {
            // The bound framebuffer's colour attachment was just replaced (issue #440): the bind path's own
            // flush runs first inside bindFramebuffer, so groups accepted under the previous attachment are
            // completed into its pair before the target moves - only draws after the attach follow it.
            facet$bindFromRawRegister(identity, false);
            noteRawAttachRelatch(framebuffer, previousIdentity, identity);
        }
        int[] colorExtent = color != 0 ? Lane2ImmediateRecorder.textureSize(color) : null;
        int[] depthExtent = depth != 0 ? Lane2ImmediateRecorder.textureSize(depth) : null;
        if (color != 0 && colorExtent != null && colorExtent.length >= 2 && colorExtent[0] > 0 && colorExtent[1] > 0) {
            host.bindFramebufferColorTexture(identity, color, colorExtent[0], colorExtent[1]);
        }
        // Reported on every registration, not only when filled, as the hint's report did: a framebuffer that
        // detached an attachment clears the record it no longer has (a zero depth name clears the depth record).
        // For a shared (color, depth) canonical G-buffer/shadow target, never shrink the extra colour slot tuple
        // when a fewer-target FBO (e.g. gbuffers_skybasic or gbuffers_hand) binds the same (colortex0, depthtex0).
        int[] rawColorAttachments = new int[FramebufferAttachmentTable.COLOR_SLOTS];
        FramebufferAttachmentTable.current().colorAttachments(framebuffer, rawColorAttachments);
        if (!sharedColorDepth
                || facet$leadingColorAttachmentCount(rawColorAttachments)
                        >= this.host.publishedTextures.colorAttachmentCount(identity)) {
            host.bindFramebufferColorAttachments(identity, rawColorAttachments);
        }
        host.bindFramebufferDepthTexture(identity, depth);
        // The pair and the shared-depth borrow, done here rather than at the next window: a window only engages
        // them for an identity that is already current, and the shadow pass's draws happen in the frame between
        // this bind and the copy — if the pair is not borrowed by then, the copy has nothing to serve.
        int colorCount = Math.max(1, this.host.publishedTextures.colorAttachmentCount(identity));
        // The pair's format class is resolved here, once (QUEUE 404, S3): this registration is the single
        // junction every raw framebuffer passes, and the window path follows the pair's class from here on
        // rather than re-reading the request (rule R5).
        TargetFormatCensus.Resolution formatResolution = facet$resolvePairFormat(identity, color, colorCount);
        TargetFormatClass pairClass = formatResolution.chosen();
        GllessFrameTarget target = host.offTargetTarget();
        if (sharedColorDepth && target != null && target.chainPairExists(identity)) {
            pairClass = VulkanColorFormat.widest(target.chainPairFormatClass(identity), pairClass);
            colorCount = Math.max(colorCount, target.chainPairColorCount(identity));
        }
        long[] previous = this.rawRegisteredTargets.get(framebuffer);
        boolean tupleChanged = previous == null || previous.length != 8 || previous[0] != color
                || previous[1] != depth
                || previous[2] != (colorExtent == null ? 0 : colorExtent[0])
                || previous[3] != (colorExtent == null ? 0 : colorExtent[1])
                || previous[4] != (depthExtent == null ? 0 : depthExtent[0])
                || previous[5] != (depthExtent == null ? 0 : depthExtent[1])
                || previous[7] != pairClass.ordinal();
        if (tupleChanged && target != null && color != 0 && colorExtent != null && colorExtent.length >= 2
                && colorExtent[0] > 0 && colorExtent[1] > 0) {
            target.ensureChainPairColors(identity, colorCount, colorExtent[0], colorExtent[1], pairClass);
            facet$noteFormatCensus(identity, formatResolution, pairClass);
            boolean shared = false;
            if (depth != 0 && depthExtent != null && depthExtent.length >= 2 && depthExtent[0] > 0
                    && depthExtent[1] > 0) {
                shared = target.ensureChainPairSharedDepth(identity,
                        RenderTargetRegistry.rawColorTextureIdentity(depth), depthExtent[0], depthExtent[1]);
            }
            long[] next = new long[8];
            next[0] = color;
            next[1] = depth;
            next[2] = colorExtent[0];
            next[3] = colorExtent[1];
            next[4] = depthExtent == null ? 0 : depthExtent[0];
            next[5] = depthExtent == null ? 0 : depthExtent[1];
            next[6] = shared ? 1L : 0L;
            // The resolved class is part of the tuple (rule R7): an internal format can be re-specified at
            // the same extent, and without this element that change would compare equal and never re-resolve.
            next[7] = pairClass.ordinal();
            this.rawRegisteredTargets.put(framebuffer, next);
            if (this.rawDepthRegisterLogs < 8) {
                this.rawDepthRegisterLogs++;
                System.out.println("[Facet] FACET_RAW_DEPTH_REGISTER framebuffer=" + framebuffer
                        + " identity=0x" + Long.toHexString(identity) + " colorTexture=" + color
                        + " depthTexture=" + depth + " via=" + (selectTarget ? "bind" : "attach")
                        + " size=" + colorExtent[0] + "x" + colorExtent[1]
                        + " shared=" + shared + " sharedDepths=" + target.sharedDepthCount());
            }
        }
    }

    /** Last registered (colour, depth, colour extent, depth extent, shared?, format class) per raw name. */
    final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<long[]> rawRegisteredTargets =
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<long[]>();

    /**
     * {@return the format-class resolution for a raw framebuffer's chain pair} (QUEUE 404, S3): the class
     * the pair is allocated in, resolved from the colour textures' recorded GL internal formats through
     * the existing stub read ({@code textureLevelParameter(name, 0, 0x1003)} - no new read path), plus
     * the request facts the format census (QUEUE 405, S5) classifies the decision by. The census facts
     * are read off the same pass that resolves the class - they change nothing about it.
     * <p>
     * The rules, in order: the main identity and identity 0 are pinned to the frame's class (R1, via
     * {@link VulkanColorFormat#pinnedOrRequested} - {@code RGBA8_UNORM}, or {@code BGRA8_UNORM} when the
     * frame followed a BGRA surface); the forced class, when set, wins over the request (R8)
     * and is resolved without reading one, which its census record says ({@code slot0Gl} -1); a multi-target
     * tuple takes the widest class any slot asked for (R4); and a class this device cannot use as a sampled
     * colour attachment falls back to {@code RGBA8_UNORM} (R5 of the readiness, the device check). An
     * unrecorded texture answers 0 and an unmapped format answers no class - both resolve to the default,
     * which is the behaviour every pair had before classes existed (R2). The resolution carries the widest
     * class the slots <em>asked</em> for beside the class it will serve, because the pin makes the two
     * differ exactly where the census has something to count.
     */
    TargetFormatCensus.Resolution facet$resolvePairFormat(long identity, int color, int colorCount) {
        boolean pinned = identity == 0L || identity == this.host.targetRegistry.mainIdentity();
        if (!pinned && Lane2ImmediateRecorder.FORCED_TARGET_FORMAT_CLASS != null) {
            TargetFormatClass chosen = host.facet$deviceCheckedFormatClass(Lane2ImmediateRecorder.FORCED_TARGET_FORMAT_CLASS);
            return new TargetFormatCensus.Resolution(chosen, color, -1, Lane2ImmediateRecorder.FORCED_TARGET_FORMAT_CLASS,
                    false, false, false, false, true, chosen != Lane2ImmediateRecorder.FORCED_TARGET_FORMAT_CLASS);
        }
        // The fold's floor is the class a slot with no mapped request resolves to: the frame's class for
        // a pinned identity (every slot folds to it), the classic default otherwise. widestRequested's
        // floor stays the classic default - it records what was asked, and no GL request asks for BGRA.
        TargetFormatClass widest = pinned ? host.facet$frameFormatClass() : TargetFormatClass.RGBA8_UNORM;
        TargetFormatClass widestRequested = TargetFormatClass.RGBA8_UNORM;
        int slot0Gl = 0;
        boolean slotsDiffer = false;
        boolean anyUnmapped = false;
        boolean anyWidenable = false;
        TargetFormatClass firstMapped = null;
        for (int slot = 0; slot < colorCount; slot++) {
            int name = slot == 0 ? color : this.host.publishedTextures.colorTextureAt(identity, slot);
            if (name == 0) {
                continue;
            }
            int glInternal = VulkanTextureRegistry.captureStore()
                    .textureLevelParameter(name, 0, 0x1003);
            if (slot == 0) {
                slot0Gl = glInternal;
            }
            TargetFormatClass mapped = TargetFormatClass.forGlInternalFormat(glInternal);
            if (mapped != null) {
                if (firstMapped == null) {
                    firstMapped = mapped;
                } else if (firstMapped != mapped) {
                    slotsDiffer = true;
                }
                widestRequested = VulkanColorFormat.widest(widestRequested, mapped);
            } else if (glInternal != 0 && !TargetFormatCensus.isDepthInternalFormat(glInternal)) {
                if (TargetFormatCensus.isWidenableToRgba8(glInternal)) {
                    anyWidenable = true;
                } else {
                    anyUnmapped = true;
                }
            }
            widest = VulkanColorFormat.widest(widest,
                    VulkanColorFormat.pinnedOrRequested(pinned, glInternal, host.facet$frameFormatClass()));
        }
        TargetFormatClass chosen = host.facet$deviceCheckedFormatClass(widest);
        return new TargetFormatCensus.Resolution(chosen, color, slot0Gl, widestRequested, slotsDiffer,
                anyUnmapped, anyWidenable, pinned, false, chosen != widest);
    }

    /**
     * Counts one pair-class decision in the format census (QUEUE 405, S5), at the point where the
     * resolution takes effect: a re-registration whose tuple did not change never reaches here, so it
     * is not counted as a second decision. The chosen class's device features are asked only when a
     * census line is due, and only for a non-default class - the resolution never checks the default,
     * so its line says unknown rather than inventing a check result.
     */
    void facet$noteFormatCensus(long identity, TargetFormatCensus.Resolution resolution,
            TargetFormatClass pairClass) {
        boolean[] features = TargetFormatCensus.wantsLine() && pairClass != TargetFormatClass.RGBA8_UNORM
                ? VulkanColorFormat.attachmentFeatures(this.host.context.physicalDevice(), pairClass) : null;
        String line = TargetFormatCensus.noteResolution(identity, resolution, features);
        if (line != null) {
            System.out.println(line);
        }
    }

    /** Bounded FACET_RAW_DEPTH_REGISTER lines. */
    int rawDepthRegisterLogs;

    /** Bounded FACET_RAW_BIND_GAME_FRAMEBUFFER lines (relocated from the hint's report). */
    int rawBindGameLogs;

    /** Bounded FACET_RAW_BIND_REGISTER lines: proof a raw bind latched its identity as the current target. */
    int rawBindRegisterLogs;

    /** Attach re-latches (issue #440): aggregate count, plus its bounded FACET_RAW_ATTACH_RELATCH lines. */
    int rawAttachRelatches;

    int rawAttachRelatchLogs;

    /**
     * Turns the stub's raw-framebuffer attachment record into the publication the vanilla path makes.
     *
     * <p>A mod that calls {@code glGenFramebuffers}/{@code glFramebufferTexture2D} itself has no {@code Framebuffer}
     * object for the bind hook to report, so until this existed nothing connected the texture it samples to the image
     * its draws went into, and every such batch was refused - a batch a refused batch is drawn by nobody. The identity
     * is synthesized from the framebuffer's GL name (stable for that name's lifetime, which is what an identity has to
     * be) and the extent comes from the attachment texture's own recorded level 0, falling back to the target's size.
     *
     * @return whether a record existed and was published
     */
    boolean facet$adoptRawFramebufferColorTexture(int glTextureName) {
        int framebuffer = FramebufferAttachmentTable.current().framebufferForColorTexture(glTextureName);
        if (framebuffer == 0) {
            return false;
        }
        if (FramebufferAttachmentTable.current().colorTexture(framebuffer)
                != glTextureName) {
            // The name fills an extra colour slot of the framebuffer, not slot 0: recording it through the
            // slot-0 record below would evict the texture that does fill slot 0 from the census. Adopt by
            // registering the framebuffer instead - registration binds the whole attachment tuple (and
            // ensures the pair's slot images), the same late registration the depth publication makes when
            // its store is empty.
            facet$registerRawFramebuffer(framebuffer, false);
            boolean recorded = this.host.publishedTextures.identityForColorTexture(glTextureName) != Long.MIN_VALUE
                    || this.host.publishedTextures.slotIdentityForColorTexture(glTextureName) != Long.MIN_VALUE;
            if (recorded && this.rawFramebufferAdoptions < 8) {
                this.rawFramebufferAdoptions++;
                System.out.println("[Facet] FACET_RAW_FBO_ADOPTED framebuffer=" + framebuffer
                        + " colorTexture=" + glTextureName
                        + " slot=" + this.host.publishedTextures.slotIndexForColorTexture(glTextureName)
                        + " identity=0x" + Long.toHexString(
                                this.host.publishedTextures.slotIdentityForColorTexture(glTextureName))
                        + " (a raw framebuffer's extra-slot colour texture, recorded by registering its tuple)");
            }
            return recorded;
        }
        int depth = FramebufferAttachmentTable.current().depthTexture(framebuffer);
        long identity = RenderTargetRegistry.rawTargetIdentity(framebuffer, glTextureName, depth);
        int width = 0;
        int height = 0;
        int[] size = Lane2ImmediateRecorder.textureSize(glTextureName);
        if (size != null && size.length >= 2 && size[0] > 0 && size[1] > 0) {
            width = size[0];
            height = size[1];
        } else {
            width = this.host.targetWidth;
            height = this.host.targetHeight;
        }
        if (width <= 0 || height <= 0) {
            return false;
        }
        host.bindFramebufferColorTexture(identity, glTextureName, width, height);
        if (this.rawFramebufferAdoptions < 8) {
            this.rawFramebufferAdoptions++;
            System.out.println("[Facet] FACET_RAW_FBO_ADOPTED framebuffer=" + framebuffer + " colorTexture="
                    + glTextureName + " identity=0x" + Long.toHexString(identity) + " size=" + width + "x" + height
                    + " extentFrom=" + (size != null && size.length >= 2 && size[0] > 0 ? "level0" : "target")
                    + " (a raw framebuffer's colour texture now samples the image its draws went into)");
        }
        return true;
    }

    /** Bounded count for {@link #facet$adoptRawFramebufferColorTexture}. */
    int rawFramebufferAdoptions;

    /**
     * Gives a bound texture name the image its own framebuffer draws into, when the registry holds no mirror for it.
     * <p>
     * The sampling side's half of the rule the copy path already follows: a name that is a framebuffer's colour
     * attachment stands for the image that framebuffer's draws went into, and which image that is comes from the same
     * routing rule the draws themselves were accepted under ({@code GllessFrameTarget.routeLabelForBinding}) - main to
     * the frame image, identity 0 to the default pair, every other non-main identity to the chain pair. Nothing here
     * looks at a size or a name to decide: the census is what ties the two together, and it is filled where the
     * framebuffer is bound.
     * <p>
     * The measured case is the vanilla loading screen: {@code Minecraft.drawSplashScreen} draws into its own
     * {@code new Framebuffer(...)} and then composites it with {@code framebufferRender}, whose quad samples that
     * framebuffer's colour texture. Under GL-less that texture has an extent and no pixels, so with no mirror the
     * composite sampled an empty image and the window showed one colour.
     *
     * @return whether the name resolves to an image now
     */
    boolean facet$publishFramebufferColorTexture(int glTextureName) {
        long identity = host.facet$framebufferIdentityForColorTexture(glTextureName);
        if (identity != Long.MIN_VALUE) {
            return facet$publishFramebufferColorTexture(glTextureName, identity,
                    host.framebufferColorTexture(identity));
        }
        // The name fills an extra colour slot of a multi-target framebuffer, which the slot-0 record above
        // cannot see: the image it stands for is the pair's image at that slot, published by the same call
        // the drawing window makes for the tuple's other names. A sampling site is the caller that needs
        // the guarantee - the colour half of the section 3.4 publication the depth route already makes at
        // sampling time. The measured case is a shadow framebuffer's second colour target, sampled by the
        // deferred programs and resolvable through no other route.
        int slot = this.host.publishedTextures.slotIndexForColorTexture(glTextureName);
        long slotIdentity = this.host.publishedTextures.slotIdentityForColorTexture(glTextureName);
        if (slot > 0 && slotIdentity != Long.MIN_VALUE) {
            int[] size = Lane2ImmediateRecorder.textureSize(glTextureName);
            return facet$publishFramebufferColorTextureAt(glTextureName, slotIdentity, slot,
                    size != null && size.length >= 2 ? size[0] : 0,
                    size != null && size.length >= 2 ? size[1] : 0);
        }
        return false;
    }

    /**
     * The same publication for a caller that already resolved the identity and its recorded attachment.
     * <p>
     * The window head is that caller: it read the identity from the target registry and the attachment to size the
     * pass, so the reverse lookup and the forward lookup the one-argument form does were both re-asking questions it
     * had answered. The size check still runs ({@link #facet$validateColorTextureIdentity}), because that is the
     * rule that keeps a reused GL name from being taken for a deleted framebuffer's attachment.
     */
    boolean facet$publishFramebufferColorTexture(int glTextureName, long knownIdentity, long[] knownReported) {
        long identity = host.facet$validateColorTextureIdentity(glTextureName, knownIdentity);
        if (identity == Long.MIN_VALUE) {
            if (this.fboPublishRefusalLogs < 16) {
                this.fboPublishRefusalLogs++;
                long[] recorded = host.framebufferColorTexture(knownIdentity);
                System.out.println("[Facet] FACET_FBO_PUBLISH_REFUSED name=" + glTextureName
                        + " reason=validate knownIdentity=0x" + Long.toHexString(knownIdentity)
                        + " recorded=" + (recorded == null ? "none" : recorded[0] + "," + recorded[1] + "x" + recorded[2])
                        + " level0=" + VulkanTextureRegistry.captureStore().textureLevelParameter(
                                glTextureName, 0, 0x1000)
                        + "x" + VulkanTextureRegistry.captureStore().textureLevelParameter(
                                glTextureName, 0, 0x1001));
            }
            return false;
        }
        long[] reported = knownReported != null ? knownReported : host.framebufferColorTexture(identity);
        int width = reported == null || reported[1] <= 0 ? this.host.targetWidth : (int) reported[1];
        int height = reported == null || reported[2] <= 0 ? this.host.targetHeight : (int) reported[2];
        boolean isMain = identity == this.host.targetRegistry.mainIdentity() || identity == this.host.gameFramebufferIdentity
                || this.host.framebufferIdentityIsMain.get(identity)
                || this.host.mainFramebufferColorNames.contains(glTextureName);
        String route = GllessFrameTarget.routeLabelForBinding(identity, isMain);
        if (this.framebufferCensusLogs < 12) {
            this.framebufferCensusLogs++;
            System.out.println("[Facet] FACET_FBO_CENSUS name=" + glTextureName + " identity=0x"
                    + Long.toHexString(identity) + " isMain=" + isMain + " route=" + route
                    + " boundAsMain=" + this.host.framebufferIdentityIsMain.get(identity)
                    + " adoptedMain=0x" + Long.toHexString(this.host.targetRegistry.mainIdentity())
                    + " gameField=0x" + Long.toHexString(this.host.gameFramebufferIdentity)
                    + " adoptedMainName=" + host.framebufferColorTextureName(this.host.targetRegistry.mainIdentity())
                    + " mainNames=" + this.host.mainFramebufferColorNames);
        }
        if (this.host.frameTarget == null) {
            // A framebuffer can be composited or sampled before the first frame entry has created the frame target -
            // the startup splash is exactly that, and a GL state manager interposing on the draws removes the flush
            // that used to create the target as a side effect of drawing (with GLSM recording the splash's draws for
            // later replay, nothing is offered, nothing flushes, and this publish had no pairs to publish from). The
            // pairs this method publishes live on the frame target, so publication ensures the target the same way
            // the pairs themselves are ensured below: lazily, at the caller that needs them, and only when absent -
            // recreation on a size change stays with the frame entries. The size rule is the present path's own
            // (window drawable, then the main framebuffer's reported size); with neither known the publish still
            // refuses rather than sizing the target from the viewport, which mid-draw names the framebuffer being
            // drawn into - the wrong-size creation that once cost the splash its pixels.
            int[] window = Lane2ImmediateRecorder.cachedWindowFramebufferSize();
            if ((window[0] > 0 && window[1] > 0)
                    || (this.host.mainFramebufferWidth > 0 && this.host.mainFramebufferHeight > 0)) {
                this.host.owner.ensureFrameTarget();
                if (this.host.frameTarget != null && this.fboTargetEnsureLogs < 8) {
                    this.fboTargetEnsureLogs++;
                    System.out.println("[Facet] FACET_FBO_TARGET_ENSURED name=" + glTextureName
                            + " identity=0x" + Long.toHexString(identity)
                            + " size=" + this.host.targetWidth + "x" + this.host.targetHeight
                            + " (publication arrived before the first frame entry created the frame target)");
                }
            }
        }
        long image;
        long view;
        if ("frame-image".equals(route)) {
            // Main-colour sampling (blackness fix A): this route hands the frame's own colour image out
            // as a sampler input, so note the demand on the latch the borrow decision reads. While the
            // frame target holds a live present borrow, refuse this one publication instead of handing
            // out the borrowed image: it was created without SAMPLED usage, so publishing it puts an
            // unsampleable image into sampler descriptors (VUID-VkWriteDescriptorSet-descriptorType-00337)
            // and the sampling chain composites undefined content over the world it sampled. The refusal
            // is the borrow closure PostChainBridge applies to a main-reading chain over a live borrow,
            // placed at the one entry both sampling paths share - prepareImmediateUncached and
            // ModPrograms.facet$modSamplerTexture both resolve through here - and it lasts one frame:
            // from the next frame the borrow is bypassed on the latch above and this route publishes the
            // target's own SAMPLED image.
            this.host.mainColorSampled = true;
            if (this.host.frameTarget instanceof GllessFrameTarget gllessTarget
                    && gllessTarget.hasLivePresentBorrow()) {
                this.host.mainColorSampledBorrowClosedFrame = this.host.frame.frameId;
                if (this.fboPublishRefusalLogs < 16) {
                    this.fboPublishRefusalLogs++;
                    System.out.println("[Facet] FACET_FBO_PUBLISH_REFUSED name=" + glTextureName
                            + " reason=borrow-live identity=0x" + Long.toHexString(identity)
                            + " (the frame samples its own colour over a borrowed present image;"
                            + " publication refused for this frame, borrows bypass from the next)");
                }
                return false;
            }
            if (this.host.frameTarget == null) {
                if (this.fboPublishRefusalLogs < 16) {
                    this.fboPublishRefusalLogs++;
                    System.out.println("[Facet] FACET_FBO_PUBLISH_REFUSED name=" + glTextureName
                            + " reason=frame-target-null identity=0x" + Long.toHexString(identity));
                }
                return false;
            }
            if (this.host.frameTarget instanceof GllessFrameTarget gllessTarget) {
                // The owned image may never have been transitioned: while every frame borrowed it
                // sat in UNDEFINED, and the first publication back on it would hand a sampler an
                // image no submitted command buffer has moved out of its initial layout
                // (VUID-vkCmdDraw-None-09600). The bootstrap completes inside the call, before the
                // handles below are taken, and is a no-op in every settled state - the chain-pair
                // route's initializeChainPairForSampling is the same shape one branch down.
                gllessTarget.initializeFrameImageForSampling();
            }
            image = this.host.frameTarget.colorImage();
            view = this.host.frameTarget.colorView();
        } else {
            GllessFrameTarget offTarget = host.offTargetTarget();
            if (offTarget == null) {
                if (this.fboPublishRefusalLogs < 16) {
                    this.fboPublishRefusalLogs++;
                    System.out.println("[Facet] FACET_FBO_PUBLISH_REFUSED name=" + glTextureName
                            + " reason=offtarget-null identity=0x" + Long.toHexString(identity)
                            + " frameTarget=" + (this.host.frameTarget == null ? "null"
                                    : this.host.frameTarget.getClass().getSimpleName()));
                }
                return false;
            }
            // The pairs exist only once something has drawn into one of them; the composite is the caller that needs
            // them, so the size is asked for here rather than assumed to be there. The chain pair's own size is the
            // framebuffer's attachment extent, not the frame's - a mod's 256x256 target keeps its 256x256 image.
            if ("chain-pair".equals(route)) {
                offTarget.ensureChainPair(identity, width > 0 ? width : this.host.targetWidth,
                        height > 0 ? height : this.host.targetHeight);
                offTarget.initializeChainPairForSampling(identity);
                image = offTarget.chainPairColorImage(identity);
                view = offTarget.chainPairColorView(identity);
            } else {
                offTarget.ensureOffTarget(this.host.targetWidth, this.host.targetHeight);
                image = offTarget.offTargetColorImage();
                view = offTarget.offTargetColorView();
            }
        }
        if (image == 0L || view == 0L) {
            if (this.fboPublishRefusalLogs < 16) {
                this.fboPublishRefusalLogs++;
                System.out.println("[Facet] FACET_FBO_PUBLISH_REFUSED name=" + glTextureName
                        + " reason=image-zero identity=0x" + Long.toHexString(identity) + " route=" + route
                        + " image=0x" + Long.toHexString(image) + " view=0x" + Long.toHexString(view)
                        + " size=" + width + "x" + height);
            }
            return false;
        }
        this.host.owner.facet$publishFrameTexture(glTextureName, image, view, width, height);
        this.host.publishedTextures.noteColorTexturePublished();
        if (this.framebufferColorTextureLogs < 8) {
            this.framebufferColorTextureLogs++;
            System.out.println("[Facet] FACET_FBO_TEXTURE_PUBLISHED name=" + glTextureName
                    + " identity=0x" + Long.toHexString(identity) + " route=" + route
                    + " image=0x" + Long.toHexString(image) + " size=" + width + "x" + height
                    + " main=" + isMain);
        }
        // "An image was published for this name", not "the registry holds an entry for it". Every caller that needs
        // the wrapper asks the registry itself right after this returns (the accept path and the prepare path both
        // do), and the two that ignore the answer are the window head and the group open - so the lookup here was a
        // full registry resolution (memo miss included, 931 ns on the accept census) per published window, for an
        // answer nobody read. The window head is 2.8 us and this was a third of it.
        return true;
    }

    /**
     * {@return the refusal reason for a depth publication whose shared depth store entry is incomplete}:
     * {@code depth-layout-unrecorded} when image, view and extent are all present and only the layout record
     * is still {@code VK_IMAGE_LAYOUT_UNDEFINED}, {@code depth-not-in-store} for every other incompleteness.
     * <p>
     * The layout-only case is a first-prepare race, not a missing image (item 537 wall (b1)): the store entry
     * exists before the pair that draws into the image first declares a layout through the borrowed pair's
     * setter, so a prepare that tries to publish in between is refused on the honest UNDEFINED record - and
     * publishing with an UNDEFINED declared layout is refused by the share itself, by design. Measured in the
     * Tier 1 leg: refused with layout=0, then published two seconds later with layout=3 once the owner had
     * declared it. Naming the case apart keeps that self-healing transient from reading as the standing
     * refusal in a leg's log. The publication decision is unchanged: both reasons refuse, and the next prepare
     * retries. Static and pure so the split is pinned without a device.
     */
    static String facet$depthPublishRefusalReason(long image, long view, int[] extent, int layout) {
        boolean layoutOnly = image != 0L && view != 0L && extent != null
                && layout == org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
        return layoutOnly ? "depth-layout-unrecorded" : "depth-not-in-store";
    }

    /**
     * {@return the refusal reason for an extra-slot publication
     * ({@link #facet$publishFramebufferColorTextureAt}) that cannot be attempted at all}, or
     * {@code null} when the publication may proceed: {@code slot-offtarget-null} when no
     * GL-less off-target exists in this configuration (the chain pair the slot's image lives
     * on was never created - the sampling-side caller can reach this in a shared-target
     * configuration, where the name's draws went to the real framebuffer instead), and
     * {@code slot-nonpositive} when the slot is not an extra slot (slot 0 is the slot-0
     * method's own case; no current caller passes one, so this arm can only fire on an
     * internal inconsistency). Every sibling refusal in the publication family names itself
     * through FACET_FBO_PUBLISH_REFUSED; this gate returned in silence, so a name standing
     * for a second colour target kept no published image and nothing in the log said why.
     * Static and pure so the split is pinned without a device.
     */
    static String facet$slotPublishRefusalReason(boolean offTargetPresent, int slot) {
        if (!offTargetPresent) {
            return "slot-offtarget-null";
        }
        return slot <= 0 ? "slot-nonpositive" : null;
    }

    /**
     * Publishes a framebuffer's depth texture name over the shared depth image that stands for it - the depth
     * twin of {@link #facet$publishFramebufferColorTexture}, and the sampling publication
     * SHADOW-NATIVE-DESIGN section 3.4 names as the missing half of shadow support.
     * <p>
     * A mod program sampling a shadow map (a deferred or composite program sampling shadowtex0 / shadowtex1)
     * resolves the name through here: the image is the one the native shadow pass drew into and the native depth
     * copy serves from, held in the frame target's shared depth store under the same key the copy uses. Without
     * this publication the name fell through to the registry's mirror of the GL texture - an image nothing ever
     * writes - so the shadow map was rendered, routed and copied, and never sampled.
     * <p>
     * The store's layout record is the declared layout the wrapper is built with. It is the same record the
     * owner's next attachment acquire reads for its barrier's source layout, and the transition walk reports the
     * wrapper's moves back into it, so the record and the image never part company.
     *
     * @return whether the name resolves to the shared depth image now
     */
    boolean facet$publishFramebufferDepthTexture(int glTextureName) {
        long identity = this.host.publishedTextures.identityForDepthTexture(glTextureName);
        if (identity == Long.MIN_VALUE) {
            return false;
        }
        return facet$publishDepthFromSharedStore(glTextureName, identity);
    }

    /**
     * Publishes a standalone depth texture (no framebuffer currently attaches it, e.g. a copied {@code altDepth} /
     * {@code depthtex1} texture written via the native depth copy) when the shared depth store already holds an image
     * under its raw-texture key (item 537 wall (b2) branch ii).
     */
    boolean facet$publishStandaloneDepthTexture(int glTextureName) {
        GllessFrameTarget target = host.offTargetTarget();
        if (target == null) {
            return false;
        }
        long depthKey = RenderTargetRegistry.rawColorTextureIdentity(glTextureName);
        if (target.sharedDepthImage(depthKey) == 0L) {
            return false;
        }
        return facet$publishDepthFromSharedStore(glTextureName, depthKey);
    }

    boolean facet$publishDepthFromSharedStore(int glTextureName, long identity) {
        GllessFrameTarget target = host.offTargetTarget();
        if (target == null) {
            if (this.fboPublishRefusalLogs < 16) {
                this.fboPublishRefusalLogs++;
                System.out.println("[Facet] FACET_FBO_PUBLISH_REFUSED name=" + glTextureName
                        + " reason=depth-offtarget-null identity=0x" + Long.toHexString(identity));
            }
            return false;
        }
        long depthKey = RenderTargetRegistry.rawColorTextureIdentity(glTextureName);
        long image = target.sharedDepthImage(depthKey);
        if (image == 0L) {
            // The depth copy's late registration, for the same case: a framebuffer whose pair has not borrowed
            // the shared depth yet registers here, and the store is re-read before the refusal stands.
            int fbo = FramebufferAttachmentTable.current().framebufferForDepthTexture(glTextureName);
            if (fbo != 0) facet$registerRawFramebuffer(fbo, false);
            image = target.sharedDepthImage(depthKey);
        }
        long view = target.sharedDepthView(depthKey);
        int[] extent = target.sharedDepthExtent(depthKey);
        int layout = target.sharedDepthLayout(depthKey);
        if (image == 0L || view == 0L || extent == null
                || layout == org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED) {
            if (this.fboPublishRefusalLogs < 16) {
                this.fboPublishRefusalLogs++;
                System.out.println("[Facet] FACET_FBO_PUBLISH_REFUSED name=" + glTextureName
                        + " reason=" + facet$depthPublishRefusalReason(image, view, extent, layout)
                        + " identity=0x" + Long.toHexString(identity)
                        + " key=0x" + Long.toHexString(depthKey)
                        + " image=0x" + Long.toHexString(image) + " view=0x" + Long.toHexString(view)
                        + " extent=" + (extent == null ? "none" : extent[0] + "x" + extent[1])
                        + " layout=" + layout);
            }
            return false;
        }
        int levelWidth = VulkanTextureRegistry.captureStore().textureLevelParameter(
                glTextureName, 0, 0x1000);
        int levelHeight = VulkanTextureRegistry.captureStore().textureLevelParameter(
                glTextureName, 0, 0x1001);
        if ((levelWidth > 0 && levelWidth != extent[0]) || (levelHeight > 0 && levelHeight != extent[1])) {
            // The colour publication's size rule, for the same reason: a reused GL name must not be taken for a
            // deleted framebuffer's depth attachment.
            if (this.fboPublishRefusalLogs < 16) {
                this.fboPublishRefusalLogs++;
                System.out.println("[Facet] FACET_FBO_PUBLISH_REFUSED name=" + glTextureName
                        + " reason=depth-size identity=0x" + Long.toHexString(identity)
                        + " store=" + extent[0] + "x" + extent[1]
                        + " level0=" + levelWidth + "x" + levelHeight);
            }
            return false;
        }
        this.host.owner.facet$publishFrameDepthTexture(glTextureName, image, view, extent[0], extent[1],
                layout, depthKey);
        if (this.host.publishedTextures.published(glTextureName) == null) {
            return false;
        }
        if (this.fboDepthPublishLogs < 8) {
            this.fboDepthPublishLogs++;
            System.out.println("[Facet] FACET_FBO_DEPTH_PUBLISHED name=" + glTextureName
                    + " identity=0x" + Long.toHexString(identity) + " key=0x" + Long.toHexString(depthKey)
                    + " image=0x" + Long.toHexString(image) + " size=" + extent[0] + "x" + extent[1]
                    + " layout=" + layout);
        }
        return true;
    }

    /**
     * Publishes one extra colour slot of a multi-target framebuffer: the slot's GL texture name over the chain
     * pair's image at that slot, the same publication {@link #facet$publishFramebufferColorTexture} makes for
     * slot 0. The chain pair is the only route with slots, and the tuple was ensured by the window that draws
     * into it, so a missing image here is a refusal - ensuring a guessed count at a sampling site would build
     * images no window sized.
     *
     * @return whether the name resolves to an image now
     */
    boolean facet$publishFramebufferColorTextureAt(int glTextureName, long identity, int slot,
            int width, int height) {
        GllessFrameTarget offTarget = host.offTargetTarget();
        String slotRefusal = facet$slotPublishRefusalReason(offTarget != null, slot);
        if (slotRefusal != null) {
            this.host.slotPublishRefusals++;
            if (this.fboPublishRefusalLogs < 16) {
                this.fboPublishRefusalLogs++;
                System.out.println("[Facet] FACET_FBO_PUBLISH_REFUSED name=" + glTextureName
                        + " reason=" + slotRefusal + " identity=0x" + Long.toHexString(identity)
                        + " slot=" + slot);
            }
            return false;
        }
        long image = offTarget.chainPairColorImageAt(identity, slot);
        long view = offTarget.chainPairColorViewAt(identity, slot);
        if (image != 0L && view != 0L && this.host.frame.commandBuffer != null && !this.host.frame.commandState.inRenderPass()) {
            // Registered (allocated) but possibly never written: the pair declares GENERAL, so an UNDEFINED slot
            // sampled by a later pass (shadowcolor1) trips VUID-vkCmdDraw-None-09600.
            offTarget.initializeExtraColorIfUndefined(identity, slot, this.host.frame.commandBuffer);
        } else if (image != 0L && view != 0L) {
            // No recording seat here (mid-pass, or no command buffer yet): the in-buffer initialization above
            // cannot run, but a slot a pair recreation left UNDEFINED trips the same VUID when the publication
            // below hands it to a sampler - the bootstrap completes in its own submission instead, and is a
            // no-op for a slot that was already transitioned.
            offTarget.initializeChainPairColorForSampling(identity, slot);
        }
        if ((image == 0L || view == 0L) && this.host.frame.commandBuffer != null && !this.host.frame.commandState.inRenderPass()) {
            int allocWidth = width > 0 ? width
                    : VulkanTextureRegistry.captureStore().textureLevelParameter(glTextureName, 0, 0x1000);
            int allocHeight = height > 0 ? height
                    : VulkanTextureRegistry.captureStore().textureLevelParameter(glTextureName, 0, 0x1001);
            if (offTarget.ensureAndInitializeExtraColor(identity, slot, allocWidth, allocHeight, this.host.frame.commandBuffer)) {
                image = offTarget.chainPairColorImageAt(identity, slot);
                view = offTarget.chainPairColorViewAt(identity, slot);
            }
        }
        if (image == 0L || view == 0L) {
            if (this.fboPublishRefusalLogs < 16) {
                this.fboPublishRefusalLogs++;
                System.out.println("[Facet] FACET_FBO_PUBLISH_REFUSED name=" + glTextureName
                        + " reason=slot-image-zero identity=0x" + Long.toHexString(identity) + " slot=" + slot
                        + " image=0x" + Long.toHexString(image) + " view=0x" + Long.toHexString(view));
            }
            return false;
        }
        int publishWidth = width > 0 ? width : this.host.targetWidth;
        int publishHeight = height > 0 ? height : this.host.targetHeight;
        this.host.owner.facet$publishFrameTexture(glTextureName, image, view, publishWidth, publishHeight);
        this.host.publishedTextures.noteColorTexturePublished();
        if (this.framebufferColorTextureLogs < 8) {
            this.framebufferColorTextureLogs++;
            System.out.println("[Facet] FACET_FBO_TEXTURE_PUBLISHED name=" + glTextureName
                    + " identity=0x" + Long.toHexString(identity) + " route=chain-pair slot=" + slot
                    + " image=0x" + Long.toHexString(image) + " size=" + publishWidth + "x" + publishHeight);
        }
        return true;
    }

    public void bindFramebuffer(long targetIdentity, boolean isMain) {
        this.host.framebufferIdentityIsMain.put(targetIdentity, isMain);
        // The stub classifies a clear by this decision, not by the raw GL name: the game's main render target is not
        // necessarily the default framebuffer, so name-based classification dropped the frame's own clears.
        FramebufferBindings.current().noteDrawIsMain(isMain);
        // First, while the fields below still describe the framebuffer that is bound: the game clears a framebuffer
        // between binding it and binding the next one, so this is the only moment a glClear can be attributed to the
        // image it names. See facet$latchGameClearAtTargetChange for what the two routes mean.
        if (this.bindDebugLines < 40 && !isMain && this.host.immediateExecutionCounters()[4] > 0
                && targetIdentity != this.host.targetRegistry.mainIdentity()) {
            this.bindDebugLines++;
            System.out.println("[Facet] FACET_BIND_ENTRY target=0x" + Long.toHexString(targetIdentity)
                    + " current=0x" + Long.toHexString(this.host.targetRegistry.currentIdentity())
                    + " pending=" + this.host.immediateExecutionCounters()[4]
                    + " currentUsed=" + this.host.currentGroupUsed
                    + " currentTarget=0x" + Long.toHexString(this.host.currentGroupTarget)
                    + " queued=" + this.host.immediateGroups.size()
                    + " recorded=" + this.host.frame.recordedImmediateGroups.size()
                    + " retired=" + this.host.frame.retiredImmediateGroups.size()
                    + Lane2ImmediateRecorder.callers(Thread.currentThread().getStackTrace()));
        }
        host.facet$latchGameClearAtTargetChange();
        if (this.bindDebugLines < 20 && !isMain && this.host.immediateExecutionCounters()[4] > 0) {
            this.bindDebugLines++;
            System.out.println("[Facet] FACET_BIND_PENDING target=0x" + Long.toHexString(targetIdentity)
                    + " current=0x" + Long.toHexString(this.host.targetRegistry.currentIdentity())
                    + " pending=" + this.host.immediateExecutionCounters()[4]
                    + " currentUsed=" + this.host.currentGroupUsed
                    + " currentTarget=0x" + Long.toHexString(this.host.currentGroupTarget)
                    + " queued=" + this.host.immediateGroups.size()
                    + Lane2ImmediateRecorder.callers(Thread.currentThread().getStackTrace()));
        }
        if (!this.host.immediateWindowBusy && targetIdentity != this.host.targetRegistry.currentIdentity() && !this.host.targetRegistry.replacementInProgress()) {
            // Framebuffer.bind HEAD: the OLD framebuffer is still bound, so complete its accepted draws before switching.
            host.facet$noteFlushSite(6);
            this.host.pendingFlushEntryKind = this.host.flushEntryHint
                    == org.soutalab.facet.vulkan.CrashBreadcrumbs.FLUSH_ENTRY_RAW_REGISTER
                    ? org.soutalab.facet.vulkan.CrashBreadcrumbs.FLUSH_ENTRY_RAW_REGISTER
                    : org.soutalab.facet.vulkan.CrashBreadcrumbs.FLUSH_ENTRY_VANILLA_BIND;
            boolean previousLeavingMainToDefault = this.host.pendingGlDrawLeavingMainToDefault;
            this.host.pendingGlDrawLeavingMainToDefault = targetIdentity == 0L && this.host.targetRegistry.currentIsMain();
            try {
                host.facet$flushPendingForGlDrawCause(this.host.flushEntryHint
                        == org.soutalab.facet.vulkan.CrashBreadcrumbs.FLUSH_ENTRY_RAW_REGISTER
                        ? GlDrawWindowCensus.CAUSE_BIND_FRAMEBUFFER_RAW
                        : isMain ? GlDrawWindowCensus.CAUSE_BIND_FRAMEBUFFER_MAIN
                                : GlDrawWindowCensus.CAUSE_BIND_FRAMEBUFFER_TARGET);
            } finally {
                this.host.pendingGlDrawLeavingMainToDefault = previousLeavingMainToDefault;
            }
        }
        if (targetIdentity != this.host.targetRegistry.currentIdentity() && this.host.currentImmediateMesh != null) {
            // A pass change is an ordering boundary: whatever is pending belongs to the pass that is ending, so it is closed
            // here and drawn before the new pass's work rather than merged with it.
            host.closeCurrentImmediateGroup();
            this.host.immediateStatistics.notePassBoundaryFlushes();
        }
        this.host.targetRegistry.noteBind(targetIdentity, isMain,
                GllessFrameTarget.routeLabelForBinding(targetIdentity, isMain));
        if (isMain) {
            int mainName = host.framebufferColorTextureName(targetIdentity);
            if (mainName != 0) {
                this.host.mainFramebufferColorNames.add(mainName);
            }
            // The main pass flushes with no target filter, so it has to know which identity "main" means: without this it drew
            // every pending group, including the ones offered for another framebuffer, which is why the off-target pass found
            // an empty queue every time (246 offered, 0 at pass time).
            this.host.targetRegistry.noteMainIdentity(targetIdentity);
        }
        // One line per distinct identity the game ever binds, bounded: this is the census that says whether any
        // framebuffer other than the default one (identity 0, reported by the unbind) and the game's own main one was
        // ever bound in this run. The chain pair is fed by exactly those identities - the entity outline's target is
        // the measured one - so a run whose census has only 0 and main cannot exercise that route, and the report has
        // to say that instead of leaving a zero counter to be read as "no draws arrived".
        // The route column is the one the backend actually takes, not the pair an identity would take if it were
        // off-target: the main framebuffer's identity is non-zero, so the old "pair=" column read
        // "main=true pair=chain-pair" - a label that named an image no main-identity draw goes to. The rule and this
        // separation live in GllessFrameTarget.routeLabelForBinding.
        // BH-14: the census is fed here because this is the one place the routing rule is applied to a live bind.
        if (Lane2ImmediateRecorder.TARGET_CENSUS_ENABLED) {
            org.soutalab.facet.vulkan.GllessFrameTarget.noteIdentityForCensus(targetIdentity, isMain);
            if (this.framebufferBindCensus.size() < 12 && this.framebufferBindCensus.add(Long.valueOf(targetIdentity))) {
                this.host.reports.record("framebuffer bind: identity=0x" + Long.toHexString(targetIdentity) + " main=" + isMain
                        + " route=" + GllessFrameTarget.routeLabelForBinding(targetIdentity, isMain)
                        + " pair=" + Lane2ImmediateRecorder.pairOfOffTargetIdentity(targetIdentity)
                        + " (distinct identities so far " + this.framebufferBindCensus.size() + ")");
            }
        }
    }

    /** Binds a target on behalf of {@code facet$registerRawFramebuffer}, marking the flush it may open. */
    void facet$bindFromRawRegister(long identity, boolean isMain) {
        int previous = this.host.flushEntryHint;
        this.host.flushEntryHint = org.soutalab.facet.vulkan.CrashBreadcrumbs.FLUSH_ENTRY_RAW_REGISTER;
        try {
            bindFramebuffer(identity, isMain);
        } finally {
            this.host.flushEntryHint = previous;
        }
    }

    /**
     * {@return whether the terrain pass about to be recorded draws into the bound framebuffer's chain pair instead of
     * the frame image} (item 332).
     * <p>
     * The rule is "the pair renders into the depth image the framebuffer's depth texture owns", and nothing wider: the
     * pass is routed only when the image it would write is the image a depth copy or a sampler is going to read. That
     * is what separates this from {@link #TERRAIN_TO_BOUND_TARGET}, which routes on "a non-main framebuffer is bound and
     * a pair exists at the window's extent" and was measured for GTCEu's bloom only.
     * <p>
     * Package-private and static so the table is pinned without a device. The arguments are the facts the caller
     * already has in hand (switch, current target, pair, depth texture) and nothing else - no lookups happen here, so
     * the decision cannot race a registry mutation between two of its own conditions. {@code false} is the answer for
     * every state but the measured one, which is also the second half of "the main path is unchanged": off is off at
     * the switch, and on is still off for main, the main depth texture, identity 0, a pair-less identity, a
     * non-shared depth, an extent mismatch and a pair with three or more colour targets.
     */
    static boolean facet$routeTerrainToDepthTarget(boolean enabled, boolean currentIsMain, boolean depthIsMainDepth,
            long identity, boolean pairExists, int pairWidth, int pairHeight, int depthWidth, int depthHeight,
            boolean depthShared, int pairColorCount) {
        return facet$depthTargetRefusal(enabled, currentIsMain, depthIsMainDepth, identity, pairExists, pairWidth,
                pairHeight, depthWidth, depthHeight, depthShared, pairColorCount) == null;
    }

    /**
     * {@return why {@link #facet$routeTerrainToDepthTarget} answered false, or null when it answered true}.
     * <p>
     * The one place the conditions live, so the predicate and the census line that explains a refusal cannot disagree
     * about which condition failed. The conditions, in the order they are asked:
     * <ol>
     *   <li>{@code enabled} - the lab switch; off in the default build by design (see {@link #TERRAIN_TO_DEPTH_TARGET}).</li>
     *   <li>{@code !currentIsMain} - a main-target pass belongs to the frame image and to no pair.</li>
     *   <li>{@code !depthIsMainDepth} - the depth texture is not the game framebuffer's own. A deferred pipeline
     *       attaches the main depth texture to every one of its gbuffer framebuffers, so those framebuffers present
     *       exactly the routed shape (a pair, a shared depth, matching extents) at the window's size; without this
     *       condition the main scene's terrain is what gets routed, and the presented frame loses it (item 408,
     *       defect 1: leg 20 routed twelve main passes and presented went one colour). {@code currentIsMain} cannot
     *       catch them: under a deferred pipeline the main scene itself arrives under raw framebuffer identities.</li>
     *   <li>{@code identity != 0} - GL name 0 is the window; its draws already land in the frame image.</li>
     *   <li>{@code pairExists} - the pair is item 333's registration's work; without one the pass stays on the frame.</li>
     *   <li>{@code pairColorCount} is 1 or 2 - the frame pass attaches the pair's colour slot 0 and its depth, which
     *       is all a terrain program writes. Two is the measured main case, not an extension: the framebuffer bound
     *       while a shadow pass draws is the shadow program's, whose pair holds two colour images (the design
     *       review's condition 7 assumed one, and leg 20's silence followed from that - item 408, defect 2's second
     *       blocker). The second image is left unwritten, exactly as a GL program with one output leaves draw
     *       buffer 1 alone. Three or more has no measured case and stays a named refusal, not a silent fallback
     *       ({@code ModProgramMrtRefusalTest} is the neighbouring rule).</li>
     *   <li>{@code depthShared} - the pair must be rendering into the shared depth image for the depth texture: that
     *       image is the GL-framebuffer's depth storage, and it is the whole point of the route.</li>
     *   <li>{@code pair extent == depth extent} - a Vulkan framebuffer's attachments share one extent, which is the
     *       same invariant {@code ensureChainPairSharedDepth} borrows under.</li>
     * </ol>
     * The extents compared are the <b>pair's</b> and the depth texture's, never the window's: the shadow pair is
     * 2048x2048 while the window is not, and that difference is the reason the older route cannot reach it.
     */
    static String facet$depthTargetRefusal(boolean enabled, boolean currentIsMain, boolean depthIsMainDepth,
            long identity, boolean pairExists, int pairWidth, int pairHeight, int depthWidth, int depthHeight,
            boolean depthShared, int pairColorCount) {
        if (!enabled) {
            return "disabled";
        }
        if (currentIsMain) {
            return "main";
        }
        if (depthIsMainDepth) {
            return "main-depth";
        }
        if (identity == 0L) {
            return "window";
        }
        if (!pairExists) {
            return "no-pair";
        }
        if (pairColorCount != 1 && pairColorCount != 2) {
            return "mrt";
        }
        if (!depthShared) {
            return "not-shared";
        }
        if (depthWidth <= 0 || depthHeight <= 0 || pairWidth != depthWidth || pairHeight != depthHeight) {
            return "extent";
        }
        return null;
    }

    /**
     * Decides, records and reports the terrain pass' routed attachment (item 332).
     * <p>
     * Returns null when the pass draws into the frame image, which is every pass of the default build (the switch is
     * the first thing asked). Otherwise the pass attaches the bound framebuffer's chain pair, and this method has
     * already recorded everything that has to happen outside the pass: the clear the game asked for (once per frame
     * per identity, with the shared depth's own once-per-frame guard) and the pair's acquire. The begin, the draws and
     * the hand-back stay with the caller, which is where the pass' own extent lives.
     *
     * @return {@code {framebuffer, identity, depthKey, width, height, depthTexture}} for the routed pass, null to draw
     *         into the frame
     */
    long[] facet$routeTerrainPassToDepthTarget(String passName, long renderPass) {
        if (!Lane2ImmediateRecorder.TERRAIN_TO_DEPTH_TARGET) {
            // The default build reaches nothing below this line: no lookup, no barrier, no census.
            return null;
        }
        GllessFrameTarget owner = host.offTargetTarget();
        long identity = this.host.targetRegistry.currentIdentity();
        int[] depthRecord = host.facet$depthTextureForTarget(identity);
        long depthKey = depthRecord == null ? 0L
                : RenderTargetRegistry.rawColorTextureIdentity(depthRecord[0]);
        long[] pairExtent = owner == null ? null : owner.chainPairExtent(identity);
        boolean pairExists = pairExtent != null;
        int pairWidth = pairExists ? (int) pairExtent[0] : 0;
        int pairHeight = pairExists ? (int) pairExtent[1] : 0;
        int depthWidth = depthRecord == null ? 0 : depthRecord[1];
        int depthHeight = depthRecord == null ? 0 : depthRecord[2];
        boolean shared = owner != null && depthKey != 0L && owner.chainPairUsesSharedDepth(identity, depthKey);
        int colors = owner == null ? 0 : owner.chainPairColorCount(identity);
        // The main-depth fact (item 419, defect 1 of item 408): the depth texture the game framebuffer itself owns.
        // FramebufferMixin reports the framebuffer object's own depth field on every bind, and where that field
        // holds a name it is the fact - but it does not always hold one: a pipeline that attaches its own depth
        // texture at GL level never writes the Java field (measured on the Demonica fixture, 2026-11-20: the field
        // read -1 for the whole run while the pipeline's depth texture was the name every gbuffer record carried,
        // so the comparison below could never answer true). For that case the name is read from the publication
        // record for the game framebuffer's own identity instead - the same record layer that answered for the
        // candidate above, so both sides of the comparison live in one naming system. The stub layer of
        // facet$depthTextureForTarget is not used for this: at judgment time it answers for the target bound
        // now, which is the candidate itself. A deferred pipeline attaches the main depth texture to all of its
        // gbuffer framebuffers, which is what made them indistinguishable from the shadow family by shape alone.
        // The game's own publication record can still be empty, on a stack that publishes depths for raw
        // framebuffers only (measured on the same fixture: resolved stayed 0 while the gbuffer records carried
        // the depth). The resolution then asks the two name-keyed records about the game framebuffer itself:
        // the publication for its raw identity ({@code 1<<40 | name}), and the stub's attachment record for its
        // GL name. Both name this framebuffer's own depth attachment - the same fact the field was meant to
        // carry, read from the records that actually hold it.
        int notedDepth = this.host.gameFramebufferDepthTexture;
        int gameRecordDepth = this.host.gameFramebufferIdentity == 0L
                || this.host.gameFramebufferIdentity == Long.MIN_VALUE ? 0
                : this.host.publishedTextures.depthTexture(this.host.gameFramebufferIdentity);
        int gameRawDepth = 0;
        int gameStubDepth = 0;
        if (this.host.gameFramebufferObjectName > 0) {
            gameRawDepth = this.host.publishedTextures.depthTexture(
                    RenderTargetRegistry.rawFramebufferIdentity(this.host.gameFramebufferObjectName));
            gameStubDepth = FramebufferAttachmentTable.current().depthTexture(this.host.gameFramebufferObjectName);
        }
        int mainDepthTexture = notedDepth > 0 ? notedDepth
                : gameRecordDepth > 0 ? gameRecordDepth
                : gameRawDepth > 0 ? gameRawDepth
                : gameStubDepth;
        boolean depthIsMainDepth = depthRecord != null && mainDepthTexture > 0
                && depthRecord[0] == mainDepthTexture;
        String refusal = facet$depthTargetRefusal(Lane2ImmediateRecorder.TERRAIN_TO_DEPTH_TARGET, this.host.targetRegistry.currentIsMain(),
                depthIsMainDepth, identity, pairExists, pairWidth, pairHeight, depthWidth, depthHeight, shared,
                colors);
        // Item 419, defect 1: the other half of the pair. The refusal census names the outcome but neither of
        // the two values compared, so a main-depth candidate that routes anyway leaves no trace of why. Print
        // the pair - the candidate's recorded depth texture against the noted game depth - with the judging
        // instance and the verdict: the first candidates, and any candidate judged after the noted value moved
        // (adoption and resizes move it mid-run), bounded overall.
        if (depthRecord != null) {
            boolean notedMoved = this.host.gameFramebufferDepthTexture != this.depthJudgeLastNoted;
            if ((this.depthJudgeLogs < 64 || notedMoved) && this.depthJudgeLogs < 128) {
                this.depthJudgeLogs++;
                this.depthJudgeLastNoted = this.host.gameFramebufferDepthTexture;
                System.out.println("[Facet] FACET_DEPTH_JUDGE backend=0x"
                        + Integer.toHexString(System.identityHashCode(this))
                        + " pass=" + passName + " identity=0x" + Long.toHexString(identity)
                        + " record0=" + depthRecord[0] + " via=" + depthRecord[3]
                        + " noted=" + this.host.gameFramebufferDepthTexture
                        + " resolved=" + mainDepthTexture
                        + " grec=" + gameRecordDepth + " gname=" + this.host.gameFramebufferObjectName
                        + " graw=" + gameRawDepth + " gstub=" + gameStubDepth
                        + " mainDepth=" + depthIsMainDepth
                        + " refusal=" + (refusal == null ? "route" : refusal)
                        + " frame=" + this.host.frame.frameId);
            }
        }
        if (refusal != null) {
            // Named, not silent: "the pass stayed on the frame image" and "the pair had no room for it" look the same
            // in every other line this run prints.
            if (this.terrainDepthTargetRefusalLogs < 12) {
                this.terrainDepthTargetRefusalLogs++;
                System.out.println("[Facet] FACET_TERRAIN_DEPTH_TARGET_REFUSED reason=" + refusal
                        + " pass=" + passName + " identity=0x" + Long.toHexString(identity)
                        + " pair=" + pairWidth + "x" + pairHeight + " depth=" + depthWidth + "x" + depthHeight
                        + " depthTexture=" + (depthRecord == null ? 0 : depthRecord[0])
                        + " colors=" + colors + " frame=" + this.host.frame.frameId);
            }
            return null;
        }
        long pairFramebuffer;
        try {
            pairFramebuffer = host.ensureChainPairFramebuffer(renderPass);
        } catch (RuntimeException error) {
            // R9 of the design review: a pair whose views are gone (retired by a depth-texture reallocation between the
            // decision and here) makes the framebuffer cache refuse - a null attachment is a validation error and a
            // driver crash. The pass stays on the frame image and the reason is counted.
            if (this.terrainDepthTargetRefusalLogs < 12) {
                this.terrainDepthTargetRefusalLogs++;
                System.out.println("[Facet] FACET_TERRAIN_DEPTH_TARGET_REFUSED reason=no-framebuffer pass=" + passName
                        + " identity=0x" + Long.toHexString(identity) + " error=" + Lane2ImmediateRecorder.describe(error));
            }
            return null;
        }
        if (pairFramebuffer == 0L) {
            if (this.terrainDepthTargetRefusalLogs < 12) {
                this.terrainDepthTargetRefusalLogs++;
                System.out.println("[Facet] FACET_TERRAIN_DEPTH_TARGET_REFUSED reason=no-framebuffer pass=" + passName
                        + " identity=0x" + Long.toHexString(identity) + " frame=" + this.host.frame.frameId);
            }
            return null;
        }
        if (this.terrainDepthTargetLogs < 12) {
            this.terrainDepthTargetLogs++;
            System.out.println("[Facet] FACET_TERRAIN_DEPTH_TARGET pass=" + passName + " identity=0x"
                    + Long.toHexString(identity) + " extent=" + pairWidth + "x" + pairHeight
                    + " depthTexture=" + depthRecord[0]
                    + " via=" + (depthRecord[3] == 0 ? "record" : "stub-bound-" + depthRecord[3])
                    + " shared=true colors=" + colors + " frame=" + this.host.frame.frameId);
        }
        host.facet$consumeRoutedTargetClear(owner, identity, depthKey);
        owner.recordChainPairAttachAcquire(identity, depthKey, this.host.frame.commandBuffer);
        return new long[] {pairFramebuffer, identity, depthKey, pairWidth, pairHeight, depthRecord[0]};
    }

    /** Bounded stack trace for binds that arrive with pending off-target work. */
    int bindDebugLines;

    static int facet$leadingColorAttachmentCount(int[] attachments) {
        if (attachments == null || attachments.length == 0 || attachments[0] == 0) {
            return 0;
        }
        int count = 1;
        while (count < attachments.length && attachments[count] != 0) {
            count++;
        }
        return count;
    }
}
