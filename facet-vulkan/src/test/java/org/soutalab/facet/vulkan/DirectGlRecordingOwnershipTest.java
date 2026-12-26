package org.soutalab.facet.vulkan;

import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A mod's direct-GL draw asks the bridge for the open recording. While the full-frame worker still replays into that
 * recording the draw must wait for it: FluxLoading's fade used to record at the same time, which crashed the driver.
 */
@Timeout(20)
class DirectGlRecordingOwnershipTest {
    private final FullFrameRenderThread worker = new FullFrameRenderThread();
    private Field authorityField;
    private Object previousAuthority;
    private FrameCoordinator frame;

    @BeforeEach
    void installCoordinator() throws Exception {
        this.frame = TestInstances.allocate(FrameCoordinator.class);
        Field thread = FrameCoordinator.class.getDeclaredField("fullFrameRenderThread");
        thread.setAccessible(true);
        thread.set(this.frame, this.worker);
        this.authorityField = FrameCoordinator.class.getDeclaredField("packWindowAuthority");
        this.authorityField.setAccessible(true);
        this.previousAuthority = this.authorityField.get(null);
        this.authorityField.set(null, this.frame);
    }

    @AfterEach
    void restore() throws Exception {
        this.authorityField.set(null, this.previousAuthority);
        this.worker.close();
    }

    @Test
    void aDirectDrawWaitsUntilTheWorkerIsDoneRecording() throws Exception {
        CountDownLatch recording = new CountDownLatch(1);
        AtomicBoolean finished = new AtomicBoolean();
        this.worker.submit(packet(1L, () -> {
            recording.countDown();
            sleep(150L);
            finished.set(true);
        }));
        assertTrue(recording.await(5, TimeUnit.SECONDS));

        DirectGlFrameBridge.commandBuffer();

        assertTrue(finished.get(), "the recording was handed out while the worker was still recording into it");
        assertTrue(this.worker.isIdle());
    }

    @Test
    void whatTheFrameAlreadyQueuedIsRecordedBeforeTheDirectDraw() {
        AtomicBoolean replayed = new AtomicBoolean();
        this.frame.activeDeferredPacket = packet(2L, () -> replayed.set(true));
        this.frame.deferredFrameActive = true;

        DirectGlFrameBridge.commandBuffer();

        assertTrue(replayed.get(), "the queued part of the frame must come first");
        assertFalse(this.frame.deferredFrameActive, "the rest of the frame is recorded directly");
    }

    @Test
    void theWorkerItselfDoesNotWait() {
        AtomicBoolean returned = new AtomicBoolean();
        this.worker.submit(packet(3L, () -> {
            DirectGlFrameBridge.commandBuffer();
            returned.set(true);
        }));

        this.worker.awaitIdle();

        assertTrue(returned.get());
    }

    @Test
    void askingWhetherAFrameIsBoundDoesNotStopTheWorker() {
        this.frame.activeDeferredPacket = packet(4L, () -> { });
        this.frame.deferredFrameActive = true;

        DirectGlFrameBridge.bound();

        assertTrue(this.frame.deferredFrameActive);
        assertEquals(0L, this.worker.packetsSubmitted);
    }

    private static FullFrameRenderThread.DeferredFramePacket packet(long frameId, Runnable work) {
        FullFrameRenderThread.DeferredFramePacket packet =
                new FullFrameRenderThread.DeferredFramePacket(frameId, 0, ignored -> work.run());
        packet.addOp(new FullFrameRenderThread.Op(FullFrameRenderThread.OP_FINISH_AND_PRESENT));
        return packet;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
