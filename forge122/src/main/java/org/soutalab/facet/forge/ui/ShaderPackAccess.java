package org.soutalab.facet.forge.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.I18n;
import net.minecraft.util.text.TextComponentString;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.soutalab.facet.core.frame.FrameContext;
import org.soutalab.facet.core.shader.WorldPassEndFailures;
import org.soutalab.facet.forge.ShaderFrameStateFeeder;
import org.soutalab.facet.forge.ShadowFrustumCamera;
import org.soutalab.facet.forge.terrain.FacetTerrainDriver;
import org.soutalab.facet.vulkan.pack.PackActivationMachine;
import org.soutalab.facet.vulkan.pack.PackFrameEnvironment;
import org.soutalab.facet.vulkan.pack.ShaderPackRuntime;
import org.soutalab.facet.vulkan.pack.PackLoadProgress;
import org.lwjgl.opengl.Display;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The forge side's single seat for the shader pack runtime: owns the runtime instance (rooted
 * at {@code <gameDir>/shaderpacks}), the {@link FacetConfig} the selection persists in, and
 * the native frame seat the frame owner opens while its frame command buffer is recording.
 *
 * <p>Frame flow (Sol ruling, SOL-LANE2WINDOWS-RULING-2026-11-29): the frame-drive mixin
 * calls {@link #onWorldPassBegin(float)} at the head of every world pass - it syncs the
 * selection from the config, refreshes the pack's constants on the frame state, marks
 * the frame-state feed pending and, when the native frame seat is open (the frame
 * coordinator's integration point), opens the Lane 2 capture through the runtime. The
 * feed itself runs in {@link #onCameraSetupComplete(float)}, called from the mixin's
 * RETURN injection on the pass' camera setup: only then do the GL matrices hold this
 * frame's 3D perspective state (at the pass head they still hold the previous frame's
 * 2D GUI state - diagnosis T0-4a). The mixin's RETURN injection on the world pass calls
 * {@link #onWorldPassEnd()}, which builds the environment, records the pack frame with
 * the capture feeding its windows, settles the capture on the outcome and closes the
 * pack window. With no seat open the head hook is bookkeeping only, so it is safe in
 * every configuration.
 */
public final class ShaderPackAccess {

    private static final Logger LOGGER = LogManager.getLogger("Facet");

    private static ShaderPackRuntime runtime;
    private static FacetConfig config;
    private static String syncedSelection;
    /**
     * Why the last pack selection / option apply could not be saved, shown in the pack
     * screens' status line until the next select/apply resolves it or a retry succeeds;
     * null when it saved. Preserved while {@link #pendingOptionPersistFailed} is still
     * unresolved, so an Apply that fails to compile on the way to the save retry cannot
     * drop the reason while the state line stays red. Mirrors the settings Apply failure
     * (#2386): a change that cannot be saved is reported and put back, never thrown out
     * of the click handler.
     */
    private static String lastSaveFailure;
    /**
     * Whether the last Apply recompiled the pending option values successfully
     * but could not save them. While true the compile already ran with the
     * pending values, so a retry persists them without requiring a
     * pending-vs-applied diff (which is empty after the successful compile) and
     * Apply stays enabled even when the failed compile left no active pack.
     * The persist-only retry shortcut requires the machine to still be ACTIVE:
     * a terminal or backing-off pack is reactivated by a fresh compile.
     * Cleared on a successful save, a pack switch or Off.
     */
    private static boolean pendingOptionPersistFailed;
    /**
     * The on-disk fingerprint of the selection whose compile failed (T1-5g): while
     * the fingerprint is unchanged the synced marker keeps its meaning and no retry
     * happens; when the pack's files change on disk the marker is invalidated for
     * exactly one recompile attempt. Null when no compile failure is cached.
     */
    private static String failedSelectionFingerprint;
    /** The last time the failed selection's fingerprint was recomputed (throttle). */
    private static long failedFingerprintLastCheckNanos;
    private ShaderPackAccess() {
    }

    /**
     * Test seam: installs the static runtime/config seats and resets the sync
     * markers so a test can drive the production syncSelection/apply paths
     * without a Minecraft client. Package-private; production never calls it.
     */
    static synchronized void installForTest(ShaderPackRuntime testRuntime, FacetConfig testConfig) {
        runtime = testRuntime;
        config = testConfig;
        syncedSelection = null;
        failedSelectionFingerprint = null;
        // Start past the one-second fingerprint throttle so the first retry check runs.
        failedFingerprintLastCheckNanos = System.nanoTime() - 2_000_000_000L;
        lastSaveFailure = null;
        pendingOptionPersistFailed = false;
    }

    /** Restores the static runtime/config test seats; terrain supply seats are cleared by the test owning them. */
    static synchronized void clearTestSeats() {
        runtime = null;
        config = null;
        syncedSelection = null;
        failedSelectionFingerprint = null;
        failedFingerprintLastCheckNanos = 0L;
        lastSaveFailure = null;
        pendingOptionPersistFailed = false;
        FacetTerrainDriver.setPackBlockSettings(null);
    }

    public static synchronized FacetConfig config() {
        if (config == null) {
            try {
                config = org.soutalab.facet.FacetMod.options();
            } catch (IllegalStateException notYetAvailable) {
                config = FacetConfig.load();
            }
        }
        return config;
    }

    public static synchronized ShaderPackRuntime runtime() {
        if (runtime == null) {
            Path gameDir = Minecraft.getMinecraft().gameDir.toPath();
            runtime = new ShaderPackRuntime(gameDir.resolve("shaderpacks"));
            runtime.setLoadProgress(() -> {
                if (!Minecraft.getMinecraft().isCallingFromMinecraftThread() || !Display.isCreated()) {
                    return null;
                }
                return new PackLoadProgress() {
                    private final String title = Display.getTitle();
                    private String previous;

                    @Override
                    public void update(String stage) {
                        Display.processMessages();
                        if (!stage.equals(previous)) {
                            Display.setTitle(title + " - " + stage + "...");
                            previous = stage;
                        }
                    }

                    @Override
                    public void restore() {
                        Display.setTitle(title);
                    }
                };
            });
            runtime.addTransitionListener((packName, from, to, reason, failures, frame) -> {
                if (to == PackActivationMachine.State.FAILED) {
                    notifyPackFailed(packName, reason);
                }
            });
        }
        return runtime;
    }

    /**
     * The ruling Q-A section 7 notification: when a pack's failure budget is spent
     * and it terminates into FAILED, the user hears about it exactly once, in the
     * in-game chat. The machine fires the FAILED transition only on entry and
     * FAILED is terminal until the user re-selects the pack, so a second
     * notification always means a new activation failed again. The persisted
     * selection is never erased by a failure (section 7 (iii)).
     */
    private static void notifyPackFailed(String packName, String reason) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.ingameGUI == null) {
            return;
        }
        mc.ingameGUI.getChatGUI().printChatMessage(new TextComponentString(
                I18n.format("facet.chat.packFailed",
                        packName == null ? "" : packName, reason)));
    }

    /**
     * Selects a pack (or disables packs for an empty name): persists the choice in the config
     * and activates it in the runtime. Called by the shader pack screen.
     *
     * @return true when the resulting state matches the request
     */
    public static synchronized boolean selectPack(String packName) {
        FacetConfig cfg = config();
        String wanted = packName == null ? "" : packName;
        if (runtime != null && wanted.equals(cfg.shaders.shaderPack)
                && isRedundantReselection(wanted, syncedSelection,
                        runtime.activePackName(), runtime.activationMachine().state())) {
            // Re-clicking the pack that is already persisted, synced and ACTIVE
            // changes nothing: the forced re-sync below would clear the pending
            // option values (discarding unapplied edits) and recompile the
            // pack for no state change. Apply is the explicit recompile. The
            // check runs before any save, so the no-op cannot crash on an
            // unsavable config either, and it preserves lastSaveFailure and
            // pendingOptionPersistFailed so a prior failed option save keeps
            // its reason on the state line and stays retryable.
            return true;
        }
        lastSaveFailure = null;
        if (!persistSelection(cfg, wanted)) {
            // The selection could not be saved: the previous persisted
            // selection stays in force and the runtime is not synced to a
            // choice that would be gone after a restart.
            return false;
        }
        // Any other explicit selection on the screen - including re-selecting
        // a FAILED / COMPILE_FAILED pack - invalidates the synced marker and
        // forces a re-sync (ruling Q-A): this is one of the only three
        // releases of a FAILED / COMPILE_FAILED pack, and the automatic
        // per-frame sync must never perform it.
        syncedSelection = null;
        return syncSelection();
    }

    /**
     * Whether selecting {@code wanted} again is a no-op: it is the selection
     * already synced, it is the pack the runtime holds active, and the
     * activation machine is ACTIVE. Every other state keeps the forced
     * re-sync - FAILED and COMPILE_FAILED are released by explicit
     * re-selection (ruling Q-A), and BACKOFF, OFF, a different pack, or a
     * selection that was never synced must still go through
     * {@link #syncSelection()}. Pure decision, split out so the contract is
     * testable without a device or a live runtime.
     */
    static boolean isRedundantReselection(String wanted, String syncedSelection,
                                          String activePackName,
                                          PackActivationMachine.State state) {
        return state == PackActivationMachine.State.ACTIVE
                && wanted != null && !wanted.isEmpty()
                && wanted.equals(syncedSelection)
                && wanted.equals(activePackName);
    }

    /** Why the last select/apply could not be saved, or null when it saved. */
    public static synchronized String lastSaveFailure() {
        return lastSaveFailure;
    }

    /** Whether an Apply compiled the pending options but could not save them. */
    static synchronized boolean hasPendingOptionPersistFailure() {
        return pendingOptionPersistFailed;
    }

    /**
     * Whether the shader pack screen's Apply button must be enabled: a pack is
     * selected (even when a failed recompile left no active compiled pack), and
     * either the pending option values differ from the applied/persisted
     * baseline or an earlier Apply compiled them and failed to save them.
     */
    static synchronized boolean canApplyPendingOptions() {
        ShaderPackRuntime rt = runtime();
        if (rt.activationMachine().selectedName() == null) {
            return false;
        }
        if (pendingOptionPersistFailed) {
            return true;
        }
        java.util.Map<String, String> pending = rt.pendingOptionValues();
        if (rt.compiledPack() != null && rt.appliedOptionValues() != null) {
            return new org.soutalab.facet.shader.shaderpack.option.values.PendingOptionValues(
                    rt.appliedOptionValues(), pending).hasChanges();
        }
        // A failed compile deactivated the pack, so there is no compiled option
        // view to diff against: the runtime's applied/persisted baseline and the
        // pending map still tell whether an edit waits for Apply.
        return !rt.appliedOptionOverrides().equals(pending);
    }

    /**
     * Persists {@code wanted} as the selected pack. A save that throws - a read-only
     * config quarantined at startup, or one that became unwritable mid-session - puts
     * the previous selection back and records the failure for the status line instead
     * of escaping the click handler, mirroring settings Apply (#2386). Split out taking
     * the config so the contract is testable without a live runtime.
     *
     * @return whether the selection was saved
     */
    static boolean persistSelection(FacetConfig cfg, String wanted) {
        String previous = cfg.shaders.shaderPack;
        cfg.shaders.shaderPack = wanted;
        try {
            cfg.save();
        } catch (RuntimeException e) {
            cfg.shaders.shaderPack = previous;
            lastSaveFailure = "Couldn't save Facet settings (" + e.getMessage()
                    + "), pack selection not applied.";
            LOGGER.warn("Pack selection not applied: {}", lastSaveFailure);
            return false;
        }
        lastSaveFailure = null;
        return true;
    }

    /**
     * Persists {@code pending} as {@code packName}'s saved option overrides, with the
     * same put-back-and-report contract as {@link #persistSelection}: on a failed save
     * the previous saved overrides are restored exactly (including removing an entry
     * this call created), so a later unrelated save cannot flush values the user was
     * told did not apply.
     *
     * @return whether the overrides were saved
     */
    static boolean persistOptionOverrides(FacetConfig cfg, String packName,
                                          java.util.Map<String, String> pending) {
        boolean existed = cfg.shaders.shaderPackOptionOverrides.containsKey(packName);
        java.util.Map<String, String> saved = cfg.shaders.optionOverridesFor(packName);
        java.util.Map<String, String> previous = new java.util.LinkedHashMap<>(saved);
        saved.clear();
        saved.putAll(pending);
        try {
            cfg.save();
        } catch (RuntimeException e) {
            if (existed) {
                saved.clear();
                saved.putAll(previous);
            } else {
                cfg.shaders.shaderPackOptionOverrides.remove(packName);
            }
            lastSaveFailure = "Couldn't save Facet settings (" + e.getMessage()
                    + "), pack options not saved.";
            LOGGER.warn("Pack options not saved: {}", lastSaveFailure);
            return false;
        }
        lastSaveFailure = null;
        return true;
    }

    /** Applies the runtime's pending option values: recompiles the pack and persists them. */
    public static synchronized boolean applyPendingOptions() {
        if (!pendingOptionPersistFailed) {
            // A failed option save keeps its reason on the state line until the
            // save retries successfully (persistOptionOverrides clears it): an
            // Apply that fails to compile on the way there must not drop it
            // while pendingOptionPersistFailed still marks the state red.
            lastSaveFailure = null;
        }
        ShaderPackRuntime rt = runtime();
        // A previous Apply compiled these pending values and only the save
        // failed: retry the save directly instead of recompiling the same set.
        // Only an ACTIVE pack holds a live compile to reuse: in FAILED (or any
        // other state) the explicit Apply is the user's reactivation route, so
        // it must recompile instead of leaving the machine in its failure state.
        boolean compiledAlready = pendingOptionPersistFailed
                && rt.activationMachine().state() == PackActivationMachine.State.ACTIVE
                && rt.compiledPack() != null
                && rt.appliedOptionValues() != null
                && !new org.soutalab.facet.shader.shaderpack.option.values.PendingOptionValues(
                        rt.appliedOptionValues(), rt.pendingOptionValues()).hasChanges();
        boolean applied = compiledAlready || rt.applyPendingOptions();
        if (!compiledAlready) {
            if (applied && rt.compiledPack() != null) {
                // The recompile produced a fresh settings instance (T1-2f seat refresh).
                FacetTerrainDriver.setPackBlockSettings(rt.compiledPack().blockSettings());
                FacetTerrainDriver.setPackVertexRequirements(
                        rt.compiledPack().terrainPrograms().vertexRequirements());
            } else {
                // BH13-1: a failed recompile deactivated the pack inside the runtime
                // (activate() deactivates first and only installs a pack on success),
                // so no pack is active - the terrain build contract must fall back
                // to the no-pack form instead of keeping the dead pack's settings
                // in force indefinitely.
                clearTerrainPackSeats();
            }
        }
        if (applied || rt.activationMachine().state() != PackActivationMachine.State.COMPILE_FAILED) {
            failedSelectionFingerprint = null;
        } else {
            // A failed explicit Apply deactivated the pack and left it
            // COMPILE_FAILED without a failed dimension, so the world-pass head
            // has no dimension failure to record the fingerprint on. Record the
            // failed selection here so the T1-5g file-change retry can release
            // the state once the pack's files are fixed on disk; the name comes
            // from the machine's retained selection because the failed compile
            // already cleared activePackName.
            String failedPack = rt.activationMachine().selectedName();
            failedSelectionFingerprint = failedPack == null || failedPack.isEmpty()
                    ? null : packFingerprint(failedPack);
        }
        if (applied) {
            // Persist the pending values under the pack they were made for, and
            // only that pack's entry: writing them into a pack-independent map
            // replays them into every other pack on its next activation (BH8-2).
            String packName = rt.activePackName();
            // Persist the pruned map, not the raw pending one: entries equal
            // to the pack default (and null entries) used to be re-saved
            // forever and then read back as "changed" on the next open.
            // Unknown keys stay (see PendingOptionValues.prunedOverrides).
            // The pending map itself is untouched, so a failed save below
            // still retries with the same edits.
            org.soutalab.facet.shader.shaderpack.option.values.OptionValues appliedValues =
                    rt.appliedOptionValues();
            java.util.Map<String, String> toPersist = appliedValues == null
                    ? rt.pendingOptionValues()
                    : new org.soutalab.facet.shader.shaderpack.option.values.PendingOptionValues(
                            appliedValues, rt.pendingOptionValues()).prunedOverrides();
            if (packName != null && !packName.isEmpty()) {
                if (!persistOptionOverrides(config(), packName, toPersist)) {
                    // The recompile already happened and the runtime runs the new
                    // values, but they could not be saved: the previous saved
                    // overrides stay in force, the pending values stay pending for
                    // a retry, and the failure shows in the status line instead of
                    // crashing out of the Apply click.
                    pendingOptionPersistFailed = true;
                    return false;
                }
                pendingOptionPersistFailed = false;
            }
        }
        return applied;
    }

    /**
     * The no-pack form of the terrain build contract: the face table's
     * mc_Entity column returns to raw ids (T1-2f) and the terrain's auxiliary
     * columns stand down (T1-2). This is the clear side of the driver's seat
     * contract ("pushed when a pack activates, cleared when it deactivates") -
     * every path that leaves the runtime with no active pack comes through
     * here: the explicit no-pack selection, a failed activation, a failed
     * option recompile (BH13-1) and a failed dimension recompile (R-203).
     */
    private static void clearTerrainPackSeats() {
        FacetTerrainDriver.setPackBlockSettings(null);
        FacetTerrainDriver.setPackVertexRequirements(null);
    }

    /**
     * Failed-dimension recovery (#6881), the non-polling seat of the world pass
     * head: when the last dimension recompile left the runtime COMPILE_FAILED,
     * the pack is reactivated for a dimension different from the one that
     * failed. The same failing dimension returns false without compiling - the
     * file-change fingerprint retry in {@link #syncSelection()} and explicit
     * re-selection own that case - and an active pack is left untouched.
     * Package-private so CPU tests can drive the production recovery seat
     * without a Minecraft client.
     *
     * @return true when this call reactivated the pack for the new dimension
     */
    static synchronized boolean recoverFailedDimension(ShaderPackRuntime rt, String dimensionName) {
        if (rt.packActive() || !rt.retryFailedDimension(dimensionName)) {
            return false;
        }
        if (rt.compiledPack() != null) {
            FacetTerrainDriver.setPackBlockSettings(rt.compiledPack().blockSettings());
            FacetTerrainDriver.setPackVertexRequirements(
                    rt.compiledPack().terrainPrograms().vertexRequirements());
        } else {
            clearTerrainPackSeats();
        }
        failedSelectionFingerprint = null;
        return true;
    }

    /** Brings the runtime's activation in line with the persisted selection. */
    public static synchronized boolean syncSelection() {
        FacetConfig cfg = config();
        String wanted = cfg.shaders.shaderPack == null ? "" : cfg.shaders.shaderPack;
        boolean fileChangeRetry = false;
        if (wanted.equals(syncedSelection)) {
            // T1-5g: the synced marker used to cache a COMPILE_FAILED selection
            // forever - the user could fix or replace the pack's files and nothing
            // ever retried it short of re-selecting it by hand. The marker now
            // falls for exactly one recompile attempt when the failed pack's files
            // change on disk. This is not a per-frame retry: an unchanged pack is
            // never recompiled, and a retry that fails again records the new
            // fingerprint, so the Q-A doctrine (terminal states are released by an
            // explicit act, not by polling) still holds - the environment changing
            // is the act.
            if (wanted.isEmpty()
                    || runtime().activationMachine().state() != PackActivationMachine.State.COMPILE_FAILED
                    || !failedPackChangedOnDisk(wanted)) {
                return runtime().packActive() == !wanted.isEmpty();
            }
            syncedSelection = null;
            fileChangeRetry = true;
        }
        syncedSelection = wanted;
        ShaderPackRuntime rt = runtime();
        if (wanted.isEmpty()) {
            pendingOptionPersistFailed = false;
            rt.deactivate();
            rt.resetOptionValues(java.util.Map.of());
            // T1-2f: no pack - the face table's mc_Entity column returns to raw ids.
            // T1-2: no pack - the terrain's auxiliary columns stand down too.
            clearTerrainPackSeats();
            failedSelectionFingerprint = null;
            return true;
        }
        if (!fileChangeRetry) {
            // A fresh selection (initial load, pack switch or explicit reselect)
            // seeds both the applied/persisted overrides automatic recompiles
            // compile from and the pending menu overlay. The file-change retry
            // keeps both: pending edits stay pending instead of being dropped,
            // and the retry compiles only the applied/persisted set.
            pendingOptionPersistFailed = false;
            rt.resetOptionValues(
                    cfg.shaders.shaderPackOptionOverrides.getOrDefault(wanted, java.util.Map.of()));
        }
        boolean activated = rt.activate(wanted);
        if (activated && rt.compiledPack() != null) {
            // T1-2f: the terrain face table packs mc_Entity through this pack's
            // block.properties settings from the next table build on.
            FacetTerrainDriver.setPackBlockSettings(rt.compiledPack().blockSettings());
            // T1-2: the compiled pack's terrain vertex requirements reach the
            // mesher and the resident store through the driver's seat.
            FacetTerrainDriver.setPackVertexRequirements(
                    rt.compiledPack().terrainPrograms().vertexRequirements());
        } else {
            // BH13-1: activation failed (or produced no compiled pack) - the
            // runtime deactivated the previous pack, so its terrain build
            // contract must not stay in force: clear the seats to the no-pack
            // form, matching the state the runtime reports (no pack active).
            clearTerrainPackSeats();
        }
        failedSelectionFingerprint = !activated
                && rt.activationMachine().state() == PackActivationMachine.State.COMPILE_FAILED
                ? packFingerprint(wanted) : null;
        return activated;
    }

    /**
     * Whether the compile-failed pack's files changed since the failure was
     * cached. Recomputed at most once a second - the sync runs on the frame path,
     * and a directory listing per frame buys nothing.
     */
    private static boolean failedPackChangedOnDisk(String packName) {
        if (failedSelectionFingerprint == null) {
            return false;
        }
        long now = System.nanoTime();
        if (now - failedFingerprintLastCheckNanos < 1_000_000_000L) {
            return false;
        }
        failedFingerprintLastCheckNanos = now;
        String current = packFingerprint(packName);
        return current != null && !current.equals(failedSelectionFingerprint);
    }

    /** The selected pack's on-disk fingerprint (see the two-arg seat). */
    private static String packFingerprint(String packName) {
        Path root = runtime().shaderpacksRoot();
        if (root == null) {
            return null;
        }
        return packFingerprint(root, packName);
    }

    /**
     * A cheap on-disk fingerprint of a pack over an explicit shaderpacks root:
     * the pack entry itself (a folder or a zip file) plus EVERY entry of its
     * resolved shaders tree, walked recursively, each as name:size:mtime. The
     * pack name goes through the same single-segment guard activation uses
     * ({@link ShaderPackRuntime#resolvePackEntry(Path, String)}), so a malformed
     * selection (a separator, {@code .}/{@code ..}, an absolute path, a NUL, or
     * a symlink leaving the shaderpacks root) returns null before touching the
     * filesystem. The tree is resolved through the same shared shallow-root
     * search activation compiles and the directory manager validates against
     * ({@link ShaderPackRuntime#findShadersRoot(Path)}): top-level
     * {@code shaders/}, a case-variant {@code SHADERS/}, or a nested
     * {@code MyPack/MyPack/shaders/} or deeper wrapper tree within the shared
     * directory budget, so a pack without a shaders root cannot walk a deep
     * unrelated tree on every retry check. A zip pack still contributes only
     * the archive file itself. The recursion is BH13-2: dimension programs
     * live one level deeper ({@code shaders/world0/} and friends) and shared
     * includes under lib/ subdirectories, so the previous direct-children-only
     * walk was blind to an in-place edit of exactly the files a user fixes
     * after a compile failure - the fingerprint never moved and the T1-5g
     * retry never fired.
     * The walk runs at most once a second and only while a selection sits in
     * COMPILE_FAILED, so the full listing stays cheap. Null when the name is
     * rejected or the fingerprint cannot be read - an unreadable pack never
     * triggers a retry.
     */
    static String packFingerprint(Path root, String packName) {
        try {
            Path pack = ShaderPackRuntime.resolvePackEntry(root, packName);
            if (pack == null) {
                return null;
            }
            StringBuilder out = new StringBuilder();
            appendFingerprint(out, pack);
            Path shaders = Files.isDirectory(pack)
                    ? ShaderPackRuntime.findShadersRoot(pack) : null;
            if (shaders != null) {
                List<Path> entries = new ArrayList<>();
                try (java.util.stream.Stream<Path> stream = Files.walk(shaders)) {
                    stream.forEach(entries::add);
                }
                entries.sort(java.util.Comparator.comparing(Path::toString));
                for (Path entry : entries) {
                    appendFingerprint(out, entry);
                }
            }
            return out.toString();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static void appendFingerprint(StringBuilder out, Path path) throws IOException {
        out.append(path.getFileName()).append(':')
                .append(Files.size(path)).append(':')
                .append(Files.getLastModifiedTime(path).toMillis()).append(';');
    }

    /**
     * The T1-5a failure notification seat: the world-pass-end mixin must never
     * break the frame, so it swallows what {@link #onWorldPassEnd()} throws - but
     * no longer silently. The first swallowed failure is logged with its stack
     * trace, every 600th with a running count, and the count stays readable here;
     * a failure that also spends the pack's budget still reaches the user through
     * the Q-A chat notification on the terminal FAILED transition. The count
     * itself lives in the core registry {@link WorldPassEndFailures}: the
     * Vulkan backend's verify summary reads it there, and this module's classes
     * are not visible to it.
     */
    public static void noteWorldPassEndFailure(Throwable failure) {
        long count = WorldPassEndFailures.note();
        if (count == 1L) {
            LOGGER.error("Shader pack world-pass end failed; the frame continues"
                    + " without this frame's pack recording", failure);
        } else if (count % 600L == 0L) {
            LOGGER.warn("Shader pack world-pass end has failed {} times", count, failure);
        }
    }

    /** How many world-pass-end failures the mixin seat has swallowed (T1-5a). */
    public static long worldPassEndFailures() {
        return WorldPassEndFailures.count();
    }

    /** Swallowed camera-feed failures: counted and logged like the pass-end seat's. */
    private static final AtomicLong cameraFeedFailures = new AtomicLong();
    private static final AtomicLong fogFeedFailures = new AtomicLong();

    /**
     * The camera-feed seat's failure notification (the T1-5a pattern): the feed
     * hook must never break the frame, so the mixin swallows what
     * {@link #onCameraSetupComplete(float)} throws - counted and logged here,
     * never silent. A frame whose feed failed keeps the previous frame's state,
     * which is exactly the failure the count exists to make visible.
     */
    public static void noteCameraFeedFailure(Throwable failure) {
        long count = cameraFeedFailures.incrementAndGet();
        if (count == 1L) {
            LOGGER.error("Shader pack camera feed failed; the frame continues"
                    + " with the previous frame's pack state", failure);
        } else if (count % 600L == 0L) {
            LOGGER.warn("Shader pack camera feed has failed {} times", count, failure);
        }
    }

    /** How many camera-feed failures the mixin seat has swallowed. */
    public static long cameraFeedFailures() {
        return cameraFeedFailures.get();
    }

    /** The partial ticks of the pass whose head ran last (the return takes none). */
    private static float passPartialTicks;

    /**
     * Whether the current world pass still owes its frame-state feed: set by the
     * pass head, consumed by the camera-setup hook ({@link #onCameraSetupComplete}),
     * so the feed runs exactly once per pass, after the camera is set up.
     */
    private static boolean passFeedPending;

    private static final Runnable EARLY_PASS_FINISHER = ShaderPackAccess::finishPassForReadback;

    /**
     * The world pass' head (Sol ruling, SOL-LANE2WINDOWS-RULING-2026-11-29): the
     * selection sync, the pack constants' refresh on the frame state, the feed's
     * arming, and the opening of the Lane 2 capture. The head opens the native
     * command buffer when needed; pack draws wait for RETURN while the world
     * draws into the capture. The frame state itself is NOT fed here: at the pass
     * head the GL matrix state is still the previous frame's 2D GUI state, so the
     * feed waits for the camera setup (diagnosis T0-4a).
     */
    public static void onWorldPassBegin(float partialTicks) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.world == null || mc.getRenderViewEntity() == null) {
            return;
        }
        ShaderPackRuntime rt;
        synchronized (ShaderPackAccess.class) {
            syncSelection();
            rt = runtime();
            String dimensionName = ShaderFrameStateFeeder.dimensionNameOf(mc.world);
            String failedDimensionBefore = rt.failedDimensionName();
            // Dimension supply (R-203) and failed-dimension recovery (#6881):
            // an active pack follows the world's dimension, and a pack left
            // COMPILE_FAILED by a failed dimension recompile is retried when
            // the world is in a different dimension. This runs before the
            // !packActive return: returning to the previously working dimension
            // must reactivate the pack instead of leaving it wedged. The
            // runtime never retries the same failing dimension, preserving the
            // COMPILE_FAILED/file-change-fingerprint contract for that case.
            recoverFailedDimension(rt, dimensionName);
            boolean dimensionRecompiled = rt.noteDimension(dimensionName);
            // A recompile swaps the compiled pack, so its terrain seats are
            // re-supplied exactly as an activation through syncSelection does.
            if (dimensionRecompiled && rt.compiledPack() != null) {
                FacetTerrainDriver.setPackBlockSettings(rt.compiledPack().blockSettings());
                FacetTerrainDriver.setPackVertexRequirements(
                        rt.compiledPack().terrainPrograms().vertexRequirements());
                failedSelectionFingerprint = null;
            }
            if (!rt.packActive()) {
                // The dimension recompile failed: activate() deactivated the
                // old dimension's pack first, so the runtime holds no pack -
                // the terrain build contract falls back to the no-pack form
                // exactly as on a failed activation (BH13-1's seat contract;
                // this was the one deactivation path that did not come through
                // the clear), and the failure's fingerprint is recorded so the
                // T1-5g retry can release it when the pack's files change on
                // disk, again exactly as syncSelection records it there. The
                // fingerprint is recomputed only on the failure/retry frame,
                // not on every frame of an unchanged failing dimension.
                clearTerrainPackSeats();
                boolean dimensionFailureOrRetry =
                        (failedDimensionBefore == null && rt.failedDimensionName() != null)
                                || (failedDimensionBefore != null
                                        && !ShaderPackRuntime.sameDimensionName(
                                                failedDimensionBefore, dimensionName));
                if (dimensionFailureOrRetry) {
                    failedSelectionFingerprint =
                            rt.activationMachine().state() == PackActivationMachine.State.COMPILE_FAILED
                                    ? packFingerprint(syncedSelection) : null;
                }
                return;
            }
        }
        passPartialTicks = partialTicks;
        // The pack's own constants ride on the frame state, refreshed here from the
        // compiled pack; the feeder consumes them when the feed runs.
        org.soutalab.facet.shader.uniforms.ShaderFrameState state =
                rt.compiledPack().frameState();
        refreshShadowConstants(rt.compiledPack(), state);
        passFeedPending = true;
        // The native frame seat lives on ShaderPackRuntime (the forge module cannot name
        // LWJGL types); the frame owner opens it there for the duration of one frame.
        if (!ShaderPackRuntime.nativeFrameOpen()
                && org.soutalab.facet.vulkan.FacetBackends.current()
                        instanceof org.soutalab.facet.vulkan.VulkanBackendAdapter backend) {
            backend.facet$beginPackFrame();
        }
        ShaderPackRuntime.setEarlyPassFinisher(EARLY_PASS_FINISHER);
        rt.beginSeatedCapture();
    }

    /**
     * The camera setup's return (diagnosis T0-4a): the frame-state feed of the pass
     * whose head armed it. The pass' camera setup has just run, so the GL matrices
     * the feeder samples - model view, projection, fog colour - are this frame's
     * 3D world state. A second camera setup in the same pass (the anaglyph second
     * eye) finds the feed already consumed and does nothing: one feed per pass.
     */
    public static void onCameraSetupComplete(float partialTicks) {
        if (!passFeedPending) {
            return;
        }
        passFeedPending = false;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.world == null || mc.getRenderViewEntity() == null) {
            return;
        }
        ShaderPackRuntime rt;
        synchronized (ShaderPackAccess.class) {
            rt = runtime();
            if (!rt.packActive()) {
                return;
            }
        }
        // Feed the pack's frame state from the live world, seat or no seat.
        float[] halfLives = packSmoothingHalfLives(rt.compiledPack());
        ShaderFrameStateFeeder.fill(mc, rt.compiledPack().frameState(), partialTicks,
                halfLives[0], halfLives[1], halfLives[2]);
    }

    /**
     * The shadow supply sweep's gate and camera (R-176 ruling (a)): the sweep
     * at the end of the world pass' block-entity drive runs only when the
     * frame's state has actually been fed (the camera-setup hook consumed the
     * pending feed - a pass whose camera setup never ran keeps the previous
     * frame's shadow volume, and sweeping against it would supply casters for
     * a volume the shaders are not using) and the active pack's plan carries
     * a shadow pass that asks for block-entity casters. The capture
     * side of the gate (an open Lane 2 capture) is the caller's own read.
     *
     * @return the shadow viewpoint as a culling camera over the fed state, or
     *         null when the sweep must not run this pass
     */
    public static ShadowFrustumCamera shadowSupplyCameraOrNull() {
        return shadowSupplyCameraOrNull(false);
    }

    /**
     * The entity shadow supply sweep's gate and camera (R-176 Slice 3,
     * ruling (f)): the block-entity sweep's gate with the plan condition
     * narrowed to the shadow pass' entity directive - a pack that asks its
     * shadow pass for block-entity casters only does not earn an entity
     * sweep, and one that asks for entities only still does.
     *
     * @return the shadow viewpoint as a culling camera over the fed state, or
     *         null when the entity sweep must not run this pass
     */
    public static ShadowFrustumCamera shadowEntitySupplyCameraOrNull() {
        return shadowSupplyCameraOrNull(true);
    }

    private static ShadowFrustumCamera shadowSupplyCameraOrNull(boolean entitiesOnly) {
        if (passFeedPending) {
            return null;
        }
        ShaderPackRuntime rt;
        synchronized (ShaderPackAccess.class) {
            rt = runtime();
            if (!rt.packActive()) {
                return null;
            }
        }
        org.soutalab.facet.shader.compiler.CompiledShaderPack pack = rt.compiledPack();
        if (pack == null) {
            return null;
        }
        // Track 3: skip the shadow-only entity / block-entity supply sweep on frames where
        // ShadowMapReuseController will reuse the cached shadow map (skipShadowForCacheReuse).
        // This runs inside RenderGlobal.renderEntities after setupCameraTransform, setupTerrain,
        // and updateChunks have completed, so frameState and terrainResidencyGeneration already
        // match what PackFrameExecutor.executeFrame will observe at world-pass end.
        if (rt.willReuseShadowThisFrame()) {
            return null;
        }
        // D-1 (PERF-SCOUT5): the plan scan below is resolved through a per-mode
        // cache. Every gate above still runs on every call, in the original
        // order; only the scan is keyed. The camera itself is a fresh wrapper
        // per call (its setPosition state is the caller's own), built over the
        // feeder's cached frustum/pose.
        // Equivalence with the original per-call scan: a compiled pack's
        // execution plan is immutable for the pack instance's lifetime (every
        // OrderedPass is a record with copied lists and final flags, and the
        // per-mode cull distance - ShadowPass.entityCullDistance for the
        // entity sweep, ShadowPass.terrainCullDistance for the block-entity
        // sweep - is a pure function of the pass' multipliers and the frame
        // state's shadowDistance), so the first
        // matching ShadowPass - and therefore the supply distance, or its
        // absence - is a function of exactly (pack instance, entitiesOnly,
        // state.shadowDistance). That is the whole key; a recompiled pack is a
        // new instance and misses. Multiple ShadowPasses are handled exactly
        // as the scan handled them: the cached value is the FIRST match's,
        // stored per mode, never a merged or last-wins value.
        float shadowDistance = pack.frameState().shadowDistance;
        if (pack != cachedSupplyPack
                || Float.compare(shadowDistance, cachedSupplyShadowDistance) != 0) {
            cachedSupplyPack = pack;
            cachedSupplyShadowDistance = shadowDistance;
            cachedSupplyBeResolved = false;
            cachedSupplyEntityResolved = false;
        }
        Float supplyDistance;
        if (entitiesOnly ? cachedSupplyEntityResolved : cachedSupplyBeResolved) {
            supplyDistance = entitiesOnly ? cachedSupplyEntityDistance : cachedSupplyBeDistance;
        } else {
            supplyDistance = null;
            for (org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass ordered
                    : pack.executionPlan().passes()) {
                if (ordered instanceof org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass.ShadowPass shadow
                        && (entitiesOnly ? shadow.renderEntities() : shadow.renderBlockEntities())) {
                    var state = pack.frameState();
                    // Each sweep is gated by its own multiplier (issue #442's
                    // contract, the same split PackFrameExecutor applies at
                    // its window seats): the entity sweep by
                    // entityShadowDistanceMul, the block-entity sweep by
                    // shadowDistanceRenderMul. Resolving BOTH sweeps through
                    // entityCullDistance was the q-facet-shadow-0086 defect:
                    // Complementary declares entityShadowDistanceMul = 0.125
                    // (its shadow program fades entity casters out by
                    // shadowDistance * 0.125 + 2), so the block-entity sweep
                    // inherited a 24 m supply sphere at shadowDistance 192
                    // instead of its terrain gate of 192 m, and counted zero
                    // hits in scenes whose block-entity casters sit beyond
                    // 24 m - while BSL, which declares no entity multiplier
                    // (neutral 1.0 = gate off), swept normally.
                    supplyDistance = entitiesOnly
                            ? shadow.entityCullDistance(state.shadowDistance)
                            : shadow.terrainCullDistance(state.shadowDistance);
                    break;
                }
            }
            if (entitiesOnly) {
                cachedSupplyEntityResolved = true;
                cachedSupplyEntityDistance = supplyDistance;
            } else {
                cachedSupplyBeResolved = true;
                cachedSupplyBeDistance = supplyDistance;
            }
        }
        if (supplyDistance == null) {
            return null;
        }
        var state = pack.frameState();
        noteShadowSupplyInputs(pack, entitiesOnly, supplyDistance, state);
        return ShadowFrustumCamera.of(state, supplyDistance);
    }

    // The supply frustum's inputs, printed whenever they change (q-facet-shadow-0086
    // item (1)): the constants the supply camera is built from and the per-mode
    // supply distance they resolved to. The 0082 investigation could not pin
    // Complementary's all-zero sweep counters from the leg logs because no log
    // line carried these values; this line is the permanent record, keyed on
    // the full input set so a steady frame prints nothing.
    // One printed-key slot per sweep mode: the two sweeps alternate within a
    // frame, so a single shared slot would re-print on every call.
    private static final class SupplyDiagKey {
        org.soutalab.facet.shader.compiler.CompiledShaderPack pack;
        float distance = Float.NaN;
        float supply = Float.NaN;
        Float fov;
        float near = Float.NaN;
        float far = Float.NaN;
        float sunPath = Float.NaN;
        float interval = Float.NaN;
    }

    private static final SupplyDiagKey[] SUPPLY_DIAG_KEYS = {new SupplyDiagKey(), new SupplyDiagKey()};

    private static void noteShadowSupplyInputs(
            org.soutalab.facet.shader.compiler.CompiledShaderPack pack, boolean entitiesOnly,
            float supplyDistance,
            org.soutalab.facet.shader.uniforms.ShaderFrameState state) {
        SupplyDiagKey key = SUPPLY_DIAG_KEYS[entitiesOnly ? 1 : 0];
        if (pack == key.pack
                && Float.compare(state.shadowDistance, key.distance) == 0
                && Float.compare(supplyDistance, key.supply) == 0
                && java.util.Objects.equals(state.shadowFov, key.fov)
                && Float.compare(state.shadowNearPlane, key.near) == 0
                && Float.compare(state.shadowFarPlane, key.far) == 0
                && Float.compare(state.sunPathRotation, key.sunPath) == 0
                && Float.compare(state.shadowIntervalSize, key.interval) == 0) {
            return;
        }
        key.pack = pack;
        key.distance = state.shadowDistance;
        key.supply = supplyDistance;
        key.fov = state.shadowFov;
        key.near = state.shadowNearPlane;
        key.far = state.shadowFarPlane;
        key.sunPath = state.sunPathRotation;
        key.interval = state.shadowIntervalSize;
        LOGGER.info("FACET shadow supply inputs: mode={} shadowDistance={} shadowFov={} "
                        + "near={} far={} sunPathRotation={} intervalSize={} supplyDistance={}",
                entitiesOnly ? "entities" : "blockEntities",
                state.shadowDistance, state.shadowFov, state.shadowNearPlane,
                state.shadowFarPlane, state.sunPathRotation, state.shadowIntervalSize,
                supplyDistance);
    }

    // D-1 selection cache fields (see the gate above for the equivalence note).
    private static org.soutalab.facet.shader.compiler.CompiledShaderPack cachedSupplyPack;
    private static float cachedSupplyShadowDistance = Float.NaN;
    private static boolean cachedSupplyBeResolved;
    private static Float cachedSupplyBeDistance;
    private static boolean cachedSupplyEntityResolved;
    private static Float cachedSupplyEntityDistance;

    /**
     * The fog setup's return (hunt H1-09): the camera-setup feed above ran
     * before the host set this frame's fog (in the world pass, the fog colour
     * update and the fog setup follow the camera transform), so the fog facts
     * it sampled were the previous frame's. This seat re-samples just the fog
     * now that the setup has run; the pass renders nothing before it, so the
     * state the executor consumes later in the same pass carries this frame's
     * fog. A frame with no active pack does nothing.
     */
    public static void onFogSetupComplete() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.world == null || mc.getRenderViewEntity() == null) {
            return;
        }
        ShaderPackRuntime rt;
        synchronized (ShaderPackAccess.class) {
            rt = runtime();
            if (!rt.packActive()) {
                return;
            }
        }
        ShaderFrameStateFeeder.fillFog(rt.compiledPack().frameState());
        ShaderFrameStateFeeder.noteFogSetupObserved();
    }

    /** Records a fog re-sample failure the mixin seat swallowed (cf. the camera feed). */
    public static void noteFogFeedFailure(Throwable failure) {
        long count = fogFeedFailures.incrementAndGet();
        if (count == 1L) {
            LOGGER.error("Shader pack fog re-sample failed; the frame continues"
                    + " with the camera-setup fog reading", failure);
        } else if (count % 600L == 0L) {
            LOGGER.warn("Shader pack fog re-sample has failed {} times", count, failure);
        }
    }

    /** How many fog re-sample failures the mixin seat has swallowed. */
    public static long fogFeedFailures() {
        return fogFeedFailures.get();
    }

    /**
     * Refreshes the frame state's shadow constants from the active pack: the sun
     * path rotation plus the shadow directives' camera shape (distance, fov, near
     * and far planes, snapping interval) - the compiled dimension's program set
     * directives, the same source the runtime reads the shadow extent from. A pack
     * whose directives cannot be read falls back to the directive defaults (no
     * rotation, the pre-directive 160 extent, orthographic, 0.05 / 256 planes,
     * interval 2) - with the failure logged, not swallowed (Q-3).
     */
    private static void refreshShadowConstants(
            org.soutalab.facet.shader.compiler.CompiledShaderPack compiled,
            org.soutalab.facet.shader.uniforms.ShaderFrameState state) {
        try {
            var directives = compiled.sourcePack().getProgramSet(compiled.dimensionName())
                    .getPackDirectives();
            var shadow = directives.getShadowDirectives();
            state.sunPathRotation = directives.getSunPathRotation();
            state.shadowDistance = shadow.getDistance();
            state.shadowFov = shadow.getFov();
            state.shadowNearPlane = shadow.getNearPlane();
            state.shadowFarPlane = shadow.getFarPlane();
            state.shadowIntervalSize = shadow.getIntervalSize();
        } catch (RuntimeException e) {
            LOGGER.warn("Failed to read shadow constants for dimension '{}', "
                    + "falling back to the directive defaults", compiled.dimensionName(), e);
            state.sunPathRotation = 0.0f;
            state.shadowDistance = 160.0f;
            state.shadowFov = null;
            state.shadowNearPlane = 0.05f;
            state.shadowFarPlane = 256.0f;
            state.shadowIntervalSize = 2.0f;
        }
    }

    /**
     * The active pack's parsed directives for the current dimension, or null
     * when no pack is active (or its directives cannot be read): the bridge
     * the HUD-side directive consumers read - the vignette and underwater
     * overlay gates and the clouds override, whose vanilla seats run outside
     * the pack frame and so cannot read the plan. A failed read degrades to
     * "no pack", leaving vanilla behavior untouched, never to a broken frame.
     */
    public static org.soutalab.facet.shader.shaderpack.PackDirectives activePackDirectives() {
        try {
            synchronized (ShaderPackAccess.class) {
                ShaderPackRuntime rt = runtime();
                if (!rt.packActive() || rt.compiledPack() == null) {
                    return null;
                }
                return rt.compiledPack().sourcePack()
                        .getProgramSet(rt.compiledPack().dimensionName())
                        .getPackDirectives();
            }
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    /**
     * The active pack's smoothing halflives, {wetness, dryness, eyeBrightness}
     * in seconds: the compiled dimension's program set directives, the same
     * source the runtime reads the shadow constants from. The directives
     * themselves are deciseconds (600 / 200 / 10 by default), so the
     * seconds forms are read here; a pack whose directives cannot be read
     * falls back to those defaults in seconds (60 / 20 / 1) - with the
     * failure logged,
     * not swallowed (Q-3).
     */
    private static final float[] SCRATCH_SMOOTHING_HALF_LIVES = new float[3];

    private static float[] packSmoothingHalfLives(
            org.soutalab.facet.shader.compiler.CompiledShaderPack compiled) {
        try {
            var directives = compiled.sourcePack().getProgramSet(compiled.dimensionName())
                    .getPackDirectives();
            SCRATCH_SMOOTHING_HALF_LIVES[0] = directives.wetnessHalfLifeSeconds();
            SCRATCH_SMOOTHING_HALF_LIVES[1] = directives.drynessHalfLifeSeconds();
            SCRATCH_SMOOTHING_HALF_LIVES[2] = directives.eyeBrightnessHalfLifeSeconds();
            return SCRATCH_SMOOTHING_HALF_LIVES;
        } catch (RuntimeException e) {
            LOGGER.warn("Failed to read smoothing half-lives for dimension '{}', "
                    + "falling back to the directive defaults", compiled.dimensionName(), e);
            SCRATCH_SMOOTHING_HALF_LIVES[0] = 60.0f;
            SCRATCH_SMOOTHING_HALF_LIVES[1] = 20.0f;
            SCRATCH_SMOOTHING_HALF_LIVES[2] = 1.0f;
            return SCRATCH_SMOOTHING_HALF_LIVES;
        }
    }

    /**
     * The world pass' return: the pack frame is recorded now, with the capture the
     * head opened feeding its Lane 2 windows; the capture settles on the recording's
     * outcome and the frame promotes only on success (Q-B ruling,
     * OPUS-PACK-RUNTIME-RULING-2026-11-29). Then the pack window closes, so the
     * window spans exactly the world pass. The seat itself stays open - the frame
     * owner closes it at the frame's end, which is also the window's backstop close.
     */
    public static void onWorldPassEnd() {
        try {
            recordSeatedPackFrame();
        } finally {
            // A pass whose camera setup never ran (or whose end is reached by an
            // unusual path) must not leak its armed feed into the next pass.
            passFeedPending = false;
            ShaderPackRuntime.endPackWindow();
        }
    }

    /** Records the seated pack frame from the live world state, at the pass' return or ahead of a readback. */
    private static void recordSeatedPackFrame() {
        Minecraft mc = Minecraft.getMinecraft();
        ShaderPackRuntime rt;
        synchronized (ShaderPackAccess.class) {
            rt = runtime();
        }
        // One seat snapshot for the whole pass end (E-3): the open flag, the
        // swapchain targets and the frame id below all name the same seated
        // frame, instead of three separately locked reads that a restamp or
        // a frame boundary could tear apart.
        ShaderPackRuntime.SeatSnapshot seat = ShaderPackRuntime.seatSnapshot();
        if (mc.world != null && mc.getRenderViewEntity() != null && rt.packActive()
                && seat.open()) {
            org.soutalab.facet.vulkan.pack.Lane2CaptureSession session =
                    ShaderPackRuntime.seatCaptureSession();
            PackFrameEnvironment.Lane2Windows lane2 = session != null
                    ? new org.soutalab.facet.vulkan.pack.PackLane2Windows(session)
                    : PackFrameEnvironment.Lane2Windows.NONE;
            PackFrameEnvironment env;
            org.soutalab.facet.vulkan.FramePassTimings.begin("packEnvBuild");
            try {
                env = ShaderFrameStateFeeder.buildEnvironment(
                        mc, rt.compiledPack().frameState(), passPartialTicks,
                        seat.swapchainTargets(), lane2);
            } finally {
                org.soutalab.facet.vulkan.FramePassTimings.end("packEnvBuild");
            }
            FrameContext ctx = new FrameContext(seat.frameId(),
                    mc.world.getWorldTime() > Integer.MAX_VALUE ? Integer.MAX_VALUE
                            : (int) mc.world.getWorldTime(),
                    passPartialTicks);
            rt.finishSeatedCapture(ctx, env);
        } else if (ShaderPackRuntime.seatCaptureSession() != null) {
            // The pass cannot record (no world, no seat): the capture still
            // settles - as failed - so its held work replays through the fixed
            // path instead of stranding.
            rt.finishSeatedCapture(null, null);
        }
    }

    /**
     * A readback in the middle of the world pass (a mod's screenshot from RenderWorldLastEvent): the pack
     * frame is recorded now, so the picture read back is the finished one. Before the camera setup the
     * frame state is not fed yet and nothing is recorded; the pass then has no pack frame at all.
     */
    private static void finishPassForReadback() {
        if (passFeedPending) {
            return;
        }
        ShaderPackRuntime rt;
        synchronized (ShaderPackAccess.class) {
            rt = runtime();
        }
        try {
            recordSeatedPackFrame();
        } catch (Throwable failure) {
            noteWorldPassEndFailure(failure);
        } finally {
            rt.closePassAfterEarlyFinish();
        }
    }
}
