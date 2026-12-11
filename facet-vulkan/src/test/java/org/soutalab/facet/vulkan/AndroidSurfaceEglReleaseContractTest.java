package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.KHRSurface.VK_ERROR_NATIVE_WINDOW_IN_USE_KHR;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;

/**
 * Contract for the Android surface's EGL release (measured on device, 2026-12-03 12:07 run: the
 * BH-19 probe and all 166 swapchain attempts answered VK_ERROR_NATIVE_WINDOW_IN_USE_KHR, because
 * SDL created an EGLSurface on the ANativeWindow when the loader's SDL_WINDOW_OPENGL window was
 * created - SDL_androidwindow.c names that combination incompatible with
 * vkCreateAndroidSurfaceKHR). The decision is pinned as a pure function; the wiring that feeds
 * it - the property read, the release through SDL's own EGL entry points, the instrument line -
 * is pinned by source shape, the same discipline as {@link PortabilityWiringTest}, because the
 * mechanism lives inside device-bound methods.
 * <p>
 * The decision takes no release history: the 2026-12-03 12:51 run lost the surface in-world,
 * recreated it once, and then met the in-use result again on all 123 further attempts with
 * eglRelease=not-needed, because the first decision latched after the startup release succeeded
 * while SDL had re-attached an EGL surface across the recreation cycle (the property reported
 * the same handle, 0x718c7f7100, for the destroyed surface and for the new holder, so no
 * handle-keyed memory can tell them apart either).
 */
class AndroidSurfaceEglReleaseContractTest {

    private static final String SWAPCHAIN =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java";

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
    void releaseAppliesOnlyToTheInUseResultWithALiveEglSurface() {
        assertTrue(VulkanSwapchain.androidEglReleaseApplies(VK_ERROR_NATIVE_WINDOW_IN_USE_KHR, 0x1234L),
                "the in-use result with an EGL surface present is the one shape the release answers");
        assertFalse(VulkanSwapchain.androidEglReleaseApplies(VK_SUCCESS, 0x1234L),
                "a created surface needs no release");
        assertFalse(VulkanSwapchain.androidEglReleaseApplies(-1000000000, 0x1234L),
                "an unrelated failure (VK_ERROR_INITIALIZATION_FAILED) must not destroy the EGL surface");
        assertFalse(VulkanSwapchain.androidEglReleaseApplies(VK_ERROR_NATIVE_WINDOW_IN_USE_KHR, 0L),
                "with no EGL surface there is nothing to release - the holder is someone else");
    }

    @Test
    void releaseDecisionIsExactAcrossResultsAndHandles() {
        int[] results = {VK_SUCCESS, VK_ERROR_NATIVE_WINDOW_IN_USE_KHR, -1, -2, -3, -4, -5,
                -1000000000, -1000001004, Integer.MIN_VALUE, Integer.MAX_VALUE};
        long[] handles = {0L, 1L, -1L, 0x718c7f7100L, Long.MAX_VALUE};
        for (int result : results) {
            for (long handle : handles) {
                boolean expected = result == VK_ERROR_NATIVE_WINDOW_IN_USE_KHR && handle != 0L;
                assertTrue(VulkanSwapchain.androidEglReleaseApplies(result, handle) == expected,
                        "result " + result + " handle " + handle);
            }
        }
        // Repeated consultation answers identically: no latch, no history, in any order.
        for (int i = 0; i < 3; i++) {
            assertTrue(VulkanSwapchain.androidEglReleaseApplies(
                    VK_ERROR_NATIVE_WINDOW_IN_USE_KHR, 0x1234L));
            assertFalse(VulkanSwapchain.androidEglReleaseApplies(VK_SUCCESS, 0x1234L));
            assertTrue(VulkanSwapchain.androidEglReleaseApplies(
                    VK_ERROR_NATIVE_WINDOW_IN_USE_KHR, 0x1234L),
                    "a later in-use attempt releases again - SDL may have re-attached");
        }
    }

    @Test
    void releaseDecisionCarriesNoLatch() throws IOException {
        // The 2026-12-03 12:51 regression: a process-global "already destroyed" latch made the
        // release one-shot, so the surface-lost recreation looped on the in-use result forever.
        // The decision is a function of the current attempt only; the latch must not come back.
        String source = read(SWAPCHAIN);
        assertFalse(source.contains("androidEglSurfaceDestroyed"),
                "no already-destroyed latch may gate the release - SDL re-attaches its EGL surface "
                        + "across a surface recreation cycle, under a handle the property cannot "
                        + "distinguish from the stale one");
    }

    @Test
    void androidBranchReadsSdlEglSurfaceAndReleasesBeforeRetrying() throws IOException {
        String source = read(SWAPCHAIN);
        assertTrue(source.contains("\"SDL.window.android.surface\""),
                "the Android branch must read SDL's own EGLSurface handle from the window properties");
        assertTrue(source.contains("androidEglReleaseApplies(firstResult, sdlEglSurface)"),
                "the creation must consult the pinned release decision with the first attempt's result");
        int firstCreation = source.indexOf("int firstResult = KHRAndroidSurface.vkCreateAndroidSurfaceKHR");
        int release = source.indexOf("release = releaseSdlEglSurface(sdlEglSurface);");
        assertTrue(firstCreation >= 0 && release > firstCreation,
                "the release answers the first creation's result - it is not run speculatively before it");
        assertTrue(source.contains("SDL_EGL_GetProcAddress(\"eglDestroySurface\")"),
                "the destroy must go through the EGL entry points SDL itself loaded");
        assertTrue(source.contains("SDL_EGL_GetProcAddress(\"eglMakeCurrent\")"),
                "the surface must be unbound before the destroy, or the deletion only pends");
    }

    @Test
    void androidAttemptIsInstrumented() throws IOException {
        String source = read(SWAPCHAIN);
        assertTrue(source.contains("FACET_SURFACE_ANDROID nativeWindow="),
                "every Android surface attempt must leave the FACET_SURFACE_ANDROID line");
        assertTrue(source.contains("\" firstResult=\" + firstResult + \" eglRelease=\" + release + \" retryResult=\" + retry"),
                "the line must carry the first result, the release summary and the retry result verbatim, "
                        + "so a still-in-use window after a successful release names a different holder");
    }
}
