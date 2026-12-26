package org.soutalab.facet.vulkan;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A queued frame replays on the worker while the game thread is already building the next one. Between the operations
 * that carry a clear snapshot the worker used to read the live clear state, so a terrain layer took the next frame's
 * clear: this frame lost its depth halfway through, and the next one was drawn over an uncleared picture.
 */
class DeferredFrameClearOwnershipTest {
    private static final int COLOUR_AND_DEPTH = 0x4100;
    private static final long MAIN = 7L;

    private final FramebufferClearState live = FramebufferClearState.current();

    @BeforeEach
    @AfterEach
    void nothingPending() {
        this.live.consumePending();
    }

    @Test
    void aClearInTheStubStaysForTheNextFrame() throws Exception {
        GllessFrameTarget target = attached(new GlsmFrameState());

        boolean seen = acquireNeededDuringReplay(target, () -> this.live.issue(COLOUR_AND_DEPTH, 15, true));

        assertFalse(seen, "the replay must not see the clear the game issued for its next frame");
        assertEquals(COLOUR_AND_DEPTH, this.live.consumePending(), "the next frame still has its clear");
    }

    @Test
    void aClearLatchedInTheTableStaysForTheNextFrame() throws Exception {
        GlsmFrameState frameState = new GlsmFrameState();
        GllessFrameTarget target = attached(frameState);

        boolean seen = acquireNeededDuringReplay(target,
                () -> frameState.clearState().latch(MAIN, COLOUR_AND_DEPTH, 0F, 0F, 0F, 1F, 1.0D, 15, 0xF));

        assertFalse(seen, "the replay must not see the clear latched for the next frame");
        assertTrue(target.frameImageAcquireNeeded(), "the next frame still has its clear");
    }

    @Test
    void afterAnOperationsOwnSnapshotTheWorkerStillDoesNotReadTheLiveState() throws Exception {
        GllessFrameTarget target = attached(new GlsmFrameState());
        FramebufferClearState ownSnapshot = this.live.snapshotAndConsumePending();

        boolean seen = acquireNeededDuringReplay(target, () -> this.live.issue(COLOUR_AND_DEPTH, 15, true), () -> {
            // What facet$replayDeferredGroupsOp does around an operation that carries its frame's clear.
            FramebufferClearState.installReplayOverride(ownSnapshot);
            target.installReplayGlsmClear(null);
            target.clearReplayGlsmClear();
            FramebufferClearState.clearReplayOverride();
        });

        assertFalse(seen, "leaving an operation must return to the packet's state, not to the live one");
        assertEquals(COLOUR_AND_DEPTH, this.live.consumePending());
    }

    private static boolean acquireNeededDuringReplay(GllessFrameTarget target, Runnable game) throws Exception {
        return acquireNeededDuringReplay(target, game, () -> { });
    }

    /** Replays a one-operation packet through the production loop, with the game's next clear arriving meanwhile. */
    private static boolean acquireNeededDuringReplay(GllessFrameTarget target, Runnable game, Runnable worker)
            throws Exception {
        FrameCoordinator frame = TestInstances.allocate(FrameCoordinator.class);
        frame.funnel = TestInstances.allocate(Lane2ImmediateRecorder.class);
        frame.funnel.frameTarget = target;
        AtomicReference<Boolean> seen = new AtomicReference<>();
        FullFrameRenderThread.DeferredFramePacket packet =
                new FullFrameRenderThread.DeferredFramePacket(1L, -1, frame::executeDeferredPacket);
        ArrayList<FullFrameRenderThread.Op> ops = new ArrayList<>() {
            @Override
            public FullFrameRenderThread.Op get(int index) {
                if (seen.get() == null) {
                    runOnAnotherThread(game);
                    worker.run();
                    seen.set(target.frameImageAcquireNeeded());
                }
                return super.get(index);
            }
        };
        ops.add(new FullFrameRenderThread.Op(FullFrameRenderThread.OP_PRE_HAND_HIZ));
        Field field = FullFrameRenderThread.DeferredFramePacket.class.getDeclaredField("ops");
        field.setAccessible(true);
        field.set(packet, ops);

        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread replay = new Thread(() -> packet.executor.accept(packet), "replay");
        replay.setUncaughtExceptionHandler((thread, error) -> failure.set(error));
        replay.start();
        replay.join();
        assertNull(failure.get());
        assertEquals(1L, frame.preHandHiZReplayDrops, "the packet ran through the production loop");
        return seen.get();
    }

    private static void runOnAnotherThread(Runnable work) {
        Thread thread = new Thread(work, "game");
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException interrupted) {
            throw new IllegalStateException(interrupted);
        }
    }

    private static GllessFrameTarget attached(GlsmFrameState frameState) throws ReflectiveOperationException {
        GllessFrameTarget target = TestInstances.allocate(GllessFrameTarget.class);
        target.facet$attachGlsmFrameState(frameState, () -> MAIN);
        return target;
    }
}
