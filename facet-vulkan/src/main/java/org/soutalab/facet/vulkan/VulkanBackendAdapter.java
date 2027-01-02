package org.soutalab.facet.vulkan;

import org.soutalab.facet.vulkan.lane2.Lane2ImmediateState;

import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import org.soutalab.facet.harness.HarnessConfig;
import org.soutalab.facet.vulkan.DynamicLightService;
import org.soutalab.facet.vulkan.hud.HudCacheRuntime;
import org.soutalab.facet.vulkan.pack.ShaderPackRuntime;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkClearValue;
import org.lwjgl.vulkan.VkSubmitInfo;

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
 * Terrain GPU backend implemented with Vulkan.
 * <p>
 * It consumes the same meshing output, the same per-section metadata, the same culling and batch assembly and the
 * same render lists as the OpenGL backend; only the GPU resources and the draw calls differ. Renders into the
 * game's framebuffer through {@link GllessFrameTarget}, which owns the colour and depth images outright.
 * <p>
 * Runs on the client/render thread with a current GL context, like the OpenGL backend it replaces.
 */
/**
 * The thin backend adapter left by the S3-b E7 split: it owns the installed surface
 * ({@code VulkanRenderer} / {@code FacetBackend}), construction order and teardown, and
 * delegates - frame loop to the {@link FrameCoordinator}, immediate recording to the
 * {@link Lane2ImmediateRecorder}, present to the {@link PresentSwapchain}. No drawing or
 * recording bodies live here.
 */
public final class VulkanBackendAdapter implements VulkanRenderer {

    // Enum values() clones the array on every call; this lookup runs once per terrain layer.
    private static final org.soutalab.facet.core.shader.TerrainPassKind[] TERRAIN_PASS_KINDS =
            org.soutalab.facet.core.shader.TerrainPassKind.values();

    final BackendDiagnostics reports;
    final VulkanContext context;
    final FrameCoordinator frameCoordinator;
    final Lane2ImmediateRecorder funnel;
    final PresentSwapchain presentSwapchain;
    final CopyReadSide copyReadSide;
    final FrameStatsReport frameStats;

    public VulkanBackendAdapter(VulkanContext context) {
        this.reports = new BackendDiagnostics();
        this.frameCoordinator = new FrameCoordinator(context, this.reports);
        this.funnel = new Lane2ImmediateRecorder(context, this.frameCoordinator, this.reports);
        org.soutalab.facet.vulkan.hud.HudCacheRuntime.bind(context);
        org.soutalab.facet.vulkan.hud.HudCacheRuntime.registerCompositeSeat(this.funnel);
        this.frameCoordinator.funnel = this.funnel;
        this.frameCoordinator.owner = this;
        this.presentSwapchain = new PresentSwapchain(this.frameCoordinator, this.funnel);
        this.frameCoordinator.presentSwapchain = this.presentSwapchain;
        this.funnel.presentSwapchain = this.presentSwapchain;
        this.funnel.owner = this;
        this.funnel.modelStats = new ModelStatistics(this.modelGeometry);
        this.copyReadSide = new CopyReadSide(this.frameCoordinator, this.funnel, this.presentSwapchain);
        this.copyReadSide.seatOwner = this;
        this.textureCopyService = this.copyReadSide.textureCopyService;
        this.presentSwapchain.seatOwner = this;
        this.frameStats = new FrameStatsReport(this.frameCoordinator, this.funnel);
        this.frameStats.seatOwner = this;
        this.reports.bind(this.frameCoordinator, this.funnel, this.presentSwapchain, this);

        this.context = context;
        // OPT-07 lifetime rule: a deleter asks whether an open recording could still name its resource. The backend is
        // the only place that knows - the unified frame buffer, an open window recording, or a recording in progress -
        // so it installs the probe here, before any resource can be deleted.
        context.facet$setRecordingOpenProbe(() -> this.frameCoordinator.frameBufferOpen || this.funnel.immediateWindowBusy
                || this.frameCoordinator.commandState.recording());
        // Final-form Step 3: the context's flush asks this for the frame buffer it may record the Transfer
        // Prelude into; the coordinator answers null whenever no frame buffer is recording.
        context.facet$setOpenFrameBufferSupplier(this.frameCoordinator::facet$openFrameCommandBuffer);
        // Deferred destroys are tagged with the submission sequence and only run once a later sequence has been
        // confirmed, which is what makes tearing down a pipeline/pool used by a pending submission legal.
        context.facet$setSequenceSources(this.frameCoordinator.scheduler::submitSequence, this.frameCoordinator.scheduler::completedSubmitSequence);
        this.uniformAlignment = Math.max(MIN_UNIFORM_ALIGNMENT,
                Integer.highestOneBit(Math.max(MIN_UNIFORM_ALIGNMENT, this.funnel.alignmentFromDevice())));
        this.frameCoordinator.createCommandResources();
        this.nativePassExecutor = new PassExecutor(this.context, this.funnel.targetRegistry,
                this.funnel.publishedTextures, this.funnel.nativePassRegistry);
        // The vanilla post executor resolves its targets through the renderer's existing
        // publications (ruling section 5.2); the coordinator holds no mirror of its own.
        this.frameCoordinator.setVanillaPostPublications(this.funnel.publishedTextures);
        this.funnel.facet$installWindowSplitExitHook();
        this.funnel.facet$installFontCensusExitHook();
        // The pipeline prewarm pair (Stage 5 slice S5-0): created with the backend so its
        // fallback counter exists for every diagnostic report, and registered with the context
        // so the context's teardown stops its background compiler before the device goes away.
        // The startup warm set itself is registered later, at the first world prepare
        // (facet$ensurePipelinePrewarm), when a terrain render pass exists to build against.
        this.funnel.pipelinePrewarmCompiler = new PipelinePrewarmCompiler();
        this.funnel.pipelinePrewarm = new PipelinePrewarm(this.funnel.pipelinePrewarmCompiler);
        context.facet$setPipelinePrewarm(this.funnel.pipelinePrewarm);
        // The interface-3 register exchange's missing half (glprobe seat C): the
        // dispatcher's contract names the frame owner as the one who attaches the
        // shared register once at renderer start, and until this call existed the
        // attachment had no production caller at all - excursions dispatched with
        // no Lane 2 side to sync with, so the converter's tracked matrix stacks
        // were never seeded from the mirror the game's camera setup writes, and
        // the FFP upload read identity matrices in the real run while the seat-C
        // contract tests (which attach by hand) passed. The backend's
        // construction is the renderer-start seat; the mirror is a process
        // singleton, so re-creating a backend re-attaches the same register.
        org.soutalab.facet.glcompat.DirectGlDispatcher.attachRegister(
                org.soutalab.facet.vulkan.lane2.Lane2StateMirror.current().register());
    }

    /** Alignment required for dynamic uniform buffer offsets. Tightened at construction from the device limits. */
    static final int MIN_UNIFORM_ALIGNMENT = 256;

    DynamicLightService dynamicLightService;

    /** Floats per record of the coloured-light seat: x, y, z, radius, r, g, b, intensity. */
    static final int COLORED_LIGHT_FLOATS = 8;

    /**
     * The current mod-supplied coloured lights (see {@link #facet$setColoredLightSources}):
     * an owned copy, replaced wholesale on every publish, read by the frame
     * preparation on the same thread that publishes. Zero count is the empty seat.
     */
    private float[] coloredLightSources = new float[0];
    private int coloredLightCount;

    @Override
    public void facet$setColoredLightSources(float[] packed, int count) {
        int clamped = Math.max(0, Math.min(count, packed == null ? 0 : packed.length / COLORED_LIGHT_FLOATS));
        if (clamped == 0) {
            this.coloredLightCount = 0;
            return;
        }
        int floats = clamped * COLORED_LIGHT_FLOATS;
        if (this.coloredLightSources.length < floats) {
            this.coloredLightSources = new float[floats];
        }
        System.arraycopy(packed, 0, this.coloredLightSources, 0, floats);
        this.coloredLightCount = clamped;
    }

    final int uniformAlignment;

    VulkanGlTexture atlasTexture;

    /**
     * The atlas's PBR companions (the pack environment's {@code normals} / {@code specular}
     * answers), uploaded from the stitch-time offer in
     * {@link org.soutalab.facet.shader.texture.AtlasPbrCompanionSource} at
     * the atlas mirror's establishment seat. Unlike the atlas mirror itself - a registry
     * object this class only borrows - these are created and owned here, so every seat
     * that drops or replaces them deletes them. Either stays null when the current atlas
     * has no supply for its kind, and the executor's constant default then answers the
     * name, as it did before the supply existed.
     */
    VulkanGlTexture atlasNormalsTexture;
    VulkanGlTexture atlasSpecularTexture;

    /** The offer generation {@link #atlasNormalsTexture} / {@link #atlasSpecularTexture} were built from; -1 = none. */
    long atlasPbrGeneration = -1L;


    /**
     * Creates the instance that exists from window creation, before any world renderer does.
     * <p>
     * This is the menu, the loading screens and every GUI-only frame: under the GL-less window the game draws them from
     * client-memory vertex arrays, which the stub decodes and hands to {@code FacetBackends} - a holder that used
     * to stay empty until a world was loaded, so those draws went to nobody and nothing presented. Measured on the
     * user's own launch: 524,288 client-memory draws decoded and every one of them refused with "no terrain backend is
     * installed". The same instance is later adopted by the world renderer
     * ({@link #facet$adoptTerrainState}), so one renderer serves the whole process instead of one per configuration.
     */
    public static VulkanBackendAdapter createForWindow(VulkanContext context) {
        VulkanBackendAdapter backend = new VulkanBackendAdapter(context);
        backend.windowBackend = true;
        backend.windowOwned = true;
        return backend;
    }


    /** The loading screen's own surface (S3-b addendum 4-1): owns the native screen and its dump state. */
    final LoadingScreenSurface loadingSurface = new LoadingScreenSurface();


    /**
     * Presents Forge's loading screen ({@link NativeLoadingScreen}): Forge's loader supplies the progress and the
     * splash configuration, this path draws Forge's frame into its own image and presents it.
     * <p>
     * The frame is laid out at {@link LoadingScreenSurface#layoutSize} rather than at the requested size the caller passes:
     * those are the game's cached display fields, frozen at the requested size for the whole load, while the
     * swapchain this presents through already follows the window.
     *
     * @param colors background, barBorder, bar, barBackground, memoryGood, memoryWarn, memoryLow (RGB)
     * @return the size the frame was laid out and presented at, or {@code null} when nothing was presented
     */
    public int[] presentLoadingProgress(int width, int height, int[] colors, boolean showMemory, boolean rotate,
            int logoOffset, java.awt.image.BufferedImage logo, java.awt.image.BufferedImage forge,
            java.awt.image.BufferedImage font, String[] titles, String[] messages, int[] steps, int[] totals,
            int angle) {
        // The extent the ensure below follows is SDL's stored size, which only moves when its event
        // queue is pumped - and nothing pumps it during the FML load (item 5's post-#737 remainder).
        FacetWindow.sdlPumpEvents();
        if (FacetWindow.sdl()) CopyReadSide.refreshLoadingSize(FacetWindow.liveSdlPixels());
        if (!this.windowBackend || this.frameCoordinator.gpuStalled || !ensureSwapchain()) return null;
        return this.loadingSurface.present(this.context, this.funnel.swapchain, width, height, colors, showMemory,
                rotate, logoOffset, logo, forge, font, titles, messages, steps, totals, angle);
    }

    public int[] presentCustomLoadingProgress(int width, int height,
            java.util.function.BiFunction<Integer, Integer, java.awt.image.BufferedImage> renderer,
            boolean progressStarted) {
        // Same pump as the Forge splash entry above: the CLS splash's extent following starves the
        // same way without it.
        FacetWindow.sdlPumpEvents();
        if (FacetWindow.sdl()) CopyReadSide.refreshLoadingSize(FacetWindow.liveSdlPixels());
        if (!this.windowBackend || this.frameCoordinator.gpuStalled || !ensureSwapchain()) return null;
        return this.loadingSurface.presentCustom(this.context, this.funnel.swapchain, width, height,
                renderer, progressStarted);
    }

    /**
     * Shows Forge's loading screen from the present worker, so it keeps moving while the client thread is inside one
     * long loading step.
     *
     * @param progress the latest bars; read on the worker
     * @return false when the caller has to present the frame itself through {@link #presentLoadingProgress}
     */
    public boolean showLoadingInBackground(int[] colors, boolean showMemory, boolean rotate, int logoOffset,
            java.awt.image.BufferedImage logo, java.awt.image.BufferedImage forge, java.awt.image.BufferedImage font,
            java.util.function.Supplier<LoadingScreenSurface.Progress> progress, long intervalNanos) {
        return showLoadingInBackground(LoadingScreenSurface.forgePainter(colors, showMemory, rotate, logoOffset,
                logo, forge, font, progress), intervalNanos);
    }

    public boolean showLoadingInBackground(LoadingScreenSurface.Painter painter, long intervalNanos) {
        if (!this.windowBackend || this.frameCoordinator.gpuStalled) return false;
        this.loadingDrag.start();
        FacetWindow.sdlPumpEvents();
        this.loadingDrag.follow();
        if (FacetWindow.sdl()) CopyReadSide.refreshLoadingSize(FacetWindow.liveSdlPixels());
        return this.loadingSurface.showInBackground(this.context,
                () -> ensureSwapchain() ? this.funnel.swapchain : null, this.funnel.swapchain, painter, intervalNanos);
    }

    private final LoadingWindowDrag loadingDrag = new LoadingWindowDrag();

    /** {@return whether the player is dragging the loading window}, which wants a tick for every frame it moves. */
    public boolean loadingWindowDragged() {
        return this.loadingDrag.active();
    }

    public void finishLoadingProgress() {
        this.loadingDrag.stop();
        this.loadingSurface.finish(() -> this.frameCoordinator.settleGpu("loading screen finished"));
        // Do not carry the last splash measurement into the menu.
        if (FacetWindow.sdl()) CopyReadSide.refreshLoadingSize(null);
    }


    /** True while this instance exists only for the window and no world renderer has adopted it yet. */
    boolean windowBackend;

    /**
     * True for the instance the window created, for the life of the process.
     * <p>
     * It never clears, unlike {@code windowBackend}: the world renderer adopts this instance and the world's teardown
     * must not destroy it. {@code RenderSectionManager.destroy()} calls {@code delete()} on every world unload
     * (RenderSectionManager.java:923, reached from SimpleWorldRenderer.unloadWorld/unloadWorld), and if that released
     * the device, the frame target and the swapchain, quitting to the title screen would blank the menu again with no
     * second chance - the creation hook is latched. So a window-owned instance releases its terrain resources and
     * detaches, and keeps everything a menu frame needs.
     */
    boolean windowOwned;


    /** {@return whether this instance was created at window creation and no world renderer has adopted it yet}. */
    public boolean facet$isWindowBackend() {
        return this.windowBackend;
    }


    /** {@return the ownership flags and delete count}, for the line that reports a backend being replaced. */
    public String facet$ownershipSummary() {
        return "windowOwned=" + this.windowOwned + " windowBackend=" + this.windowBackend + " deletes=" + this.deleteCalls;
    }

    int deleteCalls;


    /**
     * Whether the full (non-window) teardown in {@link #facet$deleteSettled()} ran to its end. A second
     * {@link #delete()} after that has nothing left to release - every handle it would touch is already
     * zeroed or destroyed - and re-running the settle and the release sequence over that state is the
     * double teardown this flag exists to refuse (issue #425). The window-owned exit never sets it: that
     * path is a per-world release and is called once per world by design, and the stalled / settle-failed
     * exits do not set it either, because a later delete may still have the settle succeed.
     */
    boolean fullyDeleted;


    /**
     * {@return the name of the Vulkan device this renderer draws with}, or {@code null} when there is none.
     * <p>
     * The stub answers {@code GL_RENDERER} - which F3 shows and the fixture records as {@code glRenderer} - from this,
     * because under the GL-less window the GL renderer string is the stub's own name and tells a user nothing about
     * which GPU is rendering: the user's own report of "stub gl" in F3 is exactly that doubt. {@code GL_VENDOR} stays
     * "Facet" so a GL-less leg is still identifiable in a report, and a configuration with no native device keeps
     * the stub string as well.
     */
    public String facet$nativeDeviceName() {
        try {
            return this.context == null ? null : this.context.deviceName();
        } catch (RuntimeException | LinkageError error) {
            return null;
        }
    }


    @Override
    public void facet$setDynamicLightService(DynamicLightService service) {
        this.dynamicLightService = service;
    }

    /**
     * Hands a loaded world to the window-time instance (S2-b): the dynamic light service the Lane 1
     * terrain path gathers its per-frame sources through. The device, the command resources, the frame
     * target and the swapchain are the ones already in use, so the first world frame finds them warm.
     * The presented-frame counter is restarted here for the reason the old adoption restarted it: it
     * names world frames, and the window-time instance has already presented menu frames.
     */
    public void facet$adoptWorld(DynamicLightService dynamicLightService) {
        facet$setDynamicLightService(dynamicLightService);
        if (this.lane1 != null) {
            this.lane1.clearWorld();
        }
        if (this.lane4 != null) {
            this.lane4.clearWorld(this.frameCoordinator.scheduler == null ? 0L
                    : this.frameCoordinator.scheduler.submitSequence());
        }
        this.lane1PreparedFrame = -1L;
        this.windowBackend = false;
        if (this.framePresentedFromVulkan != 0) {
            this.reports.record("presented-frame counter reset at adoption: was " + this.framePresentedFromVulkan
                    + " pre-world presents, the numbering starts with the world");
            this.framePresentedFromVulkan = 0;
        }
        this.reports.record("the world adopted the window-time backend: dynamicLights=" + (dynamicLightService != null));
    }


    // ------------------------------------------------------------------
    // Lane 1 terrain (S2-b): the resident frontend and its frame entry.
    // ------------------------------------------------------------------

    org.soutalab.facet.vulkan.terrain.lane1.Lane1TerrainFrontend lane1;
    org.soutalab.facet.vulkan.terrain.lane4.Lane4LodFrontend lane4;
    volatile boolean lane4Enabled;
    private volatile int lane4LodDistanceChunks = 32;
    private volatile int lane4NearRenderDistanceChunks = 12;

    long lane1PreparedFrame = -1L;

    /** The frame whose S1 cull dispatch has been recorded (once per frame, first main layer). */
    long lane1CullDispatchedFrame = -1L;

    // facet$lane1PrepareFrame scratch, hoisted out of the per-frame path: the entry runs
    // once per frame on the frame thread and none of these are retained by the callees
    // (the light list is consumed synchronously by the frontend's grid build).
    private final org.joml.Matrix4f prepareProj = new org.joml.Matrix4f();
    private final org.joml.Matrix4f prepareMv = new org.joml.Matrix4f();
    private final org.joml.Matrix4f prepareMvZero = new org.joml.Matrix4f();
    // Candidate 8 caller side: the frame's CameraPose cached by exact position
    // (the pose this seat builds always carries yaw/pitch 0, so position identity
    // is the whole key) - a still camera reuses the instance instead of allocating
    // one per frame.
    private org.soutalab.facet.core.frame.CameraPose preparePose;
    private double preparePoseX;
    private double preparePoseY;
    private double preparePoseZ;
    // #1822 next48: the Lane 1 view-projection scratch shared by the sync prepare
    // seat and the deferred replay seat (the two seats already share prepareProj /
    // prepareMv on the same terms: a frame is prepared by exactly one of them).
    // FrustumExtractor.extractPlanes writes it and Lane1TerrainFrontend copies it
    // inside prepareFrame, so it is never retained and reuse cannot alias.
    private final float[] lane1ViewProjScratch = new float[16];
    // facet$replayLane1PrepareAndCull scratch, on preparePose's terms: the pose is
    // an immutable record cached by exact position, and the fog colour array is
    // read element-wise inside prepareFrame and never retained by the frontend.
    private org.soutalab.facet.core.frame.CameraPose replayPose;
    private double replayPoseX;
    private double replayPoseY;
    private double replayPoseZ;
    private final float[] replayFogColor = new float[4];
    // #1822 next78: per-slot pools for the two Lane 1 ops facet$captureDeferredLane1
    // hands to a DeferredFramePacket. A packet's slot is owned by the render-thread
    // worker from submit until its executor returns (FullFrameRenderThread clears
    // slotOwned only after execution), and FrameCoordinator.beginDeferredFrameIfEligible
    // awaits that ownership (awaitSlotAvailable) before a new packet may take the
    // slot, so an op pooled under a slot is never read again once the next capture
    // for that slot refills it. Packets for other slots can be in flight at the
    // same time, which is why the pools are keyed by slot (and, for pass ops, by
    // layer ordinal) rather than being a single shared scratch. Slots outside
    // 0..FRAME_SLOTS-1 fall back to the allocating form.
    private final FullFrameRenderThread.Op[] lane1PrepOpPool =
            new FullFrameRenderThread.Op[FrameSubmissionScheduler.FRAME_SLOTS];
    private final FullFrameRenderThread.Op[][] lane1PassOpPool =
            new FullFrameRenderThread.Op[FrameSubmissionScheduler.FRAME_SLOTS][TERRAIN_PASS_KINDS.length];
    private final float[] prepareGathered = new float[4 * DynamicLightService.MAX_LIGHTS];
    private final java.util.ArrayList<org.soutalab.facet.vulkan.terrain.lane1.LightGridBuilder.PointLight>
            prepareLights = new java.util.ArrayList<>();
    // #1822: the Lane 1 terrain target cache shared by the inline seat
    // (facet$lane1DrawLayer) and the deferred replay seat (facet$replayLane1Pass).
    // The ActiveRenderTargets record is a pure function of its six inputs, and the
    // borrowed swapchain colour view rotates per frame, so the previous single-slot
    // cache missed on the first terrain pass of nearly every borrowed frame and
    // rebuilt the record (plus its List.of and two RenderTargetViews) each time.
    // The ring holds every swapchain borrow view plus the owned fallback at once,
    // on the same shape as PresentSwapchain.SeatTargetsCache and
    // FrameCoordinator.MainFramePublicationCache.
    private final Lane1TargetsCache lane1TargetsCache = new Lane1TargetsCache();

    @Override
    public void facet$setTextureCellTable(int[] packedCells) {
        facet$lane1().setTextureCellTable(packedCells);
    }

    @Override
    public void facet$setTextureRectTable(float[] packedRects) {
        facet$lane1().setTextureRectTable(packedRects);
    }


    /** The SETUP_STATS line's slab segment; empty until the frontend starts. */
    @Override
    public String facet$lane1SlabSummary() {
        return this.lane1 == null ? "" : this.lane1.slabSummary();
    }

    /** Lane 1 store/draw counters for the F3 panel and status reports; never starts the frontend. */
    public String facet$lane1DiagnosticsSummary() {
        String base = this.lane1 == null
                ? org.soutalab.facet.vulkan.terrain.lane1.Lane1TerrainFrontend.NOT_STARTED_SUMMARY
                : this.lane1.diagnosticsSummary();
        base += " atlasW=" + (this.atlasTexture == null ? -1 : this.atlasTexture.width());
        return base + " drawCalls=" + this.lane1DrawCalls + " guardCmd=" + this.lane1GuardCmd
                + " guardStall=" + this.lane1GuardStall + " guardTarget=" + this.lane1GuardTarget
                + " guardPass=" + this.lane1GuardPass + " guardViews=" + this.lane1GuardViews
                + " guardNotRecording=" + this.lane1GuardNotRecording
                + " selfOpened=" + this.lane1SelfOpenedFrames
                + " recordPass=" + this.lane1RecordPasses
                + " layerSplit=[SOLID:record=" + lane1LayerCount(this.lane1LayerRecordPasses, 0)
                + ",notRecording=" + lane1LayerCount(this.lane1LayerGuardNotRecording, 0)
                + " CUTOUT:record=" + lane1LayerCount(this.lane1LayerRecordPasses, 1)
                + ",notRecording=" + lane1LayerCount(this.lane1LayerGuardNotRecording, 1)
                + " TRANSLUCENT:record=" + lane1LayerCount(this.lane1LayerRecordPasses, 2)
                + ",notRecording=" + lane1LayerCount(this.lane1LayerGuardNotRecording, 2) + "]"
                + org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.summary();
    }

    long lane1DrawCalls;

    long lane1GuardCmd;

    long lane1GuardStall;

    long lane1GuardTarget;

    long lane1GuardPass;

    long lane1GuardViews;

    long lane1GuardNotRecording;

    /**
     * Frames whose recording this entry opened itself (the A2 self-open,
     * FIX-ANDROID-LAYER8-2026-12-03): the first terrain layer of a frame no
     * preceding window opened, so the entry took the window instead of
     * borrowing one. Counted per successful open, not per layer - the later
     * layers of the same frame find the recording already open.
     */
    long lane1SelfOpenedFrames;

    long lane1RecordPasses;

    /**
     * The per-layer split of {@link #lane1RecordPasses} and
     * {@link #lane1GuardNotRecording} (ordinals as in the drawChunkLayer
     * mapping: 0 SOLID, 1 CUTOUT, 2 TRANSLUCENT), always counted - the census
     * line's layerSplit segment. The sink trace keeps the same split per frame
     * but only while armed; the 2026-12-03 Android run's census showed the
     * aggregate (one record against two not-recording refusals per frame)
     * with no way to name which layer recorded, which is the fact that
     * separates a whole-layer refusal from a recording that presents nothing.
     * Lazily allocated at the counting seats: the guard contract tests
     * allocate this adapter without a constructor, so a field initializer
     * would leave the arrays null exactly where the guards count.
     */
    long[] lane1LayerRecordPasses;

    long[] lane1LayerGuardNotRecording;

    private static long lane1LayerCount(long[] counts, int layerOrdinal) {
        return counts == null ? 0L : counts[layerOrdinal];
    }

    org.soutalab.facet.vulkan.terrain.lane1.Lane1TerrainFrontend facet$lane1() {
        if (this.lane1 == null) {
            this.lane1 = new org.soutalab.facet.vulkan.terrain.lane1.Lane1TerrainFrontend(this.context);
        }
        return this.lane1;
    }

    org.soutalab.facet.vulkan.terrain.lane4.Lane4LodFrontend facet$lane4Lazy() {
        if (this.lane4 == null) {
            this.lane4 = new org.soutalab.facet.vulkan.terrain.lane4.Lane4LodFrontend(
                    this.context, this.lane4LodDistanceChunks);
            this.lane4.setEnabled(this.lane4Enabled);
        }
        return this.lane4;
    }

    @Override
    public void facet$lane4Configure(boolean enabled, int lodDistanceChunks, int nearRenderDistanceChunks) {
        this.lane4Enabled = enabled;
        this.lane4LodDistanceChunks = Math.max(16, Math.min(256, lodDistanceChunks));
        this.lane4NearRenderDistanceChunks = Math.max(2, nearRenderDistanceChunks);
        if (this.lane4 != null) {
            this.lane4.setEnabled(enabled);
            this.lane4.setLodDistanceChunks(this.lane4LodDistanceChunks);
        } else if (enabled && this.context != null && this.context.device() != null) {
            facet$lane4Lazy();
        }
    }

    @Override
    public void facet$lane4SetUndergroundOccluded(boolean occluded) {
        if (this.lane4 != null) {
            this.lane4.setUndergroundOccluded(occluded);
        }
    }

    @Override
    public boolean facet$lane4UploadTile(
            org.soutalab.facet.vulkan.terrain.lane4.LodTileGeometryRaw raw) {
        if (!this.lane4Enabled || this.context == null || this.context.device() == null) {
            return false;
        }
        long seq = this.frameCoordinator.scheduler == null ? 0L
                : this.frameCoordinator.scheduler.submitSequence();
        return facet$lane4Lazy().uploadTile(raw, seq);
    }

    @Override
    public void facet$lane4UpdateNearOverlapMask(int lodLevel, int tileX, int tileZ, int mask16) {
        if (this.lane4 != null) {
            this.lane4.updateNearOverlapMask(lodLevel, tileX, tileZ, mask16);
        }
    }

    @Override
    public void facet$lane4RemoveTile(int lodLevel, int tileX, int tileZ) {
        if (this.lane4 != null) {
            long seq = this.frameCoordinator.scheduler == null ? 0L
                    : this.frameCoordinator.scheduler.submitSequence();
            this.lane4.removeTile(lodLevel, tileX, tileZ, seq);
        }
    }

    @Override
    public void facet$lane4ClearWorld() {
        if (this.lane4 != null) {
            long seq = this.frameCoordinator.scheduler == null ? 0L
                    : this.frameCoordinator.scheduler.submitSequence();
            this.lane4.clearWorld(seq);
        }
    }

    @Override
    public org.soutalab.facet.core.lod.PackLodDriver facet$lane4PackDriver() {
        return this.lane4;
    }

    @Override
    public String facet$lane4DiagnosticsSummary() {
        return this.lane4 == null ? "" : this.lane4.diagnosticsSummary();
    }

    @Override
    public boolean facet$lane1UploadSection(int x, int y, int z,
            org.soutalab.facet.vulkan.terrain.lane1.SectionGeometry geometry) {
        return facet$lane1().uploadSection(x, y, z, geometry,
                this.frameCoordinator.scheduler == null ? 0L : this.frameCoordinator.scheduler.submitSequence());
    }

    @Override
    public boolean facet$lane1UploadSectionRaw(int x, int y, int z,
            org.soutalab.facet.vulkan.terrain.lane1.SectionGeometryRaw raw) {
        return facet$lane1().uploadSectionRaw(x, y, z, raw,
                this.frameCoordinator.scheduler == null ? 0L : this.frameCoordinator.scheduler.submitSequence());
    }

    @Override
    public boolean facet$lane1UploadSectionStaged(int x, int y, int z,
            org.soutalab.facet.vulkan.terrain.lane1.StagedSectionUpload staged) {
        return facet$lane1().uploadSectionStaged(x, y, z, staged,
                this.frameCoordinator.scheduler == null ? 0L : this.frameCoordinator.scheduler.submitSequence());
    }

    @Override
    public org.soutalab.facet.vulkan.terrain.lane1.StagingChunkPool facet$lane1StagingPool() {
        return this.lane1 == null ? null : this.lane1.stagingPool();
    }

    @Override
    public void facet$lane1SetVertexRequirements(
            org.soutalab.facet.core.shader.TerrainVertexRequirements requirements) {
        facet$lane1().setVertexRequirements(requirements,
                this.frameCoordinator.scheduler == null ? 0L : this.frameCoordinator.scheduler.submitSequence());
    }

    @Override
    public void facet$lane1RemoveSection(int x, int y, int z) {
        if (this.lane1 != null) {
            this.lane1.removeSection(x, y, z,
                    this.frameCoordinator.scheduler == null ? 0L : this.frameCoordinator.scheduler.submitSequence());
        }
    }

    @Override
    public boolean facet$lane1HasSection(int x, int y, int z) {
        return this.lane1 != null && this.lane1.hasSection(x, y, z);
    }

    @Override
    public boolean facet$lane1SectionPresented(int x, int y, int z) {
        return this.lane1 != null && this.lane1.isSectionMainVisible(x, y, z);
    }

    @Override
    public int facet$lane1SectionCount() {
        return this.lane1 == null ? 0 : this.lane1.sectionCount();
    }

    @Override
    public int facet$lane1MainVisibleCount() {
        return this.lane1 == null ? -1 : this.lane1.mainVisibleCount();
    }

    @Override
    public boolean facet$isSectionOcclusionVisible(int sx, int sy, int sz) {
        return this.lane1 == null || this.lane1.isSectionOcclusionVisible(sx, sy, sz);
    }

    @Override
    public boolean facet$queryBoxOcclusionVisible(long objectKey,
                                                  double minX, double minY, double minZ,
                                                  double maxX, double maxY, double maxZ,
                                                  double vx, double vy, double vz) {
        return this.lane1 == null || this.lane1.queryBoxOcclusionVisible(
                objectKey, minX, minY, minZ, maxX, maxY, maxZ, vx, vy, vz);
    }

    @Override
    public void facet$noteOcclusionNeighborhoodChanged(int sx, int sy, int sz) {
        if (this.lane1 != null) {
            this.lane1.noteOcclusionNeighborhoodChanged(sx, sy, sz);
        }
    }


    /**
     * One terrain layer through the Lane 1 path, in the frame shell the retired pass used: the
     * pre-terrain flush first (the sky and the void plane are queued immediate work that must land
     * before the terrain), then the frame render pass over the frame target with the layer's draws
     * inside it. The pass loads colour and depth, so the layers compose in vanilla's order.
     */
    @Override
    public void facet$lane1DrawLayer(int layerOrdinal, float[] projection, float[] modelView,
                                       double cameraX, double cameraY, double cameraZ) {
        // Lane1SinkTrace (GLPROBE-LANE1-LOSS-DIAG): the layer-split counterpart of the
        // guard family below - entry, suppression, hold, each guard outcome and the
        // record seat, per layer. A no-op unless -Dfacet.debug.lane1SinkTrace=1.
        org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.noteEntry(
                this.frameCoordinator.frameId, layerOrdinal);
        // The NullRenderer terrain gate (q-facet-v040-0243, NR-FLOOR-AUDIT-2026-12-05):
        // this entry is the native terrain pass seat - the per-layer pass loop the
        // GpuPassTimingReport timestamp bracket (facet$beginNamedPassTimestamp /
        // facet$lane1PassTimingName) wraps below. The stage-0 gate refused at the
        // terrain pass entry, the same seat as the facet.vulkan.refuseTerrainPass
        // isolation switch, but the
        // S2-b terrain retirement deleted the old Lane 2 seat and no caller of
        // NullRenderer.noteTerrainPassDropped survived, so on current main the terrain
        // passes drew straight through an armed NullRenderer and the true NR floor
        // (all draw submission dropped) was unmeasurable: terrainPassesDropped stayed 0
        // while the terrain GPU time remained in the frame. Refusing at the entry -
        // ahead of the pack suppression, the capture hold and every guard - restores
        // the stage-0 shape: the layer is counted once per offered pass and nothing
        // records, while tick, chunk building/meshing, uploads, the frame bracket and
        // present still run (that residue is the floor being measured). The isolation
        // switch keeps its own refusal at the same seat without touching the NR
        // counters. Arming is by probe token only (see NullRenderer): a bare
        // -Dfacet.vulkan.nullRenderer=true does not arm anything.
        if (NullRenderer.ENABLED || Lane2ImmediateRecorder.REFUSE_TERRAIN_PASS) {
            if (NullRenderer.ENABLED) {
                NullRenderer.noteTerrainPassDropped();
            }
            return;
        }
        // The pack window's Lane 1 suppression (Q-B ruling, OPUS-PACK-RUNTIME-RULING-2026-11-29):
        // while the window is open the pack owns the frame target - its own terrain was
        // recorded by the pack's terrain driver, and this own-flow layer would draw the
        // vanilla terrain over the pack's final. The layer is refused and counted, ahead
        // of every guard below so a suppressed layer is never miscounted as a guard loss.
        if (this.frameCoordinator.packWindowOpen()) {
            this.frameCoordinator.notePackSuppressedTerrain();
            org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.notePackSuppressed(layerOrdinal);
            return;
        }
        // The Lane 2 capture hold (Sol ruling): during the capture zone the layer is
        // held in the coordinator's ordered hold queue instead of drawn - discarded
        // and counted on pack success, replayed through this same entry on failure
        // (by then the capture is settled and closed, so the replay draws normally).
        if (this.frameCoordinator.captureActive()) {
            org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.noteCaptureHeld(layerOrdinal);
            final float[] heldProjection = projection.clone();
            final float[] heldModelView = modelView.clone();
            final VulkanBackendAdapter self = this;
            this.frameCoordinator.holdEntry(new FrameCoordinator.HeldEntry() {
                @Override
                public FrameCoordinator.HeldKind kind() {
                    return FrameCoordinator.HeldKind.LANE1;
                }

                @Override
                public void onPackSuccess() {
                    // Discarded: the pack's own terrain driver recorded the layer.
                }

                @Override
                public void onPackFailure() {
                    self.facet$lane1DrawLayer(layerOrdinal, heldProjection, heldModelView,
                            cameraX, cameraY, cameraZ);
                }
            });
            return;
        }
        // S2 of the fixed template: a terrain layer records into the frame's main stage.
        this.frameCoordinator.markStage(FrameCoordinator.Stage.MAIN_RENDER);
        this.lane1DrawCalls++;
        if (this.frameCoordinator.commandBuffer == null) {
            this.lane1GuardCmd++;
            org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.noteGuard(layerOrdinal,
                    org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.GUARD_CMD);
            return;
        }
        if (this.frameCoordinator.gpuStalled) {
            this.lane1GuardStall++;
            org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.noteGuard(layerOrdinal,
                    org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.GUARD_STALL);
            return;
        }
        if (this.funnel.frameTarget == null || this.frameCoordinator.commandState == null) {
            this.lane1GuardTarget++;
            org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.noteGuard(layerOrdinal,
                    org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.GUARD_TARGET);
            return;
        }
        if (!this.frameCoordinator.deferredFrameActive
                && this.frameCoordinator.commandState.inRenderPass()
                && !this.frameCoordinator.mainCoalescedPassOpen) {
            this.lane1GuardPass++;
            org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.noteGuard(layerOrdinal,
                    org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.GUARD_PASS);
            return;
        }
        // R-141: the pre-terrain flush is the preceding window the R-100 guard below
        // presumes (Q5-1: the terrain borrows the unified buffer a preceding window
        // opened), so it runs ahead of the guard's state read, not behind it. In a quiet
        // frame the sky, the void plane and the sun are the only work queued ahead of the
        // terrain, and their flush is the only window that can open the recording before
        // the first layer: seated behind the guard it never ran once the load window's
        // incidental flush activity stopped covering the entry, and every layer was
        // refused from then on (measured on the glprobe scene: the pre-entry flushes end
        // at frame 187, the entity-phase flushes cover TRANSLUCENT alone until 294, then
        // nothing covers any layer). The flush itself is unchanged - an empty queue
        // starts no recording (Q5-2), so a frame with nothing queued ahead of the terrain
        // still reaches the guard unopened. The terrain seat used to open nothing
        // itself - the window was the queued work's own, and the terrain borrowed
        // the recording it left open. The A2 measurement closed that premise:
        // in the 2026-12-03 Android run the pack-off frames had no flush ahead of
        // the first layer at all (the entity phase's flush, which lands between
        // CUTOUT and TRANSLUCENT, was the only opener), so SOLID and CUTOUT were
        // refused every frame while TRANSLUCENT recorded - the same shape the
        // glprobe scene showed past its frame 294. The entry therefore opens
        // the frame's recording itself when the flush left none (the funnel's
        // facet$ensureFrameRecording, the beginFrame pair the window
        // and native-pass seats open with), and the R-100 guard below remains
        // the refusal for the frames where even that open cannot be established.
        this.funnel.facet$preflushBeforeTerrain();
        if (this.frameCoordinator.deferredFrameActive && this.frameCoordinator.activeDeferredPacket != null) {
            if (facet$captureDeferredLane1(layerOrdinal, projection, modelView, cameraX, cameraY, cameraZ)) {
                return;
            }
            this.frameCoordinator.flushDeferredFrameAndAwaitIdle("lane1-fallback");
        }
        // #1542: Close any open Lane 3 main rendering bracket before Lane 1 opens its own pass,
        // and discard any stale pre-terrain deferred depth clear so it cannot survive past Lane 1
        // and wipe SOLID/CUTOUT_MIPPED depth right before renderEntities() draws Lane 3 vehicles.
        DirectGlFrameBridge.closeConverterRendering(this.frameCoordinator.commandBuffer);
        if (this.funnel.deferredMainPreClear != null) {
            this.funnel.deferredMainPreClear = null;
            this.funnel.deferredDepthClearsDroppedBeforeLane1++;
        }
        if (!this.frameCoordinator.commandState.recording()
                && this.funnel.facet$ensureFrameRecording()) {
            this.lane1SelfOpenedFrames++;
        }
        if (!this.frameCoordinator.commandState.recording()) {
            // R-100: this entry records into the frame's unified buffer on the premise that a
            // preceding window opened the recording - or, since the A2 fix above, that this
            // entry just opened it. Both have had their chance and the buffer is still not
            // recording: the premise genuinely fails for this frame. After a swapchain rebuild is
            // consumed at the present tail (a present-mode change applied in-world), the
            // first terrain draw can arrive with the buffer EXECUTABLE: the acquire barriers
            // and vkCmdBeginRendering then record natively before beginPass' state check throws
            // and ends the client. Refuse the layer and count it, so the loss is one frame's
            // terrain, named, instead of the process.
            this.lane1GuardNotRecording++;
            if (this.lane1LayerGuardNotRecording == null) {
                this.lane1LayerGuardNotRecording = new long[3];
            }
            this.lane1LayerGuardNotRecording[layerOrdinal]++;
            org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.noteGuard(layerOrdinal,
                    org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.GUARD_NOT_RECORDING);
            return;
        }
        org.soutalab.facet.vulkan.terrain.lane1.Lane1TerrainFrontend frontend = facet$lane1();
        if (this.lane1PreparedFrame != this.frameCoordinator.frameId) {
            // The retired terrain pass refreshed the atlas/lightmap mirrors once per frame
            // before drawing; the lane1 entry inherits that seat, or the mirrors never
            // establish and every layer is skipped at the views guard below.
            FramePassTimings.begin("terrainRefresh");
            try {
                refreshTextures();
            } finally {
                FramePassTimings.end("terrainRefresh");
            }
            FramePassTimings.begin("terrainPrep");
            try {
                facet$lane1PrepareFrame(frontend, projection, modelView, cameraX, cameraY, cameraZ);
            } finally {
                FramePassTimings.end("terrainPrep");
            }
            this.lane1PreparedFrame = this.frameCoordinator.frameId;
        }
        if (this.atlasTexture == null || this.funnel.lightmapTexture == null
                || this.atlasTexture.view() == 0L || this.funnel.lightmapTexture.view() == 0L) {
            this.lane1GuardViews++;
            org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.noteGuard(layerOrdinal,
                    org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.GUARD_VIEWS);
            return;
        }
        // The last item drawn left the mirror without mipmaps; this layer needs what the game set since.
        this.atlasTexture.confirmSamplerStateFromRecord(this.funnel.atlasGlId);
        if (this.lane1CullDispatchedFrame != this.frameCoordinator.frameId) {
            // S1 of the fixed template records here, once per frame, ahead of the first main
            // layer pass: the GPU cull dispatch fills the indirect regions the layer passes
            // consume (the CPU visible-set scan is the fallback the frontend keeps when the
            // dispatch does not arm). Bracketed by the stage's G0 timestamp pair (G2-30).
            this.lane1CullDispatchedFrame = this.frameCoordinator.frameId;
            // K3's terms (G2-31, D11-a shape): the cull preparation files as its own
            // non-overlapping span. The pre-D11-a outer lane1_barriers span nested around
            // this seat (and around the HiZ seat) double-counted the same recording in the
            // frame budget's terrain column; no barrier-bearing Lane 1 recording exists
            // outside the S1 / S3 spans, so the shared outer name is gone.
            // The recording-state precondition (Q5-3, filed as R-120; the same main-contract
            // form the window ruled for this seat in Q12-2): the dispatch records into the
            // frame's buffer, so a frame whose buffer is not recording - a startup transition
            // frame that reaches this seat never-begun - skips the span and the body together
            // and files the attempt on the entry counter. The frontend's indirect stays
            // unarmed for the frame, which is the state its CPU visible-set fallback serves,
            // so the layers still draw. The state read is commandState.recording(), the
            // canonical tracker (Q12-3), not the coordinator's acceptance flag.
            if (!this.frameCoordinator.commandState.recording()) {
                this.funnel.cullClosedAttempts++;
                this.funnel.facet$noteClosedRecordAttempt("cull");
            } else {
                this.frameCoordinator.closeMainCoalescedPassIfOpen();
                FramePassTimings.begin("terrainPrep");
                int cullSlot = this.funnel.facet$beginNamedPassTimestamp();
                try {
                    frontend.recordCullDispatch(this.frameCoordinator.commandBuffer, this.frameCoordinator.frameSlot);
                } finally {
                    this.funnel.facet$closeNamedPassTimestamp(cullSlot, CULL_SPAN_NAME);
                    FramePassTimings.end("terrainPrep");
                }
            }
        }
        // No pre-terrain flush here: it already ran ahead of the recording guard above
        // (R-141), which is the seat where its window can still serve this pass.
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FramePassTimings.begin("terrainBegin");
            boolean terrainBeginOpen = true;
            try {
            // Neon §3-2 (i): the acquire applies the frame target's pending game clears, and a
            // masked clear recorded there is a foreign dynamic-state bind just like the one the
            // Lane 2 seats guard - snapshot the masked-draw count ahead of the acquire and reset
            // the funnel's dynamic-state trackers when one landed, the Lane 2:17950 shape. Without
            // this the lane 1 pass below can inherit the clear draw's viewport/front-face state.
            GllessFrameTarget lane1Target = this.funnel.frameTarget instanceof GllessFrameTarget target
                    ? target : null;
            int colorFormat = this.context.facet$frameColorFormat();
            int depthFormat = VulkanDepthFormat.chosen();
            long colorView = this.funnel.frameTarget.colorView();
            long depthView = this.funnel.frameTarget.depthStencilView();
            boolean reuseMainPass = FrameCoordinator.MAIN_PASS_COALESCE_ENABLED
                    && lane1Target != null
                    && !this.funnel.hudCacheRedirectActive
                    && !lane1Target.frameImageAcquireNeeded()
                    && this.frameCoordinator.canReuseMainCoalescedPass(
                            colorView, depthView, colorFormat, depthFormat,
                            this.funnel.targetWidth, this.funnel.targetHeight, 1);
            boolean keepMainPassOpen = false;
            if (!reuseMainPass) {
                this.frameCoordinator.closeMainCoalescedPassIfOpen();
                long maskedBeforeLane1Acquire = lane1Target == null ? 0L
                        : lane1Target.facet$maskedClearDraw().maskedDraws();
                this.funnel.frameTarget.recordAcquireBarriers(this.frameCoordinator.commandBuffer);
                if (lane1Target != null) {
                    this.funnel.facet$resetTrackersIfMaskedClearRecorded(lane1Target, maskedBeforeLane1Acquire);
                }
            } else {
                this.frameCoordinator.mainCoalescedHits++;
            }
            org.soutalab.facet.core.frame.ActiveRenderTargets targets =
                    this.lane1TargetsCache.getOrCreate(colorView, colorFormat,
                            depthView, depthFormat, this.funnel.targetWidth, this.funnel.targetHeight);
            org.soutalab.facet.core.shader.TerrainPassKind kind =
                    TERRAIN_PASS_KINDS[layerOrdinal];
            int passSlot = this.funnel.facet$beginNamedPassTimestamp();
            // Item 359's pipeline-statistics bracket, wired at last (q-facet-v040-0318): the
            // instrument's begin/end existed in FrameCoordinator with no caller anywhere in the
            // jar, so terrainStats filed samples=0 on every leg and FACET_TERRAIN_STATS never
            // printed (S6-BANDWIDTH-2026-12-06). The bracket sits with the pass's timestamp
            // bracket - begin ahead of beginRendering, end after endRendering in the finally
            // below - under the same lane1_* name the timestamp report files, so one pass's
            // GPU time and pipeline statistics describe the same recording. When the probe is
            // off begin returns -1 and both calls are no-ops.
            String statsPass = Lane2ImmediateRecorder.facet$lane1PassTimingName(kind);
            boolean useTerrainWorker = org.soutalab.facet.vulkan.terrain.lane1.Lane1TerrainFrontend.terrainWorkerProtoEnabled()
                    && !reuseMainPass
                    && kind.isMain()
                    && !org.soutalab.facet.vulkan.pack.ShaderPackRuntime.builtInPackActive()
                    && !(kind == org.soutalab.facet.core.shader.TerrainPassKind.MAIN_SOLID
                            && this.lane4Enabled && this.lane4 != null);
            org.soutalab.facet.vulkan.terrain.lane1.TerrainRenderWorker.Ticket workerTicket = null;
            long workerMainStartNanos = 0L;
            if (useTerrainWorker) {
                workerTicket = frontend.submitTerrainWorkerPass(
                        kind, this.frameCoordinator.commandBuffer,
                        colorFormat, depthFormat, this.frameCoordinator.frameSlot,
                        0, 0, this.funnel.targetWidth, this.funnel.targetHeight,
                        this.atlasTexture.view(), this.funnel.lightmapTexture.view(),
                        this.atlasTexture.width(), this.atlasTexture.height(), this.atlasTexture.samplerMaxLod(),
                        this.atlasTexture.key(), this.atlasTexture.effectiveAnisotropy(),
                        this.funnel.lightmapTexture.key());
                workerMainStartNanos = System.nanoTime();
            }
            if (!reuseMainPass) {
                org.soutalab.facet.vulkan.hal.VulkanDynamicRendering.beginRendering(
                        this.frameCoordinator.commandBuffer, stack, targets, null, 1.0f, 0,
                        VulkanTerrainPipeline.COLOR_ATTACHMENT_LAYOUT,
                        VulkanTerrainPipeline.DEPTH_ATTACHMENT_LAYOUT,
                        VulkanDepthFormat.hasStencil(depthFormat),
                        useTerrainWorker);
                this.frameCoordinator.commandState.beginPass(this.funnel.activeImmediateTarget);
                if (!useTerrainWorker
                        && FrameCoordinator.MAIN_PASS_COALESCE_ENABLED
                        && this.frameCoordinator.frameBufferOpen
                        && lane1Target != null
                        && !this.funnel.hudCacheRedirectActive
                        && !org.soutalab.facet.vulkan.pack.ShaderPackRuntime.builtInPackActive()) {
                    keepMainPassOpen = true;
                    this.frameCoordinator.noteMainCoalescedPassOpened(
                            colorView, depthView, colorFormat, depthFormat,
                            this.funnel.targetWidth, this.funnel.targetHeight, 1);
                    lane1Target.deferReleaseBarriers(true);
                }
            }
            int statsQuery = -1;
            try {
                // #1773 Component B: beginTerrainStatistics sits inside the try whose finally
                // guarantees endPass, so a throw here cannot strand the tracker in RENDER_PASS.
                statsQuery = this.frameCoordinator.beginTerrainStatistics(statsPass);
                // Neon §3-2 (ii): this pass always attaches the frame's main target, so its flip
                // predicate is the main target's own present borrow - not
                // facet$currentTargetFlipped(), whose activeImmediateTarget can still name a
                // preceding window's target at this seat. #2087: the value is the frame's
                // latched flip (FrameCoordinator.mainTargetFlipLatched), resolved once per
                // frame at the first flip seat and shared with the terrain frontend's
                // front-face seat, so the viewport flip and the winding flip cannot split
                // when a borrow is installed or released mid-frame.
                if (!useTerrainWorker) {
                    this.funnel.setViewportAndScissor(stack, this.funnel.targetWidth, this.funnel.targetHeight,
                            this.frameCoordinator.mainTargetFlipLatched());
                }
                FramePassTimings.end("terrainBegin");
                terrainBeginOpen = false;
                this.lane1RecordPasses++;
                if (this.lane1LayerRecordPasses == null) {
                    this.lane1LayerRecordPasses = new long[3];
                }
                this.lane1LayerRecordPasses[layerOrdinal]++;
                org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.noteRecord(layerOrdinal,
                        this.funnel.frameTarget.colorImage(), colorView);
                // G2-30's named Lane 1 CPU bracket: the regular rewiring of the existing
                // terrainRecord slot onto the seated recordPass call.
                FramePassTimings.begin("terrainRecord");
                try {
                    if (PortalRingTrace.ENABLED) {
                        // The R-161 ring's descriptor seat: the atlas instance and view this pass
                        // is handed, against the registry's entry for the atlas name at the same
                        // moment - the copy/submit/present side of the triple the REF seat reads.
                        VulkanTextureRegistry registry = this.funnel.textureRegistry;
                        PortalRingTrace.descriptor(this.frameCoordinator.frameId, this.atlasTexture,
                                this.atlasTexture.view(),
                                registry == null || this.funnel.atlasGlId <= 0 ? null
                                        : registry.existing(this.funnel.atlasGlId));
                    }
                    if (kind == org.soutalab.facet.core.shader.TerrainPassKind.MAIN_SOLID
                            && this.lane4Enabled && this.lane4 != null && !ShaderPackRuntime.builtInPackActive()) {
                        // Sky has already flushed. Lane 4 borrows this scope and clears
                        // its depth inline before Lane 1 writes the near geometry.
                        float[] fogColor = this.funnel.fog.getFogColor();
                        this.lane4.recordOptionAPrePass(this.frameCoordinator.commandBuffer, colorFormat, depthFormat,
                                this.frameCoordinator.frameSlot, targets.width(), targets.height(),
                                this.funnel.lightmapTexture.view(), projection, modelView,
                                cameraX, cameraY, cameraZ, this.lane4NearRenderDistanceChunks,
                                fogColor[0], fogColor[1], fogColor[2],
                                this.funnel.fog.getFogStart(), this.funnel.fog.getFogEnd(),
                                this.funnel.fog.getFogDensity(), terrainFogMode(this.funnel.fog.enabled()),
                                this.frameCoordinator.mainTargetFlipLatched(), this.frameCoordinator.frameId);
                    }
                    // Atlas basis (BH14-2, as ruled at the landing train): per-axis.
                    // The frontend derives atlasCellsU from this width and atlasCellsV
                    // from this height, and each packed cell component is produced and
                    // consumed on its own axis' basis (the driver seeds AtlasSpriteIndex
                    // with the real width and height). Do not move any one seat to a
                    // different basis alone; pinned by AtlasPerAxisBasisPinTest.
                    if (useTerrainWorker) {
                        if (this.funnel.selectionMatrixDump != null
                                && kind == org.soutalab.facet.core.shader.TerrainPassKind.MAIN_SOLID) {
                            this.funnel.selectionMatrixDump.noteTerrain(this.frameCoordinator.frameId,
                                    frontend.selectionMatrixSnapshot(new SelectionMatrixDump.Viewport(
                                            this.funnel.passVpX, this.funnel.passVpY, this.funnel.passVpW, this.funnel.passVpH)));
                        }
                        long workerMainEndNanos = System.nanoTime();
                        frontend.executeTerrainWorkerPass(
                                this.frameCoordinator.commandBuffer, workerTicket,
                                workerMainStartNanos, workerMainEndNanos);
                    } else {
                        frontend.recordPass(
                                kind,
                                this.frameCoordinator.commandBuffer, colorFormat, depthFormat,
                                this.frameCoordinator.frameSlot,
                                this.atlasTexture.view(), this.funnel.lightmapTexture.view(),
                                this.atlasTexture.width(), this.atlasTexture.height(), this.atlasTexture.samplerMaxLod(),
                                this.atlasTexture.key(), this.atlasTexture.effectiveAnisotropy(),
                                this.funnel.lightmapTexture.key());
                        if (this.funnel.selectionMatrixDump != null
                                && kind == org.soutalab.facet.core.shader.TerrainPassKind.MAIN_SOLID) {
                            this.funnel.selectionMatrixDump.noteTerrain(this.frameCoordinator.frameId,
                                    frontend.selectionMatrixSnapshot(new SelectionMatrixDump.Viewport(
                                            this.funnel.passVpX, this.funnel.passVpY, this.funnel.passVpW, this.funnel.passVpH)));
                        }
                    }
                } finally {
                    FramePassTimings.end("terrainRecord");
                }
            } finally {
                FramePassTimings.begin("terrainEnd");
                try {
                    // #1773 Component B: endPass is guaranteed independently - a throw from
                    // endTerrainStatistics or native endRendering must not strand the tracker
                    // in RENDER_PASS (the frame-boundary end() then throws the B signature).
                    try {
                        this.frameCoordinator.endTerrainStatistics(statsQuery, statsPass);
                    } finally {
                        if (!reuseMainPass && !keepMainPassOpen) {
                            try {
                                org.soutalab.facet.vulkan.hal.VulkanDynamicRendering.endRendering(this.frameCoordinator.commandBuffer);
                            } finally {
                                this.frameCoordinator.commandState.endPass();
                            }
                        }
                    }
                    this.funnel.facet$closeNamedPassTimestamp(passSlot, Lane2ImmediateRecorder.facet$lane1PassTimingName(kind));
                } finally {
                    FramePassTimings.end("terrainEnd");
                }
            }
            } finally {
                if (terrainBeginOpen) {
                    FramePassTimings.end("terrainBegin");
                }
            }
        }
    }


    /**
     * Publishes one frame's Lane 1 view state: the combined matrix for the frustum planes
     * (camera-relative space), the translation-free view-projection the vertex shader applies after subtracting the
     * camera position itself, the dynamic lights gathered through the adopted service, and the
     * immediate path's fog state.
     */
    /**
     * Takes the pooled op of the given kind for {@code slot} out of {@code pool},
     * allocating and pooling it on first use (#1822 next78). An out-of-range
     * slot returns a fresh op and pools nothing, matching the allocating form.
     * The caller refills every field of the op's kind before handing it to a
     * packet; the pool contract is the slot-ownership proof on the pool fields.
     */
    static FullFrameRenderThread.Op facet$takePooledLane1Op(
            FullFrameRenderThread.Op[] pool, int slot, int kind) {
        if (slot < 0 || slot >= pool.length) {
            return new FullFrameRenderThread.Op(kind);
        }
        FullFrameRenderThread.Op op = pool[slot];
        if (op == null) {
            op = new FullFrameRenderThread.Op(kind);
            pool[slot] = op;
        }
        return op;
    }

    /** The pass-op form of {@link #facet$takePooledLane1Op}, keyed by layer ordinal as well. */
    static FullFrameRenderThread.Op facet$takePooledLane1PassOp(
            FullFrameRenderThread.Op[][] pool, int slot, int layerOrdinal) {
        if (slot < 0 || slot >= pool.length
                || layerOrdinal < 0 || layerOrdinal >= pool[slot].length) {
            return new FullFrameRenderThread.Op(FullFrameRenderThread.OP_LANE1_PASS);
        }
        FullFrameRenderThread.Op op = pool[slot][layerOrdinal];
        if (op == null) {
            op = new FullFrameRenderThread.Op(FullFrameRenderThread.OP_LANE1_PASS);
            pool[slot][layerOrdinal] = op;
        }
        return op;
    }

    /**
     * Copies a matrix into the pooled op's array with {@code Arrays.copyOf}
     * semantics (zero padding past the source length, truncation past 16),
     * allocating the array only when it does not already hold 16 floats.
     */
    static float[] facet$copyMatrix16Into(float[] dst, float[] src) {
        if (dst == null || dst.length != 16) {
            dst = new float[16];
        }
        int n = Math.min(16, src.length);
        System.arraycopy(src, 0, dst, 0, n);
        for (int i = n; i < 16; i++) {
            dst[i] = 0.0f;
        }
        return dst;
    }

    /**
     * Refills a pooled lights list with exactly this frame's lights. Both prepare
     * seats use it, the one that records on the calling thread and the one that
     * captures for the render thread, so a frame is lit the same whichever of them
     * draws it. The dynamic-service rows (in {@code gathered}, four floats per light,
     * gathered around the camera) come first, then the coloured rows (in
     * {@code colored}, {@link #COLORED_LIGHT_FLOATS} floats per light, already in
     * world space); any tail left over from a larger previous frame is dropped. The
     * pooled instances are rewritten in place, since the grid build reads the values
     * synchronously inside the prepareFrame call.
     */
    static void facet$fillPreparedLights(
            java.util.List<org.soutalab.facet.vulkan.terrain.lane1.LightGridBuilder.PointLight> lights,
            float[] gathered, int gatheredCount, double cameraX, double cameraY, double cameraZ,
            float[] colored, int coloredCount) {
        int slot = 0;
        if (gathered != null) {
            for (int i = 0; i < gatheredCount; i++) {
                float level = gathered[i * 4 + 3];
                if (level <= 0.0f) {
                    continue;
                }
                // A Minecraft light source raises the block-light level like a placed torch
                // (level minus distance, the brightest wins) instead of adding a colour: the
                // negative red marks the record for the shader, the radius is the level (the
                // reach), and the intensity only ranks the lights when the grid is full.
                float strength = level / 15.0f;
                slot = appendPrepareLight(lights, slot,
                        cameraX + gathered[i * 4], cameraY + gathered[i * 4 + 1],
                        cameraZ + gathered[i * 4 + 2], level,
                        -1.0f, 0.0f, 0.0f, strength * strength);
            }
        }
        if (colored != null) {
            for (int i = 0; i < coloredCount; i++) {
                int base = i * COLORED_LIGHT_FLOATS;
                float radius = colored[base + 3];
                if (radius <= 0.0f) {
                    continue;
                }
                slot = appendPrepareLight(lights, slot,
                        colored[base], colored[base + 1], colored[base + 2], radius,
                        colored[base + 4], colored[base + 5], colored[base + 6], colored[base + 7]);
            }
        }
        while (lights.size() > slot) {
            lights.remove(lights.size() - 1);
        }
    }

    /**
     * Wave 15: captures Lane 1 terrain prepare/cull (once per frame) + pass draw into the active
     * DeferredFramePacket on the MC thread with zero Vulkan recording calls.
     */
    private boolean facet$captureDeferredLane1(
            int layerOrdinal, float[] projection, float[] modelView,
            double cameraX, double cameraY, double cameraZ) {
        if (this.lane4Enabled
                || org.soutalab.facet.vulkan.pack.ShaderPackRuntime.builtInPackActive()
                || PortalRingTrace.ENABLED
                || this.funnel.selectionMatrixDump != null) {
            return false;
        }
        if (this.funnel.deferredMainPreClear != null) {
            this.funnel.deferredMainPreClear = null;
            this.funnel.deferredDepthClearsDroppedBeforeLane1++;
        }
        if (this.lane1PreparedFrame != this.frameCoordinator.frameId) {
            refreshTextures();
            if (!this.frameCoordinator.deferredFrameActive
                    || this.frameCoordinator.activeDeferredPacket == null) {
                // The refresh re-uploaded a whole mirror, which hands in the open packet and waits for
                // the worker. There is no packet left to queue into: the caller records this layer itself.
                return false;
            }
            if (this.atlasTexture == null || this.funnel.lightmapTexture == null
                    || this.atlasTexture.view() == 0L || this.funnel.lightmapTexture.view() == 0L) {
                this.lane1GuardViews++;
                org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.noteGuard(layerOrdinal,
                        org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.GUARD_VIEWS);
                return true;
            }
            int packetSlot = this.frameCoordinator.activeDeferredPacket.slot;
            FullFrameRenderThread.Op prepOp = facet$takePooledLane1Op(
                    this.lane1PrepOpPool, packetSlot, FullFrameRenderThread.OP_LANE1_PREPARE_AND_CULL);
            prepOp.projection = facet$copyMatrix16Into(prepOp.projection, projection);
            prepOp.modelView = facet$copyMatrix16Into(prepOp.modelView, modelView);
            prepOp.cameraX = cameraX;
            prepOp.cameraY = cameraY;
            prepOp.cameraZ = cameraZ;
            boolean fogEnabled = this.funnel.fog.enabled();
            this.funnel.fog.noteLatchRead(fogEnabled);
            float[] fogColor = this.funnel.fog.getFogColor();
            prepOp.fogR = fogColor[0];
            prepOp.fogG = fogColor[1];
            prepOp.fogB = fogColor[2];
            prepOp.fogStart = this.funnel.fog.getFogStart();
            prepOp.fogEnd = this.funnel.fog.getFogEnd();
            prepOp.fogDensity = this.funnel.fog.getFogDensity();
            prepOp.fogEnabled = fogEnabled;
            if (prepOp.lights == null) {
                prepOp.lights = new java.util.ArrayList<>(
                        8);
            }
            DynamicLightService service = this.dynamicLightService;
            int gatheredCount = service == null ? 0
                    : service.gatherLights(this.prepareGathered, cameraX, cameraY, cameraZ);
            facet$fillPreparedLights(prepOp.lights,
                    service == null ? null : this.prepareGathered, gatheredCount,
                    cameraX, cameraY, cameraZ,
                    this.coloredLightCount > 0 ? this.coloredLightSources : null,
                    this.coloredLightCount);
            prepOp.atlasTexture = this.atlasTexture;
            prepOp.lightmapTexture = this.funnel.lightmapTexture;
            this.frameCoordinator.activeDeferredPacket.addOp(prepOp);
            this.lane1PreparedFrame = this.frameCoordinator.frameId;
            this.lane1CullDispatchedFrame = this.frameCoordinator.frameId;
        }
        if (this.atlasTexture == null || this.funnel.lightmapTexture == null
                || this.atlasTexture.view() == 0L || this.funnel.lightmapTexture.view() == 0L) {
            this.lane1GuardViews++;
            org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.noteGuard(layerOrdinal,
                    org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.GUARD_VIEWS);
            return true;
        }
        FullFrameRenderThread.Op passOp = facet$takePooledLane1PassOp(
                this.lane1PassOpPool, this.frameCoordinator.activeDeferredPacket.slot, layerOrdinal);
        passOp.terrainKind = TERRAIN_PASS_KINDS[layerOrdinal];
        passOp.layerOrdinal = layerOrdinal;
        passOp.captureAtlas(this.atlasTexture, this.funnel.atlasGlId);
        passOp.lightmapTexture = this.funnel.lightmapTexture;
        passOp.targetWidth = this.funnel.targetWidth;
        passOp.targetHeight = this.funnel.targetHeight;
        this.frameCoordinator.activeDeferredPacket.addOp(passOp);
        return true;
    }

    private static final String CULL_SPAN_NAME = "S1_cull_lightgrid";

    private void facet$recordLane1CullTimed(
            org.soutalab.facet.vulkan.terrain.lane1.Lane1TerrainFrontend frontend) {
        int cullSlot = this.funnel.facet$beginNamedPassTimestamp();
        try {
            frontend.recordCullDispatch(this.frameCoordinator.commandBuffer, this.frameCoordinator.frameSlot);
        } finally {
            this.funnel.facet$closeNamedPassTimestamp(cullSlot, CULL_SPAN_NAME);
        }
    }

    /** Wave 15: replays Lane 1 prepareFrame + GPU compute cull dispatch on FullFrameRenderThread. */
    void facet$replayLane1PrepareAndCull(FullFrameRenderThread.Op op, long packetFrameId) {
        org.soutalab.facet.vulkan.terrain.lane1.Lane1TerrainFrontend frontend = facet$lane1();
        if (frontend == null || !this.frameCoordinator.commandState.recording()) {
            return;
        }
        this.frameCoordinator.markStage(FrameCoordinator.Stage.CULL_LIGHTGRID);
        Matrix4f proj = this.prepareProj.set(
                op.projection[0], op.projection[1], op.projection[2], op.projection[3],
                op.projection[4], op.projection[5], op.projection[6], op.projection[7],
                op.projection[8], op.projection[9], op.projection[10], op.projection[11],
                op.projection[12], op.projection[13], op.projection[14], op.projection[15]);
        Matrix4f mv = this.prepareMv.set(
                op.modelView[0], op.modelView[1], op.modelView[2], op.modelView[3],
                op.modelView[4], op.modelView[5], op.modelView[6], op.modelView[7],
                op.modelView[8], op.modelView[9], op.modelView[10], op.modelView[11],
                op.modelView[12], op.modelView[13], op.modelView[14], op.modelView[15]);
        Matrix4f mvZero = this.prepareMvZero.set(mv);
        mvZero.m30(0.0f);
        mvZero.m31(0.0f);
        mvZero.m32(0.0f);
        org.soutalab.facet.core.frame.CameraPose pose = this.replayPose;
        if (pose == null || this.replayPoseX != op.cameraX || this.replayPoseY != op.cameraY
                || this.replayPoseZ != op.cameraZ) {
            pose = new org.soutalab.facet.core.frame.CameraPose(
                    op.cameraX, op.cameraY, op.cameraZ, 0.0f, 0.0f);
            this.replayPose = pose;
            this.replayPoseX = op.cameraX;
            this.replayPoseY = op.cameraY;
            this.replayPoseZ = op.cameraZ;
        }
        org.soutalab.facet.core.frame.FrustumPlanes framePlanes =
                org.soutalab.facet.vulkan.terrain.lane1.FrustumExtractor.extractPlanes(
                        pose,
                        this.funnel.vulkanProjection(proj), mvZero,
                        org.soutalab.facet.vulkan.terrain.lane1.FrustumExtractor.DepthConvention
                                .VULKAN_ZERO_TO_ONE, this.lane1ViewProjScratch);
        float[] fogColor = this.replayFogColor;
        fogColor[0] = op.fogR;
        fogColor[1] = op.fogG;
        fogColor[2] = op.fogB;
        fogColor[3] = 1.0f;
        frontend.prepareFrame(this.lane1ViewProjScratch, pose, framePlanes, op.lights,
                fogColor, op.fogStart, op.fogEnd, op.fogDensity,
                terrainFogMode(op.fogEnabled), packetFrameId);
        frontend.collectCompleted(
                this.frameCoordinator.scheduler == null ? 0L : this.frameCoordinator.scheduler.completedSubmitSequence());
        this.frameCoordinator.closeMainCoalescedPassIfOpen();
        this.context.flushUploads();
        facet$recordLane1CullTimed(frontend);
    }

    /** Wave 15: replays one Lane 1 terrain pass on FullFrameRenderThread (reusing open mainCoalescedPass). */
    void facet$replayLane1Pass(FullFrameRenderThread.Op op, long packetFrameId) {
        org.soutalab.facet.vulkan.terrain.lane1.Lane1TerrainFrontend frontend = facet$lane1();
        if (frontend == null || !this.frameCoordinator.commandState.recording()) {
            return;
        }
        if (op.atlasTexture == null || op.lightmapTexture == null
                || op.atlasTexture.view() == 0L || op.lightmapTexture.view() == 0L) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            GllessFrameTarget lane1Target = this.funnel.frameTarget instanceof GllessFrameTarget target
                    ? target : null;
            int colorFormat = this.context.facet$frameColorFormat();
            int depthFormat = VulkanDepthFormat.chosen();
            long colorView = this.funnel.frameTarget.colorView();
            long depthView = this.funnel.frameTarget.depthStencilView();
            boolean reuseMainPass = FrameCoordinator.MAIN_PASS_COALESCE_ENABLED
                    && lane1Target != null
                    && !lane1Target.frameImageAcquireNeeded()
                    && this.frameCoordinator.canReuseMainCoalescedPass(
                            colorView, depthView, colorFormat, depthFormat,
                            op.targetWidth, op.targetHeight, 1);
            boolean keepMainPassOpen = false;
            if (!reuseMainPass) {
                this.frameCoordinator.closeMainCoalescedPassIfOpen();
                long maskedBeforeLane1Acquire = lane1Target == null ? 0L
                        : lane1Target.facet$maskedClearDraw().maskedDraws();
                this.funnel.frameTarget.recordAcquireBarriers(this.frameCoordinator.commandBuffer);
                if (lane1Target != null) {
                    this.funnel.facet$resetTrackersIfMaskedClearRecorded(lane1Target, maskedBeforeLane1Acquire);
                }
            } else {
                this.frameCoordinator.mainCoalescedHits++;
            }
            org.soutalab.facet.core.frame.ActiveRenderTargets targets =
                    this.lane1TargetsCache.getOrCreate(colorView, colorFormat,
                            depthView, depthFormat, op.targetWidth, op.targetHeight);
            int passSlot = this.funnel.facet$beginNamedPassTimestamp();
            String statsPass = Lane2ImmediateRecorder.facet$lane1PassTimingName(op.terrainKind);
            // q-facet-v040-1896: the terrain worker gate, mirrored from the inline seat.
            // The capture seat (facet$captureDeferredLane1) already refuses deferral when
            // lane4 is enabled, a built-in shader pack is active, the portal ring trace is
            // on, or the selection matrix dump is present, so the lane4 / pack clauses of
            // the inline gate are structurally false here; they are spelled out anyway so
            // the two seats cannot drift apart if the capture gate ever loosens.
            boolean useTerrainWorker = org.soutalab.facet.vulkan.terrain.lane1.Lane1TerrainFrontend.terrainWorkerProtoEnabled()
                    && !reuseMainPass
                    && op.terrainKind.isMain()
                    && !org.soutalab.facet.vulkan.pack.ShaderPackRuntime.builtInPackActive()
                    && !(op.terrainKind == org.soutalab.facet.core.shader.TerrainPassKind.MAIN_SOLID
                            && this.lane4Enabled && this.lane4 != null);
            org.soutalab.facet.vulkan.terrain.lane1.TerrainRenderWorker.Ticket workerTicket = null;
            long workerMainStartNanos = 0L;
            if (useTerrainWorker) {
                workerTicket = frontend.submitTerrainWorkerPass(
                        op.terrainKind, this.frameCoordinator.commandBuffer,
                        colorFormat, depthFormat, this.frameCoordinator.frameSlot,
                        0, 0, op.targetWidth, op.targetHeight,
                        op.atlasTexture.view(), op.lightmapTexture.view(),
                        op.atlasTexture.width(), op.atlasTexture.height(), op.atlasMaxLod,
                        op.atlasTexture.key(), op.atlasAnisotropy,
                        op.lightmapTexture.key());
                workerMainStartNanos = System.nanoTime();
            }
            if (!reuseMainPass) {
                org.soutalab.facet.vulkan.hal.VulkanDynamicRendering.beginRendering(
                        this.frameCoordinator.commandBuffer, stack, targets, null, 1.0f, 0,
                        VulkanTerrainPipeline.COLOR_ATTACHMENT_LAYOUT,
                        VulkanTerrainPipeline.DEPTH_ATTACHMENT_LAYOUT,
                        VulkanDepthFormat.hasStencil(depthFormat),
                        useTerrainWorker);
                long mainId = this.funnel.targetRegistry.mainIdentity();
                if (mainId != Long.MIN_VALUE) {
                    this.funnel.activeImmediateTarget = mainId;
                }
                this.frameCoordinator.commandState.beginPass(this.funnel.activeImmediateTarget);
                if (!useTerrainWorker
                        && FrameCoordinator.MAIN_PASS_COALESCE_ENABLED
                        && this.frameCoordinator.frameBufferOpen
                        && lane1Target != null) {
                    keepMainPassOpen = true;
                    this.frameCoordinator.noteMainCoalescedPassOpened(
                            colorView, depthView, colorFormat, depthFormat,
                            op.targetWidth, op.targetHeight, 1);
                    lane1Target.deferReleaseBarriers(true);
                }
            }
            int statsQuery = -1;
            try {
                // #1773 Component B: beginTerrainStatistics sits inside the try whose finally
                // guarantees endPass, so a throw here cannot strand the tracker in RENDER_PASS.
                statsQuery = this.frameCoordinator.beginTerrainStatistics(statsPass);
                if (!useTerrainWorker) {
                    this.funnel.setViewportAndScissor(stack, op.targetWidth, op.targetHeight,
                            this.frameCoordinator.mainTargetFlipLatched());
                }
                this.lane1RecordPasses++;
                if (this.lane1LayerRecordPasses == null) {
                    this.lane1LayerRecordPasses = new long[3];
                }
                this.lane1LayerRecordPasses[op.layerOrdinal]++;
                org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace.noteRecord(op.layerOrdinal,
                        this.funnel.frameTarget.colorImage(), colorView);
                if (useTerrainWorker) {
                    long workerMainEndNanos = System.nanoTime();
                    frontend.executeTerrainWorkerPass(
                            this.frameCoordinator.commandBuffer, workerTicket,
                            workerMainStartNanos, workerMainEndNanos);
                } else {
                    frontend.recordPass(
                            op.terrainKind,
                            this.frameCoordinator.commandBuffer, colorFormat, depthFormat,
                            this.frameCoordinator.frameSlot,
                            op.atlasTexture.view(), op.lightmapTexture.view(),
                            op.atlasTexture.width(), op.atlasTexture.height(), op.atlasMaxLod,
                            op.atlasTexture.key(), op.atlasAnisotropy,
                            op.lightmapTexture.key());
                }
            } finally {
                // #1773 Component B: same independent endPass guarantee as the inline seat.
                try {
                    this.frameCoordinator.endTerrainStatistics(statsQuery, statsPass);
                } finally {
                    if (!reuseMainPass && !keepMainPassOpen) {
                        try {
                            org.soutalab.facet.vulkan.hal.VulkanDynamicRendering.endRendering(this.frameCoordinator.commandBuffer);
                        } finally {
                            this.frameCoordinator.commandState.endPass();
                        }
                    }
                }
                this.funnel.facet$closeNamedPassTimestamp(passSlot, Lane2ImmediateRecorder.facet$lane1PassTimingName(op.terrainKind));
            }
        }
    }

    void facet$lane1PrepareFrame(
            org.soutalab.facet.vulkan.terrain.lane1.Lane1TerrainFrontend frontend,
            float[] projection, float[] modelView, double cameraX, double cameraY, double cameraZ) {
        // S1 of the fixed template: this publication is the frame's cull + light-grid
        // state (frustum, view, dynamic-light grid) the terrain stages consume.
        this.frameCoordinator.markStage(FrameCoordinator.Stage.CULL_LIGHTGRID);
        // The shadow JOML's buffer read goes through Unsafe and needs a direct buffer; the
        // driver's matrices arrive as heap float[], so they are set element-wise instead
        // (column-major, the same order the array carries). FloatBuffer.wrap on a heap
        // array segfaulted in MemUtilUnsafe the first time this seat was reached.
        Matrix4f proj = this.prepareProj.set(
                projection[0], projection[1], projection[2], projection[3],
                projection[4], projection[5], projection[6], projection[7],
                projection[8], projection[9], projection[10], projection[11],
                projection[12], projection[13], projection[14], projection[15]);
        Matrix4f mv = this.prepareMv.set(
                modelView[0], modelView[1], modelView[2], modelView[3],
                modelView[4], modelView[5], modelView[6], modelView[7],
                modelView[8], modelView[9], modelView[10], modelView[11],
                modelView[12], modelView[13], modelView[14], modelView[15]);
        // The frustum and the shader transform are both origin-relative: the extractor
        // combines the Vulkan projection with the translation-free model-view (the
        // model-view operating on camera-relative positions), which is the same product
        // the vertex stage applies after the section relativization. The plane spec is
        // the Gribb-Hartmann set this seat used to hand-roll (near = row 2 under the
        // Vulkan depth convention); the extractor additionally falls back to permissive
        // planes for a non-finite or singular transform instead of publishing garbage.
        Matrix4f mvZero = this.prepareMvZero.set(mv);
        mvZero.m30(0.0f);
        mvZero.m31(0.0f);
        mvZero.m32(0.0f);
        org.soutalab.facet.core.frame.CameraPose pose = this.preparePose;
        if (pose == null || this.preparePoseX != cameraX || this.preparePoseY != cameraY
                || this.preparePoseZ != cameraZ) {
            pose = new org.soutalab.facet.core.frame.CameraPose(cameraX, cameraY, cameraZ, 0.0f, 0.0f);
            this.preparePose = pose;
            this.preparePoseX = cameraX;
            this.preparePoseY = cameraY;
            this.preparePoseZ = cameraZ;
        }
        org.soutalab.facet.core.frame.FrustumPlanes framePlanes =
                org.soutalab.facet.vulkan.terrain.lane1.FrustumExtractor.extractPlanes(
                        pose,
                        this.funnel.vulkanProjection(proj), mvZero,
                        org.soutalab.facet.vulkan.terrain.lane1.FrustumExtractor.DepthConvention
                                .VULKAN_ZERO_TO_ONE, this.lane1ViewProjScratch);
        java.util.List<org.soutalab.facet.vulkan.terrain.lane1.LightGridBuilder.PointLight> lights =
                this.prepareLights;
        DynamicLightService service = this.dynamicLightService;
        int gatheredCount = service == null ? 0
                : service.gatherLights(this.prepareGathered, cameraX, cameraY, cameraZ);
        // Mod-supplied coloured lights (Colored Lux integration, q-facet-v041-0062):
        // the forge driver republishes the supplying mod's gathered list through
        // facet$setColoredLightSources once per frame; the records are already in
        // world space, so they join the grid list verbatim. The grid builder ranks
        // and truncates the combined list, so an over-large supply costs nothing
        // downstream. An empty seat (no supplier, or the supplier stopped) adds
        // nothing and the frame shades exactly as it did before the seat existed.
        facet$fillPreparedLights(lights, service == null ? null : this.prepareGathered, gatheredCount,
                cameraX, cameraY, cameraZ,
                this.coloredLightCount > 0 ? this.coloredLightSources : null, this.coloredLightCount);
        boolean fogEnabled = this.funnel.fog.enabled();
        // R-105 census: the value this latch read, once per prepared frame, beside the mixin's feed counts.
        this.funnel.fog.noteLatchRead(fogEnabled);
        // Item 2-継 (q-facet-v040-0822): when LOD is enabled, Lane 1 and Lane 4 must
        // share one fog curve. Lane 4 already stretches the captured curve out to
        // the LOD far edge (LodFogCurve, Lane4LodFrontend), so at the near/LOD
        // boundary the near side sat at fog factor 1.0 while the LOD side restarted
        // near 0 - the boundary itself became the visible artifact the user
        // reported ("the fog sits at the LOD boundary so I can't tell them apart;
        // change the fog when LOD is on"). Feeding Lane 1 the same extended tuple
        // makes the whole scene one continuous curve, exactly the fog a vanilla
        // render distance equal to the LOD distance would produce. With LOD
        // disabled the captured tuple passes through untouched.
        org.soutalab.facet.vulkan.terrain.lane4.LodFogCurve.Effective terrainFog =
                terrainFogForFrame(this.lane4Enabled, this.lane4LodDistanceChunks,
                        this.lane4NearRenderDistanceChunks, terrainFogMode(fogEnabled),
                        this.funnel.fog.getFogStart(), this.funnel.fog.getFogEnd(),
                        this.funnel.fog.getFogDensity());
        frontend.prepareFrame(this.lane1ViewProjScratch, pose, framePlanes, lights,
                this.funnel.fog.getFogColor(), terrainFog.start(), terrainFog.end(),
                terrainFog.density(), terrainFog.mode(), this.frameCoordinator.frameId);
        frontend.collectCompleted(
                this.frameCoordinator.scheduler == null ? 0L : this.frameCoordinator.scheduler.completedSubmitSequence());
        if (this.lane4 != null) {
            this.lane4.collectCompleted(
                    this.frameCoordinator.scheduler == null ? 0L : this.frameCoordinator.scheduler.completedSubmitSequence());
        }
    }

    /**
     * Writes one light into the pooled {@code prepareLights} list at {@code slot},
     * allocating only when the pool first grows to that size. The frontend's grid
     * build reads the values synchronously inside the same prepareFrame call, so
     * rewriting a pooled instance is indistinguishable from a fresh record.
     */
    private static int appendPrepareLight(
            java.util.List<org.soutalab.facet.vulkan.terrain.lane1.LightGridBuilder.PointLight> lights,
            int slot, double x, double y, double z, float radius,
            float red, float green, float blue, float intensity) {
        if (slot < lights.size()) {
            lights.get(slot).set(x, y, z, radius, red, green, blue, intensity);
        } else {
            lights.add(new org.soutalab.facet.vulkan.terrain.lane1.LightGridBuilder.PointLight(
                    x, y, z, radius, red, green, blue, intensity));
        }
        return slot + 1;
    }

    /**
     * The fog tuple Lane 1 (near terrain) is fed for one frame (item 2-継,
     * q-facet-v040-0822). With LOD disabled this is the captured tuple verbatim.
     * With LOD enabled it is the {@link org.soutalab.facet.vulkan.terrain.lane4.LodFogCurve}
     * extension to the same far edge Lane 4 uses
     * ({@code max(nearRD*16 + 64, lodDistance*16)}, mirroring Lane4LodFrontend),
     * so near and LOD fragments at the same distance take the same fog factor
     * and the near/LOD boundary carries no fog step.
     */
    static org.soutalab.facet.vulkan.terrain.lane4.LodFogCurve.Effective terrainFogForFrame(
            boolean lodEnabled, int lodDistanceChunks, int nearRenderDistanceChunks,
            int fogMode, float fogStart, float fogEnd, float fogDensity) {
        if (!lodEnabled) {
            return new org.soutalab.facet.vulkan.terrain.lane4.LodFogCurve.Effective(
                    fogMode, fogStart, fogEnd, fogDensity);
        }
        float farEnd = Math.max(nearRenderDistanceChunks * 16.0f + 64.0f,
                lodDistanceChunks * 16.0f);
        return org.soutalab.facet.vulkan.terrain.lane4.LodFogCurve.extend(
                fogMode, fogStart, fogEnd, fogDensity, farEnd);
    }

    private int terrainFogMode(boolean fogEnabled) {
        if (!fogEnabled) {
            return 0;
        }
        // q-facet-v040-0920: an enabled latch whose parameters were never supplied is this
        // renderer's own initial tuple (start 0, end 1, density 1, black), not a fog the game
        // set - feeding it saturates the fragment fog factor and blacks out the terrain
        // (q-facet-v040-0919 capture). Reflect "no fog in force" as mode 0, the same value a
        // disabled latch produces, until a real parameter feed arrives.
        if (!this.funnel.fog.parametersFed()
                && !org.soutalab.facet.vulkan.lane2.RenderStateTable.current().fogParametersFed()) {
            return 0;
        }
        return switch (this.funnel.fog.glMode()) {
            case 0x0800 -> 2;
            case 0x0801 -> 3;
            default -> 1;
        };
    }

    public List<String> diagnostics() {
        return this.reports.diagnostics();
    }


    // ------------------------------------------------------------------ FacetBackend

    @Override
    public String getName() {
        return "vulkan";
    }


    /** The post-process chain bridge: runs a collected shader chain natively, adopts its framebuffers and keeps the textures it publishes to the game in the right layout. */
    /** Delegating door (S3-b E6): the implementation lives in {@link PresentSwapchain}. */
    void facet$publishFrameTexture(int glTextureName, long image, long view, int width, int height) {
        this.presentSwapchain.facet$publishFrameTexture(glTextureName, image, view, width, height);
    }


    /** Delegating door (S3-b E6): the implementation lives in {@link PresentSwapchain}. */
    void facet$publishFrameDepthTexture(int glTextureName, long image, long view, int width, int height,
            int declaredLayout, long depthKey) {
        this.presentSwapchain.facet$publishFrameDepthTexture(glTextureName, image, view, width, height, declaredLayout, depthKey);
    }


    /** Delegating door (S3-b E6): the implementation lives in {@link PresentSwapchain}. */
    void facet$forgetPublishedTarget(long identity) {
        this.presentSwapchain.facet$forgetPublishedTarget(identity);
    }






    /** Delegating door (S3-b E6): the implementation lives in {@link PresentSwapchain}. */
    void facet$transitionPublishedFrameTextures(boolean general) {
        this.presentSwapchain.facet$transitionPublishedFrameTextures(general);
    }


    /** Delegating door (S3-b E6): the implementation lives in {@link PresentSwapchain}. */
    void facet$transitionPublishedFrameTextures(boolean general, long attachColor, long attachDepth) {
        this.presentSwapchain.facet$transitionPublishedFrameTextures(general, attachColor, attachDepth);
    }


    /** Delegating door (S3-b E6): the implementation lives in {@link PresentSwapchain}. */
    void facet$transitionPublishedFrameTextures(boolean general, long attachColor, long attachDepth,
            long[] attachImages) {
        this.presentSwapchain.facet$transitionPublishedFrameTextures(general, attachColor, attachDepth, attachImages);
    }



    /** Delegating door (S3-b E6): the implementation lives in {@link PresentSwapchain}. */
    void facet$syncPublishedChainOutput(long identity, long chainPairColorImage) {
        this.presentSwapchain.facet$syncPublishedChainOutput(identity, chainPairColorImage);
    }


    /**
     * The frame coordinator whose entrances the ShaderGroupMixin boundary calls (ruling
     * section 5.2): the vanilla post chain runs through {@code runVanillaPostChain}, never
     * through a delegator on this class.
     */
    public FrameCoordinator facet$frameCoordinator() {
        return this.frameCoordinator;
    }


    /**
     * Counts a chain-input flush failure (DP-32). The mixin's catch at the chain boundary used to
     * swallow these whole: a flush that keeps failing leaves the pending geometry unsubmitted at
     * exactly the moment the chain reads the frame, and the run showed a chain reading stale content
     * with no record anywhere. The count itself lives on the frame coordinator (the verify line's
     * seat since the ruling's step 4); this seat keeps the bounded print. Counted always, printed
     * for the first few.
     */
    public void facet$noteChainInputFlushFailure(Throwable error) {
        this.frameCoordinator.noteChainInputFlushFailure();
        long failures = this.frameCoordinator.chainInputFlushFailures();
        if (failures <= 3) {
            System.out.println("[Facet] FACET_CHAIN_INPUT_FLUSH_FAILED failures="
                    + failures + " error=" + Lane2ImmediateRecorder.describe(error));
        }
    }

    public int facet$flushPendingForChainInput() {
        // M-6 wired (FL-1 F-6): the chain-input boundary records into the single flush census
        // at this entry.
        // The chain input's flush orders the pending work before the chain reads it; it is an
        // ordering flush, not a draw boundary (the window census' stamp).
        this.funnel.pendingWindowTrigger = FramePassTimings.WINDOW_TRIGGER_ORDER;
        // The body the PostChainBridge used to run for this entry, seated here with the bridge's
        // retirement (ruling step 5): the model path coalesces its own flushes to one per target
        // change, so the batches that arrived after that first flush are still queued at chain
        // time - this records them against the current target before the chain reads it.
        if (this.frameCoordinator.gpuStalled || this.funnel.immediateWindowBusy) {
            return 0;
        }
        int pending = this.funnel.countGroupsForTarget(this.funnel.targetRegistry.currentIdentity());
        if (pending == 0) {
            return 0;
        }
        this.funnel.facet$flushPendingForGlDrawCause(GlDrawWindowCensus.CAUSE_REPLAY_OFFTARGET);
        if (this.chainInputBatchLogs <= 12) {
            System.out.println("[Facet] FACET_CHAIN_INPUT_FLUSH frame=" + this.frameCoordinator.frameId
                    + " target=" + this.funnel.targetRegistry.currentIdentity() + " groups=" + pending
                    + " recordedTotal=" + this.funnel.immediateStatistics.immediateRecordedBatches());
        }
        return pending;
    }

    public void compositeFramebuffer(long identity, boolean main, int texture, int sourceWidth, int sourceHeight,
            int textureWidth, int textureHeight, int width, int height, boolean opaque) {
        this.funnel.framebufferCompositor.submit(identity, main, texture, sourceWidth, sourceHeight,
                textureWidth, textureHeight, width, height, opaque);
    }

    public boolean facet$drawModelList(int listId, int boundTextureId) {
        // #1735 flSplit path A: timed only while a Fastener drive window is open
        // (the terrain driver opens one only with the pass-split timings on).
        if (!org.soutalab.facet.core.FlSplitCensus.windowOpen()) {
            return this.funnel.modelReplay.facet$drawModelList(listId, boundTextureId);
        }
        long start = System.nanoTime();
        boolean drawn = this.funnel.modelReplay.facet$drawModelList(listId, boundTextureId);
        org.soutalab.facet.core.FlSplitCensus.noteCallList(System.nanoTime() - start);
        return drawn;
    }



    /**
     * {@return a machine-readable summary of what this backend actually drew}. The fixture reads it to decide
     * whether a run really rendered terrain: selecting the backend by name is not evidence that any pass reached the
     * queue, so submissions, skips and errors are counted instead.
     */
    public String verificationSummary() {
        return this.reports.verificationSummary();
    }

    /** Frames presented from Vulkan, and the attempts that did not reach the queue. */
    int framePresentedFromVulkan;

    /**
     * Exceptions the swap point's two catches swallowed (drawpath audit DP-14). Static, because the
     * catches sit in the mixin and the second of them guards the lookup of the current backend itself,
     * so no instance is known at the seat. A present that threw every frame used to be
     * indistinguishable from a present that was never attempted - the window froze, or fell back to
     * the GL swap, with no record anywhere - because both catches discarded the exception without a
     * count or a line. Printed on the verification summary as {@code swapPointExceptions} and reported
     * to stderr on the cadence {@link #facet$swapPointExceptionReported(int)} pins.
     */
    public static int swapPointExceptions;


    /**
     * Counts and reports an exception the swap point swallowed (DP-14). The catches keep their
     * behaviour - the frame is still shown and the GL swap still runs - only the silence is removed.
     * The report goes to stderr rather than the bounded {@code [Facet]} log, whose per-tag line
     * limit is exactly what a per-frame failure would exhaust first.
     */
    public static void facet$noteSwapPointException(String seat, Throwable error) {
        swapPointExceptions++;
        if (facet$swapPointExceptionReported(swapPointExceptions)) {
            System.err.println("[Facet] FACET_SWAPPOINT_EXCEPTION seat=" + seat
                    + " count=" + swapPointExceptions + " error=" + error);
            // The stack rides the same cadence: a message-only record left the PR #502 present
            // regression's seat unreadable from its log (an AIOOBE named no array), and the cadence
            // keeps a per-frame failure from printing a stack per frame.
            if (error != null) {
                error.printStackTrace(System.err);
            }
        }
    }


    /**
     * {@return whether the swap-point exception with this count is reported}: the first three, then
     * every 300th - the FACET_PRESENT heartbeat's cadence, so a failure that starts mid-run is named
     * when it starts and its persistence stays visible without a line per frame. Pure, so the cadence
     * the production path takes is the one a test can pin.
     */
    static boolean facet$swapPointExceptionReported(int count) {
        return count <= 3 || count % 300 == 0;
    }

    int chainInputBatchLogs;


    /** The model mesh table, its builder and the lending rule (refactoring plan R3a). */
    final ModelGeometryCache modelGeometry = new ModelGeometryCache();

    final PassExecutor nativePassExecutor;

    /** Pending groups destined for a target that is not the main one, and where they were seen to disappear. */
    int otherTargetGroupsDiscarded;


    /** The viewport key that means "the whole render target", packed the same way {@code viewport} packs it. */


    /**
     * Ends and defers the frame's unified command buffer - the frame's single submission, carrying every recording
     * the frame made. The coordinator clears {@link #frameBufferOpen} itself; the boundary then flushes the batch,
     * which is the ONE vkQueueSubmit the frame pays.
     */
    public void facet$finishFrameBuffer() {
        if (!this.frameCoordinator.frameBufferOpen
                || (this.frameCoordinator.deferredFrameActive
                        && this.frameCoordinator.fullFrameRenderThread != null
                        && !this.frameCoordinator.fullFrameRenderThread.isCurrentThreadWorker())) {
            return;
        }
        // The recording ends here: whatever records next is a new recording,
        // so Tier-A streams armed into this one stop being issuable (INV-2c).
        this.funnel.recordingEpoch++;
        GpuPassTimingReport.printIfDue(this.frameCoordinator.frameId, this.frameCoordinator.passTimings, this.frameCoordinator.packPassTimings,
                this.frameCoordinator.immediatePassGpuNanos, this.frameCoordinator.frameGpuNanos,
                this.frameCoordinator.frameHeadNanos, this.frameCoordinator.frameTailNanos, this.frameCoordinator.windowGpuCount, this.frameCoordinator.windowGpuMainNanos,
                this.frameCoordinator.windowGpuOffNanos, this.frameCoordinator.windowGpuMaxNanos, this.frameCoordinator.gpuMarkTimeline);
        this.funnel.facet$reportFlushReasons(false);
        this.funnel.facet$reportWindowSplitIfDue();
        DrawCounters.reportIfDue(this.frameCoordinator.frameId);
        org.soutalab.facet.vulkan.terrain.lane1.ShadowVertexCensus.reportIfDue(this.frameCoordinator.frameId);
        BackendCallCounters.reportIfDue(this.frameCoordinator.frameId);
        // The native pack frame seat closes with the frame buffer it was opened on -
        // in a finally, so an exception escaping the coordinator's finish cannot leave
        // the seat holding this frame's command buffer into the next frame (D7 seat
        // ruling: endNativeFrame on every exit path, exception escape included).
        try {
            this.frameCoordinator.facet$finishFrameBuffer();
        } finally {
            org.soutalab.facet.vulkan.pack.ShaderPackRuntime.endNativeFrame(
                    org.soutalab.facet.vulkan.pack.ShaderPackRuntime.SeatCloseReason.BOUNDARY);
            // The Lane 3 frame publication is withdrawn at the same boundary, in the
            // same finally: a direct-GL draw after this point belongs to no frame and
            // must meet the sink's gate closed, never a finished frame's buffer.
            DirectGlFrameBridge.unbindFrame();
        }
    }


    /**
     * Prints the counter summary once per trigger class, naming what triggered it.
     * <p>
     * It is reachable from the F3 debug list, but that list is only built when the Celeritas section of the overlay
     * is drawn - a leg with the overlay requested printed every counter as absent rather than zero, which is the
     * confusion this whole summary exists to prevent. World teardown is the second trigger, and the frame counter is
     * the third because a fixture that exits without tearing the world down never reaches the second.
     * <p>
     * The bounded triggers ({@code frame 120}, {@code present 120}) are <em>snapshots</em> so a leg that dies early
     * still leaves a counter set to read, and they do not suppress the teardown print: the two are different readings
     * and an acceptance reads the <em>last</em> {@code FACET_VERIFY} line in the log. Measured (round 166): reading
     * the {@code present 120} snapshot as the verdict is how {@code scissorCalls=0} was read as "the GUI never
     * clipped" for three rounds, while in the same run the video options screen opened its list ~90 presents after
     * that snapshot and did clip - the picture shows the rows cut at the forced viewport and the scrollbar drawn.
     */
    /**
     * Prints the counter summary now, for a fixture that is about to end the run.
     * <p>
     * The other triggers cannot be relied on for the final reading: {@code frame 120} and {@code present 120} are
     * bounded snapshots a slow leg never reaches (a 640x480 video-settings leg of round 166 reached 86 presents and
     * printed nothing at all), world teardown is skipped by a fixture that exits with its world still loaded, and a
     * JVM shutdown hook's output lands after the log has been closed - measured, the hook printed into nothing.
     * The fixture is the one component that knows the run is ending while the log is still alive, so it asks for the
     * line through the backend call it already uses for reflection. An acceptance reads the LAST line.
     *
     * @return always {@code true}, so a reflective caller can tell "printed" from "no backend"
     */
    public boolean printCounterSummaryNow(String trigger) {
        this.funnel.facet$printVerificationSummary(trigger, false);
        // The per-frame split's session summary, for the same reason the counter summary is printed here: world
        // teardown is skipped by a fixture that exits with its world still loaded, and the teardowns that do run
        // happen before the measured world has drawn a frame - measured on leg r50c, where both teardown summaries
        // read frames=0 while the periodic lines in the same log reached frames=960. The fixture is the component
        // that knows the run is ending while the log is alive, so the last summary is the one it asks for.
        FrameBudgetTimings.printSummary();
        // The pass split's final line, for the same reason: the 200-frame cadence never fires on a
        // short leg (q-facet-v040-0846: 181 frames, no FACET_FRAME_PASS_SPLIT line at all), so the
        // fixture-end print is the only place its gui p50 can be read.
        FramePassTimings.printFinalSummary();
        // The HUD census' final line, printed with the other summaries for the same reason: its
        // periodic lines stop at the frame bound, and a leg that ends before the bound still has a
        // census to read.
        if (HudCensus.enabled()) {
            System.out.println("[Facet] " + HudCensus.summary());
        }
        // The HUD cache's final line, for the same reason as the split above: its periodic line
        // prints at most once per 60 gui frames, so a short leg may end with no FACET_HUD_CACHE
        // line at all - and the cache's cycle counters (cyclesCompleted, postAllSkipped) are the
        // re-measurement leg's main evidence for the 10 Hz ruling, so they must be readable at
        // fixture end even when the periodic cadence never fired.
        if (HudCacheRuntime.snapshot().enabled()) {
            System.out.println("[Facet] " + HudCacheRuntime.hudCacheLine());
        }
        return true;
    }


    /**
     * Releases the resources that belong to the world renderer and leaves the device alive.
     * <p>
     * Every resource here is created from the world's render pass configuration or from its regions - the region
     * buffers, the per-pass pipelines, the model meshes, the shared index buffers and the terrain uniform buffer, and the
     * immediate pipelines whose caches are keyed by draw state rather than by the pass they were built for. The
     * ones the window keeps are the device and its command resources, the standalone UI render pass, the frame target
     * and the swapchain, the texture registry and its mirrors, and the readback image: those are what a menu frame
     * draws into and presents from. The uniforms and the pipelines are rebuilt on demand by the terrain path, so the
     * next world recreates them from the configuration the adoption hands over.
     * <p>
     * The world's lifetime also ends for the queue: a group accepted under this world is retired here rather than left
     * for the next draw, and the world epoch it carries is bumped so that nothing accepted before the next adoption can
     * be drawn against this world's freed buffers. That is the audit's B10 gap - the target generation says nothing
     * about a world, because the frame target survives one.
     */
    /**
     * The quiescence half of the terrain teardown gate (T3 design section
     * 5.2): nothing is being recorded, nothing recorded is still queued
     * unsubmitted, and every submission is confirmed complete. Destruction
     * below - the terrain host's paired reset above all - is sound only
     * under all three.
     */
    boolean facet$terrainQuiescent() {
        return !this.context.facet$recordingOpen()
                && !this.context.facet$hasPendingBatchedSubmits()
                && this.context.facet$isSubmissionCompleted();
    }

    @Override
    public void facet$releaseWorldResources() {
        // The gate at the door (T3 design section 5.2, review M4): this
        // teardown destroys what in-flight work may still name, so it first
        // composes quiescence + completion from the context. The caller's own
        // settle normally leaves the stream closed already; when it does not,
        // one settle is attempted here - settleGpu finishes any open frame
        // buffer and flushes the queued batches before it waits (M4), and
        // settleDeferredSubmits then observes the fences the wait confirmed,
        // which is what the completion half reads on a fence-path device.
        // Still not quiescent after that, nothing destructive runs: the
        // per-world arming state is detached and the method returns, leaving
        // the resources for the device teardown that follows - a leak on a
        // stalled device, never a destroy under the GPU.
        if (!facet$terrainQuiescent()) {
            // Only a settle that actually confirmed the device idle earns the
            // fence observation; on a stalled or lost device the refusal
            // below is the whole answer, exactly as in delete()'s own head.
            if (this.frameCoordinator.settleGpu("world teardown")) {
                this.context.facet$settleDeferredSubmits();
            }
        }
        if (!facet$terrainQuiescent()) {
            this.reports.record("world teardown refused: the submission stream is not quiescent (recordingOpen="
                    + this.context.facet$recordingOpen()
                    + " pendingBatchedSubmits=" + this.context.facet$hasPendingBatchedSubmits()
                    + " submissionCompleted=" + this.context.facet$isSubmissionCompleted()
                    + "); world resources are detached, not destroyed");
            return;
        }
        // The counter summary is printed here as well as through the F3 debug list, because that list is only built when
        // the Celeritas section of the overlay is drawn - a leg with F3 requested but no such line printed every counter
        // as absent, which reads exactly like a counter that never fired. World teardown happens at least once per leg
        // (the fixture leaves the world before exiting), so this makes the summary reachable without depending on the
        // overlay, and prints once so a leg that tears down twice does not repeat it.
        this.funnel.facet$printVerificationSummary("world teardown", false);
        // The per-frame split's session summary: printed here rather than at device teardown because the log is
        // already closed by then, and this is the last point a leg is guaranteed to reach while it is alive.
        FrameBudgetTimings.printSummary();
        // The font run's refusal/retention/draw-state census, for the same reason and at the same point. It is also
        // appended to the glyph capture's shutdown summary, but a shutdown hook's stdout is not in the log: measured on
        // leg r39a-gate, where FACET_FONT_GLYPH_SUMMARY appears in no file of the run at all. World teardown is the
        // last point whose output the log actually holds.
        this.funnel.facet$printFontRunCensus();
        // The window's fixed cost, in microseconds per window, when -Dfacet.vulkan.windowSplit asked for it. Printed
        // at the same point and for the same reason as the census above: world teardown is the last point whose output
        // the log actually holds.
        this.funnel.facet$printWindowSplit();
        // Item 312 P0: the last HUD frame's census and the summary, at the same last-live point.
        this.funnel.facet$flushHudP0Frame();
        this.funnel.facet$printHudP0Summary();
        // The world's own lifetime ends here, and a queued group belongs to it: a captured model group's mesh is lent by
        // one of the model meshes released just below, so drawing such a group after this point reads freed geometry.
        // Undrawn groups are retired now rather than left for a draw that may never come, and the epoch bump keeps a
        // group accepted between here and the next world's adoption from being drawn under the old stamp.
        int orphans = this.funnel.immediateGroups.size();
        if (orphans > 0) {
            this.frameCoordinator.retiredImmediateGroups.addAll(this.funnel.immediateGroups);
            this.funnel.groupQueueMutation++;
            this.funnel.immediateGroups.clear();
            this.funnel.pendingImmediateIndices = 0;
            this.funnel.immediateStatistics.addGroupsDiscardedAtWorldTeardown(orphans);
            this.reports.record("world teardown retired " + orphans + " queued immediate group(s) that the world owned");
        }
        this.funnel.worldEpoch++;
        this.modelGeometry.releaseAfterWorldTeardown();
        // The off-target dedupe set keys on this world's framebuffer identities, which die with the world: cleared
        // here so the set holds one world's pairs rather than every world's (audit F2).
        this.modelOffTargetLogged.clear();
        int drained = VulkanRetireQueue.flushFor(this.context.device().address());
        if (drained > 0) {
            this.reports.record("world teardown destroyed " + drained + " retired resources; the window device stays");
        }
        this.funnel.releaseRetiredImmediateGroups();
        // The Lane 1 terrain residency is world-owned: the frontend's world release runs at this
        // same seat (S2-b), dropping every resident section while the device and swapchain stay.
        this.funnel.facet$releaseLane1World();
        this.funnel.recordingEpoch = 0L;
        int immediate = this.funnel.facet$releaseImmediatePipelines();
        if (immediate > 0) {
            this.reports.record("world teardown released " + immediate + " immediate pipeline(s)");
        }
        // OPT-05: the frame arena's buffers are released here, not left for the next world. Every group that held a
        // slice has been retired above (this path runs after a wait for device idle that succeeded), so nothing the
        // queue may still read is inside them; keeping them would carry one world's immediate memory into the next.
        if (this.frameCoordinator.frameArena != null) {
            this.frameCoordinator.frameArena.delete();
            this.frameCoordinator.frameArena = null;
            this.frameCoordinator.submissionStatistics.setFrameArenaFallbackGroups(0L);
        }
        this.reports.record("world teardown: terrain resources released, the window device and swapchain are kept");
    }


    /**
     * Takes this backend out of the current-backend registration and restores the GL batch factory, each only
     * while what is installed is still this backend's own (BH10-13): when a second backend exists (the factory's
     * own scenario, observed with modded RenderGlobals), the newer one is registered by the time the older one is
     * deleted, and clearing unconditionally would erase the live backend's registration and leave the mixins with
     * no Vulkan backend at all. uninstall() applies the same identity rule to the batch factory.
     * <p>
     * Every delete() exit that retires this instance runs this, including the stalled / settle-failed early
     * returns (BH10-07): those paths deliberately leave the GPU resources for process exit, but the registration
     * is plain Java state, and leaving it pointing at a backend its owner believes deleted keeps the mixins
     * drawing into a stopped GPU backend until the factory happens to install a successor. The windowOwned exit
     * is the one exception: that instance stays alive as the window backend, so its registration must stay.
     */
    void facet$detachRegistration() {
        this.funnel.fontBatch.close();
        org.soutalab.facet.vulkan.hud.HudCacheRuntime.unregisterCompositeSeat(this.funnel);
        if (org.soutalab.facet.vulkan.FacetBackends.current() == this) {
            org.soutalab.facet.vulkan.FacetBackends.install(null);
            // The register attachment the constructor made retires with the
            // registration, under the same identity rule: a successor backend
            // re-attaches the same singleton register from its own constructor.
            org.soutalab.facet.glcompat.DirectGlDispatcher.attachRegister(null);
        }
    }

    public void delete() {
        // Whether the body below already let the queued-frame holds go and detached the
        // registration. The finally at the end covers the exits that throw before reaching
        // either - a scratch free, the settle itself, or an Error out of the release sequence
        // (the catch around it takes RuntimeException and LinkageError only): the holds and
        // the registration are plain Java state, and stranding them on a throw strands every
        // later retirement in this JVM behind frames that will never be submitted, or leaves
        // the mixins drawing into a backend that is gone.
        boolean retiredInBody = false;
        try {
            if (this.funnel.groupViewportScratch != null) {
                this.funnel.groupViewportScratch.free();
                this.funnel.groupViewportScratch = null;
            }
            if (this.funnel.groupScissorScratch != null) {
                this.funnel.groupScissorScratch.free();
                this.funnel.groupScissorScratch = null;
            }
            if (this.fullyDeleted) {
                // The full teardown already ran to its end once: nothing here is left to release, and running
                // the settle again would wait on a device its owner may since have deleted. The registration
                // detach is idempotent, so repeating it is the whole of a second delete (issue #425).
                facet$detachRegistration();
                retiredInBody = true;
                return;
            }
            if (this.frameCoordinator.gpuStalled) {
                // A stalled GPU means the last command buffer may never have been begun and never submitted, so its recorded
                // references are still live. Destroying the frame target or its framebuffers here is what validation reported as
                // "in use by VkCommandBuffer": on this path the resources are left for process exit instead.
                this.frameCoordinator.submissionStatistics.noteStalledTeardownSkips();
                // The queued-frame holds are plain Java state, not GPU resources, and are let go
                // all the same by the finally below.
                return;
            }
            // Nothing may be released while a submission is still reading it: the audit reproduced
            // vkDestroyBuffer/-Pipeline/-DescriptorPool while a command buffer was in use, on the
            // reload and world-leave paths. Ending the queue's work first is the difference between freeing a resource and
            // pulling it out from under the GPU.
            if (!this.frameCoordinator.settleGpu("backend delete")) {
                // Stalled: releasing the backend here would destroy objects the recorded command buffer still references.
                // The queued-frame holds are let go by the finally below, as on the stalled exit
                // above; they are Java state, and a successor backend in this JVM retires
                // through the same registry.
                return;
            }
            try {
                facet$deleteSettled();
            } catch (RuntimeException | LinkageError failure) {
                // One failing release must not strand the rest or the registration (issue #425): before this
                // catch, a throw out of the sequence skipped every later release AND the detach, leaving the
                // current-backend registration pointing at a half-deleted backend the mixins kept drawing
                // into (the state BH10-07 names). The failure is recorded, the registration is detached by the
                // finally below so nothing draws into this backend again, and what the sequence did not reach
                // is left for the process teardown - the same disposition as the stalled and settle-failed
                // exits above. The window-owned exit inside the sequence is a return, not a throw, and is
                // unaffected.
                this.reports.record("teardown: the release sequence stopped early (" + Lane2ImmediateRecorder.describe(failure)
                        + "); the resources it did not reach are left for the process teardown");
                // If the sequence stopped before destroyCommandResources, the queued-frame holds are still
                // open; the finally lets them go.
                return;
            }
            // The sequence ran to its end, or took the window-owned exit inside it: the full path
            // closed the holds in destroyCommandResources and detached the registration itself,
            // and the window-owned exit deliberately keeps both - that instance stays alive as
            // the window backend.
            retiredInBody = true;
        } finally {
            if (!retiredInBody) {
                try {
                    this.frameCoordinator.abandonQueuedFrameHolds();
                } finally {
                    facet$detachRegistration();
                }
            }
        }
    }


    /**
     * Closes one bracketed segment of {@link #facet$deleteSettled()} and {@return the instant the next
     * segment starts}. A segment slower than 50 ms - the frame boundary's slow threshold, the
     * {@code FACET_BOUNDARY_SLOW} line's - prints one {@code FACET_DELETE_SETTLED_SLOW} line naming it;
     * a fast segment prints nothing and costs one {@code nanoTime} read. Item 675's desk separation placed a
     * same-JVM re-entry stall somewhere in this sequence's head (the one thread-dump sample sat in
     * {@code drawRecords}' {@code vkFreeMemory}), but two dumps 66 s apart cannot say whether one segment
     * stalled or several slow frees accumulated - these brackets are what separates the two on the next leg,
     * segment by segment, without waiting for a dump.
     */
    static long facet$deleteSegment(String segment, long segmentStartedNanos) {
        long now = System.nanoTime();
        long took = now - segmentStartedNanos;
        if (took > 50_000_000L) {
            System.out.println("[Facet] FACET_DELETE_SETTLED_SLOW segment=" + segment
                    + " millis=" + (took / 1_000_000L));
        }
        return now;
    }


    /**
     * The release sequence {@link #delete()} runs once the device has settled: every resource this backend
     * owns, in dependency order. Split from {@code delete()} so the caller can hold the whole sequence to
     * one contract - a failure anywhere in it is recorded and ends the teardown, it does not propagate -
     * while the window-owned exit in the middle stays a plain return. Reaching the end of this method is
     * what {@link #fullyDeleted} records; the window-owned return deliberately does not reach it.
     * <p>
     * The head of the sequence - the indirect pipelines and commands, {@code drawRecords},
     * {@code modelInstances}, the native pass executor, the texture array, and the window-owned exit's
     * {@code facet$releaseWorldResources()} - is bracketed by {@link #facet$deleteSegment}: a slow
     * segment names itself in the log instead of hiding inside the gap before
     * {@code FACET_BACKEND_DELETE} prints.
     */
    void facet$deleteSettled() {
        long segmentStarted = System.nanoTime();
        this.funnel.recordsPipelines.facet$releaseAll();
        segmentStarted = facet$deleteSegment("indirect", segmentStarted);
        if (this.funnel.drawRecords != null) {
            this.funnel.drawRecords.delete();
            this.funnel.drawRecords = null;
        }
        segmentStarted = facet$deleteSegment("drawRecords", segmentStarted);
        if (this.funnel.modelInstances != null) {
            this.funnel.modelInstances.delete();
            this.funnel.modelInstances = null;
        }
        this.funnel.openModelRunGroup = null;
        segmentStarted = facet$deleteSegment("modelInstances", segmentStarted);
        this.nativePassExecutor.delete();
        org.soutalab.facet.vulkan.hud.HudCacheRuntime.unregisterCompositeSeat(this.funnel);
        this.funnel.facet$destroyHudCacheComposite();
        facet$deleteSegment("nativePass", segmentStarted);
        this.deleteCalls++;
        System.out.println("[Facet] FACET_BACKEND_DELETE backend@" + Integer.toHexString(System.identityHashCode(this))
                + " " + facet$ownershipSummary());
        if (this.windowOwned) {
            // The world renderer is leaving, not the window. Release what the world owns, detach the world's objects and
            // keep the device, the frame target and the swapchain: the menu and the loading screens draw through them,
            // and the next world adopts the same instance again (VulkanTerrainFactory.create checks
            // facet$isWindowBackend()). Without this branch a quit to the title screen deletes the device and the menu
            // has nothing to draw with, which is the state task-15 exists to remove.
            long worldStarted = System.nanoTime();
            facet$releaseWorldResources();
            facet$deleteSegment("releaseWorldResources", worldStarted);
            this.windowBackend = true;
            return;
        }
        // The HUD cache target's images and slab belong to this device: release them while the device
        // is still live and settled, before the rest of the release sequence runs. The window-owned
        // exit above keeps the backend and its device, so its HUD cache stays bound.
        org.soutalab.facet.vulkan.hud.HudCacheRuntime.unbind(this.context);
        this.loadingSurface.delete();
        // The model meshes belong to this backend and hold buffers this device owns. settleGpu succeeded just above, so
        // the last submission has completed and nothing more will be recorded: the release is immediate and counted as
        // teardown, not as a free without a completed wait (audit N02).
        this.modelGeometry.releaseAll();
        // Teardown: the device has been settled above, so anything still retired can be destroyed now.
        int drained = VulkanRetireQueue.flushFor(this.context.device().address());
        if (drained > 0) {
            this.reports.record("teardown destroyed " + drained + " retired resources");
        }
        this.textureCopyService.delete();
        this.funnel.releaseRetiredImmediateGroups();
        facet$detachRegistration();
        if (this.lane1 != null) {
            this.lane1.delete();
            this.lane1 = null;
        }
        if (this.lane4 != null) {
            this.lane4.close();
            this.lane4 = null;
        }
        if (this.atlasTexture != null) {
            this.atlasTexture.delete();
            this.atlasTexture = null;
        }
        if (this.atlasNormalsTexture != null) {
            this.atlasNormalsTexture.delete();
            this.atlasNormalsTexture = null;
        }
        if (this.atlasSpecularTexture != null) {
            this.atlasSpecularTexture.delete();
            this.atlasSpecularTexture = null;
        }
        this.atlasPbrGeneration = -1L;
        if (this.funnel.lightmapTexture != null) {
            this.funnel.lightmapTexture.delete();
            this.funnel.lightmapTexture = null;
        }
        if (this.frameCoordinator.readbackMapped != 0) {
            vkUnmapMemory(this.context.device(), this.frameCoordinator.readbackMemory);
            this.frameCoordinator.readbackMapped = 0;
        }
        if (this.frameCoordinator.readbackBuffer != 0) {
            vkDestroyBuffer(this.context.device(), this.frameCoordinator.readbackBuffer, null);
            this.frameCoordinator.readbackBuffer = 0;
        }
        if (this.frameCoordinator.readbackMemory != 0) {
            VulkanContext.freeMemory(this.context.device(), this.frameCoordinator.readbackMemory);
            this.frameCoordinator.readbackMemory = 0;
        }
        if (this.funnel.frameTarget != null) {
            this.funnel.frameTarget.delete();
            this.funnel.frameTarget = null;
            // Groups recorded against the old target may still be queued; the generation is what lets the draw refuse them
            // instead of drawing against a replacement target. Both the recreate path and the teardown path bump it.
            this.funnel.targetRegistry.noteFrameTargetReplaced();
        }
        this.frameCoordinator.destroyCommandResources();
        // Everything the backend owns is released here, not just the terrain half (audit S15): the immediate mesh, the
        // held groups, the immediate pipeline caches, the UI pipeline and mesh, the texture registry and the swapchain.
        int released = 0;
            this.otherTargetGroupsDiscarded += this.funnel.pendingGroupsForOtherTargets();
        try {
            this.funnel.discardImmediateGroups();
            released++;
        } catch (RuntimeException | LinkageError error) {
            this.reports.record("teardown: held groups could not be released: " + Lane2ImmediateRecorder.describe(error));
        }
        int pendingCopies = 0;
        if (this.funnel.retainedGeometry != null) {
            this.funnel.retainedGeometry.close();
            this.funnel.retainedGeometry = null;
        }

        released += this.funnel.releaseImmediateMesh(this.funnel.currentImmediateMesh);
        this.funnel.currentImmediateMesh = null;
        // The immediate pipeline caches, the isolation pass's pipeline and mesh, the descriptor probe and the UI test
        // quad's pipeline and mesh are one set: everything the immediate path built against a render pass. They are
        // released by the same call the world-leave path makes, so the two lifetimes cannot drift apart.
        released += this.funnel.facet$releaseImmediatePipelines();
        // The direct-GL converter sink and its attachment slab die after the settle above and before the
        // registry/device they reference (#6773): this releases its attachments, sampled images, framebuffers,
        // held draws/buffers and shader resources, closes the slab, and clears the static converter seats and
        // funnel fields so no later draw can reach a sink whose device children are gone.
        this.funnel.facet$teardownDirectGlSink();
        if (this.funnel.textureRegistry != null) {
            this.funnel.textureRegistry.delete();
            this.funnel.textureRegistry = null;
            this.funnel.whiteTextureGlId = 0;
            released++;
        }
        if (this.funnel.swapchain != null) {
            this.funnel.swapchain.delete();
            this.funnel.swapchain = null;
            released++;
        }
        this.presentSwapchain.releaseSizelessSurface();
        // The teardown above queues as it goes: the texture registry's textures, the frame target and the
        // swapchain hand their handles to the retire queue instead of destroying them in place, and they do so
        // after this sequence's own drain near its head. The device was settled at the head of delete() and is
        // still alive here, so this device's share can be destroyed now. Without this last drain those entries
        // outlive the device: nothing guarantees VulkanContext.delete() runs after this method, and a successor
        // backend's frame-path drain would otherwise execute them against a destroyed device (L06-01/BH10-09).
        int drainedLate = VulkanRetireQueue.flushFor(this.context.device().address());
        if (drainedLate > 0) {
            this.reports.record("teardown destroyed " + drainedLate + " resource(s) retired during the teardown itself");
        }
        System.out.println("[Facet] FACET_TEARDOWN released " + released
                + " backend resources (immediate mesh, groups, pipeline caches, UI, registry, swapchain)");
        this.fullyDeleted = true;
    }

    boolean ensureSwapchain() {
        return this.presentSwapchain.ensureSwapchain();
    }

    public String facet$swapchainCreationFailure() {
        return this.presentSwapchain.facet$swapchainCreationFailure();
    }

    void runSwapchainProbe() {
        this.presentSwapchain.runSwapchainProbe();
    }

    public boolean facet$presentFrame() {
        boolean presented = this.presentSwapchain.facet$presentFrame();
        if (presented) {
            facet$bloomContentReadSeat();
        }
        return presented;
    }

    /**
     * Content-census read seat (#1560 second stage, q-facet-v040-1980): after a
     * successful present, consume the pair the sink seat latched and read the
     * centre rectangle of each image through the frame-boundary readback,
     * printing one FACET_BLOOM_CONTENT line per image. Every failure is
     * recorded as a line of its own and never propagates into the present path.
     * Flag OFF (or nothing latched) returns immediately.
     */
    private void facet$bloomContentReadSeat() {
        if (!BloomContentCensus.isEnabled()) {
            return;
        }
        BloomContentCensus.Latch latch = BloomContentCensus.takeLatch();
        if (latch == null) {
            return;
        }
        facet$bloomContentReadOne(latch, "bloom", latch.bloomImage(), latch.bloomWidth(), latch.bloomHeight());
        facet$bloomContentReadOne(latch, "main", latch.mainImage(), latch.mainWidth(), latch.mainHeight());
    }

    private void facet$bloomContentReadOne(BloomContentCensus.Latch latch, String seat,
            long image, int width, int height) {
        BloomContentCensus.Census empty = BloomContentCensus.compute(null);
        try {
            int[] rect = BloomContentCensus.centreRect(width, height);
            if (rect == null || image == 0L) {
                System.out.println(BloomContentCensus.formatLine(latch.frame(), seat, image, empty)
                        + " read=skipped-no-extent");
                return;
            }
            int[] pixels = facet$readImageRectangle(image, rect[0], rect[1], rect[2], rect[3]);
            if (pixels == null) {
                System.out.println(BloomContentCensus.formatLine(latch.frame(), seat, image, empty)
                        + " read=null");
                return;
            }
            System.out.println(BloomContentCensus.formatLine(latch.frame(), seat, image,
                    BloomContentCensus.compute(pixels)));
        } catch (Throwable failure) {
            System.out.println(BloomContentCensus.formatLine(latch.frame(), seat, image, empty)
                    + " read=failed:" + failure.getClass().getSimpleName());
        }
    }

    public void facet$pollEvents() {
        this.presentSwapchain.facet$pollEvents();
    }

    public boolean facet$consumeSwapPendingFromVulkan() {
        return this.presentSwapchain.facet$consumeSwapPendingFromVulkan();
    }

    public double facet$presentedImageMean() {
        return this.presentSwapchain.facet$presentedImageMean();
    }

    public boolean facet$dumpPresentedImage(java.nio.file.Path path) {
        return this.presentSwapchain.facet$dumpPresentedImage(path);
    }

    final java.util.Set<String> modelOffTargetLogged = new java.util.HashSet<String>();


    /**
     * The texture-copy path's service, built by {@link #copyReadSide}. Kept as a field under this name
     * because the frame summary, the diagnostics and the teardown read it here - one of them reflectively.
     */
    final TextureCopyService textureCopyService;

    void facet$dumpOwnedImage(String stage, long image, String base, String identity, int width,
            int height) {
        this.copyReadSide.facet$dumpOwnedImage(stage, image, base, identity, width, height);
    }

    int[] facet$readImageRectangle(long image, int x, int y, int width, int height) {
        this.frameCoordinator.flushDeferredFrameAndAwaitIdle("readImageRectangle");
        return this.copyReadSide.facet$readImageRectangle(image, x, y, width, height);
    }

    int[] facet$readImageRectangle(long image, int x, int y, int width, int height, int restingLayout) {
        return this.copyReadSide.facet$readImageRectangle(image, x, y, width, height, restingLayout);
    }

    /** The JM bracket depth dump's read: the frame depth image's rectangle at a frame boundary. */
    float[] facet$readDepthRectangle(long image, int x, int y, int width, int height) {
        return this.copyReadSide.facet$readDepthRectangle(image, x, y, width, height);
    }

    /** The JM bracket depth dump's write: a depth image as a grayscale PNG. */
    boolean facet$dumpDepthPng(long image, int width, int height, java.nio.file.Path path) {
        return this.copyReadSide.facet$dumpDepthPng(image, width, height, path);
    }

    /** The JM tile-texture dump's extent probe: a GL name's held mirror extent, never creating one. */
    int[] facet$textureExtent(int textureName) {
        return this.copyReadSide.facet$textureExtent(textureName);
    }

    /** The JM tile-texture dump's write: a GL name's held mirror as a PNG (q-facet-v040-0858). */
    boolean facet$dumpTexturePng(int textureName, java.nio.file.Path path) {
        return this.copyReadSide.facet$dumpTexturePng(textureName, path);
    }

    /** The JM tile-texture dump's mip-level write: one level of a GL name's held mirror (#1608). */
    boolean facet$dumpTexturePngLevel(int textureName, int mipLevel, java.nio.file.Path path) {
        return this.copyReadSide.facet$dumpTexturePngLevel(textureName, mipLevel, path);
    }

    /** The JM sampler-seat bisection's identity read: a GL name's held mirror handles (#1608). */
    long[] facet$textureIdentity(int textureName) {
        return this.copyReadSide.facet$textureIdentity(textureName);
    }

    public boolean facet$presentedImageDumpWritten() {
        return this.copyReadSide.facet$presentedImageDumpWritten();
    }

    public int facet$presentedFrameCount() {
        return this.copyReadSide.facet$presentedFrameCount();
    }

    public int facet$presentSkips() {
        return this.copyReadSide.facet$presentSkips();
    }

    public int facet$presentAttempts() {
        return this.copyReadSide.facet$presentAttempts();
    }

    public int facet$presentHookCalls() {
        return this.copyReadSide.facet$presentHookCalls();
    }

    public int facet$presentedDumpWrittenFrameFor(String fileName) {
        return this.copyReadSide.facet$presentedDumpWrittenFrameFor(fileName);
    }

    public void facet$setLightmapUnit(int unit) {
        this.copyReadSide.facet$setLightmapUnit(unit);
    }

    @Override
    public void setLightmapCoords(float x, float y) {
        this.copyReadSide.setLightmapCoords(x, y);
    }

    @Override
    public void pushCurrentEntityId(int entityId) {
        this.funnel.pushCurrentEntityId(entityId);
    }

    @Override
    public void popCurrentEntityId() {
        this.funnel.popCurrentEntityId();
    }

    @Override
    public void pushCurrentBlockEntityId(int blockEntityId) {
        this.funnel.pushCurrentBlockEntityId(blockEntityId);
    }

    @Override
    public void popCurrentBlockEntityId() {
        this.funnel.popCurrentBlockEntityId();
    }

    @Override
    public void pushCurrentEntityPlayer() {
        this.funnel.pushCurrentEntityPlayer();
    }

    @Override
    public void popCurrentEntityPlayer() {
        this.funnel.popCurrentEntityPlayer();
    }

    @Override
    public void pushCurrentRenderedItemId(int itemId) {
        this.funnel.pushCurrentRenderedItemId(itemId);
    }

    @Override
    public void popCurrentRenderedItemId() {
        this.funnel.popCurrentRenderedItemId();
    }

    float[] lightmapCoords() {
        return this.copyReadSide.lightmapCoords();
    }

    float[] facet$lightmapForGroup() {
        return this.copyReadSide.facet$lightmapForGroup();
    }

    float[] facet$lightmapForCapture() {
        return this.copyReadSide.facet$lightmapForCapture();
    }

    public boolean facet$ensureTargetForBoundFramebuffer() {
        return this.copyReadSide.facet$ensureTargetForBoundFramebuffer();
    }

    public boolean facet$ensureTargetForBoundFramebuffer(int widthHint, int heightHint) {
        return this.copyReadSide.facet$ensureTargetForBoundFramebuffer(widthHint, heightHint);
    }

    public int facet$adoptableFramebuffer(int width, int height) {
        return this.copyReadSide.facet$adoptableFramebuffer(width, height);
    }

    public int facet$adoptedColorTexture() {
        return this.copyReadSide.facet$adoptedColorTexture();
    }

    public int facet$adoptedDepthTexture() {
        return this.copyReadSide.facet$adoptedDepthTexture();
    }

    public void facet$noteFramebufferAdopted() {
        this.copyReadSide.facet$noteFramebufferAdopted();
    }

    public boolean facet$isSharedFramebuffer(int framebufferObject) {
        return this.copyReadSide.facet$isSharedFramebuffer(framebufferObject);
    }

    public void facet$noteGlErrorAt(String where, int error) {
        this.copyReadSide.facet$noteGlErrorAt(where, error);
    }

    VulkanTextureRegistry facet$registry() {
        return this.copyReadSide.facet$registry();
    }

    public String facet$textureCensus(int glTextureId) {
        return this.copyReadSide.facet$textureCensus(glTextureId);
    }

    public String facet$immediateMatrixState() {
        return this.copyReadSide.facet$immediateMatrixState();
    }

    boolean ensureFrameTarget() {
        return this.copyReadSide.ensureFrameTarget();
    }

    boolean ensureFrameTarget(int width, int height) {
        return this.copyReadSide.ensureFrameTarget(width, height);
    }

    void refreshTextures() {
        this.copyReadSide.refreshTextures();
    }

    /** {@return the Lane 2 recording funnel (the seat the direct-GL capture entry records through). */
    public Lane2ImmediateRecorder funnel() {
        return this.funnel;
    }

    public void facet$noteFramebufferHintFailure(String seat, Throwable error) {
        this.funnel.facet$noteFramebufferHintFailure(seat, error);
    }

    public void facet$setFontPreFlush(Runnable hook) {
        this.funnel.facet$setFontPreFlush(hook);
    }

    public void facet$setFontCaptureWork(java.util.function.BooleanSupplier probe) {
        this.funnel.facet$setFontCaptureWork(probe);
    }

    public void facet$setFontCaptureSummary(java.util.function.Supplier<String> supplier) {
        this.funnel.facet$setFontCaptureSummary(supplier);
    }

    @Override
    public void setBlendEnabled(boolean enabled) {
        this.funnel.setBlendEnabled(enabled);
    }

    @Override
    public void setBlendFunc(int sourceRgb, int destRgb, int sourceAlpha, int destAlpha) {
        this.funnel.setBlendFunc(sourceRgb, destRgb, sourceAlpha, destAlpha);
    }

    @Override
    public void blendEquation(int rgbEquation, int alphaEquation) {
        this.funnel.blendEquation(rgbEquation, alphaEquation);
    }

    @Override
    public void colorMask(int mask) {
        this.funnel.colorMask(mask);
    }

    public float[] facet$lightDirections() {
        return this.funnel.facet$lightDirections();
    }

    public float[] facet$lightDiffuse() {
        return this.funnel.facet$lightDiffuse();
    }

    public boolean facet$depthWritesLive() {
        return this.funnel.facet$depthWritesLive();
    }

    @Override
    public void setDepthMask(boolean mask) {
        this.funnel.setDepthMask(mask);
    }

    @Override
    public void setDepthTest(boolean enabled) {
        this.funnel.setDepthTest(enabled);
    }

    @Override
    public void setAlphaFunc(int glFunc, float reference) {
        this.funnel.setAlphaFunc(glFunc, reference);
    }

    @Override
    public void setAlphaTestEnabled(boolean enabled) {
        this.funnel.setAlphaTestEnabled(enabled);
    }

    @Override
    public void setLightingEnabled(boolean enabled) {
        this.funnel.setLightingEnabled(enabled);
    }

    @Override
    public void setLightmapUnitEnabled(boolean enabled) {
        this.funnel.setLightmapUnitEnabled(enabled);
    }

    @Override
    public boolean isLightmapUnitEnabled() {
        return this.funnel.lightmapUnitEnabled;
    }

    @Override
    public void setLightEnabled(int index, boolean enabled) {
        this.funnel.setLightEnabled(index, enabled);
    }

    @Override
    public void setLightPosition(int index, float x, float y, float z) {
        this.funnel.setLightPosition(index, x, y, z);
    }

    @Override
    public void setLightDiffuse(int index, float red, float green, float blue) {
        this.funnel.setLightDiffuse(index, red, green, blue);
    }

    @Override
    public void setLightAmbient(float red, float green, float blue) {
        this.funnel.setLightAmbient(red, green, blue);
    }

    @Override
    public void setShadeModel(int glMode) {
        this.funnel.setShadeModel(glMode);
    }

    @Override
    public void setFogEnabled(boolean enabled) {
        this.funnel.setFogEnabled(enabled);
    }

    @Override
    public void setFogMode(int glMode) {
        this.funnel.setFogMode(glMode);
    }

    @Override
    public void setFogDensity(float density) {
        this.funnel.setFogDensity(density);
    }

    @Override
    public void setFogStart(float start) {
        this.funnel.setFogStart(start);
    }

    @Override
    public void setFogEnd(float end) {
        this.funnel.setFogEnd(end);
    }

    @Override
    public void setFogColor(float red, float green, float blue) {
        this.funnel.setFogColor(red, green, blue);
    }

    @Override
    public void setFogRadial(boolean radial) {
        this.funnel.setFogRadial(radial);
    }

    @Override
    public boolean immediateFogAvailable() {
        return this.funnel.immediateFogAvailable();
    }

    public void announceDynamicTexture(int glTextureId, int[] pixels, int width, int height) {
        this.funnel.textureMirror.announceDynamicTexture(glTextureId, pixels, width, height);
    }

    /**
     * Whether the main frame target currently holds a live present borrow (final-form Step 3): while it
     * does, the frame's draws land in the swapchain image itself and the closing self-composite has nothing
     * to copy - the compositor already skips that draw downstream, and the mixin seat reads this to skip
     * issuing the composite call at all.
     */
    public boolean facet$mainTargetPresentBorrowLive() {
        return this.funnel.frameTarget instanceof GllessFrameTarget target && target.hasLivePresentBorrow();
    }

    public void announceDynamicTexture(int glTextureId, int[] pixels, int width, int height, boolean fromSplash) {
        this.funnel.textureMirror.announceDynamicTexture(glTextureId, pixels, width, height, fromSplash);
    }

    @Override
    public void announceTextureUpload(int glTextureId, java.awt.image.BufferedImage image) {
        this.funnel.textureMirror.announceTextureUpload(glTextureId, image);
    }

    @Override
    public void beginAnimationUploads(int glTextureId) {
        this.funnel.textureMirror.beginAnimationUploads(glTextureId);
    }

    @Override
    public void endAnimationUploads() {
        this.funnel.textureMirror.endAnimationUploads();
    }

    @Override
    public void announceAnimatedUpload(int[][] data, int width, int height, int x, int y) {
        this.funnel.textureMirror.announceAnimatedUpload(data, width, height, x, y);
    }

    @Override
    public void invalidateTexture(int glTextureId) {
        this.funnel.textureMirror.invalidateTexture(glTextureId);
    }

    public void onGlTextureReallocated(int glTextureId) {
        this.funnel.textureMirror.onGlTextureReallocated(glTextureId);
    }

    public void onGlTextureReallocated(int glTextureId, int width, int height) {
        this.funnel.textureMirror.onGlTextureReallocated(glTextureId, width, height);
    }

    @Override
    public void invalidateBoundTexture() {
        this.funnel.invalidateBoundTexture();
    }

    @Override
    public void setTexture2dEnabled(boolean enabled) {
        this.funnel.setTexture2dEnabled(enabled);
    }

    @Override
    public void bindTexture(int glTextureId) {
        this.funnel.bindTexture(glTextureId);
    }

    @Override
    public boolean skipUnchangedBind(int glTextureId) {
        return this.funnel.skipUnchangedBind(glTextureId);
    }

    @Override
    public void setColor(float red, float green, float blue, float alpha) {
        this.funnel.setColor(red, green, blue, alpha);
    }

    @Override
    public void matrixMode(int glMode) {
        this.funnel.matrixMode(glMode);
    }

    @Override
    public void loadIdentity() {
        this.funnel.loadIdentity();
    }

    @Override
    public void ortho(double left, double right, double bottom, double top, double near, double far) {
        this.funnel.ortho(left, right, bottom, top, near, far);
    }

    @Override
    public void translate(double x, double y, double z) {
        this.funnel.translate(x, y, z);
    }

    @Override
    public void rotate(float angle, float x, float y, float z) {
        this.funnel.rotate(angle, x, y, z);
    }

    @Override
    public void scale(float x, float y, float z) {
        this.funnel.scale(x, y, z);
    }

    @Override
    public void activeTextureUnit(int unit) {
        this.funnel.activeTextureUnit(unit);
    }

    @Override
    public void depthFunc(int func) {
        this.funnel.depthFunc(func);
    }

    @Override
    public void perspective(float fovDegrees, float aspect, float near, float far) {
        this.funnel.perspective(fovDegrees, aspect, near, far);
    }

    @Override
    public boolean mirrorGluPerspective(float fovDegrees, float aspect, float near, float far) {
        return this.funnel.mirrorGluPerspective(fovDegrees, aspect, near, far);
    }

    @Override
    public void frustum(double left, double right, double bottom, double top, double near, double far) {
        this.funnel.frustum(left, right, bottom, top, near, far);
    }

    @Override
    public void multiplyMatrix(java.nio.FloatBuffer buffer) {
        this.funnel.multiplyMatrix(buffer);
    }

    @Override
    public void pushMatrix() {
        this.funnel.pushMatrix();
    }

    @Override
    public void popMatrix() {
        this.funnel.popMatrix();
    }

    @Override
    /**
     * Seeds the mirrored projection and modelview from OpenGL once, at the moment the world camera is fully applied.
     * <p>
     * The earlier seed ran at the first comparison, which is a moment when GL itself holds the identity - the first batch
     * of a frame is offered during a pass like the GUI's, after that pass reset both stacks - so it copied the wrong
     * moment rather than the wrong matrix. The camera setup is the right moment: {@code func_78479_a} has by then applied
     * the nausea wobble, {@code orientCamera}'s rotations and its interpolated eye-position translation, and nothing later
     * in the frame resets the stack until the next pass. It is one read, not two per batch, and it happens before the
     * comparison counters move, so they still measure tracking rather than the copy.
     */
    public void seedMirrorFromCameraSetup() {
        this.funnel.seedMirrorFromCameraSetup();
    }

    public boolean facet$isGpuStalled() {
        return this.frameCoordinator.facet$isGpuStalled();
    }

    @Override
    public String lastRefusal() {
        return this.funnel.lastRefusal();
    }

    /** {@return whether the funnel's most recent refusal was the custom-program shutter (DP-02)}. */
    public boolean lastRefusalWasCustomProgram() {
        return this.funnel.lastRefusalWasCustomProgram();
    }

    @Override
    public void flushBeforeClear(int mask) {
        this.funnel.flushBeforeClear(mask);
    }

    @Override
    public void blendFunc(int sourceFactor, int destinationFactor) {
        this.funnel.blendFunc(sourceFactor, destinationFactor);
    }

    public void facet$noteBindSize(int width, int height, boolean mainFramebuffer) {
        this.funnel.facet$noteBindSize(width, height, mainFramebuffer);
    }

    public void facet$noteGameFramebuffer(long identity, int colorTexture, int depthTexture) {
        this.funnel.facet$noteGameFramebuffer(identity, colorTexture, depthTexture);
    }

    public void facet$forgetDeletedFramebuffer(long identity) {
        this.funnel.facet$forgetDeletedFramebuffer(identity);
    }

    public void facet$rawAttachmentTextureDeleted(int framebuffer) {
        this.funnel.facet$rawAttachmentTextureDeleted(framebuffer);
    }

    public void facet$rawFramebufferDeleted(int framebuffer, int colorTexture) {
        this.funnel.facet$rawFramebufferDeleted(framebuffer, colorTexture);
    }

    public void facet$rawTextureDeleted(int texture) {
        this.funnel.facet$rawTextureDeleted(texture);
    }

    @Override
    public void bindFramebufferColorTexture(long framebufferIdentity, int colorTexture, int width, int height) {
        this.funnel.bindFramebufferColorTexture(framebufferIdentity, colorTexture, width, height);
    }

    public void facet$noteFramebufferName(long identity, int framebufferObject) {
        this.funnel.facet$noteFramebufferName(identity, framebufferObject);
    }

    @Override
    public void bindFramebuffer(long targetIdentity, boolean isMain) {
        this.funnel.bindFramebuffer(targetIdentity, isMain);
    }

    @Override
    public void viewport(int x, int y, int width, int height) {
        this.funnel.viewport(x, y, width, height);
    }

    /** Provides the native seat before the pack starts holding world work. */
    public void facet$beginPackFrame() {
        this.funnel.frame.beginPackFrame();
        // ATLAS-01 (R-190): the atlas and lightmap mirrors' only refresh seat
        // was the Lane 1 layer entry, and the pack window suppresses that entry
        // for the whole pack session - a pack active from the first frame never
        // established the atlas mirror at all, and a mirror nulled mid-session
        // by a texture reallocation (onGlTextureReallocated) was never
        // re-established, so the pack environment's atlas answer stayed null
        // and every atlas sample fell back to the 1x1 white texture (flat
        // terrain, white water). This opening is the one seat that runs ahead
        // of the feeder's capture on every pack frame, so the refresh rides
        // here, after the frame opens. The call is unconditional but
        // self-gating: atlas establishment runs only on a null mirror, a name
        // change or the 400-frame cadence (whose countdown no other caller
        // ticks while the window is open), and the lightmap's per-frame
        // content refresh is its designed cadence - the pack consumes that
        // mirror too, and without this call it stays frozen for the session.
        // No non-pack frame passes this seat, so the vanilla path pays
        // nothing.
        refreshTextures();
        // Lane 4 pack-session lifecycle (LOD pack seats): the pack window suppresses
        // the Lane 1 layer entry for the whole session, and facet$lane1PrepareFrame
        // is the only caller of lane4.collectCompleted - so without this seat, slab
        // regions parked by LodTileStore.releaseDeferred are never reclaimed while a
        // pack is active, and tile churn eventually exhausts the slab and refuses
        // new uploads. This seat runs ahead of every pack frame, so the reclamation
        // rides here with the same completed-timeline value the vanilla path uses.
        // The same refresh above may have just recreated the lightmap mirror, so the
        // current lightmap view is noted here too: the pack compose pass binds the
        // noted view instead of a handle an earlier Option A frame recorded, which
        // a mirror recreation may already have destroyed.
        // Lane 1 has the same suppressed-seat shape: its collectCompleted seats
        // ride the prepare paths the pack window suppresses, so evicted/removed
        // sections' deferred slab frees were never reclaimed in pack mode and
        // resident terrain collapsed to zero under slab pressure (census
        // 2026-12-21: evicted 6925, refusals 191k, resident 6276 -> 0).
        if (this.lane1 != null) {
            this.lane1.collectCompleted(
                    this.frameCoordinator.scheduler == null ? 0L
                            : this.frameCoordinator.scheduler.completedSubmitSequence());
        }
        if (this.lane4 != null) {
            this.lane4.collectCompleted(
                    this.frameCoordinator.scheduler == null ? 0L
                            : this.frameCoordinator.scheduler.completedSubmitSequence());
            this.lane4.noteCurrentLightmapView(this.funnel.lightmapTexture == null
                    ? 0L : this.funnel.lightmapTexture.view());
        }
    }

    /**
     * The pack frame environment's atlas answer (diagnosis T0-5a): this frame's block
     * atlas mirror as a view/sampler pair, or {@code null} when the mirror has not
     * been established yet. Captured per frame by the feeder because the mirror is
     * recreated on resource reloads.
     */
    public org.soutalab.facet.vulkan.pack.PackFrameEnvironment.ResolvedTexture facet$packAtlasTexture() {
        VulkanGlTexture atlas = this.atlasTexture;
        if (atlas == null || atlas.view() == 0L) {
            return null;
        }
        return new org.soutalab.facet.vulkan.pack.PackFrameEnvironment.ResolvedTexture(
                atlas.view(), atlas.sampler());
    }

    /** The pack frame environment's {@code normals} answer: the atlas's PBR normal-map companion, when supplied. */
    public org.soutalab.facet.vulkan.pack.PackFrameEnvironment.ResolvedTexture facet$packAtlasNormalsTexture() {
        VulkanGlTexture normals = this.atlasNormalsTexture;
        if (normals == null || normals.view() == 0L) {
            return null;
        }
        return new org.soutalab.facet.vulkan.pack.PackFrameEnvironment.ResolvedTexture(
                normals.view(), normals.sampler());
    }

    /** The pack frame environment's {@code specular} answer: the atlas's PBR specular-map companion, when supplied. */
    public org.soutalab.facet.vulkan.pack.PackFrameEnvironment.ResolvedTexture facet$packAtlasSpecularTexture() {
        VulkanGlTexture specular = this.atlasSpecularTexture;
        if (specular == null || specular.view() == 0L) {
            return null;
        }
        return new org.soutalab.facet.vulkan.pack.PackFrameEnvironment.ResolvedTexture(
                specular.view(), specular.sampler());
    }

    /** The pack frame environment's lightmap answer; see {@link #facet$packAtlasTexture()}. */
    public org.soutalab.facet.vulkan.pack.PackFrameEnvironment.ResolvedTexture facet$packLightmapTexture() {
        VulkanGlTexture lightmap = this.funnel.lightmapTexture;
        if (lightmap == null || lightmap.view() == 0L) {
            return null;
        }
        return new org.soutalab.facet.vulkan.pack.PackFrameEnvironment.ResolvedTexture(
                lightmap.view(), lightmap.sampler());
    }

    public void facet$frameBoundary() {
        // Item 20: the atlas backlog's pre-join ride. The frame boundary is the one seat every
        // presented frame reaches - menu frames included - before its render pass starts, so the
        // budgeted establishment drain advances here while the player is still on the title or join
        // loading screen. The ride is self-gating (see CopyReadSide.preEstablishAtlasMirror): once
        // the mirror is published this is a field read, and no in-world frame pays for it.
        this.copyReadSide.preEstablishAtlasMirror();
        this.funnel.facet$frameBoundary();
    }

    @Override
    public void beginWorldPass() {
        this.funnel.beginWorldPass();
    }

    @Override
    public void recordPreHandWorldHiZ() {
        this.funnel.recordPreHandWorldHiZ();
    }

    @Override
    public void endWorldPass() {
        this.funnel.endWorldPass();
    }

    @Override
    public void captureWorldSnapshot() {
        this.funnel.captureWorldSnapshot();
    }

    public boolean facet$fontAppend(Object vertexFormat, int vertexStride, int formatId, long vertexAddress,
            int vertexCount, int drawMode) {
        return this.funnel.facet$fontAppend(vertexFormat, vertexStride, formatId, vertexAddress, vertexCount, drawMode);
    }

    public String facet$fontBakeSummary() {
        return this.funnel.facet$fontBakeSummary();
    }

    public String facet$fontBatchSummary() {
        return this.funnel.facet$fontBatchSummary();
    }

    public String facet$fontRetentionSummary() {
        return this.funnel.facet$fontRetentionSummary();
    }

    public String facet$fontStateSummary() {
        return this.funnel.facet$fontStateSummary();
    }

    public float[] facet$mirroredModelView() {
        return this.funnel.facet$mirroredModelView();
    }

    public float[] facet$mirroredProjection() {
        return this.funnel.facet$mirroredProjection();
    }

    @Override
    public void applyDerivedProjection(float fovDegrees, float aspect, float near, float far) {
        this.funnel.applyDerivedProjection(fovDegrees, aspect, near, far);
    }

    @Override
    public boolean submitImmediateBatch(Object vertexFormat, int vertexStride, int formatId, long vertexAddress,
                                        int vertexCount, int drawMode) {
        // #1735 flSplit path B: timed only while a Fastener drive window is open.
        if (!org.soutalab.facet.core.FlSplitCensus.windowOpen()) {
            return this.funnel.submitImmediateBatch(vertexFormat, vertexStride, formatId, vertexAddress, vertexCount, drawMode);
        }
        long start = System.nanoTime();
        boolean drawn = this.funnel.submitImmediateBatch(vertexFormat, vertexStride, formatId, vertexAddress, vertexCount, drawMode);
        org.soutalab.facet.core.FlSplitCensus.noteImmediateVerts(vertexCount, System.nanoTime() - start);
        return drawn;
    }

    @Override
    public boolean fixedFunctionLightingEnabled() {
        return this.funnel.fixedFunctionLightingEnabled();
    }

    @Override
    public boolean acceptsRetainedGeometry() {
        return this.funnel.acceptsRetainedGeometry();
    }

    @Override
    public boolean submitRetainedGeometry(Object geometry, int drawMode) {
        return this.funnel.submitRetainedGeometry(geometry, drawMode);
    }

    @Override
    public boolean texture2dEnabled() {
        return this.funnel.texture2dEnabled();
    }

    public void facet$flushPendingAtFrameBoundary() {
        this.frameCoordinator.facet$flushPendingAtFrameBoundary();
    }

    @Override
    public String getTransferQueueDebugString() {
        return this.funnel.getTransferQueueDebugString();
    }

    public String facet$serveTextureCopy(int destName, int level, int xoffset, int yoffset,
            int x, int y, int width, int height, int readFbo) {
        return this.funnel.facet$serveTextureCopy(destName, level, xoffset, yoffset, x, y, width, height, readFbo);
    }

    public String facet$serveDepthCopy(int sourceDepthTexture, int destDepthTexture,
            int x, int y, int width, int height, int xoffset, int yoffset) {
        return this.funnel.facet$serveDepthCopy(sourceDepthTexture, destDepthTexture, x, y, width, height, xoffset, yoffset);
    }

    public boolean facet$readPixels(int readFbo, int x, int y, int width, int height,
            int format, int type, long address) {
        return this.funnel.facet$readPixels(readFbo, x, y, width, height, format, type, address);
    }

    public boolean facet$readPixels(int readFbo, int x, int y, int width, int height,
            int format, int type, long address, long capacity) {
        return this.funnel.facet$readPixels(readFbo, x, y, width, height, format, type, address, capacity);
    }

    public boolean facet$getTexImage(int textureName, int level, int format, int type, long address) {
        return this.funnel.facet$getTexImage(textureName, level, format, type, address);
    }

    public boolean facet$getTexImage(int textureName, int level, int format, int type, long address,
            long capacity) {
        return this.funnel.facet$getTexImage(textureName, level, format, type, address, capacity);
    }

    @Override
    public void updateTimings() {
        this.frameCoordinator.updateTimings();
    }

    /**
     * Small fixed-size associative cache for the Lane 1 terrain
     * {@link org.soutalab.facet.core.frame.ActiveRenderTargets}, keyed by every
     * non-constant input {@code (colorView, colorFormat, depthView, depthFormat,
     * width, height)}; the load/store ops are the constant LOAD/STORE pair both
     * terrain seats record with. Holds all swapchain borrow views plus the owned
     * fallback view across frames; any resize, swapchain rebuild, format change,
     * or handle replacement misses and builds a fresh immutable record, exactly as
     * the single-slot cache it replaces did. An entry is only ever returned when
     * its whole key equals the handles the caller just read live from the frame
     * target, and the record is a pure function of that key, so a retained entry
     * can never resurrect a retired view: a dead handle is never asked for, and a
     * reused handle value with the same formats and extent names the identical
     * record a fresh build would produce. Not thread-safe, on the same terms as
     * the single-slot cache and the two sibling caches: the inline seat runs on
     * the client thread and the replay seat on the render thread, and a deferred
     * frame either captures the layer (never reaching this cache) or flushes and
     * awaits the render thread idle before drawing inline.
     */
    static final class Lane1TargetsCache {
        static final int CAPACITY = 8;

        private final long[] colorViews = new long[CAPACITY];
        private final int[] colorFormats = new int[CAPACITY];
        private final long[] depthViews = new long[CAPACITY];
        private final int[] depthFormats = new int[CAPACITY];
        private final int[] widths = new int[CAPACITY];
        private final int[] heights = new int[CAPACITY];
        private final org.soutalab.facet.core.frame.ActiveRenderTargets[] values =
                new org.soutalab.facet.core.frame.ActiveRenderTargets[CAPACITY];
        private int count;
        private int cursor;

        org.soutalab.facet.core.frame.ActiveRenderTargets getOrCreate(
                long colorView, int colorFormat, long depthView, int depthFormat,
                int width, int height) {
            for (int i = 0; i < this.count; i++) {
                if (this.colorViews[i] == colorView
                        && this.depthViews[i] == depthView
                        && this.widths[i] == width
                        && this.heights[i] == height
                        && this.colorFormats[i] == colorFormat
                        && this.depthFormats[i] == depthFormat) {
                    return this.values[i];
                }
            }
            org.soutalab.facet.core.frame.ActiveRenderTargets created =
                    new org.soutalab.facet.core.frame.ActiveRenderTargets(
                            java.util.List.of(new org.soutalab.facet.core.frame.ActiveRenderTargets.RenderTargetView(
                                    colorView, colorFormat,
                                    org.soutalab.facet.core.frame.ActiveRenderTargets.LoadOp.LOAD,
                                    org.soutalab.facet.core.frame.ActiveRenderTargets.StoreOp.STORE)),
                            new org.soutalab.facet.core.frame.ActiveRenderTargets.RenderTargetView(
                                    depthView, depthFormat,
                                    org.soutalab.facet.core.frame.ActiveRenderTargets.LoadOp.LOAD,
                                    org.soutalab.facet.core.frame.ActiveRenderTargets.StoreOp.STORE),
                            width, height);
            int slot = this.count < CAPACITY ? this.count++ : this.cursor;
            this.cursor = (slot + 1) % CAPACITY;
            this.colorViews[slot] = colorView;
            this.colorFormats[slot] = colorFormat;
            this.depthViews[slot] = depthView;
            this.depthFormats[slot] = depthFormat;
            this.widths[slot] = width;
            this.heights[slot] = height;
            this.values[slot] = created;
            return created;
        }
    }

}
