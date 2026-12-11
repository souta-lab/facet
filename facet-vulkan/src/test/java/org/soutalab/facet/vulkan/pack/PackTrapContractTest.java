package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.soutalab.facet.vulkan.VulkanRetireQueue;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Q-A trap fix's contract seats that a state-machine test cannot reach (ruling
 * A2/A3): the frame failure path retires the executor instead of destroying it in
 * the catch, the executor's rendering instances are depth-tracked at every site,
 * and the verification summary always carries the pack readings the loss gate
 * consumes. Source-shape assertions follow the house style of
 * {@link PackLaneBoundaryTest}: the seats are single and named, so counting them
 * is the mechanical form of the contract.
 *
 * <p>Execution half: the retire queue the failure path hands destruction to is driven
 * directly below (deferred, device-scoped, droppable without running). The source pins
 * are the structural remainder per AGENTS.md: the frame-failure seat is device-bound.
 */
class PackTrapContractTest {

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        if (Files.isRegularFile(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Path.of("facet-vulkan").resolve(direct));
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        int at = 0;
        while ((at = text.indexOf(needle, at)) >= 0) {
            count++;
            at += needle.length();
        }
        return count;
    }

    @Test
    void frameFailureRetiresTheExecutorInsteadOfDeactivating() throws IOException {
        String runtime = source("org/soutalab/facet/vulkan/pack/ShaderPackRuntime.java");
        int onFrame = runtime.indexOf("public boolean onFrame");
        int executor = runtime.indexOf("public PackFrameExecutor executor()");
        assertTrue(onFrame >= 0 && executor > onFrame, "onFrame seat not found");
        String body = runtime.substring(onFrame, executor);
        assertTrue(body.contains("retireExecutor()"),
                "the failure path must retire the executor's destruction");
        assertFalse(body.contains("deactivate()"),
                "the failure path must not deactivate the pack (the old trap)");
        assertFalse(body.contains("executor.close()"),
                "the frame path must not destroy the executor synchronously");
        assertTrue(runtime.contains("VulkanRetireQueue.retire(executorDevice, doomed::close)"),
                "executor destruction goes to the retire queue against its device");
    }

    @Test
    void executorRenderingDepthIsTrackedAtEverySite() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        // The raw Vulkan calls survive only inside the tracked helpers; every stage
        // site goes through them, so the depth returns to 0 on a finally even when
        // a stage throws mid-rendering.
        assertEquals(1, occurrences(executor, "VulkanDynamicRendering.beginRendering"));
        assertEquals(1, occurrences(executor, "VulkanDynamicRendering.endRendering"));
        assertTrue(executor.contains("public int openRenderingDepth()"));
    }

    @Test
    void verifySummaryCarriesEveryPackReadingTheGateConsumes() {
        String summary = ShaderPackRuntime.verifySummary();
        for (String key : new String[]{"packSelected=", "packState=", "packActivations=",
                "packCompileFailures=", "packFrameFailures=", "packRetries=",
                "packFailedTerminal=", "packFrames=", "finalSkipped=",
                "presentPack=", "presentNormal="}) {
            assertTrue(summary.contains(key), "missing " + key + " in: " + summary);
        }
    }

    @Test
    void transitionLogLineIsEmittedByTheRuntime() throws IOException {
        String runtime = source("org/soutalab/facet/vulkan/pack/ShaderPackRuntime.java");
        assertTrue(runtime.contains("FACET_PACK_STATE pack="),
                "state transitions print the FACET_PACK_STATE line");
        assertTrue(runtime.contains("facet.vulkan.packFaultInject"),
                "the fault-injection property seat exists");
    }

    @Test
    void retiredDestructionWaitsAndDrainsOnlyForItsDevice() {
        long deviceA = 0xFACE_4510L;
        long deviceB = 0xFACE_4511L;
        AtomicInteger ranA = new AtomicInteger();
        AtomicInteger ranB = new AtomicInteger();
        try {
            VulkanRetireQueue.retire(deviceA, ranA::incrementAndGet);
            VulkanRetireQueue.retire(deviceA, ranA::incrementAndGet);
            VulkanRetireQueue.retire(deviceB, ranB::incrementAndGet);
            assertEquals(0, ranA.get(), "retired destruction must not run synchronously");
            assertEquals(2, VulkanRetireQueue.flushFor(deviceA));
            assertEquals(2, ranA.get());
            assertEquals(0, ranB.get(), "another device's entries stay queued");
            assertEquals(0, VulkanRetireQueue.flushFor(deviceA), "drained queue stays drained");
            assertEquals(1, VulkanRetireQueue.dropFor(deviceB),
                    "dropping counts without running (dead-device disposition)");
            assertEquals(0, ranB.get());
        } finally {
            VulkanRetireQueue.dropFor(deviceA);
            VulkanRetireQueue.dropFor(deviceB);
        }
    }

    @Test
    void verifySummaryValuesAreNumericReadings() {
        String summary = ShaderPackRuntime.verifySummary();
        for (String key : new String[] {"packActivations=", "packCompileFailures=",
                "packFrameFailures=", "packRetries=", "packFrames="}) {
            int at = summary.indexOf(key);
            assertTrue(at >= 0, key + " in: " + summary);
            int end = at + key.length();
            assertTrue(end < summary.length() && Character.isDigit(summary.charAt(end)),
                    key + " carries a numeric reading in: " + summary);
        }
    }
}
