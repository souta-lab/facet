package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_COMPUTE_BIT;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_GRAPHICS_BIT;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_TRANSFER_BIT;

/**
 * BH-19 wiring pins: the pure policy in {@link PresentAwareSelectionContractTest} only matters if the
 * real selection paths consult it. These pins hold the wiring by source shape, in the manner of
 * {@link PortabilityWiringTest}: selection opens a probe surface through the swapchain's own dispatch,
 * the device loop passes over probed non-presenting candidates, device creation chooses through the
 * policy, the bootstrap delegates in its unprobed form, and the swapchain's build-time check remains
 * as the guard for contexts that could not probe.
 *
 * <p>Execution half: the policy the wiring consults is driven directly below across the
 * present tri-state and the dedicated-compute rule. The source pins are the structural
 * remainder per AGENTS.md: which seat consults the policy is device-bound code shape.
 */
class PresentAwareSelectionWiringTest {

    private static final String CONTEXT =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java";
    private static final String SWAPCHAIN =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java";
    private static final String BOOTSTRAP =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBootstrap.java";

    private static String read(String repoRelative) throws IOException {
        // Windows checkouts hand the file back with CRLF endings; the pins are written against LF.
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }

    @Test
    void selectionOpensAProbeSurfaceThroughTheSwapchainDispatch() throws IOException {
        String source = read(CONTEXT);
        assertTrue(source.contains("VulkanSwapchain.createProbeSurface(this, window, reasons)"),
                "initialize must open the BH-19 probe through the swapchain's surface dispatch");
        assertTrue(source.contains("VulkanSwapchain.currentWindowHandle()"),
                "the probe window must be the present path's window resolution");
        assertTrue(source.contains("vkGetPhysicalDeviceSurfaceSupportKHR(candidate, i, this.presentProbeSurface, supported)"),
                "the probe must read surface support per queue family");
    }

    @Test
    void deviceLoopAndDeviceCreationConsultThePolicy() throws IOException {
        String source = read(CONTEXT);
        assertTrue(source.contains("QueueFamilySelection.chooseQueueFamily(queueProbe.flags, queueProbe.counts,"),
                "matchPhysicalDevice must fold the probe answers into candidate choice");
        assertTrue(source.contains("this.skippedForPresentSupport.add(properties.properties().deviceNameString())"),
                "a passed-over non-presenting candidate must be named in the skip record");
        assertTrue(source.contains(
                "QueueFamilySelection.chooseQueueFamily(queueFlags, queueCounts, presentSupport)"),
                "createLogicalDevice must choose the queue family through the policy");
        assertTrue(source.contains("notePresentSelectionRefusal("),
                "a selection with no present-capable candidate must be a counted BH-19 refusal");
    }

    @Test
    void bootstrapDelegatesInItsUnprobedForm() throws IOException {
        String source = read(BOOTSTRAP);
        assertTrue(source.contains("QueueFamilySelection.chooseQueueFamily(queueFlags, queueCounts, null)"),
                "the surfaceless bootstrap must delegate with present support unprobed");
    }

    @Test
    void swapchainBuildTimeCheckRemainsTheGuardForUnprobedContexts() throws IOException {
        String source = read(SWAPCHAIN);
        assertTrue(source.contains(
                "vkGetPhysicalDeviceSurfaceSupportKHR(context.physicalDevice(),"),
                "buildForSurface must keep its build-time present check");
        assertTrue(source.contains("static void notePresentSupportRefusal()"),
                "the BH-19 refusal counter must have the shared incrementer both seats count into");
        assertTrue(source.contains("static long createProbeSurface(VulkanContext context, long window, List<String> reasons)"),
                "the probe entry must exist beside the dispatch it reuses");
    }

    private static final int GRAPHICS_TRANSFER = VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_TRANSFER_BIT;

    @Test
    void policyPrefersSupportedThenUnknownAndNeverUnsupported() {
        int[] flags = {GRAPHICS_TRANSFER, GRAPHICS_TRANSFER, GRAPHICS_TRANSFER};
        int[] counts = {1, 1, 1};
        assertEquals(0, QueueFamilySelection.chooseQueueFamily(flags, counts, null),
                "unprobed reproduces historical first-fit");
        assertEquals(2, QueueFamilySelection.chooseQueueFamily(flags, counts, new int[] {
                QueueFamilySelection.PRESENT_UNSUPPORTED, QueueFamilySelection.PRESENT_UNKNOWN,
                QueueFamilySelection.PRESENT_SUPPORTED}));
        assertEquals(1, QueueFamilySelection.chooseQueueFamily(flags, counts, new int[] {
                QueueFamilySelection.PRESENT_UNSUPPORTED, QueueFamilySelection.PRESENT_UNKNOWN,
                QueueFamilySelection.PRESENT_UNSUPPORTED}),
                "unknown outranks a driver's no");
        assertEquals(-1, QueueFamilySelection.chooseQueueFamily(flags, counts, new int[] {
                QueueFamilySelection.PRESENT_UNSUPPORTED, QueueFamilySelection.PRESENT_UNSUPPORTED,
                QueueFamilySelection.PRESENT_UNSUPPORTED}));
        assertEquals(-1, QueueFamilySelection.chooseQueueFamily(
                new int[] {VK_QUEUE_GRAPHICS_BIT, GRAPHICS_TRANSFER}, new int[] {1, 0}, null),
                "graphics without transfer, and a zero queue count, never qualify");
        assertTrue(QueueFamilySelection.qualifies(GRAPHICS_TRANSFER, 1));
        assertFalse(QueueFamilySelection.qualifies(VK_QUEUE_TRANSFER_BIT, 1));
        assertFalse(QueueFamilySelection.qualifies(GRAPHICS_TRANSFER, 0));
    }

    @Test
    void dedicatedComputePolicyAndFlagParsingExecute() {
        int[] flags = {GRAPHICS_TRANSFER, VK_QUEUE_COMPUTE_BIT,
                VK_QUEUE_COMPUTE_BIT | VK_QUEUE_TRANSFER_BIT, VK_QUEUE_COMPUTE_BIT | VK_QUEUE_GRAPHICS_BIT};
        int[] counts = {1, 1, 1, 1};
        assertEquals(2, QueueFamilySelection.chooseDedicatedComputeQueueFamily(flags, counts, 0),
                "transfer-capable compute-only family is preferred");
        assertEquals(1, QueueFamilySelection.chooseDedicatedComputeQueueFamily(
                new int[] {GRAPHICS_TRANSFER, VK_QUEUE_COMPUTE_BIT}, new int[] {1, 1}, 0));
        assertEquals(-1, QueueFamilySelection.chooseDedicatedComputeQueueFamily(
                new int[] {GRAPHICS_TRANSFER}, new int[] {1}, 0));
        assertEquals(-1, QueueFamilySelection.chooseDedicatedComputeQueueFamily(null, counts, 0));
        assertTrue(QueueFamilySelection.isAsyncComputeEnabledFlag(null));
        assertTrue(QueueFamilySelection.isAsyncComputeEnabledFlag("  "));
        assertTrue(QueueFamilySelection.isAsyncComputeEnabledFlag("true"));
        for (String off : new String[] {"false", "OFF", "0"}) {
            assertFalse(QueueFamilySelection.isAsyncComputeEnabledFlag(off), off);
        }
        assertTrue(QueueFamilySelection.shouldUseDedicatedCompute(2, true, null));
        assertFalse(QueueFamilySelection.shouldUseDedicatedCompute(2, false, null));
        assertFalse(QueueFamilySelection.shouldUseDedicatedCompute(-1, true, null));
        assertEquals("dedicated", QueueFamilySelection.asyncComputeFallbackReason(2, true, null));
        assertEquals("disabled-by-flag", QueueFamilySelection.asyncComputeFallbackReason(2, true, "off"));
        assertEquals("no-dedicated-compute-family",
                QueueFamilySelection.asyncComputeFallbackReason(-1, true, null));
        assertEquals("no-timeline-semaphore",
                QueueFamilySelection.asyncComputeFallbackReason(2, false, null));
    }
}
