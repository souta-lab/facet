/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.soutalab.facet.shader.ShaderLogger;

import java.util.Objects;

/**
 * Three-phase decoupled pack frame bracket (P-2).
 *
 * <p>Separates {@link ShaderPackRuntime#finishSeatedCapture}'s monolithic synchronous bracket
 * into three explicit, typed phases:
 * <ol>
 *   <li>{@link #prepareSeat}: Main-thread preparation ({@code session.seal()},
 *       {@code sink.beginPackRecording(frameId)}, rejection capture, {@link PackDepthSeedSnapshot}).</li>
 *   <li>Worker/recording phase: Produces a pure {@link RecordingOutcome} without calling any
 *       {@link PackFrameSink} bracket method ({@code beginPackRecording}, {@code endPackRecording},
 *       {@code settleCapture}, {@code promote}, or {@code spliceExternalPrimary}).</li>
 *   <li>{@link #commitOutcome}: Main-thread settlement (deferred batch splice via
 *       {@link PackFrameSink#submitExternalBatch}, guaranteed {@code endPackRecording()},
 *       {@code settleCapture}, {@code promote}, and activation machine accounting).</li>
 * </ol>
 */
public final class PackFrameBracket {

    private PackFrameBracket() {
    }

    /** Phase 1 output produced exclusively on the main thread before worker handoff. */
    public record PreparedSeat(
            long frameId,
            int frameSlot,
            boolean attemptDue,
            boolean recordingBegun,
            String rejectionReason,
            Lane2CaptureSession captureSession,
            PackDepthSeedSnapshot depthSeedSnapshot) {

        public boolean canRecord() {
            return recordingBegun;
        }
    }

    /** Phase 2 output produced by the pack worker (or inline recorder) with zero sink calls. */
    public record RecordingOutcome(
            long frameId,
            int frameSlot,
            boolean recorded,
            boolean finalCompleted,
            PackCommandBatch commandBatch,
            Throwable fatalError,
            long workerStartNanos,
            long workerEndNanos) {

        public boolean succeeded() {
            return fatalError == null && recorded && finalCompleted;
        }
    }

    /**
     * The reason a deferred (async worker) pack frame was not accepted, as one
     * log-ready string naming the exact outcome field that failed. Issue #2970:
     * the r5.10.1 legs recorded single {@code frame_failed} backoffs whose log
     * line ("failed without a completed command batch") could not distinguish a
     * worker that recorded nothing from one whose final stage was skipped, an
     * empty batch, or a frame mismatch - so the seat of the failure stayed
     * invisible in exactly the runs that produced it. Every other failure seat
     * in the runtime names its reason; this is the deferred seat's equivalent.
     * Pure: it only reads the outcome record, so the contract test drives it
     * directly.
     *
     * @param outcome         the worker's outcome, or null when none arrived
     * @param outcomeMismatch whether the caller already judged the outcome to
     *                        name a different frame or slot than the seated one
     */
    public static String deferredFailureReason(RecordingOutcome outcome, boolean outcomeMismatch) {
        if (outcomeMismatch && outcome != null) {
            return "frame mismatch: the outcome names frame " + outcome.frameId()
                    + " slot " + outcome.frameSlot() + ", not the seated frame";
        }
        if (outcome == null) {
            return "the worker produced no outcome";
        }
        if (outcome.fatalError() != null) {
            return "the worker threw " + outcome.fatalError();
        }
        if (!outcome.recorded()) {
            return "the worker recorded nothing";
        }
        if (!outcome.finalCompleted()) {
            return "the worker's final stage did not complete";
        }
        PackCommandBatch batch = outcome.commandBatch();
        if (batch == null) {
            return "the worker produced no command batch";
        }
        if (batch.isEmpty()) {
            return "the worker's command batch was empty";
        }
        return "the outcome was complete but the frame was not accepted";
    }

    /** Phase 3 summary returned after main-thread settlement and promotion. */
    public record CommitResult(
            long frameId,
            boolean recordingBegun,
            boolean batchSubmitted,
            boolean packSucceeded,
            boolean promoted,
            boolean endPackRecordingCalled,
            boolean captureSettled) {
    }

    /**
     * Phase 1 (main thread): seals the capture session, acquires pack recording from the sink,
     * and captures the P-4 depth-seed snapshot.
     */
    public static PreparedSeat prepareSeat(
            long frameId,
            int frameSlot,
            boolean attemptDue,
            Lane2CaptureSession session,
            PackFrameSink sink,
            PackDepthSeedSnapshot depthSeedSnapshot) {
        if (session != null) {
            session.seal();
        }
        boolean recordingBegun = false;
        String refusal = null;
        if (attemptDue) {
            if (sink == null || sink.beginPackRecording(frameId)) {
                recordingBegun = true;
            } else {
                refusal = sink.lastPackRecordingRejection();
            }
        }
        return new PreparedSeat(
                frameId,
                frameSlot,
                attemptDue,
                recordingBegun,
                refusal,
                session,
                depthSeedSnapshot != null ? depthSeedSnapshot : PackDepthSeedSnapshot.NONE);
    }

    /**
     * Phase 3 (main thread): submits any worker-recorded command batch, guarantees
     * {@link PackFrameSink#endPackRecording()} even on failure, settles Lane 2/3 capture,
     * promotes on success, and updates the {@link PackActivationMachine}.
     */
    public static CommitResult commitOutcome(
            PreparedSeat prepared,
            RecordingOutcome outcome,
            PackFrameSink sink,
            PackActivationMachine machine,
            String activePackName) {
        Objects.requireNonNull(prepared, "prepared");
        long frameId = prepared.frameId();
        boolean batchSubmitted = false;
        boolean endCalled = false;
        boolean packSucceeded = false;

        if (prepared.recordingBegun()) {
            // The outcome (and its batch) must name this prepared seat's frame:
            // settling or promoting this seat from another frame's recording
            // would present that frame's output as this one's. The batch's
            // frame slot is not compared - the worker builds it under the
            // floored slot while the outcome carries the seat's own slot.
            boolean outcomeMismatch = outcome != null
                    && (outcome.frameId() != frameId
                            || outcome.frameSlot() != prepared.frameSlot()
                            || (outcome.commandBatch() != null
                                    && outcome.commandBatch().frameId() != frameId));
            if (outcomeMismatch) {
                ShaderLogger.LOGGER.warn("Shader pack '{}' seated frame {} slot {} "
                                + "refusing outcome for frame {} slot {}: frame mismatch",
                        activePackName, frameId, prepared.frameSlot(),
                        outcome.frameId(), outcome.frameSlot());
            }
            try {
                if (outcome != null && !outcomeMismatch && outcome.fatalError() == null) {
                    PackCommandBatch batch = outcome.commandBatch();
                    if (batch != null && !batch.isEmpty() && sink != null) {
                        batchSubmitted = sink.submitExternalBatch(batch.primaryBuffers());
                        packSucceeded = batchSubmitted && outcome.succeeded();
                    } else {
                        packSucceeded = outcome.succeeded();
                    }
                }
            } finally {
                if (sink != null) {
                    sink.endPackRecording();
                    endCalled = true;
                }
            }
            if (machine != null) {
                if (packSucceeded) {
                    machine.frameSucceeded(frameId);
                } else {
                    machine.frameFailed(frameId);
                }
            }
        } else if (prepared.attemptDue()) {
            ShaderLogger.LOGGER.warn("Shader pack '{}' seated frame {} failed without"
                            + " recording: beginPackRecording refused ({})",
                    activePackName, frameId,
                    prepared.rejectionReason() != null
                            ? prepared.rejectionReason()
                            : "the sink gave no reason");
            if (machine != null) {
                machine.frameFailed(frameId);
            }
        }

        boolean captureSettled = false;
        if (prepared.captureSession() != null && sink != null) {
            sink.settleCapture(frameId, packSucceeded);
            captureSettled = true;
        }
        boolean promoted = false;
        if (packSucceeded && sink != null) {
            promoted = sink.promote(frameId);
        }
        return new CommitResult(
                frameId,
                prepared.recordingBegun(),
                batchSubmitted,
                packSucceeded,
                promoted,
                endCalled,
                captureSettled);
    }
}
