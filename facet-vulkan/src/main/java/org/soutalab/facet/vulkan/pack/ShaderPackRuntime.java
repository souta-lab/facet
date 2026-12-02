/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.frame.FrameContext;
import org.soutalab.facet.core.shader.PackTerrainDriver;
import org.soutalab.facet.core.shader.WorldPassEndFailures;
import org.soutalab.facet.shader.ShaderLogger;
import org.soutalab.facet.shader.compiler.FacetPackCompiler;
import org.soutalab.facet.shader.compiler.CompiledShaderPack;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;
import org.soutalab.facet.shader.shaderpack.ShaderPack;
import org.soutalab.facet.shader.texture.AtlasPbrCompanionSource;
import org.soutalab.facet.shader.shaderpack.discovery.ShaderpackDirectoryManager;
import org.soutalab.facet.shader.shaderpack.option.menu.OptionMenuContainer;
import org.soutalab.facet.vulkan.VulkanContext;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import static org.lwjgl.vulkan.VK13.*;

/**
 * The pack runtime: discovery, selection, compilation and the frame entry of the active
 * pack. One instance lives for the process; the frame's owner calls {@link #onFrame} once per
 * frame and the runtime no-ops when no pack is active. A broken pack must never take the
 * frame loop down with it - and must not die silently either: activation and frame
 * failures run through {@link PackActivationMachine} (Opus window ruling Q-A,
 * 2026-11-29), which retries a failed pack on a seat-frame budget, terminates into
 * FAILED when the budget is spent, and reports every transition and counter to the
 * verification summary.
 *
 * <p>Option wiring (the S5-a handover): the runtime owns the pending-values map the option
 * menu edits; applying it recompiles the pack with those values as option overrides.
 */
public final class ShaderPackRuntime {

    /** Frames in flight the executor rings its per-frame state over. */
    public static final int FRAMES_IN_FLIGHT = org.soutalab.facet.vulkan.FrameSubmissionScheduler.FRAME_SLOTS;

    private final Path shaderpacksRoot;
    private final FacetPackCompiler compiler = new FacetPackCompiler();
    private final Map<String, String> pendingOptionValues = new LinkedHashMap<>();
    private final PackActivationMachine machine;

    private String activePackName;
    private Path activePackShadersRoot;
    private CompiledShaderPack compiledPack;
    /**
     * The dimension the active pack was compiled for, as last supplied by the
     * world side through {@link #noteDimension(String)}. Dimension is world
     * state, not pack-selection state, so {@link #deactivate()} keeps it.
     */
    private String activeDimensionName = "overworld";
    private PackFrameExecutor executor;
    /** The device the live executor was built on; its destruction is retired against it. */
    private long executorDevice;
    /** Frame attempts of the current activation, and the attempt the fault injection fires on. */
    private long frameAttempts;
    private int faultInjectAt;

    /**
     * S6: Instance-owned seat & lifecycle state formerly spread across ~25 static fields.
     * The process uses {@link #DEFAULT_SEAT} for static integration entrypoints, while each
     * {@link ShaderPackRuntime} instance owns its {@link #seatState} reference directly.
     */
    static final class PackSeatState {
        volatile PackActivationMachine reportedMachine;
        volatile boolean builtInPackActive;
        /** R-323: true when the active pack sets {@code weatherParticles = false}. */
        volatile boolean suppressWeatherParticles;

        VulkanContext seatContext;
        VkCommandBuffer seatCommandBuffer;
        ActiveRenderTargets seatSwapchain;
        Function<VulkanContext, PackTerrainDriver> seatTerrainDriverFactory;
        PackFrameSink seatSink;
        long seatFrameId;
        int seatFrameSlot = -1;
        Lane2CaptureSession seatCapture;
        Boolean seatAttemptDue;

        final AtomicLong seatsOpened = new AtomicLong();
        final AtomicLong seatsOverwritten = new AtomicLong();
        final AtomicLong seatsClosedByBoundary = new AtomicLong();
        final AtomicLong seatsClosedByStall = new AtomicLong();
        final AtomicLong seatsClosedByAbandon = new AtomicLong();
        final AtomicLong seatsClosedByNextBeginGuard = new AtomicLong();
        final AtomicLong seatsConsumed = new AtomicLong();
        final AtomicLong seatsConsumedStale = new AtomicLong();
        final AtomicLong seatEpoch = new AtomicLong();
        final AtomicLong packClosedAttempts = new AtomicLong();
        final AtomicLong oneShotWaitTimeouts = new AtomicLong();
        final AtomicLong oneShotWaitFailures = new AtomicLong();
        volatile long packClosedLastFrame;
        volatile int packClosedLastSlot;
        volatile String packClosedLastSite;
        volatile long packClosedLastEpoch;
        volatile boolean packClosedLastCmdRecording;

        synchronized boolean nativeFrameOpen() {
            return seatContext != null && seatCommandBuffer != null;
        }
    }

    private static final PackSeatState DEFAULT_SEAT = new PackSeatState();

    private final PackSeatState seatState;

    /**
     * Listeners registered through {@link #addTransitionListener} - the user-facing
     * seats (the forge side's chat notification). Forwarded to after the built-in
     * log line, each guarded: a broken user listener must never take the frame
     * path down with it, the same doctrine the runtime keeps for broken packs.
     */
    private final List<PackActivationMachine.TransitionListener> userListeners =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    public ShaderPackRuntime(Path shaderpacksRoot) {
        this(shaderpacksRoot, DEFAULT_SEAT);
    }

    ShaderPackRuntime(Path shaderpacksRoot, PackSeatState seatState) {
        this.shaderpacksRoot = shaderpacksRoot;
        this.seatState = java.util.Objects.requireNonNull(seatState, "seatState");
        this.machine = new PackActivationMachine((packName, from, to, reason, failures, frame) -> {
            boolean active = to == PackActivationMachine.State.ACTIVE;
            this.seatState.builtInPackActive = active;
            CompiledShaderPack pack = this.compiledPack;
            this.seatState.suppressWeatherParticles = active && pack != null
                    && !pack.executionPlan().skyWeatherDirectives().renderWeatherParticles();
            System.out.println("[Facet] FACET_PACK_STATE pack="
                    + (packName == null ? "none" : packName.replace(' ', '_'))
                    + " from=" + from + " to=" + to + " reason=" + reason
                    + " failures=" + failures + " frame=" + frame);
            for (PackActivationMachine.TransitionListener listener : userListeners) {
                try {
                    listener.onTransition(packName, from, to, reason, failures, frame);
                } catch (RuntimeException ignored) {
                    // A user-facing listener is a notification seat, never a gate.
                }
            }
        });
        this.seatState.reportedMachine = this.machine;
    }

    /**
     * Registers a listener for activation transitions, in addition to the built-in
     * {@code FACET_PACK_STATE} log line. The forge side uses this for the ruling
     * Q-A section 7 chat notification on the terminal FAILED transition.
     */
    public void addTransitionListener(PackActivationMachine.TransitionListener listener) {
        userListeners.add(java.util.Objects.requireNonNull(listener, "listener"));
    }

    /** The activation state machine driving this runtime (state, budget, counters). */
    public PackActivationMachine activationMachine() {
        return machine;
    }

    public Path shaderpacksRoot() {
        return shaderpacksRoot;
    }

    /** The pack names the directory manager finds under the root (folders and zips). */
    public List<String> availablePacks() {
        if (shaderpacksRoot == null || !Files.isDirectory(shaderpacksRoot)) {
            return List.of();
        }
        ShaderpackDirectoryManager manager = new ShaderpackDirectoryManager(shaderpacksRoot);
        try {
            List<String> names = new ArrayList<>(manager.enumerate());
            names.sort(String::compareToIgnoreCase);
            return names;
        } catch (IOException e) {
            ShaderLogger.LOGGER.warn("Failed to enumerate shader packs: {}", e.toString());
            return List.of();
        }
    }

    public boolean isPackValid(String packName) {
        Path candidate = shaderpacksRoot.resolve(packName);
        return new ShaderpackDirectoryManager(shaderpacksRoot).isValidShaderpack(candidate);
    }

    public String activePackName() {
        return activePackName;
    }

    public boolean packActive() {
        return compiledPack != null;
    }

    public CompiledShaderPack compiledPack() {
        return compiledPack;
    }

    /** The pending option overrides the menu edits; applied on {@link #applyPendingOptions()}. */
    public Map<String, String> pendingOptionValues() {
        return pendingOptionValues;
    }

    /** The active pack's option menu tree, or null when no pack is active. */
    public OptionMenuContainer optionMenu() {
        return compiledPack == null ? null : compiledPack.sourcePack().getMenuContainer();
    }

    /**
     * Compiles and activates a pack by directory-manager name, for the dimension
     * last supplied through {@link #noteDimension(String)}.
     *
     * @return true when the pack compiled and is now active
     */
    public boolean activate(String packName) {
        return activate(packName, activeDimensionName);
    }

    /**
     * Compiles and activates a pack by directory-manager name, for one dimension.
     * Both pack forms the directory manager enumerates are compiled: a folder
     * pack through its {@code shaders/} directory, and a zip pack through the
     * {@code shaders/} directory inside the archive (R-204: the zip form used to
     * fail activation outright because no on-disk {@code shaders/} directory
     * exists for it). The archive filesystem is only held for the compile:
     * {@code ShaderPack} completes all of its disk I/O inside its constructor,
     * so nothing reads through the path once compilation returns.
     *
     * @return true when the pack compiled and is now active
     */
    public boolean activate(String packName, String dimensionName) {
        deactivate();
        String dimension = dimensionName == null ? "overworld" : dimensionName;
        Path packEntry = shaderpacksRoot.resolve(packName);
        Path shadersRoot;
        FileSystem zipSystem = null;
        try {
            if (Files.isDirectory(packEntry)) {
                shadersRoot = packEntry.resolve("shaders");
            } else if (Files.isRegularFile(packEntry)
                    && packEntry.getFileName().toString().endsWith(".zip")) {
                zipSystem = FileSystems.newFileSystem(packEntry,
                        ShaderPackRuntime.class.getClassLoader());
                shadersRoot = findShadersRoot(zipSystem);
            } else {
                shadersRoot = null;
            }
        } catch (IOException | RuntimeException e) {
            closeQuietly(zipSystem);
            machine.compileFailed(packName, seatState.seatFrameId);
            ShaderLogger.LOGGER.warn("Failed to open shader pack '{}'", packName, e);
            return false;
        }
        if (shadersRoot == null || !Files.isDirectory(shadersRoot)) {
            closeQuietly(zipSystem);
            machine.compileFailed(packName, seatState.seatFrameId);
            ShaderLogger.LOGGER.warn("Shader pack '{}' has no shaders/ directory at {}",
                    packName, packEntry);
            return false;
        }
        try {
            // R-351: if the block atlas stitched while no pack was active, materialize
            // its deferred PBR companions now before compilation so MC_NORMAL_MAP /
            // MC_SPECULAR_MAP macros and GPU upload payloads are ready on demand.
            AtlasPbrCompanionSource.materializeIfDeferred();
            // The real device's capabilities, published at device creation
            // (hunt H4-03): this seat has no device handle of its own, and the
            // specification floor it used to pass unconditionally miscompiles
            // for any device whose clip/cull limits or geometry support differ
            // from the defaults. Before a device exists the floor still applies.
            PackCompilerCapabilities caps = PackCompilerCapabilities.deviceOrDefault();
            CompiledShaderPack compiled = compiler.compile(shadersRoot,
                    Map.copyOf(pendingOptionValues),
                    FacetPackCompiler.defaultEnvironmentDefines(caps), dimension, caps);
            this.compiledPack = compiled;
            this.activePackName = packName;
            this.activePackShadersRoot = shadersRoot;
            this.activeDimensionName = dimension;
            this.frameAttempts = 0L;
            Integer inject = Integer.getInteger("facet.vulkan.packFaultInject");
            this.faultInjectAt = inject == null ? 0 : Math.max(0, inject);
            machine.activated(packName, seatState.seatFrameId);
            ShaderLogger.LOGGER.info("Activated shader pack '{}': {} ordered passes, {} render targets",
                    packName, compiled.executionPlan().passes().size(),
                    compiled.executionPlan().renderTargets().size());
            return true;
        } catch (IOException | RuntimeException e) {
            machine.compileFailed(packName, seatState.seatFrameId);
            ShaderLogger.LOGGER.warn("Failed to compile shader pack '{}'", packName, e);
            return false;
        } finally {
            closeQuietly(zipSystem);
        }
    }

    /**
     * The shallowest {@code shaders} directory inside an opened pack archive, or
     * null when the archive holds none - the same predicate the directory
     * manager's validity check walks for.
     */
    private static Path findShadersRoot(FileSystem fileSystem) throws IOException {
        Path best = null;
        for (Path root : fileSystem.getRootDirectories()) {
            try (java.util.stream.Stream<Path> stream = Files.walk(root)) {
                java.util.Iterator<Path> it = stream
                        .filter(Files::isDirectory)
                        .filter(path -> path.getFileName() != null
                                && path.getFileName().toString().equals("shaders"))
                        .iterator();
                while (it.hasNext()) {
                    Path candidate = it.next();
                    if (best == null || candidate.getNameCount() < best.getNameCount()) {
                        best = candidate;
                    }
                }
            }
        }
        return best;
    }

    private static void closeQuietly(FileSystem fileSystem) {
        if (fileSystem != null) {
            try {
                fileSystem.close();
            } catch (IOException ignored) {
                // The compile is already settled; a close failure changes nothing.
            }
        }
    }

    /** The dimension the active pack was compiled for. */
    public String activeDimensionName() {
        return activeDimensionName;
    }

    /**
     * Supplies the world's current dimension (R-203: dimension switching was
     * unwired - every pack compiled for the overworld and stayed there). When
     * the new dimension resolves to a different shader folder than the compiled
     * one, the active pack is recompiled for it; a dimension that resolves to
     * the same folder (or the base shaders) needs no recompile, because the
     * compiled program set is already the one it resolves to.
     *
     * @return true when the pack was recompiled and the caller must re-supply
     *         the fresh compiled pack's seats (block settings, vertex
     *         requirements)
     */
    public boolean noteDimension(String dimensionName) {
        if (compiledPack == null || activePackName == null || dimensionName == null
                || dimensionName.equals(activeDimensionName)) {
            return false;
        }
        String compiledFolder = compiledPack.sourcePack().folderForDimension(activeDimensionName);
        String nextFolder = compiledPack.sourcePack().folderForDimension(dimensionName);
        if (java.util.Objects.equals(compiledFolder, nextFolder)) {
            ShaderLogger.LOGGER.info(
                    "Shader pack '{}': dimension {} resolves to the same shaders as {}, no recompile",
                    activePackName, dimensionName, activeDimensionName);
            activeDimensionName = dimensionName;
            return false;
        }
        ShaderLogger.LOGGER.info("Shader pack '{}': dimension {} -> {}, recompiling",
                activePackName, activeDimensionName, dimensionName);
        return activate(activePackName, dimensionName);
    }

    /**
     * Recompiles the selected pack with the pending option values as overrides. An
     * option apply is one of the three explicit releases of FAILED / COMPILE_FAILED,
     * so the name comes from the machine's retained selection when no compiled pack
     * is currently held.
     */
    public boolean applyPendingOptions() {
        String name = activePackName != null ? activePackName : machine.selectedName();
        if (name == null) {
            return false;
        }
        return activate(name);
    }

    public void deactivate() {
        machine.cleared(seatState.seatFrameId);
        seatState.suppressWeatherParticles = false;
        retireExecutor();
        if (compiledPack != null) {
            compiledPack.close();
            compiledPack = null;
        }
        activePackName = null;
        activePackShadersRoot = null;
    }

    /**
     * Hands the live executor's destruction to the retire queue instead of destroying
     * it here: the executor's pipelines, images and query pool may still be referenced
     * by a recorded command buffer that has not been submitted yet, so an immediate
     * {@code close()} on a failure path would destroy live objects (ruling Q-A section
     * 2). The queue drains only after a wait that actually succeeded.
     */
    private void retireExecutor() {
        if (executor != null) {
            PackFrameExecutor doomed = executor;
            executor = null;
            org.soutalab.facet.vulkan.VulkanRetireQueue.retire(executorDevice, doomed::close);
        }
    }

    /**
     * The frame entry. Builds the executor on first use (it needs the live context and the
     * terrain driver the frame owner supplies), then records the pack frame.
     *
     * <p>The activation machine decides whether this seat frame attempts at all: in
     * BACKOFF the entry returns without touching the GPU until the retry frame, and in
     * FAILED / COMPILE_FAILED / OFF it never attempts. A failed attempt keeps the
     * compiled pack, retires the executor's destruction (never an immediate close -
     * the failing frame's command buffer may still reference its objects) and lets
     * the machine apply the failure budget.
     *
     * @return true when a pack frame was recorded
     */
    public boolean onFrame(VulkanContext context, VkCommandBuffer cmd, FrameContext ctx,
                           PackFrameEnvironment env,
                           Function<VulkanContext, PackTerrainDriver> terrainDriverFactory,
                           long seatFrameId, int seatFrameSlot) {
        if (!machine.frameAttemptDue(seatFrameId)) {
            return false;
        }
        return recordFrame(context, cmd, ctx, env, terrainDriverFactory, seatFrameId, seatFrameSlot);
    }

    private boolean recordFrame(VulkanContext context, VkCommandBuffer cmd, FrameContext ctx,
                                PackFrameEnvironment env,
                                Function<VulkanContext, PackTerrainDriver> terrainDriverFactory,
                                long seatFrameId, int seatFrameSlot) {
        try {
            if (executor == null) {
                PackTerrainDriver driver = terrainDriverFactory.apply(context);
                int shadowExtent = shadowExtentOf(compiledPack);
                executor = new PackFrameExecutor(context, compiledPack, driver,
                        oneShotSubmitter(context), FRAMES_IN_FLIGHT, shadowExtent);
                executorDevice = context.device().address();
            }
            frameAttempts++;
            if (faultInjectAt > 0 && frameAttempts == faultInjectAt) {
                throw new IllegalStateException(
                        "injected pack frame fault (facet.vulkan.packFaultInject=" + faultInjectAt + ")");
            }
            executor.notePackIdentity(activePackName);
            boolean recorded = executor.executeFrame(cmd, ctx, env, seatFrameId, seatFrameSlot);
            executor.reportTimings(ctx.frameId());
            if (recorded && executor.lastFrameFinalCompleted()) {
                machine.frameSucceeded(seatFrameId);
                return true;
            }
            // The attempt settles as a failure, never as a success (diagnosis
            // T1-5c/5d): executeFrame returning false (no extent known yet) or a
            // recording whose final stage was skipped used to fall into
            // frameSucceeded all the same, so the machine held ACTIVE while
            // presentPack stayed 0 forever. The executor itself finished its
            // recording cleanly here, so it is not retired - retirement is for
            // the throwable path below, where its state is unknown.
            machine.frameFailed(seatFrameId);
            ShaderLogger.LOGGER.warn("Shader pack '{}' frame did not complete (activation failures={}): {}",
                    activePackName, machine.cumulativeFailures(),
                    recorded ? "final stage skipped" : "no extent known");
            return recorded;
        } catch (Throwable e) {
            boolean firstFailure = machine.frameFailed(seatFrameId);
            if (firstFailure) {
                // The activation's first failure keeps its stack trace: a summary-only
                // line is how the old trap hid the seat of the failure entirely.
                ShaderLogger.LOGGER.warn("Shader pack '{}' frame failed (activation failures={})",
                        activePackName, machine.cumulativeFailures(), e);
            } else {
                ShaderLogger.LOGGER.warn("Shader pack '{}' frame failed (activation failures={}): {}",
                        activePackName, machine.cumulativeFailures(), e.toString());
            }
            retireExecutor();
            return false;
        }
    }

    /**
     * The pack readings of the FACET_VERIFY summary, printed unconditionally (ruling
     * Q-A section 5): the selection and state, the machine's lifetime counters, and
     * the frame-correspondence counters promoted from the executor's diagnostics.
     * A run whose pack was selected but never reached ACTIVE - or failed on the way -
     * is visible in this fragment alone; the loss gate fails such a run.
     */
    public static String verifySummary() {
        PackSeatState s = DEFAULT_SEAT;
        PackActivationMachine m = s.reportedMachine;
        String selected = m == null || m.selectedName() == null
                ? "OFF" : m.selectedName().replace(' ', '_');
        return "packSelected=" + selected
                + " packState=" + (m == null ? "OFF" : m.state().name())
                + " packActivations=" + (m == null ? 0L : m.activations())
                + " packCompileFailures=" + (m == null ? 0L : m.compileFailures())
                + " packFrameFailures=" + (m == null ? 0L : m.frameFailures())
                + " packRetries=" + (m == null ? 0L : m.retries())
                + " packFailedTerminal=" + (m == null ? 0L : m.failedTerminal())
                + " packExecStarted=" + PackFrameCorrespondence.execStarted()
                + " packFrames=" + PackFrameCorrespondence.packFrames()
                + " finalSkipped=" + PackFrameCorrespondence.finalSkipped()
                + " presentPack=" + PackFrameCorrespondence.presentPack()
                + " presentNormal=" + PackFrameCorrespondence.presentNormal()
                + " packFinalPoison=" + poisonLabel()
                + " packFinalPoisonApplied=" + PackFinalPoison.applied()
                + " seatsOpened=" + s.seatsOpened.get()
                + " seatsClosed=[boundary=" + s.seatsClosedByBoundary.get()
                + " stall=" + s.seatsClosedByStall.get()
                + " abandon=" + s.seatsClosedByAbandon.get()
                + " nextBeginGuard=" + s.seatsClosedByNextBeginGuard.get()
                + " overwritten=" + s.seatsOverwritten.get() + "]"
                + " seatsConsumed=" + s.seatsConsumed.get()
                + " seatsConsumedStale=" + s.seatsConsumedStale.get()
                + " oneShotWaitTimeouts=" + s.oneShotWaitTimeouts.get()
                + " oneShotWaitFailures=" + s.oneShotWaitFailures.get()
                + " worldPassEndFailures=" + WorldPassEndFailures.count()
                + " packCenterDepthSmooth=" + PackTextures.centerDepthSmoothValue()
                + " packCenterDepthUploads=" + PackTextures.centerDepthSmoothUploads()
                + " packPbrCompanions=" + AtlasPbrCompanionSource.supplySummary()
                + " packFallbacks=" + PackTextures.fallbackTotal()
                + " packFallbackNullSupply=" + PackTextures.fallbackNullSupply()
                + " packFallbackNameUnresolved=" + PackTextures.fallbackNameUnresolved()
                + " packFallbackOther=" + PackTextures.fallbackOther()
                + " packFallbackFirstFrame=" + PackTextures.fallbackFirstFrame()
                + " packRawRefusals=" + PackTextures.rawRefusals()
                + " packRawRefusalNames=" + PackTextures.rawRefusalNames();
    }

    /** The final poison's VERIFY label: its AARRGGBB colour, or OFF when unset. */
    private static String poisonLabel() {
        PackFinalPoison.Spec poison = PackFinalPoison.current();
        return poison.enabled() ? poison.hex() : "OFF";
    }

    /** The executor of the active pack, once built (integration + diagnostics seat). */
    public PackFrameExecutor executor() {
        return executor;
    }

    // ---- The native frame seat (S6: delegated to PackSeatState) --------------------

    /** Why a native frame seat closed - the seat lifetime census' reason classification
     *  (diagnosis PACK-ON-ABORT-DIAGNOSIS-2026-11-29 section 7.3). Every production
     *  close names its reason; there is no unclassified close left to hide behind. */
    public enum SeatCloseReason {
        /** The frame boundary: the backend adapter's finish finally. */
        BOUNDARY,
        /** The coordinator abandoned the frame on a GPU stall (timeline or fence timeout). */
        STALL,
        /** A recorder abandoned the frame (the window flush failure paths). */
        ABANDON,
        /** The next frame's begin closed a seat that escaped its own frame's closes. */
        NEXT_BEGIN_GUARD
    }

    /** Seated recordings the executor was handed a non-recording buffer for (VERIFY). */
    public static long packClosedAttempts() {
        return DEFAULT_SEAT.packClosedAttempts.get();
    }

    /** One-shot submissions whose bounded wait timed out (VERIFY, audit #430). */
    public static long oneShotWaitTimeouts() {
        return DEFAULT_SEAT.oneShotWaitTimeouts.get();
    }

    /** One-shot submissions whose bounded wait failed outright (VERIFY, audit #430). */
    public static long oneShotWaitFailures() {
        return DEFAULT_SEAT.oneShotWaitFailures.get();
    }

    /** The last closed attempt's tuple (frame:slot:site:epoch), or "none" (VERIFY). */
    public static String packClosedLast() {
        PackSeatState s = DEFAULT_SEAT;
        return s.packClosedLastSite == null ? "none"
                : s.packClosedLastFrame + ":" + s.packClosedLastSlot + ":"
                        + s.packClosedLastSite + ":" + s.packClosedLastEpoch;
    }

    /** The read port's raw recording truth at the last closed attempt (VERIFY). */
    public static boolean packClosedLastCmdRecording() {
        return DEFAULT_SEAT.packClosedLastCmdRecording;
    }

    /** Whether a pack is active in the built-in runtime (any instance). */
    public static boolean builtInPackActive() {
        return DEFAULT_SEAT.builtInPackActive;
    }

    /** R-323: whether the active pack disables vanilla weather splash particles ({@code weatherParticles = false}). */
    public static boolean shouldSuppressWeatherParticles() {
        return DEFAULT_SEAT.suppressWeatherParticles;
    }

    /** Opens the native frame seat for one frame (frame-owner integration point). */
    public static void beginNativeFrame(VulkanContext context, VkCommandBuffer cmd,
                                        ActiveRenderTargets swapchain,
                                        Function<VulkanContext, PackTerrainDriver> terrainDriverFactory,
                                        long frameId, int frameSlot,
                                        PackFrameSink sink) {
        PackSeatState s = DEFAULT_SEAT;
        synchronized (s) {
            if (s.nativeFrameOpen()) {
                s.seatsOverwritten.incrementAndGet();
            } else {
                s.seatsOpened.incrementAndGet();
            }
            s.seatEpoch.incrementAndGet();
            s.seatContext = context;
            s.seatCommandBuffer = cmd;
            s.seatSwapchain = swapchain;
            s.seatTerrainDriverFactory = terrainDriverFactory;
            s.seatFrameId = frameId;
            s.seatFrameSlot = frameSlot;
            s.seatSink = sink;
        }
    }

    private static void settleOutstandingAttempt(PackSeatState s) {
        PackActivationMachine m = s.reportedMachine;
        if (m != null) {
            m.attemptAbandoned(s.seatFrameId);
        }
    }

    /**
     * Closes the native frame seat opened by {@link #beginNativeFrame}, filing the
     * close under its {@code reason} in the lifetime census when a seat was actually
     * open.
     */
    public static void endNativeFrame(SeatCloseReason reason) {
        PackSeatState s = DEFAULT_SEAT;
        synchronized (s) {
            settleOutstandingAttempt(s);
            if (s.nativeFrameOpen()) {
                switch (reason) {
                    case BOUNDARY -> s.seatsClosedByBoundary.incrementAndGet();
                    case STALL -> s.seatsClosedByStall.incrementAndGet();
                    case ABANDON -> s.seatsClosedByAbandon.incrementAndGet();
                    case NEXT_BEGIN_GUARD -> s.seatsClosedByNextBeginGuard.incrementAndGet();
                }
            }
            if (s.seatSink != null) {
                s.seatSink.closePackWindow();
            }
            s.seatContext = null;
            s.seatCommandBuffer = null;
            s.seatSwapchain = null;
            s.seatTerrainDriverFactory = null;
            s.seatSink = null;
            s.seatCapture = null;
            s.seatAttemptDue = null;
            s.seatFrameSlot = -1;
        }
    }

    /**
     * Closes the pack window of the open seat without closing the seat itself (Q-B ruling).
     */
    public static void endPackWindow() {
        PackSeatState s = DEFAULT_SEAT;
        synchronized (s) {
            settleOutstandingAttempt(s);
            s.seatCapture = null;
            s.seatAttemptDue = null;
            if (s.seatSink != null) {
                s.seatSink.closePackWindow();
            }
        }
    }

    public static boolean nativeFrameOpen() {
        return DEFAULT_SEAT.nativeFrameOpen();
    }

    /** The swapchain targets of the open seat (null when no seat is open). */
    public static ActiveRenderTargets seatSwapchainTargets() {
        synchronized (DEFAULT_SEAT) {
            return DEFAULT_SEAT.seatSwapchain;
        }
    }

    /** The frame id of the open seat. */
    public static long seatFrameId() {
        synchronized (DEFAULT_SEAT) {
            return DEFAULT_SEAT.seatFrameId;
        }
    }

    public static void restampSeatFrameId(PackFrameSink sink, long endedFrameId,
                                          long currentFrameId) {
        PackSeatState s = DEFAULT_SEAT;
        synchronized (s) {
            if (sink != null && s.seatSink == sink && s.seatFrameId == endedFrameId) {
                s.seatFrameId = currentFrameId;
            }
        }
    }

    /** The frame slot of the open seat (-1 when no seat is open). */
    public static int seatFrameSlot() {
        synchronized (DEFAULT_SEAT) {
            return DEFAULT_SEAT.seatFrameSlot;
        }
    }

    public Lane2CaptureSession beginSeatedCapture() {
        PackFrameSink sink;
        long frameId;
        synchronized (seatState) {
            sink = seatState.seatSink;
            frameId = seatState.seatFrameId;
        }
        if (sink == null || compiledPack == null) {
            return null;
        }
        boolean attemptDue = machine.frameAttemptDue(frameId);
        synchronized (seatState) {
            seatState.seatAttemptDue = attemptDue;
        }
        if (!attemptDue) {
            return null;
        }
        Lane2CaptureSession session = sink.beginCapture(frameId);
        synchronized (seatState) {
            seatState.seatCapture = session;
        }
        return session;
    }

    /** The capture the HEAD opened for the seated frame, or null (the feeder's read). */
    public static Lane2CaptureSession seatCaptureSession() {
        synchronized (DEFAULT_SEAT) {
            return DEFAULT_SEAT.seatCapture;
        }
    }

    public boolean finishSeatedCapture(FrameContext ctx, PackFrameEnvironment env) {
        VulkanContext context;
        VkCommandBuffer cmd;
        Function<VulkanContext, PackTerrainDriver> factory;
        PackFrameSink sink;
        long frameId;
        int frameSlot;
        Lane2CaptureSession session;
        Boolean attemptDue;
        synchronized (seatState) {
            context = seatState.seatContext;
            cmd = seatState.seatCommandBuffer;
            factory = seatState.seatTerrainDriverFactory;
            sink = seatState.seatSink;
            frameId = seatState.seatFrameId;
            frameSlot = seatState.seatFrameSlot;
            session = seatState.seatCapture;
            attemptDue = seatState.seatAttemptDue;
            seatState.seatCapture = null;
            seatState.seatAttemptDue = null;
        }
        if (context == null || cmd == null || factory == null || env == null) {
            if (session != null && sink != null) {
                sink.settleCapture(frameId, false);
            }
            if (Boolean.TRUE.equals(attemptDue)) {
                ShaderLogger.LOGGER.warn("Shader pack '{}' seated frame {} failed without"
                                + " recording: the seat is incomplete (context {}, command"
                                + " buffer {}, terrain driver factory {}, environment {})",
                        activePackName, frameId,
                        context == null ? "missing" : "present",
                        cmd == null ? "missing" : "present",
                        factory == null ? "missing" : "present",
                        env == null ? "missing" : "present");
                machine.frameFailed(frameId);
            }
            return false;
        }
        if (session != null) {
            session.seal();
        }
        noteSeatConsumption(seatState, sink, frameId, frameSlot);
        boolean recorded = false;
        boolean due = attemptDue != null ? attemptDue : machine.frameAttemptDue(frameId);
        boolean recordingBegun = false;
        String recordingRefusal = null;
        if (due) {
            if (sink == null || sink.beginPackRecording(frameId)) {
                recordingBegun = true;
            } else {
                recordingRefusal = sink.lastPackRecordingRejection();
            }
        }
        if (recordingBegun) {
            try {
                recorded = recordFrame(context, cmd, ctx, env, factory, frameId, frameSlot);
            } finally {
                if (sink != null) {
                    sink.endPackRecording();
                }
            }
        } else if (due) {
            ShaderLogger.LOGGER.warn("Shader pack '{}' seated frame {} failed without"
                            + " recording: beginPackRecording refused ({})",
                    activePackName, frameId,
                    recordingRefusal != null ? recordingRefusal : "the sink gave no reason");
            machine.frameFailed(frameId);
        }
        boolean success = recorded && executor != null && executor.lastFrameFinalCompleted();
        if (session != null && sink != null) {
            sink.settleCapture(frameId, success);
        }
        if (success && sink != null) {
            sink.promote(frameId);
        }
        return recorded;
    }

    private static void noteSeatConsumption(PackSeatState s, PackFrameSink sink,
                                            long frameId, int frameSlot) {
        s.seatsConsumed.incrementAndGet();
        PackFrameSink.SeatBufferRead read = sink == null ? null : sink.seatBufferState(frameId, frameSlot);
        if (read == null) {
            return;
        }
        if (read.currentFrameId() != frameId) {
            s.seatsConsumedStale.incrementAndGet();
        }
        if (!read.recording()) {
            s.packClosedAttempts.incrementAndGet();
            s.packClosedLastFrame = frameId;
            s.packClosedLastSlot = frameSlot;
            s.packClosedLastSite = "pack-seat";
            s.packClosedLastEpoch = s.seatEpoch.get();
            s.packClosedLastCmdRecording = read.recording();
        }
    }

    private static int shadowExtentOf(CompiledShaderPack compiled) {
        try {
            ShaderPack source = compiled.sourcePack();
            var programSet = source.getProgramSet(compiled.dimensionName());
            return programSet.getPackDirectives().getShadowDirectives().getResolution();
        } catch (RuntimeException e) {
            // The fallback value stays, but the failure is named, not swallowed
            // (Q-3: this reader silently pinned every pack to the overworld's
            // directives and hid the reason whenever it threw).
            ShaderLogger.LOGGER.warn(
                    "Failed to read shadow resolution for dimension '{}', falling back to 2048",
                    compiled.dimensionName(), e);
            return 2048;
        }
    }

    /** What may happen to a one-shot submission's fence and command pool after its bounded wait. */
    enum OneShotWaitDisposition {
        /** The wait confirmed completion: destroy both on the spot, as the submitter always did. */
        DESTROY,
        /**
         * The wait timed out: the submission may still be in flight, so destroying now would
         * break VUID-vkDestroyFence-fence-01120 / VUID-vkDestroyCommandPool-commandPool-00041.
         * The destruction is retired to the context's deferred list instead; it runs once a
         * later submission sequence confirms, and same-queue ordering means the one-shot has
         * completed by then.
         */
        RETIRE,
        /**
         * The wait reported an error (device lost, or another failure): the device side is
         * gone or its state is unknown, so nothing is destroyed and nothing is queued - the
         * handles die with the device, the safe abandonment the device-lost paths already use.
         */
        ABANDON
    }

    /**
     * The one-shot wait rule (audit #430): only a confirmed completion earns an immediate
     * destroy. A timeout retires the destruction; any error abandons the handles.
     */
    static OneShotWaitDisposition facet$oneShotWaitDisposition(int waitResult) {
        if (waitResult == VK_SUCCESS) {
            return OneShotWaitDisposition.DESTROY;
        }
        if (waitResult == org.lwjgl.vulkan.VK10.VK_TIMEOUT) {
            return OneShotWaitDisposition.RETIRE;
        }
        return OneShotWaitDisposition.ABANDON;
    }

    /** A one-shot submitter over the context's queue, for activation-time uploads. */
    public static PackSubmitter oneShotSubmitter(VulkanContext context) {
        return (label, recorder) -> {
            org.lwjgl.vulkan.VkDevice device = context.device();
            long pool = 0L;
            long fence = 0L;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkCommandPoolCreateInfo poolInfo = VkCommandPoolCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO)
                        .queueFamilyIndex(context.queueFamilyIndex())
                        .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT);
                java.nio.LongBuffer handle = stack.mallocLong(1);
                if (vkCreateCommandPool(device, poolInfo, null, handle) != VK_SUCCESS) {
                    throw new IllegalStateException("vkCreateCommandPool failed for " + label);
                }
                pool = handle.get(0);

                VkCommandBufferAllocateInfo allocInfo = VkCommandBufferAllocateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                        .commandPool(pool)
                        .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                        .commandBufferCount(1);
                org.lwjgl.PointerBuffer cmdPointer = stack.mallocPointer(1);
                if (vkAllocateCommandBuffers(device, allocInfo, cmdPointer) != VK_SUCCESS) {
                    throw new IllegalStateException("vkAllocateCommandBuffers failed for " + label);
                }
                VkCommandBuffer cmd = new VkCommandBuffer(cmdPointer.get(0), device);

                VkCommandBufferBeginInfo beginInfo = VkCommandBufferBeginInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO)
                        .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
                if (vkBeginCommandBuffer(cmd, beginInfo) != VK_SUCCESS) {
                    throw new IllegalStateException("vkBeginCommandBuffer failed for " + label);
                }
                recorder.accept(cmd);
                if (vkEndCommandBuffer(cmd) != VK_SUCCESS) {
                    throw new IllegalStateException("vkEndCommandBuffer failed for " + label);
                }

                VkFenceCreateInfo fenceInfo = VkFenceCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_FENCE_CREATE_INFO);
                if (vkCreateFence(device, fenceInfo, null, handle) != VK_SUCCESS) {
                    throw new IllegalStateException("vkCreateFence failed for " + label);
                }
                fence = handle.get(0);

                VkSubmitInfo submitInfo = VkSubmitInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                        .pCommandBuffers(cmdPointer);
                if (vkQueueSubmit(context.queue(), submitInfo, fence) != VK_SUCCESS) {
                    throw new IllegalStateException("vkQueueSubmit failed for " + label);
                }
                // The wait's result decides what the finally may destroy (audit #430): the
                // old shape ignored it and destroyed the fence and pool on a timeout, while
                // the submission was still in flight. A timeout retires the destruction to
                // the context's deferred list; an error abandons the handles to the device
                // teardown. Both outcomes are counted, never silent.
                int waitResult = vkWaitForFences(device, handle, true, 30_000_000_000L);
                switch (facet$oneShotWaitDisposition(waitResult)) {
                    case DESTROY -> {
                        // Confirmed complete: the finally destroys, as before.
                    }
                    case RETIRE -> {
                        DEFAULT_SEAT.oneShotWaitTimeouts.incrementAndGet();
                        ShaderLogger.LOGGER.warn(
                                "One-shot submission '{}' timed out after 30s; retiring its fence"
                                        + " and command pool instead of destroying them in flight",
                                label);
                        final long retiredFence = fence;
                        final long retiredPool = pool;
                        context.facet$retireCleanup("pack.oneshot.timeout", () -> {
                            vkDestroyFence(device, retiredFence, null);
                            vkDestroyCommandPool(device, retiredPool, null);
                        });
                        fence = 0L;
                        pool = 0L;
                    }
                    case ABANDON -> {
                        DEFAULT_SEAT.oneShotWaitFailures.incrementAndGet();
                        ShaderLogger.LOGGER.warn(
                                "One-shot submission '{}': vkWaitForFences returned {}; abandoning"
                                        + " its fence and command pool to the device teardown",
                                label, waitResult);
                        fence = 0L;
                        pool = 0L;
                    }
                }
            } finally {
                if (fence != 0L) {
                    vkDestroyFence(device, fence, null);
                }
                if (pool != 0L) {
                    vkDestroyCommandPool(device, pool, null);
                }
            }
        };
    }
}
