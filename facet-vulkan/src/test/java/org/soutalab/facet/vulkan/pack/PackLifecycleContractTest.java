package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The lifecycle seats of the Neon pack diagnosis (NEON-PACK-DIAGNOSIS-2026-11-30,
 * T1-5a/5b/5c/5d/5e/5g). Two halves, per the repository rule that contract tests
 * execute the production path and source-shape pins are only for where the
 * shape itself is the contract:
 * <ul>
 *   <li>Execution: the device-free seats are driven directly - a frame seat
 *       whose driver factory throws an {@code Error} (or a
 *       {@code RuntimeException}) settles through {@code frameFailed} into
 *       BACKOFF and retries only after the seat-frame budget, both frame-exit
 *       paths settle an outstanding attempt exactly once, a compile-failed
 *       activation retains its selection and retries only through the explicit
 *       option-apply seat, and deactivating mid-attempt leaves nothing for the
 *       exit paths to double-settle.</li>
 *   <li>Structural pins: the remaining seats cannot execute in this module -
 *       {@code ShaderPackAccess} and the world-pass-end mixin live in forge122
 *       (not on this test classpath), and the final-stage success gate sits
 *       behind a live Vulkan executor. For those, which seat calls which is
 *       itself the wiring contract, so the call shapes are pinned in the
 *       source-shape form of {@link PackSeatInstrumentContractTest} and the
 *       behaviour behind them is carried by
 *       {@link PackActivationMachineTest}'s transition tests.</li>
 * </ul>
 * The seats pinned:
 * <ul>
 *   <li>5b - {@code ShaderPackRuntime.recordFrame} catches {@code Throwable}, so an
 *       {@code Error} settles through {@code frameFailed} + executor retirement
 *       instead of vanishing into the mixin's guard;</li>
 *   <li>5c/5d - {@code frameSucceeded} is called only for a recording whose final
 *       stage completed; a no-extent or final-skipped attempt settles as failed;</li>
 *   <li>5e - both frame-exit paths (the pack window close and the native-frame
 *       close) settle an outstanding attempt as abandoned;</li>
 *   <li>5a - the world-pass-end mixin guard reports to the access seat's failure
 *       counter/log instead of swallowing silently;</li>
 *   <li>5g - the forge access seat keeps a fingerprint of a compile-failed pack
 *       and invalidates the synced marker when the pack's files change.</li>
 *   <li>BH13-1/2 - the access seat clears the terrain pack seats on every
 *       outcome that leaves no pack active (not only the explicit no-pack
 *       selection), and the retry fingerprint walks the whole shaders/ tree
 *       recursively instead of stopping at its direct children.</li>
 * </ul>
 */
class PackLifecycleContractTest {

    private static final String VULKAN = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";
    private static final String FORGE = "forge122/src/main/java/org/soutalab/facet/forge/";
    private static final String RUNTIME = VULKAN + "pack/ShaderPackRuntime.java";
    private static final String ACCESS = FORGE + "ui/ShaderPackAccess.java";
    private static final String MIXIN = FORGE + "mixin/core/EntityRendererMixin.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    /** The body of one method: from its signature to the method-closing brace line after it. */
    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "the method exists: " + signature);
        int end = source.indexOf("\n    }\n", start);
        assertTrue(end > start, "the method body closes: " + signature);
        return source.substring(start, end);
    }

    @Test
    void recordFrameCatchesThrowableSoErrorsSettleAsFailures() throws IOException {
        String body = methodBody(read(RUNTIME), "private boolean recordFrame(");
        assertTrue(body.contains("catch (Throwable e)"),
                "an Error must reach frameFailed + retireExecutor, not escape unsettled (T1-5b)");
        assertTrue(body.contains("retireExecutor()"),
                "the throwable path retires the executor (Q-A section 2)");
        assertFalse(body.contains("catch (RuntimeException"),
                "the RuntimeException-only catch is the diagnosed seat (T1-5b)");
    }

    @Test
    void frameSucceededRequiresACompletedFinalStage() throws IOException {
        String body = methodBody(read(RUNTIME), "private boolean recordFrame(");
        int gate = body.indexOf("recorded && executor.lastFrameFinalCompleted()");
        assertTrue(gate >= 0,
                "success is gated on the recording AND its final stage (T1-5c/5d)");
        int succeeded = body.indexOf("machine.frameSucceeded(seatFrameId)");
        assertTrue(succeeded > gate, "frameSucceeded sits behind the gate");
        assertTrue(body.contains("frame did not complete"),
                "a no-extent or final-skipped attempt settles as a failure with a log line");
    }

    @Test
    void frameExitPathsSettleAnOutstandingAttempt() throws IOException {
        String runtime = read(RUNTIME);
        String window = methodBody(runtime, "public static void endPackWindow()");
        assertTrue(window.contains("settleOutstandingAttempt(s)"),
                "the window close settles an attempt whose return seat never ran (T1-5e)");
        String frame = methodBody(runtime, "public static void endNativeFrame(");
        assertTrue(frame.contains("settleOutstandingAttempt(s)"),
                "the native-frame close is the backstop for a frame that died mid-pass (T1-5e)");
        String settle = methodBody(runtime, "private static void settleOutstandingAttempt(PackSeatState s)");
        assertTrue(settle.contains("attemptAbandoned(s.seatFrameId)"),
                "the settle delegates to the machine's outstanding-flag accounting");
    }

    @Test
    void worldPassEndGuardReportsInsteadOfSwallowing() throws IOException {
        String mixin = read(MIXIN);
        String seat = methodBody(mixin, "facet$worldPassTimedEnd(");
        assertTrue(seat.contains("ShaderPackAccess.noteWorldPassEndFailure(failure)"),
                "the mixin guard reports the failure to the access seat (T1-5a)");
        assertFalse(seat.contains("catch (Throwable ignored)"),
                "the silent catch at this seat is the diagnosed defect (T1-5a)");
        String access = read(ACCESS);
        assertTrue(access.contains("noteWorldPassEndFailure"),
                "the access seat owns the failure counter and log (T1-5a)");
    }

    @Test
    void compileFailedSelectionRetriesOnlyWhenThePackChangesOnDisk() throws IOException {
        String access = read(ACCESS);
        String sync = methodBody(access, "public static synchronized boolean syncSelection()");
        assertTrue(sync.contains("State.COMPILE_FAILED"),
                "the retry seat is scoped to the compile-failed state (T1-5g)");
        assertTrue(sync.contains("failedPackChangedOnDisk(wanted)"),
                "the synced marker falls only when the failed pack's files changed (T1-5g)");
        assertTrue(access.contains("packFingerprint"),
                "the fingerprint of the failed pack is what the marker is checked against");
    }

    @Test
    void failedActivationClearsTheTerrainPackSeats() throws IOException {
        String access = read(ACCESS);
        String clear = methodBody(access, "private static void clearTerrainPackSeats()");
        assertTrue(clear.contains("FacetTerrainDriver.setPackBlockSettings(null)"),
                "the clear seat returns the face table's mc_Entity column to raw ids");
        assertTrue(clear.contains("FacetTerrainDriver.setPackVertexRequirements(null)"),
                "the clear seat stands the terrain's auxiliary columns down");
        String sync = methodBody(access, "public static synchronized boolean syncSelection()");
        assertTrue(sync.contains("clearTerrainPackSeats()"),
                "syncSelection clears the seats when no pack ends up active (BH13-1)");
        int failureClear = sync.indexOf("clearTerrainPackSeats()",
                sync.indexOf("boolean activated = rt.activate(wanted);"));
        assertTrue(failureClear > sync.indexOf("boolean activated = rt.activate(wanted);"),
                "the activation-failure path itself clears the seats, not only the"
                        + " explicit no-pack path (BH13-1)");
        String apply = methodBody(access, "public static synchronized boolean applyPendingOptions()");
        assertTrue(apply.contains("clearTerrainPackSeats()"),
                "a failed option recompile deactivated the pack inside the runtime, so"
                        + " applyPendingOptions clears the seats too (BH13-1)");
    }

    @Test
    void packFingerprintWalksTheShadersTreeRecursively() throws IOException {
        String access = read(ACCESS);
        String fingerprint = methodBody(access, "static String packFingerprint(Path root, String packName)");
        assertTrue(fingerprint.contains("Files.walk(shaders)"),
                "the fingerprint enumerates the whole shaders/ tree - dimension programs"
                        + " live in shaders/world0/ and includes under lib/, one level below"
                        + " the direct children the original walk stopped at (BH13-2)");
    }


    // ---- Execution: the device-free lifecycle seats, driven directly ----

    @TempDir
    Path shaderpacksRoot;

    /**
     * T1-5b executed: an {@code Error} thrown inside the frame seat (here by the
     * terrain-driver factory, the first thing {@code recordFrame} touches when
     * no executor exists yet) must not escape {@code onFrame} unsettled - it
     * settles as a frame failure into BACKOFF, and the retry is granted only
     * after the full first-backoff seat-frame budget, never earlier.
     */
    @Test
    void errorInTheFrameSeatSettlesAsAFailureAndRetriesAfterTheBudget() {
        ShaderPackRuntime runtime = new ShaderPackRuntime(shaderpacksRoot);
        PackActivationMachine machine = runtime.activationMachine();
        machine.activated("pack", 0L);
        int[] factoryCalls = {0};

        boolean recorded = runtime.onFrame(null, null, null, null, context -> {
            factoryCalls[0]++;
            throw new AssertionError("driver factory died with an Error");
        }, 1L, 0);

        assertFalse(recorded, "the Error settles the frame, it does not escape onFrame");
        assertEquals(1, factoryCalls[0]);
        assertEquals(PackActivationMachine.State.BACKOFF, machine.state());
        assertEquals(1, machine.frameFailures());
        assertEquals(1, machine.cumulativeFailures());
        assertEquals("frame_failed", machine.lastTransitionReason());
        assertFalse(machine.attemptOutstanding(), "the failed attempt is settled, not outstanding");
        assertNull(runtime.executor(), "no executor survives a frame that never built one");

        // One seat frame short of the budget the retry is still not due, and
        // polling onFrame neither invokes the factory nor moves the counters.
        for (int frame = 2; frame < 2 + PackActivationMachine.FIRST_BACKOFF_FRAMES - 1; frame++) {
            assertFalse(runtime.onFrame(null, null, null, null, context -> {
                factoryCalls[0]++;
                throw new AssertionError("must not run before the retry is due");
            }, frame, 0));
        }
        assertEquals(1, factoryCalls[0], "no attempt is granted inside the backoff wait");
        assertEquals(1, machine.frameFailures());

        // The budget-completing seat frame is the single retry; it fails the
        // same way and the second consecutive failure waits the longer budget.
        assertFalse(runtime.onFrame(null, null, null, null, context -> {
            factoryCalls[0]++;
            throw new AssertionError("retry died with an Error too");
        }, 61L, 0));
        assertEquals(2, factoryCalls[0], "exactly one retry attempt was granted");
        assertEquals(1, machine.retries());
        assertEquals(2, machine.frameFailures());
        assertEquals(PackActivationMachine.State.BACKOFF, machine.state());
        runtime.deactivate();
    }

    /** The RuntimeException twin of T1-5b: same settle, same BACKOFF entry. */
    @Test
    void runtimeExceptionInTheFrameSeatSettlesTheSameWay() {
        ShaderPackRuntime runtime = new ShaderPackRuntime(shaderpacksRoot);
        PackActivationMachine machine = runtime.activationMachine();
        machine.activated("pack", 0L);

        assertFalse(runtime.onFrame(null, null, null, null, context -> {
            throw new IllegalStateException("driver factory died");
        }, 1L, 0));

        assertEquals(PackActivationMachine.State.BACKOFF, machine.state());
        assertEquals(1, machine.frameFailures());
        assertFalse(machine.attemptOutstanding());
        runtime.deactivate();
    }

    /**
     * T1-5e executed: both frame-exit paths - the pack window close and the
     * native-frame close - settle an outstanding attempt as abandoned exactly
     * once; a second close of either kind never double-counts.
     */
    @Test
    void bothFrameExitPathsSettleAnOutstandingAttemptExactlyOnce() {
        ShaderPackRuntime runtime = new ShaderPackRuntime(shaderpacksRoot);
        PackActivationMachine machine = runtime.activationMachine();
        machine.activated("pack", 0L);
        assertTrue(machine.frameAttemptDue(1L), "the attempt is granted");
        assertTrue(machine.attemptOutstanding());

        ShaderPackRuntime.endPackWindow();
        assertFalse(machine.attemptOutstanding(), "the window close settled the attempt");
        assertEquals(1, machine.frameFailures(), "an abandoned attempt counts as a failure");
        assertEquals(PackActivationMachine.State.BACKOFF, machine.state());

        ShaderPackRuntime.endPackWindow();
        assertEquals(1, machine.frameFailures(), "a second window close settles nothing twice");

        // Grant the backoff retry, then let the native-frame close be the
        // backstop that settles it.
        int polls = 0;
        while (!machine.frameAttemptDue(2L + polls) && polls < 10_000) {
            polls++;
        }
        assertEquals(PackActivationMachine.FIRST_BACKOFF_FRAMES - 1, polls,
                "the retry is granted on the budget-completing poll");
        assertTrue(machine.attemptOutstanding());
        ShaderPackRuntime.endNativeFrame(ShaderPackRuntime.SeatCloseReason.BOUNDARY);
        assertFalse(machine.attemptOutstanding(), "the native-frame close settled the retry");
        assertEquals(2, machine.frameFailures());
        assertEquals(PackActivationMachine.State.BACKOFF, machine.state());

        ShaderPackRuntime.endNativeFrame(ShaderPackRuntime.SeatCloseReason.BOUNDARY);
        assertEquals(2, machine.frameFailures(), "a second frame close settles nothing twice");
        runtime.deactivate();
    }

    /**
     * The compile-failed lifecycle executed end to end on the runtime: a pack
     * that cannot activate retains its selection in COMPILE_FAILED, the frame
     * seat never attempts it, only the explicit option-apply seat retries it,
     * and deactivation clears the selection so nothing retries afterwards.
     */
    @Test
    void compileFailedActivationRetainsSelectionAndRetriesOnlyExplicitly() {
        ShaderPackRuntime runtime = new ShaderPackRuntime(shaderpacksRoot);
        PackActivationMachine machine = runtime.activationMachine();

        assertFalse(runtime.activate("missing-pack"), "a missing pack cannot activate");
        assertEquals(PackActivationMachine.State.COMPILE_FAILED, machine.state());
        assertEquals("missing-pack", machine.selectedName(),
                "the failed selection is retained so the state stays visible (T1-5g)");
        assertEquals("compile_failed", machine.lastTransitionReason());
        assertEquals(1, machine.compileFailures());
        assertFalse(runtime.packActive());
        assertNull(runtime.compiledPack());
        assertNull(runtime.activePackName());

        int[] factoryCalls = {0};
        for (int frame = 0; frame < 100; frame++) {
            assertFalse(runtime.onFrame(null, null, null, null, context -> {
                factoryCalls[0]++;
                throw new AssertionError("a compile-failed pack must never attempt a frame");
            }, frame, 0));
        }
        assertEquals(0, factoryCalls[0], "polling never releases COMPILE_FAILED");
        assertEquals(1, machine.compileFailures(), "and never recompiles on its own");

        assertFalse(runtime.applyPendingOptions(),
                "the explicit option-apply seat retries the retained selection - still missing");
        assertEquals(2, machine.compileFailures(), "exactly one explicit retry happened");
        assertEquals(PackActivationMachine.State.COMPILE_FAILED, machine.state());

        runtime.deactivate();
        assertEquals(PackActivationMachine.State.OFF, machine.state());
        assertNull(machine.selectedName());
        assertFalse(runtime.applyPendingOptions(), "with no selection there is nothing to retry");
        assertEquals(2, machine.compileFailures());
    }

    /**
     * The pack-form boundaries of activation: a folder without {@code shaders/}
     * and a regular file that is not a zip both settle as compile failures
     * (never as a half-active pack), each replacing the retained selection.
     */
    @Test
    void unusablePackFormsSettleAsCompileFailures() throws IOException {
        ShaderPackRuntime runtime = new ShaderPackRuntime(shaderpacksRoot);
        PackActivationMachine machine = runtime.activationMachine();

        Files.createDirectories(shaderpacksRoot.resolve("folder-without-shaders"));
        assertFalse(runtime.activate("folder-without-shaders"));
        assertEquals(PackActivationMachine.State.COMPILE_FAILED, machine.state());
        assertEquals("folder-without-shaders", machine.selectedName());
        assertFalse(runtime.packActive());

        Files.writeString(shaderpacksRoot.resolve("not-a-pack.txt"), "plain text");
        assertFalse(runtime.activate("not-a-pack.txt"));
        assertEquals(PackActivationMachine.State.COMPILE_FAILED, machine.state());
        assertEquals("not-a-pack.txt", machine.selectedName(),
                "the newest failed selection replaces the previous one");
        assertEquals(2, machine.compileFailures());
        assertFalse(runtime.packActive());
        assertNull(runtime.compiledPack());
        runtime.deactivate();
    }

    /**
     * Deactivating while an attempt is outstanding clears the machine fully:
     * the frame-exit backstops afterwards settle nothing and count no failure
     * against the ended activation.
     */
    @Test
    void deactivateMidAttemptLeavesNothingForTheExitPathsToSettle() {
        ShaderPackRuntime runtime = new ShaderPackRuntime(shaderpacksRoot);
        PackActivationMachine machine = runtime.activationMachine();
        machine.activated("pack", 0L);
        assertTrue(machine.frameAttemptDue(1L));
        assertTrue(machine.attemptOutstanding());

        runtime.deactivate();
        assertEquals(PackActivationMachine.State.OFF, machine.state());
        assertNull(machine.selectedName());
        assertFalse(machine.attemptOutstanding());

        ShaderPackRuntime.endPackWindow();
        ShaderPackRuntime.endNativeFrame(ShaderPackRuntime.SeatCloseReason.ABANDON);
        assertEquals(0, machine.frameFailures(),
                "the ended activation is not charged for its abandoned attempt");
        assertEquals(PackActivationMachine.State.OFF, machine.state());
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative
                + " from " + Paths.get("").toAbsolutePath());
    }
}
