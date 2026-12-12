package org.soutalab.facet.vulkan;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.soutalab.facet.vulkan.RenderTargetRegistry.TargetFormatClass;

/** Tracks raw GL framebuffer names separately from the lifetime of their texture-backed images. */
final class RawFramebufferRegistration {
    private record Allocation(int width, int height, int depthWidth, int depthHeight,
                              TargetFormatClass format, int attachments, int color, int depth) {}
    private record Entry(long identity, Allocation allocation) {}
    private final Int2ObjectOpenHashMap<Entry> registrations = new Int2ObjectOpenHashMap<>();
    private int rawDepthRegisterLogs;
    private int rawBindGameLogs;
    private int rawBindRegisterLogs;
    private int rawAttachRelatchLogs;
    private long rawAttachRelatches;

    void forget(int framebuffer) {
        registrations.remove(framebuffer);
    }

    long previousIdentity(int framebuffer) {
        Entry entry = registrations.get(framebuffer);
        // A bind before the first attach uses the framebuffer name alone.
        return entry == null ? RenderTargetRegistry.rawTargetIdentity(framebuffer, 0, 0) : entry.identity;
    }

    /** Even an unallocated attachment changes the identity followed by the next attach. */
    void noteIdentity(int name, long identity) {
        Entry previous = registrations.get(name);
        if (previous == null || previous.identity != identity) {
            registrations.put(name, new Entry(identity, null));
        }
    }

    private static boolean validExtent(int[] extent) {
        return extent != null && extent.length >= 2 && extent[0] > 0 && extent[1] > 0;
    }

    boolean needsAllocation(int name, long identity, int[] size, int[] depthSize,
                            TargetFormatClass format, int attachments, int color, int depth) {
        Entry entry = registrations.get(name);
        if (entry == null || entry.identity != identity || entry.allocation == null) return true;
        Allocation old = entry.allocation;
        return old.width != size[0] || old.height != size[1]
                || old.depthWidth != (validExtent(depthSize) ? depthSize[0] : 0)
                || old.depthHeight != (validExtent(depthSize) ? depthSize[1] : 0)
                || old.format != format || old.attachments != attachments
                || old.color != color || old.depth != depth;
    }

    void remember(int name, long identity, int[] size, int[] depthSize,
                  TargetFormatClass format, int attachments, int color, int depth) {
        registrations.put(name, new Entry(identity, new Allocation(size[0], size[1],
                validExtent(depthSize) ? depthSize[0] : 0, validExtent(depthSize) ? depthSize[1] : 0,
                format, attachments, color, depth)));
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
     * current target follows it (the re-latch, {@link Lane2ImmediateRecorder#facet$attachRelatchApplies}). Without it the draws land in
     * the previous attachment's pair while the new texture's samples resolve to its own - the seat of issue #440
     * (Xaero's atlas framebuffer binds first, then swaps its colour texture, then draws).
     */
    void register(Lane2ImmediateRecorder recorder, int framebuffer, boolean selectTarget) {
        if (framebuffer < 0 || recorder.frame.gpuStalled || recorder.context.facet$isDeviceLost()) return;
        if (framebuffer == 0) {
            if (selectTarget) recorder.facet$bindFromRawRegister(0L, false);
            return;
        }
        long previousIdentity = previousIdentity(framebuffer);
        int color = FramebufferAttachmentTable.current().colorTexture(framebuffer);
        if (color != 0) {
            long game = recorder.facet$gameIdentityForRawColorTexture(color);
            if (game != Long.MIN_VALUE) {
                // A raw bind of the game framebuffer draws into the main target: report the game identity, not a
                // raw one (the hint's report made the same call; this is its alias branch, relocated).
                if (selectTarget) recorder.facet$bindFromRawRegister(game, true);
                if (Lane2ImmediateRecorder.facet$attachRelatchApplies(selectTarget, previousIdentity, game,
                        recorder.targetRegistry.currentIdentity())) {
                    recorder.facet$bindFromRawRegister(game, true);
                    noteRawAttachRelatch(framebuffer, previousIdentity, game);
                }
                noteIdentity(framebuffer, game);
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
            recorder.facet$bindFromRawRegister(identity, false);
            // The latch has its own bounded line, separate from the tuple-gated depth-register print: leg 16
            // (item 333) carried the shadow copy on attach registration alone while its bind census showed no
            // raw identity ever becoming current, and whether a bind-side registration latched at all could not
            // be separated from the print bounds. This line answers that question directly.
            if (this.rawBindRegisterLogs < 32) {
                this.rawBindRegisterLogs++;
                System.out.println("[Facet] FACET_RAW_BIND_REGISTER framebuffer=" + framebuffer
                        + " identity=0x" + Long.toHexString(identity) + " via=bind (identity latched current)");
            }
        }
        if (Lane2ImmediateRecorder.facet$attachRelatchApplies(selectTarget, previousIdentity, identity,
                recorder.targetRegistry.currentIdentity())) {
            // The bound framebuffer's colour attachment was just replaced (issue #440): the bind path's own
            // flush runs first inside bindFramebuffer, so groups accepted under the previous attachment are
            // completed into its pair before the target moves - only draws after the attach follow it.
            recorder.facet$bindFromRawRegister(identity, false);
            noteRawAttachRelatch(framebuffer, previousIdentity, identity);
        }
        if (previousIdentity != identity) noteIdentity(framebuffer, identity);
        int[] colorExtent = color != 0 ? Lane2ImmediateRecorder.textureSize(color) : null;
        int[] depthExtent = depth != 0 ? Lane2ImmediateRecorder.textureSize(depth) : null;
        if (color != 0 && validExtent(colorExtent)) {
            recorder.bindFramebufferColorTexture(identity, color, colorExtent[0], colorExtent[1]);
        }
        // Reported on every registration, not only when filled, as the hint's report did: a framebuffer that
        // detached an attachment clears the record it no longer has (a zero depth name clears the depth record).
        // For a shared (color, depth) canonical G-buffer/shadow target, never shrink the extra colour slot tuple
        // when a fewer-target FBO (e.g. gbuffers_skybasic or gbuffers_hand) binds the same (colortex0, depthtex0).
        int[] rawColorAttachments = new int[FramebufferAttachmentTable.COLOR_SLOTS];
        FramebufferAttachmentTable.current().colorAttachments(framebuffer, rawColorAttachments);
        if (!sharedColorDepth
                || Lane2ImmediateRecorder.facet$leadingColorAttachmentCount(rawColorAttachments)
                        >= recorder.publishedTextures.colorAttachmentCount(identity)) {
            recorder.bindFramebufferColorAttachments(identity, rawColorAttachments);
        }
        recorder.bindFramebufferDepthTexture(identity, depth);
        // The pair and the shared-depth borrow, done here rather than at the next window: a window only engages
        // them for an identity that is already current, and the shadow pass's draws happen in the frame between
        // this bind and the copy — if the pair is not borrowed by then, the copy has nothing to serve.
        int colorCount = Math.max(1, recorder.publishedTextures.colorAttachmentCount(identity));
        // The pair's format class is resolved here, once (QUEUE 404, S3): this registration is the single
        // junction every raw framebuffer passes, and the window path follows the pair's class from here on
        // rather than re-reading the request (rule R5).
        TargetFormatCensus.Resolution formatResolution = recorder.facet$resolvePairFormat(identity, color, colorCount);
        TargetFormatClass pairClass = formatResolution.chosen();
        GllessFrameTarget target = recorder.offTargetTarget();
        if (sharedColorDepth && target != null && target.chainPairExists(identity)) {
            pairClass = VulkanColorFormat.widest(target.chainPairFormatClass(identity), pairClass);
            colorCount = Math.max(colorCount, target.chainPairColorCount(identity));
        }
        if (target != null && color != 0 && validExtent(colorExtent)
                && (!target.chainPairExists(identity) || needsAllocation(framebuffer, identity,
                        colorExtent, depthExtent, pairClass, colorCount, color, depth))) {
            target.ensureChainPairColors(identity, colorCount, colorExtent[0], colorExtent[1], pairClass);
            recorder.facet$noteFormatCensus(identity, formatResolution, pairClass);
            boolean shared = false;
            if (depth != 0 && validExtent(depthExtent)) {
                shared = target.ensureChainPairSharedDepth(identity,
                        RenderTargetRegistry.rawColorTextureIdentity(depth), depthExtent[0], depthExtent[1]);
            }
            remember(framebuffer, identity, colorExtent, depthExtent, pairClass, colorCount, color, depth);
            if (this.rawDepthRegisterLogs < 8) {
                this.rawDepthRegisterLogs++;
                System.out.println("[Facet] FACET_RAW_DEPTH_REGISTER framebuffer=" + framebuffer
                        + " identity=0x" + Long.toHexString(identity) + " colorTexture=" + color
                        + " depthTexture=" + depth + " via=" + (selectTarget ? "bind" : "attach")
                        + " size=" + colorExtent[0] + "x" + colorExtent[1]
                        + " shared=" + shared + " sharedDepths=" + target.sharedDepthCount());
            }
        }
        // Publish the colour name over the pair image at registration, not only when a
        // sampling group happens to ask: VoxelMap's composite quad never reached the
        // sampling-side publication (measured 2026-12-11, item 19 - the name held no
        // mirror and no published image, and the minimap sampled black), while the
        // registration junction is where the name-to-pair association is made. The
        // publish is idempotent over the same image.
        if (color != 0 && validExtent(colorExtent)) {
            recorder.facet$publishFramebufferColorTexture(color, identity,
                    new long[] {color, colorExtent[0], colorExtent[1]});
        }
    }
}
