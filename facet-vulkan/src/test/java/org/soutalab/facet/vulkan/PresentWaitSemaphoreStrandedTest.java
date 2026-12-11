package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.EXTFullScreenExclusive.VK_ERROR_FULL_SCREEN_EXCLUSIVE_MODE_LOST_EXT;
import static org.lwjgl.vulkan.KHRSurface.VK_ERROR_SURFACE_LOST_KHR;
import static org.lwjgl.vulkan.KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR;
import static org.lwjgl.vulkan.KHRSwapchain.VK_SUBOPTIMAL_KHR;
import static org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST;
import static org.lwjgl.vulkan.VK10.VK_ERROR_OUT_OF_DEVICE_MEMORY;
import static org.lwjgl.vulkan.VK10.VK_ERROR_OUT_OF_HOST_MEMORY;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;

/**
 * The BH16-2 contracts: a present that fails with an error no verdict classifies leaves the
 * semaphore it waited on signalled while the swapchain stays in service, so the semaphore must
 * be replaced on every path that presents. The classifier boundary is pinned behaviourally;
 * the wiring is pinned by source - the form the neighbouring present tests established -
 * because the replacement happens inside device-bound methods a CPU-only test cannot drive.
 */
class PresentWaitSemaphoreStrandedTest {

    private static final String SWAPCHAIN =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    private static int count(String text, String needle) {
        int found = 0;
        int from = 0;
        while ((from = text.indexOf(needle, from)) >= 0) {
            found++;
            from += needle.length();
        }
        return found;
    }

    /** The probe's body: from its signature to the next method's javadoc. */
    private static String probeBody(String source) {
        int probe = source.indexOf("public String clearAndPresent(");
        assertTrue(probe >= 0, "the creation probe is present");
        return source.substring(probe, source.indexOf("\n    /**", probe));
    }

    @Test
    void successesConsumeTheWait() {
        assertFalse(VulkanSwapchain.presentWaitSemaphoreStranded(VK_SUCCESS),
                "a successful present waited the semaphore: nothing is stranded");
        assertFalse(VulkanSwapchain.presentWaitSemaphoreStranded(VK_SUBOPTIMAL_KHR),
                "a suboptimal present still presented: the wait was consumed");
    }

    @Test
    void classifiedVerdictsOwnTheirSemaphoresDisposal() {
        assertFalse(VulkanSwapchain.presentWaitSemaphoreStranded(VK_ERROR_OUT_OF_DATE_KHR),
                "out-of-date retires the swapchain, and the rebuild destroys the pool");
        assertFalse(VulkanSwapchain.presentWaitSemaphoreStranded(VK_ERROR_SURFACE_LOST_KHR),
                "surface-lost recreates the surface with the swapchain, pool included");
        assertFalse(VulkanSwapchain.presentWaitSemaphoreStranded(VK_ERROR_DEVICE_LOST),
                "on a lost device no semaphore is ever signalled again");
    }

    @Test
    void unclassifiedErrorsStrandTheSemaphore() {
        assertTrue(VulkanSwapchain.presentWaitSemaphoreStranded(VK_ERROR_OUT_OF_HOST_MEMORY),
                "an out-of-memory present failure keeps the swapchain in service, semaphore signalled");
        assertTrue(VulkanSwapchain.presentWaitSemaphoreStranded(VK_ERROR_OUT_OF_DEVICE_MEMORY),
                "an out-of-device-memory present failure keeps the swapchain in service");
        assertTrue(VulkanSwapchain.presentWaitSemaphoreStranded(
                        VK_ERROR_FULL_SCREEN_EXCLUSIVE_MODE_LOST_EXT),
                "losing full-screen exclusive keeps the swapchain in service, semaphore signalled");
    }

    @Test
    void exactlyFiveResultsLeaveTheSemaphoreOwned() {
        // Exhaustive over the plausible VkResult range: the two successes and the three
        // classified verdicts are the ONLY results that do not strand the wait semaphore.
        // Any other code - known, extension, or future - must fall through to replacement,
        // because no verdict owns its disposal.
        java.util.Set<Integer> owned = java.util.Set.of(VK_SUCCESS, VK_SUBOPTIMAL_KHR,
                VK_ERROR_OUT_OF_DATE_KHR, VK_ERROR_SURFACE_LOST_KHR, VK_ERROR_DEVICE_LOST);
        for (int presented = -200; presented <= 200; presented++) {
            assertEquals(!owned.contains(presented),
                    VulkanSwapchain.presentWaitSemaphoreStranded(presented),
                    "result " + presented + " classification");
        }
        assertTrue(VulkanSwapchain.presentWaitSemaphoreStranded(Integer.MIN_VALUE));
        assertTrue(VulkanSwapchain.presentWaitSemaphoreStranded(Integer.MAX_VALUE));
    }

    @Test
    void everyPresentPathReplacesTheStrandedSemaphore() throws IOException {
        String source = read(SWAPCHAIN);
        assertEquals(3, count(source, "presentWaitSemaphoreStranded(presented)"),
                "the probe and both frame paths consult the classifier");
        assertEquals(2, count(source, "replaceRenderFinishedSemaphore(stack, renderFinished);"),
                "the composed and direct paths replace the semaphore their present waited on");
        String probe = probeBody(source);
        assertTrue(probe.contains(
                        "replaceRenderFinishedSemaphore(stack, renderFinishedFor(stack, index.get(0)))"),
                "the probe replaces the render-finished semaphore its present waited on");
        assertTrue(probe.contains("replaceAcquireSemaphore(stack, acquire);"),
                "the old-shape probe replaces the acquire semaphore its present waited on");
    }

    @Test
    void theProbeClassifiesOutOfDateLikeTheFramePaths() throws IOException {
        String probe = probeBody(read(SWAPCHAIN));
        assertTrue(probe.contains("this.outOfDate = true;"),
                "an out-of-date probe present marks the swapchain out of date");
        assertTrue(probe.contains(
                        "facet$noteRebuildNeeded(\"the present probe reported the swapchain out of date\")"),
                "an out-of-date probe present leaves the rebuild request the backend consumes");
    }

    @Test
    void theReplacementRetiresRatherThanDestroysAndIsCounted() throws IOException {
        String source = read(SWAPCHAIN);
        int helper = source.indexOf("private void replaceRenderFinishedSemaphore(");
        assertTrue(helper >= 0, "the replacement helper is present");
        String body = source.substring(helper, source.indexOf("\n    /**", helper));
        assertTrue(body.contains("VulkanRetireQueue.retire"),
                "the old semaphore is retired, not destroyed in place - a pending submission may name it");
        assertTrue(body.contains("this.renderFinishedReplacements++"),
                "each replacement is counted");
        assertTrue(source.contains("\" renderFinishedReplacements=\" + this.renderFinishedReplacements"),
                "the count reaches the present timing summary");
    }

    @Test
    void theReplacementStandsAfterTheClassifiedVerdicts() throws IOException {
        String source = read(SWAPCHAIN);
        int composed = source.indexOf("facet$notePresentDeviceLost(\"the composed present\")");
        int composedReplace = source.indexOf("replaceRenderFinishedSemaphore(stack, renderFinished);",
                composed);
        assertTrue(composed >= 0 && composedReplace > composed,
                "on the composed path the classified verdicts run first; the replacement is the"
                        + " unclassified fall-through");
        int direct = source.indexOf("facet$notePresentDeviceLost(\"the direct present\")");
        int directReplace = source.indexOf("replaceRenderFinishedSemaphore(stack, renderFinished);",
                direct);
        assertTrue(direct >= 0 && directReplace > direct,
                "on the direct path the classified verdicts run first; the replacement is the"
                        + " unclassified fall-through");
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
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
}
