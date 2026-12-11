package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit and contract tests for {@code beginFrame} pure-overhead reductions:
 * <ol>
 *   <li>Consolidating redundant {@code vkGetSemaphoreCounterValue} ioctls across
 *       {@code waitForSlot}, {@code facet$pollCompletedSlots}, {@code facet$pollDeferredSubmits},
 *       and {@code facet$drainBindlessReleases}.</li>
 *   <li>Skipping per-frame window-handle reflection in {@code PresentSwapchain.ensureSwapchainExists}
 *       when a live swapchain already exists, and caching {@code Display.getWindow()}.</li>
 *   <li>Skipping unnecessary {@code vkCmdResetQueryPool} on {@code statisticsPool} when terrain
 *       statistics collection is disabled and the slot wrote no queries.</li>
 *   <li>Preventing {@code GllessFrameTarget.ensurePresentAcquirePool} thrashing after
 *       {@code growPresentAcquirePool()} and hoisting {@code FrameCoordinator}'s per-frame
 *       {@code terrainDriver} lambda to a field.</li>
 * </ol>
 * The two decision predicates and the cached reflection lookup are executed
 * directly; the call-site wiring inside device-bound frame methods stays a
 * source-shape pin, the code's shape being the contract there (AGENTS.md).
 */
class BeginFrameOverheadReductionTest {

    private static final String COORDINATOR =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java";
    private static final String CONTEXT =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java";
    private static final String PRESENT_SWAPCHAIN =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java";
    private static final String GLLESS_TARGET =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GllessFrameTarget.java";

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

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    @Test
    void statisticsQueryPoolResetSkipsWhenDisabledAndUnwritten() {
        // Collection disabled, nothing written previously: never reset.
        assertFalse(FrameCoordinator.shouldResetStatisticsQueryPool(false, 0, false));
        assertFalse(FrameCoordinator.shouldResetStatisticsQueryPool(false, 0, true));

        // Collection disabled, but previous recording wrote queries: reset once to leave pool clean.
        assertTrue(FrameCoordinator.shouldResetStatisticsQueryPool(false, 1, false));
        assertTrue(FrameCoordinator.shouldResetStatisticsQueryPool(false, 3, true));

        // Collection enabled: initial reset required when slot has never been reset.
        assertTrue(FrameCoordinator.shouldResetStatisticsQueryPool(true, 0, false));
        // Collection enabled, slot already clean and wrote no queries: skip redundant reset.
        assertFalse(FrameCoordinator.shouldResetStatisticsQueryPool(true, 0, true));
        // Collection enabled, previous recording wrote queries: must reset before reuse.
        assertTrue(FrameCoordinator.shouldResetStatisticsQueryPool(true, 2, true));
        assertTrue(FrameCoordinator.shouldResetStatisticsQueryPool(true, 2, false));
    }

    @Test
    void presentAcquirePoolSatisfiesPreservesGrownPoolWithoutThrashing() {
        assertFalse(GllessFrameTarget.presentAcquirePoolSatisfies(0, 0, 3),
                "uninitialized pool must be created");
        assertFalse(GllessFrameTarget.presentAcquirePoolSatisfies(3, 3, 0),
                "non-positive imageCount is invalid");
        assertFalse(GllessFrameTarget.presentAcquirePoolSatisfies(3, 3, -1),
                "negative imageCount is invalid");
        assertTrue(GllessFrameTarget.presentAcquirePoolSatisfies(3, 3, 3),
                "exact match satisfies");
        assertTrue(GllessFrameTarget.presentAcquirePoolSatisfies(3, 4, 3),
                "pool grown by growPresentAcquirePool() must stay valid for the same imageCount");
        assertTrue(GllessFrameTarget.presentAcquirePoolSatisfies(3, 6, 3),
                "pool grown multiple times must still stay valid for the same imageCount");
        assertFalse(GllessFrameTarget.presentAcquirePoolSatisfies(3, 4, 4),
                "swapchain imageCount change must rebuild the pool even if length happens to match");
        assertFalse(GllessFrameTarget.presentAcquirePoolSatisfies(3, 4, 2),
                "swapchain imageCount shrink must rebuild the pool");
        assertFalse(GllessFrameTarget.presentAcquirePoolSatisfies(3, 2, 3),
                "pool shorter than imageCount must be rebuilt");
    }

    @Test
    void cachedDisplayGetWindowMethodIsIdempotentAndSafe() {
        Method first = PresentSwapchain.cachedDisplayGetWindowMethod();
        Method second = PresentSwapchain.cachedDisplayGetWindowMethod();
        assertSame(first, second, "cached reflection lookup must return the same Method (or null) without re-resolving");
    }

    @Test
    void statisticsResetDecisionIsExhaustiveOverItsInputs() {
        for (boolean enabled : new boolean[] {false, true}) {
            for (int written : new int[] {0, 1, 2, 17}) {
                for (boolean alreadyReset : new boolean[] {false, true}) {
                    boolean expected = written > 0 || (enabled && !alreadyReset);
                    assertEquals(expected,
                            FrameCoordinator.shouldResetStatisticsQueryPool(enabled, written, alreadyReset),
                            "enabled=" + enabled + " written=" + written
                                    + " alreadyReset=" + alreadyReset);
                }
            }
        }
    }

    @Test
    void presentAcquirePoolDecisionIsExhaustiveOverItsInputs() {
        for (int target = -1; target <= 6; target++) {
            for (int length = 0; length <= 8; length++) {
                for (int imageCount = -1; imageCount <= 6; imageCount++) {
                    boolean expected = imageCount > 0 && target == imageCount && length >= imageCount;
                    assertEquals(expected,
                            GllessFrameTarget.presentAcquirePoolSatisfies(target, length, imageCount),
                            "target=" + target + " length=" + length + " imageCount=" + imageCount);
                }
            }
        }
    }

    @Test
    void ensureSwapchainExistsSkipsWindowLookupWhenSwapchainIsLive() throws IOException {
        String source = read(PRESENT_SWAPCHAIN);
        int start = source.indexOf("private boolean ensureSwapchainExists(boolean consumeExtentMismatch)");
        assertTrue(start >= 0, "ensureSwapchainExists must exist");
        int end = source.indexOf("VulkanSwapchain.create(", start);
        assertTrue(end > start, "swapchain creation site must follow");
        String head = source.substring(start, end);

        int liveCheck = head.indexOf("if (funnel.swapchain != null)");
        int windowLookup = head.indexOf("resolveCurrentWindowHandle()");
        assertTrue(liveCheck >= 0 && windowLookup > liveCheck,
                "live swapchain fast path must run before resolveCurrentWindowHandle()");
        assertFalse(head.contains("Class.forName(\"org.lwjgl.opengl.Display\")"),
                "ensureSwapchainExists must not perform inline Class.forName reflection");
        assertTrue(source.contains("cachedDisplayGetWindowMethod()"),
                "Display.getWindow Method must be cached");
    }

    @Test
    void timelineCompletedValueIsThreadedThroughBeginFrameWaitAndPoll() throws IOException {
        String context = read(CONTEXT);
        assertTrue(context.contains("public int facet$pollDeferredSubmits(long knownCompletedTimelineValue)"),
                "VulkanContext must accept a caller-supplied completed timeline value");
        assertTrue(context.contains("long timelineCompleted = knownCompletedTimelineValue;"),
                "facet$pollDeferredSubmits(long) must seed timelineCompleted from the parameter");

        String coord = read(COORDINATOR);
        int waitStart = coord.indexOf("boolean waitForSlot(int slot)");
        int drainStart = coord.indexOf("void facet$drainBindlessReleases()", waitStart);
        int pollStart = coord.indexOf("int facet$pollCompletedSlots()", drainStart);
        int pollEnd = coord.indexOf("return confirmed;", pollStart);
        assertTrue(waitStart > 0 && drainStart > waitStart && pollStart > drainStart && pollEnd > pollStart);

        String waitBody = coord.substring(waitStart, drainStart);
        assertTrue(waitBody.contains("this.context.facet$pollDeferredSubmits(confirmedTimeline);"),
                "waitForSlot must forward confirmed timelineValue to facet$pollDeferredSubmits");

        String drainBody = coord.substring(drainStart, pollStart);
        assertTrue(drainBody.contains("binding.advance(knownCompleted);"),
                "facet$drainBindlessReleases must reuse confirmed timelineValue when available");

        String pollBody = coord.substring(pollStart, pollEnd);
        assertFalse(pollBody.contains("timeline.isComplete("),
                "facet$pollCompletedSlots must not call timeline.isComplete() per slot");
        assertTrue(pollBody.contains("this.context.facet$pollDeferredSubmits(timelineCompleted);"),
                "facet$pollCompletedSlots must pass its single completedValue() read into facet$pollDeferredSubmits");
    }

    @Test
    void beginFrameHoistsTerrainDriverLambdaAndGatesStatisticsReset() throws IOException {
        String coord = read(COORDINATOR);
        assertTrue(coord.contains("private final java.util.function.Function<VulkanContext, org.soutalab.facet.core.shader.PackTerrainDriver> terrainDriverFactory"),
                "terrainDriverFactory must be hoisted to an instance field");

        int beginStart = coord.indexOf("void beginFrame(boolean modFboRequested)");
        int beginEnd = coord.indexOf("this.funnel.facet$beginBatcherFrame();", beginStart);
        assertTrue(beginStart > 0 && beginEnd > beginStart);
        String beginBody = coord.substring(beginStart, beginEnd);

        assertFalse(beginBody.contains("ctx -> this.owner.facet$lane1().terrainDriver()"),
                "beginFrame must not allocate a per-frame terrainDriver lambda");
        assertTrue(beginBody.contains("this.terrainDriverFactory"),
                "beginFrame must pass the cached terrainDriverFactory field");
        assertTrue(beginBody.contains("shouldResetStatisticsQueryPool(TerrainStatisticsReport.enabled(), written,"),
                "beginFrame must gate statisticsPool vkCmdResetQueryPool behind shouldResetStatisticsQueryPool");

        String target = read(GLLESS_TARGET);
        assertTrue(target.contains("presentAcquirePoolSatisfies(this.poolTargetImageCount, this.presentAcquireSemaphores.length, imageCount)"),
                "GllessFrameTarget.ensurePresentAcquirePool must check poolTargetImageCount and length >= imageCount");
    }
}
