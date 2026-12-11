package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for the swapchain's pre-transform decision (measured on device, Xiaomi 11T / Mali-G77,
 * 2026-12-03 12:32 run: the surface offered {@code currentExtent} 2200x1026 with
 * {@code currentTransform} ROTATE_90, the create-info declared that same ROTATE_90 as its
 * pre-transform, and the frame - rendered unrotated into the landscape extent - presented rotated
 * 90 degrees, while the launcher's own overlay, which is not presented through this swapchain,
 * stood upright). The decision is pinned as the pure function {@link SwapchainCreateArguments}
 * already hosts for the rest of the creation arguments; the wiring that feeds it - the capability
 * reads, the Android answer, the create-info's use of the decision, the offer line's new fields -
 * is pinned by source shape, the same discipline as {@link AndroidSurfaceEglReleaseContractTest},
 * because the mechanism lives inside device-bound methods.
 */
class AndroidPreTransformContractTest {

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

    /** A surface in the device run's shape: a pinned landscape extent and one BGRA format on offer. */
    private static SwapchainCreateArguments.Surface surface(boolean android, int supportedTransforms,
            int currentTransform) {
        SwapchainCreateArguments.Surface surface = new SwapchainCreateArguments.Surface();
        surface.minImageCount = 2;
        surface.maxImageCount = 0;
        surface.supportedUsage = SwapchainCreateArguments.USAGE_COLOR_ATTACHMENT
                | SwapchainCreateArguments.USAGE_TRANSFER_DST
                | SwapchainCreateArguments.USAGE_TRANSFER_SRC
                | SwapchainCreateArguments.USAGE_SAMPLED;
        surface.supportedCompositeAlpha = SwapchainCreateArguments.ALPHA_OPAQUE;
        surface.currentExtentWidth = 2200;
        surface.currentExtentHeight = 1026;
        surface.supportedTransforms = supportedTransforms;
        surface.currentTransform = currentTransform;
        surface.androidSurface = android;
        surface.formats = new int[] {SwapchainCreateArguments.FORMAT_B8G8R8A8_UNORM, 0};
        return surface;
    }

    /** The production call shape: direct present (transfer-only off), frame format preferred. */
    private static SwapchainCreateArguments.Result select(SwapchainCreateArguments.Surface surface) {
        return SwapchainCreateArguments.select(surface, 2200, 1026, 3, false, true);
    }

    @Test
    void androidSurfaceOfferingIdentityDeclaresIdentity() {
        // The device run's shape, with the offer every Android compositor in play makes: IDENTITY is
        // among the supported transforms, so the rotation is the compositor's to apply.
        SwapchainCreateArguments.Result result = select(surface(true,
                SwapchainCreateArguments.TRANSFORM_IDENTITY
                        | SwapchainCreateArguments.TRANSFORM_ROTATE_90
                        | SwapchainCreateArguments.TRANSFORM_ROTATE_180
                        | SwapchainCreateArguments.TRANSFORM_ROTATE_270,
                SwapchainCreateArguments.TRANSFORM_ROTATE_90));
        assertNull(result.refusal, result.describe());
        assertEquals(SwapchainCreateArguments.TRANSFORM_IDENTITY, result.preTransform,
                "an Android surface offering IDENTITY must be declared IDENTITY, so the compositor "
                        + "applies the ROTATE_90 the surface reports and the unrotated frame stands upright");
        assertTrue(result.describe().contains("preTransform=IDENTITY"),
                "the reconciliation must name the chosen pre-transform: " + result.describe());
    }

    @Test
    void androidSurfaceWithoutIdentityFallsBackToCurrentTransformAndSaysSo() {
        SwapchainCreateArguments.Result result = select(surface(true,
                SwapchainCreateArguments.TRANSFORM_ROTATE_90,
                SwapchainCreateArguments.TRANSFORM_ROTATE_90));
        assertNull(result.refusal, result.describe());
        assertEquals(SwapchainCreateArguments.TRANSFORM_ROTATE_90, result.preTransform,
                "with IDENTITY not offered, the only remaining declaration is the current transform");
        assertTrue(result.transformNote.contains("IDENTITY is not offered"),
                "the fallback must be named as a fallback, not read as a fix: " + result.transformNote);
    }

    @Test
    void androidSurfaceAlreadyIdentityDeclaresIdentity() {
        SwapchainCreateArguments.Result result = select(surface(true,
                SwapchainCreateArguments.TRANSFORM_IDENTITY
                        | SwapchainCreateArguments.TRANSFORM_ROTATE_90,
                SwapchainCreateArguments.TRANSFORM_IDENTITY));
        assertNull(result.refusal, result.describe());
        assertEquals(SwapchainCreateArguments.TRANSFORM_IDENTITY, result.preTransform);
    }

    @Test
    void desktopSurfaceKeepsDeclaringCurrentTransform() {
        // The desktop rule is the historical one, verbatim - even in the (unmeasured) shape where a
        // desktop surface reports a rotated current transform with IDENTITY also on offer.
        SwapchainCreateArguments.Result rotated = select(surface(false,
                SwapchainCreateArguments.TRANSFORM_IDENTITY
                        | SwapchainCreateArguments.TRANSFORM_ROTATE_90,
                SwapchainCreateArguments.TRANSFORM_ROTATE_90));
        assertNull(rotated.refusal, rotated.describe());
        assertEquals(SwapchainCreateArguments.TRANSFORM_ROTATE_90, rotated.preTransform,
                "the desktop path must not adopt the Android rule");
        SwapchainCreateArguments.Result identity = select(surface(false,
                SwapchainCreateArguments.TRANSFORM_IDENTITY,
                SwapchainCreateArguments.TRANSFORM_IDENTITY));
        assertNull(identity.refusal, identity.describe());
        assertEquals(SwapchainCreateArguments.TRANSFORM_IDENTITY, identity.preTransform);
    }

    @Test
    void everyTransformCombinationFollowsThePlatformRule() {
        int[] transforms = {
                SwapchainCreateArguments.TRANSFORM_IDENTITY,
                SwapchainCreateArguments.TRANSFORM_ROTATE_90,
                SwapchainCreateArguments.TRANSFORM_ROTATE_180,
                SwapchainCreateArguments.TRANSFORM_ROTATE_270,
                SwapchainCreateArguments.TRANSFORM_HORIZONTAL_MIRROR,
                SwapchainCreateArguments.TRANSFORM_HORIZONTAL_MIRROR_ROTATE_90,
                SwapchainCreateArguments.TRANSFORM_HORIZONTAL_MIRROR_ROTATE_180,
                SwapchainCreateArguments.TRANSFORM_HORIZONTAL_MIRROR_ROTATE_270,
                SwapchainCreateArguments.TRANSFORM_INHERIT,
        };
        for (int current : transforms) {
            for (boolean android : new boolean[] {false, true}) {
                // Identity offered alongside the current transform.
                SwapchainCreateArguments.Result offered = select(surface(android,
                        SwapchainCreateArguments.TRANSFORM_IDENTITY | current, current));
                assertNull(offered.refusal, offered.describe());
                assertEquals(android ? SwapchainCreateArguments.TRANSFORM_IDENTITY : current,
                        offered.preTransform,
                        "android=" + android + " current=0x" + Integer.toHexString(current));
                // Identity not offered: both platforms declare the current transform.
                if (current != SwapchainCreateArguments.TRANSFORM_IDENTITY) {
                    SwapchainCreateArguments.Result notOffered = select(surface(android, current, current));
                    assertNull(notOffered.refusal, notOffered.describe());
                    assertEquals(current, notOffered.preTransform,
                            "no IDENTITY on offer, android=" + android
                                    + " current=0x" + Integer.toHexString(current));
                    assertTrue(notOffered.transformNote.contains(
                                    android ? "IDENTITY is not offered" : "desktop path"),
                            notOffered.transformNote);
                }
            }
        }
    }

    @Test
    void theDecisionIsPureAcrossRepeatedSelections() {
        SwapchainCreateArguments.Surface surface = surface(true,
                SwapchainCreateArguments.TRANSFORM_IDENTITY
                        | SwapchainCreateArguments.TRANSFORM_ROTATE_270,
                SwapchainCreateArguments.TRANSFORM_ROTATE_270);
        SwapchainCreateArguments.Result first = select(surface);
        SwapchainCreateArguments.Result second = select(surface);
        assertEquals(first.preTransform, second.preTransform);
        assertEquals(first.transformNote, second.transformNote);
        assertTrue(first.transformNote.contains("ROTATE_270"), first.transformNote);
        assertEquals(SwapchainCreateArguments.TRANSFORM_ROTATE_270, surface.currentTransform,
                "selection must not mutate the surface offer it read");
    }

    @Test
    void creationConsumesTheDecisionAndTheOfferLineCarriesBothNumbers() throws IOException {
        String source = read(SWAPCHAIN);
        assertTrue(source.contains(".preTransform(choice.preTransform)"),
                "the create-info must declare the pure function's decision");
        assertFalse(source.contains(".preTransform(capabilities.currentTransform())"),
                "the raw capability must not reach the create-info directly again - that was the defect");
        assertTrue(source.contains("surfaceOfferValues.supportedTransforms = capabilities.supportedTransforms();"),
                "the decision must be fed the surface's offered transforms");
        assertTrue(source.contains("surfaceOfferValues.currentTransform = capabilities.currentTransform();"),
                "the decision must be fed the surface's current transform");
        assertTrue(source.contains("surfaceOfferValues.androidSurface = VulkanContext.androidRuntime();"),
                "the Android answer must be the runtime detection instance creation used, so a swapchain "
                        + "rebuilt on a reused surface keeps the Android rule");
        assertTrue(source.contains("\" supportedTransforms=0x\""),
                "the surface-offer line must print the offered transforms beside the current one");
        assertTrue(source.contains("\" preTransform=0x\""),
                "the surface-offer line must print the chosen pre-transform, so one device log settles "
                        + "the offer, the current transform and the declaration together");
    }
}
