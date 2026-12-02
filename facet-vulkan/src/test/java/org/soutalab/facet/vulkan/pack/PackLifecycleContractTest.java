package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The lifecycle seats of the Neon pack diagnosis (NEON-PACK-DIAGNOSIS-2026-11-30,
 * T1-5a/5b/5c/5d/5e/5g), pinned in the source-shape form of
 * {@link PackSeatInstrumentContractTest}: the runtime seats are device-bound, so
 * the shapes are pinned here and the behaviour is carried by
 * {@link PackActivationMachineTest}'s transition tests. The seats pinned:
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
