package org.soutalab.facet.vulkan;

import org.lwjgl.system.MemoryStack;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.vulkan.pack.ShaderPackRuntime;
import org.soutalab.facet.vulkan.pack.PackCaptureRing;
import static org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
import static org.lwjgl.vulkan.VK10.vkEndCommandBuffer;
import org.soutalab.facet.vulkan.lane2.Lane2ImmediateState;
import it.unimi.dsi.fastutil.objects.Object2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import org.soutalab.facet.harness.HarnessConfig;
import org.soutalab.facet.vulkan.DynamicLightService;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.soutalab.facet.vulkan.RenderTargetRegistry.TargetFormatClass;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static org.lwjgl.vulkan.VK10.*;

/**
 * The frame's submit sequence (refactoring plan R7).
 * <p>
 * The slots, their sequences and their retirement rules belong to {@link FrameSubmissionScheduler} since R6; what this
 * class owns is the order those rules are asked in and the single place a frame is handed to the queue. The state it
 * reads and writes stays the renderer's, reached through {@link Host} - a narrow contract rather than a copy, because
 * the frame's command buffer, its target and its counters have exactly one owner and it is not this class.
 * <p>
 * This is the first half of R7: the plan's root and facade come next, and the Host is what they will replace with
 * typed phase contexts.
 */
public final class FrameCoordinator implements org.soutalab.facet.vulkan.pack.PackFrameSink {
    /** Present-acquire wait stages for the deferred/direct submits: one shared constant -
     * the stage array is only ever read (element-wise into the submit info), never mutated,
     * so the per-submit {@code new int[]{...}} (1-3 per frame) is gone (#1822 alloc8). */
    private static final int[] PRESENT_ACQUIRE_WAIT_STAGES = {
            VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT
    };


    final VulkanContext context;
    final BackendDiagnostics reports;
    Lane2ImmediateRecorder funnel;
    PresentSwapchain presentSwapchain;
    VulkanBackendAdapter owner;

    /**
     * Cached factory passed to {@link ShaderPackRuntime#beginNativeFrame} so each frame avoids
     * allocating a capturing lambda closure.
     */
    private final java.util.function.Function<VulkanContext, org.soutalab.facet.core.shader.PackTerrainDriver> terrainDriverFactory =
            ctx -> this.owner.facet$lane1().terrainDriver();

    /**
     * Bound method references cached once so hot per-frame paths do not allocate a fresh lambda closure per call.
     */
    private final java.util.function.BooleanSupplier mainTargetBorrowedProbe = this::mainTargetBorrowed;
    private final java.util.function.Consumer<FullFrameRenderThread.DeferredFramePacket> deferredPacketExecutor =
            this::executeDeferredPacket;
    private java.util.function.DoubleSupplier deferredMainDepthClearConsumer;
    private java.util.function.IntPredicate framebufferColorTexturePublisher;

    /**
     * Frame-begin completed timeline value confirmed by {@link #waitForSlot(int)} (or -1 when unset),
     * shared across bindless release draining and completed-slot polling within the same
     * {@link #beginFrame(boolean)} to avoid redundant {@code vkGetSemaphoreCounterValue} ioctls.
     */
    private long frameConfirmedTimelineValue = -1L;
    private boolean inBeginFramePoll;

    /**
     * The one live coordinator, for the seats that must read the pack window without an
     * instance handle (the frame target's clear application, the Lane 3 sink): the same
     * single-backend fact {@code ShaderPackRuntime.builtInPackActive} is published for.
     * Set by the constructor; the gates below read it null-safely and answer "no window"
     * when no coordinator exists.
     */
    private static volatile FrameCoordinator packWindowAuthority;

    FrameCoordinator(VulkanContext context, BackendDiagnostics reports) {
        this.context = context;
        this.reports = reports;
        packWindowAuthority = this;
    }


    /** The failure injection the submit path honours, as the backend declares it (a property, not a constant). */
    private static int FAIL_SUBMITS_REMAINING = org.soutalab.facet.core.FacetDebugFlags.probeInt("facet.vulkan.failSubmits", 0).intValue();

    public enum VanillaPostOutcome { EXECUTED, REFUSED_CREATION, REFUSED_UNSUPPORTED }

    private VanillaPostExecutor vanillaPost;

    private VulkanContext vanillaPostContext;

    private PublishedFrameTextures vanillaPostPublications;

    private long chainInputFlushFailures;

    private String lastVanillaPostRefusal;


    /** Installs the renderer's existing framebuffer publications. */
    void setVanillaPostPublications(PublishedFrameTextures publications) {
        this.vanillaPostPublications = publications;
    }


    /** Call outside a rendering instance, after the target's pending Lane 2 draws are recorded. */
    public VanillaPostOutcome runVanillaPostChain(java.util.List<VanillaPostPassSpec> specs) {
        // The mixin checks applicability before taking ownership of the group's render call.
        if (!isBundledVanillaPostChain(specs)) {
            this.lastVanillaPostRefusal = "non-vanilla-program";
            Discrim1494PresentProbe.noteK35ChainOutcome(1, "non-vanilla-program");
            return VanillaPostOutcome.REFUSED_UNSUPPORTED;
        }
        this.lastVanillaPostRefusal = null;
        if (this.vanillaPost == null) {
            this.vanillaPost = new VanillaPostExecutor();
        }
        VanillaPostExecutor executor = this.vanillaPost;
        // The frame owner opens the seat before it knows whether a pack will use it.
        if (ShaderPackRuntime.builtInPackActive() && ShaderPackRuntime.nativeFrameOpen()) {
            VanillaPostOutcome refused = executor.refuseUnsupported("pack-frame-open");
            Discrim1494PresentProbe.noteK35ChainOutcome(1, "pack-frame-open");
            return refused;
        }
        VulkanContext context = this.context;
        VulkanCommandBufferState state = this.commandState;
        closeMainCoalescedPassIfOpen();
        if (context == null || context.device() == null || this.gpuStalled
                || this.funnel.frameTarget == null || this.commandBuffer == null
                || state == null || !state.recording() || state.inRenderPass()) {
            VanillaPostOutcome refused = executor.refuseUnsupported(
                    "vanilla post requires a frame recording outside a rendering instance");
            Discrim1494PresentProbe.noteK35ChainOutcome(1, "not-recording");
            return refused;
        }
        if (this.vanillaPostContext == null) {
            this.vanillaPostContext = context;
            context.setVanillaPostTeardown(() -> {
                executor.destroyIdle(context.device());
                this.vanillaPostContext = null;
            });
        }
        VanillaPostOutcome outcome = executor.run(context, this.commandBuffer, this.frameSlot, this.funnel.frameTarget,
                this.funnel.targetRegistry, this.vanillaPostPublications, specs);
        // #1494 K35: the chain's outcome in the census interval, with the
        // executor's refusal reason when it refused.
        Discrim1494PresentProbe.noteK35ChainOutcome(
                outcome == VanillaPostOutcome.EXECUTED ? 0
                        : outcome == VanillaPostOutcome.REFUSED_CREATION ? 2 : 1,
                outcome == VanillaPostOutcome.EXECUTED ? null : executor.lastRefusalReason());
        if (outcome == VanillaPostOutcome.EXECUTED && this.funnel != null) {
            // Each executed pass binds a FullscreenPassPipeline (VIEWPORT/SCISSOR dynamic
            // only) into this frame's unified command buffer and issues its viewport
            // outside the funnel's trackers, mid-frame: the same foreign-bind invalidation
            // as the HUD composite seat (VUID-07841's mechanism). The funnel's own draws
            // resume in this buffer after the chain, so its dedup trackers reset here
            // before they can dedup a re-issue against a stale record.
            this.funnel.facet$resetDynamicStateTrackers();
        }
        return outcome;
    }

    public static boolean isBundledVanillaPostChain(java.util.List<VanillaPostPassSpec> specs) {
        if (specs == null || specs.isEmpty()) return false;
        for (VanillaPostPassSpec spec : specs) {
            if (spec == null || !VanillaPostExecutor.isBundled(spec.program())) return false;
        }
        return true;
    }

    /**
     * #1494 PREREG-K36 instrument: the program-set signature of a chain, one
     * {@code <program>:<bundled|foreign>} entry per pass in pass order, joined by {@code ", "}.
     * This is the dedup key and the printed body of the {@code FACET_CHAIN_PROGRAMS} line the
     * mixin emits once per distinct signature at the non-vanilla-program skip gate, so the
     * foreign program that poisons a group is named in the log instead of only its effect.
     * A null spec or a null program reads as an empty foreign entry, never as bundled.
     */
    public static String chainProgramsSignature(java.util.List<VanillaPostPassSpec> specs) {
        if (specs == null) return "";
        StringBuilder signature = new StringBuilder();
        for (int i = 0; i < specs.size(); i++) {
            if (i > 0) signature.append(", ");
            VanillaPostPassSpec spec = specs.get(i);
            String program = spec == null ? null : spec.program();
            signature.append(program == null ? "" : program).append(':')
                    .append(VanillaPostExecutor.isBundled(program) ? "bundled" : "foreign");
        }
        return signature.toString();
    }


    /**
     * A category-A refusal raised at the mixin boundary itself (ruling section 5.3): the chain is a
     * native target (the group's main is the game's framebuffer and every program is bundled), but
     * the boundary could not describe it natively - a pass that would not collect, or a chain input
     * with no colour texture to supply. The refusal is counted on the executor's census exactly like
     * a preflight refusal inside {@link #runVanillaPostChain}, and the caller still cancels the GL
     * original: on the GL-less path a silent fallback would draw nothing and say nothing.
     */
    public VanillaPostOutcome refuseVanillaPostChain(String reason) {
        if (this.vanillaPost == null) {
            this.vanillaPost = new VanillaPostExecutor();
        }
        this.lastVanillaPostRefusal = null;
        VanillaPostOutcome refused = this.vanillaPost.refuseUnsupported(reason);
        Discrim1494PresentProbe.noteK35ChainOutcome(1, reason);
        return refused;
    }

    public String lastVanillaPostRefusalReason() {
        if (this.lastVanillaPostRefusal != null) return this.lastVanillaPostRefusal;
        return this.vanillaPost == null ? null : this.vanillaPost.lastRefusalReason();
    }

    long vanillaPostRuns() { return this.vanillaPost == null ? 0 : this.vanillaPost.runs(); }

    long vanillaPostPasses() { return this.vanillaPost == null ? 0 : this.vanillaPost.passes(); }

    long postChainCreationFailures() { return this.vanillaPost == null ? 0 : this.vanillaPost.creationFailures(); }

    long postChainUnsupportedRefusals() { return this.vanillaPost == null ? 0 : this.vanillaPost.unsupportedRefusals(); }

    long chainInputFlushFailures() { return this.chainInputFlushFailures; }


    /** The caller must report a pending-input flush exception exactly once. */
    public void noteChainInputFlushFailure() {
        this.chainInputFlushFailures++;
    }


    // -- fixed stage template (plan section 2.2, S3-b seating) ------------------

    /**
     * The frame's static execution template. The generic dynamic frame-graph compiler the
     * plan rejects does not exist here: at the frame head the coordinator picks one of two
     * static templates in O(1), and the frame runs it with no dynamic reconfiguration.
     */
    enum FrameTemplate {
        /** Pack OFF: the V2-2 fixed four stages, zero pack tax. */
        FIXED_FOUR_STAGE,
        /** Pack ON: the isolated D+ executor ({@code PackFrameExecutor}) owns the frame. */
        PACK_EXECUTOR
    }


    /** The fixed stages of the pack-OFF template, in their only order. */
    enum Stage {
        UPLOAD, CULL_LIGHTGRID, MAIN_RENDER, HIZ_BUILD
    }


    /**
     * The O(1) template pick of plan section 2.2, as the Q-B ruling
     * (OPUS-PACK-RUNTIME-RULING-2026-11-29) reseats it: the frame head always picks the
     * fixed four stages. The pack template is no longer picked here - a frame whose pack
     * recording has not happened yet cannot know whether it will succeed, and a head
     * pick would make the template lie on a failed pack frame (nothing drawn at all).
     * Instead the frame is promoted to {@link FrameTemplate#PACK_EXECUTOR} mid-frame by
     * {@link #promoteToPackTemplate(long)}, at the one moment success is a fact: the
     * pack seat recorded the frame and its final stage was not skipped. A mod
     * custom-FBO request does not switch the template either - inside the fixed template
     * it is absorbed by the main stage (same dynamic-rendering target, or an isolated
     * side FBO), so the frame's skeleton does not break; the flag is accepted here so
     * the frame head states the judgement the plan names, and the main stage can read
     * the recorded value.
     */
    static FrameTemplate selectTemplate(boolean modFboRequested) {
        return FrameTemplate.FIXED_FOUR_STAGE;
    }

    private FrameTemplate frameTemplate = FrameTemplate.FIXED_FOUR_STAGE;

    private boolean frameModFboRequested;

    // -- the pack window (Q-B ruling) ------------------------------------------------
    // Open from a successful promotion (the pack seat, at the world pass' head) to the
    // world pass' return. While it is open, the frame side's own world writes to the
    // frame target are suppressed and counted at their seats: clears of the frame
    // target, the Lane 1 own-flow terrain draws and the Lane 2 world draws would
    // otherwise erase or overdraw the final output the pack just recorded into the
    // same images. Lane 3 (direct-GL mods) is the exception the ruling names: its
    // clears of the main target are suppressed like the others, but its draws pass
    // as overlays - the absolute condition that ordinary mods keep working outranks
    // the depth fidelity the overlay loses, and the loss is counted, not hidden.

    /** Whether the pack window is open on this frame. */
    private boolean packWindowOpen;

    /** The frame id the open window belongs to (the promoted frame). */
    private long packWindowFrameId = -1L;

    /** Frames promoted to the pack template (successful pack recordings). */
    private long packTemplateFrames;

    /** Promotions refused (frame id mismatch, or no recording frame buffer). */
    private long packPromotionMismatch;

    /** Frame-target clears suppressed because the pack window was open. */
    private long packWindowSuppressedClear;

    /** Lane 1 own-flow terrain layer draws suppressed by the pack window. */
    private long packWindowSuppressedTerrain;

    /** Lane 2 world batches suppressed (discarded) because the pack window was open. */
    private long packWindowSuppressedLane2;

    /** Lane 3 main-target draws let through as overlays during the pack window. */
    private long packWindowLane3Overlays;

    /**
     * Colour clears of the frame target attempted after a promoted frame's final
     * and suppressed by the gate - a defect signal (the gate fails on any): the
     * clear would have erased the final's output after the window closed, inside
     * the same frame. The gate counts the attempt here and drops the clear, so
     * the counter rising is the defect; the image itself survives.
     */
    private long packPostFinalClears;

    /**
     * Promotes this frame to the pack template and opens the pack window (the
     * {@link org.soutalab.facet.vulkan.pack.PackFrameSink} seat the pack runtime
     * calls after a successful recording whose final stage was not skipped).
     * Promotion is accepted only for the current frame while its frame buffer is
     * recording - the canonical tracker read of Q12-3, not the acceptance flag.
     * A refusal is counted as a promotion mismatch and changes nothing.
     */
    public boolean promoteToPackTemplate(long promotedFrameId) {
        if (promotedFrameId != this.frameId || this.commandState == null
                || !this.commandState.recording()) {
            this.packPromotionMismatch++;
            return false;
        }
        this.frameTemplate = FrameTemplate.PACK_EXECUTOR;
        this.packWindowOpen = true;
        this.packWindowFrameId = promotedFrameId;
        this.packTemplateFrames++;
        return true;
    }

    @Override
    public boolean promote(long promotedFrameId) {
        return promoteToPackTemplate(promotedFrameId);
    }

    /** Closes the pack window if one is open; a no-op otherwise. */
    @Override
    public void closePackWindow() {
        this.packWindowOpen = false;
        // The capture backstop (Sol ruling): the window close runs on every world-pass
        // return and every native-frame exit, so a capture whose return settle never
        // ran - a failed pass, an exception path - is settled here as failed, and its
        // held work is replayed through the fixed path rather than stranded. After a
        // normal settle the session is already gone and this is a no-op.
        if (this.captureSession != null) {
            this.lane2CapturesSettledByBackstop++;
            settleCapture(this.captureSession.frameId(), false);
        }
    }

    /**
     * The pack seat's state read (the closed-attempt census' supply): the seat
     * slot's canonical tracker entry - the same {@code slotCommandStates} the
     * promotion acceptance reads through {@link #commandState} - and this
     * coordinator's current frame id. A slot with no tracker entry reads as not
     * recording: the buffer it would name is not being recorded into either way.
     */
    @Override
    public org.soutalab.facet.vulkan.pack.PackFrameSink.SeatBufferRead seatBufferState(
            long frameId, int frameSlot) {
        VulkanCommandBufferState state = frameSlot >= 0 && frameSlot < this.slotCommandStates.length
                ? this.slotCommandStates[frameSlot] : null;
        return new org.soutalab.facet.vulkan.pack.PackFrameSink.SeatBufferRead(
                state != null && state.recording(), this.frameId);
    }

    boolean canSpliceExternal() {
        if (!this.frameBufferOpen || this.gpuStalled
                || this.commandBuffer == null || this.commandState == null
                || !this.commandState.recording()) {
            return false;
        }
        int slot = this.frameSlot;
        int used = this.slotAuxUsed[slot];
        VkCommandBuffer[] auxRow = this.slotAuxCommandBuffers[slot];
        return used < auxRow.length && auxRow[used] != null;
    }

    @Override
    public VkCommandBuffer spliceExternalPrimary(VkCommandBuffer cachedPrimary) {
        if (cachedPrimary == null || !this.frameBufferOpen || this.gpuStalled
                || this.commandBuffer == null || this.commandState == null
                || !this.commandState.recording()) {
            return null;
        }
        int slot = this.frameSlot;
        int used = this.slotAuxUsed[slot];
        VkCommandBuffer[] auxRow = this.slotAuxCommandBuffers[slot];
        if (used >= auxRow.length || auxRow[used] == null) {
            return null;
        }
        closeMainCoalescedPassIfOpen();
        VkCommandBuffer current = this.commandBuffer;
        VkCommandBuffer next = auxRow[used];
        DirectGlFrameBridge.closeConverterRendering(current);
        long[] waitArray = facet$presentAcquireWait();
        int[] stageArray = waitArray != null ? PRESENT_ACQUIRE_WAIT_STAGES : null;
        try {
            check(vkEndCommandBuffer(current), "vkEndCommandBuffer(splice)");
            // #1494: no layout commit here - this buffer rides the deferred batch as an external
            // entry, and the batch flush commits its recording in batch (queue) order; committing
            // at splice time would overtake entries queued earlier in the batch (see
            // facet$noteSubmissionBookkeeping).
            this.funnel.targetRegistry.commitNamedTargetLayoutRecording(current.address());
            this.context.facet$submitDeferredExternal(current, waitArray, stageArray, null);
            this.context.facet$submitDeferredExternal(cachedPrimary, (long[]) null, null, null);
        } catch (RuntimeException | Error failure) {
            if (waitArray != null) {
                this.funnel.frameTarget.facet$restorePresentAcquireWait();
            }
            throw failure;
        }
        this.slotAuxUsed[slot] = used + 1;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            check(vkResetCommandBuffer(next, 0), "vkResetCommandBuffer(aux)");
            VkCommandBufferBeginInfo begin = VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                    .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
            check(vkBeginCommandBuffer(next, begin), "vkBeginCommandBuffer(aux)");
        }
        // A fresh auxiliary buffer starts with every dynamic state undefined, while the
        // funnel trackers still describe the spliced-out buffer (#2547 follow-up): reset
        // them here, at the buffer switch, so no caller can resume recording into the
        // new buffer deduping against the old buffer's issues.
        this.funnel.facet$resetDynamicStateTrackers();
        VulkanPushCache.SHARED.invalidate();
        DirectGlFrameBridge.rebindCommandBuffer(next);
        DirectGlFrameBridge.invalidateConverterDynamicState();
        this.commandBuffer = next;
        VulkanGlTexture.beginLayoutRecording(next);
        this.funnel.targetRegistry.beginNamedTargetLayoutRecording(next.address());
        return next;
    }

    @Override
    public boolean submitExternalBatch(java.util.List<VkCommandBuffer> primaryBuffers) {
        if (primaryBuffers == null || primaryBuffers.isEmpty()
                || !this.frameBufferOpen || this.gpuStalled
                || this.commandBuffer == null || this.commandState == null
                || !this.commandState.recording()) {
            return false;
        }
        int slot = this.frameSlot;
        int used = this.slotAuxUsed[slot];
        VkCommandBuffer[] auxRow = this.slotAuxCommandBuffers[slot];
        if (used >= auxRow.length || auxRow[used] == null) {
            return false;
        }
        closeMainCoalescedPassIfOpen();
        VkCommandBuffer current = this.commandBuffer;
        VkCommandBuffer next = auxRow[used];
        DirectGlFrameBridge.closeConverterRendering(current);
        long[] waitArray = facet$presentAcquireWait();
        int[] stageArray = waitArray != null ? PRESENT_ACQUIRE_WAIT_STAGES : null;
        try {
            check(vkEndCommandBuffer(current), "vkEndCommandBuffer(batchSplice)");
            // #1494: no layout commit here - the batch flush commits this recording in batch
            // (queue) order (see facet$noteSubmissionBookkeeping).
            this.funnel.targetRegistry.commitNamedTargetLayoutRecording(current.address());
            this.context.facet$submitDeferredExternal(current, waitArray, stageArray, null);
            for (VkCommandBuffer external : primaryBuffers) {
                if (external != null) {
                    this.context.facet$submitDeferredExternal(external, (long[]) null, null, null);
                }
            }
        } catch (RuntimeException | Error failure) {
            if (waitArray != null) {
                this.funnel.frameTarget.facet$restorePresentAcquireWait();
            }
            throw failure;
        }
        this.slotAuxUsed[slot] = used + 1;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            check(vkResetCommandBuffer(next, 0), "vkResetCommandBuffer(batchAux)");
            VkCommandBufferBeginInfo begin = VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                    .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
            check(vkBeginCommandBuffer(next, begin), "vkBeginCommandBuffer(batchAux)");
        }
        // A fresh auxiliary buffer starts with every dynamic state undefined, while the
        // funnel trackers still describe the spliced-out buffer (#2547 follow-up): reset
        // them here, at the buffer switch, so no caller can resume recording into the
        // new buffer deduping against the old buffer's issues.
        this.funnel.facet$resetDynamicStateTrackers();
        VulkanPushCache.SHARED.invalidate();
        DirectGlFrameBridge.rebindCommandBuffer(next);
        DirectGlFrameBridge.invalidateConverterDynamicState();
        this.commandBuffer = next;
        VulkanGlTexture.beginLayoutRecording(next);
        this.funnel.targetRegistry.beginNamedTargetLayoutRecording(next.address());
        return true;
    }

    @Override
    public boolean supportsDeferredPackBatch() {
        return true;
    }

    @Override
    public boolean submitDeferredPackBatch(
            java.util.function.Supplier<java.util.List<VkCommandBuffer>> batchResolver) {
        if (batchResolver == null
                || !this.frameBufferOpen || this.gpuStalled
                || this.commandBuffer == null || this.commandState == null
                || !this.commandState.recording()) {
            return false;
        }
        int slot = this.frameSlot;
        int used = this.slotAuxUsed[slot];
        VkCommandBuffer[] auxRow = this.slotAuxCommandBuffers[slot];
        if (used >= auxRow.length || auxRow[used] == null) {
            return false;
        }
        closeMainCoalescedPassIfOpen();
        VkCommandBuffer current = this.commandBuffer;
        VkCommandBuffer next = auxRow[used];
        DirectGlFrameBridge.closeConverterRendering(current);
        long[] waitArray = facet$presentAcquireWait();
        int[] stageArray = waitArray != null ? PRESENT_ACQUIRE_WAIT_STAGES : null;
        try {
            check(vkEndCommandBuffer(current), "vkEndCommandBuffer(deferredPackSplice)");
            // #1494: no layout commit here - the batch flush commits this recording in batch
            // (queue) order (see facet$noteSubmissionBookkeeping).
            this.funnel.targetRegistry.commitNamedTargetLayoutRecording(current.address());
            this.context.facet$submitDeferredExternal(current, waitArray, stageArray, null);
            this.context.facet$submitDeferredExternalBatch(batchResolver);
        } catch (RuntimeException | Error failure) {
            if (waitArray != null) {
                this.funnel.frameTarget.facet$restorePresentAcquireWait();
            }
            throw failure;
        }
        this.slotAuxUsed[slot] = used + 1;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            check(vkResetCommandBuffer(next, 0), "vkResetCommandBuffer(deferredPackAux)");
            VkCommandBufferBeginInfo begin = VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                    .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
            check(vkBeginCommandBuffer(next, begin), "vkBeginCommandBuffer(deferredPackAux)");
        }
        // A fresh auxiliary buffer starts with every dynamic state undefined, while the
        // funnel trackers still describe the spliced-out buffer (#2547 follow-up): reset
        // them here, at the buffer switch, so no caller can resume recording into the
        // new buffer deduping against the old buffer's issues.
        this.funnel.facet$resetDynamicStateTrackers();
        VulkanPushCache.SHARED.invalidate();
        DirectGlFrameBridge.rebindCommandBuffer(next);
        DirectGlFrameBridge.invalidateConverterDynamicState();
        this.commandBuffer = next;
        VulkanGlTexture.beginLayoutRecording(next);
        this.funnel.targetRegistry.beginNamedTargetLayoutRecording(next.address());
        return true;
    }

    /** Whether the pack window is open on this frame. */
    public boolean packWindowOpen() {
        return this.packWindowOpen;
    }

    /** Whether any coordinator's pack window is open (the far seats' read). */
    public static boolean packWindowOpenAny() {
        FrameCoordinator authority = packWindowAuthority;
        return authority != null && authority.packWindowOpen;
    }

    /** Counts one Lane 1 own-flow terrain draw suppressed by the open pack window. */
    void notePackSuppressedTerrain() {
        this.packWindowSuppressedTerrain++;
    }

    /** Counts Lane 2 world batches suppressed (discarded) by the open pack window. */
    void notePackSuppressedLane2(long batches) {
        this.packWindowSuppressedLane2 += batches;
    }

    /** Counts one Lane 3 main-target draw let through as an overlay in the window. */
    void notePackLane3Overlay() {
        this.packWindowLane3Overlays++;
    }

    /** The far seats' overlay count: a no-op when no coordinator exists. */
    public static void notePackLane3OverlayAny() {
        FrameCoordinator authority = packWindowAuthority;
        if (authority != null) {
            authority.notePackLane3Overlay();
        }
    }

    /**
     * Records the main framebuffer's waiting {@code glClear} into {@code buffer}, as the acquire ahead of a Lane 2
     * window or a terrain layer does. The converter sink calls this before its own main-target work: a direct-GL
     * draw can be the first of the frame (Advanced Rocketry's sky), and then no acquire has run yet.
     */
    static void applyWaitingMainClearAny(VkCommandBuffer buffer) {
        FrameCoordinator authority = packWindowAuthority;
        if (authority == null || buffer == null || authority.commandBuffer != buffer || authority.funnel == null
                || !(authority.funnel.frameTarget instanceof GllessFrameTarget target)) {
            return;
        }
        // The latched clear and the live one are separate records, and an acquire applies one of them.
        // A first Lane 3 LOAD can precede every Lane 2 window, even with no clear pending.
        // Acquire on this recording before the sink declares the borrowed attachment layout.
        boolean acquireBorrow = needsBorrowAcquire(target.hasLivePresentBorrow(), target.colorImageLayout());
        while (acquireBorrow || target.mainClearWaiting()) {
            acquireBorrow = false;
            authority.closeMainCoalescedPassIfOpen();
            long maskedBefore = target.facet$maskedClearDraw().maskedDraws();
            target.recordAcquireBarriers(buffer);
            authority.funnel.facet$resetTrackersIfMaskedClearRecorded(target, maskedBefore);
        }
    }

    /**
     * Settles what a side framebuffer owes before a direct-GL recording into {@code colorImage}, the way
     * {@link #applyWaitingMainClearAny} does for the main one. An image that is no chain pair's owes nothing.
     */
    static void settleChainPairForDirectGlAny(VkCommandBuffer buffer, long colorImage) {
        FrameCoordinator authority = packWindowAuthority;
        if (authority == null || buffer == null || authority.commandBuffer != buffer || authority.funnel == null) {
            return;
        }
        authority.funnel.facet$settleChainPairForDirectGl(colorImage);
    }

    /** #1494 K2: whether {@code colorViewHandle} is the live borrowed present image's view. */
    public static boolean facet$isBorrowedColorView(long colorViewHandle) {
        FrameCoordinator authority = packWindowAuthority;
        if (authority == null || colorViewHandle == 0L || authority.funnel == null
                || !(authority.funnel.frameTarget instanceof GllessFrameTarget target)) {
            return false;
        }
        // Snapshot the borrow once: the borrow field is released by the present thread
        // while other threads (the pack async worker among them) read it, so a
        // check-then-act pair on the field can dereference null after a concurrent
        // release (#3080). Comparing the snapshot's view also keeps the answer to the
        // borrowed view itself, where the previous shape fell back to the owned view
        // whenever the borrow was installed but no longer valid.
        org.soutalab.facet.vulkan.hal.PresentEngine.BorrowedImage borrow =
                target.borrowedPresentImage();
        return borrow != null && borrow.isValid() && borrow.view() == colorViewHandle;
    }

    /** #1494 K16: the live borrowed present image handle, or 0 when no borrow is live. */
    public static long facet$borrowedColorImage() {
        FrameCoordinator authority = packWindowAuthority;
        if (authority == null || authority.funnel == null
                || !(authority.funnel.frameTarget instanceof GllessFrameTarget target)) {
            return 0L;
        }
        // Snapshot once (#3080): see facet$isBorrowedColorView.
        org.soutalab.facet.vulkan.hal.PresentEngine.BorrowedImage borrow =
                target.borrowedPresentImage();
        return borrow == null ? 0L : borrow.image();
    }

    /** #1494 K32 B1: resolves a non-borrow colour view to its owning pair image handle, or 0. */
    public static long facet$pairColorImageForView(long colorViewHandle) {
        FrameCoordinator authority = packWindowAuthority;
        if (authority == null || colorViewHandle == 0L || authority.funnel == null) {
            return 0L;
        }
        GllessFrameTarget offTarget = authority.funnel.offTargetTarget();
        return offTarget == null ? 0L : offTarget.facet$pairColorImageForView(colorViewHandle);
    }

    /** #1494 K37: resolves a VkImage handle to its owning chain-pair identity, or Long.MIN_VALUE. */
    public static long facet$chainPairIdentityForImage(long imageHandle) {
        FrameCoordinator authority = packWindowAuthority;
        if (authority == null || imageHandle == 0L || authority.funnel == null) {
            return Long.MIN_VALUE;
        }
        GllessFrameTarget offTarget = authority.funnel.offTargetTarget();
        return offTarget == null ? Long.MIN_VALUE : offTarget.chainPairIdentityForImage(imageHandle);
    }

    static boolean needsBorrowAcquire(boolean borrowed, int layout) {
        return borrowed && layout != GllessFrameTarget.COLOR_RENDER_LAYOUT;
    }

    /**
     * Whether {@code callerThread} is allowed to consult and advance the frame target's
     * record-time borrow layout. Only the thread that currently owns the open unified frame
     * buffer records in submission order; an off-thread worker ({@code PipelinedRenderThread},
     * {@code Facet-Pack-Worker}, etc.) or a post-close caller must not read or mutate the
     * shared layout, because {@link #facet$finishFrameBuffer()} may already have folded the
     * present transition to {@code PRESENT_SRC_KHR} (issue #3973 and its pack-worker twin).
     */
    static boolean isBorrowAcquireOwnerThread(Thread ownerThread, boolean frameBufferOpen, Thread callerThread) {
        return ownerThread != null && callerThread == ownerThread && frameBufferOpen;
    }

    /**
     * Records the present-borrow acquire at the head of the command buffer that is about to
     * {@code vkCmdBeginRendering} on the borrowed image itself (issue #1879, the 09592 first-cycle seat).
     * <p>
     * {@link #applyWaitingMainClearAny} only reaches the coordinator's own buffer (its sole caller is the
     * DirectGL resume), so a first rendering recorded into a different buffer - the Lane 1 terrain stream's
     * buffer or the pipelined worker buffer that adopted a Lane 2 pass - began rendering while the tracked
     * layout still rested at {@code PRESENT_SRC_KHR}, because no acquire for that image had been recorded
     * into any earlier-submitted buffer of the cycle. Recording the acquire here, in the very buffer that
     * declares the attachment layout and ahead of its begin, makes the transition part of that buffer's own
     * submission, so the ordering no longer depends on another buffer's submit landing first.
     * <p>
     * The caller names the colour view it is about to attach; the acquire records only when that view is
     * the frame target's current (borrowed) colour view, so passes over owned images (shadow and
     * off-target terrain) never touch the borrow. Once one buffer has recorded it, the tracked layout has
     * advanced to the render layout and every later caller in the cycle is a no-op.
     * <p>
     * Call it on the thread that records the frame, in submission order: the tracked layout is that thread's
     * record-time position. A worker that records a queued buffer later must have this settled before the
     * hand-off instead (issue #3973).
     *
     * @param buffer           the command buffer about to begin rendering (any buffer, not only the coordinator's)
     * @param colorViewHandle  the colour attachment view the caller is about to render into
     */
    public static void recordBorrowAcquireAtBeginRenderingAny(VkCommandBuffer buffer, long colorViewHandle) {
        FrameCoordinator authority = packWindowAuthority;
        if (authority == null || buffer == null || colorViewHandle == 0L || authority.funnel == null
                || !(authority.funnel.frameTarget instanceof GllessFrameTarget target)) {
            return;
        }
        // Issue #3973 pack-worker twin: only the render thread that owns the open frame buffer
        // may read and advance target.colorImageLayout(). Off-thread workers (Facet-Pack-Worker
        // via VulkanDynamicRendering.beginRendering, PipelinedRenderThread, etc.) and post-close
        // callers must not record a borrow acquire here, because facet$finishFrameBuffer() may
        // already have folded the layout to PRESENT_SRC_KHR while the worker buffer still submits
        // ahead of the fold (VUID-vkCmdDraw-None-09600).
        if (!isBorrowAcquireOwnerThread(authority.frameBufferOwnerThread, authority.frameBufferOpen,
                Thread.currentThread())) {
            return;
        }
        if (target.colorView() != colorViewHandle
                || !needsBorrowAcquire(target.hasLivePresentBorrow(), target.colorImageLayout())) {
            return;
        }
        if (buffer == authority.commandBuffer) {
            authority.closeMainCoalescedPassIfOpen();
        }
        target.recordAcquireBarriers(buffer);
    }

    /** What a frame-target clear seat must do with a clear it is about to record. */
    enum PackClearGate {
        /** Record the clear: no pack frame is involved. */
        PROCEED,
        /** Drop the clear: it would erase the pack's final image. */
        SUPPRESS
    }

    /**
     * The one gate every frame-target clear seat consults. While the window is open a
     * clear is suppressed (counted in {@code packWindowSuppressed}); after a promoted
     * frame's window has closed, a colour clear in the same frame is a post-final
     * clear: it is counted in {@code packPostFinalClears} - the census the loss
     * gate reads - and suppressed, because recording it would erase the final the
     * frame is about to present, which is the loss itself, not a signal of it.
     * A depth-only clear after the final is not counted and proceeds: the ruling
     * names colour clears as the defect signal, and the depth image is not presented.
     * The counting is done here so no seat can consult without counting.
     */
    PackClearGate facet$packClearGate(boolean colorClear) {
        if (this.packWindowOpen) {
            this.packWindowSuppressedClear++;
            return PackClearGate.SUPPRESS;
        }
        if (colorClear && this.frameTemplate == FrameTemplate.PACK_EXECUTOR) {
            this.packPostFinalClears++;
            return PackClearGate.SUPPRESS;
        }
        return PackClearGate.PROCEED;
    }

    /** The far seats' gate: PROCEED when no coordinator exists. */
    public static PackClearGate packClearGateAny(boolean colorClear) {
        FrameCoordinator authority = packWindowAuthority;
        return authority == null ? PackClearGate.PROCEED : authority.facet$packClearGate(colorClear);
    }

    // -- the Lane 2 capture (Sol ruling) --------------------------------------------
    // The uncommitted capture zone the ruling's Q-B reinterpretation names: from the
    // world pass' head (capture start, template still FIXED_FOUR_STAGE) to the pass'
    // return, the frame's main-target world writes are held instead of drawn - Lane 2
    // draw inputs are captured at their submit seats, and clears, Lane 1 layers and
    // Lane 3 main-target draws enter one ordered hold queue as they arrive. At the
    // return the capture settles: on pack success the held work is discarded and
    // counted (Lane 3's held draws emit once, as overlays over the final); on failure
    // every held entry is consumed once through the fixed path, in hold order.

    /** The kind of one held entry, for the settle census. */
    enum HeldKind {
        CLEAR, LANE1, LANE2, LANE3
    }

    /**
     * One held main-target write of the capture zone. {@link #onPackSuccess()} runs at
     * a successful settle (the entry is discarded, or - Lane 3 only - emitted as an
     * overlay over the final); {@link #onPackFailure()} consumes the entry once
     * through the fixed path. An entry runs exactly one of the two, exactly once.
     */
    interface HeldEntry {
        HeldKind kind();

        void onPackSuccess();

        void onPackFailure();
    }

    /** The open capture session of this frame, or null outside a capture zone. */
    private org.soutalab.facet.vulkan.pack.Lane2CaptureSession captureSession;
    private final org.soutalab.facet.vulkan.pack.Lane2CaptureSession[] slotCaptureSessions = new org.soutalab.facet.vulkan.pack.Lane2CaptureSession[FRAME_SLOTS];

    // A deferred pack worker reads vertices, matrices and texture handles lazily.
    // Keep their storage on the same lifetime as the slot's capture session.
    private final PackCaptureRing[] captureRings = new PackCaptureRing[FRAME_SLOTS];

    /**
     * The PC-2 degradation latch: set when an exclusive capture settles failed
     * (its Lane 2 inputs were never queued, so there is nothing to replay -
     * the frame's pack draws are lost, by the exclusive mode's contract), and
     * cleared when a legacy (non-exclusive) capture settles successfully. While
     * it stands, every capture opens legacy, so a persistently failing pack
     * degrades to the held-and-replayed path permanently and a transient
     * failure costs exactly one legacy frame before exclusivity resumes.
     */
    private boolean exclusiveCaptureDegraded;
    /** Captures opened exclusive (the ring-armed frames). */
    private long exclusiveCapturesOpened;
    /** Exclusive captures settled failed (each one raises the degradation latch). */
    private long exclusiveCaptureSettleFailures;

    /** The ordered hold queue of the open capture (clears, Lane 1, Lane 2 markers, Lane 3). */
    private List<HeldEntry> heldEntries = new ArrayList<>();

    /** The drained settle list, kept empty as the next settle's live queue (swap, no copy). */
    private List<HeldEntry> heldEntriesSpare = new ArrayList<>();

    /** Captures opened (one per pack-attempted world pass). */
    private long lane2CapturesOpened;
    /** Captures settled on pack success. */
    private long lane2CapturesSettledSuccess;
    /** Captures settled on pack failure (held work replayed through the fixed path). */
    private long lane2CapturesSettledFailure;
    /** Captures settled by the window-close backstop (the return settle never ran). */
    private long lane2CapturesSettledByBackstop;
    /** Sessions found unsettled when a new capture opened (settled as failed first). */
    private long lane2CaptureCarriedOver;
    /** Settles refused (no session, or a frame id that names another frame). */
    private long lane2CaptureSettleMismatch;
    /** Held entries discarded at a successful settle, per kind (Lane 3 emits instead). */
    private long heldClearsDropped;
    private long heldLane1Dropped;
    private long heldLane2Dropped;
    /** Held entries consumed through the fixed path at a failed settle. */
    private long heldEntriesReplayed;
    /**
     * Held entries whose settle callback threw (BH1-1): isolated per entry and counted here, so a
     * callback failure is never a silent drop - the entry is neither dropped, emitted nor replayed,
     * and this counter is the difference the settle census would otherwise hide.
     */
    private long heldEntrySettleFailures;
    /** Lane 3 main-target draws held during a capture (emitted at the settle). */
    private long lane3HeldDraws;
    /** Lane 3 side-FBO draws executed during a capture (not held; censused). */
    private long lane3SideFboDuringCapture;
    /** The last settled session's ledger counters, kept for the verification summary. */
    private org.soutalab.facet.core.shader.Lane2CaptureLedger.Counters lastCaptureCounters;
    /**
     * The last settled session's shadow block-entity census pair (T1-1 (1f)):
     * block entities gathered for the shadow window against casters actually
     * drawn into it. The pair lives on the session, not in the core ledger, so
     * it is snapshotted at the same settle seat as the ledger counters.
     */
    private long lastCaptureShadowBeGathered;
    private long lastCaptureShadowBeDrawn;
    /**
     * The last settled session's shadow supply sweep census (R-176 Slice 2):
     * frustum hits, the hits the main pass had already driven, the hits the
     * sweep drove itself, and the sweep's isolated failures - snapshotted at
     * the same settle seat as the shadow block-entity pair above.
     */
    private long lastCaptureShadowSweepHits;
    private long lastCaptureShadowSweepMainDriven;
    private long lastCaptureShadowSweepDriven;
    private long lastCaptureShadowSweepFailures;
    /**
     * The last settled session's shadow entity supply sweep census (R-176
     * Slice 3): the entity twin of the sweep census above - shadow-camera
     * hits, the hits the main pass had already driven, the hits the sweep
     * drove itself, and the sweep's isolated failures - snapshotted at the
     * same settle seat.
     */
    private long lastCaptureShadowEntitySweepHits;
    private long lastCaptureShadowEntitySweepMainDriven;
    private long lastCaptureShadowEntitySweepDriven;
    private long lastCaptureShadowEntitySweepFailures;
    /**
     * The last <em>successfully</em> settled session's ledger counters and shadow
     * census pair, snapshotted at the same settle seat (hunt Q-4): the last-settled
     * snapshot above is overwritten by failed settles too, so when a run's final
     * frame fails, the verification summary's only capture reading becomes the
     * failed frame's and every earlier successful frame's Lane 2 breakdown is
     * lost. This split keeps the last good frame readable beside it.
     */
    private org.soutalab.facet.core.shader.Lane2CaptureLedger.Counters lastSucceededCaptureCounters;
    private long lastSucceededCaptureShadowBeGathered;
    private long lastSucceededCaptureShadowBeDrawn;

    /**
     * Opens this frame's Lane 2 capture (the {@link PackFrameSink} seat the pack
     * runtime calls at the world pass' head, after its selection sync and
     * executability check). A predecessor left unsettled is settled as failed first -
     * a capture is never carried over into another frame.
     */
    @Override
    public org.soutalab.facet.vulkan.pack.Lane2CaptureSession beginCapture(long captureFrameId) {
        if (this.captureSession != null) {
            this.lane2CaptureCarriedOver++;
            settleCapture(this.captureSession.frameId(), false);
        }
        if (captureFrameId != this.frameId) {
            this.lane2CaptureSettleMismatch++;
            return null;
        }
        int slot = Math.floorMod(producerSlot(), FRAME_SLOTS);
        org.soutalab.facet.vulkan.pack.Lane2CaptureSession slotSession = this.slotCaptureSessions[slot];
        if (slotSession == null) {
            slotSession = new org.soutalab.facet.vulkan.pack.Lane2CaptureSession(captureFrameId);
            this.slotCaptureSessions[slot] = slotSession;
        } else {
            slotSession.reset(captureFrameId);
        }
        this.captureSession = slotSession;
        this.lane2CapturesOpened++;
        // The exclusive-capture decision (final-form Step 4, contract PC-2): made
        // here, at the frame head, from the probe and the degradation latch -
        // never mid-frame. An exclusive frame's Lane 2 inputs go to the ring and
        // are never queued on the fixed path, so its settle has no Lane 2 work to
        // replay; the latch (see settleCapture) is what keeps a failing pack from
        // losing every frame's Lane 2 draws to that shape.
        if (!this.exclusiveCaptureDegraded) {
            if (this.captureRings[slot] == null) {
                this.captureRings[slot] = new PackCaptureRing();
            }
            this.captureSession.armExclusive(this.captureRings[slot]);
            this.exclusiveCapturesOpened++;
        }
        return this.captureSession;
    }

    /** The open capture session, or null when no capture zone is open on this frame. */
    org.soutalab.facet.vulkan.pack.Lane2CaptureSession captureSession() {
        return this.captureSession;
    }

    /** Whether a capture zone is open on this frame (the capture seats' one read). */
    boolean captureActive() {
        return this.captureSession != null && !this.captureSession.sealed();
    }

    /** Whether any coordinator's capture zone is open (the far seats' read). */
    /** Whether this frame's main target is the borrowed present image (the P21 flip seats' read). */
    boolean mainTargetBorrowed() {
        return this.funnel != null
                && this.funnel.frameTarget instanceof GllessFrameTarget target
                && target.hasLivePresentBorrow();
    }

    /**
     * The #2087 flip latch: the borrowed-present predicate behind the P21 flip
     * pair (negative-height viewport at the pass bracket, inverted front face
     * at the terrain program bind) must be resolved exactly once per frame.
     * The seat analysis (facet-2087seat-1219) showed the two seats re-reading
     * the live predicate at different points of the frame; a borrow installed
     * or released between the reads (the async present worker pre-acquires
     * borrows) split the pair - the image inverted while the winding did not,
     * and back-face culling ate the wall. The first resolver of a frame
     * latches the live value; every later resolver of the same frame receives
     * the latched value, whatever the live borrow does afterwards. A new
     * frame id re-reads live. This is the {@code PackDepthSeedSnapshot}
     * discipline extended to the vanilla Lane 1 / adapter seats.
     */
    static final class FlipLatch {
        private long frameId = Long.MIN_VALUE;
        private boolean value;
        private boolean armed;
        private boolean recordingValue;
        private final boolean[] slotRecordingValues = new boolean[FRAME_SLOTS];
        private final boolean[] slotRecordingArmed = new boolean[FRAME_SLOTS];

        synchronized boolean resolve(long frameId, java.util.function.BooleanSupplier liveRead) {
            if (this.armed && this.frameId == frameId) {
                return this.value;
            }
            boolean live = liveRead.getAsBoolean();
            this.frameId = frameId;
            this.value = live;
            this.armed = true;
            return live;
        }

        /**
         * Arms the latch explicitly at the frame head right after borrow acquisition (#2271),
         * so menu frames (where {@code frameId} stays at 0 across frames) and any frame whose
         * latch was probed before {@code beginFrame} always observe that frame's actual borrow.
         */
        synchronized void latch(long frameId, boolean value) {
            this.frameId = frameId;
            this.value = value;
            this.armed = true;
            this.recordingValue = value;
        }

        /** The value {@link #latch} last took at a frame head: the direction of the recording that head opened. */
        synchronized boolean recordingValue() {
            return this.recordingValue;
        }

        /**
         * Opens a deferred packet's recording on {@code slot} with the direction the packet
         * captured at its own frame head (#2087). The worker replays one frame behind the
         * client, and the client arms {@link #recordingValue} for its next frame while the
         * replay is still open, so a replayed recording must read its own slot's value, never
         * the shared one.
         */
        synchronized void beginSlotRecording(int slot, boolean value) {
            if (slot < 0 || slot >= FRAME_SLOTS) {
                return;
            }
            this.slotRecordingValues[slot] = value;
            this.slotRecordingArmed[slot] = true;
        }

        /** The direction of the recording open on {@code slot}, or the shared recording value before any packet opened it. */
        synchronized boolean recordingValue(int slot) {
            if (slot < 0 || slot >= FRAME_SLOTS || !this.slotRecordingArmed[slot]) {
                return this.recordingValue;
            }
            return this.slotRecordingValues[slot];
        }

        /** The frame the latch is armed for, or {@code Long.MIN_VALUE} before the first resolve. */
        synchronized long armedFrameId() {
            return this.armed ? this.frameId : Long.MIN_VALUE;
        }
    }

    final FlipLatch mainTargetFlipLatch = new FlipLatch();

    /**
     * This frame's borrowed-present flip value, latched on first read (#2087):
     * the adapter's viewport seat and the terrain frontend's front-face seat
     * both consume this, never a live re-read, so the pair cannot split.
     * <p>
     * While a recording is open its own value answers, whatever the frame id says. The client thread advances
     * the id, and can resolve the latch for the frame it is queueing, while the frame worker still records an
     * earlier frame; keyed by the id alone, that recording could change direction halfway. A recording the
     * worker opened for a deferred packet answers with the packet's own captured direction, held per slot in
     * the latch, because the client's next frame head re-arms the shared value while the replay is still open.
     */
    boolean mainTargetFlipLatched() {
        if (this.fullFrameRenderThread != null && this.fullFrameRenderThread.isCurrentThreadWorker()
                && this.workerExpectedSlot >= 0) {
            // The worker is replaying a deferred packet: the recording it draws into belongs to
            // the packet's frame and keeps the direction that frame's head decided, however far
            // the client has since armed the shared latch for later frames (#2087).
            return this.mainTargetFlipLatch.recordingValue(this.workerExpectedSlot);
        }
        if (this.frameBufferOpen) {
            return this.mainTargetFlipLatch.recordingValue();
        }
        java.util.function.BooleanSupplier probe = this.mainTargetBorrowedProbe;
        // Instances allocated without the constructor (TestInstances.allocate) skip field initializers.
        return this.mainTargetFlipLatch.resolve(this.frameId,
                probe != null ? probe : this::mainTargetBorrowed);
    }

    /** The authority coordinator's latched flip value, for the far seats (#2087). */
    public static boolean mainTargetFlipLatchedAny() {
        FrameCoordinator authority = packWindowAuthority;
        return authority != null && authority.mainTargetFlipLatched();
    }

    /**
     * Invalidates every dynamic viewport/scissor dedup tracker (Lane 2 pass trackers and
     * the DirectGL sink ledger) after a shared dynamic-rendering funnel begin issues its
     * own {@code vkCmdSetViewport}/{@code vkCmdSetScissor} directly into the buffer (#2271).
     */
    public static void invalidateViewportScissorTrackersAny() {
        FrameCoordinator authority = packWindowAuthority;
        if (authority != null && authority.funnel != null) {
            authority.funnel.facet$invalidateViewportScissorTrackers();
        }
        DirectGlFrameBridge.invalidateConverterDynamicState();
    }

    /** How many GUI-phase entries opened the frame's recording (C-03 census). */
    long guiFrameRecordingOpens;

    /**
     * The authority coordinator's {@link #guiFrameRecordingOpens} total, for the
     * {@code FACET_VERIFY} readout (q-facet-v040-1613): PR #1593 landed the counter
     * with no reader, so the decisive leg could not observe it; this is the reader.
     * Zero before any coordinator exists.
     */
    public static long guiFrameRecordingOpensAny() {
        FrameCoordinator authority = packWindowAuthority;
        return authority == null ? 0L : authority.guiFrameRecordingOpens;
    }

    /**
     * The authority coordinator's current frame id, for the far census seats
     * (the C-03 arm census pairs every note by frame). -1 before any
     * coordinator exists.
     */
    public static long currentFrameIdAny() {
        FrameCoordinator authority = packWindowAuthority;
        return authority == null ? -1L : authority.frameId;
    }

    /**
     * Opens the frame's recording for a GUI-phase entry (C-03): raw GL11 immediate
     * geometry (glBegin/glEnd, glCallList replay) reaches the Lane 3 sink synchronously
     * and is refused NO_FRAME when no recording is open, and a screen's draw phase can
     * run before any window flush, terrain entry or native pass opened one - the sink's
     * own on-demand opener only covers draws that arrive after the sink exists. The
     * screen bracket therefore opens the recording at its head, through the funnel's
     * {@code facet$ensureFrameRecording} - the same beginFrame pair the terrain entry
     * opens with, idempotent against an already-recording frame, so this seat cannot
     * conflict with the terrain/native seats: whichever opens first, the others find
     * the frame recording and continue. The recording stays open for the rest of the
     * frame and the present close ends it, exactly as for the other openers.
     *
     * @return whether the frame is recording afterwards; false when no coordinator
     *         exists yet (the GL-less menu before backend start draws nothing through
     *         the sink either)
     */
    public static boolean ensureFrameRecordingAny() {
        FrameCoordinator authority = packWindowAuthority;
        if (authority == null || authority.funnel == null) {
            return false;
        }
        boolean wasRecording = authority.commandState != null && authority.commandState.recording();
        boolean recording = authority.funnel.facet$ensureFrameRecording();
        if (recording && !wasRecording) {
            authority.guiFrameRecordingOpens++;
            // The C-03 arm census's opener seat: this frame's recording was opened
            // by the GUI bracket's opener, so the census can pair the open with
            // whether the frame ever reached a submit (S3's auxiliary line).
            Lane3ArmCensus.noteOpenerOpened(authority.frameId);
        }
        return recording;
    }

    /**
     * Native panorama present seat (#1609 step 3): forwards the sink's
     * completed composite to the funnel, which draws it into the frame's
     * presented target in-frame. No-op before a coordinator exists.
     */
    public static void compositePanoramaNativeAny(PanoramaVulkanSink sink) {
        FrameCoordinator authority = packWindowAuthority;
        if (authority == null || authority.funnel == null || sink == null) {
            return;
        }
        authority.funnel.compositePanoramaNative(sink);
    }

    /** Whether any coordinator's main target is the borrowed present image (the far seats' read). */
    public static boolean mainTargetBorrowedAny() {
        FrameCoordinator authority = packWindowAuthority;
        return authority != null && authority.mainTargetBorrowed();
    }

    /** Whether the authority coordinator currently holds an open unified frame buffer (PR-3's far read). */
    public static boolean frameBufferOpenAny() {
        FrameCoordinator authority = packWindowAuthority;
        return authority != null && authority.frameBufferOpen;
    }

    /**
     * The unified frame buffer while it is open and recording, for the Transfer Prelude (final-form
     * Step 3): the context's flush records pending copies into it through the supplier the backend
     * installed. Null on every other seat - before begin, after the buffer is ended, on a stalled frame
     * whose buffer was never begun - which is what keeps those flushes on the standalone submit.
     * <p>
     * The copies and their barriers are invalid inside a rendering instance. {@code commandState} knows this
     * class's own passes but not the main instance the converter holds open between direct GL draws, so that one
     * is ended here; the next direct draw resumes it.
     */
    VkCommandBuffer facet$openFrameCommandBuffer() {
        if (!this.frameBufferOpen || Thread.currentThread() != this.frameBufferOwnerThread
                || this.gpuStalled || this.commandState == null
                || !this.commandState.recording() || this.commandState.inRenderPass()) {
            return null;
        }
        DirectGlFrameBridge.closeConverterRendering(this.commandBuffer);
        return this.commandBuffer;
    }

    public static boolean captureActiveAny() {
        FrameCoordinator authority = packWindowAuthority;
        return authority != null && authority.captureActive();
    }

    /** Whether the open capture currently holds any Lane 3 main-target draw (#1542). */
    public boolean hasHeldLane3Entries() {
        for (int i = 0, n = this.heldEntries.size(); i < n; i++) {
            if (this.heldEntries.get(i).kind() == HeldKind.LANE3) {
                return true;
            }
        }
        return false;
    }

    /** Static read of {@link #hasHeldLane3Entries()} against the active pack-window authority. */
    public static boolean hasHeldLane3EntriesAny() {
        FrameCoordinator authority = packWindowAuthority;
        return authority != null && authority.hasHeldLane3Entries();
    }

    /** Holds one entry in the open capture's ordered queue (capture seats only). */
    void holdEntry(HeldEntry entry) {
        this.heldEntries.add(entry);
        if (entry.kind() == HeldKind.LANE3) {
            this.lane3HeldDraws++;
        }
    }

    boolean isPackExecutorFrame() {
        return this.frameTemplate == FrameTemplate.PACK_EXECUTOR;
    }

    /** The far seats' hold: a no-op when no capture is open (counted as a settle miss). */
    public static boolean holdEntryAny(HeldEntry entry) {
        FrameCoordinator authority = packWindowAuthority;
        if (authority == null || !authority.captureActive()) {
            return false;
        }
        authority.holdEntry(entry);
        return true;
    }

    /** The live coordinator's recording command buffer, for held-entry replays. */
    public static org.lwjgl.vulkan.VkCommandBuffer currentCommandBufferAny() {
        FrameCoordinator authority = packWindowAuthority;
        return authority != null ? authority.commandBuffer : null;
    }

    /** Counts one Lane 3 side-FBO draw executed during a capture (far seats' census). */
    public static void noteLane3SideFboDuringCaptureAny() {
        FrameCoordinator authority = packWindowAuthority;
        if (authority != null && authority.captureActive()) {
            authority.lane3SideFboDuringCapture++;
        }
    }

    /**
     * Settles the open capture at the world pass' return. Success: the hold queue is
     * discarded per kind (Lane 3 entries emit as overlays) and the captured inputs'
     * queued main-target groups are dropped and counted through the recorder's own
     * drop. Failure: every held entry is consumed once, in hold order, through the
     * fixed path - the Lane 2 markers flush the queued main groups up to their
     * watermark, so the frame is drawn exactly as if no capture had opened.
     * <p>
     * An exclusive session (final-form Step 4) holds no Lane 2 markers - its inputs
     * were never queued - so a failed exclusive settle replays only the other
     * kinds and the frame's Lane 2 draws are lost; the degradation latch it raises
     * (cleared by the next legacy success) is the contract that bounds that loss
     * to the failing frame (PC-2).
     * <p>
     * Each entry's callback is isolated (BH1-1): the callbacks are real drawing (a
     * Lane 3 emit, a Lane 2 flush, a Lane 1 layer draw, a held clear's replay), and
     * the queue is cleared before the loop, so one throwing entry must not take the
     * entries behind it - or, on the success path, the captured groups' drop behind
     * the loop - down with it. A throwing entry is counted in
     * {@link #heldEntrySettleFailures} and recorded; it is the only settle outcome
     * that is neither a drop, an emit nor a replay.
     */
    @Override
    public void settleCapture(long settleFrameId, boolean packSucceeded) {
        org.soutalab.facet.vulkan.pack.Lane2CaptureSession session = this.captureSession;
        if (session == null || session.frameId() != settleFrameId) {
            this.lane2CaptureSettleMismatch++;
            return;
        }
        boolean exclusiveSettle = session.exclusiveCapture();
        session.seal();
        // Swap the live queue for the spare instead of copying it: entries a settle
        // callback adds land in the (empty) spare-turned-live queue, exactly as they
        // landed in the cleared queue before, and the settled list is drained at the
        // end of this method and becomes the next spare.
        List<HeldEntry> entries = this.heldEntries;
        this.heldEntries = this.heldEntriesSpare;
        this.heldEntriesSpare = entries;
        if (packSucceeded) {
            for (HeldEntry entry : entries) {
                try {
                    entry.onPackSuccess();
                } catch (Throwable failure) {
                    this.heldEntrySettleFailures++;
                    this.reports.record("settleCapture(frame " + settleFrameId + "): held "
                            + entry.kind() + " entry's success callback failed: " + failure);
                    continue;
                }
                switch (entry.kind()) {
                    case CLEAR -> this.heldClearsDropped++;
                    case LANE1 -> this.heldLane1Dropped++;
                    case LANE2 -> this.heldLane2Dropped++;
                    case LANE3 -> {
                        // Emitted as an overlay by the entry itself; not a drop.
                    }
                }
            }
            if (this.funnel != null) {
                this.funnel.facet$dropCapturedMainGroups();
            }
            this.lane2CapturesSettledSuccess++;
        } else {
            for (HeldEntry entry : entries) {
                try {
                    entry.onPackFailure();
                } catch (Throwable failure) {
                    this.heldEntrySettleFailures++;
                    this.reports.record("settleCapture(frame " + settleFrameId + "): held "
                            + entry.kind() + " entry's failure replay failed: " + failure);
                    continue;
                }
                this.heldEntriesReplayed++;
            }
            this.lane2CapturesSettledFailure++;
        }
        this.lastCaptureCounters = session.ledger().counters();
        this.lastCaptureShadowBeGathered = session.shadowGatheredBlockEntities();
        this.lastCaptureShadowBeDrawn = session.shadowBlockEntityCastersDrawn();
        this.lastCaptureShadowSweepHits = session.shadowSweepFrustumHits();
        this.lastCaptureShadowSweepMainDriven = session.shadowSweepMainDriven();
        this.lastCaptureShadowSweepDriven = session.shadowSweepDriven();
        this.lastCaptureShadowSweepFailures = session.shadowSweepFailures();
        this.lastCaptureShadowEntitySweepHits = session.shadowEntitySweepFrustumHits();
        this.lastCaptureShadowEntitySweepMainDriven = session.shadowEntitySweepMainDriven();
        this.lastCaptureShadowEntitySweepDriven = session.shadowEntitySweepDriven();
        this.lastCaptureShadowEntitySweepFailures = session.shadowEntitySweepFailures();
        if (packSucceeded) {
            this.lastSucceededCaptureCounters = this.lastCaptureCounters;
            this.lastSucceededCaptureShadowBeGathered = this.lastCaptureShadowBeGathered;
            this.lastSucceededCaptureShadowBeDrawn = this.lastCaptureShadowBeDrawn;
        }
        // The exclusive degradation latch (final-form Step 4, contract PC-2): an
        // exclusive frame that settles failed has no Lane 2 replay - its inputs
        // were never queued - so the next captures open legacy until one of them
        // settles successfully, which is the proof the pack executes again. A
        // legacy failure changes nothing here: the latch, once raised, is only
        // ever cleared by a legacy success.
        if (exclusiveSettle && !packSucceeded) {
            this.exclusiveCaptureDegraded = true;
            this.exclusiveCaptureSettleFailures++;
        } else if (!exclusiveSettle && packSucceeded) {
            this.exclusiveCaptureDegraded = false;
        }
        entries.clear();
        session.close();
        this.captureSession = null;
    }

    long lane2CapturesOpened() { return this.lane2CapturesOpened; }

    long exclusiveCapturesOpened() { return this.exclusiveCapturesOpened; }

    long exclusiveCaptureSettleFailures() { return this.exclusiveCaptureSettleFailures; }

    boolean exclusiveCaptureDegraded() { return this.exclusiveCaptureDegraded; }

    long lane2CapturesSettledSuccess() { return this.lane2CapturesSettledSuccess; }

    long lane2CapturesSettledFailure() { return this.lane2CapturesSettledFailure; }

    long lane2CapturesSettledByBackstop() { return this.lane2CapturesSettledByBackstop; }

    long lane2CaptureCarriedOver() { return this.lane2CaptureCarriedOver; }

    long lane2CaptureSettleMismatch() { return this.lane2CaptureSettleMismatch; }

    long heldClearsDropped() { return this.heldClearsDropped; }

    long heldLane1Dropped() { return this.heldLane1Dropped; }

    long heldLane2Dropped() { return this.heldLane2Dropped; }

    long heldEntriesReplayed() { return this.heldEntriesReplayed; }

    long heldEntrySettleFailures() { return this.heldEntrySettleFailures; }

    long lane3HeldDraws() { return this.lane3HeldDraws; }

    long lane3SideFboDuringCapture() { return this.lane3SideFboDuringCapture; }

    org.soutalab.facet.core.shader.Lane2CaptureLedger.Counters lastCaptureCounters() {
        return this.lastCaptureCounters;
    }

    /** The last successfully settled session's ledger counters (hunt Q-4). */
    org.soutalab.facet.core.shader.Lane2CaptureLedger.Counters lastSucceededCaptureCounters() {
        return this.lastSucceededCaptureCounters;
    }

    /** The last successfully settled session's gathered shadow block entities (hunt Q-4). */
    long lastSucceededCaptureShadowBeGathered() { return this.lastSucceededCaptureShadowBeGathered; }

    /** The last successfully settled session's drawn shadow block-entity casters (hunt Q-4). */
    long lastSucceededCaptureShadowBeDrawn() { return this.lastSucceededCaptureShadowBeDrawn; }

    /** The last settled session's gathered shadow block entities (T1-1 (1f)). */
    long lastCaptureShadowBeGathered() { return this.lastCaptureShadowBeGathered; }

    /** The last settled session's drawn shadow block-entity casters (T1-1 (1f)). */
    long lastCaptureShadowBeDrawn() { return this.lastCaptureShadowBeDrawn; }

    /** The last settled session's shadow supply sweep frustum hits (R-176 Slice 2). */
    long lastCaptureShadowSweepHits() { return this.lastCaptureShadowSweepHits; }

    /** The last settled session's sweep hits the main pass had already driven (R-176 Slice 2). */
    long lastCaptureShadowSweepMainDriven() { return this.lastCaptureShadowSweepMainDriven; }

    /** The last settled session's sweep-driven block entities (R-176 Slice 2). */
    long lastCaptureShadowSweepDriven() { return this.lastCaptureShadowSweepDriven; }

    /** The last settled session's isolated shadow supply sweep failures (R-176 Slice 2). */
    long lastCaptureShadowSweepFailures() { return this.lastCaptureShadowSweepFailures; }

    /** The last settled session's shadow entity supply sweep frustum hits (R-176 Slice 3). */
    long lastCaptureShadowEntitySweepHits() { return this.lastCaptureShadowEntitySweepHits; }

    /** The last settled session's entity sweep hits the main pass had already driven (R-176 Slice 3). */
    long lastCaptureShadowEntitySweepMainDriven() { return this.lastCaptureShadowEntitySweepMainDriven; }

    /** The last settled session's sweep-driven entities (R-176 Slice 3). */
    long lastCaptureShadowEntitySweepDriven() { return this.lastCaptureShadowEntitySweepDriven; }

    /** The last settled session's isolated shadow entity supply sweep failures (R-176 Slice 3). */
    long lastCaptureShadowEntitySweepFailures() { return this.lastCaptureShadowEntitySweepFailures; }

    long packTemplateFrames() { return this.packTemplateFrames; }

    long packPromotionMismatch() { return this.packPromotionMismatch; }

    long packWindowSuppressedClear() { return this.packWindowSuppressedClear; }

    long packWindowSuppressedTerrain() { return this.packWindowSuppressedTerrain; }

    long packWindowSuppressedLane2() { return this.packWindowSuppressedLane2; }

    long packWindowLane3Overlays() { return this.packWindowLane3Overlays; }

    long packPostFinalClears() { return this.packPostFinalClears; }

    private final boolean[] stageEntered = new boolean[Stage.values().length];

    private Stage lastStage;

    void beginPackFrame() {
        if (this.frameBufferOpen || this.commandState.recording() || this.gpuStalled
                || this.funnel.targetRegistry.replacementInProgress()
                || !this.owner.ensureFrameTarget()
                || !(this.funnel.frameTarget instanceof GllessFrameTarget)) {
            return;
        }
        // Open the command buffer and its pack seat. The draw windows still own
        // the target's beginFrame/endFrame bookkeeping.
        try {
            beginFrame(false);
        } catch (RuntimeException | LinkageError error) {
            this.reports.record("pack frame begin failed: " + error);
        }
    }

    /** Why the latest {@link #beginPackRecording(long)} refused; null when it accepted. */
    private String lastPackRecordingRejection;

    @Override
    public boolean beginPackRecording(long packFrameId) {
        // Each refusal names itself in lastPackRecordingRejection: the runtime
        // reads it to warn with the reason, where a bare false used to send the
        // seated frame into backoff without a word (diagnosis seat C).
        if (packFrameId != this.frameId) {
            this.lastPackRecordingRejection =
                    "frame " + packFrameId + " is not the current frame " + this.frameId;
            return false;
        }
        if (this.gpuStalled) {
            this.lastPackRecordingRejection = "the gpu is stalled";
            return false;
        }
        if (!this.frameBufferOpen) {
            this.lastPackRecordingRejection = "the frame buffer is not open";
            return false;
        }
        if (!this.commandState.recording()) {
            this.lastPackRecordingRejection = "the command buffer is not recording";
            return false;
        }
        closeMainCoalescedPassIfOpen();
        if (this.commandState.inRenderPass()) {
            this.lastPackRecordingRejection = "the command buffer is inside a render pass";
            return false;
        }
        if (!(this.funnel.frameTarget instanceof GllessFrameTarget target)) {
            this.lastPackRecordingRejection = "the frame target is not the glless target";
            return false;
        }
        this.lastPackRecordingRejection = null;
        // #1494 K2: this acquire is the pack seat's attach declaration.
        int previousSeat = Discrim1494PresentProbe.pushDeclareSeatHint(Discrim1494PresentProbe.SEAT_PACK);
        try {
            target.recordAcquireBarriers(this.commandBuffer);
        } finally {
            Discrim1494PresentProbe.popDeclareSeatHint(previousSeat);
        }
        return true;
    }

    @Override
    public String lastPackRecordingRejection() {
        return this.lastPackRecordingRejection;
    }

    @Override
    public void endPackRecording() {
        if (this.funnel.frameTarget instanceof GllessFrameTarget target) {
            target.recordReleaseBarriers(this.commandBuffer);
        }
    }

    /**
     * Advances the frame counter across the world snapshot boundary - the one
     * advance in the tree, owned here and called by the recorder's
     * {@code captureWorldSnapshot} at the camera boundary. The boundary falls
     * inside the seated frame: the native seat and the Lane 2 capture open at
     * the world pass' head under the pre-advance id, while everything that
     * consumes them at the pass' return - {@link #beginPackRecording(long)},
     * {@link #promoteToPackTemplate(long)} and the present correspondence,
     * whose queued id is stamped from this counter at submit - reads the
     * post-advance id. An advance that left the seat family under the old id
     * split the frame in two: the recording gate refused the seated frame on
     * every attempt and the activation machine spent its budget on a frame
     * that was never actually refused by the GPU (diagnosis T0-1). So the
     * advance re-stamps the open capture session and the open native seat -
     * both stamped for the frame that just ended - to the new id in the same
     * step, and the frame has exactly one identity on both sides of its
     * snapshot.
     *
     * @return the new frame id
     */
    long advanceFrameIdAtSnapshot() {
        long endedFrameId = this.frameId;
        this.frameId = endedFrameId + 1L;
        if (this.captureSession != null && this.captureSession.frameId() == endedFrameId) {
            this.captureSession.restampFrameId(this.frameId);
        }
        org.soutalab.facet.vulkan.pack.ShaderPackRuntime.restampSeatFrameId(
                this, endedFrameId, this.frameId);
        return this.frameId;
    }

    /**
     * Opens one frame: the E7-integrated frame head (the monolith's former beginCommands body,
     * now owned here) - slot pick and wait, the FP-1 borrowed-image acquire, the command buffer
     * begin, the native seat opening and the fixed-template stage recording, in that order.
     */
    void beginFrame(boolean modFboRequested) {
        if (this.fullFrameRenderThread != null
                && !this.fullFrameRenderThread.isCurrentThreadWorker()
                && (this.deferredFrameActive || !this.fullFrameRenderThread.isIdle())) {
            flushDeferredFrameAndAwaitIdle("sync-beginFrame");
        }

        if (this.frameBufferOpen) {
            // The frame's buffer is still recording: a later segment (window, terrain pass) continues into it
            // without paying the slot wait, the reset/begin pair, the query reset or the indirect-page rebind -
            // the ~150-250 microseconds each recording was paying in cycle overhead, ~8-9 times a frame.
            if (this.slotAuxUsed[this.frameSlot] == 0) {
                this.commandBuffer = this.slotCommandBuffers[this.frameSlot];
            }
            this.fence = this.slotFences[this.frameSlot];
            this.commandState = this.slotCommandStates[this.frameSlot];
            return;
        }
        if (this.commandState.recording()) throw new IllegalStateException("nested begin on backend command buffer");
        // #1879: capture the frame target's owner state before this frame's recording advances it;
        // the discard seats of facet$finishFrameBuffer roll back to exactly this point.
        if (this.funnel.frameTarget instanceof GllessFrameTarget gllessTarget) {
            this.frameRecordingSnapshot = gllessTarget.snapshotRecording(this.frameRecordingSnapshot);
            this.frameRecordingSnapshotArmed = true;
        }
        // OPT-08's ownership half: a recording takes the next frame slot, and only that slot's submission has to have
        // completed - the other slots may still be executing, which is the overlap the pipelined step needs. With one
        // buffer there was no such choice: the previous submission always had to finish first.
        this.frameSlot = this.workerExpectedSlot >= 0 ? this.workerExpectedSlot : this.nextFrameSlot;
        this.nextFrameSlot = (this.frameSlot + 1) % FRAME_SLOTS;
        this.slotAuxUsed[this.frameSlot] = 0;
        this.mainCoalescedPassOpen = false;
        this.commandBuffer = this.slotCommandBuffers[this.frameSlot];
        this.fence = this.slotFences[this.frameSlot];
        this.commandState = this.slotCommandStates[this.frameSlot];
        this.frameConfirmedTimelineValue = -1L;
        this.inBeginFramePoll = true;
        try {
            if (this.scheduler.isPending(this.frameSlot)) {
                long waitStart = System.nanoTime();
                long fenceWaitBefore = FrameBudgetTimings.fenceWaitNanos();
                // This slot's own previous submission is still in flight: only this one blocks the reset below. Every
                // submission older than it has completed by the queue's own ordering, which is what the sequence watermark
                // records after a successful wait.
                this.scheduler.noteSlotReuseWait(this.frameSlot);
                if (!waitForSlot(this.frameSlot)) {
                    this.noteStalled();
                    this.submissionStatistics.noteStalledStops();
                    this.reports.record("gpu stalled: frame slot " + this.frameSlot + " did not complete; drawing is refused from here");
                    throw new IllegalStateException("pending frame slot command buffer did not complete");
                }
                long waitNanos = System.nanoTime() - waitStart;
                this.slotWaitNanos += waitNanos;
                // The budget's slot bucket is the span around the fence wait (the batch flush and the
                // completion poll), not the wait itself: waitForSlot already filed the wait under the
                // fence bucket, and filing the whole span here as well subtracted it twice in the budget
                // split, crushing the CPU remainder to zero on GPU-bound scenes (UHD BSL: fence 26.1 ms
                // of a 40.9 ms frame, other read 0.0). The boundary split above keeps the whole span -
                // it reports the wait, not a remainder.
                FrameBudgetTimings.addSlotWait(FrameBudgetTimings.slotSpanOutsideFence(waitNanos,
                        FrameBudgetTimings.fenceWaitNanos() - fenceWaitBefore));
                if (waitNanos > 50_000_000L && this.slotWaitSlowPrints < SLOW_FRAME_PRINT_LIMIT) {
                    this.slotWaitSlowPrints++;
                    System.out.println("[Facet] FACET_SLOT_WAIT millis=" + (waitNanos / 1_000_000L)
                            + " slot=" + this.frameSlot + " frame=" + this.frameId);
                }
            }
            if (this.submissionPending) {
                // Confirmation, not a drain: whatever has completed frees what its sequence covers, and whatever is
                // still in flight is paid for by the next user of ITS slot - never by this recording. The queue-wide
                // wait that used to sit here is the stall this branch removes: it stopped the render thread on every
                // begin until the whole device was idle again.
                int confirmed = facet$pollCompletedSlots();
                if (confirmed > 0 && !this.funnel.facet$recordingOpen()
                        && this.scheduler.completedSubmitSequence() >= this.scheduler.submitSequence()) {
                    this.submissionPending = false;
                    // Nothing is in flight: the same "device genuinely idle" statement the drain used to establish, so
                    // the retire queue may flush here (audit S12) and any off-target copy recorded for the previous
                    // frame has certainly completed.
                    int drained = VulkanRetireQueue.flushFor(this.context.device().address());
                    if (drained > 0) {
                        this.submissionStatistics.addRetiredFlushes(drained);
                        // #1626 instrument (site F1): name the flush and the currencies it
                        // gated on, so a leg log can prove whether a standalone deferred
                        // batch was still pending when the retirements executed.
                        if (VulkanDiagnostics.enabled()) {
                            System.out.println("[Facet] FACET_RETIRE_FLUSH site=F1 drained=" + drained
                                    + " submitSeq=" + this.scheduler.submitSequence()
                                    + " completedSeq=" + this.scheduler.completedSubmitSequence()
                                    + " pendingBatched=" + this.context.facet$pendingBatchedSubmitCount());
                        }
                    }
                }
                // The confirmed submissions' timestamps are readable now; the availability bit keeps whatever is still
                // in flight from reporting fiction.
                updateTimings();
            } else if (this.timingReadback.pendingCount() > 0) {
                // Drain any confirmed snapshot left queued after an earlier idle drain before this
                // frame slot resets its query range below.
                updateTimingsBody();
            }
        } finally {
            this.inBeginFramePoll = false;
            this.frameConfirmedTimelineValue = -1L;
        }
        if (this.funnel.drawRecords != null) {
            // The records store's frame boundary for this slot: its previous submission has
            // completed (a pending one was waited on above), and this recording has not begun,
            // so a lightmap write deferred while the slot's set was bound into the last frame's
            // recording can be applied here - the one seat where it lands under neither a
            // recording nor an executing command buffer.
            this.funnel.drawRecords.beginFrame(this.frameSlot);
        }
        this.funnel.facet$beginBatchIndirectSlot(this.frameSlot);
        // FP-1 (plan 8.3 item 8; D7 seat ruling, NEON 2026-11-28): this frame's present-image
        // borrow is decided here, at the frame head. The acquire used to sit in the present
        // body's tail - one frame early, and outside the frame it served. The ensure is
        // idempotent (a live borrow stands) and gated (a bypassed frame keeps its own image
        // and takes the composed present), and it must run before the recording opens below:
        // the ensure refuses while a recording is open. The native pack frame seat opened
        // further down is built from the target this decision leaves active.
        this.presentSwapchain.facet$ensureBorrowedFrameImage();
        this.mainTargetFlipLatch.latch(this.frameId, mainTargetBorrowed());
        // No VK_COMMAND_BUFFER_RESET_RELEASE_RESOURCES_BIT: the flag tells the driver it may free the buffer's internal
        // allocations, and this buffer is reset and re-begun every frame - so the release is paid every frame and the
        // allocations are re-made every frame. The spec allows either; keeping them is the reuse the frame wants. The
        // abort paths keep the flag (they are rare and a released buffer is the honest state after a throw).
        check(vkResetCommandBuffer(this.commandBuffer, 0), "vkResetCommandBuffer");
        this.commandState.reset();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBufferBeginInfo begin = VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                    .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
            check(vkBeginCommandBuffer(this.commandBuffer, begin), "vkBeginCommandBuffer");
            // A begun command buffer starts with undefined push constants, and the cache is keyed by the buffer's
            // handle - which a reused buffer keeps across the reset. Without this the first draw of a re-recorded
            // buffer could elide its push and be drawn with whatever the previous recording left, which is the shape
            // of a draw that is issued, counted and leaves no pixels. The sky plane is exactly that first draw.
            VulkanPushCache.SHARED.invalidate();
            // K-7: the converter sink's dynamic-state ledger has the same shape - it is
            // keyed by the buffer's address, which this reused buffer keeps across the
            // reset - so the recording-begin seat invalidates it explicitly too, rather
            // than leaving the elision's safety to the bracket-reopen discipline alone.
            DirectGlFrameBridge.invalidateConverterDynamicState();
            this.commandState.begin();
            // A fresh recording begins: a new recording epoch (INV-2c).
            this.funnel.recordingEpoch++;
            // The flag the retire drain guard reads. It was declared ("set at its begin") and only ever cleared, so
            // facet$recordingOpen() was blind to the frame's own recording and rc.24's guard never fired - which is
            // why the tester's black screen came back after that fix with the same VUID (objects bound to an open
            // command buffer destroyed under it). Set here, at the one place the frame's unified buffer begins; the
            // coordinator clears it at submit and on every fallback path.
            this.frameBufferOwnerThread = Thread.currentThread();
        this.frameBufferOpen = true;
            if (VulkanContext.UNIFIED_TRANSFER_PRELUDE) {
                // Final-form Step 3 (Transfer Prelude): copies still pending from before this frame - the
                // previous frame's tail production and anything filed between frames - are recorded at the
                // head of this buffer, ahead of every draw, under the flush's own barrier2 pair.
                // flushUploads finds this buffer through the context's open-frame supplier and records into
                // it instead of submitting a buffer of its own; with the probe off this seat does not exist
                // and the frame's first flush submits exactly as it always did.
                this.context.flushUploads();
                // H6: the texture form of the same seat. Texture uploads queued before this
                // frame (between frames, or left pending at the previous frame's boundary)
                // are driven out here, and the texture submitter records them into this
                // buffer at its head - the single frame command buffer's head the final
                // form prescribes for every transfer, buffer and image alike.
                this.context.facet$flushTextureUploads();
            }
            // S3-b D7: the native pack frame seat opens with the frame's unified buffer -
            // the one point where the context, the begun buffer and the frame id are all
            // live. The terrain driver resolves lazily through the factory (the frontend
            // is created on first terrain use). The swapchain supply is the frame's
            // active colour target, built by facet$seatSwapchainTargets() from the
            // borrow decision the frame head just made (D7 seat ruling, NEON 2026-11-28:
            // option (b) - a null supply is not a landing form). A frame with no live
            // target, or a minimized 0x0 target (FP-4), opens no seat.
            if (org.soutalab.facet.vulkan.pack.ShaderPackRuntime.nativeFrameOpen()) {
                // A seat that escaped its own frame's closes must not leak a dead
                // command buffer into this frame: close it before this frame's opens.
                // The all-exit close discipline (finish, the abandon seats, the stall
                // seats) makes this unreachable in the steady state; it stands so a
                // missed close degrades to a lost pack frame, never to a stale seat.
                org.soutalab.facet.vulkan.pack.ShaderPackRuntime.endNativeFrame(
                        org.soutalab.facet.vulkan.pack.ShaderPackRuntime.SeatCloseReason.NEXT_BEGIN_GUARD);
            }
            // The Lane 3 frame publication (DirectGlFrameBridge) keeps the same leak
            // discipline: a publication that escaped its own frame's closes is withdrawn
            // before this frame's opens, so a dead command buffer is never published
            // into a new frame (the bridge's stale-buffer protection, kept by the wiring).
            if (DirectGlFrameBridge.bound()) {
                DirectGlFrameBridge.unbindFrame();
            }
            org.soutalab.facet.core.frame.ActiveRenderTargets seatTargets =
                    this.presentSwapchain.facet$seatSwapchainTargets();
            if (seatTargets != null) {
                org.soutalab.facet.vulkan.pack.ShaderPackRuntime.beginNativeFrame(
                        this.context, this.commandBuffer, seatTargets,
                        this.terrainDriverFactory, this.frameId,
                        this.frameSlot, this);
            }
            // The coordinator's frame opens at the same point (plan 2.2 template pick).
            // A frame recorded through this backend starts on the fixed four-stage
            // template: the pack executor, when a pack is active, records through the
            // seat above rather than through this frame path, and a successful pack
            // recording promotes this frame to the pack template through the sink the
            // seat was handed (Q-B ruling) - the head pick itself never names the pack.

        this.pickFrameTemplate(modFboRequested);
            // Lane 3 frame publication (the DirectGlFrameBridge writer): the pack seat
            // above is open and the template pick has just published the coordinator's
            // direct-GL slot, so both halves of the sink's frame gate - the bridge's
            // buffer and the context's slot - are live from here to the frame boundary.
            // The published targets are built from the frame target itself, colour plus
            // the chosen depth: the seat supply above is the pack executor's depthless
            // contract, and publishing it as-is would key the sink's main pipelines
            // with an undefined depth format and resume the main rendering without its
            // depth. A frame that opened no seat (no live target) publishes nothing,
            // exactly as it opens no seat. The depth view published is the attachment
            // view at the format the device actually chose - dynamic rendering attaches
            // it for depth and stencil alike, and the format is read from the one
            // chooser rather than restated as a literal that can drift from the image.
            if (seatTargets != null && this.funnel.frameTarget instanceof GllessFrameTarget frameTarget) {
                int depthFormat = VulkanDepthFormat.chosen(this.context.physicalDevice());
                // The main images ride with the publication for the sink's LOAD resume:
                // the layouts its own rendering keeps, unconditionally - colour
                // COLOR_RENDER_LAYOUT, depth DEPTH_RENDER_LAYOUT. The frame target's
                // tracked layout at this frame-head snapshot is a resting value from
                // before the frame's own rendering; the owner holds the main images in
                // the render layouts at every point a resume can run and no seat moves
                // them anywhere else, so a resume declared in any other layout names a
                // layout the image never has (the confirmation leg measured exactly
                // that as VUID-vkCmdBeginRendering-pRenderingInfo-09592). The tracked
                // snapshot is therefore not consulted for the published pair at all.
                // L5: cache the immutable (ActiveRenderTargets, MainImages) pair keyed by the
                // complete input handle/format/extent tuple so swapchain borrow cycling and
                // resize/rebuild stay exact with zero steady-state allocations.
                MainFramePublication publication = this.mainFramePublicationCache.getOrCreate(
                        frameTarget.colorImage(), frameTarget.colorView(), frameTarget.colorFormat(),
                        frameTarget.depthImage(), frameTarget.depthStencilView(), depthFormat,
                        frameTarget.width(), frameTarget.height());
                DirectGlFrameBridge.bindFrame(this.commandBuffer, publication.targets(), publication.images());
                if (this.deferredMainDepthClearConsumer == null) {
                    this.deferredMainDepthClearConsumer = this.funnel::facet$consumeDeferredMainDepthClearForDirectGl;
                    this.framebufferColorTexturePublisher = this.funnel::facet$publishFramebufferColorTexture;
                }
                DirectGlFrameBridge.registerDeferredMainDepthClearConsumer(this.deferredMainDepthClearConsumer);
                DirectGlFrameBridge.registerFramebufferColorTexturePublisher(this.framebufferColorTexturePublisher);
                DirectGlFrameBridge.registerHudCaptureSource(this.funnel.directGlHudCapture);
            }
            // N05(2): bind every foreign-image transition recorded into this buffer to this recording. It becomes
            // fact only when the submission that carries it is accepted; opening a recording on a handle that still
            // has an uncommitted one abandons that one first, which is exactly the reset/abandon case.
            VulkanGlTexture.beginLayoutRecording(this.commandBuffer);
            // The named targets keep the same discipline on the same recording (audit-vulkan-core E2):
            // their transitions become fact only when this buffer's submission is accepted, and opening
            // this recording drops the previous one's uncommitted notes with it.
            this.funnel.targetRegistry.beginNamedTargetLayoutRecording(this.commandBuffer.address());
            // Queries must be reset before they are written again, and a fresh command buffer is exactly where that
            // belongs; without it validation reports every timestamp write as using an unavailable query.
            if (this.timestampPool != 0) {
                // Only the terrain pairs unless a report collects: the pool grew to TIMESTAMP_SLOTS for the window and
                // mark slots, and resetting all of them at every command buffer was a per-frame cost the shipping path
                // paid for a report it does not run (measured: 1.032x slower against the build before). The range must
                // follow the write path's own predicate - a window write without its reset is precisely
                // VUID-vkCmdWriteTimestamp-00830, which the frame budget's first leg reproduced.
                vkCmdResetQueryPool(this.commandBuffer, this.timestampPool, facet$timestampPoolBase(),
                        facet$windowTimestampsActive() ? TIMESTAMP_SLOTS : Lane2ImmediateRecorder.WINDOW_SLOT_BASE * 2);
                this.windowTimestampCount = 0;
                this.gpuMarkCount = 0;
                if (this.timestampsUsable && org.soutalab.facet.vulkan.GpuPassTimingReport.enabled()) {
                    // Written only while the report is collecting: they are the report's own numbers, and a validation leg
                    // that is not asking for them should not carry extra query writes (measured: ten
                    // VUID-vkCmdWriteTimestamp-00830 errors on the discrete card when the batched end path also wrote one).
                    vkCmdWriteTimestamp(this.commandBuffer, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, this.timestampPool,
                            facet$timestampPoolBase() + (FRAME_TIMESTAMP_SLOT * 2));
                    this.frameEndTimestampWritten = false;
                }
            }
            if (this.statisticsPool != 0) {
                // This slot's fence has completed above, so none of its queries are in flight. Queries the
                // readback never consumed are dropped samples, counted before the reset discards them.
                int written = this.statisticsSlotCounts[this.frameSlot];
                if (written > 0) {
                    int unread = written - Integer.bitCount(this.statisticsSlotConsumed[this.frameSlot]);
                    if (unread > 0) {
                        this.statisticsDroppedSamples += unread;
                    }
                }
                if (shouldResetStatisticsQueryPool(TerrainStatisticsReport.enabled(), written,
                        this.statisticsSlotReset[this.frameSlot])) {
                    vkCmdResetQueryPool(this.commandBuffer, this.statisticsPool,
                            this.frameSlot * STATS_PER_SLOT, STATS_PER_SLOT);
                    this.statisticsSlotReset[this.frameSlot] = true;
                }
                this.statisticsSlotCounts[this.frameSlot] = 0;
                this.statisticsSlotConsumed[this.frameSlot] = 0;
            }
        }
        // The indirect packet pages are slot-owned: the slot's prior fence already completed above (or it never
        // submitted), so its pages may be rewritten from the start of this recording. Without this call the field
        // stays -1 and every terrain batch falls back with "no_indirect_recording_slot_owns_the_packets" - measured
        // as offers=7011/fallbacks=7011/draws=0 on leg swap6-amd, the whole indirect path dead letter.
        // The reset above leaves every piece of dynamic state undefined, so the dedup trackers go to their never-
        // matching sentinels: the first group in this buffer emits whatever it needs, whatever it is.
        this.funnel.passVpX = this.funnel.passVpY = this.funnel.passVpW = this.funnel.passVpH = -1;
        this.funnel.passVpMinDepth = this.funnel.passVpMaxDepth = Float.NaN;
        this.funnel.passScX = this.funnel.passScY = this.funnel.passScW = this.funnel.passScH = -1;
        this.funnel.passBiasC = this.funnel.passBiasS = Float.NaN;
        // The blend constants and the stencil state (#1822), forgotten together.
        this.funnel.facet$resetBlendStencilTrackers();
        this.funnel.passFrontFace = -1;
        this.funnel.passCullMode = -1;
        this.funnel.passDepthTest = -1;
        this.funnel.passDepthWrite = -1;
        this.funnel.passDepthCompareOp = -1;
        // The pass area is the window's until a pass says otherwise; see the field's own note.
        this.funnel.passAreaWidth = this.funnel.targetWidth;
        this.funnel.passAreaHeight = this.funnel.targetHeight;
        // Open the unified frame buffer for this frame: recordings coalesce into it unconditionally - no
        // target carries a semaphore contract any more (Stage 2 submit unification).
        this.frameBufferOwnerThread = Thread.currentThread();
        this.frameBufferOpen = true;
        // The frame's slot is final here (the slot wait and the ring slot reset are both above): the batch
        // wiring takes it for its staging adapter and opens the frame's first capture segment (S5-2).
        this.funnel.facet$beginBatcherFrame();
    }


    /**
     * Records a stage's entry for this frame. Marks are a record, not a gate: the
     * segmented recording revisits stages (several windows record inside MAIN_RENDER,
     * uploads flush at several points), and the fixed order is a property of the final
     * single-pass main stage, not of a state machine bolted onto the segments. What the
     * record gives the legs and the instruments is the frame's actual stage structure:
     * which stages ran, and in which first-entry order.
     */
    void markStage(Stage stage) {
        this.stageEntered[stage.ordinal()] = true;
        this.lastStage = stage;
    }

    FrameTemplate frameTemplate() {
        return this.frameTemplate;
    }

    boolean frameModFboRequested() {
        return this.frameModFboRequested;
    }

    boolean stageEntered(Stage stage) {
        return this.stageEntered[stage.ordinal()];
    }


    /** One line naming the template and the stages this frame entered, for diagnostics. */
    String stageSummary() {
        StringBuilder out = new StringBuilder("template=").append(this.frameTemplate);
        for (Stage stage : Stage.values()) {
            if (this.stageEntered[stage.ordinal()]) {
                out.append(' ').append(stage);
            }
        }
        return out.toString();
    }


    /** Recording acceptance is not queue submission, and neither means GPU completion. */
    enum Submission {
        SKIPPED, RECORDED, QUEUED;

        /**
         * Whether the frame's target may close on this outcome. There is no external semaphore packet a
         * close could owe (Stage 2 submit unification removed the wait/done pair), so an accepted recording
         * closes the target exactly as a queued submission does; only a skipped one does not.
         */
        boolean canCloseTarget() {
            return this == QUEUED || this == RECORDED;
        }
    }


    /**
     * Wall time spent inside the queue submission. The steady-state profile put 61% of the client thread's samples inside
     * vkQueueSubmit while the GPU sat at 3% busy, so the question is whether that call blocks and for how long; these
     * counters say it with numbers rather than with a profile's stack attribution.
     */
    static long submitQueueNanos;

    static long submitQueueCalls;


    /** {@return the accumulated queue-submit time and call count as one line}, for the frame statistics. */
    public static String submitQueueSummary() {
        long calls = submitQueueCalls;
        return "submitCalls=" + calls
                + " submitTotalMs=" + (submitQueueNanos / 1000000L)
                + " submitMeanMs=" + String.format(java.util.Locale.ROOT, "%.3f",
                        calls == 0 ? 0.0 : submitQueueNanos / 1e6 / calls);
    }

    Submission submitCommands() {
        if (this.gpuStalled) {
            // Nothing to end: the buffer was never begun. This is the last of the recording entries the steady-state injection
            // reported, after the pass-level ones.
            return Submission.SKIPPED;
        }
        // OPT-07: every copy the frame recorded goes out as one submission before this one, so the vertices, indices
        // and uniform bytes this command buffer reads are in place. It is a no-op when nothing is pending, and it is
        // the frame's own ordering statement: a copy no longer needs a submission and a wait of its own.
        // The frame's own flush attributes to the frame's own budget window (upload budget layer 2):
        // supply the exact frame key before flushing.
        markStage(Stage.UPLOAD);
        this.context.facet$supplyUploadBudgetFrameKey(this.uploadBudgetWindowSerial);
        if (this.frameBufferOpen) {
            // Final-form Step 1 (PR-3 promoted): the unified buffer stays open until
            // facet$finishFrameBuffer, whose own flush submits the pending copies ahead of
            // this buffer on the same queue - the ordering OPT-07 states is preserved, so
            // this window's flush would only split the copies into a separate submission of
            // their own. The mid-frame flush that used to run here under the probe's off
            // arm is deleted; the direct-submit path below keeps its flush.
            return Submission.RECORDED;
        }
        this.context.flushUploads();
        if (this.frameBufferOpen) {
            // Unified frame buffer: the segment's commands stay recorded; end, submission and bookkeeping all happen
            // once at the frame boundary via facet$finishFrameBuffer.
            return Submission.RECORDED;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // #1541: close any dynamic rendering instance held open by Lane 3 before ending the command buffer.
            DirectGlFrameBridge.closeConverterRendering(this.commandBuffer);
            // The frame's own GPU-time pair closes here, so it spans both the passes and everything between them.
            this.recordFrameEndTimestamp();
            check(vkEndCommandBuffer(this.commandBuffer), "vkEndCommandBuffer");
            this.commandState.end();
            if (this.frameBufferOpen) {
                // Falling back to a direct submit mid-frame: the partially recorded frame buffer is ended above and
                // armed by its own slot fence like any ordinary submission, so the flag's story ends here.
                this.frameBufferOpen = (false);
            this.frameBufferOwnerThread = null;
            }
            // Direct present path: when the frame renders into a borrowed swapchain image, the first
            // submission that touches it waits on the borrow's acquire semaphore - the presentation
            // engine's release of the image is the one ordering fact queue order cannot give. The wait/done
            // pair the frame's submissions used to carry is gone (Stage 2 submit unification): on one
            // queue, submission order already gives that ordering, and no signal array is owed either.
            long[] waitArray = facet$presentAcquireWait();
            int[] stageArray = null;
            long[] signalArray = null;
            if (waitArray != null) {
                stageArray = PRESENT_ACQUIRE_WAIT_STAGES;
            }
            try {
                if (this.funnel.immediateWindowBusy && !this.recordedImmediateGroups.isEmpty() && this.failImmediateSubmits > 0) {
                    this.failImmediateSubmits--;
                    throw new IllegalStateException("injected immediate submit failure before queue ownership");
                }
                if (FAIL_SUBMITS_REMAINING > 0) {
                    // Test-only injection, so the fail-closed paths can be exercised instead of merely compiled: the
                    // submission is treated as refused by the driver, which is the case the audit's E asks to be shown to
                    // end in bounded time rather than in a wait for a signal that never comes.
                    FAIL_SUBMITS_REMAINING--;
                    this.reports.record("injected submit failure (" + FAIL_SUBMITS_REMAINING + " left): this submission is not sent");
                    throw new IllegalStateException("injected submit failure before queue ownership");
                }
                if (VulkanSubmitFault.shouldFail("fenced")) {
                    // The failure is raised exactly where a driver refusal would be, before the queue has seen anything, so
                    // the code's own pre-submit rules apply: what is already recorded stays recorded and nothing in flight is
                    // touched. That is the property this switch exists to check.
                    check(org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST, "vkQueueSubmit (injected)");
                }
                long submitStartedNanos = System.nanoTime();
                // One vkQueueSubmit arms ONE fence, so ~9 recordings a frame were ~9 driver calls. The batch keeps
                // every VkSubmitInfo and submits them together at the frame's flush points: same queue order, one
                // call, and the shared batch fence stands in for the slot's own fence via the reclaim callback.
                this.facet$submitSlotDeferred(this.commandBuffer, waitArray, stageArray, signalArray);
                submitQueueNanos += System.nanoTime() - submitStartedNanos;
                submitQueueCalls++;
            } catch (RuntimeException | Error failure) {
                // The submission never reached the queue, so the borrow's acquire wait consumed
                // above is still owed: hand it back (BH1-2) or the signaled semaphore is waited by
                // nobody, drained by nobody, and its pool slot never comes back.
                if (waitArray != null) {
                    this.funnel.frameTarget.facet$restorePresentAcquireWait();
                }
                throw failure;
            }

            this.facet$noteDirectSubmit();
            facet$noteSubmissionBookkeeping();
            return Submission.QUEUED;
        }
    }


    /**
     * Ends and queues the frame's single command buffer: every recording this frame made went into it, and this is
     * the one place it hands to the queue - via the batched deferred list, so the frame's own vkQueueSubmit is the
     * boundary flush's single call covering every recording.
     * <p>
     * Called from {@code facet$flushPendingAtFrameBoundary} after the last window's records land in the buffer,
     * and again defensively at the top of the present path for callers that skip the boundary. No-op when no
     * unified buffer is open (a fallback direct submit already ran).
     */
    void facet$finishFrameBuffer() {
        if (!this.frameBufferOpen
                || (this.deferredFrameActive
                        && this.fullFrameRenderThread != null
                        && !this.fullFrameRenderThread.isCurrentThreadWorker())) {
            return;
        }
        if (this.gpuStalled) {
            this.mainCoalescedPassOpen = false;
            this.commandState.reset();
            this.frameBufferOpen = (false);
            this.frameBufferOwnerThread = null;
            // The discarded recording never reaches the queue, so a W2-16 deferred release owed on it dies
            // with it (the rollback form); recording it into a buffer that is about to be reset would be a
            // barrier for draws that will never exist.
            if (this.funnel.frameTarget instanceof GllessFrameTarget stalledTarget) {
                // #1879: the whole unified recording is discarded, so every owner-state advance it
                // recorded (a first acquire's tracked layout above all) is rolled back first; the
                // deferred-release drop then applies on the rolled-back state, as before.
                facet$rollbackFrameRecording();
                stalledTarget.dropDeferredRelease();
            }
            return;
        }
        closeMainCoalescedPassIfOpen();
        // Main seat for the W2-16 deferred release (q-facet-v040-1032): every window release deferred on the
        // unified-buffer path is recorded here, after the last window's records and before the buffer ends,
        // so a frame pays the release pair once instead of once per window.
        if (this.funnel.frameTarget instanceof GllessFrameTarget gllessTarget) {
            gllessTarget.dischargeDeferredRelease(this.commandBuffer);
        }
        markStage(Stage.UPLOAD);
        this.context.facet$supplyUploadBudgetFrameKey(this.uploadBudgetWindowSerial);
        // Final-form Step 3 / H6: the boundary standalone flush is gone. Copies still pending
        // here were filed after the frame's last in-frame flush point; folding them into this
        // buffer would record them after the draws that read them, and a standalone submit
        // ahead of this frame's own was the old answer. The prelude form leaves them pending:
        // the next frame's head seat (beginCommands) records them ahead of every draw of that
        // frame, so a frame costs one submit for its copies as well as its draws. A caller
        // that cannot wait a frame uses settleUploads, which still submits standalone and
        // waits - the correctness seats never rode the boundary flush.
        // S3 HiZBuild's seat: the fixed template's last stage records here, after the main
        // stage's depth exists and before the buffer ends. The host records the actual
        // MAX-reduction pyramid build into this bracket (D8-a).
        // #1541: close any dynamic rendering instance held open by Lane 3 (e.g. first-person mod gun or
        // mod HUD draw) before Hi-Z compute dispatches, present layout fold barriers, and vkEndCommandBuffer.
        DirectGlFrameBridge.closeConverterRendering(this.commandBuffer);
        markStage(Stage.HIZ_BUILD);
        this.facet$recordHiZBuild();
        var hiZReduction = this.hiZReduction;
        this.hiZReduction = null;
        // The batched path ends the buffer here rather than in submit(), so the frame's GPU-time pair closes here too.
        this.recordFrameEndTimestamp();
        // Fold the direct-present swapchain image transition directly into the frame's own command buffer
        // before vkEndCommandBuffer so direct present needs only ONE command buffer and ONE VkSubmitInfo
        // (eliminating the separate SIMULTANEOUS_USE_BIT transition buffer on the hot path).
        int layoutBeforePresentFold = -1;
        GllessFrameTarget foldedTarget = null;
        // #1608: keep the pinned composite layout through the post read. For this
        // sample presentDirect records the transition after readback instead.
        if (!SKIP_PRESENT && this.funnel.hudFrontFaceReadbackPostFrame < 0L
                && this.funnel.frameTarget instanceof GllessFrameTarget gllessTarget
                && gllessTarget.hasLivePresentBorrow()) {
            int restingLayout = gllessTarget.colorImageLayout();
            if (restingLayout == VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL
                    || restingLayout == VK_IMAGE_LAYOUT_UNDEFINED) {
                long borrowedImage = gllessTarget.colorImage();
                if (borrowedImage != VK_NULL_HANDLE) {
                    try (MemoryStack stack = MemoryStack.stackPush()) {
                        int srcAccess = restingLayout == VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL
                                ? (VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_COLOR_ATTACHMENT_READ_BIT)
                                : 0;
                        int srcStage = restingLayout == VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL
                                ? VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
                                : VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
                        org.lwjgl.vulkan.VkImageMemoryBarrier.Buffer barrier =
                                org.lwjgl.vulkan.VkImageMemoryBarrier.calloc(1, stack);
                        barrier.get(0).sType$Default()
                                .srcAccessMask(srcAccess)
                                .dstAccessMask(0)
                                .oldLayout(restingLayout)
                                .newLayout(org.lwjgl.vulkan.KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR)
                                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                                .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                                .image(borrowedImage);
                        barrier.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
                        BackendCallCounters.noteBarrier();
                        // #1494 K8: the fold's own UNDEFINED-oldLayout barrier on the
                        // borrowed image is a seat G' recording (it discards content).
                        if (restingLayout == VK_IMAGE_LAYOUT_UNDEFINED
                                && Discrim1494PresentProbe.enabled()) {
                            Discrim1494PresentProbe.notePostBeginClear(
                                    Discrim1494PresentProbe.UNDEFINED_BARRIER,
                                    "FrameCoordinator.finishFrameBufferFold");
                        }
                        vkCmdPipelineBarrier(this.commandBuffer, srcStage, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,
                                0, null, null, barrier);
                    }
                    layoutBeforePresentFold = restingLayout;
                    foldedTarget = gllessTarget;
                    gllessTarget.noteColorImageLayout(this.commandBuffer,
                            org.lwjgl.vulkan.KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR);
                }
            }
        }
        // Direct present path: when the frame renders into a borrowed swapchain image, the first
        // submission that touches it waits on the borrow's acquire semaphore - the presentation
        // engine's release of the image is the one ordering fact queue order cannot give. The wait/done
        // pair the frame's submissions used to carry is gone (Stage 2 submit unification): on one
        // queue, submission order already gives that ordering, and no signal array is owed either.
        long[] waitArray = facet$presentAcquireWait();
        int[] stageArray = null;
        long[] signalArray = null;
        if (waitArray != null) {
            stageArray = PRESENT_ACQUIRE_WAIT_STAGES;
        }
        // #1494 K30 P2: the frame colour image's readback at this frame
        // boundary - every window/pass of the frame has been recorded and
        // the frame's buffer ends and is submitted immediately below.
        // The probe gate joins it to the sink joined batch of the same
        // audit interval. Recording only.
        if (this.funnel != null && this.funnel.frameTarget != null
                && Discrim1494PresentProbe.k30ShouldReadbackPostFrame()) {
            int[] k30Pixels = this.funnel.owner.facet$readImageRectangle(
                    this.funnel.frameTarget.colorImage(), 0, 0,
                    this.funnel.targetWidth, this.funnel.targetHeight,
                    this.funnel.frameTarget.colorImageLayout());
            Discrim1494PresentProbe.noteK30PostFrame(0, this.funnel.frameTarget.colorImage(), k30Pixels);
        }
        try {
            check(vkEndCommandBuffer(this.commandBuffer), "vkEndCommandBuffer(frame)");
            this.commandState.end();
            // The flag clears here, where the recording ends - the same seat submitCommands uses. It used to clear
            // at this method's head, as a re-entry guard, and everything recorded between that clear and this end
            // (the upload flush, the HiZ build, the frame-end timestamp) then ran under a flag that already called
            // the buffer closed while it was genuinely still recording: the divergence the R-111 census measured
            // (RM-L2: 109 of 110 closed attempts at the HiZ seat, every one with commandState.recording() true).
            // The re-entry the head clear guarded against is the defensive second call from the present path,
            // which arrives after this call returns and still finds the flag false (Q12-3).
            this.frameBufferOpen = (false);
            this.frameBufferOwnerThread = null;
            if (this.funnel.immediateWindowBusy && !this.recordedImmediateGroups.isEmpty() && this.failImmediateSubmits > 0) {
                this.failImmediateSubmits--;
                throw new IllegalStateException("injected immediate submit failure before queue ownership");
            }
            if (FAIL_SUBMITS_REMAINING > 0) {
                FAIL_SUBMITS_REMAINING--;
                this.reports.record("injected submit failure (" + FAIL_SUBMITS_REMAINING + " left): this submission is not sent");
                throw new IllegalStateException("injected submit failure before queue ownership");
            }
            if (VulkanSubmitFault.shouldFail("fenced")) {
                check(org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST, "vkQueueSubmit (injected)");
            }
            this.facet$submitSlotDeferred(this.commandBuffer, waitArray, stageArray, signalArray);
        } catch (RuntimeException | Error failure) {
            if (foldedTarget != null && layoutBeforePresentFold >= 0) {
                foldedTarget.noteColorImageLayout(layoutBeforePresentFold);
            }
            // #1879: the recording is left pending for the next beginCommands to abandon, so the
            // owner state its acquires advanced goes back to the beginFrame snapshot - restoring
            // only the present-fold note above left a first acquire's tracked layout ahead of the
            // real image, which stayed UNDEFINED while every later acquire self-transitioned.
            facet$rollbackFrameRecording();
            // The submission never reached the queue, so the borrow's acquire wait consumed
            // above is still owed: hand it back (BH1-2), as on the direct submit path.
            if (waitArray != null) {
                this.funnel.frameTarget.facet$restorePresentAcquireWait();
            }
            throw failure;
        }
        // The submission reached the queue: the recording's owner-state advances are now true,
        // so the #1879 rollback snapshot for this frame is spent.
        this.frameRecordingSnapshotArmed = false;
        if (hiZReduction != null) {
            this.context.facet$afterHiZSeedSubmit(hiZReduction);
        }
        facet$noteSubmissionBookkeeping();
    }


    /**
     * {@return the one-element wait array carrying the frame target's borrowed-image acquire semaphore},
     * or null when no borrow's acquire is waiting to be consumed. Consume-on-read at the target: only the
     * first submission built after a borrow sees it, which is exactly the submission that must wait.
     */
    private long[] facet$presentAcquireWait() {
        long acquire = this.funnel.frameTarget.presentAcquireSemaphore();
        return acquire == VK_NULL_HANDLE ? null
                : fillPresentAcquireWait(this.presentAcquireWaitScratch[this.frameSlot], acquire);
    }

    /**
     * The per-slot staging rows {@link #facet$presentAcquireWait()} returns instead of a fresh
     * one-element array per borrowed-present frame (#1822 next53). One row per frame slot, not one
     * shared row: the deferred frame entry keeps the returned array by reference until the shared
     * batch flush reads it, and entries of different slots can be outstanding at once. A slot's row
     * is only rewritten when that slot records again, which beginFrame gates on the slot's previous
     * submission having completed - and completion implies the flush already consumed the row.
     * Within one borrow the value is stable: the target hands the acquire out consume-on-read, and
     * the failure restore re-arms the same semaphore, so a retry after a restore refills the row
     * with the identical handle. A new borrow is only established at frame-open seats, never while
     * an entry referencing the row is still unflushed.
     */
    private final long[][] presentAcquireWaitScratch = new long[FRAME_SLOTS][1];

    /** Refills {@code scratch} with the single acquire handle and returns it, length unchanged. */
    static long[] fillPresentAcquireWait(long[] scratch, long acquire) {
        scratch[0] = acquire;
        return scratch;
    }


    /**
     * The bookkeeping one accepted submission makes true - identical for the direct {@link #submitCommands} submit
     * and the deferred {@link #facet$finishFrameBuffer} one: arena in-flight marking, layout commit, the pending
     * bit, the slot's sequence record, the recorded groups' retirement tags and the reached-queue flags.
     */
    private void facet$noteSubmissionBookkeeping() {
        // OPT-05: the arena slot that holds this frame's immediate geometry is now in flight, and may not be reset
        // until a wait confirms the submission completed. Recorded here rather than at the wait, because a submit
        // that never reaches the queue must not hold a slot, and an abandon after a successful submit must.
        if (this.frameArena != null) {
            // The sequence increments a few lines below, where the slot's own record is armed; the value this
            // submission will take is the current one plus one.
            this.frameArena.submitted(this.arenaFrameId, this.scheduler.submitSequence() + 1);
        }
        // #1494: this submission is only QUEUED into the context's deferred batch here - the queue has
        // not accepted it yet, and entries queued earlier in the same batch (one-shot buffers opened in
        // beginCommands) execute before it. Committing this buffer's layout recording now would apply
        // its transitions ahead of those earlier entries, so the foreign-layout ledger's confirmed fact
        // would end in the order commits happened rather than the order the queue executes - the
        // mirrored VUID-01197 pair the pause-open leg measured (a barrier declaring
        // COLOR_ATTACHMENT_OPTIMAL over an image already in SHADER_READ_ONLY_OPTIMAL, and the reverse
        // one second later). The batch flush (VulkanContext.facet$flushBatchedSubmits and the async
        // present detach paths) commits every entry's recording in batch order at the point the batch
        // is submitted, which is the one place commit order and queue order coincide; a refused submit
        // throws before this line, leaving the recording pending for the batch failure path to abandon.
        // The named targets' recorded transitions become fact at the same point and by the same rule
        // (audit-vulkan-core E2): their registry layout is what the last accepted submission left, never
        // what a recording merely drew into a buffer that may still be abandoned.
        this.funnel.targetRegistry.commitNamedTargetLayoutRecording(this.commandBuffer.address());
        this.submissionPending = (true);
        // OPT-08: the submission belongs to a slot and carries a sequence. The slot's fence is what makes its
        // buffer reusable, and the sequence watermark is what releases the resources this submission still names -
        // not "some wait succeeded", which is what a single-frame renderer could get away with.
        this.scheduler.noteSubmitted(this.frameSlot);
        SubmitTrail.note(SubmitTrail.FRAME, this.scheduler.submitSequence(), this.frameSlot);
        this.commandState.submitted();
        for (ImmediateGroup group : this.recordedImmediateGroups) {
            this.funnel.immediateStatistics.addImmediateSubmittedBatches(group.batches);
            // This submission is the newest one that can still name the group's arena bytes: its mesh may be
            // freed exactly when the watermark covers this sequence and not before.
            group.retireSequence = this.scheduler.submitSequence();
            this.retiredImmediateGroups.add(group);
        }
        this.recordedImmediateGroups.clear();
        this.frameSubmitReachedQueue = (true);
        this.setLastFrameReachedQueue(true);
        // The C-03 arm census's submit seat: this frame's buffer reached the queue,
        // the fact the per-frame pairing (draws / opener / present) turns on.
        Lane3ArmCensus.noteFrameSubmitted(this.frameId);
    }

public void setLastFrameReachedQueue(boolean reached) {
            // Temporary probe (2026-10-15): the present skips every frame with "no completed frame waiting" even though
            // the pass-submission counter shows frames being submitted, so the question is whether this setter is ever
            // called with true at all. Bounded to a dozen lines.
            if (reached && facet$lastFrameReachedQueueLogs++ < 12) {
                System.out.println("[Facet] FACET_FRAME_QUEUED reached=true call=" + facet$lastFrameReachedQueueLogs
                        + " presentHookCalls=" + FrameCoordinator.this.presentHookCalls);
            }
            FrameCoordinator.this.lastFrameReachedQueue = reached;
            if (reached) {
                FrameCoordinator.this.queuedFrameId = FrameCoordinator.this.recordingFrameId();
            }
        }


    /**
     * The slot-wait decision point's fallback counters (Stage 2): every {@code waitForSlot} call that
     * actually waits on a pending submission is one attempt, confirmed by the timeline wait (fast) or
     * by the fence wait it falls through to (fallback). Counting only - rendering behaviour is unchanged.
     */
    static final FallbackPaths.Handle TIMELINE_WAIT_PATH =
            FallbackPaths.register(FallbackPaths.SYNC_TIMELINE);

    long commandPool;

    VkCommandBuffer commandBuffer;

    long fence;

    long frameIndex;

    /** The arena's own frame counter: advanced at every frame boundary, world pass or not. */
    long arenaFrameId;

    /** Whether a world snapshot ran since the last frame boundary, so the menu-only resets know to stay out. */
    boolean frameSnapshotSinceBoundary;

    long readbackBuffer;

    /** One slot per remembered draw; 32 covers a frame's visible sections at a typical render distance. */
    static final int READBACK_SLOTS = 32;

    /** The diagnostic copy's size: one whole block per remembered draw, and the range the guard must cover. */
    static final int READBACK_COPY_BYTES = 64;

    /** Whether the copy for each slot was actually issued; a refused slot's block is stale, not sampled data. */
    final boolean[] readbackValid = new boolean[READBACK_SLOTS];

    /** The region each remembered draw belongs to; the offsets alone cannot say which arena to read. */


    long readbackMemory;

    long readbackMapped;

    /**
     * The frame the renderer last finished, for diagnostics that run outside it (the swapchain's flicker sampler).
     * <p>
     * The pair the sampler compares is two presents, and a present is not a frame: the loading screen presents hundreds
     * of frames before the world exists. Without this number a census line cannot be tied to either frame of the pair,
     * which is exactly the correlation the sky band needs.
     */
    static volatile long lastFinishedFrameId;

    boolean submissionPending;

    VulkanCommandBufferState commandState;

    final java.util.List<ImmediateGroup> recordedImmediateGroups = new java.util.ArrayList<ImmediateGroup>();

    int failImmediateSubmits;

    /** Frame-boundary flush failures so far; the first few records carry the stack (see the catch). */
    int frameBoundaryFlushFailures;


    /** Restricted to the small validation scene, so retry is exercised after a real batch was accepted. */
    public void injectImmediateSubmitFailure(int count) {
        if (!HarnessConfig.bool("commandBufferTargets", false) || count < 0 || count > 1)
            throw new IllegalArgumentException("submit failure injection requires the target acceptance fixture");
        this.failImmediateSubmits = count;
    }


    /**
     * {@return whether this frame's recordings are being coalesced into one open frame buffer}.
     * <p>
     * An immediate window's groups are recorded into the open unified buffer and the submission happens at the
     * frame boundary, so the execution counters cannot advance at a bind the way they do on the direct path. A
     * validation client has to read this to assert the right contract instead of encoding one mode's timing as
     * the rule.
     */
    public boolean facet$unifiedFrameBuffer() {
        return !this.gpuStalled;
    }


    /**
     * Whether the shared images are currently handed to Vulkan. The round trip is per *frame*, not per pass: the
     * terrain is drawn by three passes in a row and handing the images back between them costs a full colour copy
     */
    /** CPU time spent inside the GL/Vulkan handoff, so the debug overlay can show what the round trip costs. */
    long handoffNanos;

    long handoffSamples;

    long handoffWorstNanos;

    int frameOpens;

    int frameCloses;


    /** Timestamp queries: two per render pass, so the debug overlay can show real terrain times under Vulkan. */
    static final int TIMESTAMP_SLOTS = 320;

    /**
     * Labelled single timestamps along the last command buffer (queries {@code MARK_BASE..}), written only while the
     * GPU pass report collects: the delta between two marks is the GPU time of the commands recorded between them -
     * barriers and clears included, which no pass bracket owns.
     */
    static final int MARK_BASE = 64;

    static final int MARKS = 240;

    int gpuMarkCount;

    final String[] gpuMarkLabels = new String[MARKS];

    String gpuMarkTimeline = "";


    /** Writes a labelled GPU mark when the GPU pass report is collecting; otherwise nothing. */
    void gpuMark(String label) {
        if (this.timestampPool == 0L || !this.timestampsUsable || this.gpuMarkCount >= MARKS
                || !org.soutalab.facet.vulkan.GpuPassTimingReport.enabled() || this.commandBuffer == null) {
            return;
        }
        // R-101: a mark against a buffer that is not recording is
        // VUID-vkCmdWriteTimestamp-commandBuffer-recording. The R-111 form is to
        // refuse it here and file the attempt on the funnel's counter, not to
        // write and let validation find it.
        if (!this.commandState.recording()) {
            this.funnel.timestampClosedAttempts++;
            this.funnel.facet$noteClosedRecordAttempt("gpuMark");
            return;
        }
        this.gpuMarkLabels[this.gpuMarkCount] = label;
        vkCmdWriteTimestamp(this.commandBuffer, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, this.timestampPool,
                facet$timestampPoolBase() + MARK_BASE + this.gpuMarkCount);
        this.gpuMarkCount++;
    }

    int windowTimestampCount;

    long windowGpuMainNanos;

    long windowGpuOffNanos;

    long windowGpuMaxNanos;

    int windowGpuCount;

    /**
     * The slot that measures the whole frame's GPU time, from the start of the command buffer to its end.
     * <p>
     * The terrain passes and the immediate window together account for under two milliseconds on the integrated GPU
     * while the frame takes nine, so the question the per-pass numbers cannot answer is whether the GPU is busy for
     * the rest or idle while the host waits. This one pair answers exactly that.
     */
    static final int FRAME_TIMESTAMP_SLOT = (TIMESTAMP_SLOTS / 2) - 2;

    long timestampPool;


    /**
     * The pipeline-statistics instrument's queries per frame slot (item 359). Eight is headroom, not an
     * invariant: a frame records three passes by default, four with the cutout split, and the shadow view
     * records through the same loop - so the count is not derived from {@link #MAX_UNIFORM_PASSES}, which
     * bounds uniform blocks, not passes. A pass that finds no free query is counted in
     * {@link #statisticsDroppedPasses}, never silently skipped.
     */
    static final int STATS_PER_SLOT = 8;

    /** The statistics pool: a query type of its own, so it cannot share the timestamp pool. */
    long statisticsPool;

    /** Queries written per frame slot in that slot's current recording, and the bitmask of those already read. */
    final int[] statisticsSlotCounts = new int[FRAME_SLOTS];

    final int[] statisticsSlotConsumed = new int[FRAME_SLOTS];

    /** Per-slot flag tracking whether that slot's slice of {@link #statisticsPool} is currently reset and clean. */
    final boolean[] statisticsSlotReset = new boolean[FRAME_SLOTS];

    /**
     * Returns whether a slot's slice of {@link #statisticsPool} requires {@code vkCmdResetQueryPool} at frame begin.
     * Skips the reset when statistics collection is disabled and no query was written in the slot's previous recording.
     */
    static boolean shouldResetStatisticsQueryPool(boolean statsEnabled, int writtenInPrevRecording, boolean slotReset) {
        return writtenInPrevRecording > 0 || (statsEnabled && !slotReset);
    }

    /** Per-slot, per-query snapshots taken at record time: the pass and its charge. */
    final String[][] statisticsSlotPasses = new String[FRAME_SLOTS][STATS_PER_SLOT];

    final long[][] statisticsSlotCharges = new long[FRAME_SLOTS][STATS_PER_SLOT];

    /** The open query's accumulated unsorted budget charge, summed as its batches are charged. */
    long statisticsChargeAccum;

    /** Window (since the last printed line) and cumulative totals, per pass; see TerrainStatisticsReport. */
    final java.util.Map<String, long[]> statisticsWindowTotals =
            new Reference2ObjectOpenHashMap<>();

    long statisticsWindowStartFrame = -1L;

    long statisticsLastPrintFrame = -1L;

    long statisticsSamples;

    long statisticsDroppedPasses;

    long statisticsDroppedSamples;

    long statisticsReadFailures;

    /** The immediate window pass's last measured GPU time, in nanoseconds. */
    long immediatePassGpuNanos;

    boolean immediatePassTimed;

    /** The whole frame's last measured GPU time, in nanoseconds, and whether this frame recorded it. */
    long frameGpuNanos;

    boolean frameGpuTimed;

    /** Whether this frame's end timestamp has been written, so a frame that takes both end paths writes it once. */
    boolean frameEndTimestampWritten;

    /**
     * The part of the frame's GPU time that happens before the first pass starts and after the last one ends.
     * <p>
     * The passes are timed, and so is the whole frame; the difference between those two numbers is what the integrated
     * GPU spends outside any pass, and it is several milliseconds there. Splitting it into "before the first draw" and
     * "after the last draw" says whether it is the handoff and acquire at the head of the frame or the composite and
     * present preparation at its tail - two different problems with different fixes.
     */
    long frameHeadNanos;

    long frameTailNanos;

    float timestampPeriod = 1.0f;

    /** Bitmask for {@code VkQueueFamilyProperties.timestampValidBits} (e.g. 36-bit on Intel Gen9.5). */
    long timestampMask = ~0L;

    // The GPU pass timings are reported by GpuPassTimingReport, which owns the format and the interval.
    boolean timestampsUsable;

    /** Returns the unsigned bitmask for a queue family's {@code timestampValidBits}. */
    public static long timestampMaskForBits(long validBits) {
        if (validBits <= 0L) {
            return 0L;
        }
        return validBits >= 64L ? ~0L : (1L << validBits) - 1L;
    }

    /**
     * Computes an unsigned wrap-safe timestamp delta in ticks under {@code mask}.
     * Rejects backward or corrupt timestamps whose unsigned delta reaches half the counter range.
     *
     * @return non-negative tick delta, or {@code -1L} when invalid
     */
    public static long timestampDeltaTicks(long start, long end, long mask) {
        if (mask == 0L) {
            return -1L;
        }
        long delta = (end - start) & mask;
        long halfRange = (mask >>> 1) + 1L;
        return Long.compareUnsigned(delta, halfRange) >= 0 ? -1L : delta;
    }

    /**
     * Forces the no-timestamp path, so the behaviour on a device whose queue cannot record timestamps can be measured
     * on hardware that can: {@code -Dfacet.vulkan.forceNoTimestamps=true}.
     */
    static final boolean FORCE_NO_TIMESTAMPS = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.forceNoTimestamps");

    /**
     * PR-3 probe ({@code -Dfacet.debug.probes=facet.vulkan.singleBoundaryUploadFlush=true}, default on since final-form Step 1, its mid-frame flush seats deleted):
     * while the unified frame buffer is open, the mid-frame {@code flushUploads()} calls in
     * {@link #submitCommands()} and in the Lane 1 descriptor sync are skipped, so the frame's copies go
     * out as the single boundary flush inside {@link #facet$finishFrameBuffer()} - which submits them
     * ahead of the frame buffer on the same queue, preserving the ordering the per-window flushes used
     * to state separately. The upload ring's own pressure path keeps its mid-frame flush either way
     * (it lives in the reserve seat, not in these callers), and the direct-submit fallback
     * ({@code !frameBufferOpen}) flushes exactly as before.
     */
    static final boolean SINGLE_BOUNDARY_UPLOAD_FLUSH =
            true;

    final Reference2ReferenceMap<String, Long> passTimings = new Reference2ReferenceOpenHashMap<>();

    /**
     * The pack route's per-stage timings, under the pack pipeline's own stage names ({@code shadow} /
     * {@code gbuffers}): the same last-measured-value persistence as {@link #passTimings}, keyed by name
     * because one subpass object serves both stages in a frame and cannot name them apart.
     */
    final java.util.Map<String, Long> packPassTimings = new java.util.LinkedHashMap<>();

    int readbackSlots;

    long readbackOffset;

    final Reference2ReferenceMap<Integer, String> timestampPasses = new Reference2ReferenceOpenHashMap<>();

    /** Which pack stage each live timed slot belongs to, for the slots the pack route armed. */
    final java.util.Map<Integer, String> timestampPackPassNames = new java.util.HashMap<>();


    /** The offset of the recording frame slot's query range within the timestamp pool. */
    int facet$timestampPoolBase() {
        return this.frameSlot * TIMESTAMP_SLOTS;
    }

    /**
     * Per-submission snapshots of the timing state above, and which of them a readback may consume.
     * The live accumulators are moved into a snapshot at submit time and restart empty; the readback
     * consumes a snapshot only once the scheduler confirms its submission. See TerrainTimingReadback
     * for why reading the live state instead filed zero for every frame.
     */
    final TerrainTimingReadback timingReadback = new TerrainTimingReadback();

    /** The readback's census: snapshots consumed, and timestamp slots a consumed read found unavailable. */
    long timingSnapshotsRead;

    /**
     * Owner scratch for the timing drain (prodvanilla-1207, O1-011 residue): the drain used to
     * allocate two LinkedHashMaps per consumed snapshot, one more for the marks timeline, and a
     * long[] per statistics query - every frame, unconditionally, on the frame's own path. The
     * maps' contents are folded into the persistent timing maps inside the same drain call and
     * never escape it, and the decode target is consumed before the next query is decoded, so
     * coordinator-owned scratch cleared at each use is behaviour-identical. The drain runs only
     * on the render thread from beginFrame and never re-enters, so the sharing is safe.
     */
    // Primitive values: the drain folds every measured slot into these by name, and the boxed
    // merge paid a Long.valueOf plus a Long::sum result per slot per frame. addTo sums in place
    // with no box; the linked form keeps first-seen name order for the putAll into the persistent
    // maps exactly as the LinkedHashMap scratch did.
    final Object2LongLinkedOpenHashMap<String> framePackNanosScratch = new Object2LongLinkedOpenHashMap<>();

    final Object2LongLinkedOpenHashMap<String> frameNativeNanosScratch = new Object2LongLinkedOpenHashMap<>();

    final java.util.Map<String, long[]> markLabelScratch = new java.util.LinkedHashMap<>();

    final long[] statisticsDecodeScratch = new long[TerrainStatisticsReport.COUNTERS];

    long timingSlotsUnavailable;

    boolean readbackPending;

    boolean readbackDone;

    /** A completed frame's content is in the shared image and has not been presented yet. */
    boolean lastFrameReachedQueue;

    /** The frame identity whose work was last queued, so a present can say how far behind the game it is. */
    long queuedFrameId = -1L;

    /** Per-frame present calls that arrived, and why the last one did not present. */
    int presentHookCalls;

    // The swap-point accounting (swapPoint*) lives in PresentSwapchain with the present path it
    // measures (item 704, R3 candidate 2 carried out with the R10 extraction).
    /**
     * The last {@link #DISTRIBUTION_SAMPLES} durations of the two frame costs that decide the interval but are invisible
     * in the render brackets: the swap-point image path (frame image to swapchain blit plus the wait for the frame's
     * completion) and the time from a submission reaching the queue to its fence being confirmed. Totals cannot answer
     * "what does a steady-state frame pay" - the load phase dominates them - so the summary reports p50/p95/worst of
     * both.
     */
    static final int DISTRIBUTION_SAMPLES = 512;

    final long[] submitToFenceRing = new long[DISTRIBUTION_SAMPLES];

    int submitToFenceRingAt;

    int submitToFenceRingCount;

    /** When the current slot's submission reached the queue, for the submit-to-fence measurement. */
    final long[] slotSubmitNanos = new long[FRAME_SLOTS];

    void facet$noteSubmitToFence(int slot, long nanos) {
        if (nanos <= 0L) {
            return;
        }
        this.submitToFenceRing[this.submitToFenceRingAt] = nanos;
        this.submitToFenceRingAt = (this.submitToFenceRingAt + 1) % DISTRIBUTION_SAMPLES;
        if (this.submitToFenceRingCount < DISTRIBUTION_SAMPLES) {
            this.submitToFenceRingCount++;
        }
    }


    /** {@return "p50/p95/worst" in milliseconds over the ring, or "n/a" when nothing was sampled}. */
    static String facet$distribution(long[] ring, int count) {
        if (count <= 0) {
            return "n/a";
        }
        long[] copy = java.util.Arrays.copyOf(ring, count);
        java.util.Arrays.sort(copy);
        long p50 = copy[(int) (count * 0.50)] / 1000000L;
        long p95 = copy[Math.min(count - 1, (int) (count * 0.95))] / 1000000L;
        long worst = copy[count - 1] / 1000000L;
        return p50 + "/" + p95 + "/" + worst + " n=" + count;
    }

    /** Bounded probe counter for the frame-queued setter. */
    int facet$lastFrameReachedQueueLogs;


    /**
     * Token of the device-wide wait in progress, and the token whose wait has returned. Per-call rather than one
     * shared flag: a late watchdog must be able to tell "my wait is still running" from "a later wait is running now"
     * (audit A05).
     */
    long deviceWaitFinishedToken = -1L;

    final Object deviceWaitLock = new Object();


    /** The submission domain's counters (refactoring plan R2). */
    final SubmissionStatistics submissionStatistics = new SubmissionStatistics();



    /** The frame slots, their completion epochs and the retirement rules (refactoring plan R6). */
    final FrameSubmissionScheduler scheduler = new FrameSubmissionScheduler();


    /** Set when a wait timed out: no further recording or submission happens until the renderer is rebuilt. */
    boolean gpuStalled;


    /**
     * Marks the device stalled and says where from, once.
     * <p>
     * The stall is permanent - nothing clears it, by design, because the resources it protects may still be owned by a
     * command buffer that never completed. It happened on a mid-run resize and left the present path declining with
     * "no frame target, or stalled" for the rest of the session (presentedFromVulkan frozen at 355), so which of the four
     * places set it is the fact the fix needs.
     */
    void noteStalled() {
        if (!this.gpuStalled) {
            this.gpuStalled = true;
            StackTraceElement[] stack = new Throwable().getStackTrace();
            String where = "unknown";
            // The first frame outside this class says which caller's path reached the latch; the first frame inside
            // it says which of the ten noteStalled() sites did. Recording only the outer one hid the site - measured
            // on the loading screen's font path, where the outer frame was the font submit and the site was not the
            // window-flush catch it was first read as.
            String site = "unknown";
            for (StackTraceElement frame : stack) {
                if (isSeatClass(frame.getClassName())) {
                    if (site.equals("unknown") && !"noteStalled".equals(frame.getMethodName())) {
                        site = frame.getMethodName() + ':' + frame.getLineNumber();
                    }
                    continue;
                }
                where = frame.getClassName() + '.' + frame.getMethodName() + ':' + frame.getLineNumber();
                break;
            }
            this.submissionStatistics.setStallOrigin(where + " via " + site);
            // The last submissions ride along (item 414, hole 3): the counters alone print at teardown, and the
            // teardown that detects a loss throws before its own print - the stall line is the record that
            // survives, so it carries the trail and both sequence watermarks with it.
            System.out.println("[Facet] FACET_STALL site=" + where + " latchSite=" + site
                    + " target=" + this.funnel.targetWidth + "x"
                    + this.funnel.targetHeight + " frameId=" + this.frameId + " frameTargetNull=" + (this.funnel.frameTarget == null)
                    + " presentSkipReason=[" + this.funnel.presentSkipReason + "]"
                    + " submitSequence=" + this.scheduler.submitSequence()
                    + " completedSubmitSequence=" + this.scheduler.completedSubmitSequence()
                    + " " + SubmitTrail.describe());
        }
        this.submissionStatistics.noteStalledStops();
    }

    /** One-shot count for the injected device-lost fence result. */
    int injectedDeviceLosses;

    /**
     * The immediate path's vertex and index memory for the frame being recorded (OPT-05).
     * <p>
     * One arena, suballocated per group, instead of two {@code VkBuffer}/{@code VkDeviceMemory}/{@code map} pairs per
     * group (BH-28). Created on the first group of the first frame that needs it, so a run that never draws an
     * immediate batch pays nothing. A group that does not fit even at the arena's cap promotes itself to buffers it
     * owns rather than being dropped, and the arena's own counters say how often that happened.
     */
    VulkanFrameArena frameArena;

    /** {@code -Dfacet.vulkan.skipPresent=true}: record and submit, never present (isolation for the Wayland fault). */
    static final boolean SKIP_PRESENT = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.skipPresent");

    /**
     * A real frame identity (audit S11).
     * <p>
     * The per-frame window budget used to be reset by {@code updateTimings}, which is called on every fence wait - so a
     * frame with three flushes had its budget reset three times and "sixteen windows per frame" could not be demonstrated
     * at all. The identity is incremented at the camera boundary, which fires exactly once per frame, and the counters are
     * reconciled there rather than on a flush.
     */
    volatile long frameId;

    /**
     * The upload budget's window serial (issue #955): advanced once per frame at the swap-point
     * boundary flush, which fires in the menu and on the loading screen as well as in a world.
     * The budget window used to be keyed by {@link #frameId}, but that counter advances only at
     * the world snapshot boundary ({@link #advanceFrameIdAtSnapshot()}), so before a world loads
     * the key sat at 0 forever, the window never rolled, and every deferrable texture upload
     * past the first window's budget starved permanently - the start screen's logo and widgets
     * mirrors stayed uninitialised (alpha 0) and the alpha test discarded the whole GUI while
     * the panorama, uploaded through other paths, presented normally. Keying the window by this
     * serial keeps the one-window-per-frame shape in a world (the phase shifts from the camera
     * boundary to the swap point) and rolls it every presented frame outside one.
     */
    long uploadBudgetWindowSerial;

    /**
     * How often every mirror is marked stale, in frames. Zero means never.
     * <p>
     * Now zero. The periodic invalidation existed because some textures - the light map above all - were updated through
     * paths the upload hooks could not reach, so the mirror had to be re-read from OpenGL to stay current. Those paths
     * are announced now (the DynamicTexture hook and the int[] TextureLoader hook both hand the pixels over), so the
     * only thing the periodic refresh still did was force a GL readback of the 16x16 light map on the frames where it
     * had not changed: measured 2.30 ms/frame on Intel and 0.31 on AMD, all of it native blocking, because
     * glGetTexImage waits for the GPU rather than for the bytes.
     * <p>
     * Measured with it off: Intel p50 31.18 -> 28.66/28.89 ms, AMD 16.05 -> 16.12 ms, stale 0.00 ms/frame on both, and
     * the image is identical to the default (mean absolute difference 0.0000, 5-7 pixels above one step on both GPUs).
     * The 0.0169 seen between two runs of this setting is the path-dependent batch variation measured separately, not a
     * staleness error.
     */
    static final int MIRROR_REFRESH_FRAMES =
            org.soutalab.facet.core.FacetDebugFlags.probeInt("facet.vulkan.mirrorRefreshFrames", 0).intValue();

    int mirrorRefreshCounter;

    int mirrorRefreshes;

    /**
     * Whether this frame's submission actually reached the queue.
     * <p>
     * Set by {@code submitCommands} on a successful {@code vkQueueSubmit} and cleared when a frame opens, so reading it
     * before {@code endFrame} answers "did this frame hand the images over" - which is the question the audit's item E
     * needs answered. It is deliberately not {@code submissionPending}: that flag belongs to GPU-idle bookkeeping and is
     * cleared by the idle wait before {@code endFrame} runs, which is why using it there refused to end every healthy
     * frame.
     */
    boolean frameSubmitReachedQueue;

    /**
     * Groups whose draws are already recorded but whose command buffer may still be in flight.
     * <p>
     * Destroying the mesh buffers immediately after recording them is a use-after-free as far as the GPU is
     * concerned: the handoff submits later in the same pass, so the buffers must outlive it. Keeping one frame's
     * worth and releasing it at the next flush is enough, because a pass only starts after the previous one signalled.
     */
    final java.util.List<ImmediateGroup> retiredImmediateGroups = new java.util.ArrayList<ImmediateGroup>();


    /**
     * Whether the stall latch has closed this backend (item 416): once it has, no draw can be recorded, and
     * the native draw entry in the Forge layer reads this to skip a draw instead of failing the frame over a
     * refusal the latch already explains. The latch never clears, by design - the resources it protects may
     * still be owned by a command buffer that never completed.
     */
    public boolean facet$isGpuStalled() {
        return this.gpuStalled;
    }


    /**
     * Flushes the frame's pending work at the frame boundary, which the pure-native path never reaches otherwise.
     * <p>
     * Measured 2026-10-15 (legs {@code gv-cohort-fix154} and {@code gv-cohort-fix155}): the client loads a world and
     * runs frames - {@code FACET_SWAPPOINT calls=159900} at the game's own swap point - yet
     * {@code FrameCoordinator.submitCommands} is never entered (its bounded entry probe printed nothing) and
     * {@code setLastFrameReachedQueue(true)} is never called, so every present skips with "no completed frame
     * waiting" and nothing is ever shown.
     * <p>
     * The reason is the trigger: the pending work is flushed by {@code flushPendingBeforeGlDraw}, which fires at GL
     * draw and bind boundaries ({@code bindTexture} and friends) and from {@code applyDerivedProjection}. A GL-less
     * frame crosses none of those, so its immediate work stays pending forever and no submission is ever made. The
     * swap point is the boundary that <em>does</em> fire once per frame in both paths, so the flush is offered here
     * for that caller.
     */
    public void facet$flushPendingAtFrameBoundary() {
        // The tail instrument's render/flush stage boundary (q-facet-v040-1735):
        // the swap point is where the frame's rendering stage ends, and this
        // flush is its first act. A no-op unless a tail interval is open and
        // the instrument is armed.
        FrameBudgetTimings.tailStageSwapStarted();
        // M-6 wired (FL-1 F-5): the frame-boundary drain records into the single flush census.
        // The body's drain goes through flushPendingBeforeGlDraw directly (not the stamped
        // funnel), so this entry note is the drain's only census record - no double count.
        long flushStartedNanos = System.nanoTime();
        try {
            facet$flushPendingAtFrameBoundaryBody(flushStartedNanos);
        } finally {
            long boundaryNanos = System.nanoTime() - flushStartedNanos;
            if (boundaryNanos > 50_000_000L && this.boundarySlowPrints < SLOW_FRAME_PRINT_LIMIT) {
                this.boundarySlowPrints++;
                System.out.println("[Facet] FACET_BOUNDARY_SLOW millis=" + (boundaryNanos / 1_000_000L)
                        + " frame=" + this.frameId);
            }
        }
    }

    void facet$flushPendingAtFrameBoundaryBody(long flushStartedNanos) {
        // The upload budget window rolls here, once per presented frame in every path (menu,
        // loading, world): see uploadBudgetWindowSerial. Incrementing at the boundary head
        // attributes this boundary's own flushes to the new window, so the window spans
        // boundary to boundary.
        this.uploadBudgetWindowSerial++;
        this.funnel.fog.tracePeriodically(this.frameId);
        try {
            // The present-point drain for targets other than the bound one (white loading screen,
            // WHITESCREEN-DIAG-2026-12-04 seat B; verdict WHITESCREEN-LEG-VERDICTS-2026-12-04).
            // The loading screen renders into its own framebuffer and then blits that framebuffer's
            // colour texture onto the default target; the blit samples the off-target's published
            // mirror, and the mirror is only filled when the off-target's queued window is served.
            // Inside launchIntegratedServer's polling loop no frame lifecycle runs - neither
            // captureWorldSnapshot nor facet$frameBoundary is reached - so the only seat that can
            // serve the loading identity's window before the blit draws is this swap point, and it
            // must run BEFORE the bound target's flush below: served after it, the blit has already
            // sampled the still-empty mirror and presented a white quad for that cycle. The drain
            // is the same BH-15 serve the frame boundaries use (a pass of the target's own, through
            // the registry's bind seat, the frame's bind restored), and it is a no-op when no other
            // target has queued groups, so a normal frame's boundary is unchanged apart from the
            // other targets' groups being served at the swap point of the frame that accepted them
            // instead of at the next frame boundary. Its failure degrades to the pre-drain
            // behaviour for this cycle and is recorded, rather than taking the whole boundary
            // flush (and its finishFrameBuffer) down with it.
            try {
                this.funnel.facet$drainUnflushedTargetGroups();
            } catch (RuntimeException | LinkageError error) {
                this.reports.record("present-point target drain failed: " + error);
            }
            // The boundary's own flush is the frame-end trigger for the window census.
            this.funnel.pendingWindowTrigger = FramePassTimings.WINDOW_TRIGGER_FRAME_END;
            this.funnel.flushPendingBeforeGlDraw();
            this.funnel.facet$applyPendingRawWrites();
            // After the frame's own recording and inside the still-open frame buffer: N bind+draw calls on a real mesh,
            // which is the only way to price the command itself without the rest of the frame in the way.
            this.funnel.facet$runDrawBench();
            this.funnel.facet$debugMirrorRequest();
            // The last window's records just landed in the frame buffer; end and queue it before the batch flush
            // sends the frame's work to the driver in logical order.
            // The frame's wall clock split. A sampling profiler cannot see a thread that is waiting, and the gap to the
            // reference is larger than the CPU the samples account for, so the boundary reports the three parts it can
            // name: the recording (already bracketed), this submit, and the slot wait at the next frame's start.
            if (Lane2ImmediateRecorder.FRAME_SIGNATURE) {
                // Close off the frame's signature: a frame that hashes the same as the previous one repeated its batch
                // traffic exactly, which is the condition a cached recording would have to detect. Gated with the hash
                // itself: with the hash off both values stay zero, and counting "0 == 0" as a repeat would report every
                // frame as identical.
                this.comparedFrameSignatures++;
                if (this.frameBatchSignature == this.previousFrameBatchSignature && this.frameBatchSignature != 0L) {
                    this.identicalFrameSignatures++;
                }
                this.previousFrameBatchSignature = this.frameBatchSignature;
                this.frameBatchSignature = 0L;
            }
            this.funnel.facet$executeNativePasses(NativePassRegistry.PassStage.BEFORE_PRESENT);
            long finishStart = System.nanoTime();
            this.owner.facet$finishFrameBuffer();
            long finishNanos = System.nanoTime() - finishStart;
            this.boundarySubmitNanos += finishNanos;
            FrameBudgetTimings.addSubmit(finishNanos);
            // The tail instrument's flush/present stage boundary
            // (q-facet-v040-1735): the boundary submit just completed, so the
            // flush stage ends here and the present stage begins.
            FrameBudgetTimings.tailStageSubmitDone();
            this.boundaryFrames++;
            if (this.boundaryFrames % 600 == 0) {
                // Periodic telemetry is opt-in (PeriodicLog, default off); counters reset either way.
                if (PeriodicLog.enabled()) {
                    FacetLogLimiter.emit("[Facet] FACET_BOUNDARY_SPLIT frames=" + this.boundaryFrames
                            + " submitMillisPerFrame=" + (this.boundarySubmitNanos / 1_000_000L / 600L)
                            + " slotWaitMillisPerFrame=" + (this.slotWaitNanos / 1_000_000L / 600L));
                }
                this.boundarySubmitNanos = 0L;
                this.slotWaitNanos = 0L;
                this.boundaryFrames = 0;
            }
            // Batched frame submissions reach the queue here at the latest: the frame's recordings are queued in
            // order, and the boundary is the last ordering point before the present's own submit (which also
            // flushes). A no-op when nothing is batched.
            // S5-D1 (change B): while the frame target holds a live present borrow and the present is not
            // skipped, this flush is held instead - the batch stays pending and the direct present's own
            // flush submits the frame's entries and the final transition as one vkQueueSubmit. The two
            // calls are consecutive in the same mixin hook, so nothing observes the batch in between; a
            // present that is then gated off leaves the batch for the next natural flush point, and every
            // observer of a submission flushes first. Swapchain destruction flushes before it drains
            // (VulkanSwapchain.delete), so a held batch never outlives the images it names. The retired
            // cleanups below keep their order: their firing is sequence-gated, not flush-gated.
            boolean holdBatchForPresent = !SKIP_PRESENT
                    && this.funnel.frameTarget instanceof GllessFrameTarget gllessTarget
                    && gllessTarget.hasLivePresentBorrow();
            if (!holdBatchForPresent) {
                this.context.facet$flushBatchedSubmits(VulkanContext.FlushSubmitCaller.PRESENT);
            }
            // Deferred pipeline/pool teardowns run here rather than in a mid-frame wait: this is the point where the
            // frame's recording has been ended and submitted, so nothing can still name the old pipeline, its pools
            // or its layouts. Running them from waitForIdle measured worse (leg uniE8: 117 VUIDs of VkPipeline
            // destroyed while a recording lived), which is why the drain moved to this boundary.
            if (!this.frameBufferOpen && !this.funnel.immediateWindowBusy && !this.commandState.recording()) {
                // The pending-retirement checkpoint's fallback seat (T3 design section 2.3): a frame
                // whose batch was empty never passes through the post-flush hook, so the ledger would
                // stall on menu screens. When the boundary flush did run, the hook already drained
                // and this is a no-op on an empty ledger; while S5-D1 holds the batch for the direct
                // present the pending batch is observable here and the checkpoint must not fire -
                // the stamp would name a submission the queue has not accepted (INV-1b).
                // The Lane 1 store's deferred frees are collected by the terrain frontend at its
                // own frame seat; nothing else has pending retirements at this boundary.
                this.context.facet$runRetiredCleanups();
                // The slab retire list's per-frame drain sits at the same seat, under the same guard: its
                // only other exit hangs off waitForIdle, which no frame boundary calls, so a burst's worth
                // of retired slab buffers starved there while steady rendering ran (the drain inside the
                // context gates each entry on the submission sequence, because this boundary is not a
                // queue-idle point).
                this.context.facet$drainRetiredSlabBuffers();
            }
        } catch (RuntimeException | LinkageError error) {
            // A failed flush must not stop the frame: the queued work keeps its owner and the next boundary retries.
            // The first three failures record the full stack: a message-only record left the PR #502
            // regression's seat unreadable from its log (an AIOOBE naming no array, every frame from
            // frame 1), and an unbounded stack per frame would exhaust the bounded report log instead.
            this.frameBoundaryFlushFailures++;
            if (this.frameBoundaryFlushFailures <= 3) {
                java.io.StringWriter trace = new java.io.StringWriter();
                error.printStackTrace(new java.io.PrintWriter(trace));
                this.reports.record("frame-boundary flush failed: " + error + "\n" + trace);
            } else {
                this.reports.record("frame-boundary flush failed: " + error);
            }
        } finally {
            this.presentSwapchain.swapPointFlushNanos += System.nanoTime() - flushStartedNanos;
        }
    }


    /** Adds one frame fence wait's duration to the totals, so the frame's own serialisation is a number. */
    void facet$recordFrameWait(long startedNanos) {
        long waitedNanos = System.nanoTime() - startedNanos;
        long millis = waitedNanos / 1_000_000L;
        FrameBudgetTimings.addFenceWait(waitedNanos);
        this.submissionStatistics.addFrameFenceWaitMillis(millis);
        this.submissionStatistics.noteFrameFenceWaitCount();
        if (millis > this.submissionStatistics.frameFenceWaitWorstMillis()) {
            this.submissionStatistics.setFrameFenceWaitWorstMillis(millis);
        }
    }


    /**
     * Whether the window timestamp queries are being written this run.
     * <p>
     * Two instruments read the same measurement: the GPU pass report ({@code -Dfacet.gpuPassTimings=true}) and the
     * frame budget's {@code gpu} column ({@code -Dfacet.vulkan.frameBudget=true}). The write side and the query reset
     * must ask the same question - the reset range only covers those slots while this is true - because a window write
     * without its reset is VUID-vkCmdWriteTimestamp-00830, which the frame budget's first positive-control leg did
     * reproduce (twenty errors, and a validation verdict of dirty).
     */
    static boolean facet$windowTimestampsActive() {
        return org.soutalab.facet.vulkan.GpuPassTimingReport.enabled() || FrameBudgetTimings.enabled();
    }

    void recordFrameEndTimestamp() {
        if (this.timestampPool == 0L || !this.timestampsUsable
                || !org.soutalab.facet.vulkan.GpuPassTimingReport.enabled()) {
            return;
        }
        // R-101: the pair below (the end gpuMark and the direct write) is only
        // lawful while the buffer is recording; a frame end that arrives after
        // an abandon or before a begin files the attempt instead of writing,
        // and leaves frameEndTimestampWritten unset for a live retry.
        if (!this.commandState.recording()) {
            this.funnel.timestampClosedAttempts++;
            this.funnel.facet$noteClosedRecordAttempt("frameEnd");
            return;
        }
        // One write per frame: the batched path ends the buffer in the coordinator's finish, the direct path ends it in
        // submit(), and a frame that took both - which is what a validation leg reported as ten
        // VUID-vkCmdWriteTimestamp-00830 errors on the discrete card - would write the same query twice.
        if (this.frameEndTimestampWritten) {
            return;
        }
        this.frameEndTimestampWritten = true;
        gpuMark("end");
        vkCmdWriteTimestamp(this.commandBuffer, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, this.timestampPool,
                facet$timestampPoolBase() + (FRAME_TIMESTAMP_SLOT * 2) + 1);
        this.frameGpuTimed = true;
    }


    /** The original timing update, called once per frame from the wrapper above. */
    /**
     * Whether a native pass name belongs to the frame budget's terrain GPU column (K1's
     * T_gpu, D11-a definition): exactly the three Lane 1 main-layer passes, matching the
     * sum {@code FACET_PASS_GPU} reports for the same frame. The K3-side spans
     * ({@code S1_cull_lightgrid}, {@code S3_hiz}) are compute / transition time, not draw
     * time, and stay out.
     */
    static boolean facet$countsTowardTerrainGpu(String passName) {
        return "lane1_solid".equals(passName) || "lane1_cutout".equals(passName)
                || "lane1_translucent".equals(passName);
    }

    void updateTimingsBody() {
        if (this.timestampPool == 0 || !this.timestampsUsable) {
            return;
        }
        // Drain every confirmed submission's snapshot in submit order before the current frame slot
        // resets its query range. Consuming only one snapshot per beginFrame leaves a second
        // confirmed snapshot stranded across the slot wrap (FRAME_SLOTS=2) and turns it into tsDrop.
        long completedSequence = this.scheduler.completedSubmitSequence();
        TerrainTimingReadback.Snapshot snapshot;
        while ((snapshot = this.timingReadback.peekReadable(completedSequence)) != null) {
            boolean consumed = false;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                int queries = (snapshot.immediateTimed || snapshot.frameTimed)
                        ? TIMESTAMP_SLOTS : snapshot.passSlots * 2;
                LongBuffer data = stack.mallocLong(queries * 2);
                int result = vkGetQueryPoolResults(this.context.device(), this.timestampPool, snapshot.poolBase,
                        queries, data, Long.BYTES * 2,
                        VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WITH_AVAILABILITY_BIT);
                if (result != VK_SUCCESS && result != VK_NOT_READY) {
                    // The snapshot stays queued, as the live state used to stay uncleared: the next
                    // begin retries the read, unless a newer confirmation drops it as overwritten.
                    FrameBudgetTimings.setTerrainTimingCensus(this.timingSnapshotsRead,
                            this.timingReadback.droppedOverwritten(), this.timingSlotsUnavailable);
                    return;
                }
                consumed = true;
                long terrainGpuNanos = 0L;
                Object2LongLinkedOpenHashMap<String> framePackNanos = this.framePackNanosScratch;
                Object2LongLinkedOpenHashMap<String> frameNativeNanos = this.frameNativeNanosScratch;
                framePackNanos.clear();
                frameNativeNanos.clear();
                for (int slot = 0; slot < snapshot.passSlots; slot++) {
                    long startAvailable = data.get((slot * 2 * 2) + 1);
                    long endAvailable = data.get((slot * 2 * 2) + 3);
                    if (startAvailable == 0 || endAvailable == 0) {
                        // Counted rather than silent: the submission was confirmed, so its writes should
                        // be in the pool. An unavailable slot here is the signature of a read that lost
                        // its generation, and the census line is where that loss shows.
                        this.timingSlotsUnavailable++;
                        // Keep whatever was measured for this pass last time instead of reporting "?? ms".
                        continue;
                    }
                    long start = data.get(slot * 2 * 2);
                    long end = data.get((slot * 2 * 2) + 2);
                    long ticks = timestampDeltaTicks(start, end, this.timestampMask);
                    if (ticks >= 0L) {
                        long passNanos = (long) (ticks * this.timestampPeriod);
                        String packName = snapshot.packPassNames.get(Integer.valueOf(slot));
                        String passName = snapshot.passes.get(slot);
                        if (packName != null) {
                            // A pack stage's subpasses share one name: the stage's frame total is their sum,
                            // filed under the name once, beside the native passes' own entries.
                            framePackNanos.addTo(packName, passNanos);
                        } else if (passName != null) {
                            // A native stage can record several slots under one name in a frame
                            // (segmented recording revisits a layer): the name's frame total is
                            // their sum, filed into the persistent map once, like the pack branch.
                            frameNativeNanos.addTo(passName, passNanos);
                        }
                        // The frame budget's terrain column is this frame's passes summed fresh from the readback:
                        // the maps above keep a pass's last measured value across frames, so summing them would file
                        // stale durations for passes whose readback has not landed yet. The column's
                        // definition (K1's T_gpu, D11-a) is the three Lane 1 main-layer passes on the
                        // native route and the pack stages on the pack route; the K3-side spans
                        // (S1_cull_lightgrid, S3_hiz) and unnamed slots stay out - the pre-D11-a sum
                        // folded every measured slot in, double-counting the nested barrier span.
                        if (packName != null || facet$countsTowardTerrainGpu(passName)) {
                            terrainGpuNanos += passNanos;
                        }
                    }
                }
                // One box per distinct name into the persistent maps, as putAll paid; the per-slot
                // fold above is the part that no longer boxes.
                for (Object2LongMap.Entry<String> entry : framePackNanos.object2LongEntrySet()) {
                    this.packPassTimings.put(entry.getKey(), entry.getLongValue());
                }
                for (Object2LongMap.Entry<String> entry : frameNativeNanos.object2LongEntrySet()) {
                    this.passTimings.put(entry.getKey(), entry.getLongValue());
                }
                FrameBudgetTimings.setTerrainGpuPass(terrainGpuNanos);
                if (snapshot.frameTimed) {
                    long startAvailable = data.get(FRAME_TIMESTAMP_SLOT * 2 * 2 + 1);
                    long endAvailable = data.get(FRAME_TIMESTAMP_SLOT * 2 * 2 + 3);
                    if (startAvailable != 0 && endAvailable != 0) {
                        long start = data.get(FRAME_TIMESTAMP_SLOT * 2 * 2);
                        long end = data.get(FRAME_TIMESTAMP_SLOT * 2 * 2 + 2);
                        long ticks = timestampDeltaTicks(start, end, this.timestampMask);
                        if (ticks >= 0L) {
                            this.frameGpuNanos = (long) (ticks * this.timestampPeriod);
                        }
                    }
                }
                if (this.frameGpuNanos > 0L && (!snapshot.passes.isEmpty() || !snapshot.packPassNames.isEmpty())) {
                    // The first and last pass of this frame, by the slot they were recorded in: slot order is recording order.
                    int firstSlot = Integer.MAX_VALUE;
                    int lastSlot = -1;
                    for (Integer slot : snapshot.passes.keySet()) {
                        firstSlot = Math.min(firstSlot, slot.intValue());
                        lastSlot = Math.max(lastSlot, slot.intValue());
                    }
                    for (Integer slot : snapshot.packPassNames.keySet()) {
                        firstSlot = Math.min(firstSlot, slot.intValue());
                        lastSlot = Math.max(lastSlot, slot.intValue());
                    }
                    if (lastSlot >= 0) {
                        long frameStart = data.get(FRAME_TIMESTAMP_SLOT * 2 * 2);
                        long frameEnd = data.get(FRAME_TIMESTAMP_SLOT * 2 * 2 + 2);
                        long firstPassStart = data.get(firstSlot * 2 * 2);
                        long lastPassEnd = data.get(lastSlot * 2 * 2 + 2);
                        long frameTicks = timestampDeltaTicks(frameStart, frameEnd, this.timestampMask);
                        long headTicks = timestampDeltaTicks(frameStart, firstPassStart, this.timestampMask);
                        long tailTicks = timestampDeltaTicks(lastPassEnd, frameEnd, this.timestampMask);
                        if (frameTicks >= 0L && headTicks >= 0L && tailTicks >= 0L) {
                            this.frameHeadNanos = (long) (headTicks * this.timestampPeriod);
                            this.frameTailNanos = (long) (tailTicks * this.timestampPeriod);
                        }
                    }
                }
                if (snapshot.immediateTimed) {
                    // Every window of the frame, summed and split by target: main-target windows against the off-target
                    // (mod and post-chain framebuffer) ones, plus the largest single window.
                    long main = 0L;
                    long off = 0L;
                    long max = 0L;
                    int counted = 0;
                    long mainIdentity = this.funnel.targetRegistry.mainIdentity();
                    for (int w = 0; w < snapshot.windowCount; w++) {
                        int slot = Lane2ImmediateRecorder.WINDOW_SLOT_BASE + w;
                        if (data.get(slot * 2 * 2 + 1) == 0 || data.get(slot * 2 * 2 + 3) == 0) {
                            continue;
                        }
                        long start = data.get(slot * 2 * 2);
                        long end = data.get(slot * 2 * 2 + 2);
                        long ticks = timestampDeltaTicks(start, end, this.timestampMask);
                        if (ticks < 0L) {
                            continue;
                        }
                        long nanos = (long) (ticks * this.timestampPeriod);
                        long target = snapshot.windowTargets[w];
                        if (target == mainIdentity || target == 0L) {
                            main += nanos;
                        } else {
                            off += nanos;
                        }
                        max = Math.max(max, nanos);
                        counted++;
                    }
                    this.immediatePassGpuNanos = main + off;
                    this.windowGpuMainNanos = main;
                    FrameBudgetTimings.setGpuPass(main + off);
                    this.windowGpuOffNanos = off;
                    this.windowGpuMaxNanos = max;
                    this.windowGpuCount = counted;
                }
            }
            if (consumed && snapshot.markCount > 1) {
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    LongBuffer marks = stack.mallocLong(snapshot.markCount * 2);
                    int result = vkGetQueryPoolResults(this.context.device(), this.timestampPool,
                            snapshot.poolBase + MARK_BASE, snapshot.markCount, marks, Long.BYTES * 2,
                            VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WITH_AVAILABILITY_BIT);
                    if (result == VK_SUCCESS || result == VK_NOT_READY) {
                        // Summed per label: the delta before each mark is charged to that mark's label (the commands
                        // recorded since the previous mark), so "g2=310us/48" reads as 48 format-2 groups costing 310 us.
                        // The scratch map's per-label sums are zeroed before the walk, so an array
                        // carried over from an earlier snapshot starts from the same state a fresh
                        // map would have given it.
                        java.util.Map<String, long[]> byLabel = this.markLabelScratch;
                        for (long[] carried : byLabel.values()) {
                            carried[0] = 0L;
                            carried[1] = 0L;
                        }
                        boolean hasPrevious = false;
                        long previous = 0L;
                        for (int m = 0; m < snapshot.markCount; m++) {
                            if (marks.get(m * 2 + 1) == 0) {
                                continue;
                            }
                            long at = marks.get(m * 2);
                            if (hasPrevious) {
                                long ticks = timestampDeltaTicks(previous, at, this.timestampMask);
                                if (ticks >= 0L) {
                                    long[] sum = byLabel.get(snapshot.markLabels[m]);
                                    if (sum == null) {
                                        sum = new long[2];
                                        byLabel.put(snapshot.markLabels[m], sum);
                                    }
                                    sum[0] += (long) (ticks * this.timestampPeriod);
                                    sum[1]++;
                                }
                            }
                            previous = at;
                            hasPrevious = true;
                        }
                        StringBuilder timeline = new StringBuilder();
                        for (java.util.Map.Entry<String, long[]> entry : byLabel.entrySet()) {
                            timeline.append(' ').append(entry.getKey()).append('=')
                                    .append(entry.getValue()[0] / 1000L).append("us/").append(entry.getValue()[1]);
                        }
                        this.gpuMarkTimeline = timeline.toString();
                    }
                }
            }
            if (consumed) {
                this.timingReadback.consume(snapshot);
                this.timingSnapshotsRead++;
            }
            FrameBudgetTimings.setTerrainTimingCensus(this.timingSnapshotsRead,
                    this.timingReadback.droppedOverwritten(), this.timingSlotsUnavailable);
            if (consumed) {
                // The pass report belongs to the frame its timings describe. The boundary call site
                // (facet$finishFrameBuffer) keys on the live frame id and only runs while the frame
                // buffer is still open, which the swap-point and present paths mostly leave already
                // closed - so the line stayed silent even with the timings in hand (proof leg PTF1:
                // the terrain column filed real values, FACET_PASS_GPU never printed). Printing here,
                // keyed on the snapshot's own frame id, pairs each report with the frame it measures.
                // The marks timeline is not the snapshot's own string, so it is left to the boundary site.
                GpuPassTimingReport.printIfDue(snapshot.frameId, this.passTimings, this.packPassTimings,
                        this.immediatePassGpuNanos,
                        this.frameGpuNanos, this.frameHeadNanos, this.frameTailNanos, this.windowGpuCount,
                        this.windowGpuMainNanos, this.windowGpuOffNanos, this.windowGpuMaxNanos, null);
                // The memory-budget line deliberately does NOT ride this boundary (K-8,
                // q-facet-v040-0335): its query needs no timestamp, so coupling it to snapshot
                // consumption silenced it on timestamp-less devices and on dropped snapshots.
                // It is driven from updateTimings instead, beside the statistics read.
            }
        }
    }


    /**
     * Opens the statistics query that brackets one pass's section draw loop (item 359).
     *
     * @return the query's index within the frame slot, or -1 when the instrument is not collecting - the
     *         pool is absent or the report switch is off - or when the slot's queries are exhausted, which
     *         is counted rather than silent
     */
    int beginTerrainStatistics(String pass) {
        if (this.statisticsPool == 0L || !TerrainStatisticsReport.enabled() || this.commandBuffer == null) {
            return -1;
        }
        int index = this.statisticsSlotCounts[this.frameSlot];
        if (index >= STATS_PER_SLOT) {
            this.statisticsDroppedPasses++;
            return -1;
        }
        vkCmdBeginQuery(this.commandBuffer, this.statisticsPool, (this.frameSlot * STATS_PER_SLOT) + index, 0);
        this.statisticsSlotReset[this.frameSlot] = false;
        this.statisticsSlotPasses[this.frameSlot][index] = pass;
        this.statisticsChargeAccum = 0L;
        return index;
    }


    /** Adds one charged batch to the open query's unsorted charge - the V4 identity's CPU side. */
    void noteTerrainStatisticsCharge(int query, long chargeVertices, boolean sortedPass) {
        if (query >= 0 && !sortedPass) {
            this.statisticsChargeAccum += chargeVertices;
        }
    }


    /**
     * Closes the pass's statistics query and snapshots the CPU-side count the report reads beside the GPU
     * counters: the pass's accumulated unsorted budget charge. (The pass's logical draws and sections are
     * not snapshotted: the current draw path issues them GPU-side through the indirect sink, so no honest
     * CPU-side count exists - the dead per-pass counters that once pretended to hold them were removed
     * with their always-zero columns, q-facet-v040-0340.)
     */
    void endTerrainStatistics(int query, String pass) {
        if (query < 0) {
            return;
        }
        vkCmdEndQuery(this.commandBuffer, this.statisticsPool, (this.frameSlot * STATS_PER_SLOT) + query);
        this.statisticsSlotCharges[this.frameSlot][query] = pass != null && pass.contains("translucent") ? 0L : this.statisticsChargeAccum;
        this.statisticsSlotCounts[this.frameSlot] = query + 1;
    }


    /**
     * Reads back whatever statistics samples have landed, at the frame boundary. Non-blocking like the
     * timestamp read: a query whose availability long is still 0 stays unread for a later frame, and a slot
     * that is reset while some of its queries were never read counts them as dropped samples - the three
     * counters the summary prints exist so a silent instrument is never read as an empty scene.
     */
    void readPipelineStatistics() {
        if (this.statisticsPool == 0L) {
            return;
        }
        for (int slot = 0; slot < FRAME_SLOTS; slot++) {
            int count = this.statisticsSlotCounts[slot];
            if (count == 0) {
                continue;
            }
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer data = stack.mallocLong(count * TerrainStatisticsReport.RESULT_LONGS_PER_QUERY);
                int result = vkGetQueryPoolResults(this.context.device(), this.statisticsPool,
                        slot * STATS_PER_SLOT, count, data, TerrainStatisticsReport.RESULT_STRIDE_BYTES,
                        VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WITH_AVAILABILITY_BIT);
                if (result != VK_SUCCESS && result != VK_NOT_READY) {
                    this.statisticsReadFailures++;
                    continue;
                }
                for (int q = 0; q < count; q++) {
                    if ((this.statisticsSlotConsumed[slot] & (1 << q)) != 0) {
                        continue;
                    }
                    if (!TerrainStatisticsReport.decodeInto(data, q, this.statisticsDecodeScratch)) {
                        continue;
                    }
                    this.statisticsSlotConsumed[slot] |= (1 << q);
                    accumulateStatistics(slot, q, this.statisticsDecodeScratch);
                }
            }
        }
        if (this.frameId != this.statisticsLastPrintFrame && !this.statisticsWindowTotals.isEmpty()) {
            long frames = this.statisticsWindowStartFrame < 0L ? 0L : this.frameId - this.statisticsWindowStartFrame;
            if (TerrainStatisticsReport.printWindowIfDue(this.frameId, frames, this.statisticsWindowTotals)) {
                this.statisticsWindowTotals.clear();
                this.statisticsWindowStartFrame = -1L;
                this.statisticsLastPrintFrame = this.frameId;
            }
        }
    }


    /** Folds one landed sample into the window and cumulative totals, beside its record-time snapshots. */
    void accumulateStatistics(int slot, int query, long[] values) {
        String pass = this.statisticsSlotPasses[slot][query];
        if (pass == null) {
            return;
        }
        long[] window = this.statisticsWindowTotals.computeIfAbsent(pass, k -> new long[TerrainStatisticsReport.VALUES]);
        long[] totals = this.funnel.statisticsTotals.computeIfAbsent(pass, k -> new long[TerrainStatisticsReport.VALUES]);
        for (int i = 0; i < TerrainStatisticsReport.COUNTERS; i++) {
            window[i] += values[i];
            totals[i] += values[i];
        }
        window[TerrainStatisticsReport.BUDGET_CHARGE] += this.statisticsSlotCharges[slot][query];
        totals[TerrainStatisticsReport.BUDGET_CHARGE] += this.statisticsSlotCharges[slot][query];
        if (pass.contains("shadow")) {
            org.soutalab.facet.vulkan.terrain.lane1.ShadowVertexCensus.noteMeasuredShadowPipelineStats(
                    values[TerrainStatisticsReport.IA_VERTICES],
                    values[TerrainStatisticsReport.IA_PRIMITIVES],
                    values[TerrainStatisticsReport.VS_INVOCATIONS]);
        }
        this.statisticsSamples++;
        if (this.statisticsWindowStartFrame < 0L) {
            this.statisticsWindowStartFrame = this.frameId;
        }
    }



    /** The vertex-level diagnostics (layout, drawn sections, GPU readback): one switch, quiet by default. */
    static final boolean VERTEX_DIAGNOSTICS =
            org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.vertexDiagnostics");


    private java.util.function.LongConsumer hiZReduction;
    /** Whether vanilla Hi-Z was already built at endWorldPass() before GUI/overlay draws (#1121). */
    boolean vanillaHiZBuiltThisFrame;

    /**
     * #1121 R1: the world-end build was attempted this frame but a guard skipped it.
     * The frame-end seat must not fall back to rebuilding from post-GUI depth on such
     * frames; it invalidates the pyramid instead (frustum-only cull for one frame).
     */
    boolean worldEndHiZSkippedThisFrame;

    // #1121 R1 permanent counters (read via BackendDiagnostics verificationSummary).
    long worldEndHiZSkips;
    long worldEndHiZSkipNullCommandBuffer;
    long worldEndHiZSkipNullFrameTarget;
    long worldEndHiZSkipGpuStalled;
    long worldEndHiZSkipNullLane1;
    long worldEndHiZSkipNotRecording;
    long worldEndHiZSkipInRenderPass;
    long worldEndHiZSkipNullSeat;
    /** Frame-end rebuilds suppressed because the world-end build was skipped (R1). */
    long worldEndHiZFrameEndSuppressions;
    /**
     * World-end spans where Lane1 recorded no build at all (Hi-Z off / cannot
     * cull / non-Glless target / adaptive-gate backoff, R2). Non-split inline
     * builds are NOT counted here; see {@link #worldEndHiZInlineBuilds}
     * (q-facet-v040-1611).
     */
    long worldEndHiZNullBuilds;
    /**
     * World-end spans where Lane1 built the pyramid inline on the non-split
     * path (no async compute queue) and therefore returned no reduction
     * consumer, even though a build was recorded (q-facet-v040-1611).
     */
    long worldEndHiZInlineBuilds;
    long worldEndHiZAsyncBuilds;
    long preHandHiZCalls;
    // S3 discrimination census (#1748, facet-s3disc-1215): the world-end seat's
    // compound early return at the head of facet$recordWorldPassHiZBuild used to
    // be silent - no counter, and it does not set worldEndHiZSkippedThisFrame -
    // so a leg could not tell which of its four conditions kept the vanilla
    // Hi-Z gate (shouldBuild) from being reached on a frame. Each condition now
    // files its own counter, in the return's original priority order.
    long worldEndHiZSilentBuiltAlready;
    long worldEndHiZSilentPackExecutor;
    long worldEndHiZSilentPackWindow;
    long worldEndHiZSilentExclusiveCapture;
    /** FFRT replay dropped OP_PRE_HAND_HIZ because the frame buffer was not open/recording. */
    long preHandHiZReplayDrops;
    /** World-end seat entered directly (client thread) while a deferred FFRT frame was active. */
    long worldEndHiZClientCallsDuringDeferred;

    /**
     * The host seat for the fixed template's S3 stage (FrameCoordinator calls this at its
     * HIZ_BUILD mark, buffer still recording, no pass open): brackets the frontend's Hi-Z
     * pyramid build with the stage's G0 timestamp pair. A missing target or buffer leaves the
     * stage unrecorded, the same as a frame the finish path abandons.
     */
    void facet$recordHiZBuild() {
        // #1121: Vanilla Hi-Z was already built at endWorldPass() from the world depth
        // buffer, before setupOverlayRendering() clears depth and before HUD/GuiIngameMenu
        // draw ortho quads (z=0.50, depthWrite=true). Keep the world-end hiZReduction
        // intact and skip rebuilding here so post-GUI depth cannot overwrite the pyramid.
        if (this.vanillaHiZBuiltThisFrame) {
            return;
        }
        // #1121 R1: the world-end build was attempted but guard-skipped this frame.
        // Rebuilding here would seed the pyramid from post-GUI depth (GUI quads at
        // z=0.50) - the exact seat #1576 closed. Suppress the rebuild and invalidate
        // the pyramid so the next frame culls frustum-only instead of against a
        // post-GUI pyramid (extra draws are safe; missing terrain is not).
        if (this.worldEndHiZSkippedThisFrame) {
            this.worldEndHiZFrameEndSuppressions++;
            if (this.owner != null && this.owner.lane1 != null) {
                this.owner.lane1.invalidateHiZPyramid();
            }
            return;
        }
        this.hiZReduction = null;
        if (this.commandBuffer == null || this.funnel.frameTarget == null || this.gpuStalled
                || this.owner.lane1 == null) {
            return;
        }
        // The R-111 main contract (Q12-2): the build records into the frame's buffer, so a
        // frame whose buffer is not recording - never begun, or discarded by an abandon -
        // skips the span and the body together and files the attempt on the entry counter.
        // A live frame is recording across this seat by the finish path's ordering (the
        // flag and the tracker now move together there, Q12-3), so the guard stands for
        // the dead-frame cases only. The state read is commandState.recording(), the
        // canonical tracker.
        if (!this.commandState.recording()) {
            this.funnel.hizClosedAttempts++;
            this.funnel.facet$noteClosedRecordAttempt("hiz");
            return;
        }
        // Pack-promoted frames already built the shared pyramid from the pack's
        // depthtex0 mid-frame (PackFrameExecutor.recordPackHiZFromDepth). The built-in
        // build below seeds from the GL frame target's depth, which carries no terrain
        // on pack frames - the pack window suppresses the frame side's own world
        // writes to that target - so recording it here overwrites the pack pyramid
        // with the depth clear value (1.0) later in the same command buffer, and the
        // shared Hi-Z occlusion test then sees an all-far pyramid and never occludes
        // (q-facet-v040-0312: sectionGpuOccluded=0 and boxGpuOccluded=0 across
        // 3,825,107 section tests in the BSL acceptance leg, both arms).
        if (this.frameTemplate == FrameTemplate.PACK_EXECUTOR) {
            return;
        }
        facet$recordHiZSpan();
    }

    /**
     * #1121: Build the vanilla Hi-Z pyramid at the world-to-GUI boundary (endWorldPass),
     * right after terrain and world Lane 2 draws have flushed and before setupOverlayRendering()
     * clears depth or HUD/GuiIngameMenu draw ortho quads (z=0.50) into the frame target.
     */
    void facet$recordWorldPassHiZBuild() {
        // Pack frames build the shared Hi-Z pyramid from the pack's own world depth target in
        // PackFrameExecutor.recordPackHiZFromDepth(). Skip the vanilla world-end Hi-Z build
        // whenever the pack window or exclusive capture is active (before promoteToPackTemplate()
        // flips frameTemplate to PACK_EXECUTOR), eliminating redundant async-compute submits on
        // the empty main target.
        if (this.vanillaHiZBuiltThisFrame) { facet$noteWorldEndHiZSilent(0); return; }
        if (this.frameTemplate == FrameTemplate.PACK_EXECUTOR) { facet$noteWorldEndHiZSilent(1); return; }
        if (this.packWindowOpen) { facet$noteWorldEndHiZSilent(2); return; }
        if (this.captureSession != null && this.captureSession.exclusiveCapture()) { facet$noteWorldEndHiZSilent(3); return; }
        // #1121 R1: every guard skip is counted with its reason. A silent skip used
        // to leave the frame-end seat free to rebuild from post-GUI depth.
        if (this.commandBuffer == null) {
            facet$noteWorldEndHiZSkip(0);
            return;
        }
        if (this.funnel == null || this.owner == null || this.commandState == null) {
            facet$noteWorldEndHiZSkip(6);
            return;
        }
        if (this.funnel.frameTarget == null) {
            facet$noteWorldEndHiZSkip(1);
            return;
        }
        if (this.gpuStalled) {
            facet$noteWorldEndHiZSkip(2);
            return;
        }
        if (this.owner.lane1 == null) {
            facet$noteWorldEndHiZSkip(3);
            return;
        }
        if (!this.commandState.recording()) {
            facet$noteWorldEndHiZSkip(4);
            return;
        }
        closeMainCoalescedPassIfOpen();
        if (this.commandState.inRenderPass()) {
            facet$noteWorldEndHiZSkip(5);
            return;
        }
        // #1541: close any dynamic rendering instance held open by Lane 3 before Hi-Z barriers/dispatches.
        DirectGlFrameBridge.closeConverterRendering(this.commandBuffer);
        // Discharge any deferred window release barrier so the depth attachment is ready
        // for the Hi-Z compute shader's layout transition.
        if (this.funnel.frameTarget instanceof GllessFrameTarget gllessTarget) {
            gllessTarget.dischargeDeferredRelease(this.commandBuffer);
        }
        markStage(Stage.HIZ_BUILD);
        // #1121 R2: only a span that actually recorded a build suppresses the
        // frame-end seat. A null build (Hi-Z off / cannot cull / non-Glless target)
        // leaves the flag clear so the frame-end seat may retry - except when the
        // adaptive gate already invalidated the pyramid (backoff), where the
        // frustum-only fall is already in effect and suppression stays correct.
        long hiZInlineBuildsBefore = this.owner.lane1.hiZInlineBuildCount();
        boolean spanRecorded = facet$recordHiZSpan();
        if (spanRecorded) {
            this.worldEndHiZAsyncBuilds++;
            this.vanillaHiZBuiltThisFrame = true;
        } else {
            // q-facet-v040-1611: a null span result is ambiguous — on the
            // non-split path Lane1 builds the pyramid inline and still
            // returns null. File those under their own counter so
            // worldEndHiZNullBuilds only ever means "no build recorded".
            if (facet$hiZSpanWasInlineBuild(spanRecorded, hiZInlineBuildsBefore,
                    this.owner.lane1.hiZInlineBuildCount())) {
                this.worldEndHiZInlineBuilds++;
                // #1542 / #1121: the inline path already built a valid pyramid in place.
                // Marking vanillaHiZBuiltThisFrame here stops frame-end facet$recordHiZBuild()
                // from overwriting it with post-GUI / pause-menu depth (z=0.50).
                this.vanillaHiZBuiltThisFrame = true;
            } else {
                this.worldEndHiZNullBuilds++;
            }
            if (!this.owner.lane1.hiZValid()) {
                this.vanillaHiZBuiltThisFrame = true;
            }
        }
    }

    /**
     * q-facet-v040-1611: a world-end span counts as an inline build when it
     * returned no reduction consumer but Lane1's inline-build counter
     * advanced during the span (non-split path: pyramid built in place).
     */
    static boolean facet$hiZSpanWasInlineBuild(boolean spanRecorded, long inlineBuildsBefore,
                                               long inlineBuildsAfter) {
        return !spanRecorded && inlineBuildsAfter > inlineBuildsBefore;
    }

    /** S3 census (#1748): counts one world-end silent return, by condition, in priority order. */
    private void facet$noteWorldEndHiZSilent(int reason) {
        switch (reason) {
            case 0 -> this.worldEndHiZSilentBuiltAlready++;
            case 1 -> this.worldEndHiZSilentPackExecutor++;
            case 2 -> this.worldEndHiZSilentPackWindow++;
            default -> this.worldEndHiZSilentExclusiveCapture++;
        }
    }

    /** #1121 R1: counts one world-end Hi-Z guard skip and marks this frame skipped. */
    private void facet$noteWorldEndHiZSkip(int reason) {
        this.worldEndHiZSkips++;
        switch (reason) {
            case 0 -> this.worldEndHiZSkipNullCommandBuffer++;
            case 1 -> this.worldEndHiZSkipNullFrameTarget++;
            case 2 -> this.worldEndHiZSkipGpuStalled++;
            case 3 -> this.worldEndHiZSkipNullLane1++;
            case 4 -> this.worldEndHiZSkipNotRecording++;
            case 5 -> this.worldEndHiZSkipInRenderPass++;
            default -> this.worldEndHiZSkipNullSeat++;
        }
        this.worldEndHiZSkippedThisFrame = true;
    }

    private boolean facet$recordHiZSpan() {
        // K3's term (G2-31, D11-a shape): the HiZ build files as its own non-overlapping
        // span, the cull seat's twin; the pre-D11-a outer lane1_barriers nest around both
        // seats is gone (no barrier-bearing Lane 1 recording exists outside the two spans).
        int slot = this.funnel.facet$beginNamedPassTimestamp();
        try {
            this.hiZReduction = this.owner.lane1.recordHiZBuild(this.commandBuffer, this.funnel.frameTarget, this.frameSlot);
        } finally {
            this.funnel.facet$closeNamedPassTimestamp(slot, "S3_hiz");
        }
        return this.hiZReduction != null;
    }

    /** Hash of the current frame's batch traffic, and the previous frame's, to count identical frames. */
    long frameBatchSignature;

    long previousFrameBatchSignature;

    long identicalFrameSignatures;

    long comparedFrameSignatures;







    // The shadow pass's draw tuple, captured in one place: the renderer supplies the geometry (vertex, index, indirect
    // range) from the instant its first batch of the frame was recorded, and this side supplies the pipeline, descriptor
    // set, dynamic offset and push block as they were for that same batch. Reading them separately mixed region A's
    // commands with region B's buffers and state (#397).
    /** Every terrain batch captured this frame, in recording order; the map is drawn from all of them. */


    long boundarySubmitNanos;

    long slotWaitNanos;

    /** Slow-frame println budget: the FACET_SLOT_WAIT / FACET_BOUNDARY_SLOW lines are diagnostics for the
     * first slow episodes, not a per-frame log. During a sustained GPU stall both sites fire on every
     * frame past 50 ms, and the synchronized stdout write then amplifies exactly the frames that define
     * p95/p99. The waits themselves stay fully counted (slotWaitNanos / FrameBudgetTimings); only the
     * repeated println is capped, in the same bounded style as VulkanSwapchain's presentTraces. */
    static final int SLOW_FRAME_PRINT_LIMIT = 12;

    int slotWaitSlowPrints;

    int boundarySlowPrints;

    int boundaryFrames;

    /**
     * Forces the slot wait to report a timeout, so the post-submit failure path can be exercised (lab switch).
     * The wait it falsifies is the timeline await on a timeline device and the fence wait on the fallback path
     * (R-56: the exercise moved with the wait).
     */
    static final boolean FENCE_WAIT_FAULT = DebugProps.bool("facet.vulkan.failFenceWait");

    /**
     * Makes the slot wait report {@code VK_ERROR_DEVICE_LOST} instead of its real result - the case of a submission
     * that was queued and then lost with the device, which the pre-submit fault cannot produce. Lab switch. The
     * wait it falsifies is the timeline await on a timeline device and the fence wait on the fallback path (R-56).
     */
    static final boolean DEVICE_LOST_FAULT = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.failDeviceLost");


    // ------------------------------------------------------------------ command resources

    /** The frame slots, owned by the scheduler (refactoring plan R6). */
    static final int FRAME_SLOTS = FrameSubmissionScheduler.FRAME_SLOTS;

    static final int MAX_AUX_BUFFERS_PER_SLOT = 36;
    final VkCommandBuffer[] slotCommandBuffers = new VkCommandBuffer[FRAME_SLOTS];
    final VkCommandBuffer[][] slotAuxCommandBuffers = new VkCommandBuffer[FRAME_SLOTS][MAX_AUX_BUFFERS_PER_SLOT];
    final int[] slotAuxUsed = new int[FRAME_SLOTS];

    static final boolean MAIN_PASS_COALESCE_ENABLED =
            !DebugProps.bool("facet.vulkan.disableMainPassCoalesce");
    boolean mainCoalescedPassOpen;
    long mainCoalescedColorView;
    long mainCoalescedDepthView;
    int mainCoalescedColorFormat;
    int mainCoalescedDepthFormat;
    int mainCoalescedWidth;
    int mainCoalescedHeight;
    int mainCoalescedColorCount;
    long mainCoalescedHits;
    long mainCoalescedOpens;

    boolean canReuseMainCoalescedPass(long colorView, long depthView,
            int colorFormat, int depthFormat, int width, int height, int colorCount) {
        return this.mainCoalescedPassOpen
                && this.frameBufferOpen
                && !this.gpuStalled
                && this.commandBuffer != null
                && this.commandState != null
                && this.commandState.recording()
                && this.commandState.inRenderPass()
                && this.mainCoalescedColorView == colorView
                && this.mainCoalescedDepthView == depthView
                && this.mainCoalescedColorFormat == colorFormat
                && this.mainCoalescedDepthFormat == depthFormat
                && this.mainCoalescedWidth == width
                && this.mainCoalescedHeight == height
                && this.mainCoalescedColorCount == colorCount;
    }

    void noteMainCoalescedPassOpened(long colorView, long depthView,
            int colorFormat, int depthFormat, int width, int height, int colorCount) {
        this.mainCoalescedPassOpen = true;
        this.mainCoalescedColorView = colorView;
        this.mainCoalescedDepthView = depthView;
        this.mainCoalescedColorFormat = colorFormat;
        this.mainCoalescedDepthFormat = depthFormat;
        this.mainCoalescedWidth = width;
        this.mainCoalescedHeight = height;
        this.mainCoalescedColorCount = colorCount;
        this.mainCoalescedOpens++;
    }

    void closeMainCoalescedPassIfOpen() {
        if (this.fullFrameRenderThread != null
                && !this.fullFrameRenderThread.isCurrentThreadWorker()
                && (this.deferredFrameActive || !this.fullFrameRenderThread.isIdle())) {
            flushDeferredFrameAndAwaitIdle("sync-closeMainPass");
        }
        if (!this.mainCoalescedPassOpen) {
            return;
        }
        this.mainCoalescedPassOpen = false;
        this.mainCoalescedColorView = 0L;
        this.mainCoalescedDepthView = 0L;
        if (this.commandBuffer != null && this.commandState != null && this.commandState.inRenderPass()) {
            org.soutalab.facet.vulkan.hal.VulkanDynamicRendering.endRendering(this.commandBuffer);
            this.commandState.endPass();
            org.soutalab.facet.vulkan.VulkanDisplayListCensus.setRenderPassOpen(false);
            // #1494 K30 P1 (coalesced form): the frame colour image's
            // readback right after the coalesced main pass's real
            // endRendering - the close the Lane2 window seat deferred to
            // here. The probe gate joins it to the sink joined batch.
            // Recording only.
            if (this.funnel != null && this.funnel.frameTarget != null
                    && Discrim1494PresentProbe.k30ShouldReadbackStore()) {
                int[] k30Pixels = this.funnel.owner.facet$readImageRectangle(
                        this.funnel.frameTarget.colorImage(), 0, 0,
                        this.funnel.targetWidth, this.funnel.targetHeight,
                        this.funnel.frameTarget.colorImageLayout());
                Discrim1494PresentProbe.noteK30Store(0, this.funnel.frameTarget.colorImage(), k30Pixels);
            }
        }
        if (this.funnel != null) {
            this.funnel.facet$resetOpenPassFormats();
        }
    }

    /**
     * Ends the coalesced main pass if it is open in {@code buffer}. The converter sink calls this before it
     * records a barrier or opens an instance of its own: instances do not nest, and the pass it would nest in
     * is one only this class knows to be open.
     */
    static void closeMainCoalescedPassAny(VkCommandBuffer buffer) {
        FrameCoordinator authority = packWindowAuthority;
        if (authority != null && buffer != null && authority.commandBuffer == buffer) {
            authority.closeMainCoalescedPassIfOpen();
        }
    }

    final long[] slotFences = new long[FRAME_SLOTS];

    /**
     * When a frame recording's submission goes into the batched deferred queue instead of vkQueueSubmit, the token
     * naming the batch stands in for the slot's own fence (vkQueueSubmit arms one fence per call - it cannot arm each
     * entry's; and on a timeline device the batch carries no fence at all, R-56). 0 means the slot's last submission
     * armed {@link #slotFences} the ordinary way. Cleared at {@link #facet$noteSlotConfirmed}: the reclaim runs
     * that confirmation, so the map's lifetime is "queued until confirmed", never reset independently.
     */
    final long[] slotDeferredTokens = new long[FRAME_SLOTS];

    /**
     * The unified frame buffer's open state: when the target carries no frame semaphores, the first
     * {@link #beginCommands()} of a frame begins the slot's buffer and every later recording of the same frame
     * only re-points the aliases below - one vkReset+vkBegin, one end, one submission per frame instead of one
     * per recording. Frame recordings are always coalesced this way (the measured A/B on AMD RX 6400: flush
     * 3.82 -> 2.35-2.41 ms per frame at 4.55 flushes/frame, queue submissions per frame from 12.7 to 4.6).
     * Cleared at the frame's boundary submit and at every mid-frame reset path.
     */
    boolean frameBufferOpen;
    volatile Thread frameBufferOwnerThread;
    /*
     * #1879: snapshot of the frame target's owner state taken at this frame's beginFrame, so the
     * two discard seats of facet$finishFrameBuffer (the gpuStalled branch and the refused-submit
     * catch) can roll the state back when the frame's recording never reaches the queue. Without
     * it, a discarded first acquire left the target's tracked layout ahead of the real image and
     * no later acquire ever re-recorded the transition out of UNDEFINED.
     */
    private GllessFrameTarget.RecordingSnapshot frameRecordingSnapshot;
    private boolean frameRecordingSnapshotArmed;

    /** Rolls the frame target's owner state back to the beginFrame snapshot, if one is armed. */
    private void facet$rollbackFrameRecording() {
        if (this.frameRecordingSnapshotArmed
                && this.funnel.frameTarget instanceof GllessFrameTarget gllessTarget) {
            this.frameRecordingSnapshotArmed = false;
            gllessTarget.rollbackRecording(this.frameRecordingSnapshot);
        }
    }

    /**
     * Whether the window being recorded moved the frame image into its attachment layout.
     * <p>
     * The acquire is recorded before the pass and the release after it, but only the pass knows which framebuffer it
     * ended up attaching: an off-target window skips both barriers, and the off-target path's own fallback (a refused
     * pair) attaches the frame image instead and records the acquire there. This field is how the release learns what
     * the acquire actually did, so the two can never disagree about the image's layout.
     */
    boolean windowFrameImageAttached = true;

    /**
     * The recording-lifecycle guard per slot. {@link #commandState} aliases the current slot's entry, so every site
     * that guarded "the backend command buffer" now guards "the command buffer this recording owns" - the same
     * statement now that several submissions may be in flight at once.
     */
    final VulkanCommandBufferState[] slotCommandStates = new VulkanCommandBufferState[FRAME_SLOTS];

    /** Slot this recording belongs to, and the slot the next recording will take. */
    volatile int frameSlot;

    int nextFrameSlot;

    /** Wave 15: Full-Frame Pipelined Render Thread decoupling all steady-state Vanilla Vulkan recording. */
    final FullFrameRenderThread fullFrameRenderThread = new FullFrameRenderThread();
    volatile long workerRecordingFrameId = -1L;
    boolean deferredFrameActive;
    int deferredProducerSlot;
    int nextProducerSlot;
    private int workerExpectedSlot = -1;
    FullFrameRenderThread.DeferredFramePacket activeDeferredPacket;
    volatile boolean workerDetectedSwapchainRebuild;

    long recordingFrameId() {
        long workerId = this.workerRecordingFrameId;
        return workerId >= 0L ? workerId : this.frameId;
    }

    int producerSlot() {
        return this.deferredFrameActive ? this.deferredProducerSlot : this.frameSlot;
    }

    boolean canUseProducerLinearRing() {
        if (!this.deferredFrameActive) {
            return this.frameBufferOpen;
        }
        int slot = this.deferredProducerSlot;
        return !this.fullFrameRenderThread.isSlotOwnedByWorker(slot)
                && !this.scheduler.isPending(slot);
    }

    private String lastDeferRefusal = "none";
    private long deferEnteredCount;
    private long deferRefusedCount;

    boolean canEnterDeferredFrame() {
        if (!FullFrameRenderThread.ENABLED) {
            this.lastDeferRefusal = "disabled";
            return false;
        }
        if (this.gpuStalled || this.workerDetectedSwapchainRebuild) {
            this.lastDeferRefusal = "stalled-or-rebuild";
            return false;
        }
        if (this.owner == null || this.funnel == null || this.presentSwapchain == null) {
            this.lastDeferRefusal = "null-owner";
            return false;
        }
        if (this.owner.framePresentedFromVulkan < 16) {
            this.lastDeferRefusal = "warmup";
            return false;
        }
        if (this.owner.lane4Enabled || this.isPackExecutorFrame()
                || org.soutalab.facet.vulkan.pack.ShaderPackRuntime.builtInPackActive()) {
            this.lastDeferRefusal = "pack-or-lane4";
            return false;
        }
        if (!(this.funnel.frameTarget instanceof GllessFrameTarget)) {
            this.lastDeferRefusal = "not-glless";
            return false;
        }
        if (this.funnel.swapchain == null || this.context == null || this.context.presentEngine() == null) {
            this.lastDeferRefusal = "no-swapchain";
            return false;
        }
        if (this.context.presentEngine().swapchain() == org.lwjgl.vulkan.VK10.VK_NULL_HANDLE
                || !org.soutalab.facet.vulkan.hal.PresentEngine.usageAllowsBorrow(
                        this.context.presentEngine().swapchainUsage())) {
            this.lastDeferRefusal = "no-borrow";
            return false;
        }
        if (this.funnel.swapchain.rebuildNeeded()) {
            this.lastDeferRefusal = "rebuild-needed";
            return false;
        }
        if (this.funnel.hudCacheRedirectActive
                || this.funnel.targetRegistry.replacementInProgress()) {
            this.lastDeferRefusal = "hud-or-replace";
            return false;
        }
        if (Lane2ImmediateRecorder.MIRROR_DUMP_ON
                || Lane2ImmediateRecorder.PRESENT_PATCH_TRACE
                || Lane2ImmediateRecorder.SKY_FRAME_PROBE >= 0L
                || Lane2ImmediateRecorder.C03_MAIN_TARGET_DUMP_DIR != null
                || org.soutalab.facet.vulkan.terrain.lane1.SampledTexelCapture.armed()
                || PortalRingTrace.ENABLED
                || this.funnel.selectionMatrixDump != null
                || this.funnel.hudFrontFaceReadbackPostFrame == this.frameId) {
            return false;
        }
        return true;
    }

    void beginDeferredFrameIfEligible() {
        if (this.fullFrameRenderThread == null) {
            return;
        }
        if (this.deferredFrameActive) {
            flushDeferredFrameAndAwaitIdle("frame-boundary-unfinished");
        }
        if (!canEnterDeferredFrame()) {
            this.deferRefusedCount++;
            if (!this.fullFrameRenderThread.isIdle()) {
                this.fullFrameRenderThread.awaitIdle();
            }
            return;
        }
        this.deferEnteredCount++;
        if (this.fullFrameRenderThread.isIdle()) {
            if (this.frameBufferOpen) {
                return;
            }
            this.nextProducerSlot = this.nextFrameSlot;
        }
        int slot = this.nextProducerSlot;
        this.fullFrameRenderThread.awaitSlotAvailable(slot);
        if (this.scheduler.isPending(slot)) {
            long deferredToken = this.slotDeferredTokens[slot];
            if (deferredToken != 0L) {
                org.soutalab.facet.vulkan.hal.FrameTimeline timeline = this.context.frameTimeline();
                if (timeline != null) {
                    long timelineValue = this.context.facet$timelineValueForDeferredToken(deferredToken);
                    if (timelineValue == 0L) {
                        this.context.facet$flushBatchedSubmits();
                        timelineValue = this.context.facet$timelineValueForDeferredToken(deferredToken);
                    }
                    if (timelineValue > 0L
                            && this.context.facet$awaitDeferredTokenSubmitted(deferredToken, "deferred frame slot")
                            && timeline.completedValue() < timelineValue) {
                        timeline.awaitValue(timelineValue, IDLE_TIMEOUT_NANOS);
                    }
                    if (timelineValue > 0L && timeline.completedValue() >= timelineValue
                            && this.scheduler.isPending(slot)) {
                        // Issue #1877: confirm & reset the completed slot's FrameLinearRing while
                        // the worker is idle and before the client takes new holds on `slot`.
                        this.fullFrameRenderThread.awaitIdle();
                        if (this.scheduler.isPending(slot)) {
                            facet$noteSlotConfirmed(slot, false);
                        }
                    }
                } else {
                    this.fullFrameRenderThread.awaitIdle();
                }
            }
        }
        this.deferredProducerSlot = slot;
        java.util.function.Consumer<FullFrameRenderThread.DeferredFramePacket> executor =
                this.deferredPacketExecutor;
        // The packet carries this frame's flip direction, resolved from the latch the frame head
        // armed for this frame id (#2087): by the time the worker replays the packet, the latch's
        // shared recording value belongs to a later frame.
        java.util.function.BooleanSupplier probe = this.mainTargetBorrowedProbe;
        boolean packetFlip = this.mainTargetFlipLatch.resolve(this.frameId,
                probe != null ? probe : this::mainTargetBorrowed);
        this.activeDeferredPacket = new FullFrameRenderThread.DeferredFramePacket(
                this.frameId, slot, executor != null ? executor : this::executeDeferredPacket,
                packetFlip);
        this.deferredFrameActive = true;
    }

    void submitAsyncTexturePatchBatch(VulkanGlTexture texture, VulkanGlTexture.DeferredPatchBatch batch) {
        if (texture == null || batch == null || batch.count <= 0) {
            return;
        }
        java.util.function.Consumer<FullFrameRenderThread.DeferredFramePacket> executor =
                this.deferredPacketExecutor;
        FullFrameRenderThread.DeferredFramePacket packet = new FullFrameRenderThread.DeferredFramePacket(
                -1L, -1, executor != null ? executor : this::executeDeferredPacket);
        FullFrameRenderThread.Op op = new FullFrameRenderThread.Op(FullFrameRenderThread.OP_TEXTURE_PATCH_BATCH_END);
        op.patchTexture = texture;
        op.patchBatch = batch;
        packet.addOp(op);
        texture.noteAsyncPatchBatchQueued();
        this.fullFrameRenderThread.submit(packet);
    }

    /**
     * Hands the frame's recording to the calling thread: submits what it has queued for the worker and waits for the
     * worker to finish. A no-op on the worker itself, without a coordinator, and when nothing is queued.
     */
    static void takeRecordingFromWorkerAny() {
        FrameCoordinator authority = packWindowAuthority;
        if (authority == null || authority.fullFrameRenderThread == null) {
            return;
        }
        if (authority.deferredFrameActive || !authority.fullFrameRenderThread.isIdle()) {
            authority.flushDeferredFrameAndAwaitIdle("direct-gl");
        }
    }

    void flushDeferredFrameAndAwaitIdle(String reason) {
        if (this.fullFrameRenderThread == null || this.fullFrameRenderThread.isCurrentThreadWorker()) {
            return;
        }
        if (this.deferredFrameActive) {
            FullFrameRenderThread.DeferredFramePacket packet = this.activeDeferredPacket;
            this.activeDeferredPacket = null;
            this.deferredFrameActive = false;
            if (packet != null && !packet.isEmpty()) {
                this.fullFrameRenderThread.midFrameBailouts++;
                this.nextProducerSlot = (packet.slot + 1) % FRAME_SLOTS;
                this.fullFrameRenderThread.submit(packet);
            }
        }
        if (!this.fullFrameRenderThread.isIdle()) {
            this.fullFrameRenderThread.awaitIdle();
        }
        if (!this.frameBufferOpen) {
            this.nextProducerSlot = this.nextFrameSlot;
        }
    }

    /**
     * Retires every group of {@code op} that no list owns yet, and ends the operation's ownership. A group left behind
     * keeps its hold on its frame slot's linear ring: the slot is then never emptied again, fills up, and every later
     * frame on that slot is refused its uniforms.
     */
    void retireUndrawnGroups(FullFrameRenderThread.Op op) {
        java.util.List<ImmediateGroup> groups = op.groups;
        op.groups = null;
        if (groups == null) {
            return;
        }
        for (int i = 0; i < groups.size(); i++) {
            ImmediateGroup group = groups.get(i);
            // A submitted group already has its sequence.
            if (group.retireSequence == 0L && !this.recordedImmediateGroups.contains(group)
                    && !this.retiredImmediateGroups.contains(group)) {
                // The open recording may name the mesh already, so it waits for the next submission.
                group.retireSequence = this.scheduler.submitSequence() + 1L;
                this.retiredImmediateGroups.add(group);
            }
        }
    }

    void executeDeferredPacket(FullFrameRenderThread.DeferredFramePacket packet) {
        this.workerRecordingFrameId = packet.frameId;
        this.workerExpectedSlot = packet.slot;
        // The game thread may already have issued the next frame's clear: this frame sees only its own.
        GllessFrameTarget replayTarget = this.funnel != null
                && this.funnel.frameTarget instanceof GllessFrameTarget target ? target : null;
        FramebufferClearState.beginPacketReplay();
        if (replayTarget != null) {
            replayTarget.beginPacketReplay();
        }
        try {
            if (packet.slot >= 0 && this.mainTargetFlipLatch != null) {
                // The recording this replay opens answers the flip seats with the direction the
                // packet captured at its frame head, not the shared latch value the client has
                // since re-armed for a later frame (#2087). The latch is null only on instances
                // allocated without the constructor, which replay no seats.
                this.mainTargetFlipLatch.beginSlotRecording(packet.slot, packet.flip);
            }
            if (packet.slot >= 0 && this.presentSwapchain != null && !this.frameBufferOpen) {
                this.presentSwapchain.facet$ensureBorrowedFrameImage();
            }
            FullFrameRenderThread.Op hoistedCullOp = null;
            for (int i = 0; i < packet.ops.size(); i++) {
                FullFrameRenderThread.Op candidate = packet.ops.get(i);
                if (candidate.kind == FullFrameRenderThread.OP_LANE1_PREPARE_AND_CULL) {
                    hoistedCullOp = candidate;
                    break;
                }
            }
            boolean hoistedCullDone = false;
            for (int i = 0; i < packet.ops.size(); i++) {
                FullFrameRenderThread.Op op = packet.ops.get(i);
                switch (op.kind) {
                    case FullFrameRenderThread.OP_CLEAR_AND_DRAW_GROUPS -> {
                        if (!this.frameBufferOpen) {
                            this.funnel.facet$ensureFrameRecording();
                        }
                        if (hoistedCullOp != null && !hoistedCullDone && this.commandState.recording()) {
                            hoistedCullDone = true;
                            this.owner.facet$replayLane1PrepareAndCull(hoistedCullOp, packet.frameId);
                        }
                        this.funnel.facet$replayDeferredGroupsOp(op);
                    }
                    case FullFrameRenderThread.OP_LANE1_PREPARE_AND_CULL -> {
                        if (!hoistedCullDone) {
                            if (!this.frameBufferOpen) {
                                this.funnel.facet$ensureFrameRecording();
                            }
                            if (this.commandState.recording()) {
                                hoistedCullDone = true;
                                this.owner.facet$replayLane1PrepareAndCull(op, packet.frameId);
                            }
                        }
                    }
                    case FullFrameRenderThread.OP_LANE1_PASS -> {
                        if (!this.frameBufferOpen) {
                            this.funnel.facet$ensureFrameRecording();
                        }
                        if (this.commandState.recording()) {
                            this.owner.facet$replayLane1Pass(op, packet.frameId);
                        }
                    }
                    case FullFrameRenderThread.OP_PRE_HAND_HIZ -> {
                        if (this.frameBufferOpen && this.commandState.recording()) {
                            this.facet$recordWorldPassHiZBuild();
                        } else {
                            this.preHandHiZReplayDrops++;
                        }
                    }
                    case FullFrameRenderThread.OP_HUD_COMPOSITE -> {
                        if (!this.frameBufferOpen) {
                            this.funnel.facet$ensureFrameRecording();
                        }
                        if (this.frameBufferOpen && this.commandState.recording()) {
                            this.funnel.facet$replayDeferredHudComposite(op);
                        }
                    }
                    case FullFrameRenderThread.OP_FINISH_AND_PRESENT -> {
                        if (this.frameBufferOpen) {
                            this.owner.facet$finishFrameBuffer();
                            this.presentSwapchain.facet$presentDeferredFrameOnWorker(packet.frameId);
                        }
                    }
                    case FullFrameRenderThread.OP_TEXTURE_PATCH_BATCH_END -> {
                        try {
                            if (op.patchTexture != null && op.patchBatch != null) {
                                op.patchTexture.submitDetachedPatchBatch(op.patchBatch);
                            }
                        } finally {
                            if (op.patchTexture != null) {
                                op.patchTexture.noteAsyncPatchBatchFinished();
                            }
                        }
                        if (this.fullFrameRenderThread != null) {
                            this.fullFrameRenderThread.animPacketsExecuted++;
                        }
                    }
                    default -> {
                    }
                }
            }
            if (packet.slot >= 0 && this.submissionPending && !this.frameBufferOpen) {
                facet$pollCompletedSlots();
            }
        } finally {
            // An operation that never ran, or refused, still owns its groups. Nothing else will ever see them.
            for (int i = 0; i < packet.ops.size(); i++) {
                retireUndrawnGroups(packet.ops.get(i));
            }
            if (replayTarget != null) {
                replayTarget.endPacketReplay();
            }
            FramebufferClearState.endPacketReplay();
            this.workerExpectedSlot = -1;
            this.workerRecordingFrameId = -1L;
        }
    }

    /** Waits spent on a slot whose previous submission had not completed when it was reused. */

    void createCommandResources() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandPoolCreateInfo poolInfo = VkCommandPoolCreateInfo.calloc(stack).sType$Default()
                    .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT)
                    .queueFamilyIndex(this.context.queueFamilyIndex());
            LongBuffer handle = stack.mallocLong(1);
            check(vkCreateCommandPool(this.context.device(), poolInfo, null, handle), "vkCreateCommandPool");
            this.commandPool = handle.get(0);

            VkCommandBufferAllocateInfo allocate = VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                    .commandPool(this.commandPool)
                    .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandBufferCount(FRAME_SLOTS);
            org.lwjgl.PointerBuffer buffers = stack.mallocPointer(FRAME_SLOTS);
            check(vkAllocateCommandBuffers(this.context.device(), allocate, buffers), "vkAllocateCommandBuffers");
            VkCommandBufferAllocateInfo auxAlloc = VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                    .commandPool(this.commandPool)
                    .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandBufferCount(FRAME_SLOTS * MAX_AUX_BUFFERS_PER_SLOT);
            org.lwjgl.PointerBuffer auxBuffers = stack.mallocPointer(FRAME_SLOTS * MAX_AUX_BUFFERS_PER_SLOT);
            check(vkAllocateCommandBuffers(this.context.device(), auxAlloc, auxBuffers), "vkAllocateCommandBuffers(aux)");
            for (int slot = 0; slot < FRAME_SLOTS; slot++) {
                // One buffer, one fence and one recording-lifecycle guard per frame slot: a slot is only reset or
                // re-recorded once its own submission has completed (see beginCommands), which is what lets several
                // frames be in flight without either one touching a buffer the other is reading.
                this.slotCommandBuffers[slot] = new VkCommandBuffer(buffers.get(slot), this.context.device());
                for (int aux = 0; aux < MAX_AUX_BUFFERS_PER_SLOT; aux++) {
                    this.slotAuxCommandBuffers[slot][aux] = new VkCommandBuffer(
                            auxBuffers.get(slot * MAX_AUX_BUFFERS_PER_SLOT + aux), this.context.device());
                }
                this.slotAuxUsed[slot] = 0;
                VkFenceCreateInfo slotFenceInfo = VkFenceCreateInfo.calloc(stack).sType$Default();
                check(vkCreateFence(this.context.device(), slotFenceInfo, null, handle), "vkCreateFence(slot " + slot + ")");
                this.slotFences[slot] = handle.get(0);
                this.slotCommandStates[slot] = new VulkanCommandBufferState(buffers.get(slot));
            }
            this.frameSlot = 0;
            this.nextFrameSlot = 0;
            this.commandBuffer = this.slotCommandBuffers[0];
            this.fence = this.slotFences[0];

            this.commandState = this.slotCommandStates[0];

            org.lwjgl.vulkan.VkPhysicalDeviceProperties properties =
                    org.lwjgl.vulkan.VkPhysicalDeviceProperties.calloc(stack);
            vkGetPhysicalDeviceProperties(this.context.physicalDevice(), properties);
            // timestampValidBits belongs to the queue family, not to the device limits, so it is read for the
            // family this backend submits on.
            IntBuffer familyCount = stack.mallocInt(1);
            vkGetPhysicalDeviceQueueFamilyProperties(
                    this.context.physicalDevice(), familyCount, null);
            org.lwjgl.vulkan.VkQueueFamilyProperties.Buffer families =
                    org.lwjgl.vulkan.VkQueueFamilyProperties.calloc((int) familyCount.get(0), stack);
            vkGetPhysicalDeviceQueueFamilyProperties(
                    this.context.physicalDevice(), familyCount, families);
            int family = Math.min(this.context.queueFamilyIndex(), families.capacity() - 1);
            long timestampValidBits = Integer.toUnsignedLong(families.get(Math.max(0, family)).timestampValidBits());
            this.timestampMask = timestampMaskForBits(timestampValidBits);
            this.timestampPeriod = properties.limits().timestampPeriod();
            // Writing timestamps on a queue that cannot record them, or with a zero period, produces meaningless
            // numbers; the overlay then keeps its "?? ms" instead of reporting fiction.
            this.timestampsUsable = this.timestampMask != 0L && this.timestampPeriod > 0.0f;
            // One query range of TIMESTAMP_SLOTS per frame slot: a frame's results then live in its own
            // slot's range until that slot records again, which is what lets the readback consume
            // snapshots in submit order instead of losing every confirmed snapshot but the newest
            // (see TerrainTimingReadback).
            org.lwjgl.vulkan.VkQueryPoolCreateInfo queryPool = org.lwjgl.vulkan.VkQueryPoolCreateInfo.calloc(stack)
                    .sType$Default().queryType(VK_QUERY_TYPE_TIMESTAMP).queryCount(TIMESTAMP_SLOTS * FRAME_SLOTS);
            if (this.timestampsUsable && !FORCE_NO_TIMESTAMPS) {
                check(vkCreateQueryPool(this.context.device(), queryPool, null, handle), "vkCreateQueryPool");
                this.timestampPool = handle.get(0);
            } else {
                // Pass timing is optional; the backend is not. Registering only when a queue can record timestamps
                // meant a device without them lost the backend entirely - the audit's item H, and a direct contradiction
                // of choosing features by capability rather than by assumption.
                this.timestampsUsable = false;
                this.reports.record("the queue cannot record timestamps, so pass timing is disabled; the backend registers anyway");
            }

            // Item 359: the pipeline-statistics pool, judged independently of the timestamps - a queue can
            // lack one and offer the other. Statistics are an instrument, never a precondition: a failed
            // creation is recorded and the backend registers anyway, and the summary says supported=false.
            if (this.context.pipelineStatisticsQuerySupported() && !TerrainStatisticsReport.forceDisabled()) {
                org.lwjgl.vulkan.VkQueryPoolCreateInfo statisticsPoolInfo =
                        org.lwjgl.vulkan.VkQueryPoolCreateInfo.calloc(stack).sType$Default()
                                .queryType(VK_QUERY_TYPE_PIPELINE_STATISTICS)
                                .queryCount(FRAME_SLOTS * STATS_PER_SLOT)
                                .pipelineStatistics(TerrainStatisticsReport.STATISTICS_MASK);
                LongBuffer statisticsHandle = stack.mallocLong(1);
                if (vkCreateQueryPool(this.context.device(), statisticsPoolInfo, null, statisticsHandle) == VK_SUCCESS) {
                    this.statisticsPool = statisticsHandle.get(0);
                    java.util.Arrays.fill(this.statisticsSlotReset, false);
                } else {
                    this.reports.record("the pipeline statistics query pool could not be created, so terrain statistics are disabled; the backend registers anyway");
                }
            }

            if (Lane2ImmediateRecorder.REFERENCE_RENDER) {
                // A reference render: the mod loads, the bootstrap completes and the fixture can query the device, but the
                // backend never registers - so no pass, no capture and no mixin takes anything, and OpenGL draws the whole
                // frame. Returning here instead of skipping only the registration also skipped the command registration
                // and made the fixture fail with "Vulkan bootstrap was expected but the command is missing".
                this.reports.record("reference render: the Vulkan backend is not installed, so the frame is OpenGL");
            } else {
                org.soutalab.facet.vulkan.FacetBackends.install(this.owner);
                org.soutalab.facet.vulkan.PanoramaSinkRegistry.noteLiveContext(this.context);
            }

        }
    }

    void destroyCommandResources() {
        if (this.timestampPool != 0) {
            vkDestroyQueryPool(this.context.device(), this.timestampPool, null);
            this.timestampPool = 0;
        }
        if (this.statisticsPool != 0) {
            vkDestroyQueryPool(this.context.device(), this.statisticsPool, null);
            this.statisticsPool = 0;
            java.util.Arrays.fill(this.statisticsSlotReset, false);
        }
        System.out.println("[Facet] FACET_FULL_FRAME_ASYNC " + this.fullFrameRenderThread.describe()
                + " entered=" + this.deferEnteredCount + " refused=" + this.deferRefusedCount
                + " lastRefusal=" + this.lastDeferRefusal);
        this.fullFrameRenderThread.close();
        for (int slot = 0; slot < FRAME_SLOTS; slot++) {
            if (this.captureRings[slot] != null) {
                this.slotCaptureSessions[slot].awaitRecording();
                this.captureRings[slot].close();
                this.captureRings[slot] = null;
            }
            if (this.slotFences[slot] != 0) {
                vkDestroyFence(this.context.device(), this.slotFences[slot], null);
                this.slotFences[slot] = 0;
                this.scheduler.releaseOnSlotReset(slot);
            }
            this.slotCommandBuffers[slot] = null;
            java.util.Arrays.fill(this.slotAuxCommandBuffers[slot], null);
            this.slotAuxUsed[slot] = 0;
            this.slotCommandStates[slot] = null;
        }
        // this.fence is an alias of one of the slot fences destroyed above, not a fourth handle: clearing it here is
        // what the separate destroy used to do by accident - vkDestroyFence on the same handle twice is invalid.
        this.fence = 0;
        if (this.commandPool != 0) {
            vkDestroyCommandPool(this.context.device(), this.commandPool, null);
            this.commandPool = 0;
            this.commandBuffer = null;
        }
        destroyReadback();
    }

    void destroyReadback() {
        if (this.readbackMapped != 0L && this.readbackMemory != 0L) {
            vkUnmapMemory(this.context.device(), this.readbackMemory);
            this.readbackMapped = 0L;
        }
        if (this.readbackBuffer != 0L) {
            vkDestroyBuffer(this.context.device(), this.readbackBuffer, null);
            this.readbackBuffer = 0L;
        }
        if (this.readbackMemory != 0L) {
            vkFreeMemory(this.context.device(), this.readbackMemory, null);
            this.readbackMemory = 0L;
        }
    }






    /**
     * Waits for the last submission of this backend to finish, and refuses to wait forever.
     * <p>
     * The fence exists from creation but is signalled only by a submission the driver accepted, so waiting on it when
     * nothing was submitted is a wait that can never end - which is exactly what a failed {@code vkQueueSubmit} leaves
     * behind: the previous code cleared the pending flag *before* waiting and passed {@code Long.MAX_VALUE}, so a
     * submission that never reached the queue, or a device that stopped making progress, hung the client instead of
     * ending the run. The wait is bounded now, the flag is cleared only once the wait has resolved, and the queue is
     * only drained after the fence actually signalled - draining a queue whose work never completes would hang in the
     * driver instead.
     */
    /**
     * Ends all work the device is doing, so resources can be released without the GPU still reading them.
     * <p>
     * <b>This wait cannot be bounded by the API.</b> {@code vkDeviceWaitIdle} takes no timeout, and it is the honest
     * call here because submissions from several command buffers and from the bridge's handoffs are outstanding at
     * once. The comment used to claim the frame waits' timeout applied to it, which was not true of the call it
     * describes - and a doc that promises a bound the code does not have is worse than no bound, because it stops
     * anyone adding one.
     * <p>
     * What is done instead: a watchdog names the stall. If the call has not returned after the same timeout the frame
     * waits use, one bounded line is recorded and {@code gpuStalled} is set, so a device that stopped making progress
     * leaves evidence and every later path that must not reset, re-record or free in-use resources already refuses on
     * that flag. The call itself still returns when the driver returns; nothing here can interrupt it.
     * <p>
     * Used for resource release/replacement, including a pair framebuffer's render-pass change.
     * Cache hits and initial pair-framebuffer creation do not call this wait.
     */
    /**
     * Whether a {@code vkDeviceWaitIdle} result is the device-loss report {@code settleGpu} absorbs as a
     * false return instead of an exception (item 416). Only {@code VK_ERROR_DEVICE_LOST} qualifies: it is the
     * one result that says the device is gone for good, so no caller's release may proceed and no reload is
     * served by dying on the detection.
     */
    static boolean facet$settleReportsDeviceLoss(int result) {
        return result == org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST;
    }

    /** What {@code settleGpu} does with one {@code vkDeviceWaitIdle} result (issue #451 migration). */
    enum facet$SettleWaitOutcome {
        /** The wait succeeded: the settle proceeds to its confirmation bookkeeping. */
        PROCEED,
        /** The wait reported a device loss: the settle notes the stall and returns false, releasing nothing. */
        ABSORB_DEVICE_LOSS,
        /** Any other failure: the settle notes the stall and keeps its throw. */
        THROW
    }

    /** Apply the wait result before confirming slots or releasing their resources. */
    static boolean acceptIdleResult(int result, String reason, Runnable markStalled,
                                    java.util.function.Consumer<String> report) {
        facet$SettleWaitOutcome waitOutcome = facet$settleWaitOutcome(result);
        if (waitOutcome != facet$SettleWaitOutcome.PROCEED) {
            markStalled.run();
            if (waitOutcome == facet$SettleWaitOutcome.ABSORB_DEVICE_LOSS) {
                // The device is already gone (issue #425, item 416): the wait did not lose it, it detected the
                // loss. Every caller of this wait already treats a false return as "release nothing" - delete()
                // stops, eviction keeps its regions, a recreation keeps the old target, the loading screen keeps
                // its resources - which is the only safe answer when nothing the GPU holds can be waited on.
                // Throwing instead turned a renderer reload whose teardown merely detected the loss into the
                // crash that reported it (the reporter's first report, on a scheduled task thread). Other
                // failures keep the throw: they are not a known-gone device, and absorbing them silently would
                // let a caller free resources under a GPU whose state nobody has established.
                report.accept("settleGpu(" + reason + "): vkDeviceWaitIdle returned VK_ERROR_DEVICE_LOST; the device is"
                        + " already lost, so nothing is released and the teardown stops here");
                return false;
            }
            throw new IllegalStateException("settleGpu(" + reason + "): vkDeviceWaitIdle returned " + result);
        }
        return true;
    }

    /**
     * The settle's whole decision over a wait result, as a pure function (issue #451: the contract that
     * used to be pinned by source-order grep over {@code settleGpu} is executed against this function
     * instead). The order is the contract: success proceeds, the device-loss report is absorbed, and
     * every other result throws - the rule is consulted for every failure, before the throw.
     */
    static facet$SettleWaitOutcome facet$settleWaitOutcome(int result) {
        if (result == org.lwjgl.vulkan.VK10.VK_SUCCESS) {
            return facet$SettleWaitOutcome.PROCEED;
        }
        return facet$settleReportsDeviceLoss(result)
                ? facet$SettleWaitOutcome.ABSORB_DEVICE_LOSS
                : facet$SettleWaitOutcome.THROW;
    }

    boolean settleGpu(String reason) {
        flushDeferredFrameAndAwaitIdle("settleGpu:" + reason);
        facet$watchDeviceWait(reason);
        if (this.gpuStalled) {
            // A stalled GPU means the last command buffer may never have been begun and never submitted, so its recorded
            // references are still live. Destroying the frame target or its framebuffers here is what validation reported as
            // "in use by VkCommandBuffer": on this path the resources are left for process exit instead.
            // It reports rather than throws: the exception reached Minecraft's render loop and killed the client on the
            // crash screen, which the idle-failure injection measured as exit 255 with no report at all.
            this.submissionStatistics.noteStalledTeardownSkips();
            this.reports.record("not releasing resources after a stall: " + reason);
            return false;
        }
        // Close the submission stream before the wait (T3 review M4): a frame
        // buffer still open or a batch still queued has not been submitted, so
        // waiting on the device alone would confirm nothing about it - and a
        // teardown gate composed of "no recording, nothing queued, everything
        // confirmed" could pass over work that was never sent. Finishing and
        // flushing here makes the wait below cover everything recorded so
        // far, which is what the gate's completion half then reads.
        if (this.context.facet$recordingOpen()) {
            this.owner.facet$finishFrameBuffer();
        }
        this.context.facet$flushBatchedSubmits();
        // Generation fence (item 23): vkDeviceWaitIdle below confirms only work already
        // submitted. A present job still sitting in the async submitter's queue is not
        // submitted yet, so the wait says nothing about it - and once this settle lets the
        // caller destroy the old frame target / swapchain generation, the worker would
        // submit that queued job against destroyed images (the resize-crossing submit
        // behind the 2026-12-07 device loss). Drain the queue first, while the generation
        // its jobs were recorded against is still alive; the drain is bounded and fails
        // fast on a recorded device loss, and jobs that still arrive stale at execution
        // are dropped unsent by the submitter's own generation check.
        this.context.facet$awaitAsyncPresentIdle();
        long start = System.nanoTime();
        int result = this.context.queueAccess().deviceWaitIdle(this.context.device());
        synchronized (this.deviceWaitLock) {
            // This call's wait returned: answer its own token so a late watchdog for it cannot call it a stall.
            this.deviceWaitFinishedToken = this.submissionStatistics.deviceWaitToken();
        }
        if (!acceptIdleResult(result, reason, this::noteStalled, this.reports::record)) {
            return false;
        }
        long millis = (System.nanoTime() - start) / 1_000_000L;
        if (millis > 200L) {
            this.reports.record("settleGpu(" + reason + ") waited " + millis + "ms for the device");
        }
        // A device-wide idle is a confirmation of every submission, whichever fence it carried: mark the slots so
        // the deferred bookkeeping (arena epochs, retired groups, the retire queue) can run before the callers free
        // the resources it covers.
        for (int slot = 0; slot < FRAME_SLOTS; slot++) {
            if (this.scheduler.isPending(slot)) {
                facet$noteSlotConfirmed(slot, false);
            }
        }
        return true;
    }


    /**
     * Starts the watchdog that names a {@code vkDeviceWaitIdle} which never returns.
     * <p>
     * A daemon thread rather than an interrupt: the call cannot be interrupted, so the only useful thing a watchdog can
     * do is leave evidence and set the flag the failure paths already key on. It is created per call and exits after
     * firing once, so a normal run costs one short-lived thread per teardown.
     */
    void facet$watchDeviceWait(String reason) {
        // Per-call token, not a shared boolean (audit A05). With one flag, a watchdog from an earlier wait that fires
        // late reads the flag a NEWER wait has already cleared and declares a stall for a wait that has only just
        // started - a false stall, and a false stall is expensive here because gpuStalled makes every later path
        // refuse to release resources. Each call takes the next token and only the watchdog holding the current one
        // may report; the wait's completion sets the token to "finished", so a late watchdog finds its own call
        // already answered.
        this.submissionStatistics.noteDeviceWaitToken();
        long token = this.submissionStatistics.deviceWaitToken();
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(IDLE_TIMEOUT_NANOS / 1_000_000L);
            } catch (InterruptedException interrupted) {
                return;
            }
            synchronized (this.deviceWaitLock) {
                if (this.submissionStatistics.deviceWaitToken() != token || this.deviceWaitFinishedToken == token) {
                    // Either a later wait has taken over (this watchdog is stale) or this call's wait already
                    // returned. Neither is a stall, and saying so is the whole point of the token.
                    return;
                }
                this.deviceWaitFinishedToken = token;
                this.gpuStalled = true;
                this.reports.record("settleGpu(" + reason + "): vkDeviceWaitIdle has not returned after "
                        + (IDLE_TIMEOUT_NANOS / 1_000_000_000L) + "s (wait token " + token
                        + "); the device has stopped making progress. No recorded work is reset, re-recorded or"
                        + " freed from here on.");
            }
        }, "facet-device-wait-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }


    /**
     * Waits for one frame slot's submission to complete.
     * <p>
     * OPT-08's retirement rule in one place: this slot's own fence decides whether the slot may be reused, and because
     * a Vulkan queue completes in submission order, a signalled fence also confirms every earlier submission - which is
     * what the sequence watermark records for the resource lists below.
     */
    boolean waitForSlot(int slot) {
        if (slot < 0 || slot >= FRAME_SLOTS || slotFences[slot] == 0 || !this.scheduler.isPending(slot)) {
            if (slot >= 0 && slot < FRAME_SLOTS) {
                // Nothing of this slot's is in flight. If it ever carried a submission, that submission's
                // confirmation already recycled its linear ring at the confirmation itself
                // (facet$noteSlotConfirmed), so there is nothing left to reset here.
                facet$drainBindlessReleases();
            }
            return true;
        }
        // A wait decision is actually being made for a pending submission: count the attempt here so
        // the early return above (nothing in flight, no wait at all) stays invisible, and give the
        // attempt its verdict below - fast when the timeline branch confirms the slot, fallback when
        // the fence wait is what confirms it. A timeline stall ends the wait without a verdict (the
        // fence never runs), so fast + fallback can honestly read below attempts.
        TIMELINE_WAIT_PATH.attempt();
        long deferredToken = this.slotDeferredTokens[slot];
        if (deferredToken != 0) {
            // The slot's submission is still queued in the batched list: the batch is submitted only when that
            // list flushes, so the flush has to happen before the wait or the wait blocks on a batch nothing
            // submitted yet.
            this.context.facet$flushBatchedSubmits();
            // If the batch was detached to AsyncPresentSubmitter and awaitIdle returned early while
            // Facet-Pack-Worker was still compiling cold shaders, wait for actual vkQueueSubmit before
            // starting the bounded GPU-execution timeline wait.
            this.context.facet$awaitDeferredTokenSubmitted(deferredToken, "frame slot wait");
            // Stage 2 + R-56: the batch this slot rode in signalled the frame timeline as it submitted, and on
            // a timeline device that counter value is the batch's only confirmation - the batch carries no
            // fence. The wait is a single counter wait on the value the batch was handed - the frame's one
            // permitted blocking wait. Its timeout disposition is the fence wait's, re-expressed on the same
            // await rather than by falling through to a second mechanism: the retries re-await the value, and
            // the stall latch and frame abandon after them are the established answer to a slot that will not
            // confirm. The fault-injection switches exercise this path now: they used to skip it deliberately
            // so the fence wait's failure shapes ran, and with no batch fence left those shapes live here -
            // the injected result is assigned after the real await, exactly as the fence path assigns it
            // after its real wait.
            long timelineValue = this.context.facet$timelineValueForDeferredToken(deferredToken);
            org.soutalab.facet.vulkan.hal.FrameTimeline timeline = this.context.frameTimeline();
            if (timeline != null && timelineValue > 0L) {
                long started = System.nanoTime();
                int result = timeline.awaitValueResult(timelineValue, IDLE_TIMEOUT_NANOS);
                this.facet$recordFrameWait(started);
                if (FENCE_WAIT_FAULT) {
                    // A wait that times out after the submission was accepted: the command buffer may still
                    // be in flight, so nothing it recorded may be reset, re-recorded or destroyed. This is
                    // the second half of the rule the submit fault covers, exercised on the slot wait that
                    // replaced the old queue-wide drain.
                    result = org.lwjgl.vulkan.VK10.VK_TIMEOUT;
                    System.out.println("[Facet] FACET_FENCE_TIMEOUT injected");
                }
                if (DEVICE_LOST_FAULT && result == org.lwjgl.vulkan.VK10.VK_SUCCESS
                        && this.injectedDeviceLosses == 0) {
                    // One lost device, once: reporting the loss after a real submission is the post-submit
                    // case the pre-submit vkQueueSubmit fault cannot produce - the queue took the command
                    // buffer and the answer is the device is gone.
                    this.injectedDeviceLosses++;
                    result = org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST;
                    System.out.println("[Facet] FACET_DEVICE_LOST injected");
                }
                if (result == org.lwjgl.vulkan.VK10.VK_TIMEOUT) {
                    // A timed-out wait is not by itself a dead device: a swapchain rebuild, a resize or a
                    // driver that is busy with a long submission all produce one, and latching on the first
                    // timeout stops the renderer for the rest of the session. The wait is retried a bounded
                    // number of times (per wait, not per session) before the latch, and both are counted -
                    // the fence wait's disposition, restated on this await (R-56).
                    this.submissionStatistics.noteIdleWaitTimeouts();
                    int retries = 0;
                    while (result == org.lwjgl.vulkan.VK10.VK_TIMEOUT && retries < IDLE_WAIT_RETRIES) {
                        retries++;
                        this.submissionStatistics.noteIdleWaitRetries();
                        this.reports.record("waitForSlot(" + slot + "): the timeline did not reach " + timelineValue
                                + " within " + (IDLE_TIMEOUT_NANOS / 1_000_000_000L) + "s; retry " + retries
                                + " of " + IDLE_WAIT_RETRIES + " before treating the device as stalled"
                                + " (timeouts=" + this.submissionStatistics.idleWaitTimeouts() + ")");
                        result = timeline.awaitValueResult(timelineValue, IDLE_TIMEOUT_NANOS);
                        if (FENCE_WAIT_FAULT) {
                            // The fault re-applies inside the retry loop (R-56 injection redesign): on a
                            // healthy device the real re-await answers SUCCESS at once, so a fault assigned
                            // only before the loop was always overwritten by the first retry and the stall
                            // seat behind the loop could never be exercised. Re-assigning after each
                            // re-await makes every retry read as the same timeout, so the wait runs its
                            // full bounded course (the initial wait plus IDLE_WAIT_RETRIES) and reaches
                            // noteStalled() below.
                            result = org.lwjgl.vulkan.VK10.VK_TIMEOUT;
                            System.out.println("[Facet] FACET_FENCE_TIMEOUT injected");
                        }
                    }
                }
                if (result == org.lwjgl.vulkan.VK10.VK_TIMEOUT) {
                    this.submissionStatistics.noteIdleWaitTimeouts();
                    this.noteStalled();
                    // The abandon-path flag clear, as on the fence path below (bughunt LANE-05 #3).
                    this.frameBufferOpen = false;
                    this.frameBufferOwnerThread = null;
                    this.funnel.frameTarget.abandonFrame("frame slot timeline timed out");
                    // The stalled frame's pack seat closes with it (D7 seat ruling:
                    // endNativeFrame on every exit path, GPU stall included).
                    org.soutalab.facet.vulkan.pack.ShaderPackRuntime.endNativeFrame(
                            org.soutalab.facet.vulkan.pack.ShaderPackRuntime.SeatCloseReason.STALL);
                    // The Lane 3 frame publication closes with it (same all-exit discipline).
                    DirectGlFrameBridge.unbindFrame();
                    return false;
                }
                if (result != org.lwjgl.vulkan.VK10.VK_SUCCESS
                        && result != org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST) {
                    this.reports.record("waitForSlot(" + slot + "): vkWaitSemaphores returned " + result);
                    this.noteStalled();
                    this.frameBufferOpen = false;
                    this.frameBufferOwnerThread = null;
                    this.funnel.frameTarget.abandonFrame("frame slot timeline wait failed: " + result);
                    // The failed frame's pack seat closes with it (D7 seat ruling, as on the
                    // timeout branch above: endNativeFrame on every exit path - BH1-3, this
                    // branch used to be the one exit that skipped it).
                    org.soutalab.facet.vulkan.pack.ShaderPackRuntime.endNativeFrame(
                            org.soutalab.facet.vulkan.pack.ShaderPackRuntime.SeatCloseReason.STALL);
                    // The Lane 3 frame publication closes with it (same all-exit discipline).
                    DirectGlFrameBridge.unbindFrame();
                    return false;
                }
                this.scheduler.noteSlotWait(true);
                // The batch is shared: the slot's confirm (and the flag's clear) runs inside the reclaim's
                // callback, once, rather than here - polling also frees every earlier entry the timeline
                // value covered. A device the wait reported lost surfaces from the poll instead: the poll's
                // counter read is where the loss is detected on this path.
                // When awaitValueResult returned VK_SUCCESS, the timeline is guaranteed >= timelineValue;
                // forward that confirmed value to the deferred poll and bindless drain so neither issues a
                // redundant vkGetSemaphoreCounterValue ioctl.
                long confirmedTimeline = result == org.lwjgl.vulkan.VK10.VK_SUCCESS ? timelineValue : -1L;
                long previousConfirmed = this.frameConfirmedTimelineValue;
                if (confirmedTimeline > 0L && confirmedTimeline > this.frameConfirmedTimelineValue) {
                    this.frameConfirmedTimelineValue = confirmedTimeline;
                }
                try {
                    this.context.facet$pollDeferredSubmits(confirmedTimeline);
                    facet$drainBindlessReleases();
                } finally {
                    if (!this.inBeginFramePoll) {
                        this.frameConfirmedTimelineValue = previousConfirmed;
                    }
                }
                // The timeline wait confirmed this slot - a success the bounded retries reached is
                // still the timeline's confirmation, so the final result decides the verdict.
                TIMELINE_WAIT_PATH.fast();
                return true;
            }
        }
        // The timeline branch did not confirm this slot (no timeline, no value, or the slot never
        // rode a batch): the fence wait below is the attempt's verdict.
        TIMELINE_WAIT_PATH.fallback();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer fences = stack.mallocLong(1);
            // A batched slot on a device without a timeline waits on its batch's fence, resolved from the
            // token it holds; a slot that submitted directly waits on its own fence. If a deferred token was
            // already reclaimed (e.g. by a concurrent poll), its fence resolves to VK_NULL_HANDLE (0L) and
            // the submission is already complete — never pass 0L to vkWaitForFences.
            long fenceHandle = deferredToken != 0
                    ? this.context.facet$fenceForDeferredToken(deferredToken) : this.slotFences[slot];
            fences.put(0, fenceHandle);
            long started = System.nanoTime();
            int result = fenceHandle == 0L
                    ? org.lwjgl.vulkan.VK10.VK_SUCCESS
                    : vkWaitForFences(this.context.device(), fences, true, IDLE_TIMEOUT_NANOS);
            this.facet$recordFrameWait(started);
            if (FENCE_WAIT_FAULT) {
                // A wait that times out after the submission was accepted: the command buffer may still be in flight, so
                // nothing it recorded may be reset, re-recorded or destroyed. This is the second half of the rule the
                // submit fault covers, exercised on the slot wait that replaced the old queue-wide drain.
                result = org.lwjgl.vulkan.VK10.VK_TIMEOUT;
                System.out.println("[Facet] FACET_FENCE_TIMEOUT injected");
            }
            if (DEVICE_LOST_FAULT && result == org.lwjgl.vulkan.VK10.VK_SUCCESS && this.injectedDeviceLosses == 0) {
                // One lost device, once: reporting the loss after a real submission is the post-submit case the
                // pre-submit vkQueueSubmit fault cannot produce - the queue took the command buffer and the answer
                // is the device is gone.
                this.injectedDeviceLosses++;
                result = org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST;
                System.out.println("[Facet] FACET_DEVICE_LOST injected");
            }
            if (result == org.lwjgl.vulkan.VK10.VK_TIMEOUT) {
                // A timed-out fence wait is not by itself a dead device: a swapchain rebuild, a resize or a driver that
                // is busy with a long submission all produce one, and latching on the first timeout stops the renderer for
                // the rest of the session - measured on the world-resize leg, where `stalledStops=1` after the resize
                // left `presentedImageFramesAtCapture=0` and no picture. The wait is retried a bounded number of times
                // (per wait, not per session) before the latch, and both are counted.
                this.submissionStatistics.noteIdleWaitTimeouts();
                int retries = 0;
                while (result == org.lwjgl.vulkan.VK10.VK_TIMEOUT && retries < IDLE_WAIT_RETRIES) {
                    retries++;
                    this.submissionStatistics.noteIdleWaitRetries();
                    this.reports.record("waitForSlot(" + slot + "): the fence did not signal within "
                            + (IDLE_TIMEOUT_NANOS / 1_000_000_000L) + "s; retry " + retries + " of "
                            + IDLE_WAIT_RETRIES + " before treating the device as stalled (timeouts="
                            + this.submissionStatistics.idleWaitTimeouts() + ")");
                    result = vkWaitForFences(this.context.device(), fences, true, IDLE_TIMEOUT_NANOS);
                    if (FENCE_WAIT_FAULT) {
                        // The fault re-applies inside the retry loop, as on the timeline branch above
                        // (R-56 injection redesign): without the re-assignment the first retry's real
                        // wait overwrote the one pre-loop forgery with its true SUCCESS and the stall
                        // seat behind the loop stayed unreachable for this injection.
                        result = org.lwjgl.vulkan.VK10.VK_TIMEOUT;
                        System.out.println("[Facet] FACET_FENCE_TIMEOUT injected");
                    }
                }
            }
            if (result == org.lwjgl.vulkan.VK10.VK_TIMEOUT) {
                this.submissionStatistics.noteIdleWaitTimeouts();
                this.noteStalled();
                // An abandoned frame is not "the frame is still recording": the flag must not route the
                // next beginCommands into the buffer whose recording the abandon just discards. Cleared on the
                // abandon paths only - this clear used to run unconditionally before both checks, so a wait that
                // merely succeeded while a frame was open (the immediate-window waitForIdle path) cleared the
                // flag behind its owner's back and the next beginCommands took the new-begin path into a
                // "nested begin" failure (bughunt LANE-05 #3).
                this.frameBufferOpen = false;
                this.frameBufferOwnerThread = null;
                this.funnel.frameTarget.abandonFrame("frame slot fence timed out");
                // The stalled frame's pack seat closes with it (D7 seat ruling:
                // endNativeFrame on every exit path, GPU stall included).
                org.soutalab.facet.vulkan.pack.ShaderPackRuntime.endNativeFrame(
                        org.soutalab.facet.vulkan.pack.ShaderPackRuntime.SeatCloseReason.STALL);
                // The Lane 3 frame publication closes with it (same all-exit discipline).
                DirectGlFrameBridge.unbindFrame();
                return false;
            }
            if (result != org.lwjgl.vulkan.VK10.VK_SUCCESS
                    && result != org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST) {
                this.reports.record("waitForSlot(" + slot + "): vkWaitForFences returned " + result);
                this.noteStalled();
                // The abandon-path flag clear, as in the timeout branch above (bughunt LANE-05 #3).
                this.frameBufferOpen = false;
                this.frameBufferOwnerThread = null;
                this.funnel.frameTarget.abandonFrame("frame slot fence failed: " + result);
                // The failed frame's pack seat closes with it (D7 seat ruling, as on the
                // timeout branch above: endNativeFrame on every exit path - BH1-3, this
                // branch used to be the one exit that skipped it).
                org.soutalab.facet.vulkan.pack.ShaderPackRuntime.endNativeFrame(
                        org.soutalab.facet.vulkan.pack.ShaderPackRuntime.SeatCloseReason.STALL);
                // The Lane 3 frame publication closes with it (same all-exit discipline).
                DirectGlFrameBridge.unbindFrame();
                return false;
            }
            this.scheduler.noteSlotWait(true);
            if (deferredToken != 0) {
                // The batch fence is shared: the slot's confirm (and the flag's clear) runs inside the reclaim's
                // callback, once, rather than here - polling also frees every earlier entry the fence covered.
                this.context.facet$pollDeferredSubmits();
            } else {
                facet$noteSlotConfirmed(slot, result == org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST);
            }
            // The confirmation above - direct, or inside the reclaim callback the poll just ran - has
            // already recycled the slot's linear ring at the confirmation tail.
            facet$drainBindlessReleases();
            return true;
        }
    }


    /**
     * Advances the bindless binding's deferred releases against the merged completion currency
     * (Stage 5 stage 3, section 3.5). Called only from {@link #waitForSlot(int)}'s success exits -
     * the frame loop's one completion gate -
     * so a retired texture's array slot is freed only once the counter says every submission that
     * could still sample it has completed. The peek form is deliberate: a frame that never created
     * the binding has nothing to drain.
     */
    void facet$drainBindlessReleases() {
        org.soutalab.facet.vulkan.bindless.BindlessTextureBinding binding =
                this.context.facet$bindlessBindingOrNull();
        if (binding != null) {
            long knownCompleted = this.frameConfirmedTimelineValue;
            if (knownCompleted > 0L && this.context.frameTimeline() != null) {
                binding.advance(knownCompleted);
            } else {
                binding.advance(this.context.facet$slabCompletedValue());
            }
            // Slot dump instrument tick (no-op unless -Dfacet.debug.bindlessSlotDump is set).
            this.owner.facet$registry().facet$maybeDumpBindlessSlots();
        }
    }


    /**
     * Confirms every pending slot whose submission is already confirmed - by its fence's signal, or, for a
     * batched slot on a timeline device, by the counter reaching its batch's value - without blocking.
     * <p>
     * This is the shape the per-submission drains were replaced by: a submission's completion is observed where a
     * later step can use it - at the next begin, the next window, the next poll after a flush - rather than being
     * paid for on the spot by the render thread. Returns how many slots were confirmed, which callers use for the
     * "nothing is in flight anymore" statement the retire queue needs.
     */
    int facet$pollCompletedSlots() {
        this.scheduler.notePoll(false);
        int confirmed = 0;
        org.soutalab.facet.vulkan.hal.FrameTimeline timeline = this.context.frameTimeline();
        long timelineCompleted = this.frameConfirmedTimelineValue;
        boolean queriedTimeline = false;
        boolean timelinePolled = false;
        for (int slot = 0; slot < FRAME_SLOTS; slot++) {
            if (!this.scheduler.isPending(slot) || this.slotFences[slot] == 0) {
                continue;
            }
            long deferredToken = this.slotDeferredTokens[slot];
            if (deferredToken != 0) {
                // Batched slot: its confirm lives in the reclaim callback, so the poll only triggers the
                // context poll - a confirmed batch reclaims the entry, which runs the slot confirmation
                // exactly once. On a timeline device the confirmation is the counter reaching the batch's
                // value (R-56: the batch has no fence to query; a lost device surfaces from the counter
                // read itself, as the check inside completedValue). Read the timeline counter at most once
                // across all slots and pass that value into facet$pollDeferredSubmits so the poll does not
                // issue redundant vkGetSemaphoreCounterValue ioctls. On the fallback path the batch's fence,
                // resolved from the token, is queried as before.
                if (timeline != null) {
                    long timelineValue = this.context.facet$timelineValueForDeferredToken(deferredToken);
                    if (timelineValue > 0L) {
                        if (timelineCompleted < timelineValue && !queriedTimeline) {
                            timelineCompleted = timeline.completedValue();
                            queriedTimeline = true;
                            if (this.inBeginFramePoll && timelineCompleted > this.frameConfirmedTimelineValue) {
                                this.frameConfirmedTimelineValue = timelineCompleted;
                            }
                        }
                        if (timelineCompleted >= timelineValue) {
                            if (!timelinePolled) {
                                this.context.facet$pollDeferredSubmits(timelineCompleted);
                                timelinePolled = true;
                            }
                            confirmed++;
                            this.scheduler.notePollConfirmation();
                        }
                    }
                    continue;
                }
                int deferredStatus = vkGetFenceStatus(this.context.device(),
                        this.context.facet$fenceForDeferredToken(deferredToken));
                if (deferredStatus == org.lwjgl.vulkan.VK10.VK_SUCCESS
                        || deferredStatus == org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST) {
                    this.context.facet$pollDeferredSubmits();
                    confirmed++;
                    this.scheduler.notePollConfirmation();
                }
                continue;
            }
            int status = vkGetFenceStatus(this.context.device(), this.slotFences[slot]);
            if (status == org.lwjgl.vulkan.VK10.VK_SUCCESS) {
                confirmed++;
                this.scheduler.notePollConfirmation();
                facet$noteSlotConfirmed(slot, false);
            } else if (status == org.lwjgl.vulkan.VK10.VK_NOT_READY) {
                // Still in flight: the next user of this slot pays the bounded wait, not this thread.
            } else if (status == org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST) {
                // Completion-equivalent for pending purposes: nothing will ever run, and the resources the
                // submission named are as free as they will ever get.
                confirmed++;
                this.scheduler.notePollConfirmation();
                facet$noteSlotConfirmed(slot, true);
            } else {
                this.reports.record("pollCompletedSlots: vkGetFenceStatus returned " + status + " for slot " + slot);
            }
        }
        return confirmed;
    }


    /**
     * The deferred counterpart of the slot's own {@code vkQueueSubmit}: the ended slot buffer joins the batched
     * list, and the token naming the batch is recorded as this slot's completion proxy until the reclaim runs the
     * confirmation. Every piece of bookkeeping the direct submit performs (pending bit, sequence, retirement) is
     * the coordinator's own code - the only change is where the queue sees the work.
     */
    public void facet$submitSlotDeferred(org.lwjgl.vulkan.VkCommandBuffer commandBuffer, long[] waitSemaphores,
            int[] waitStages, long[] signalSemaphores) {
        final int slot = this.frameSlot;
        this.slotSubmitNanos[slot] = System.nanoTime();
        // #1494 K4 instrument: stamp the entry with this frame's recording generation.
        this.context.facet$setEntryRecordingFrameHint(this.recordingFrameId());
        this.slotDeferredTokens[slot] = this.context.facet$submitDeferredFrame(
                commandBuffer, waitSemaphores, waitStages, signalSemaphores, slot,
                lost -> facet$noteSlotConfirmed(slot, lost.booleanValue()));
        facet$snapshotTimingState();
    }


    /**
     * Moves this frame's accumulated timestamp state into a per-submission snapshot, at the one point
     * where the state is final: the frame's buffer has ended and its submission is queued. The live
     * accumulators restart empty for the next recording, and the readback consumes the snapshot only
     * once the scheduler confirms this submission - the wait the old read-the-live-state shape could
     * not make, because by the next begin the accumulators already described a newer, still
     * unconfirmed frame and were cleared either way. The sequence is the one the coordinator's
     * bookkeeping is about to stamp for this submission: the same {@code submitSequence() + 1} the
     * arena's in-flight marking reads in that bookkeeping. A frame that timed nothing queues no
     * snapshot and files nothing, which is what keeps its terrain column at zero rather than at a
     * stale sum.
     */
    void facet$snapshotTimingState() {
        if (this.funnel.timestampSlots == 0 && !this.immediatePassTimed && !this.frameGpuTimed) {
            return;
        }
        this.timingReadback.offer(new TerrainTimingReadback.Snapshot(
                this.scheduler.submitSequence() + 1L, this.frameId, facet$timestampPoolBase(),
                this.funnel.timestampSlots, new java.util.HashMap<>(this.timestampPasses),
                new java.util.HashMap<>(this.timestampPackPassNames),
                this.windowTimestampCount,
                java.util.Arrays.copyOf(this.funnel.windowTimestampTargets, this.windowTimestampCount),
                this.immediatePassTimed, this.frameGpuTimed,
                this.gpuMarkCount, java.util.Arrays.copyOf(this.gpuMarkLabels, this.gpuMarkCount)));
        this.timestampPasses.clear();
        this.timestampPackPassNames.clear();
        this.funnel.timestampSlots = 0;
        this.windowTimestampCount = 0;
        this.immediatePassTimed = false;
        this.frameGpuTimed = false;
        this.gpuMarkCount = 0;
    }


    /** Stamps the direct (non-deferred) submit path, which the frame coordinator drives itself. */
    public void facet$noteDirectSubmit() {
        this.slotSubmitNanos[this.frameSlot] = System.nanoTime();
    }


    /**
     * The bookkeeping one confirmed slot completion makes true: the fence was observed signalled (or the device
     * reported lost, which is completion-equivalent for pending purposes), so the slot may be re-recorded and every
     * resource gated on its sequence may be released.
     * <p>
     * Every route that confirms a slot runs through this one tail - the slot wait's success exits, the
     * completion poll, the deferred submits' reclaim callback, a device-wide idle - so the per-frame
     * linear ring's reset hangs off this method rather than off any one route: the confirmation recorded
     * here is exactly the reset gate's precondition (Stage 2), and a route that confirms without passing
     * here does not exist.
     */
    void facet$noteSlotConfirmed(int slot, boolean lostDevice) {
        long submitNanos = this.slotSubmitNanos[slot];
        if (submitNanos != 0L) {
            this.slotSubmitNanos[slot] = 0L;
            facet$noteSubmitToFence(slot, System.nanoTime() - submitNanos);
        }
        this.slotDeferredTokens[slot] = 0;
        this.scheduler.noteCompleted(slot, this.scheduler.slotSubmitSequence(slot));
        // Queue order: this submission's completion implies every earlier one finished too, and the
        // scheduler's noteCompleted records exactly that.
        if (this.slotCommandStates[slot].state() == VulkanCommandBufferState.State.PENDING) {
            this.slotCommandStates[slot].completed();
        }
        if (this.scheduler.completedSubmitSequence() >= this.scheduler.submitSequence()) {
            this.submissionPending = false;
        }
        VulkanContext.noteCompletionConfirmed(lostDevice);
        facet$onSubmissionConfirmed();
        // Stage 2's reset gate, seated AFTER facet$onSubmissionConfirmed() (#1541/#1542/#1130):
        // releaseRetiredImmediateGroups() inside facet$onSubmissionConfirmed() releases the retired
        // ring holds for this slot first so the slot reset below reclaims the cursor
        // immediately instead of deferring while retired holds are still live (which caused slot 0
        // to grow monotonically to 32 MiB and throw FrameRingExhaustedException on even frames).
        this.context.facet$resetFrameLinearSlot(slot);
    }


    /**
     * The shared "a submission was confirmed" tail: the arena's completion epoch advances, and every retired group
     * whose submission sequence is covered by the watermark may be released now.
     */
    void facet$onSubmissionConfirmed() {
        if (this.frameArena != null) {
            this.frameArena.completed(VulkanContext.completedEpoch(), this.scheduler.completedSubmitSequence());
        }
        this.funnel.releaseRetiredImmediateGroups();
        if (this.frameArena != null) {
            this.frameArena.reclaim(VulkanContext.completedEpoch());
        }
        if (!this.funnel.facet$recordingOpen()
                && this.scheduler.completedSubmitSequence() >= this.scheduler.submitSequence()
                && this.funnel.immediateGroups.isEmpty() && this.funnel.currentImmediateMesh == null) {
            // The retire queue is drained per device: this device's entries may only flush when nothing of this
            // device is in flight at all - the same statement the drain used to establish, reached here through
            // the watermark. Another device's entries wait for that device's own drain (L06-01/BH10-09).
            int drained = VulkanRetireQueue.flushFor(this.context.device().address());
            if (drained > 0) {
                this.submissionStatistics.addRetiredFlushes(drained);
                // #1626 instrument (site F2): see the F1 note in the frame-begin drain.
                if (VulkanDiagnostics.enabled()) {
                    System.out.println("[Facet] FACET_RETIRE_FLUSH site=F2 drained=" + drained
                            + " submitSeq=" + this.scheduler.submitSequence()
                            + " completedSeq=" + this.scheduler.completedSubmitSequence()
                            + " pendingBatched=" + this.context.facet$pendingBatchedSubmitCount());
                }
            }
        }
    }


    /** How long a wait for the GPU will be tolerated before the run ends rather than hanging. */
    static final long IDLE_TIMEOUT_NANOS = 5_000_000_000L;

    /**
     * How many times a timed-out fence wait is retried before the renderer latches. A resize or a swapchain rebuild
     * produces transient timeouts; a device that has genuinely stopped produces one on every attempt. Counted as
     * {@code idleWaitTimeouts}/{@code idleWaitRetries} so the report says which of the two happened.
     */
    static final int IDLE_WAIT_RETRIES = 3;


    /**
     * Debug aid: copies the first vertices of the buffer the first draw uses into host-visible memory and decodes
     * them. It answers the one question the CPU-side logs cannot: what the GPU actually holds.
     */
    void ensureReadback() {
        if (this.readbackBuffer != 0) {
            return;
        }
        long buffer = 0L;
        long memory = 0L;
        long mapped = 0L;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkBufferCreateInfo create = org.lwjgl.vulkan.VkBufferCreateInfo.calloc(stack).sType$Default()
                    .size(READBACK_SLOTS * 64L).usage(VK_BUFFER_USAGE_TRANSFER_DST_BIT).sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer handle = stack.mallocLong(1);
            check(vkCreateBuffer(this.context.device(), create, null, handle), "vkCreateBuffer(readback)");
            buffer = handle.get(0);
            org.lwjgl.vulkan.VkMemoryRequirements requirements = org.lwjgl.vulkan.VkMemoryRequirements.calloc(stack);
            vkGetBufferMemoryRequirements(this.context.device(), buffer, requirements);
            org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties properties =
                    org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties.calloc(stack);
            vkGetPhysicalDeviceMemoryProperties(this.context.physicalDevice(), properties);
            int type = -1;
            for (int i = 0; i < properties.memoryTypeCount(); i++) {
                int flags = properties.memoryTypes(i).propertyFlags();
                if ((requirements.memoryTypeBits() & (1 << i)) != 0
                        && (flags & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT) != 0
                        && (flags & VK_MEMORY_PROPERTY_HOST_COHERENT_BIT) != 0) {
                    type = i;
                    break;
                }
            }
            if (type < 0) {
                throw new IllegalStateException("No host-visible coherent memory type for the debug readback");
            }
            org.lwjgl.vulkan.VkMemoryAllocateInfo allocate = org.lwjgl.vulkan.VkMemoryAllocateInfo.calloc(stack)
                    .sType$Default().allocationSize(requirements.size()).memoryTypeIndex(type);
            if (org.soutalab.facet.vulkan.VulkanAllocationFault.shouldFail("FrameCoordinator:readbackStaging")) {
                throw new IllegalStateException("injected allocation failure: FrameCoordinator:readbackStaging");
            }
            check(VulkanContext.allocateMemory(this.context.device(), allocate, handle, "readbackStaging"), "vkAllocateMemory(readback)");
            memory = handle.get(0);
            check(vkBindBufferMemory(this.context.device(), buffer, memory, 0),
                    "vkBindBufferMemory(readback)");
            org.lwjgl.PointerBuffer pointer = stack.mallocPointer(1);
            check(vkMapMemory(this.context.device(), memory, 0, READBACK_SLOTS * 64L, 0, pointer), "vkMapMemory(readback)");
            mapped = pointer.get(0);
            this.readbackBuffer = buffer;
            this.readbackMemory = memory;
            this.readbackMapped = mapped;
        } catch (RuntimeException | Error error) {
            if (mapped != 0L && memory != 0L) {
                vkUnmapMemory(this.context.device(), memory);
            }
            if (buffer != 0L) {
                vkDestroyBuffer(this.context.device(), buffer, null);
            }
            if (memory != 0L) {
                vkFreeMemory(this.context.device(), memory, null);
            }
            throw error;
        }
    }

    void readBackAndLog() {
        this.readbackPending = false;
        this.readbackDone = true;
        if (!this.funnel.waitForIdle()) throw new IllegalStateException("readback fence did not complete");
        ByteBuffer view = MemoryUtil.memByteBuffer(this.readbackMapped,
                Math.max(READBACK_COPY_BYTES, this.readbackSlots * READBACK_COPY_BYTES));
        view.order(java.nio.ByteOrder.LITTLE_ENDIAN);
        StringBuilder line = new StringBuilder("gpu draws:");
        int colourCounts = 0;
        it.unimi.dsi.fastutil.ints.Int2IntRBTreeMap histogram = new it.unimi.dsi.fastutil.ints.Int2IntRBTreeMap();
        for (int slot = 0; slot < this.readbackSlots; slot++) {
            if (!this.readbackValid[slot]) {
                // The copy for this slot was refused, so the block holds whatever was there before it. Decoding it
                // would put a stale colour into the histogram and into the diagnostic this exists to be.
                continue;
            }
            int base = slot * READBACK_COPY_BYTES;
            int colour = view.getInt(base + 12);
            histogram.put(colour, histogram.get(colour) + 1);
            if (slot < 10) {
                line.append(" [").append(slot).append("] colour=0x").append(Integer.toHexString(colour))
                        .append(" light=0x").append(Integer.toHexString(view.getInt(base + 24)))
                        .append(" pos=(").append(Lane2ImmediateRecorder.fmt(view.getFloat(base))).append(',')
                        .append(Lane2ImmediateRecorder.fmt(view.getFloat(base + 4))).append(',')
                        .append(Lane2ImmediateRecorder.fmt(view.getFloat(base + 8))).append(')');
            }
        }
        colourCounts = histogram.size();
        line.append(" distinctColours=").append(colourCounts).append(" histogram=");
        int shown = 0;
        for (it.unimi.dsi.fastutil.ints.Int2IntMap.Entry e : histogram.int2IntEntrySet()) {
            if (shown++ >= 8) break;
            line.append('0').append(Integer.toHexString(e.getIntKey())).append('x').append(e.getIntValue()).append(' ');
        }
        this.reports.record(line.toString());
        // stdout as well as the list: this is the only place that shows what the GPU holds rather than what the CPU
        // wrote, and the diagnostics list is not printed by every run.
        if (VERTEX_DIAGNOSTICS) {
            System.out.println("[Facet] FACET_GPU_VERTEX " + line);
        }
    }

    static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(operation + " returned " + result);
        }
    }

    public void updateTimings() {
        // The vertex readback is read once per run, after a frame that recorded its copies: this is the frame boundary.
        // Wait until at least two draws were remembered: the first frame of a session draws almost nothing, and reading
        // then would report a single vertex and say nothing about the sections that are actually visible.
        if (VERTEX_DIAGNOSTICS && !this.readbackDone && this.readbackSlots >= READBACK_SLOTS / 2) readBackAndLog();
        // The immediate window count is per frame. The measurement that forced the limit: the first window of a frame
        // left the framebuffer at 150.46 before and after, and the second turned it to 0.0 with the GL state restored
        // unchanged, which is what blackened the captured frame.
        // A flush is not a frame: it increments the flush count and leaves the frame's budget and counters alone (S11).
        this.funnel.immediateStatistics.noteFlushCount();
        this.funnel.framesSeen++;
        // The lightmap is refreshed by Minecraft every frame through DynamicTexture, whose upload path no hook of this
        // project has been able to reach without crashing the client. Dropping the mirrors here makes the next use of
        // each re-read its GL texture; the interval is a property so the cost can be measured rather than assumed.
        if (MIRROR_REFRESH_FRAMES > 0 && (++this.mirrorRefreshCounter % MIRROR_REFRESH_FRAMES) == 0) {
            if (this.funnel.textureRegistry != null) {
                this.funnel.textureRegistry.invalidateAll();
                this.mirrorRefreshes++;
            }
        }
        // Item 359: the statistics read stands outside updateTimingsBody on purpose - that body's early
        // return (no timestamp pool, or no pass timed this frame) must not be able to starve this read, or a
        // timestamp-less device would report a silent instrument, which reads as "nothing was drawn".
        readPipelineStatistics();
        // K-8 (q-facet-v040-0335): the memory-budget window line stands outside updateTimingsBody for
        // the same reason. Its query (vkGetPhysicalDeviceMemoryProperties2) needs no timestamp, yet
        // inside the body it printed only when a timing snapshot was consumed - so a queue that cannot
        // record timestamps (or facet.vulkan.forceNoTimestamps), a window frame whose snapshot was
        // dropped overwritten, or a failed pool read all silenced it even with memoryBudget enabled,
        // breaking the report's own "supported=false still prints" guarantee. Driven here, keyed on
        // the live frame id, the line is due every EVERY_FRAME frames regardless of timing state;
        // the heap picture it prints is the driver's current state, not a past frame's, so the live
        // key loses nothing the snapshot key protected (unlike the pass report, which stays inside).
        if (this.context != null) {
            MemoryBudgetReport.printIfDue(this.frameId, this.context.physicalDevice(),
                    this.context.memoryBudgetSupported());
        }
        updateTimingsBody();
    }

    /** The frame template pick, at the seat the old coordinator entry occupied inside the frame
     *  begin (D7 section 4.2 (i)): the direct-GL slot is published, the template is chosen and the
     *  per-frame stage record starts clean. The pick is always the fixed template (Q-B ruling):
     *  the pack template is reached only by promotion, never here, and the pack window state
     *  starts closed - a window that escaped its closes (the world-pass return and every
     *  native-frame exit) must not leak into this frame, the same leak discipline the native
     *  pack seat itself keeps at this seat. */
    void pickFrameTemplate(boolean modFboRequested) {

        VulkanContext context = this.context;
        if (context != null) context.setDirectGlFrameSlot(this.frameSlot);
        this.frameTemplate = selectTemplate(modFboRequested);
        this.frameModFboRequested = modFboRequested;
        this.packWindowOpen = false;
        this.packWindowFrameId = -1L;
        java.util.Arrays.fill(this.stageEntered, false);
        this.lastStage = null;
        this.vanillaHiZBuiltThisFrame = false;
        this.worldEndHiZSkippedThisFrame = false;
        // #1542: Never let an unconsumed deferred depth-only main clear (e.g. from the previous
        // frame's HUD setupOverlayRendering()) cross a frame boundary and wipe Lane 1 terrain depth
        // ahead of the first Lane 3 vehicle draw in the new frame. Only a clear parked before the
        // last present crossed one: a screen with no world clears depth before anything opens its
        // frame (the native panorama opens it), and dropping that clear left the depth of the
        // previous screen under the next one.
        if (this.funnel != null && this.funnel.deferredMainPreClear != null
                && this.funnel.deferredMainPreClearPresent != this.funnel.facet$presentCount) {
            this.funnel.deferredMainPreClear = null;
            this.funnel.deferredDepthClearsDroppedAtFrameBegin++;
        }
    }

    /** Whether a stack-frame class is one of the three seats the monolith split into (E7): the
     *  stack-walk filters that used to skip the monolith's own frames skip all three seats now. */
    static boolean isSeatClass(String className) {
        return className.startsWith("org.soutalab.facet.vulkan.Lane2ImmediateRecorder")
                || className.startsWith("org.soutalab.facet.vulkan.FrameCoordinator")
                || className.startsWith("org.soutalab.facet.vulkan.VulkanBackendAdapter");
    }

    /** L5: per-coordinator cache of the immutable main-frame publication pair (targets + images). */
    private final MainFramePublicationCache mainFramePublicationCache = new MainFramePublicationCache();

    record MainFramePublication(
            org.soutalab.facet.core.frame.ActiveRenderTargets targets,
            DirectGlFrameBridge.MainImages images) {
    }

    /**
     * Small fixed-size associative cache for {@link MainFramePublication} keyed by every non-constant
     * input to {@link org.soutalab.facet.core.frame.ActiveRenderTargets} and
     * {@link DirectGlFrameBridge.MainImages}:
     * {@code (colorImage, colorView, colorFormat, depthImage, depthStencilView, depthFormat, width, height)}.
     * Holds all swapchain borrow images plus the owned fallback image simultaneously across frames;
     * any resize, swapchain rebuild, format change, or handle replacement misses and builds a fresh
     * immutable pair.
     */
    static final class MainFramePublicationCache {
        static final int CAPACITY = 8;

        private final long[] colorImages = new long[CAPACITY];
        private final long[] colorViews = new long[CAPACITY];
        private final int[] colorFormats = new int[CAPACITY];
        private final long[] depthImages = new long[CAPACITY];
        private final long[] depthStencilViews = new long[CAPACITY];
        private final int[] depthFormats = new int[CAPACITY];
        private final int[] widths = new int[CAPACITY];
        private final int[] heights = new int[CAPACITY];
        private final MainFramePublication[] values = new MainFramePublication[CAPACITY];
        private int count;
        private int cursor;

        MainFramePublication getOrCreate(
                long colorImage, long colorView, int colorFormat,
                long depthImage, long depthStencilView, int depthFormat,
                int width, int height) {
            for (int i = 0; i < this.count; i++) {
                if (this.colorViews[i] == colorView
                        && this.colorImages[i] == colorImage
                        && this.depthStencilViews[i] == depthStencilView
                        && this.depthImages[i] == depthImage
                        && this.widths[i] == width
                        && this.heights[i] == height
                        && this.colorFormats[i] == colorFormat
                        && this.depthFormats[i] == depthFormat) {
                    return this.values[i];
                }
            }
            org.soutalab.facet.core.frame.ActiveRenderTargets mainTargets =
                    new org.soutalab.facet.core.frame.ActiveRenderTargets(
                            java.util.List.of(new org.soutalab.facet.core.frame.ActiveRenderTargets.RenderTargetView(
                                    colorView, colorFormat,
                                    org.soutalab.facet.core.frame.ActiveRenderTargets.LoadOp.LOAD,
                                    org.soutalab.facet.core.frame.ActiveRenderTargets.StoreOp.STORE)),
                            depthStencilView != 0L
                                    ? new org.soutalab.facet.core.frame.ActiveRenderTargets.RenderTargetView(
                                            depthStencilView, depthFormat,
                                            org.soutalab.facet.core.frame.ActiveRenderTargets.LoadOp.LOAD,
                                            org.soutalab.facet.core.frame.ActiveRenderTargets.StoreOp.STORE)
                                    : null,
                            width, height);
            DirectGlFrameBridge.MainImages mainImages = new DirectGlFrameBridge.MainImages(
                    colorImage, GllessFrameTarget.COLOR_RENDER_LAYOUT,
                    depthImage, GllessFrameTarget.DEPTH_RENDER_LAYOUT,
                    VulkanDepthFormat.hasStencil(depthFormat));
            MainFramePublication created = new MainFramePublication(mainTargets, mainImages);
            int slot = this.count < CAPACITY ? this.count++ : this.cursor;
            this.cursor = (slot + 1) % CAPACITY;
            this.colorImages[slot] = colorImage;
            this.colorViews[slot] = colorView;
            this.colorFormats[slot] = colorFormat;
            this.depthImages[slot] = depthImage;
            this.depthStencilViews[slot] = depthStencilView;
            this.depthFormats[slot] = depthFormat;
            this.widths[slot] = width;
            this.heights[slot] = height;
            this.values[slot] = created;
            return created;
        }
    }
}
