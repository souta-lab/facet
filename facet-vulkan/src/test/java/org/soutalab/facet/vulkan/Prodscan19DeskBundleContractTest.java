package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK10;
import org.soutalab.facet.core.frame.ActiveRenderTargets;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit and contract pins for the prodscan19 desk optimization bundle (L5, L6, L8; q-facet-v040-0760).
 * L7 ({@code FramePassTimings.resolveSwitchesIfInputsChanged}) and L6b ({@code SectionVisibilityGraph}
 * precomputed cell coordinate lookup) were already landed on {@code origin/main} before this bundle.
 *
 * <p>Execution tests (issue #451) drive both publication caches field by field,
 * the present-result formatters at their table edges, and the host buffer's
 * constructor refusals. The one structural pin is L6's mapped-segment cache:
 * a mapped segment needs a live device buffer, so its invalidation wiring is
 * pinned by source shape while its refusal seats are executed here.
 */
final class Prodscan19DeskBundleContractTest {

    @Test
    void l5MainFramePublicationCacheReusesAcrossSwapchainCycleAndInvalidatesOnResizeOrHandleChange() {
        FrameCoordinator.MainFramePublicationCache cache = new FrameCoordinator.MainFramePublicationCache();
        int colorFmt = VK10.VK_FORMAT_B8G8R8A8_UNORM;
        int depthFmt = VK10.VK_FORMAT_D24_UNORM_S8_UINT;

        // Warm up 3 swapchain images + 1 owned fallback image.
        FrameCoordinator.MainFramePublication img0 = cache.getOrCreate(
                100L, 1000L, colorFmt, 500L, 5000L, depthFmt, 1920, 1080);
        FrameCoordinator.MainFramePublication img1 = cache.getOrCreate(
                101L, 1001L, colorFmt, 500L, 5000L, depthFmt, 1920, 1080);
        FrameCoordinator.MainFramePublication img2 = cache.getOrCreate(
                102L, 1002L, colorFmt, 500L, 5000L, depthFmt, 1920, 1080);
        FrameCoordinator.MainFramePublication owned = cache.getOrCreate(
                103L, 1003L, colorFmt, 500L, 5000L, depthFmt, 1920, 1080);

        // Steady-state swapchain cycling hits the cache with exact object identity.
        assertSame(img0, cache.getOrCreate(100L, 1000L, colorFmt, 500L, 5000L, depthFmt, 1920, 1080));
        assertSame(img1, cache.getOrCreate(101L, 1001L, colorFmt, 500L, 5000L, depthFmt, 1920, 1080));
        assertSame(img2, cache.getOrCreate(102L, 1002L, colorFmt, 500L, 5000L, depthFmt, 1920, 1080));
        assertSame(owned, cache.getOrCreate(103L, 1003L, colorFmt, 500L, 5000L, depthFmt, 1920, 1080));

        // Verify exact record contents.
        assertEquals(1, img0.targets().colorAttachments().size());
        ActiveRenderTargets.RenderTargetView colorView = img0.targets().colorAttachments().get(0);
        assertEquals(1000L, colorView.imageViewHandle());
        assertEquals(colorFmt, colorView.format());
        assertEquals(ActiveRenderTargets.LoadOp.LOAD, colorView.loadOp());
        assertEquals(ActiveRenderTargets.StoreOp.STORE, colorView.storeOp());
        assertNotNull(img0.targets().depthAttachment());
        assertEquals(5000L, img0.targets().depthAttachment().imageViewHandle());
        assertEquals(depthFmt, img0.targets().depthAttachment().format());
        assertEquals(1920, img0.targets().width());
        assertEquals(1080, img0.targets().height());
        assertEquals(100L, img0.images().colorImage());
        assertEquals(GllessFrameTarget.COLOR_RENDER_LAYOUT, img0.images().colorLayout());
        assertEquals(500L, img0.images().depthImage());
        assertEquals(GllessFrameTarget.DEPTH_RENDER_LAYOUT, img0.images().depthLayout());
        assertEquals(VulkanDepthFormat.hasStencil(depthFmt), img0.images().stencilAttached());

        // Resize with identical handles must miss and produce updated dimensions.
        FrameCoordinator.MainFramePublication resized = cache.getOrCreate(
                100L, 1000L, colorFmt, 500L, 5000L, depthFmt, 2560, 1440);
        assertNotSame(img0, resized);
        assertEquals(2560, resized.targets().width());
        assertEquals(1440, resized.targets().height());

        // Depthless target (depthStencilView == 0L) produces null depthAttachment.
        FrameCoordinator.MainFramePublication depthless = cache.getOrCreate(
                100L, 1000L, colorFmt, 0L, 0L, depthFmt, 1920, 1080);
        assertNotSame(img0, depthless);
        assertNull(depthless.targets().depthAttachment());

        // Format change must miss even with identical handles and extent.
        FrameCoordinator.MainFramePublication otherFmt = cache.getOrCreate(
                100L, 1000L, VK10.VK_FORMAT_R8G8B8A8_UNORM, 500L, 5000L, depthFmt, 1920, 1080);
        assertNotSame(img0, otherFmt);
        assertEquals(VK10.VK_FORMAT_R8G8B8A8_UNORM, otherFmt.targets().colorAttachments().get(0).format());
    }

    @Test
    void l5SeatTargetsCacheReusesAcrossSwapchainCycleAndInvalidatesOnResize() {
        PresentSwapchain.SeatTargetsCache cache = new PresentSwapchain.SeatTargetsCache();
        int fmt = VK10.VK_FORMAT_B8G8R8A8_UNORM;

        ActiveRenderTargets t0 = cache.getOrCreate(2000L, fmt, 1920, 1080);
        ActiveRenderTargets t1 = cache.getOrCreate(2001L, fmt, 1920, 1080);
        ActiveRenderTargets t2 = cache.getOrCreate(2002L, fmt, 1920, 1080);

        assertSame(t0, cache.getOrCreate(2000L, fmt, 1920, 1080));
        assertSame(t1, cache.getOrCreate(2001L, fmt, 1920, 1080));
        assertSame(t2, cache.getOrCreate(2002L, fmt, 1920, 1080));
        assertNull(t0.depthAttachment());
        assertEquals(ActiveRenderTargets.LoadOp.DONT_CARE, t0.colorAttachments().get(0).loadOp());
        assertEquals(ActiveRenderTargets.StoreOp.STORE, t0.colorAttachments().get(0).storeOp());

        ActiveRenderTargets resized = cache.getOrCreate(2000L, fmt, 1280, 720);
        assertNotSame(t0, resized);
        assertEquals(1280, resized.width());
        assertEquals(720, resized.height());

        // Filling beyond capacity still yields exact entries without stale hits.
        for (int i = 0; i < PresentSwapchain.SeatTargetsCache.CAPACITY + 4; i++) {
            ActiveRenderTargets entry = cache.getOrCreate(3000L + i, fmt, 1920, 1080);
            assertEquals(3000L + i, entry.colorAttachments().get(0).imageViewHandle());
        }
    }

    @Test
    void l6HostBufferCachesMappedSegmentAndInvalidatesOnGrowthAndDelete() throws IOException {
        String hostBufferSrc = readRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanHostBuffer.java");
        String frontendSrc = readRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java");

        assertTrue(hostBufferSrc.contains("public MemorySegment mappedSegment(long bytes)"),
                "VulkanHostBuffer should expose per-buffer cached mappedSegment(long)");
        assertTrue(hostBufferSrc.contains("this.mappedSegment = null;"),
                "VulkanHostBuffer must invalidate cached mappedSegment on growth and delete");
        assertFalse(frontendSrc.contains("MAPPED_CACHE_SLOTS"),
                "Lane1TerrainFrontend should no longer use the fixed-size ThreadLocal ring cache");
        assertTrue(frontendSrc.contains("return buffer.mappedSegment(bytes);"),
                "Lane1TerrainFrontend.mapped should delegate directly to buffer.mappedSegment(bytes)");
    }

    @Test
    void l8PresentResultStringsMatchExactFormatAndReuseSteadyStateInstances() {
        for (int i = 0; i < 8; i++) {
            String async1 = VulkanSwapchain.formatDirectAsyncResult(i);
            String async2 = VulkanSwapchain.formatDirectAsyncResult(i);
            assertEquals("present image: direct image " + i + " (async)", async1);
            assertSame(async1, async2, "steady-state direct async result must reuse prebuilt String");

            String sync1 = VulkanSwapchain.formatDirectPresentResult(i, VK10.VK_SUCCESS);
            String sync2 = VulkanSwapchain.formatDirectPresentResult(i, VK10.VK_SUCCESS);
            assertEquals("present image: direct image " + i + " (0)", sync1);
            assertSame(sync1, sync2, "steady-state direct sync result must reuse prebuilt String");
        }

        // Suboptimal and out-of-table indices still format identically.
        assertEquals("present image: direct image 2 (" + KHRSwapchain.VK_SUBOPTIMAL_KHR + ")",
                VulkanSwapchain.formatDirectPresentResult(2, KHRSwapchain.VK_SUBOPTIMAL_KHR));
        assertEquals("present image: direct image 12 (async)",
                VulkanSwapchain.formatDirectAsyncResult(12));
        assertEquals("present image: direct image 12 (0)",
                VulkanSwapchain.formatDirectPresentResult(12, VK10.VK_SUCCESS));
    }

    @Test
    void l5EveryKeyFieldChangeMissesThePublicationCache() {
        FrameCoordinator.MainFramePublicationCache cache =
                new FrameCoordinator.MainFramePublicationCache();
        int colorFmt = VK10.VK_FORMAT_B8G8R8A8_UNORM;
        int depthFmt = VK10.VK_FORMAT_D24_UNORM_S8_UINT;
        FrameCoordinator.MainFramePublication base = cache.getOrCreate(
                100L, 1000L, colorFmt, 500L, 5000L, depthFmt, 1920, 1080);
        assertSame(base, cache.getOrCreate(100L, 1000L, colorFmt, 500L, 5000L, depthFmt, 1920, 1080),
                "the identical tuple hits");
        assertNotSame(base, cache.getOrCreate(101L, 1000L, colorFmt, 500L, 5000L, depthFmt, 1920, 1080),
                "colour image change misses");
        assertNotSame(base, cache.getOrCreate(100L, 1001L, colorFmt, 500L, 5000L, depthFmt, 1920, 1080),
                "colour view change misses");
        assertNotSame(base, cache.getOrCreate(100L, 1000L, VK10.VK_FORMAT_R8G8B8A8_UNORM,
                500L, 5000L, depthFmt, 1920, 1080), "colour format change misses");
        assertNotSame(base, cache.getOrCreate(100L, 1000L, colorFmt, 501L, 5000L, depthFmt, 1920, 1080),
                "depth image change misses");
        assertNotSame(base, cache.getOrCreate(100L, 1000L, colorFmt, 500L, 5001L, depthFmt, 1920, 1080),
                "depth view change misses");
        assertNotSame(base, cache.getOrCreate(100L, 1000L, colorFmt, 500L, 5000L,
                VK10.VK_FORMAT_D32_SFLOAT, 1920, 1080), "depth format change misses");
        assertNotSame(base, cache.getOrCreate(100L, 1000L, colorFmt, 500L, 5000L, depthFmt, 1921, 1080),
                "width change misses");
        assertNotSame(base, cache.getOrCreate(100L, 1000L, colorFmt, 500L, 5000L, depthFmt, 1920, 1081),
                "height change misses");
        // Eight misses fill the cache past capacity, so the base tuple may have
        // been evicted; re-asking it must still rebuild its exact publication.
        FrameCoordinator.MainFramePublication rebuilt = cache.getOrCreate(
                100L, 1000L, colorFmt, 500L, 5000L, depthFmt, 1920, 1080);
        assertEquals(100L, rebuilt.images().colorImage());
        assertEquals(1000L, rebuilt.targets().colorAttachments().get(0).imageViewHandle());
        assertEquals(1920, rebuilt.targets().width());
    }

    @Test
    void l5SeatTargetsCacheMissesOnFormatAndEvictsWithoutStaleHits() {
        PresentSwapchain.SeatTargetsCache cache = new PresentSwapchain.SeatTargetsCache();
        int fmt = VK10.VK_FORMAT_B8G8R8A8_UNORM;
        ActiveRenderTargets base = cache.getOrCreate(2000L, fmt, 1920, 1080);
        assertNotSame(base, cache.getOrCreate(2000L, VK10.VK_FORMAT_R8G8B8A8_UNORM, 1920, 1080),
                "format change misses even with the same view and extent");
        assertNotSame(base, cache.getOrCreate(2000L, fmt, 1920, 1081), "height change misses");
        // Overfill past capacity: every entry returned must carry its own key,
        // and re-asking an evicted key rebuilds it correctly rather than
        // returning a neighbour's targets.
        for (int i = 0; i < PresentSwapchain.SeatTargetsCache.CAPACITY * 2; i++) {
            ActiveRenderTargets entry = cache.getOrCreate(4000L + i, fmt, 800, 600);
            assertEquals(4000L + i, entry.colorAttachments().get(0).imageViewHandle());
            assertEquals(800, entry.width());
            assertEquals(600, entry.height());
        }
        ActiveRenderTargets rebuilt = cache.getOrCreate(2000L, fmt, 1920, 1080);
        assertEquals(2000L, rebuilt.colorAttachments().get(0).imageViewHandle());
        assertEquals(1920, rebuilt.width());
    }

    @Test
    void l6HostBufferConstructorRefusesBeforeTouchingTheDevice() {
        assertThrows(IllegalArgumentException.class,
                () -> new VulkanHostBuffer(null, 256L, 0),
                "a null context is refused up front");
        assertThrows(IllegalArgumentException.class,
                () -> new VulkanHostBuffer(null, 0L, 0),
                "the context refusal precedes any device work");
    }

    @Test
    void l8PresentResultFormattersHoldAtTableEdges() {
        assertEquals("present image: direct image -1 (async)",
                VulkanSwapchain.formatDirectAsyncResult(-1),
                "a negative index formats fresh, never indexes the cache table");
        assertEquals("present image: direct image -1 (0)",
                VulkanSwapchain.formatDirectPresentResult(-1, VK10.VK_SUCCESS));
        assertEquals("present image: direct image 0 (-4)",
                VulkanSwapchain.formatDirectPresentResult(0, -4),
                "a failure result is never served the cached success string");
        assertNotSame(VulkanSwapchain.formatDirectPresentResult(0, -4),
                VulkanSwapchain.formatDirectPresentResult(0, -4),
                "non-success results are formatted per call, not cached");
    }

    private static String readRepoFile(String repoRelative) throws IOException {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Paths.get("..").resolve(repoRelative));
    }
}
