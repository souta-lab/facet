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
import org.soutalab.facet.core.shader.PackExecutionPlan;
import org.soutalab.facet.core.shader.PackTerrainDriver;
import org.soutalab.facet.core.shader.WorldPassEndFailures;
import org.soutalab.facet.shader.ShaderLogger;
import org.soutalab.facet.shader.uniforms.ShaderFrameState;
import org.soutalab.facet.shader.compiler.FacetPackCompiler;
import org.soutalab.facet.shader.compiler.CompiledShaderPack;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;
import org.soutalab.facet.shader.shaderpack.DimensionId;
import org.soutalab.facet.shader.shaderpack.ShaderPack;
import org.soutalab.facet.shader.texture.AtlasPbrCompanionSource;
import org.soutalab.facet.shader.shaderpack.discovery.ShaderpackDirectoryManager;
import org.soutalab.facet.shader.shaderpack.option.OptionSet;
import org.soutalab.facet.shader.shaderpack.option.menu.OptionMenuContainer;
import org.soutalab.facet.shader.shaderpack.option.values.OptionValues;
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
 * menu edits and the applied/persisted overrides the active pack was compiled with.
 * Automatic recompiles (dimension change, file-change retry, reload) compile only the
 * applied/persisted values; pending menu edits stay pending untouched until an explicit
 * {@link #applyPendingOptions()}, which commits them as the applied set and recompiles.
 */
public final class ShaderPackRuntime {

    /** Frames in flight the executor rings its per-frame state over. */
    public static final int FRAMES_IN_FLIGHT = org.soutalab.facet.vulkan.FrameSubmissionScheduler.FRAME_SLOTS;

    /**
     * Stage 1 pipelined pack recording probe
     * ({@code -Dfacet.debug.probes=facet.vulkan.packWorkerStage1}, default OFF).
     * When OFF, zero worker threads are spawned and the existing synchronous pack recording path
     * is completely untouched.
     */
    private static final boolean PACK_WORKER_STAGE1 =
            !org.soutalab.facet.core.DebugProps.bool("facet.vulkan.disablePackWorker");

    public static boolean packWorkerStage1Enabled() {
        return PACK_WORKER_STAGE1;
    }

    private PackRenderWorker packWorker;
    // Stage 1 one-frame pipeline state: the previous frame's in-flight worker ticket and its
    // main-thread prepared seat, joined and committed at the next finishSeatedCapture.
    private PackRenderWorker.Ticket pendingPackTicket;
    private PackFrameBracket.PreparedSeat pendingPreparedSeat;
    private PackFrameSink pendingPackSink;
    private long pendingPackMainStartNanos;

    private final Path shaderpacksRoot;
    /**
     * Per-slot frozen frame states for the pipelined packet path (#1822 alloc8): the live
     * pack state is copied into the slot's own instance via {@code copyInto} instead of a
     * fresh {@code deepCopy()} (28 objects) every frame. A slot's instance is only reused
     * when no worker ticket still owns it: {@link #frozenFrameState} joins the slot's
     * recorded owner ticket before handing the state back for the next copy, so an
     * unresolved deferred or pending worker never sees its packet's state overwritten
     * mid-flight.
     */
    private final ShaderFrameState[] frozenFrameStates = new ShaderFrameState[FRAMES_IN_FLIGHT];
    /** Worker ticket that last owned each slot's frozen state, null once joined. */
    private final PackRenderWorker.Ticket[] frozenStateOwnerTickets =
            new PackRenderWorker.Ticket[FRAMES_IN_FLIGHT];

    private ShaderFrameState frozenFrameState(int frameSlot) {
        int idx = Math.floorMod(frameSlot, frozenFrameStates.length);
        joinFrozenStateOwner(idx);
        ShaderFrameState frozen = frozenFrameStates[idx];
        if (frozen == null) {
            frozen = new ShaderFrameState();
            frozenFrameStates[idx] = frozen;
        }
        return frozen;
    }

    /**
     * Waits for the worker ticket still owning {@code idx}'s frozen frame state, if any.
     * The slot's state may not be copied over while the worker is reading its packet.
     */
    private void joinFrozenStateOwner(int idx) {
        PackRenderWorker.Ticket owner = frozenStateOwnerTickets[idx];
        if (owner == null) {
            return;
        }
        while (!owner.isDone()) {
            owner.await();
        }
        frozenStateOwnerTickets[idx] = null;
    }

    /** Records which worker ticket owns {@code frameSlot}'s frozen frame state. */
    private void ownFrozenState(int frameSlot, PackRenderWorker.Ticket ticket) {
        frozenStateOwnerTickets[Math.floorMod(frameSlot, frozenStateOwnerTickets.length)] = ticket;
    }

    /** Releases the slot ownership of {@code ticket} once its outcome has been joined. */
    private void releaseFrozenState(int frameSlot, PackRenderWorker.Ticket ticket) {
        int idx = Math.floorMod(frameSlot, frozenStateOwnerTickets.length);
        if (frozenStateOwnerTickets[idx] == ticket) {
            frozenStateOwnerTickets[idx] = null;
        }
    }
    private java.util.function.Supplier<PackLoadProgress> progress = () -> null;

    public void setLoadProgress(java.util.function.Supplier<PackLoadProgress> progress) {
        this.progress = progress;
    }

    private final FacetPackCompiler compiler = new FacetPackCompiler();
    private final Map<String, String> pendingOptionValues = new LinkedHashMap<>();
    /**
     * The applied/persisted option overrides automatic recompiles compile from.
     * Null until seeded by {@link #resetOptionValues(Map)} or by the first
     * successful compile (a direct activation without a persisted seed uses the
     * pending map as its baseline and snapshots the compiled result here).
     */
    private Map<String, String> appliedOptionOverrides;
    /** (pack, option) pairs whose dropped null override was already warned about. */
    static final java.util.Set<String> NULL_OVERRIDE_WARNED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** (pack, option) pairs whose stale saved override was already warned about. */
    static final java.util.Set<String> STALE_OVERRIDE_WARNED =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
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
    /**
     * The dimension whose recompile failed (#6881), or null when no dimension
     * failure is pending. Set only by {@link #noteDimension(String)} and
     * {@link #retryFailedDimension(String)}; cleared by a successful activation,
     * {@link #deactivate()} (pack switch / packs off) and explicit option apply.
     * When the world moves to another dimension this lets the runtime reactivate
     * the selected pack without polling the same failing dimension.
     */
    private String failedDimensionName;
    private PackFrameExecutor executor;
    /** The device the live executor was built on; its destruction is retired against it. */
    private long executorDevice;
    /** Frame attempts of the current activation, and the attempt the fault injection fires on. */
    private long frameAttempts;
    private int faultInjectAt;

    /**
     * The frame attempt the {@code facet.vulkan.packFaultInject} fault fires
     * on, from the raw property value: unset or unrecognised resolves to 0
     * (never fires) and a negative value clamps to 0, exactly as the old
     * {@code Integer.getInteger} read did - but through
     * {@code DebugProps.parseInt}, the tree's numeric grammar, so an
     * ASCII-padded value counts instead of silently disarming the injection.
     */
    static int faultInjectAtFromProperty(String raw) {
        return Math.max(0, org.soutalab.facet.core.DebugProps.parseInt(raw, 0));
    }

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
        /** True when the active pack draws entities into a shadow map of its own. */
        volatile boolean suppressVanillaEntityShadows;

        VulkanContext seatContext;
        VkCommandBuffer seatCommandBuffer;
        ActiveRenderTargets seatSwapchain;
        Function<VulkanContext, PackTerrainDriver> seatTerrainDriverFactory;
        PackFrameSink seatSink;
        long seatFrameId;
        int seatFrameSlot = -1;
        Lane2CaptureSession seatCapture;
        Boolean seatAttemptDue;
        /** The thread that runs the world pass; only it may finish the pack frame early. */
        Thread passThread;
        /** Records the running pass' pack frame now (the forge side owns the environment build). */
        volatile Runnable earlyPassFinisher;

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
            this.seatState.suppressVanillaEntityShadows = active && pack != null
                    && pack.terrainPrograms().hasShadowPass()
                    && drawsEntitiesIntoItsShadowMap(pack.executionPlan());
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

    /** How long a scan of the shaderpacks folder is reused: one screen draw asks for the list several times. */
    private static final long PACK_LIST_TTL_NANOS = 1_000_000_000L;

    private final Object packListLock = new Object();
    private List<String> cachedPacks;
    private long cachedPacksAtNanos;
    private java.util.function.LongSupplier packListClock = System::nanoTime;
    private int packListScans;

    /**
     * The pack names the directory manager finds under the root (folders and zips). A scan walks every
     * pack folder and opens every zip, and the settings screen asks for the list several times per
     * frame, so the result is reused for {@link #PACK_LIST_TTL_NANOS} and re-read after
     * {@link #invalidateAvailablePacks()} (screen open, pack select or deactivate).
     */
    public List<String> availablePacks() {
        synchronized (packListLock) {
            long now = packListClock.getAsLong();
            if (cachedPacks != null && now - cachedPacksAtNanos < PACK_LIST_TTL_NANOS) {
                return cachedPacks;
            }
            List<String> scanned = scanAvailablePacks();
            cachedPacks = scanned;
            cachedPacksAtNanos = now;
            return scanned;
        }
    }

    /** Drops the cached pack list so the next {@link #availablePacks()} scans the folder again. */
    public void invalidateAvailablePacks() {
        synchronized (packListLock) {
            cachedPacks = null;
        }
    }

    /** Test seam: the clock the pack-list cache reads, and how many folder scans have run. */
    void setPackListClockForTest(java.util.function.LongSupplier clock) {
        synchronized (packListLock) {
            this.packListClock = clock;
            this.cachedPacks = null;
        }
    }

    int packListScansForTest() {
        synchronized (packListLock) {
            return packListScans;
        }
    }

    private List<String> scanAvailablePacks() {
        packListScans++;
        if (shaderpacksRoot == null || !Files.isDirectory(shaderpacksRoot)) {
            return List.of();
        }
        ShaderpackDirectoryManager manager = new ShaderpackDirectoryManager(shaderpacksRoot);
        try {
            List<String> names = new ArrayList<>(manager.enumerate());
            names.sort(String::compareToIgnoreCase);
            return java.util.Collections.unmodifiableList(names);
        } catch (IOException e) {
            ShaderLogger.LOGGER.warn("Failed to enumerate shader packs: {}", e.toString());
            return List.of();
        }
    }

    public boolean isPackValid(String packName) {
        Path candidate = resolvePackEntry(packName);
        return candidate != null
                && new ShaderpackDirectoryManager(shaderpacksRoot).isValidShaderpack(candidate);
    }

    private Path resolvePackEntry(String packName) {
        return resolvePackEntry(shaderpacksRoot, packName);
    }

    /**
     * The on-disk entry for a configured pack name under {@code shaderpacksRoot},
     * or null when the name is not a single segment under that root or an
     * existing entry resolves outside the root's real path. Shared with the
     * directory manager and the forge retry fingerprint so activation, listing
     * and fingerprinting use the same name and symlink-containment rule.
     */
    public static Path resolvePackEntry(Path shaderpacksRoot, String packName) {
        return ShaderpackDirectoryManager.resolvePackEntry(shaderpacksRoot, packName);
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

    /**
     * The pending option overrides the menu edits; they are not compiled by
     * automatic recompiles and stay pending until {@link #applyPendingOptions()}.
     */
    public Map<String, String> pendingOptionValues() {
        return pendingOptionValues;
    }

    /**
     * A snapshot of the applied/persisted option overrides automatic recompiles
     * compile from (empty before any baseline is seeded or compiled). The pending
     * menu edits in {@link #pendingOptionValues()} are a separate map.
     */
    public Map<String, String> appliedOptionOverrides() {
        if (appliedOptionOverrides == null) {
            return Map.of();
        }
        return java.util.Collections.unmodifiableMap(new LinkedHashMap<>(appliedOptionOverrides));
    }

    /**
     * Seeds both option maps from the selected pack's persisted override entry:
     * the applied baseline automatic recompiles compile from and the pending
     * overlay the menu edits. Called on a fresh selection / pack switch; the
     * file-change retry path deliberately leaves both untouched so pending menu
     * edits neither get dropped nor compiled early.
     */
    public void resetOptionValues(Map<String, String> persistedOverrides) {
        Map<String, String> copy = persistedOverrides == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(persistedOverrides);
        this.appliedOptionOverrides = new LinkedHashMap<>(copy);
        this.pendingOptionValues.clear();
        this.pendingOptionValues.putAll(copy);
    }

    /**
     * The overrides handed to the compiler for an automatic recompile, with null
     * entries dropped. The source is the applied/persisted set (falling back to
     * the pending map only before any baseline was ever seeded or compiled, so a
     * direct activation with pre-seeded overrides keeps its old meaning).
     * {@link Map#copyOf} refuses null keys and values, so a {@code "NAME": null}
     * entry saved in facet-options.json (or otherwise written into an option map)
     * used to throw a bare NPE out of {@link #activate} and park the pack in
     * COMPILE_FAILED without naming the key. A null entry now falls back to the
     * pack's own default for that option and is named in a one-time warning, so
     * one malformed override cannot take the whole pack down.
     */
    Map<String, String> optionOverridesForCompile(String packName) {
        return optionOverridesForCompile(packName,
                appliedOptionOverrides != null ? appliedOptionOverrides : pendingOptionValues);
    }

    private Map<String, String> optionOverridesForCompile(String packName, Map<String, String> source) {
        Map<String, String> filtered = new LinkedHashMap<>(source.size());
        for (Map.Entry<String, String> entry : source.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                warnNullOverrideOnce(packName, entry.getKey());
            } else {
                filtered.put(entry.getKey(), entry.getValue());
            }
        }
        return Map.copyOf(filtered);
    }

    private static void warnNullOverrideOnce(String packName, String optionKey) {
        if (!NULL_OVERRIDE_WARNED.add(packName + '\n' + optionKey)) {
            return;
        }
        ShaderLogger.LOGGER.warn(
                "Shader pack '{}': dropping the null option override '{}' - a null"
                        + " value cannot be compiled; the option uses the pack's own"
                        + " default. Fix or remove the saved entry (facet-options.json).",
                packName, optionKey);
    }

    /**
     * Names each saved override the compiled pack does not declare, once per
     * (pack, option). A stale key - an option a pack update removed or
     * renamed - is already ignored by the compiler and kept in
     * facet-options.json on purpose, so a pack version that restores the
     * option keeps the user's setting; without this line it read as silently
     * dropped, and it never reaches the config screen (only declared options
     * get rows). The entry itself is not pruned here: deleting it would lose
     * the setting irreversibly, and the warning tells the user where to
     * remove it by hand. Declared boolean and string options are never
     * named; null entries already got their own warning at the compile
     * boundary and are skipped.
     */
    static void warnStaleOverridesOnce(String packName, Map<String, String> overrides,
                                       OptionSet declared) {
        if (overrides == null || declared == null) {
            return;
        }
        for (String name : overrides.keySet()) {
            if (name == null
                    || declared.getBooleanOptions().containsKey(name)
                    || declared.getStringOptions().containsKey(name)) {
                continue;
            }
            if (!STALE_OVERRIDE_WARNED.add(packName + '\n' + name)) {
                continue;
            }
            ShaderLogger.LOGGER.warn(
                    "Shader pack '{}': the saved option override '{}' names an option"
                            + " this pack does not declare, so it is ignored. The entry"
                            + " stays in facet-options.json in case a pack version"
                            + " restores the option; remove it there to silence this.",
                    packName, name);
        }
    }

    /**
     * The active pack's own text for {@code key} in {@code language} (falling back to its
     * {@code en_us} file), or {@code fallback} when no pack is active or the pack has no such
     * entry. The option menu labels its rows with this ({@code option.<NAME>},
     * {@code screen.<NAME>}, {@code profile.<NAME>}).
     */
    public String translate(String language, String key, String fallback) {
        CompiledShaderPack pack = compiledPack;
        if (pack == null) {
            return fallback;
        }
        org.soutalab.facet.shader.shaderpack.LanguageMap map = pack.sourcePack().getLanguageMap();
        if (map == null) {
            return fallback;
        }
        return translatedLabel(map, language, key, fallback);
    }

    /**
     * The pack label for {@code key}, or {@code fallback} when the pack has
     * no usable entry. Blank means ASCII whitespace only, matching
     * {@code LanguageMap}: {@code String.isBlank} also reads a
     * Unicode-whitespace-only entry (em space, ideographic space,
     * U+001C-U+001F) as blank, so the literal label {@code LanguageMap}
     * deliberately kept was filtered back out here and the screen showed
     * the raw fallback instead.
     */
    static String translatedLabel(
            org.soutalab.facet.shader.shaderpack.LanguageMap map,
            String language, String key, String fallback) {
        return map.translate(language, key).filter(text -> !isAsciiBlank(text)).orElse(fallback);
    }

    private static boolean isAsciiBlank(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != ' ' && c != '\t' && c != '\r' && c != '\n' && c != 0x0b && c != '\f') {
                return false;
            }
        }
        return true;
    }

    /** The active pack's option menu tree, or null when no pack is active. */
    public OptionMenuContainer optionMenu() {
        return compiledPack == null ? null : compiledPack.sourcePack().getMenuContainer();
    }

    /**
     * The option values the active pack was compiled with, or null when no
     * pack is active: the applied side of the pending diff the config screen
     * marks changed rows by and the save path prunes default-equal
     * overrides against.
     */
    public OptionValues appliedOptionValues() {
        return compiledPack == null ? null
                : compiledPack.sourcePack().getShaderPackOptions().getOptionValues();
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
     * This is the automatic-recompile path: it compiles the applied/persisted
     * option overrides, never the pending menu edits. Both pack forms the
     * directory manager enumerates are compiled: a folder pack through its
     * {@code shaders/} directory, and a zip pack through the {@code shaders/}
     * directory inside the archive (R-204: the zip form used to fail activation
     * outright because no on-disk {@code shaders/} directory exists for it). The
     * archive filesystem is only held for the compile: {@code ShaderPack}
     * completes all of its disk I/O inside its constructor, so nothing reads
     * through the path once compilation returns.
     *
     * @return true when the pack compiled and is now active
     */
    public boolean activate(String packName, String dimensionName) {
        return activate(packName, dimensionName, optionOverridesForCompile(packName));
    }

    private boolean activate(String packName, String dimensionName, Map<String, String> optionOverrides) {
        invalidateAvailablePacks();
        deactivate();
        String dimension = dimensionName == null ? "overworld" : dimensionName;
        Path packEntry = resolvePackEntry(packName);
        if (packEntry == null) {
            machine.compileFailed(packName, seatState.seatFrameId);
            ShaderLogger.LOGGER.warn(
                    "Shader pack name '{}' is not a single name in the shaderpacks folder; refusing it",
                    packName);
            return false;
        }
        Path shadersRoot;
        FileSystem zipSystem = null;
        try {
            if (Files.isDirectory(packEntry)) {
                shadersRoot = findShadersRoot(packEntry);
            } else if (ShaderpackDirectoryManager.isZipPack(packEntry)) {
                zipSystem = FileSystems.newFileSystem(packEntry,
                        ShaderPackRuntime.class.getClassLoader());
                shadersRoot = ShaderpackDirectoryManager.findShadersRoot(zipSystem);
            } else {
                shadersRoot = null;
            }
        } catch (IOException | RuntimeException | java.util.zip.ZipError e) {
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
            var defines = FacetPackCompiler.defaultEnvironmentDefines(caps);
            CompiledShaderPack compiled = PackLoadProgress.run(progress.get(), compiler::loadStage,
                    () -> compiler.compile(shadersRoot, optionOverrides, defines, dimension, caps));
            this.compiledPack = compiled;
            this.appliedOptionOverrides = new LinkedHashMap<>(optionOverrides);
            this.activePackName = packName;
            this.activePackShadersRoot = shadersRoot;
            this.activeDimensionName = dimension;
            this.failedDimensionName = null;
            this.frameAttempts = 0L;
            this.faultInjectAt = faultInjectAtFromProperty(
                    System.getProperty("facet.vulkan.packFaultInject"));
            warnStaleOverridesOnce(packName, optionOverrides,
                    compiled.sourcePack().getShaderPackOptions().getOptionValues().getOptionSet());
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
     * The shallowest {@code shaders} directory under a folder pack (or a zip
     * archive root, which reaches this same search), or null when it holds
     * none. Delegates to the directory manager's shared resolution so listing,
     * activation and the forge retry fingerprint resolve the same nested root
     * ({@code MyPack/MyPack/shaders}, case-variant {@code SHADERS/}, deep
     * wrapper trees within the shared directory budget) the zip form does.
     *
     * <p>Public so the forge retry fingerprint resolves the same root the
     * activation compiles ({@code ShaderPackAccess.packFingerprint}).
     */
    public static Path findShadersRoot(Path packEntry) throws IOException {
        return ShaderpackDirectoryManager.findShadersRoot(packEntry);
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

    /** The dimension whose recompile last failed, or null when none is pending. */
    public String failedDimensionName() {
        return failedDimensionName;
    }

    /**
     * Whether two dimension names denote the same dimension. Known vanilla
     * spellings and aliases fold onto their canonical key ("overworld" and
     * "minecraft:overworld"), while custom dimension names are compared as
     * supplied; the stored dimension names keep the caller's spelling.
     */
    public static boolean sameDimensionName(String first, String second) {
        if (first == null || second == null) {
            return first == second;
        }
        return first.equals(second)
                || DimensionId.canonicalize(first).equals(DimensionId.canonicalize(second));
    }

    /**
     * Supplies the world's current dimension (R-203: dimension switching was
     * unwired - every pack compiled for the overworld and stayed there). When
     * the new dimension resolves to a different shader folder than the compiled
     * one, the active pack is recompiled for it with the applied/persisted
     * option overrides (pending menu edits stay pending); a dimension that
     * resolves to the same folder (or the base shaders) needs no recompile,
     * because the compiled program set is already the one it resolves to.
     *
     * @return true when the pack was recompiled and the caller must re-supply
     *         the fresh compiled pack's seats (block settings, vertex
     *         requirements)
     */
    public boolean noteDimension(String dimensionName) {
        if (dimensionName == null) {
            return false;
        }
        if (compiledPack == null || activePackName == null) {
            return retryFailedDimension(dimensionName);
        }
        if (dimensionName.equals(activeDimensionName)) {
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
        String packName = activePackName;
        boolean activated = activate(packName, dimensionName);
        if (!activated && machine.state() == PackActivationMachine.State.COMPILE_FAILED) {
            failedDimensionName = dimensionName;
        }
        return activated;
    }

    /**
     * Failed-dimension recovery (#6881): reactivates the selected pack for
     * {@code dimensionName} when its last dimension recompile failed in a
     * different dimension. A failure in the same dimension is never retried
     * here - that stays the job of the explicit re-selection and the
     * file-change fingerprint retry, so an unchanged failing dimension cannot
     * poll. Alias spellings of the same vanilla dimension ("overworld" and
     * "minecraft:overworld") count as the same dimension. The retry uses the
     * applied/persisted option overrides exactly like every other automatic
     * recompile, leaving pending menu edits pending.
     *
     * @return true when the pack recompiled and is now active for the dimension
     */
    public boolean retryFailedDimension(String dimensionName) {
        if (dimensionName == null || compiledPack != null || activePackName != null
                || failedDimensionName == null || sameDimensionName(dimensionName, failedDimensionName)
                || machine.state() != PackActivationMachine.State.COMPILE_FAILED) {
            return false;
        }
        String packName = machine.selectedName();
        if (packName == null || packName.isEmpty()) {
            failedDimensionName = null;
            return false;
        }
        boolean activated = activate(packName, dimensionName);
        if (!activated && machine.state() == PackActivationMachine.State.COMPILE_FAILED) {
            failedDimensionName = dimensionName;
        }
        return activated;
    }

    /**
     * Explicit Apply: recompiles the selected pack with the pending option values,
     * committing them as the applied/persisted overrides only when the compile
     * succeeds (a failed apply leaves the old applied set and the pending edits in
     * place for retry). An option apply is one of the three explicit releases of
     * FAILED / COMPILE_FAILED, so the name comes from the machine's retained
     * selection when no compiled pack is currently held.
     */
    public boolean applyPendingOptions() {
        String name = activePackName != null ? activePackName : machine.selectedName();
        if (name == null) {
            return false;
        }
        return activate(name, activeDimensionName, optionOverridesForCompile(name, pendingOptionValues));
    }

    public void deactivate() {
        invalidateAvailablePacks();
        // Drain the pending worker frame before clearing the machine: the drain settles
        // the old activation's frame through its own outcome, so a late failure can never
        // be charged to the OFF machine (which would move it to BACKOFF/FAILED with no
        // selection) and no pending ticket survives into the next activation.
        retireExecutor();
        machine.cleared(seatState.seatFrameId);
        seatState.suppressWeatherParticles = false;
        seatState.suppressVanillaEntityShadows = false;
        if (compiledPack != null) {
            compiledPack.close();
            compiledPack = null;
        }
        activePackName = null;
        activePackShadersRoot = null;
        failedDimensionName = null;
    }

    /**
     * Hands the live executor's destruction to the retire queue instead of destroying
     * it here: the executor's pipelines, images and query pool may still be referenced
     * by a recorded command buffer that has not been submitted yet, so an immediate
     * {@code close()} on a failure path would destroy live objects (ruling Q-A section
     * 2). The queue drains only after a wait that actually succeeded.
     */
    private void retireExecutor() {
        drainPendingPackFrame();
        if (packWorker != null) {
            PackRenderWorker doomedWorker = packWorker;
            packWorker = null;
            doomedWorker.close();
        }
        if (executor != null) {
            PackFrameExecutor doomed = executor;
            executor = null;
            doomed.setWorkerOwnerThread(null);
            org.soutalab.facet.vulkan.VulkanRetireQueue.retire(executorDevice, doomed::close);
        }
        java.util.Arrays.fill(frozenStateOwnerTickets, null);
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

    /** Builds the executor on first use (shared by the synchronous and Stage 1 paths). */
    private void ensureExecutor(VulkanContext context,
                                Function<VulkanContext, PackTerrainDriver> terrainDriverFactory) {
        if (executor == null) {
            PackTerrainDriver driver = terrainDriverFactory.apply(context);
            int shadowExtent = shadowExtentOf(compiledPack);
            executor = new PackFrameExecutor(context, compiledPack, driver,
                    oneShotSubmitter(context), FRAMES_IN_FLIGHT, shadowExtent);
            executorDevice = context.device().address();
        }
    }

    private PackRenderWorker ensurePackWorker(VulkanContext context) {
        if (packWorker == null) {
            packWorker = new PackRenderWorker(new PackRenderWorker.VulkanPrimaryBatchBackend(
                    context, executor, executor.terrainDrawSinkForWorker(),
                    executor.terrainIndirectSinkForWorker(), FRAMES_IN_FLIGHT));
        }
        return packWorker;
    }

    /**
     * Stage 1 pipeline join point: awaits the previous frame's worker ticket and commits its
     * outcome on the main thread (batch splice, endPackRecording, settle, promote, machine
     * accounting) through {@link PackFrameBracket#commitOutcome}. Returns true when a pending
     * frame was drained.
     */
    private boolean drainPendingPackFrame() {
        PackRenderWorker.Ticket ticket = pendingPackTicket;
        if (ticket == null) {
            return false;
        }
        PackFrameBracket.PreparedSeat prepared = pendingPreparedSeat;
        PackFrameSink sink = pendingPackSink;
        long mainStart = pendingPackMainStartNanos;
        pendingPackTicket = null;
        pendingPreparedSeat = null;
        pendingPackSink = null;
        PackFrameBracket.RecordingOutcome outcome =
                PackRenderWorker.awaitAndRecordOverlap(ticket, mainStart, System.nanoTime());
        if (prepared != null) {
            releaseFrozenState(prepared.frameSlot(), ticket);
        }
        if (executor != null) {
            executor.setWorkerOwnerThread(null);
        }
        if (machine.selectedName() == null) {
            // The activation this frame belonged to was cleared before the drain: settle the
            // sink work without driving the OFF machine into BACKOFF/FAILED.
            PackFrameBracket.commitOutcome(prepared, outcome, sink, null, activePackName);
        } else {
            PackFrameBracket.commitOutcome(prepared, outcome, sink, machine, activePackName);
        }
        return true;
    }

    /**
     * Stage 1 pipelined finish (flag {@code facet.vulkan.packWorkerStage1}, default OFF):
     * freezes this frame's inputs into a {@link PackWorkerPacket} (environment snapshot,
     * terrain snapshot, depth-seed snapshot and a deep copy of {@code ShaderFrameState}),
     * prepares the seat on the main thread and submits recording to {@link PackRenderWorker}.
     * When the sink supports deferred batches, the ticket is joined on this thread first and
     * {@link #completeDeferredPackFrame} decides promotion/settlement from the actual outcome
     * (the sink's same-frame window and capture are only safe to touch on the recording
     * thread/frame, so the resolver receives the already-resolved batch); otherwise
     * settlement happens one frame later in {@link #drainPendingPackFrame}. Returns null when
     * the frame is not pipeline-eligible (held Lane 3 synchronous drain, or a terrain driver
     * that cannot snapshot) so the caller falls back to the synchronous path unchanged.
     */
    private Boolean tryPipelinedFinish(VulkanContext context, VkCommandBuffer prePackCmd,
                                       FrameContext ctx,
                                       PackFrameEnvironment env,
                                       Function<VulkanContext, PackTerrainDriver> factory,
                                       PackFrameSink sink, Lane2CaptureSession session,
                                       long frameId, int frameSlot) {
        PackDepthSeedSnapshot depthSeed = PackDepthSeedSnapshot.captureCurrent();
        if (depthSeed.requiresSynchronousDrain()) {
            return null;
        }
        try {
            ensureExecutor(context, factory);
        } catch (Throwable e) {
            return null;
        }
        if (!executor.canCaptureTerrainSnapshot()) {
            return null;
        }
        boolean recordingBegun = false;
        String refusal = null;
        if (sink == null || sink.beginPackRecording(frameId)) {
            recordingBegun = true;
        } else {
            refusal = sink.lastPackRecordingRejection();
        }
        PackFrameBracket.PreparedSeat prepared = new PackFrameBracket.PreparedSeat(
                frameId, frameSlot, true, recordingBegun, refusal, session, depthSeed);
        if (!recordingBegun) {
            ShaderLogger.LOGGER.warn("Shader pack '{}' seated frame {} failed without"
                            + " recording: beginPackRecording refused ({})",
                    activePackName, frameId,
                    refusal != null ? refusal : "the sink gave no reason");
            if (machine.selectedName() != null) {
                machine.frameFailed(frameId);
            }
            if (session != null && sink != null) {
                sink.settleCapture(frameId, false);
            }
            return false;
        }
        try {
            configureExecutorForFrame();
        } catch (Throwable e) {
            boolean firstFailure = machine.frameFailed(frameId);
            if (firstFailure) {
                ShaderLogger.LOGGER.warn("Shader pack '{}' frame failed (activation failures={})",
                        activePackName, machine.cumulativeFailures(), e);
            } else {
                ShaderLogger.LOGGER.warn("Shader pack '{}' frame failed (activation failures={}): {}",
                        activePackName, machine.cumulativeFailures(), e.toString());
            }
            retireExecutor();
            if (sink != null) {
                sink.endPackRecording();
            }
            if (session != null && sink != null) {
                sink.settleCapture(frameId, false);
            }
            return false;
        }
        // Advance evaluation of shadow reuse for THIS frame, before the packet is frozen:
        // the prediction must describe the frame being submitted, not the next one.
        // beginPackRecording already ended any open main rendering pass, so prePackCmd is
        // outside dynamic rendering and safe for GPU compute cull dispatch.
        boolean reuseShadow = willReuseShadowThisFrame();
        org.soutalab.facet.vulkan.terrain.lane1.PackTerrainSnapshot terrainSnapshot =
                executor.captureTerrainSnapshot(env, prePackCmd, frameId, frameSlot, !reuseShadow);
        if (terrainSnapshot == null) {
            if (sink != null) {
                sink.endPackRecording();
            }
            // The synchronous fallback below runs configureExecutorForFrame() itself:
            // return this frame's attempt charge so the frame is counted exactly once.
            frameAttempts--;
            return null;
        }
        ShaderFrameState frozenState = frozenFrameState(frameSlot);
        compiledPack.frameState().copyInto(frozenState);
        PackWorkerPacket packet = new PackWorkerPacket(
                frameId, frameSlot, ctx, PackFrameEnvironmentSnapshot.copyOf(env),
                terrainSnapshot, depthSeed, frozenState);
        long mainStart = System.nanoTime();
        PackRenderWorker.Ticket ticket = ensurePackWorker(context).submit(packet);
        ownFrozenState(frameSlot, ticket);
        if (sink != null && sink.supportsDeferredPackBatch()) {
            // Same-frame promotion, capture settlement and activation accounting mutate the
            // sink's live frame state and its recording command buffer; none of them may be
            // decided before the worker's actual outcome exists. Join the ticket on this
            // thread first, then let the outcome (not the mere submission) choose the path.
            PackFrameBracket.RecordingOutcome outcome =
                    PackRenderWorker.awaitAndRecordOverlap(ticket, mainStart, System.nanoTime());
            releaseFrozenState(frameSlot, ticket);
            if (executor != null) {
                executor.setWorkerOwnerThread(null);
            }
            return completeDeferredPackFrame(prepared, outcome, sink);
        }
        pendingPackTicket = ticket;
        pendingPreparedSeat = prepared;
        pendingPackSink = sink;
        pendingPackMainStartNanos = mainStart;
        return true;
    }

    /**
     * Terminal accounting for a deferred pack frame, run only once the worker's outcome
     * exists. Success submits the worker batch through the sink's deferred resolver and
     * settles/promotes once; a failed, mismatched or empty outcome settles the capture and
     * the machine as a frame failure and never promotes. Returns true when the frame
     * succeeded.
     */
    boolean completeDeferredPackFrame(PackFrameBracket.PreparedSeat prepared,
                                      PackFrameBracket.RecordingOutcome outcome,
                                      PackFrameSink sink) {
        long frameId = prepared.frameId();
        PackCommandBatch batch = outcome != null && outcome.fatalError() == null
                ? outcome.commandBatch() : null;
        boolean outcomeMismatch = outcome != null
                && (outcome.frameId() != frameId
                        || outcome.frameSlot() != prepared.frameSlot()
                        || (batch != null && batch.frameId() != frameId));
        boolean accepted = outcome != null
                && !outcomeMismatch
                && outcome.fatalError() == null
                && outcome.succeeded()
                && batch != null
                && !batch.isEmpty()
                && sink != null;
        if (!accepted) {
            failDeferredPackFrame(prepared, outcome, outcomeMismatch, sink);
            return false;
        }
        if (sink.supportsDeferredPackBatch()) {
            java.util.function.Supplier<java.util.List<VkCommandBuffer>> resolver =
                    batch::primaryBuffers;
            if (sink.submitDeferredPackBatch(resolver)) {
                sink.endPackRecording();
                if (prepared.captureSession() != null) {
                    sink.settleCapture(frameId, true);
                }
                sink.promote(frameId);
                if (machine.selectedName() != null) {
                    machine.frameSucceeded(frameId);
                }
                return true;
            }
        }
        // Aux CB pool exhausted on this frame: commit the resolved outcome synchronously.
        PackActivationMachine accounting = machine.selectedName() != null ? machine : null;
        PackFrameBracket.CommitResult result =
                PackFrameBracket.commitOutcome(prepared, outcome, sink, accounting, activePackName);
        return result.packSucceeded();
    }

    private void failDeferredPackFrame(PackFrameBracket.PreparedSeat prepared,
                                       PackFrameBracket.RecordingOutcome outcome,
                                       boolean outcomeMismatch, PackFrameSink sink) {
        long frameId = prepared.frameId();
        // Name the exact outcome field that failed (issue #2970): the old line
        // collapsed every non-throwable failure into "failed without a completed
        // command batch", which is how the r5.10.1 legs' single frame_failed
        // backoffs stayed seat-less in the log.
        String failureReason = PackFrameBracket.deferredFailureReason(outcome, outcomeMismatch);
        if (outcome != null && outcome.fatalError() != null) {
            ShaderLogger.LOGGER.warn("Shader pack '{}' async worker frame {} failed: {}",
                    activePackName, frameId, failureReason, outcome.fatalError());
        } else {
            ShaderLogger.LOGGER.warn("Shader pack '{}' async worker frame {} failed: {}",
                    activePackName, frameId, failureReason);
        }
        if (prepared.recordingBegun() && sink != null) {
            sink.endPackRecording();
            if (prepared.captureSession() != null) {
                sink.settleCapture(frameId, false);
            }
        } else if (prepared.captureSession() != null && sink != null) {
            sink.settleCapture(frameId, false);
        }
        if (machine.selectedName() != null) {
            machine.frameFailed(frameId);
        }
        if (outcome != null && outcome.fatalError() != null) {
            retireExecutor();
        }
    }

    /**
     * Shared per-frame executor setup for both recording routes (synchronous
     * {@link #recordFrame} and Stage 1 {@link #tryPipelinedFinish}): charges the
     * activation's frame attempt and fault injection first (the synchronous order),
     * then installs the active pack identity and the Lane 4 pack driver before
     * shadow-reuse prediction or worker hand-off. Must run once per attempted frame.
     */
    void configureExecutorForFrame() {
        frameAttempts++;
        if (faultInjectAt > 0 && frameAttempts == faultInjectAt) {
            throw new IllegalStateException(
                    "injected pack frame fault (facet.vulkan.packFaultInject=" + faultInjectAt + ")");
        }
        executor.notePackIdentity(activePackName);
        org.soutalab.facet.vulkan.FacetBackend activeBackend =
                org.soutalab.facet.vulkan.FacetBackends.current();
        executor.setLodDriver(activeBackend == null ? null : activeBackend.facet$lane4PackDriver());
    }

    private boolean recordFrame(VulkanContext context, VkCommandBuffer cmd, FrameContext ctx,
                                PackFrameEnvironment env,
                                Function<VulkanContext, PackTerrainDriver> terrainDriverFactory,
                                long seatFrameId, int seatFrameSlot) {
        try {
            ensureExecutor(context, terrainDriverFactory);
            configureExecutorForFrame();
            executor.setActiveFrameSink(seatState.seatSink);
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

    /**
     * Pure read-only prediction of whether the active pack's executor will reuse the cached
     * shadow map on the current seated frame (and thus skip the shadow stage). Used by the
     * shadow supply sweeps during {@code RenderGlobal.renderEntities} to skip redundant
     * shadow-only entity and block-entity rendering when {@code skipShadowForCacheReuse()}
     * would discard those draws at world-pass end.
     */
    public boolean willReuseShadowThisFrame() {
        PackFrameExecutor exec = this.executor;
        if (exec == null || compiledPack == null) {
            return false;
        }
        return exec.willReuseShadowThisFrame(activePackName, seatSwapchainTargets());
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

    /**
     * Whether vanilla's round entity shadows must not be drawn: the active pack draws entities into its shadow map, so
     * an entity already casts a real shadow and the round one would sit on the ground beside it. A pack without a
     * shadow pass, or whose pass leaves entities out ({@code shadowEntities = false}), keeps the round shadows.
     */
    public static boolean shouldSuppressVanillaEntityShadows() {
        return DEFAULT_SEAT.suppressVanillaEntityShadows;
    }

    /** The executor's rule: the last planned shadow pass decides. */
    private static boolean drawsEntitiesIntoItsShadowMap(PackExecutionPlan plan) {
        boolean draws = false;
        for (PackExecutionPlan.OrderedPass pass : plan.passes()) {
            if (pass instanceof PackExecutionPlan.OrderedPass.ShadowPass shadow) {
                draws = shadow.renderEntities();
            }
        }
        return draws;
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

    /** Registers what records the running world pass' pack frame ahead of a mid-pass readback. */
    public static void setEarlyPassFinisher(Runnable finisher) {
        DEFAULT_SEAT.earlyPassFinisher = finisher;
    }

    /**
     * Something is about to read the picture back in the middle of the world pass. The world is still
     * held for the pack at this point, so the frame image is empty: record the pack frame now, into the
     * buffer that is still open, and both the reader and the screen get the finished world. What the
     * pass draws afterwards lands on top of it through the fixed path. No-op outside a pass whose
     * attempt still waits for its end, which also keeps a submit made by the recording itself out.
     */
    public static void finishPassBeforeEarlySubmit() {
        PackSeatState s = DEFAULT_SEAT;
        Runnable finisher;
        synchronized (s) {
            if (!Boolean.TRUE.equals(s.seatAttemptDue) || s.passThread != Thread.currentThread()) {
                return;
            }
            finisher = s.earlyPassFinisher;
        }
        if (finisher != null) {
            finisher.run();
        }
    }

    /**
     * Ends the pack's part of the running world pass after an early finish: the recording is committed
     * now rather than one frame later, the window closes, and the pass gets no second attempt. An
     * attempt the early finish left unsettled is charged, as it is at the pass' own end.
     */
    public void closePassAfterEarlyFinish() {
        try {
            drainPendingPackFrame();
        } finally {
            endPackWindow();
            machine.closePass();
        }
    }

    /**
     * The open frame buffer is about to be submitted early, in the middle of the frame, because
     * something reads the picture back. A pack attempt still waiting for its world pass to end is held
     * rather than charged as a failure; call before {@link #endNativeFrame}.
     */
    public static void holdAttemptForEarlySubmit() {
        PackSeatState s = DEFAULT_SEAT;
        synchronized (s) {
            PackActivationMachine m = s.reportedMachine;
            if (m != null) {
                m.holdAttempt();
            }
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
            if (s.reportedMachine != null) {
                s.reportedMachine.dropHeldAttempt();
            }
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

    /**
     * One atomic read of the seat's frame identity tuple (E-3): frame id, frame
     * slot, swapchain targets and the open flag, taken under a single seat lock.
     * The individual accessors each lock separately, so a caller reading the
     * values one by one can observe a torn tuple across a restamp or a frame
     * boundary; the snapshot returns exactly the same field values (including
     * the stale frame id a closed seat still reports and the -1 slot) as one
     * consistent group. The frame-id consistency contract is unchanged: the
     * restamp still renames the seat only for its own sink and ended id.
     */
    public record SeatSnapshot(long frameId, int frameSlot,
                               ActiveRenderTargets swapchainTargets, boolean open) {
    }

    /** The open seat's identity tuple under one lock (see {@link SeatSnapshot}). */
    public static SeatSnapshot seatSnapshot() {
        PackSeatState s = DEFAULT_SEAT;
        synchronized (s) {
            return new SeatSnapshot(s.seatFrameId, s.seatFrameSlot, s.seatSwapchain,
                    s.nativeFrameOpen());
        }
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
        machine.settleHeldAttempt(frameId);
        boolean attemptDue = machine.frameAttemptDue(frameId);
        synchronized (seatState) {
            seatState.seatAttemptDue = attemptDue;
            seatState.passThread = Thread.currentThread();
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
        org.soutalab.facet.vulkan.FramePassTimings.begin("packFinish");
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
        if (machine.attemptHeld()) {
            // An early submit took this pass' buffer and its capture. The seat may be open again on a
            // new buffer, but only for the rest of the pass, so no pack frame is due on it. Read before
            // the drain, which can settle the previous frame and clear the hold.
            attemptDue = Boolean.FALSE;
        }
        drainPendingPackFrame();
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
            org.soutalab.facet.vulkan.FramePassTimings.end("packFinish");
            return false;
        }
        if (session != null) {
            session.seal();
        }
        noteSeatConsumption(seatState, sink, frameId, frameSlot);
        boolean dueEarly = attemptDue != null ? attemptDue : machine.frameAttemptDue(frameId);
        if (PACK_WORKER_STAGE1 && dueEarly && ctx != null && compiledPack != null) {
            Boolean pipelined = tryPipelinedFinish(context, cmd, ctx, env, factory, sink, session,
                    frameId, frameSlot);
            if (pipelined != null) {
                org.soutalab.facet.vulkan.FramePassTimings.end("packFinish");
                return pipelined;
            }
            // Falling back to synchronous recording on this frame: drain any in-flight worker
            // ticket and release exclusive worker ownership before Client thread enters executeFrame.
            if (packWorker != null) {
                packWorker.drain();
            }
            if (executor != null) {
                executor.setWorkerOwnerThread(null);
            }
        }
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
            // prodwave18b (PRODWAVE17 A3): this inner pair brackets recordFrame itself.
            // It used to reuse "packFinish", but FramePassTimings is depth-based, so the
            // inner begin/end recorded nothing and the record body had no name of its own.
            // "packExec" is already in the INSIDE table; the outer pair keeps "packFinish".
            org.soutalab.facet.vulkan.FramePassTimings.begin("packExec");
            long packRecordStartNanos = org.soutalab.facet.vulkan.FrameBudgetTimings.enabled()
                    ? System.nanoTime() : 0L;
            try {
                recorded = recordFrame(context, cmd, ctx, env, factory, frameId, frameSlot);
            } finally {
                if (packRecordStartNanos != 0L) {
                    org.soutalab.facet.vulkan.FrameBudgetTimings.addPackRecord(
                            System.nanoTime() - packRecordStartNanos);
                }
                org.soutalab.facet.vulkan.FramePassTimings.end("packExec");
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
        org.soutalab.facet.vulkan.FramePassTimings.end("packFinish");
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
                context.facet$awaitAsyncPresentIdle();
                VulkanContext.rawPackOneShotSubmits++;
                if (context.queueAccess().submit(context.queue(), submitInfo, fence) != VK_SUCCESS) {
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
