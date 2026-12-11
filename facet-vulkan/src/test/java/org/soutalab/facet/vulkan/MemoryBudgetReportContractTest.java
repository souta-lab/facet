package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for R1 (q-facet-v040-0302), the {@code VK_EXT_memory_budget} instrument, checked without a GPU.
 *
 * <p>The properties that make the window line readable: a budget of 0 is the extension's "no budget
 * known" answer and must never surface as a fraction (0.0 would read as an empty heap, and a division
 * would read as infinity); the line is per-scene and per-heap, carrying the raw usage and budget the
 * driver reported, in MiB, beside the derived fraction; and the wiring stays honest - the extension is
 * enabled at device creation only when advertised, and the query goes through the properties-2 chain,
 * which is the only route the extension defines.
 *
 * <p>Execution half: fraction, cadence and window formatting are driven directly below,
 * including empty and mixed known/unknown heap sets. The wiring pins are the structural
 * remainder per AGENTS.md: extension enablement and the properties-2 query seat are
 * device-bound code shape.
 */
class MemoryBudgetReportContractTest {

    @Test
    void zeroBudgetIsUnknownNeverAFraction() {
        assertEquals(-1.0, MemoryBudgetReport.usageFraction(123L, 0L), 0.0);
        assertEquals(-1.0, MemoryBudgetReport.usageFraction(0L, 0L), 0.0);
        String line = MemoryBudgetReport.formatWindow(200L, "terrain",
                new long[] {512L * 1024 * 1024}, new long[] {0L});
        assertTrue(line.contains("budgetMiB=unknown"), line);
        assertTrue(line.contains("usedFraction=unknown"), line);
    }

    @Test
    void fractionIsUsageOverBudget() {
        assertEquals(0.25, MemoryBudgetReport.usageFraction(250L, 1000L), 1e-9);
        assertEquals(1.0, MemoryBudgetReport.usageFraction(1000L, 1000L), 1e-9);
        assertTrue(MemoryBudgetReport.usageFraction(1500L, 1000L) > 1.0,
                "over-budget must read above 1.0, not clamp");
    }

    @Test
    void windowLineCarriesSceneAndEveryHeap() {
        long mib = 1024L * 1024L;
        String line = MemoryBudgetReport.formatWindow(400L, "pack-bsl",
                new long[] {256 * mib, 64 * mib}, new long[] {1024 * mib, 128 * mib});
        assertTrue(line.contains("frame=400"), line);
        assertTrue(line.contains("scene=pack-bsl"), line);
        assertTrue(line.contains("heaps=2"), line);
        assertTrue(line.contains("heap0[usageMiB=256.0 budgetMiB=1024.0 usedFraction=0.250]"), line);
        assertTrue(line.contains("heap1[usageMiB=64.0 budgetMiB=128.0 usedFraction=0.500]"), line);
    }

    @Test
    void windowCadenceMatchesTheTerrainStatisticsWindow() {
        assertEquals(200, MemoryBudgetReport.EVERY_FRAME);
        assertFalse(MemoryBudgetReport.windowDue(0L));
    }

    @Test
    void printDriveIsSeparatedFromTimingSnapshotConsumption() throws IOException {
        // K-8 (q-facet-v040-0335): the query needs no timestamp, so the print drive must not sit
        // inside updateTimingsBody, whose early returns (no timestamp pool / unusable timestamps,
        // no readable snapshot) and whose consumed-only tail would silence the line on exactly the
        // runs the supported=false form exists for. The drive belongs in updateTimings, beside the
        // statistics read that Item 359 separated for the same reason.
        String coordinator = Files.readString(Path.of(
                "src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java"));
        int bodyStart = coordinator.indexOf("void updateTimingsBody()");
        int timingsStart = coordinator.indexOf("public void updateTimings()");
        assertTrue(bodyStart >= 0 && timingsStart > bodyStart, "both timing seats must exist");
        String body = coordinator.substring(bodyStart, timingsStart);
        assertFalse(body.contains("MemoryBudgetReport.printIfDue"),
                "the print drive must not be coupled to timing snapshot consumption");
        int driveEnd = coordinator.indexOf("updateTimingsBody();", timingsStart);
        assertTrue(driveEnd > timingsStart, "updateTimings must still call the timings body");
        String drive = coordinator.substring(timingsStart, driveEnd);
        assertTrue(drive.contains("MemoryBudgetReport.printIfDue"),
                "updateTimings must drive the memory-budget window line directly");
    }

    @Test
    void wiringEnablesTheExtensionOnlyWhenAdvertisedAndQueriesViaProperties2() throws IOException {
        String context = Files.readString(Path.of(
                "src/main/java/org/soutalab/facet/vulkan/VulkanContext.java"));
        assertTrue(context.contains("VK_EXT_MEMORY_BUDGET_EXTENSION_NAME"), "extension must be wired");
        assertTrue(context.contains("advertised.contains"), "enable must be gated on advertisement");
        String report = Files.readString(Path.of(
                "src/main/java/org/soutalab/facet/vulkan/MemoryBudgetReport.java"));
        assertTrue(report.contains("vkGetPhysicalDeviceMemoryProperties2"), "properties-2 chain is the only route");
        assertTrue(report.contains("VkPhysicalDeviceMemoryBudgetPropertiesEXT"), "budget struct must be chained");
        assertTrue(report.contains("heapUsage") && report.contains("heapBudget"), "both quantities must be read");
    }

    @Test
    void negativeBudgetIsAlsoUnknownAndZeroUsageIsARealZero() {
        assertEquals(-1.0, MemoryBudgetReport.usageFraction(10L, -5L), 0.0);
        assertEquals(0.0, MemoryBudgetReport.usageFraction(0L, 1000L), 0.0,
                "zero usage against a known budget is a real 0.0, not unknown");
    }

    @Test
    void windowLineHandlesEmptyAndMixedHeapSets() {
        String empty = MemoryBudgetReport.formatWindow(200L, "terrain", new long[0], new long[0]);
        assertTrue(empty.contains("heaps=0"), empty);
        assertFalse(empty.contains("heap0"), empty);
        long mib = 1024L * 1024L;
        String mixed = MemoryBudgetReport.formatWindow(600L, "pack",
                new long[] {128 * mib, 32 * mib}, new long[] {0L, 64 * mib});
        assertTrue(mixed.contains("heap0[usageMiB=128.0 budgetMiB=unknown usedFraction=unknown]"), mixed);
        assertTrue(mixed.contains("heap1[usageMiB=32.0 budgetMiB=64.0 usedFraction=0.500]"), mixed);
    }

    @Test
    void windowIsNeverDueOffCadence() {
        for (long frame : new long[] {-200L, -1L, 1L, 199L, 201L, 399L}) {
            assertFalse(MemoryBudgetReport.windowDue(frame), "frame " + frame);
        }
        assertTrue(MemoryBudgetReport.scene() != null && !MemoryBudgetReport.scene().isEmpty());
        assertEquals(16, MemoryBudgetReport.MAX_HEAPS);
    }
}
