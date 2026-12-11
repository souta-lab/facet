package org.soutalab.facet.glcompat;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.glcompat.hooks.BatchStateGuard;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Execution contracts for the per-GL-call guard fast path (e257, gate conditions
 * 2/3, modpack residual): every uncaptured state setter in a modpack frame
 * passes rejectExitCapture and beforeUncapturedStateChange, so the guards'
 * steady-state behaviour is multiplied by thousands of calls per frame. The
 * exit-capture gate answers from the open-capture count (kept atomic for
 * concurrent contexts; the plain read itself is the documented hot-path
 * choice in {@code ExitStateCapture.anyOpen}), and the batch drain runs only
 * when one is installed while the generation bump attrib-stack restore reads
 * stays unconditional.
 */
class GuardFastPathContractTest {

    private static AtomicInteger openCaptures() throws Exception {
        Field field = ExitStateCapture.class.getDeclaredField("openCaptures");
        field.setAccessible(true);
        return (AtomicInteger) field.get(null);
    }

    @Test
    void theExitCaptureGateTracksTheOpenCount() throws Exception {
        AtomicInteger open = openCaptures();
        int before = open.get();
        try {
            open.set(0);
            assertFalse(ExitStateCapture.anyOpen(), "no open capture, gate closed");
            open.incrementAndGet();
            assertTrue(ExitStateCapture.anyOpen(), "one open capture opens the gate");
            open.incrementAndGet();
            open.decrementAndGet();
            assertTrue(ExitStateCapture.anyOpen(),
                    "closing one of two captures keeps the gate open");
            open.decrementAndGet();
            assertFalse(ExitStateCapture.anyOpen(), "the last close shuts the gate");
        } finally {
            open.set(before);
        }
    }

    @Test
    void hasFlushIsAPlainInstalledDrainProbe() {
        Runnable previous = BatchStateGuard.flush;
        try {
            BatchStateGuard.flush = null;
            assertFalse(BatchStateGuard.hasFlush(), "no drain installed");
            BatchStateGuard.flush = () -> { };
            assertTrue(BatchStateGuard.hasFlush(), "a drain is installed");
        } finally {
            BatchStateGuard.flush = previous;
        }
    }

    @Test
    void theUncapturedChangeGuardRunsTheInstalledDrainAndBumpsTheGeneration() {
        Runnable previous = BatchStateGuard.flush;
        AtomicInteger drains = new AtomicInteger();
        try {
            BatchStateGuard.flush = drains::incrementAndGet;
            int generation = GLStateManager.ctx().batchStateGeneration;
            GLStateManager.beforeUncapturedStateChange();
            assertEquals(1, drains.get(), "the installed drain runs before the state change");
            assertEquals(generation + 1, GLStateManager.ctx().batchStateGeneration,
                    "the generation bump attrib-stack restore reads stays unconditional");
        } finally {
            BatchStateGuard.flush = previous;
        }
    }

    @Test
    void theUncapturedChangeGuardSkipsTheAbsentDrainButKeepsTheGeneration() {
        Runnable previous = BatchStateGuard.flush;
        try {
            BatchStateGuard.flush = null;
            int generation = GLStateManager.ctx().batchStateGeneration;
            GLStateManager.beforeUncapturedStateChange();
            assertEquals(generation + 1, GLStateManager.ctx().batchStateGeneration,
                    "with no drain installed the generation still bumps");
        } finally {
            BatchStateGuard.flush = previous;
        }
    }

    @Test
    void aSuspendedGuardNeitherDrainsNorBumps() {
        Runnable previous = BatchStateGuard.flush;
        AtomicInteger drains = new AtomicInteger();
        try {
            BatchStateGuard.flush = drains::incrementAndGet;
            int generation = GLStateManager.ctx().batchStateGeneration;
            BatchStateGuard.suspend();
            try {
                GLStateManager.beforeUncapturedStateChange();
            } finally {
                BatchStateGuard.resume();
            }
            assertEquals(0, drains.get(), "a suspended guard does not drain");
            assertEquals(generation, GLStateManager.ctx().batchStateGeneration,
                    "a suspended guard does not bump the generation");
            assertFalse(BatchStateGuard.isSuspended(), "the suspension is restored");
        } finally {
            BatchStateGuard.flush = previous;
        }
    }
}
