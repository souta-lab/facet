package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for the surface-lost recreation path, from the 2026-12-03 15:03 device run
 * (FIX-ANDROID-LAYER6B-2026-12-03): the app paused, the present answered
 * VK_ERROR_SURFACE_LOST_KHR, the swapchain and its surface were dropped for recreation - and
 * all 124 recreation attempts inside the same second answered
 * VK_ERROR_NATIVE_WINDOW_IN_USE_KHR, until the creation escalation crashed the process at the
 * swap point. Two ordering defects composed into that failure, and both are pinned here.
 * <p>
 * The teardown defect: the drop's guarantee - the surface is destroyed with the swapchain, so a
 * fresh one can be built - ran through the plain {@code delete()}, whose drain-preserve early
 * return (audit #368) destroys nothing when the queue drain cannot be confirmed, while the
 * caller discards the wrapper reference. A preserved surface stays connected to the native
 * window behind a discarded reference, and every recreation is refused as in use with nothing
 * left that could release it. The recreation teardown therefore destroys the swapchain/surface
 * pair regardless of the drain, while the drain still gates the objects a pending submission
 * may reference (the semaphores, the views, the pre-recorded blits).
 * <p>
 * The classification defect: with the teardown complete and SDL's EGL release reporting its
 * surface already dead (destroy=0, EGL_BAD_SURFACE), the in-use result that remained named the
 * window itself, still being torn down by the system - a wait, in the same sense as a surface
 * pinning a 0x0 extent ({@link SwapchainAwaitingSurfaceSizeTest}) - but it was fed to the
 * creation escalation as a refusal, and the process died about a second after the surface loss,
 * before the window could come back. While a recreation is pending the in-use result is routed
 * around the escalation; before any surface was lost it stays a refusal, because at startup it
 * names a holder the EGL release exists to clear.
 * <p>
 * The decisions are pinned as pure functions; the wiring lives inside device-bound methods and
 * is pinned by source shape, the discipline of {@link AndroidSurfaceEglReleaseContractTest}.
 */
class AndroidSurfaceRecreationContractTest {

    private static final String SWAPCHAIN =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java";
    private static final String PRESENT_SWAPCHAIN =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java";

    private static String read(String repoRelative) throws IOException {
        // Windows checkouts hand the file back with CRLF endings; the pins are written against LF.
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    /** The body of one method: from its declaration marker to the next method's marker. */
    private static String body(String source, String startMarker, String endMarker) {
        int start = source.indexOf(startMarker);
        assertTrue(start >= 0, "declaration present: " + startMarker);
        int end = source.indexOf(endMarker, start);
        assertTrue(end > start, "following declaration present: " + endMarker);
        return source.substring(start, end);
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

    @Test
    void anInUseCreationWaitsOnlyWhileARecreationIsPending() {
        assertTrue(VulkanSwapchain.creationWaitsForWindow(true, true),
                "in use while a recreation is pending: the window is still being torn down - a wait");
        assertFalse(VulkanSwapchain.creationWaitsForWindow(true, false),
                "in use with no recreation pending (startup): a refusal - the holder is one the "
                        + "EGL release exists to clear, and one that survives it is a defect");
        assertFalse(VulkanSwapchain.creationWaitsForWindow(false, true),
                "any other failure stays a refusal even while a recreation is pending");
        assertFalse(VulkanSwapchain.creationWaitsForWindow(false, false),
                "no in-use result and no pending recreation: nothing to wait for");
    }

    @Test
    void aFreshOutcomeCarriesNeitherWaitAndTheFlagsAreIndependent() {
        VulkanSwapchain.CreationOutcome outcome = new VulkanSwapchain.CreationOutcome();
        assertFalse(outcome.windowInUse, "a fresh outcome must not claim the window is in use");
        assertFalse(outcome.awaitingSurfaceSize, "a fresh outcome must not claim a size wait");
        outcome.windowInUse = true;
        assertFalse(outcome.awaitingSurfaceSize,
                "the in-use wait and the surface-size wait are distinct seats");
        outcome.awaitingSurfaceSize = true;
        outcome.windowInUse = false;
        assertTrue(outcome.awaitingSurfaceSize,
                "clearing the in-use flag must not clear the size wait");
        // The classification reads only the in-use seat, whichever way the size seat stands.
        assertTrue(VulkanSwapchain.creationWaitsForWindow(true, true));
        assertFalse(VulkanSwapchain.creationWaitsForWindow(outcome.windowInUse, true),
                "with the in-use flag clear, a pending recreation alone never waits");
    }

    @Test
    void theWaitDecisionIsPureAndStableUnderRepetition() {
        for (int i = 0; i < 8; i++) {
            assertTrue(VulkanSwapchain.creationWaitsForWindow(true, true));
            assertFalse(VulkanSwapchain.creationWaitsForWindow(true, false));
            assertFalse(VulkanSwapchain.creationWaitsForWindow(false, true));
            assertFalse(VulkanSwapchain.creationWaitsForWindow(false, false));
        }
    }

    @Test
    void theOutcomeCarriesTheInUseResultOutOfTheAndroidCreation() throws IOException {
        String source = read(SWAPCHAIN);
        assertTrue(source.contains("public boolean windowInUse;"),
                "the creation outcome carries the in-use result beside awaitingSurfaceSize");
        String creation = body(source, "    private static long createAndroidSurface(",
                "    /**\n     * Unbinds and destroys the EGLSurface");
        assertTrue(creation.contains("if (result == VK_ERROR_NATIVE_WINDOW_IN_USE_KHR) {"),
                "the flag is set on the final in-use result, after the release and the retry");
        assertTrue(creation.contains("outcome.windowInUse = true;"),
                "the Android creation reports the in-use result through the outcome");
        assertTrue(creation.indexOf("outcome.windowInUse = true;")
                        > creation.indexOf("release = releaseSdlEglSurface(sdlEglSurface);"),
                "the flag answers the attempt as a whole: a release that clears the window "
                        + "leaves it unset, because the retry's success is the final result");
    }

    @Test
    void theRecreationTeardownDestroysThePairEvenWhenTheDrainIsUnconfirmed() throws IOException {
        String source = read(SWAPCHAIN);
        String plain = body(source, "    public void delete() {",
                "    /**\n     * The surface-lost teardown");
        assertTrue(plain.contains("delete(false);"),
                "the plain teardown keeps the cleanup form: the drain gates every destroy");
        String recreation = body(source, "    public void deleteForSurfaceRecreation() {",
                "    private void delete(boolean surfaceRecreation) {");
        assertTrue(recreation.contains("delete(true);"),
                "the recreation teardown is the same body with the pair exempted from the gate");

        String delete = body(source, "    private void delete(boolean surfaceRecreation) {",
                "    /**\n     * {@code VkSurfaceCapabilitiesKHR.currentExtent} carries this value");
        int earlyReturn = delete.indexOf("if (!drained && !surfaceRecreation) {");
        assertTrue(earlyReturn >= 0,
                "the preserve return fires only when the drain is unconfirmed AND this is not "
                        + "the recreation teardown");
        int swapchainDestroy = delete.indexOf("vkDestroySwapchainKHR");
        int surfaceDestroy = delete.indexOf("vkDestroySurfaceKHR");
        assertTrue(swapchainDestroy > earlyReturn && surfaceDestroy > swapchainDestroy,
                "the swapchain and then the surface are destroyed past the preserve return, in "
                        + "that order, whichever way the drain answered");
        assertEquals(2, count(delete, "if (drained) {"),
                "the drain gates two blocks: the submission-referenced handles, and the "
                        + "pre-recorded discard");
        int firstGate = delete.indexOf("if (drained) {");
        int semaphoreDestroy = delete.indexOf("vkDestroySemaphore");
        assertTrue(semaphoreDestroy > firstGate,
                "the semaphores (and with them the views) stay behind the drain's confirmation - "
                        + "#368 is not weakened for the objects a submission may reference");
        int discard = delete.indexOf("discardPreRecorded();");
        assertTrue(discard > delete.lastIndexOf("if (drained) {"),
                "the pre-recorded discard stays behind the drain's confirmation too");
    }

    @Test
    void theDropUsesTheRecreationTeardownAndTheEnsureWaitsInsteadOfRefusing() throws IOException {
        String source = read(PRESENT_SWAPCHAIN);
        String drop = body(source, "    private void dropSwapchainAndSurface() {",
                "    private void forwardPendingPresentedDumps()");
        assertTrue(drop.contains("funnel.swapchain.deleteForSurfaceRecreation();"),
                "the surface-lost drop uses the recreation teardown, whose pair is destroyed "
                        + "even on an unconfirmed drain");
        assertFalse(drop.contains("funnel.swapchain.delete();"),
                "the plain teardown must not serve the drop: its preserve return would leave "
                        + "the surface connected behind the discarded wrapper");
        assertTrue(drop.contains("this.surfaceRecreationPending = true;"),
                "the drop marks the recreation pending until a creation lands");

        String ensure = body(source, "    private boolean ensureSwapchainExists(boolean consumeExtentMismatch) {",
                "    /**\n     * The swapchain creation escalation's verdict");
        assertTrue(ensure.contains("this.surfaceRecreationPending = false;"),
                "a landed creation clears the pending mark");
        assertTrue(ensure.contains("VulkanSwapchain.creationWaitsForWindow(creationOutcome.windowInUse,"),
                "the ensure classifies a failed creation through the pinned decision");
        int wait = ensure.indexOf("creationWaitsForWindow(creationOutcome.windowInUse,");
        int refusal = ensure.indexOf("swapchainCreationEscalation.recordRefusal");
        assertTrue(wait >= 0 && refusal > wait,
                "the wait is decided before the refusal is recorded, so a waiting creation "
                        + "never reaches the escalation");
        assertTrue(ensure.contains("swapchain creation waiting: the window is still in use after the surface loss"),
                "the wait is recorded in the same shape as the surface-size wait");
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
