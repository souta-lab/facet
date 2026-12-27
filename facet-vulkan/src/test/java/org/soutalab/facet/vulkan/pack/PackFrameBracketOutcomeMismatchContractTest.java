/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.soutalab.facet.vulkan.TestInstances;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for the frame-identity check in {@link PackFrameBracket#commitOutcome}:
 * a prepared seat may only be settled and promoted from the recording outcome
 * (and command batch) of its own frame. An outcome naming another frame or
 * slot, or carrying another frame's batch, is a failed frame for this seat:
 * nothing is submitted or promoted, but recording still ends and the capture
 * still settles as failed. Executes the production code path with a fake
 * sink; no device is used.
 */
class PackFrameBracketOutcomeMismatchContractTest {

    private static VkCommandBuffer dummy(long handle) throws Exception {
        return new VkCommandBuffer(handle, TestInstances.allocate(VkDevice.class));
    }

    private static PackFrameSink recordingSink(List<String> events) {
        return new PackFrameSink() {
            @Override
            public boolean beginPackRecording(long frameId) {
                events.add("begin:" + frameId);
                return true;
            }

            @Override
            public void endPackRecording() {
                events.add("end");
            }

            @Override
            public boolean submitExternalBatch(List<VkCommandBuffer> primaryBuffers) {
                events.add("submitBatch:" + primaryBuffers.size());
                return true;
            }

            @Override
            public void settleCapture(long frameId, boolean packSucceeded) {
                events.add("settle:" + frameId + ":" + packSucceeded);
            }

            @Override
            public boolean promote(long frameId) {
                events.add("promote:" + frameId);
                return true;
            }

            @Override
            public void closePackWindow() {
            }
        };
    }

    private static PackFrameBracket.CommitResult commit(
            List<String> events, PackFrameBracket.RecordingOutcome outcome) {
        PackFrameSink sink = recordingSink(events);
        PackFrameBracket.PreparedSeat prepared = PackFrameBracket.prepareSeat(
                10L, 1, true, new Lane2CaptureSession(10L), sink,
                PackDepthSeedSnapshot.NONE);
        PackActivationMachine machine = new PackActivationMachine((p, f, t, r, fail, fr) -> {
        });
        machine.activated("test-pack", 10L);
        return PackFrameBracket.commitOutcome(prepared, outcome, sink, machine, "test-pack");
    }

    @Test
    void matchingOutcomeStillSubmitsAndPromotes() throws Exception {
        List<String> events = new ArrayList<>();
        PackFrameBracket.RecordingOutcome outcome = new PackFrameBracket.RecordingOutcome(
                10L, 1, true, true,
                PackCommandBatch.single(10L, 1, dummy(11L)), null, 100L, 200L);
        PackFrameBracket.CommitResult result = commit(events, outcome);
        assertTrue(result.packSucceeded());
        assertTrue(result.promoted());
        assertEquals(List.of("begin:10", "submitBatch:1", "end", "settle:10:true",
                "promote:10"), events);
    }

    @Test
    void outcomeForAnotherFrameSettlesAsFailureWithoutSubmitOrPromote() throws Exception {
        List<String> events = new ArrayList<>();
        PackFrameBracket.RecordingOutcome outcome = new PackFrameBracket.RecordingOutcome(
                11L, 1, true, true,
                PackCommandBatch.single(11L, 1, dummy(11L)), null, 100L, 200L);
        PackFrameBracket.CommitResult result = commit(events, outcome);
        assertFalse(result.packSucceeded());
        assertFalse(result.promoted());
        assertTrue(result.endPackRecordingCalled());
        assertTrue(result.captureSettled());
        assertEquals(List.of("begin:10", "end", "settle:10:false"), events);
    }

    @Test
    void outcomeForAnotherSlotSettlesAsFailureWithoutSubmitOrPromote() throws Exception {
        List<String> events = new ArrayList<>();
        PackFrameBracket.RecordingOutcome outcome = new PackFrameBracket.RecordingOutcome(
                10L, 2, true, true,
                PackCommandBatch.single(10L, 2, dummy(11L)), null, 100L, 200L);
        PackFrameBracket.CommitResult result = commit(events, outcome);
        assertFalse(result.packSucceeded());
        assertFalse(result.promoted());
        assertEquals(List.of("begin:10", "end", "settle:10:false"), events);
    }

    @Test
    void batchForAnotherFrameSettlesAsFailureWithoutSubmitOrPromote() throws Exception {
        List<String> events = new ArrayList<>();
        PackFrameBracket.RecordingOutcome outcome = new PackFrameBracket.RecordingOutcome(
                10L, 1, true, true,
                PackCommandBatch.single(11L, 1, dummy(11L)), null, 100L, 200L);
        PackFrameBracket.CommitResult result = commit(events, outcome);
        assertFalse(result.packSucceeded());
        assertFalse(result.promoted());
        assertEquals(List.of("begin:10", "end", "settle:10:false"), events);
    }
}
