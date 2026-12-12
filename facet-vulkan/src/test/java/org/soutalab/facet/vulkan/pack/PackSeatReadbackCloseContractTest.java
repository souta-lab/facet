package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The seat-C fix (PACK-WAVE4-SEATC-FIX-2026-11-30), in the source-pin form of
 * {@code PackSeatInstrumentContractTest}: the seats are device-bound, so the
 * shapes are pinned here and the behaviour is read on the Wave 4 rerun leg.
 * The defect: the copy readback serve's ordering contract ends the open
 * unified frame buffer out of band ({@code submitOpenFrameBuffer}, driven by
 * the read side's {@code waitForIdle} and by the copy source submit), and that
 * finish used to leave the pack seat opened on the buffer open behind it - so
 * the seat's consumption met {@code beginPackRecording} with the frame buffer
 * no longer open and the seated frame failed into backoff at the world
 * capture's screenshot moment. The fix closes the seat with its buffer on
 * that exit path, under the owner's BOUNDARY disposition (D7: endNativeFrame
 * on every exit path). The closed-attempt census and the refusal warn stay in
 * place as the regression detectors; no seat reopen or retry is introduced.
 * The seat-order pins below are structural (the seats are device-bound, so
 * wiring order is a code-shape contract per AGENTS.md); the close-reason
 * disposition and the gate's named refusals are executed directly.
 */
class PackSeatReadbackCloseContractTest {

    private static final String ROOT = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";
    private static final String RUNTIME = ROOT + "pack/ShaderPackRuntime.java";
    private static final String COORDINATOR = ROOT + "FrameCoordinator.java";
    private static final String RECORDER = ROOT + "Lane2ImmediateRecorder.java";
    private static final String COPY_READ_SIDE = ROOT + "CopyReadSide.java";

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

    private static int occurrences(String source, String needle) {
        int count = 0;
        for (int at = source.indexOf(needle); at >= 0; at = source.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
    }

    @Test
    @DisplayName("seat C: the out-of-band buffer finish closes the seat in its finally, as BOUNDARY")
    void submitOpenFrameBufferClosesTheSeat() throws IOException {
        // #1561 split the queueing half out (queueOpenFrameBuffer) so the texture copy can append its
        // blit entry behind the frame entry and flush once; the seat close rides the finish, so it lives
        // in the queueing half, and the flushing form flushes only what it queued.
        String body = methodBody(read(RECORDER), "boolean queueOpenFrameBuffer()");
        int finish = body.indexOf("this.frame.facet$finishFrameBuffer();");
        int finallyAt = body.indexOf("} finally {", finish);
        int close = body.indexOf("endNativeFrame(", finallyAt);
        int reason = body.indexOf("SeatCloseReason.BOUNDARY", close);
        assertTrue(finish >= 0, "the out-of-band finish still ends the frame buffer");
        assertTrue(finallyAt > finish, "the finish runs inside a try whose finally carries the close");
        assertTrue(close > finallyAt, "the seat closes in the finish's finally, so a failed finish cannot strand it");
        assertTrue(reason > close, "the close files under the owner's BOUNDARY disposition, not a new class");
        String submit = methodBody(read(RECORDER), "void submitOpenFrameBuffer()");
        int queue = submit.indexOf("queueOpenFrameBuffer()");
        int flush = submit.indexOf("this.context.facet$flushBatchedSubmits(VulkanContext.FlushSubmitCaller.PRESENT);", queue);
        assertTrue(queue >= 0 && flush > queue,
                "the flushing form queues (closing the seat) and only then flushes, as the boundary does");
        assertEquals(1, occurrences(read(RECORDER), "SeatCloseReason.BOUNDARY"),
                "this is the recorder's one BOUNDARY close: the readback serve's exit path");
    }

    @Test
    @DisplayName("seat C: both readback serve entries route through the closing finish, none bypass it")
    void readbackServesRouteThroughTheClose() throws IOException {
        String wait = methodBody(read(RECORDER), "boolean waitForIdle()");
        int submit = wait.indexOf("submitOpenFrameBuffer();");
        int slotWait = wait.indexOf("waitForSlot(slot)");
        assertTrue(submit >= 0 && slotWait > submit,
                "the read side's idle wait submits the open buffer (through the closing finish) before waiting");

        String copy = methodBody(read(COPY_READ_SIDE), "public boolean submitCopySource()");
        assertTrue(copy.contains("funnel.submitOpenFrameBuffer();"),
                "the copy source submit reaches the same closing finish, not a private one");
    }

    @Test
    @DisplayName("seat C: the regression detectors stay - the named refusal and the warn on the consumption")
    void regressionDetectorsStay() throws IOException {
        String gate = methodBody(read(COORDINATOR), "public boolean beginPackRecording(long packFrameId)");
        assertTrue(gate.contains("if (!this.frameBufferOpen)")
                        && gate.contains("\"the frame buffer is not open\""),
                "the gate still refuses a consumption whose frame buffer is not open, naming itself");

        String finish = methodBody(read(RUNTIME),
                "public boolean finishSeatedCapture(FrameContext ctx, PackFrameEnvironment env)");
        assertTrue(finish.contains("beginPackRecording refused"),
                "a refused consumption still warns with the sink's reason instead of failing silently");
    }

    /** Executed: BOUNDARY is its own disposition, distinct from stall/abandon/guard. */
    @Test
    void boundaryDispositionIsDistinct() {
        ShaderPackRuntime.SeatCloseReason[] reasons = ShaderPackRuntime.SeatCloseReason.values();
        assertEquals(4, reasons.length);
        assertNotEquals(ShaderPackRuntime.SeatCloseReason.BOUNDARY,
                ShaderPackRuntime.SeatCloseReason.STALL);
        assertNotEquals(ShaderPackRuntime.SeatCloseReason.BOUNDARY,
                ShaderPackRuntime.SeatCloseReason.ABANDON);
        assertNotEquals(ShaderPackRuntime.SeatCloseReason.BOUNDARY,
                ShaderPackRuntime.SeatCloseReason.NEXT_BEGIN_GUARD);
        assertEquals(ShaderPackRuntime.SeatCloseReason.BOUNDARY,
                ShaderPackRuntime.SeatCloseReason.valueOf("BOUNDARY"));
    }

    /** Executed: the gate refuses by name, seat C's closed-buffer case included, in order. */
    @Test
    void gateRefusalsExecuteByName() throws Exception {
        Class<?> coordinatorType = Class.forName("org.soutalab.facet.vulkan.FrameCoordinator");
        Object coordinator = org.soutalab.facet.vulkan.TestInstances.allocate(coordinatorType);
        java.lang.reflect.Method begin = coordinatorType.getMethod("beginPackRecording", long.class);
        java.lang.reflect.Method rejection = coordinatorType.getMethod("lastPackRecordingRejection");
        setField(coordinatorType, coordinator, "frameId", 41L);
        // Wrong frame refuses first, naming both ids.
        assertFalse((Boolean) begin.invoke(coordinator, 40L));
        assertEquals("frame 40 is not the current frame 41", rejection.invoke(coordinator));
        // Stalled GPU refuses next.
        setField(coordinatorType, coordinator, "gpuStalled", true);
        assertFalse((Boolean) begin.invoke(coordinator, 41L));
        assertEquals("the gpu is stalled", rejection.invoke(coordinator));
        // Seat C's detector: buffer finished out of band (not open) refuses by name.
        setField(coordinatorType, coordinator, "gpuStalled", false);
        setField(coordinatorType, coordinator, "frameBufferOpen", false);
        assertFalse((Boolean) begin.invoke(coordinator, 41L));
        assertEquals("the frame buffer is not open", rejection.invoke(coordinator));
    }

    private static void setField(Class<?> type, Object target, String name, Object value)
            throws Exception {
        java.lang.reflect.Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }
}
