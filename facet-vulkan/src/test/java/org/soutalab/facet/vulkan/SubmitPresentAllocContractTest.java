package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source contracts for PERF-SCOUT6 E-1/E-2 (q-facet-v040-0533): the submit and present paths copy
 * semaphore values into MemoryStack memory immediately, so the heap arrays they used to stage
 * through were pure per-call garbage - {@code submitWithSemaphores} runs about 30 times a frame.
 * These pins are by source shape, like {@link PresentTransitionFoldContractTest}: the compaction
 * rules themselves (null handles dropped, one ALL_COMMANDS stage per wait, exact counts) are
 * unchanged and stay pinned by the older contracts; what is pinned here is that no heap array is
 * allocated to stage values on these paths, and that the scalar overloads exist so the
 * one-semaphore call sites never materialise a one-element array.
 * <p>
 * Execution half (issue #451): the scalar overloads' signatures are resolved
 * reflectively against the loaded production class, so a signature drift
 * fails here even if the source pins still match. The allocation-shape pins
 * remain structural: "no heap staging array on this path" is a code-shape
 * contract that cannot be executed without a live Vulkan device, so it stays
 * as documented source assertions per AGENTS.md.
 */
class SubmitPresentAllocContractTest {

    private static final String CONTEXT =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java";
    private static final String SWAPCHAIN =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
    }

    private static String window(String text, String anchor, int length) {
        int start = text.indexOf(anchor);
        assertTrue(start >= 0, "anchor is present: " + anchor);
        return text.substring(start, Math.min(text.length(), start + length));
    }

    /** E-1: the scalar submit overload goes straight to the shared body in scalar mode. */
    @Test
    void theScalarSubmitOverloadAllocatesNoArrays() throws IOException {
        String scalar = window(read(CONTEXT),
                "public void submitWithSemaphores(VkCommandBuffer commandBuffer, long waitSemaphore,"
                        + " long signalSemaphore) {",
                400);
        assertTrue(scalar.contains("submitWithSemaphoresImpl(commandBuffer, null, null, waitSemaphore,"
                        + " signalSemaphore, true);"),
                "the scalar overload delegates in scalar mode");
        assertFalse(scalar.contains("new long[]"),
                "the scalar overload must not materialise one-element arrays");
    }

    /** E-1: the shared body compacts into MemoryStack buffers, never into heap staging arrays. */
    @Test
    void theSubmitBodyCompactsIntoStackBuffers() throws IOException {
        String impl = window(read(CONTEXT), "private void submitWithSemaphoresImpl(", 7000);
        assertTrue(impl.contains("stack.mallocLong(waitCount)"),
                "wait handles are compacted into a stack buffer");
        assertTrue(impl.contains("stack.mallocInt(waitCount)"),
                "wait stages are compacted into a stack buffer");
        assertTrue(impl.contains("stack.mallocLong(signalCount)"),
                "signal handles are compacted into a stack buffer");
        assertFalse(impl.contains("new long[waitCount]"), "no heap wait staging array");
        assertFalse(impl.contains("new int[waitCount]"), "no heap stage staging array");
        assertFalse(impl.contains("new long[signalCount]"), "no heap signal staging array");
        assertFalse(impl.contains("stack.longs("), "no array-to-stack copy remains in the submit body");
        assertFalse(impl.contains("stack.ints("), "no array-to-stack copy remains in the submit body");
    }

    /** E-2: the present fallback calls the scalar external-entry overload, array-free. */
    @Test
    void thePresentFallbackUsesTheScalarExternalOverload() throws IOException {
        String body = window(read(SWAPCHAIN), "private String facet$presentDirect(", 12000);
        assertTrue(body.contains("facet$submitDeferredExternal(transition,"),
                "the fallback still enqueues the transition as an external entry");
        assertTrue(body.contains("unconsumedAcquire, renderFinished);"),
                "the fallback passes its two handles scalarly");
        assertFalse(body.contains("new long[] {unconsumedAcquire}"),
                "the fallback must not materialise a one-element wait array");
        assertFalse(body.contains("new long[] {renderFinished}"),
                "the fallback must not materialise a one-element signal array");
    }

    /** E-2: the scalar external overload exists and keeps the compact contract for one handle. */
    @Test
    void theScalarExternalOverloadKeepsTheCompactContract() throws IOException {
        String scalar = window(read(CONTEXT),
                "public boolean facet$submitDeferredExternal(VkCommandBuffer commandBuffer, long waitSemaphore,",
                1600);
        assertTrue(scalar.contains("waitSemaphore != VK_NULL_HANDLE"),
                "a null wait handle compacts to no wait, as in the array path");
        assertTrue(scalar.contains("VK_PIPELINE_STAGE_ALL_COMMANDS_BIT"),
                "the single wait carries the ALL_COMMANDS stage the caller used to pass explicitly");
        assertTrue(scalar.contains("facet$submitDeferredExternalCompacted(commandBuffer, waits, stages,"
                        + " signals);"),
                "the scalar overload shares the compacted-entry enqueue");
    }

    /** E-2: submitPreRecorded compacts into the caller's stack, not into heap staging arrays. */
    @Test
    void submitPreRecordedCompactsIntoStackBuffers() throws IOException {
        String body = window(read(SWAPCHAIN), "private String submitPreRecorded(", 3500);
        assertTrue(body.contains("stack.mallocLong(waitCount)"),
                "wait handles are compacted into a stack buffer");
        assertTrue(body.contains("stack.mallocInt(waitCount)"),
                "wait stages are compacted into a stack buffer");
        assertTrue(body.contains("stack.mallocLong(signalCount)"),
                "signal handles are compacted into a stack buffer");
        assertFalse(body.contains("new long[waitCount]"), "no heap wait staging array");
        assertFalse(body.contains("new int[waitCount]"), "no heap stage staging array");
        assertFalse(body.contains("new long[signalCount]"), "no heap signal staging array");
    }

    /** The scalar overloads exist with exactly the scalar shapes the call sites use. */
    @Test
    void theScalarOverloadsResolveOnTheLoadedClass() throws Exception {
        Class<?> commandBuffer = org.lwjgl.vulkan.VkCommandBuffer.class;
        java.lang.reflect.Method scalarSubmit = VulkanContext.class.getMethod(
                "submitWithSemaphores", commandBuffer, long.class, long.class);
        assertEquals(void.class, scalarSubmit.getReturnType());
        java.lang.reflect.Method arraySubmit = VulkanContext.class.getMethod(
                "submitWithSemaphores", commandBuffer, long[].class, long[].class);
        assertEquals(void.class, arraySubmit.getReturnType());
        java.lang.reflect.Method scalarExternal = VulkanContext.class.getMethod(
                "facet$submitDeferredExternal", commandBuffer, long.class, long.class);
        assertEquals(boolean.class, scalarExternal.getReturnType());
        java.lang.reflect.Method arrayExternal = VulkanContext.class.getMethod(
                "facet$submitDeferredExternal", commandBuffer, long[].class, int[].class, long[].class);
        assertEquals(boolean.class, arrayExternal.getReturnType());
        // No scalar overload may smuggle an array parameter back in.
        for (java.lang.reflect.Method method : new java.lang.reflect.Method[]{scalarSubmit, scalarExternal}) {
            for (Class<?> parameter : method.getParameterTypes()) {
                assertFalse(parameter.isArray(),
                        method.getName() + " scalar overload must not take arrays");
            }
        }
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
