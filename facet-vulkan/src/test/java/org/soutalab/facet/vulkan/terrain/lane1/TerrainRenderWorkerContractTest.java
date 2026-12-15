package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.TerrainPassKind;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for the terrain-only Render Worker Thread prototype and stage-overlap
 * timestamp instrument. Executes the production lock-free handoff, worker thread, packet
 * immutability, error propagation, and overlap telemetry math without requiring a Vulkan GPU.
 */
final class TerrainRenderWorkerContractTest {

    @Test
    void defaultOnWorkerWithTimingsOff() {
        // Issue #1773: the terrain worker defaults ON (an explicit
        // facet.vulkan.terrainWorkerProto=false probe is the opt-out; the test JVM
        // carries no such probe). The overlap instrument stays default OFF: it arms
        // only on an explicit probe token, never from the worker's default alone.
        assertTrue(Lane1TerrainFrontend.terrainWorkerProtoEnabled(),
                "terrain worker must default ON");
        assertFalse(PipelineOverlapTimings.enabled(),
                "pipeline overlap timings must default OFF");
    }

    @Test
    void packetDefensivelyClonesCallerArrays() {
        byte[] push = new byte[] {1, 2, 3, 4};
        int[] packed = new int[] {36, 0, 7, 0, 24, 6, 8, 1};
        TerrainWorkerPacket pkt = new TerrainWorkerPacket(
                10L, 1, 0, TerrainPassKind.MAIN_SOLID,
                44, 126, false,
                0, 0, 1280, 720, false, 1, false,
                100L, 200L, 300L, 400L, 500L, 600L, 0, 700L, 0,
                push, packed, 2, System.nanoTime());

        // Mutate caller scratch arrays immediately (simulating Frame N+1 reuse).
        push[0] = 99;
        packed[0] = 9999;
        packed[7] = 0;

        assertEquals(1, pkt.pushConstantByte(0));
        assertEquals(36, pkt.packedInt(0));
        assertEquals(1, pkt.packedInt(7));
        assertEquals(2, pkt.commandCount);
    }

    @Test
    void workerExecutesConcurrentlyAndMeasuresTrueOverlap() throws Exception {
        CountDownLatch workerEntered = new CountDownLatch(1);
        CountDownLatch mainCanFinish = new CountDownLatch(1);
        AtomicReference<String> workerThreadName = new AtomicReference<>();

        TerrainRenderWorker.RecorderBackend fakeBackend = packet -> {
            workerThreadName.set(Thread.currentThread().getName());
            workerEntered.countDown();
            try {
                // Hold worker active while main thread runs its concurrent stage.
                mainCanFinish.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return 0xBEEF0000L + packet.frameId;
        };

        PipelineOverlapTimings timings = new PipelineOverlapTimings();
        try (TerrainRenderWorker worker = new TerrainRenderWorker(fakeBackend, "Test-Terrain-Worker")) {
            TerrainWorkerPacket pkt = samplePacket(42L, 2, 3);
            long mainStart = System.nanoTime();
            TerrainRenderWorker.Ticket ticket = worker.submit(pkt);

            assertTrue(workerEntered.await(2, TimeUnit.SECONDS), "worker must start recording");
            // Simulate main-thread work overlapping with worker recording.
            long spinUntil = System.nanoTime() + 5_000_000L; // 5 ms
            while (System.nanoTime() < spinUntil) {
                Thread.onSpinWait();
            }
            long mainEnd = System.nanoTime();
            mainCanFinish.countDown();

            long joinStart = System.nanoTime();
            TerrainRenderWorker.Completion c = ticket.await();
            long joinEnd = System.nanoTime();

            assertTrue(c.succeeded(), "worker completion should succeed");
            assertEquals("Test-Terrain-Worker", workerThreadName.get());
            assertNotEquals(Thread.currentThread().getName(), workerThreadName.get());
            assertEquals(0xBEEF0000L + 42L, c.secondaryCommandBufferHandle());
            assertEquals(3, c.drawsRecorded());

            PipelineOverlapTimings.Sample s = timings.record(
                    c.frameId(), mainStart, mainEnd,
                    c.workerStartNanos(), c.workerEndNanos(),
                    joinEnd - joinStart, false);

            assertTrue(s.overlapNanos() > 0L,
                    "concurrent execution must produce positive overlap, got " + s.overlapNanos());
            assertTrue(s.wallSpanNanos() < s.serialSumNanos(),
                    "wallSpan (" + s.wallSpanNanos() + ") must be strictly less than serialSum ("
                            + s.serialSumNanos() + ")");
            assertTrue(s.overlapRatio() > 0.0, "overlapRatio must be > 0");
        }

        PipelineOverlapTimings.Summary summary = timings.summarizeAll();
        assertEquals(1, summary.sampleCount());
        String line = summary.formatLine("FACET_PIPELINE_OVERLAP");
        assertTrue(line.contains("FACET_PIPELINE_OVERLAP"), line);
        assertTrue(line.contains("serialSum="), line);
        assertTrue(line.contains("wallSpan="), line);
        assertTrue(line.contains("overlap="), line);
        assertTrue(line.contains("joinWait="), line);
    }

    @Test
    void ringWrapAroundAndErrorRecoveryPreserveOrder() {
        TerrainRenderWorker.RecorderBackend backend = pkt -> {
            if (pkt.frameId == 5L) {
                throw new IllegalStateException("synthetic worker failure");
            }
            return 1000L + pkt.frameId;
        };

        try (TerrainRenderWorker worker = new TerrainRenderWorker(backend, "Test-Ring-Worker")) {
            // Submit 32 packets (2x ring capacity) to verify SPSC ring wrap-around and recovery.
            for (long f = 0; f < 32; f++) {
                TerrainRenderWorker.Ticket t = worker.submit(samplePacket(f, (int) (f % 3), 1));
                TerrainRenderWorker.Completion c = t.await();
                assertEquals(f, c.frameId());
                if (f == 5L) {
                    assertFalse(c.succeeded());
                    assertNotNull(c.error());
                    assertEquals("synthetic worker failure", c.error().getMessage());
                } else {
                    assertTrue(c.succeeded());
                    assertEquals(1000L + f, c.secondaryCommandBufferHandle());
                }
            }
        }
    }

    @Test
    void overlapMathExactForDisjointAndOverlappingIntervals() {
        // Purely serial: main [100, 200], worker [200, 350]
        PipelineOverlapTimings.Sample serial = PipelineOverlapTimings.Sample.fromTimestamps(
                1L, 100L, 200L, 200L, 350L, 150L);
        assertEquals(100L, serial.mainDurNanos());
        assertEquals(150L, serial.workerDurNanos());
        assertEquals(250L, serial.serialSumNanos());
        assertEquals(250L, serial.wallSpanNanos());
        assertEquals(0L, serial.overlapNanos());
        assertEquals(0.0, serial.overlapRatio(), 1e-9);

        // Full overlap of shorter stage: main [100, 300], worker [120, 220]
        PipelineOverlapTimings.Sample overlapped = PipelineOverlapTimings.Sample.fromTimestamps(
                2L, 100L, 300L, 120L, 220L, 0L);
        assertEquals(200L, overlapped.mainDurNanos());
        assertEquals(100L, overlapped.workerDurNanos());
        assertEquals(300L, overlapped.serialSumNanos());
        assertEquals(200L, overlapped.wallSpanNanos());
        assertEquals(100L, overlapped.overlapNanos());
        assertEquals(1.0, overlapped.overlapRatio(), 1e-9);
    }

    private static TerrainWorkerPacket samplePacket(long frameId, int slot, int draws) {
        int[] packed = new int[draws * 4];
        for (int i = 0; i < draws; i++) {
            packed[i * 4] = 6;
            packed[i * 4 + 1] = i;
            packed[i * 4 + 2] = i;
            packed[i * 4 + 3] = 0;
        }
        return new TerrainWorkerPacket(
                frameId, slot, 0, TerrainPassKind.MAIN_SOLID,
                44, 126, false,
                0, 0, 1280, 720, false, 1, false,
                1L, 2L, 3L, 4L, 5L, 6L, 0, 7L, 0,
                new byte[128], packed, draws, System.nanoTime());
    }
}
