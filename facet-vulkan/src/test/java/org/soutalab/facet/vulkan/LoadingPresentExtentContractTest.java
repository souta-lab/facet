package org.soutalab.facet.vulkan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The loading screen's present-extent contract (play report item 5, LOADSCREEN-SIZE-2026-12-07): while
 * the window is still settling into its real size, the splash must be blitted scaled over the swapchain's
 * whole current extent - never shown as a differently-sized picture whose overflow is clipped at the
 * window's edge - and a stale extent must be found on the first loading present, not the eighth.
 * <p>
 * The reported frame (the user's own desktop photo, 2026-12-07) is the signature this pins against: a
 * sway-tiled window whose Mojang logo, {@code Loading}/{@code PreInitialization} progress text and bars
 * and the memory bar ran off the window's right edge - the picture drawn at a larger size than the
 * window, presented without following the current extent.
 * <p>
 * A second photo the same day shows the resize arriving mid-load (at the CCL {@code ModelLoading}
 * 3060/4314 step) with the logo and progress text still clipped at the right edge afterwards, so the
 * contract is per-present, not a one-shot fix at the first present: every loading present re-asks the
 * live extent and the next one is laid out and blitted at it.
 * <p>
 * Two pure decisions carry the fix and are pinned here. The blit's destination is always the whole
 * swapchain extent ({@link VulkanSwapchain#presentBlitDestinationOffsets}), so the recorded blit scales
 * the source onto the presented image; and the loading present's live-extent verdict
 * ({@link VulkanSwapchain#loadingExtentDiffers}) fires on any usable fresh extent that disagrees with
 * the swapchain's, in either direction - a window that grew past the swapchain and a tiled window the
 * swapchain still overhangs are the same defect. The game frame's present path is not touched by either
 * decision: it keeps the shared blit recording and its throttled extent check.
 * <p>
 * Structural seat (per AGENTS.md): the two SDL-pump source pins below stay source-shape
 * assertions because the pump ordering lives inside device-bound present entries that
 * cannot execute headless; every pure decision around them is executed directly.
 */
class LoadingPresentExtentContractTest {

    @Test
    void splashPumpDiscardsThePreResizeDrawable() {
        int[] previous = CopyReadSide.windowSizeCache;
        try {
            CopyReadSide.windowSizeCache = new int[] {1920, 1080};
            CopyReadSide.refreshLoadingSize(new int[] {468, 1018});
            assertArrayEquals(new int[] {468, 1018}, CopyReadSide.cachedWindowFramebufferSize());
            CopyReadSide.refreshLoadingSize(null);
            org.junit.jupiter.api.Assertions.assertNull(CopyReadSide.windowSizeCache);
        } finally {
            CopyReadSide.windowSizeCache = previous;
        }
    }

    @Test
    void theBlitDestinationIsTheWholeSwapchainExtent() {
        assertArrayEquals(new int[] {0, 0, 1920, 1080},
                VulkanSwapchain.presentBlitDestinationOffsets(1920, 1080));
        assertArrayEquals(new int[] {0, 0, 854, 480},
                VulkanSwapchain.presentBlitDestinationOffsets(854, 480));
    }

    @Test
    void theBlitDestinationScalesWithTheExtentRatherThanAHardcodedSize() {
        // The tiled pane from the report's family of sizes: the destination follows whatever extent the
        // swapchain currently has, so a source laid out at any other size is scaled onto it whole.
        assertArrayEquals(new int[] {0, 0, 626, 1056},
                VulkanSwapchain.presentBlitDestinationOffsets(626, 1056));
    }

    @Test
    void aWindowThatGrewPastTheSwapchainDiffers() {
        assertTrue(VulkanSwapchain.loadingExtentDiffers(1920, 1080, 854, 480));
    }

    @Test
    void aSwapchainLargerThanTheTiledWindowDiffers() {
        // The reported sway case: the swapchain still holds the larger size, the window is the tile.
        assertTrue(VulkanSwapchain.loadingExtentDiffers(1280, 1080, 1920, 1080));
    }

    @Test
    void aHeightOnlyDifferenceDiffers() {
        assertTrue(VulkanSwapchain.loadingExtentDiffers(1280, 720, 1280, 1080));
    }

    @Test
    void aMatchingExtentDoesNotDiffer() {
        assertFalse(VulkanSwapchain.loadingExtentDiffers(1920, 1080, 1920, 1080));
    }

    // ---- The post-#737 remainder (the user's FTB launch, 2026-12-08): the verdict above can only
    // fire on a fresh extent, and on the SDL line the "fresh" extent is SDL's stored window size,
    // which a Wayland configure only reaches after SDL's event queue is pumped. Nothing pumped it
    // during the FML load - the game present's poll explicitly leaves SDL to a loader frame loop
    // that does not run in that phase - so the swapchain held the requested 854x480 for the first
    // 32 s of the measured launch and rebuilt to the tiled 626x1018 only right after a
    // drawSplashScreen call pumped the queue. The loading entries therefore pump before they
    // ensure. Pinned by source shape, like the other wiring contracts, because the mechanism lives
    // inside device-bound methods.

    private static String read(String repoRelative) throws IOException {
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
    void bothLoadingPresentEntriesPumpSdlEventsBeforeEnsuring() throws IOException {
        String adapter = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java");
        int forgeEntry = adapter.indexOf("public int[] presentLoadingProgress(");
        int clsEntry = adapter.indexOf("public int[] presentCustomLoadingProgress(");
        assertTrue(forgeEntry >= 0 && clsEntry > forgeEntry, "both loading entries are present");
        String forgeBody = adapter.substring(forgeEntry, clsEntry);
        String clsBody = adapter.substring(clsEntry, adapter.indexOf("public void finishLoadingProgress()", clsEntry));
        assertTrue(forgeBody.contains("FacetWindow.sdlPumpEvents();"),
                "the Forge splash entry pumps SDL events");
        assertTrue(clsBody.contains("FacetWindow.sdlPumpEvents();"),
                "the CLS splash entry pumps SDL events");
        assertTrue(forgeBody.indexOf("FacetWindow.sdlPumpEvents();") < forgeBody.indexOf("ensureSwapchain()"),
                "the Forge entry pumps before it ensures the swapchain");
        assertTrue(clsBody.indexOf("FacetWindow.sdlPumpEvents();") < clsBody.indexOf("ensureSwapchain()"),
                "the CLS entry pumps before it ensures the swapchain");
    }

    @Test
    void thePumpReachesSdlPumpEventsAndIsSdlGated() throws IOException {
        String window = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetWindow.java");
        int pump = window.indexOf("public static void sdlPumpEvents()");
        assertTrue(pump >= 0, "FacetWindow.sdlPumpEvents exists");
        String body = window.substring(pump, window.indexOf("public static boolean sdlConsumeResized()", pump));
        assertTrue(body.contains("if (!sdl())"), "the pump is a no-op off the SDL line");
        assertTrue(body.contains("SDLEvents.SDL_PumpEvents()"), "the pump reaches SDL_PumpEvents");
    }

    // ---- The composition remainder (ITEM5-SEAT-RESPLIT-2026-12-10): the predicate above only ever
    // saw the capabilities candidate. extentOf returns a concrete currentExtent verbatim and drops
    // the drawable, so on a WSI that keeps reporting the creation-time fullscreen extent the fresh
    // check compared the swapchain against itself and never fired - the splash stayed clipped in
    // the user's sway tile. The composed decision gives the drawable its own vote.

    private static SwapchainCreateArguments.Surface surface(long currentW, long currentH,
            int minW, int minH, int maxW, int maxH) {
        SwapchainCreateArguments.Surface surface = new SwapchainCreateArguments.Surface();
        surface.currentExtentWidth = currentW;
        surface.currentExtentHeight = currentH;
        surface.minExtentWidth = minW;
        surface.minExtentHeight = minH;
        surface.maxExtentWidth = maxW;
        surface.maxExtentHeight = maxH;
        return surface;
    }

    @Test
    void aConcreteCapsExtentMatchingTheSwapchainCannotHideASmallerDrawable() {
        // Caps still report the fullscreen 1920x1080 the swapchain was created at; the actual
        // tiled drawable is 626x1018. Before the composition this was a permanent no-drift.
        SwapchainCreateArguments.Surface surface = surface(1920, 1080, 1, 1, 8192, 8192);
        assertTrue(SwapchainCreateArguments.loadingExtentDrift(surface, 626, 1018, 1920, 1080));
    }

    @Test
    void aDrawableMatchingTheSwapchainCastsNoDriftVote() {
        SwapchainCreateArguments.Surface surface = surface(1920, 1080, 1, 1, 8192, 8192);
        assertFalse(SwapchainCreateArguments.loadingExtentDrift(surface, 1920, 1080, 1920, 1080));
    }

    @Test
    void anUnusableDrawableCastsNoDriftVote() {
        SwapchainCreateArguments.Surface surface = surface(1920, 1080, 1, 1, 8192, 8192);
        assertFalse(SwapchainCreateArguments.loadingExtentDrift(surface, 0, 0, 1920, 1080));
    }

    @Test
    void aDrawableBeyondTheSurfaceMaximumIsClampedBeforeVoting() {
        SwapchainCreateArguments.Surface surface = surface(1920, 1080, 1, 1, 1920, 1080);
        assertFalse(SwapchainCreateArguments.loadingExtentDrift(surface, 2560, 1440, 1920, 1080));
    }

    @Test
    void aCapsExtentThatMovedStillFiresThroughTheComposition() {
        SwapchainCreateArguments.Surface surface =
                surface(SwapchainCreateArguments.EXTENT_UNSPECIFIED,
                        SwapchainCreateArguments.EXTENT_UNSPECIFIED, 1, 1, 8192, 8192);
        assertTrue(SwapchainCreateArguments.loadingExtentDrift(surface, 1280, 720, 1920, 1080));
    }

    // ---- The item 5 remainder (ITEM5-SEAT-RESPLIT-2026-12-10): the verdict above compares the
    // swapchain against extentOf, which returns a concrete caps.currentExtent verbatim and discards
    // the drawable - so a WSI that keeps reporting the creation-time extent makes the check compare
    // the swapchain against itself. The composed decision therefore gives the drawable (clamped to
    // the surface limits) its own vote.

    private static SwapchainCreateArguments.Surface surfaceWithConcreteExtent(int width, int height) {
        SwapchainCreateArguments.Surface surface = new SwapchainCreateArguments.Surface();
        surface.currentExtentWidth = width;
        surface.currentExtentHeight = height;
        surface.minExtentWidth = 1;
        surface.minExtentHeight = 1;
        surface.maxExtentWidth = 4096;
        surface.maxExtentHeight = 4096;
        return surface;
    }

    @Test
    void aConcreteCapsExtentMatchingTheSwapchainCannotHideASmallerTiledDrawable() {
        // Caps still report the creation-time 1920x1080 and the swapchain matches them, but the
        // compositor is showing the 626x1018 sway tile: the drawable vote must raise the verdict.
        SwapchainCreateArguments.Surface surface = surfaceWithConcreteExtent(1920, 1080);
        assertTrue(SwapchainCreateArguments.loadingExtentDrift(surface, 626, 1018, 1920, 1080));
    }

    @Test
    void noDriftWhenCapsAndDrawableBothMatchTheSwapchain() {
        SwapchainCreateArguments.Surface surface = surfaceWithConcreteExtent(1920, 1080);
        assertFalse(SwapchainCreateArguments.loadingExtentDrift(surface, 1920, 1080, 1920, 1080));
    }

    @Test
    void aCapsDifferenceStillDriftsWhenTheDrawableMatches() {
        SwapchainCreateArguments.Surface surface = surfaceWithConcreteExtent(1280, 720);
        assertTrue(SwapchainCreateArguments.loadingExtentDrift(surface, 1920, 1080, 1920, 1080));
    }

    @Test
    void anUnusableDrawableCastsNoVote() {
        SwapchainCreateArguments.Surface surface = surfaceWithConcreteExtent(1920, 1080);
        assertFalse(SwapchainCreateArguments.loadingExtentDrift(surface, 0, 0, 1920, 1080));
        assertFalse(SwapchainCreateArguments.loadingExtentDrift(surface, -1, 1080, 1920, 1080));
    }

    @Test
    void theDrawableVoteIsClampedToTheSurfaceLimits() {
        SwapchainCreateArguments.Surface surface = surfaceWithConcreteExtent(1920, 1080);
        assertArrayEquals(new int[] {4096, 1080},
                SwapchainCreateArguments.drawableExtentOf(surface, 8192, 1080));
        // A drawable beyond the creatable maximum clamps onto the swapchain extent: no drift.
        surface.maxExtentWidth = 1920;
        assertFalse(SwapchainCreateArguments.loadingExtentDrift(surface, 2560, 1080, 1920, 1080));
    }

    @Test
    void anUnusableFreshExtentNeverDiffers() {
        // A failed capabilities query or a minimised window answers {0, 0} (or a negative extent): that
        // is not a resize, and rebuilding on it would churn the swapchain through the whole settle.
        assertFalse(VulkanSwapchain.loadingExtentDiffers(0, 0, 854, 480));
        assertFalse(VulkanSwapchain.loadingExtentDiffers(1920, 0, 854, 480));
        assertFalse(VulkanSwapchain.loadingExtentDiffers(0, 1080, 854, 480));
        assertFalse(VulkanSwapchain.loadingExtentDiffers(-1, -1, 854, 480));
    }

    // ---- Execution strengthening (#451): the extent composition's remaining pure seats.

    @Test
    void extentOfReturnsAConcreteCapsExtentVerbatimWithItsProvenance() {
        SwapchainCreateArguments.Surface surface = surface(1920, 1080, 640, 480, 1280, 720);
        // Even outside min/max, a dictated currentExtent wins verbatim and is marked fromSurface.
        assertArrayEquals(new int[] {1920, 1080, 1},
                SwapchainCreateArguments.extentOf(surface, 800, 600));
    }

    @Test
    void extentOfClampsTheRequestWhenCapsDoNotDictate() {
        SwapchainCreateArguments.Surface surface = surface(
                SwapchainCreateArguments.EXTENT_UNSPECIFIED,
                SwapchainCreateArguments.EXTENT_UNSPECIFIED, 640, 480, 1280, 720);
        assertArrayEquals(new int[] {800, 600, 0},
                SwapchainCreateArguments.extentOf(surface, 800, 600));
        assertArrayEquals(new int[] {640, 720, 0},
                SwapchainCreateArguments.extentOf(surface, 100, 4000));
        assertArrayEquals(new int[] {1280, 480, 0},
                SwapchainCreateArguments.extentOf(surface, 4000, 100));
    }

    @Test
    void extentOfNeverClampsBelowOneOrAboveAnInvertedCeiling() {
        SwapchainCreateArguments.Surface surface = surface(
                SwapchainCreateArguments.EXTENT_UNSPECIFIED,
                SwapchainCreateArguments.EXTENT_UNSPECIFIED, 0, -5, 0, -5);
        assertArrayEquals(new int[] {1, 1, 0},
                SwapchainCreateArguments.extentOf(surface, 0, -1));
        surface.minExtentWidth = 100;
        surface.maxExtentWidth = 50;
        assertArrayEquals(new int[] {100, 1, 0},
                SwapchainCreateArguments.extentOf(surface, 75, 1));
    }

    @Test
    void drawableExtentClampsBothDirectionsIndependently() {
        SwapchainCreateArguments.Surface surface = surface(1920, 1080, 640, 480, 1280, 720);
        assertArrayEquals(new int[] {640, 720},
                SwapchainCreateArguments.drawableExtentOf(surface, 100, 4000));
        assertArrayEquals(new int[] {1280, 480},
                SwapchainCreateArguments.drawableExtentOf(surface, 4000, 100));
        assertArrayEquals(new int[] {800, 600},
                SwapchainCreateArguments.drawableExtentOf(surface, 800, 600));
    }

    @Test
    void aWidthOnlyDrawableDifferenceDrifts() {
        SwapchainCreateArguments.Surface surface = surfaceWithConcreteExtent(1920, 1080);
        assertTrue(SwapchainCreateArguments.loadingExtentDrift(surface, 1280, 1080, 1920, 1080));
        assertTrue(SwapchainCreateArguments.loadingExtentDrift(surface, 1920, 720, 1920, 1080));
    }

    @Test
    void aDrawableClampedUpToTheMinimumCanStillDrift() {
        SwapchainCreateArguments.Surface surface = surface(1920, 1080, 640, 480, 4096, 4096);
        // Drawable 320 wide is creatable only as 640, which still disagrees with 1920.
        assertTrue(SwapchainCreateArguments.loadingExtentDrift(surface, 320, 1080, 1920, 1080));
        // And when the swapchain already sits at that clamped size, no drift.
        SwapchainCreateArguments.Surface atMin = surface(640, 1080, 640, 480, 4096, 4096);
        assertFalse(SwapchainCreateArguments.loadingExtentDrift(atMin, 320, 1080, 640, 1080));
    }

    @Test
    void blitDestinationOffsetsAreAFreshArrayPerCall() {
        int[] first = VulkanSwapchain.presentBlitDestinationOffsets(1920, 1080);
        first[2] = 1;
        assertArrayEquals(new int[] {0, 0, 1920, 1080},
                VulkanSwapchain.presentBlitDestinationOffsets(1920, 1080));
        assertArrayEquals(new int[] {0, 0, 1, 1},
                VulkanSwapchain.presentBlitDestinationOffsets(1, 1));
    }

    @Test
    void aWidthOnlyFreshDifferenceDiffers() {
        assertTrue(VulkanSwapchain.loadingExtentDiffers(1280, 1080, 1920, 1080));
        assertFalse(VulkanSwapchain.loadingExtentDiffers(854, 480, 854, 480));
    }
}
