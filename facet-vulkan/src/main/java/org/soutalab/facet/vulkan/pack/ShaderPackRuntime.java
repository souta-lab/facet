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

    /** The machine the verification summary reads; the process has one live runtime. */
    private static volatile PackActivationMachine reportedMachine;

    /**
     * Listeners registered through {@link #addTransitionListener} - the user-facing
     * seats (the forge side's chat notification). Forwarded to after the built-in
     * log line, each guarded: a broken user listener must never take the frame
     * path down with it, the same doctrine the runtime keeps for broken packs.
     */
    private final List<PackActivationMachine.TransitionListener> userListeners =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    public ShaderPackRuntime(Path shaderpacksRoot) {
        this.shaderpacksRoot = shaderpacksRoot;
        this.machine = new PackActivationMachine((packName, from, to, reason, failures, frame) -> {
            builtInPackActive = to == PackActivationMachine.State.ACTIVE;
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
        reportedMachine = this.machine;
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
            machine.compileFailed(packName, seatFrameId);
            ShaderLogger.LOGGER.warn("Failed to open shader pack '{}'", packName, e);
            return false;
        }
        if (shadersRoot == null || !Files.isDirectory(shadersRoot)) {
            closeQuietly(zipSystem);
            machine.compileFailed(packName, seatFrameId);
            ShaderLogger.LOGGER.warn("Shader pack '{}' has no shaders/ directory at {}",
                    packName, packEntry);
            return false;
        }
        try {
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
            machine.activated(packName, seatFrameId);
            ShaderLogger.LOGGER.info("Activated shader pack '{}': {} ordered passes, {} render targets",
                    packName, compiled.executionPlan().passes().size(),
                    compiled.executionPlan().renderTargets().size());
            return true;
        } catch (IOException | RuntimeException e) {
            machine.compileFailed(packName, seatFrameId);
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
        machine.cleared(seatFrameId);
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
        PackActivationMachine m = reportedMachine;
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
                // The seat lifetime census (diagnosis section 7.3): a close the
                // next frame's begin had to issue (nextBeginGuard > 0) is the direct
                // detection of a seat that outlived its own frame, and a stale
                // consumption is a seat recorded into a later frame than its own.
                + " seatsOpened=" + seatsOpened.get()
                + " seatsClosed=[boundary=" + seatsClosedByBoundary.get()
                + " stall=" + seatsClosedByStall.get()
                + " abandon=" + seatsClosedByAbandon.get()
                + " nextBeginGuard=" + seatsClosedByNextBeginGuard.get()
                + " overwritten=" + seatsOverwritten.get() + "]"
                + " seatsConsumed=" + seatsConsumed.get()
                + " seatsConsumedStale=" + seatsConsumedStale.get()
                + " oneShotWaitTimeouts=" + oneShotWaitTimeouts.get()
                + " oneShotWaitFailures=" + oneShotWaitFailures.get()
                // The Wave 4 exposure slice (smoke pack section 4): the forge
                // seat's swallowed world-pass-end failures, read from the core
                // registry they are counted into, and the centre-depth
                // publication seat's current value.
                + " worldPassEndFailures=" + WorldPassEndFailures.count()
                + " packCenterDepthSmooth=" + PackCenterDepthSampler.lastPublishedValue()
                // The fallback census (symptom-5 discrimination): how many image
                // bindings the executor answered with the 1x1 white fallback,
                // split by why - an environment-owned name supplied nothing
                // (nullSupply) is the terrain gtexture's live hypothesis - and
                // the first frame that fell.
                // The PBR companion supply: which atlas the stitch-time offer
                // belongs to and how many sprites carried each companion kind -
                // the reading that separates "the pack declares PBR" from "the
                // renderer actually has the atlas's _n/_s data".
                + " packPbrCompanions=" + AtlasPbrCompanionSource.supplySummary()
                + " packFallbacks=" + PackTextures.fallbackTotal()
                + " packFallbackNullSupply=" + PackTextures.fallbackNullSupply()
                + " packFallbackNameUnresolved=" + PackTextures.fallbackNameUnresolved()
                + " packFallbackOther=" + PackTextures.fallbackOther()
                + " packFallbackFirstFrame=" + PackTextures.fallbackFirstFrame()
                // The raw-refusal census (bug hunt 9, BH9-1): raw custom
                // textures whose declared shape cannot be materialised are
                // answered with the fallback too, but each refusal is counted
                // here under its name with its reason - never silently.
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

    // ---- The native frame seat ------------------------------------------------------
    // Opened by the frame owner (the S3-b FrameCoordinator) for the duration of one frame.
    // The seat lives here, not in the forge module: forge122 sees this module's classes but
    // not its LWJGL dependency, so no forge-side signature may name VkCommandBuffer.

    private static VulkanContext seatContext;
    private static VkCommandBuffer seatCommandBuffer;
    private static ActiveRenderTargets seatSwapchain;
    private static Function<VulkanContext, PackTerrainDriver> seatTerrainDriverFactory;
    /** The frame owner's promotion sink (Q-B ruling): called after a seated recording
     *  succeeded with its final not skipped, and closed on every seat exit path. */
    private static PackFrameSink seatSink;
    private static long seatFrameId;
    /** The seat's frame slot; -1 is the sentinel for "no seat open" (unlike the frame id,
     *  the slot has no sentinel convention of its own, so this class defines one). */
    private static int seatFrameSlot = -1;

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

    // The seat lifetime census and R-111's fifth seat (the pack seat's closed-attempt
    // census), all observation only: the counters never gate, skip or alter a recording.
    // A close counts only when a seat was actually open - the boundary issues its close
    // for seat-less frames too, and counting those would inflate the reasons into noise.
    private static final AtomicLong seatsOpened = new AtomicLong();
    private static final AtomicLong seatsOverwritten = new AtomicLong();
    private static final AtomicLong seatsClosedByBoundary = new AtomicLong();
    private static final AtomicLong seatsClosedByStall = new AtomicLong();
    private static final AtomicLong seatsClosedByAbandon = new AtomicLong();
    private static final AtomicLong seatsClosedByNextBeginGuard = new AtomicLong();
    private static final AtomicLong seatsConsumed = new AtomicLong();
    private static final AtomicLong seatsConsumedStale = new AtomicLong();
    /** The seat generation: one per {@link #beginNativeFrame}, the pack tuple's epoch -
     *  the pack side's counterpart of the recorder's recordingEpoch (R-111). */
    private static final AtomicLong seatEpoch = new AtomicLong();
    private static final AtomicLong packClosedAttempts = new AtomicLong();
    /** One-shot submissions whose bounded wait timed out, and whose wait failed outright
     *  (audit #430): the two outcomes under which the fence and pool must not be destroyed
     *  on the spot. Observation only - the disposition itself lives in
     *  {@link #facet$oneShotWaitDisposition(int)}. */
    private static final AtomicLong oneShotWaitTimeouts = new AtomicLong();
    private static final AtomicLong oneShotWaitFailures = new AtomicLong();
    private static volatile long packClosedLastFrame;
    private static volatile int packClosedLastSlot;
    private static volatile String packClosedLastSite;
    private static volatile long packClosedLastEpoch;
    private static volatile boolean packClosedLastCmdRecording;

    /** Seated recordings the executor was handed a non-recording buffer for (VERIFY). */
    public static long packClosedAttempts() {
        return packClosedAttempts.get();
    }

    /** One-shot submissions whose bounded wait timed out (VERIFY, audit #430). */
    public static long oneShotWaitTimeouts() {
        return oneShotWaitTimeouts.get();
    }

    /** One-shot submissions whose bounded wait failed outright (VERIFY, audit #430). */
    public static long oneShotWaitFailures() {
        return oneShotWaitFailures.get();
    }

    /** The last closed attempt's tuple (frame:slot:site:epoch), or "none" (VERIFY). */
    public static String packClosedLast() {
        return packClosedLastSite == null ? "none"
                : packClosedLastFrame + ":" + packClosedLastSlot + ":"
                        + packClosedLastSite + ":" + packClosedLastEpoch;
    }

    /** The read port's raw recording truth at the last closed attempt (VERIFY). */
    public static boolean packClosedLastCmdRecording() {
        return packClosedLastCmdRecording;
    }

    /**
     * Whether the built-in pack runtime currently has a pack active, visible to the
     * frame machinery without an instance handle: the present-image borrow gate reads
     * it to keep the direct-present borrow for built-in pack frames (the executor's
     * intermediates live on its own slab and its final pass writes only the swapchain
     * image), where the external-pack probe's bypass was written for a path whose
     * passes sample the frame colour (D7 seat ruling, NEON 2026-11-28).
     */
    private static volatile boolean builtInPackActive;

    /** Whether a pack is active in the built-in runtime (any instance). */
    public static boolean builtInPackActive() {
        return builtInPackActive;
    }

    /** Opens the native frame seat for one frame (frame-owner integration point). */
    public static synchronized void beginNativeFrame(VulkanContext context, VkCommandBuffer cmd,
                                                     ActiveRenderTargets swapchain,
                                                     Function<VulkanContext, PackTerrainDriver> terrainDriverFactory,
                                                     long frameId, int frameSlot,
                                                     PackFrameSink sink) {
        // The lifetime census' opening half: a begin over a seat that was never
        // closed is an overwrite (the leak guard at the frame head normally closes
        // the escapee first and files it under NEXT_BEGIN_GUARD instead).
        if (nativeFrameOpen()) {
            seatsOverwritten.incrementAndGet();
        } else {
            seatsOpened.incrementAndGet();
        }
        seatEpoch.incrementAndGet();
        seatContext = context;
        seatCommandBuffer = cmd;
        seatSwapchain = swapchain;
        seatTerrainDriverFactory = terrainDriverFactory;
        seatFrameId = frameId;
        seatFrameSlot = frameSlot;
        seatSink = sink;
    }

    /**
     * The T1-5e backstop: an attempt the seated HEAD granted but no settle ever
     * reached (the world pass died between its head and its return, or the frame
     * was abandoned) is settled as abandoned at the frame's exit paths - the pack
     * window close and the native-frame close both call this. The machine's own
     * outstanding flag makes it a no-op for a normally settled frame, so the two
     * call sites can never double-count. The process has one live runtime, whose
     * machine is {@link #reportedMachine}.
     */
    private static void settleOutstandingAttempt() {
        PackActivationMachine m = reportedMachine;
        if (m != null) {
            m.attemptAbandoned(seatFrameId);
        }
    }

    /**
     * Closes the native frame seat opened by {@link #beginNativeFrame}, filing the
     * close under its {@code reason} in the lifetime census when a seat was actually
     * open. Callers on seat-less paths (the boundary's unconditional finally above
     * all) pass their reason all the same; it simply counts nothing there.
     */
    public static synchronized void endNativeFrame(SeatCloseReason reason) {
        settleOutstandingAttempt();
        if (nativeFrameOpen()) {
            switch (reason) {
                case BOUNDARY -> seatsClosedByBoundary.incrementAndGet();
                case STALL -> seatsClosedByStall.incrementAndGet();
                case ABANDON -> seatsClosedByAbandon.incrementAndGet();
                case NEXT_BEGIN_GUARD -> seatsClosedByNextBeginGuard.incrementAndGet();
            }
        }
        // The pack window closes on every native-frame exit path (Q-B ruling): a frame
        // that ends here - normally, by refusal or by failure - never leaves a window
        // open behind it.
        if (seatSink != null) {
            seatSink.closePackWindow();
        }
        seatContext = null;
        seatCommandBuffer = null;
        seatSwapchain = null;
        seatTerrainDriverFactory = null;
        seatSink = null;
        seatCapture = null;
        seatAttemptDue = null;
        seatFrameSlot = -1;
    }

    /**
     * Closes the pack window of the open seat without closing the seat itself (Q-B
     * ruling): the world pass' return path - the forge mixin calls this through
     * {@code ShaderPackAccess.onWorldPassEnd} - so the window spans exactly the world
     * pass, while the seat (and its frame) lives on to the frame's own end.
     */
    public static synchronized void endPackWindow() {
        // Settle a granted attempt whose return seat never ran before the seat
        // references are dropped (T1-5e backstop; a no-op when already settled).
        settleOutstandingAttempt();
        // A capture reference left by a pass whose return never ran is dropped here;
        // the sink's own backstop has already settled that capture as failed.
        seatCapture = null;
        seatAttemptDue = null;
        if (seatSink != null) {
            seatSink.closePackWindow();
        }
    }

    public static synchronized boolean nativeFrameOpen() {
        return seatContext != null && seatCommandBuffer != null;
    }

    /** The swapchain targets of the open seat (null when no seat is open). */
    public static synchronized ActiveRenderTargets seatSwapchainTargets() {
        return seatSwapchain;
    }

    /** The frame id of the open seat. */
    public static synchronized long seatFrameId() {
        return seatFrameId;
    }

    /**
     * Re-stamps the open seat to its frame's post-snapshot identity (diagnosis
     * T0-1). The seat opens at the world pass' head under the coordinator's
     * pre-advance frame id, but the camera boundary advances that counter
     * inside the same frame, and every consumer at the pass' return - the
     * recording gate, the promotion, the present correspondence - reads the
     * post-advance id. The frame owner calls this at the advance, in the same
     * step, so the seat carries the one identity the rest of the frame uses.
     * A seat held by another sink, or stamped for any other frame, is not
     * this advance's to rename and is left exactly as it is.
     */
    public static synchronized void restampSeatFrameId(PackFrameSink sink, long endedFrameId,
                                                       long currentFrameId) {
        if (sink != null && seatSink == sink && seatFrameId == endedFrameId) {
            seatFrameId = currentFrameId;
        }
    }

    /** The frame slot of the open seat (-1 when no seat is open). */
    public static synchronized int seatFrameSlot() {
        return seatFrameSlot;
    }

    /** The open Lane 2 capture of the seated frame (the HEAD/RETURN split's hand-off). */
    private static Lane2CaptureSession seatCapture;
    // Nullable when the seat opened after HEAD and only RETURN observes it.
    private static Boolean seatAttemptDue;

    /**
     * The HEAD of the Lane2Windows wiring (Sol ruling): at the world pass' head -
     * after the selection sync the caller already ran - this checks only that a pack
     * frame is due and executable, and opens the Lane 2 capture on the sink. The
     * frame's template stays FIXED_FOUR_STAGE; nothing is recorded here. The world
     * pass that follows captures its main-target draw inputs into the returned
     * session instead of drawing them.
     *
     * @return the open capture session, or null when no capture opens this pass
     *         (no seat, no compiled pack, no attempt due, or the sink refused) -
     *         the pass then renders exactly as a pack-less frame
     */
    public Lane2CaptureSession beginSeatedCapture() {
        PackFrameSink sink;
        long frameId;
        synchronized (ShaderPackRuntime.class) {
            sink = seatSink;
            frameId = seatFrameId;
        }
        if (sink == null || compiledPack == null) {
            return null;
        }
        boolean attemptDue = machine.frameAttemptDue(frameId);
        synchronized (ShaderPackRuntime.class) {
            seatAttemptDue = attemptDue;
        }
        if (!attemptDue) {
            return null;
        }
        Lane2CaptureSession session = sink.beginCapture(frameId);
        synchronized (ShaderPackRuntime.class) {
            seatCapture = session;
        }
        return session;
    }

    /** The capture the HEAD opened for the seated frame, or null (the feeder's read). */
    public static synchronized Lane2CaptureSession seatCaptureSession() {
        return seatCapture;
    }

    /**
     * The RETURN of the Lane2Windows wiring: seals the capture the HEAD opened,
     * records the pack frame from the open native seat with the capture feeding its
     * Lane 2 windows, settles the capture on the recording's outcome, and promotes
     * only on success. The promotion of the Q-B ruling, unchanged in substance: only
     * a frame that was actually recorded AND whose final stage completed is
     * promoted - a failed or final-skipped frame settles its capture as failed (the
     * held work replays through the fixed path) and is drawn honestly as the vanilla
     * frame it is.
     *
     * @return true when a pack frame was recorded; false when no seat is open
     */
    public boolean finishSeatedCapture(FrameContext ctx, PackFrameEnvironment env) {
        VulkanContext context;
        VkCommandBuffer cmd;
        Function<VulkanContext, PackTerrainDriver> factory;
        PackFrameSink sink;
        long frameId;
        int frameSlot;
        Lane2CaptureSession session;
        Boolean attemptDue;
        synchronized (ShaderPackRuntime.class) {
            context = seatContext;
            cmd = seatCommandBuffer;
            factory = seatTerrainDriverFactory;
            sink = seatSink;
            frameId = seatFrameId;
            frameSlot = seatFrameSlot;
            session = seatCapture;
            attemptDue = seatAttemptDue;
            seatCapture = null;
            seatAttemptDue = null;
        }
        if (context == null || cmd == null || factory == null || env == null) {
            if (session != null && sink != null) {
                // No recording can happen: the capture settles as failed so its held
                // work is consumed through the fixed path, never stranded.
                sink.settleCapture(frameId, false);
            }
            if (Boolean.TRUE.equals(attemptDue)) {
                // A due attempt that cannot record is a failure the record must
                // show: name the missing seat parts instead of letting the frame
                // fall into backoff silently (diagnosis seat C).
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
        // The seat census' consumption point (diagnosis section 7.3): this is the
        // one place the seated buffer is handed to the executor, so the lifetime
        // counters and R-111's fifth seat read here - observation only, the
        // recording below runs exactly as it would without the census.
        noteSeatConsumption(sink, frameId, frameSlot);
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
            // The gate refused the seated frame: warn with the sink's reason
            // before the failure settles. This branch used to be silent, and
            // the silence is what made one screenshot-moment backoff cost a
            // diagnosis of its own (diagnosis seat C).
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

    /**
     * Counts one seat consumption and, when the sink can read, judges it: a
     * consumption whose seat frame is no longer the sink's current frame is stale
     * (the seat outlived its own frame into this one), and a consumption whose
     * buffer the canonical tracker no longer reports as recording is a closed
     * attempt - R-111's fifth seat, filed with the same tuple shape as the span
     * writers' (frame:slot:site:epoch). A sink that returns no read leaves the
     * consumption counted and both judgements unmade.
     */
    private static void noteSeatConsumption(PackFrameSink sink, long frameId, int frameSlot) {
        seatsConsumed.incrementAndGet();
        PackFrameSink.SeatBufferRead read = sink == null ? null : sink.seatBufferState(frameId, frameSlot);
        if (read == null) {
            return;
        }
        if (read.currentFrameId() != frameId) {
            seatsConsumedStale.incrementAndGet();
        }
        if (!read.recording()) {
            packClosedAttempts.incrementAndGet();
            packClosedLastFrame = frameId;
            packClosedLastSlot = frameSlot;
            packClosedLastSite = "pack-seat";
            packClosedLastEpoch = seatEpoch.get();
            packClosedLastCmdRecording = read.recording();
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
                        oneShotWaitTimeouts.incrementAndGet();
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
                        oneShotWaitFailures.incrementAndGet();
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
