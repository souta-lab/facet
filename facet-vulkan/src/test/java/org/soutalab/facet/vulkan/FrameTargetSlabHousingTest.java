package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The R-54 housing of the GL-less frame target's images, pinned without a device.
 * <p>
 * Every image this target creates - the frame's own colour and depth, each pair's colour, depth and
 * extra colours, and the shared depth store's - used to carry a dedicated {@code vkAllocateMemory}
 * (census site {@code frameTarget}: 12 live allocations in the Stage 0 scene, one per image). They are
 * now slab sub-allocations, the mirrored textures' shape - the frame's own and the default pair's in
 * the context's device-local image slab pool, and (prescription (f), pinned by
 * {@code FrameTargetPoolSeparationTest}) each chain pair's and the shared depth store's in the
 * dedicated frame-target image pool - so the live allocation count is bounded by the pools' slab caps
 * rather than by the image count. These
 * pins read the source so a dedicated route cannot reappear silently: the allocator goes through the
 * pool, no {@code VulkanContext.allocateMemory} / {@code freeMemory} call remains anywhere in the
 * target, releases are keyed on the slab completion currency, and the after-bind fault site exists so
 * a leg can exercise the half-created rollback. The slab routing rules are
 * pure and executed directly below; the remaining source pins are structural
 * (device-bound seats), documented here per AGENTS.md.
 */
class FrameTargetSlabHousingTest {

    @Test
    void theAllocatorGoesThroughTheDeviceLocalImageSlabPool() throws IOException {
        String allocator = methodSlice(frameTargetSource(),
                "private AllocatedImage allocateImage(boolean color", 6000);
        assertTrue(allocator.contains("facet$deviceLocalImageSlabs(requirements.memoryTypeBits())"),
                "the frame's own and the default pair's backing memory comes from the device-local image "
                        + "slab pool (the chain pairs' dedicated pool is the other branch of the same call)");
        assertTrue(allocator.contains(".allocate(requirements.size(), requirements.alignment())"),
                "the image's own requirements size the sub-allocation");
        assertTrue(allocator.contains("bindImage(image, allocation)"),
                "the bind goes through the allocator, keeping the offset arithmetic in one place");
        assertFalse(allocator.contains("VulkanContext.allocateMemory"),
                "no dedicated allocation remains in the allocator");
        assertFalse(allocator.contains("\"frameTarget\""),
                "the frameTarget census site is gone with the dedicated route");
    }

    @Test
    void noDedicatedAllocationOrFreeRemainsAnywhereInTheTarget() throws IOException {
        String source = frameTargetSource();
        assertFalse(source.contains("VulkanContext.allocateMemory"),
                "no path in the target allocates dedicated memory");
        assertFalse(source.contains("VulkanContext.freeMemory"),
                "no path in the target frees dedicated memory - the slab is the pool's to free");
    }

    @Test
    void releasesAreKeyedOnTheSlabReleaseValue() throws IOException {
        String helper = methodSlice(frameTargetSource(), "private void releaseAllocation", 1600);
        assertTrue(helper.contains("this.context.facet$releaseSlabAfterQueuedFrames(allocation)"),
                "a frame still queued for the worker may name the range");
        String release = methodSlice(contextSource(), "public void facet$releaseSlabAfterQueuedFrames", 400);
        assertTrue(release.contains("allocation.owner().release(allocation"),
                "a release goes back to the allocation's own pool");
        assertTrue(release.contains("facet$slabReleaseValue()"),
                "the release is keyed on the context's slab completion currency, the one every tenant uses");
    }

    @Test
    void theAfterBindFaultSiteKeepsTheRollbackExercisable() throws IOException {
        String allocator = methodSlice(frameTargetSource(),
                "private AllocatedImage allocateImage(boolean color", 6000);
        assertTrue(allocator.contains("VulkanAllocationFault.shouldFail(\"GllessFrameTarget:afterBind\")"),
                "a failure can be injected after the bind, where the rollback has an image and an allocation");
        assertTrue(allocator.contains("releaseAllocation(allocation)"),
                "the rollback hands the allocation back before the failure propagates");
    }


    @Test
    void theSlabRoutingRulesClassifyBySizeAndFragmentation() throws Exception {
        Class<?> allocator = Class.forName(
                "org.soutalab.facet.vulkan.hal.SlabAllocator");
        java.lang.reflect.Method routes = allocator.getDeclaredMethod(
                "routesDirectlyToDedicatedSlab", long.class, long.class);
        routes.setAccessible(true);
        long slab = 64L * 1024 * 1024;
        assertFalse((Boolean) routes.invoke(null, slab / 4 - 1, slab),
                "below a quarter slab the ordinary ledger serves the request");
        assertTrue((Boolean) routes.invoke(null, slab / 4, slab),
                "at a quarter slab the dedicated shape takes over");
        assertTrue((Boolean) routes.invoke(null, slab, slab));

        java.lang.reflect.Method serves = allocator.getDeclaredMethod(
                "servesViaDedicatedSlab", long.class, long.class, long.class);
        serves.setAccessible(true);
        // Fragmentation: enough free bytes, no single run big enough.
        assertTrue((Boolean) serves.invoke(null, 270_000_000L, 39_000_000L, 41_000_000L));
        // Genuine exhaustion still refuses.
        assertFalse((Boolean) serves.invoke(null, 40_000_000L, 39_000_000L, 41_000_000L));
        // A run that fits is the ordinary ledger's job, not the dedicated shape's.
        assertFalse((Boolean) serves.invoke(null, 100_000_000L, 41_000_000L, 41_000_000L));
        assertTrue((Boolean) serves.invoke(null, 41_000_000L, 40_999_999L, 41_000_000L),
                "free bytes exactly covering the request still classify as fragmentation");
    }

    private static String frameTargetSource() throws IOException {
        return Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GllessFrameTarget.java"));
    }

    private static String contextSource() throws IOException {
        return Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java"));
    }

    /** A slice of one method, from its signature, long enough to cover the lines this pin reads. */
    private static String methodSlice(String source, String signature, int length) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "cannot find " + signature);
        return source.substring(start, Math.min(source.length(), start + length));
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
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }
}
