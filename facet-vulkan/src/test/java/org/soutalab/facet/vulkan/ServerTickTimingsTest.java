package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The arithmetic behind {@code FACET_SERVER_TICK_SPLIT} (q-facet-0029), checked without a game.
 * <p>
 * What these tests can and cannot prove: they prove the instrument stays opt-in, that its clock defaults
 * to the server thread's CPU time (the clock gate0025e's {@code serverCpu} is built from), and that the
 * per-tick residual never goes negative. They prove nothing about a measured server tick - the brackets
 * are read from the game, and a green test here is not evidence about any leg.
 */
class ServerTickTimingsTest {

    @Test
    void serverSplitIsOffUnlessTheHarnessAsksForIt() {
        // The test JVM runs no harness, which is the shipping configuration: a normal run must not pay
        // for the instrument, and this is the only assertion that can catch the default being flipped.
        assertFalse(ServerTickTimings.enabled(), "the server tick split must stay opt-in");
    }

    @Test
    void theServerClockDefaultsToCpuTime() {
        // ServerTickTimings exists to split a CPU-time number (serverCpu), so unlike the client tick
        // split its CPU clock is the default; on a JVM without thread CPU support it falls back to wall.
        assertTrue(ServerTickTimings.cpuClock(),
                "the CPU clock is this instrument's default (HotSpot supports thread CPU time)");
    }

    @Test
    void residualIsWhatTheTopBracketLeaves() {
        assertEquals(689_000L, ServerTickTimings.residualFromCovered(10_689_000L, 10_000_000L),
                "the gate0025e shape: a 10,689 us serverCpu p95 with 10,000 us covered leaves 689 us");
        assertEquals(500L, ServerTickTimings.residualFromCovered(500L, 0L),
                "nothing covered, everything residual");
    }

    @Test
    void residualNeverGoesNegative() {
        assertEquals(0L, ServerTickTimings.residualFromCovered(100L, 250L));
    }

    @Test
    void bracketsAreNoOpsWhileNoServerTickIsOpen() {
        // A stray bracket outside a measured tick (a dedicated-server world tick before the window, a
        // reshaped tree firing a hook early) must not throw or file anything.
        ServerTickTimings.begin(ServerTickTimings.SRV_WORLD_TICK);
        ServerTickTimings.end(ServerTickTimings.SRV_WORLD_TICK);
        ServerTickTimings.end(ServerTickTimings.SRV_ENT);
        ServerTickTimings.endServerTick();
    }
}
