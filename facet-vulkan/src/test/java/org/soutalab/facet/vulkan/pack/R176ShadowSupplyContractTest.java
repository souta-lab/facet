package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The R-176 Slice 1 seats the unit tests cannot drive (NEON-R176-RULING-2026-12-01):
 * the backend's capture seats sit inside the immediate recorder and the model
 * replay, whose short-circuit under the shadow supply sweep is a source shape -
 * while the sweep is open, a draw is registered into the capture and the seat
 * returns before the fixed path can prepare, queue, hold or draw it. These pins
 * hold the ordering (registration first, short-circuit immediately after) at
 * each seat the ruling names, so a later refactor cannot quietly re-admit a
 * sweep draw to the fixed path.
 *
 * <p>Execution half: the session bracket itself is driven - captures inside
 * the sweep register shadow-only in the ledger, captures outside register as
 * main-pass inputs, and a session reset closes a sweep left open. The seat
 * ordering pins are the structural remainder per AGENTS.md.
 */
class R176ShadowSupplyContractTest {

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        if (Files.isRegularFile(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Path.of("facet-vulkan").resolve(direct));
    }

    @Test
    void sessionPassesTheSweepFlagThroughToTheLedger() throws IOException {
        String session = source("org/soutalab/facet/vulkan/pack/Lane2CaptureSession.java");
        assertTrue(session.contains("void beginShadowSupplySweep()")
                        && session.contains("void endShadowSupplySweep()")
                        && session.contains("boolean shadowSupplySweepActive()"),
                "the session carries the sweep bracket");
        assertTrue(session.contains("skySubStage, shadowSupplySweepActive)"),
                "the session's capture passes the sweep flag to the ledger unchanged");
    }

    @Test
    void immediateSeatShortCircuitsAfterRegistrationWhileTheSweepIsOpen() throws IOException {
        String recorder = source("org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java");
        int seat = recorder.indexOf("boolean submitGeometryBatch(Object vertexFormat");
        assertTrue(seat >= 0, "submit seat not found");
        int capture = recorder.indexOf(
                "facet$captureLane2Input(formatId, vertexAddress, vertexCount, drawMode);", seat);
        int sweep = recorder.indexOf("if (facet$shadowSupplySweepActive())", capture);
        int fontFlush = recorder.indexOf("facet$flushPendingFontBatch", capture);
        assertTrue(capture > seat && sweep > capture && fontFlush > sweep,
                "the sweep short-circuit sits between the capture registration"
                        + " and every fixed-path step that follows it");
    }

    @Test
    void holdSeatRegistersNoMarkerWhileTheSweepIsOpen() throws IOException {
        String recorder = source("org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java");
        int seat = recorder.indexOf("private boolean facet$holdForCapture()");
        assertTrue(seat >= 0, "hold seat not found");
        int sweep = recorder.indexOf("if (facet$shadowSupplySweepActive())", seat);
        int hold = recorder.indexOf("this.frame.holdEntry(", seat);
        assertTrue(sweep > seat && hold > sweep,
                "the hold checks the sweep before any held entry can be registered");
    }

    @Test
    void modelSeatShortCircuitsAfterRegistrationWhileTheSweepIsOpen() throws IOException {
        String replay = source("org/soutalab/facet/vulkan/ModelReplay.java");
        int seat = replay.indexOf("boolean facet$enqueueModelMesh(");
        assertTrue(seat >= 0, "model enqueue seat not found");
        int capture = replay.indexOf("facet$captureModelInput(mesh, texture", seat);
        int sweep = replay.indexOf("captureSession.shadowSupplySweepActive()", capture);
        int instances = replay.indexOf("facet$appendModelInstance(", capture);
        assertTrue(capture > seat && sweep > capture && instances > sweep,
                "the sweep short-circuit sits between the model capture registration"
                        + " and the fixed-path instance route");
    }

    private static Lane2CaptureSession.Payload payload() {
        var layout = org.soutalab.facet.core.shader.GlVertexLayout.layout(1);
        int stride = layout == null ? 0 : layout.strideBytes();
        return new Lane2CaptureSession.Payload(new byte[4 * stride], 1, 7,
                new float[16], new float[16], 0L, 0L, 0,
                org.soutalab.facet.core.shader.PackVertexRepack.DrawConstants.NONE,
                false, -1);
    }

    @Test
    void capturesInsideTheSweepRegisterShadowOnly() {
        Lane2CaptureSession session = new Lane2CaptureSession(1L);
        assertFalse(session.shadowSupplySweepActive(), "a fresh session starts outside the sweep");
        long mainId = session.capture(
                org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind.ENTITY,
                false, false, 0, false,
                org.soutalab.facet.core.shader.Lane2CaptureLedger.SkySubStage.NONE, payload());
        session.beginShadowSupplySweep();
        assertTrue(session.shadowSupplySweepActive());
        long sweepId = session.capture(
                org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind.ENTITY,
                false, false, 0, false,
                org.soutalab.facet.core.shader.Lane2CaptureLedger.SkySubStage.NONE, payload());
        session.endShadowSupplySweep();
        assertFalse(session.shadowSupplySweepActive(), "the bracket closes");
        var inputs = session.ledger().inputs();
        assertEquals(2, inputs.size());
        assertFalse(inputs.get((int) mainId - 1).shadowOnly(),
                "outside the sweep a capture is a main-pass input");
        assertTrue(inputs.get((int) sweepId - 1).shadowOnly(),
                "inside the sweep the same capture registers shadow-only");
    }

    @Test
    void resetClosesASweepLeftOpen() {
        Lane2CaptureSession session = new Lane2CaptureSession(1L);
        session.beginShadowSupplySweep();
        session.reset(2L);
        assertFalse(session.shadowSupplySweepActive(),
                "a reused session never inherits an open sweep");
        assertEquals(2L, session.frameId());
    }
}
