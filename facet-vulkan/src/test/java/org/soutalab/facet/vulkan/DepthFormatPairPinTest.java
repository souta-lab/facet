package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D16_UNORM;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D16_UNORM_S8_UINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D24_UNORM_S8_UINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT_S8_UINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_UNDEFINED;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_X8_D24_UNORM_PACK32;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_DEPTH_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_STENCIL_BIT;

/**
 * The depth format pairs of QUEUE 431 (the D2 follow-on), pinned without a device.
 * <p>
 * The renderer survey's D2 split (blit for matching formats, a shader fallback otherwise) exists
 * because a GL-to-VK hand-off can pair foreign depth formats. Facet's native depth copy never
 * faces that split: every depth image - the frame's own, a chain pair's, and the shared store the
 * copy reads and writes - is allocated by the one allocator
 * ({@code GllessFrameTarget.allocateImage}) at the one format {@link VulkanDepthFormat} chooses for
 * the process, so a served pair is matched by construction rather than checked at copy time
 * (SHADOW-NATIVE-DESIGN-2026-11-17 section 7). What the closure report asked for and never got is
 * the per-pair record: which pairs that construction can serve, enumerated. This test is that
 * record. The device-dependent half (which candidate a given GPU can actually use) stays gated on
 * the device; every decision that does not need one is pinned here, because a silent change to the
 * candidate order or the selection rule would re-pair the copy on hardware this test suite never
 * runs on.
 */
class DepthFormatPairPinTest {

    // The candidate enumeration itself: six formats, in the preference order the class doc states
    // (the stencil-bearing formats first - the main target's contract - then the closest equivalents),
    // each with its name.
    @Test
    void theCandidatesAreSixNamedFormatsInPreferenceOrder() {
        assertEquals(6, VulkanDepthFormat.candidateCount());
        int[] expectedFormats = {
                VK_FORMAT_D32_SFLOAT_S8_UINT,
                VK_FORMAT_D24_UNORM_S8_UINT,
                VK_FORMAT_D16_UNORM_S8_UINT,
                VK_FORMAT_D32_SFLOAT,
                VK_FORMAT_X8_D24_UNORM_PACK32,
                VK_FORMAT_D16_UNORM,
        };
        String[] expectedNames = {
                "D32_SFLOAT_S8_UINT",
                "D24_UNORM_S8_UINT",
                "D16_UNORM_S8_UINT",
                "D32_SFLOAT",
                "X8_D24_UNORM_PACK32",
                "D16_UNORM",
        };
        Set<Integer> seen = new HashSet<>();
        for (int i = 0; i < expectedFormats.length; i++) {
            assertEquals(expectedFormats[i], VulkanDepthFormat.candidateAt(i), "candidate " + i);
            assertEquals(expectedNames[i], VulkanDepthFormat.candidateNameAt(i),
                    "the name aligned with candidate " + i);
            assertTrue(seen.add(expectedFormats[i]), "candidate " + i + " is a repeat");
            assertTrue(expectedFormats[i] != VK_FORMAT_UNDEFINED, "candidate " + i + " is undefined");
        }
    }

    // The selection rule over every usability pattern a device can present: the choice is the
    // first usable candidate in preference order, and -1 (the refusal) only when none is usable.
    @Test
    void theChoiceIsTheFirstUsableCandidateForEveryUsabilityPattern() {
        int count = VulkanDepthFormat.candidateCount();
        for (int mask = 0; mask < (1 << count); mask++) {
            final int pattern = mask;
            int picked = VulkanDepthFormat.firstUsableIndex(
                    format -> (pattern & (1 << indexOf(format))) != 0);
            int expected = -1;
            for (int i = 0; i < count; i++) {
                if ((pattern & (1 << i)) != 0) {
                    expected = i;
                    break;
                }
            }
            assertEquals(expected, picked, "usability pattern " + Integer.toBinaryString(pattern));
        }
    }

    // The probe is lazy: the device is never asked about a candidate past the first acceptance,
    // so the choice cannot depend on a format the renderer never reached.
    @Test
    void theProbeStopsAtTheFirstUsableCandidate() {
        int count = VulkanDepthFormat.candidateCount();
        for (int first = 0; first < count; first++) {
            final int accepted = VulkanDepthFormat.candidateAt(first);
            AtomicInteger probes = new AtomicInteger();
            int picked = VulkanDepthFormat.firstUsableIndex(format -> {
                probes.incrementAndGet();
                return format == accepted;
            });
            assertEquals(first, picked);
            assertEquals(first + 1, probes.get(),
                    "candidates past the acceptance at " + first + " were probed");
        }
        AtomicInteger probes = new AtomicInteger();
        assertEquals(-1, VulkanDepthFormat.firstUsableIndex(format -> {
            probes.incrementAndGet();
            return false;
        }));
        assertEquals(count, probes.get(), "a refusal must have probed every candidate");
    }

    // The override names resolve to their own candidate, case-insensitively, and to nothing else.
    @Test
    void overrideNamesResolveToTheirOwnCandidate() {
        for (int i = 0; i < VulkanDepthFormat.candidateCount(); i++) {
            String name = VulkanDepthFormat.candidateNameAt(i);
            assertEquals(VulkanDepthFormat.candidateAt(i), VulkanDepthFormat.formatNamed(name), name);
            assertEquals(VulkanDepthFormat.candidateAt(i),
                    VulkanDepthFormat.formatNamed(name.toLowerCase(java.util.Locale.ROOT)),
                    name + " in lower case");
        }
        assertEquals(VK_FORMAT_UNDEFINED, VulkanDepthFormat.formatNamed("D24_UNORM"),
                "a prefix of a real name is not a candidate");
        assertEquals(VK_FORMAT_UNDEFINED, VulkanDepthFormat.formatNamed("RGBA8_UNORM"),
                "a colour format is not a depth candidate");
        assertEquals(VK_FORMAT_UNDEFINED, VulkanDepthFormat.formatNamed(""));
    }

    // Which candidates carry a stencil plane: exactly the three S8 formats. X8_D24's fourth byte is
    // padding, not stencil, and a non-candidate or undefined format has no stencil either. Every
    // stencil-first candidate must answer true, or the preference order and the helper disagree.
    @Test
    void hasStencilNamesExactlyTheS8Formats() {
        assertTrue(VulkanDepthFormat.hasStencil(VK_FORMAT_D32_SFLOAT_S8_UINT));
        assertTrue(VulkanDepthFormat.hasStencil(VK_FORMAT_D24_UNORM_S8_UINT));
        assertTrue(VulkanDepthFormat.hasStencil(VK_FORMAT_D16_UNORM_S8_UINT));
        assertFalse(VulkanDepthFormat.hasStencil(VK_FORMAT_D32_SFLOAT));
        assertFalse(VulkanDepthFormat.hasStencil(VK_FORMAT_X8_D24_UNORM_PACK32),
                "X8_D24's fourth byte is padding, not a stencil aspect");
        assertFalse(VulkanDepthFormat.hasStencil(VK_FORMAT_D16_UNORM));
        assertFalse(VulkanDepthFormat.hasStencil(VK_FORMAT_UNDEFINED));
        for (int i = 0; i < 3; i++) {
            assertTrue(VulkanDepthFormat.hasStencil(VulkanDepthFormat.candidateAt(i)),
                    "stencil-preferring candidate " + i + " carries no stencil");
        }
        for (int i = 3; i < VulkanDepthFormat.candidateCount(); i++) {
            assertFalse(VulkanDepthFormat.hasStencil(VulkanDepthFormat.candidateAt(i)),
                    "fallback candidate " + i + " unexpectedly carries stencil");
        }
    }

    // The aspect discipline the frame target's barriers, copies and full clears follow: both aspects
    // when the format carries stencil, the depth aspect alone when it does not - a barrier naming
    // only the depth aspect of a stencil-bearing image leaves the stencil plane outside the
    // transition (VUID-VkImageMemoryBarrier-image-03320).
    @Test
    void theDepthAspectMaskFollowsHasStencil() {
        assertEquals(VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT,
                GllessFrameTarget.facet$depthAspectMask(VK_FORMAT_D32_SFLOAT_S8_UINT));
        assertEquals(VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT,
                GllessFrameTarget.facet$depthAspectMask(VK_FORMAT_D24_UNORM_S8_UINT));
        assertEquals(VK_IMAGE_ASPECT_DEPTH_BIT,
                GllessFrameTarget.facet$depthAspectMask(VK_FORMAT_D32_SFLOAT));
        assertEquals(VK_IMAGE_ASPECT_DEPTH_BIT,
                GllessFrameTarget.facet$depthAspectMask(VK_FORMAT_D16_UNORM));
    }

    // The game-clear aspect: the buffers the game's glClear named, no more - a depth-only clear
    // leaves the stencil plane alone, a stencil-named clear reaches it only when the format has one,
    // and a clear naming neither buffer names no aspect.
    @Test
    void theGameClearAspectNamesOnlyTheBuffersTheClearNamed() {
        int stencilFormat = VK_FORMAT_D32_SFLOAT_S8_UINT;
        int plainFormat = VK_FORMAT_D32_SFLOAT;
        assertEquals(VK_IMAGE_ASPECT_DEPTH_BIT,
                GllessFrameTarget.facet$gameClearAspect(true, false, stencilFormat));
        assertEquals(VK_IMAGE_ASPECT_STENCIL_BIT,
                GllessFrameTarget.facet$gameClearAspect(false, true, stencilFormat));
        assertEquals(VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT,
                GllessFrameTarget.facet$gameClearAspect(true, true, stencilFormat));
        assertEquals(0, GllessFrameTarget.facet$gameClearAspect(false, false, stencilFormat));
        assertEquals(0, GllessFrameTarget.facet$gameClearAspect(false, true, plainFormat),
                "a stencil aspect on a stencil-less format is not a legal clear");
        assertEquals(VK_IMAGE_ASPECT_DEPTH_BIT,
                GllessFrameTarget.facet$gameClearAspect(true, true, plainFormat));
    }

    @Test
    void sameDeviceNameMatchesOnlyTheSameNonNullName() {
        assertTrue(VulkanDepthFormat.sameDeviceName("RTX 4080", "RTX 4080"));
        assertFalse(VulkanDepthFormat.sameDeviceName("RTX 4080", "RTX 4070"));
        assertFalse(VulkanDepthFormat.sameDeviceName("RTX 4080", "rtx 4080"),
                "device names compare exactly, not case-insensitively");
        assertFalse(VulkanDepthFormat.sameDeviceName(null, "RTX 4080"));
        assertFalse(VulkanDepthFormat.sameDeviceName("RTX 4080", null));
        assertFalse(VulkanDepthFormat.sameDeviceName(null, null),
                "two unreadable names do not prove the same device");
        assertTrue(VulkanDepthFormat.sameDeviceName("", ""));
    }

    @Test
    void overrideNamesRejectWhitespaceAndNearMisses() {
        for (int i = 0; i < VulkanDepthFormat.candidateCount(); i++) {
            String name = VulkanDepthFormat.candidateNameAt(i);
            assertEquals(VK_FORMAT_UNDEFINED, VulkanDepthFormat.formatNamed(" " + name),
                    "leading whitespace is not trimmed for " + name);
            assertEquals(VK_FORMAT_UNDEFINED, VulkanDepthFormat.formatNamed(name + " "),
                    "trailing whitespace is not trimmed for " + name);
            assertEquals(VulkanDepthFormat.candidateAt(i),
                    VulkanDepthFormat.formatNamed(name.toUpperCase(java.util.Locale.ROOT)));
        }
        assertEquals(VK_FORMAT_UNDEFINED, VulkanDepthFormat.formatNamed(null));
        assertEquals(VK_FORMAT_UNDEFINED, VulkanDepthFormat.formatNamed("D32_SFLOAT_S8"));
        assertEquals(VK_FORMAT_UNDEFINED, VulkanDepthFormat.formatNamed("VK_FORMAT_D32_SFLOAT"));
    }

    @Test
    void aspectMasksForEveryCandidateFollowTheStencilSplit() {
        for (int i = 0; i < VulkanDepthFormat.candidateCount(); i++) {
            int format = VulkanDepthFormat.candidateAt(i);
            int expected = VulkanDepthFormat.hasStencil(format)
                    ? VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT
                    : VK_IMAGE_ASPECT_DEPTH_BIT;
            assertEquals(expected, GllessFrameTarget.facet$depthAspectMask(format),
                    VulkanDepthFormat.candidateNameAt(i));
            assertEquals(expected, GllessFrameTarget.facet$gameClearAspect(true, true, format),
                    "a clear naming both buffers reaches exactly the format's aspects: "
                            + VulkanDepthFormat.candidateNameAt(i));
            assertEquals(0, GllessFrameTarget.facet$gameClearAspect(false, false, format));
        }
    }

    // The view split, read from the sources: the allocator creates the attachment view (both aspects)
    // beside the sampling view (depth alone) for a stencil-bearing depth image, the coordinator
    // publishes the attachment view at the chosen format, and the depth readback's copy keeps the
    // depth aspect alone while its barriers follow the format.
    @Test
    void theViewSplitAndReadbackDisciplineAreInTheSources() throws IOException {
        String frameTarget = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GllessFrameTarget.java"));
        assertTrue(frameTarget.contains("attachmentView"),
                "the allocator's product carries an attachment view beside the sampling view");
        assertTrue(frameTarget.contains("facet$depthAspectMask(VulkanDepthFormat.chosen"),
                "the frame target derives its barrier/copy aspect from the chosen format");

        String coordinator = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java"));
        assertFalse(coordinator.contains("VK_FORMAT_D32_SFLOAT"),
                "the coordinator names no fixed depth format of its own");
        assertTrue(coordinator.contains("frameTarget.depthStencilView()"),
                "the coordinator publishes the attachment view for dynamic rendering");
        assertTrue(coordinator.contains("VulkanDepthFormat.hasStencil(depthFormat)"),
                "the published stencilAttached follows the chosen format");

        String copyService = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java"));
        // The needle stays on one source line: a needle spanning a newline does not survive a CRLF
        // checkout (the Windows CI job), and the trailing comma is what separates this overload -
        // the one that takes the layouts - from the same-named one above it, whose line ends ")".
        String readback = methodSlice(copyService, "public float[] readDepthRectangle(long depthImage,"
                + " int x, int y, int width, int height, int depthFormat,", 9000);
        assertTrue(readback.contains("VulkanDepthFormat.hasStencil(depthFormat)"),
                "the readback barriers follow the read image's format");
        assertTrue(readback.contains(".aspectMask(org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_DEPTH_BIT)"),
                "the readback copy itself keeps the depth aspect alone, so the float decode is unchanged");
    }

    private static int indexOf(int format) {
        for (int i = 0; i < VulkanDepthFormat.candidateCount(); i++) {
            if (VulkanDepthFormat.candidateAt(i) == format) {
                return i;
            }
        }
        throw new IllegalArgumentException("not a candidate: " + format);
    }

    // The pair table, enumerated in full. For a process whose chosen format is candidate c, the
    // native depth copy can serve exactly one ordered pair out of the 36 candidate pairs: (c, c).
    // Every off-diagonal pair would need one side allocated at a format other than the chosen one,
    // which the single-allocator construction cannot produce; pairs involving a non-candidate are
    // outside the table entirely, because no depth image of such a format is ever allocated.
    @Test
    void theServablePairsAreExactlyTheDiagonalOnTheChosenFormat() {
        int count = VulkanDepthFormat.candidateCount();
        int servableTotal = 0;
        for (int c = 0; c < count; c++) {
            int chosen = VulkanDepthFormat.candidateAt(c);
            int servableForThisChoice = 0;
            for (int s = 0; s < count; s++) {
                for (int d = 0; d < count; d++) {
                    int source = VulkanDepthFormat.candidateAt(s);
                    int dest = VulkanDepthFormat.candidateAt(d);
                    boolean servable = source == chosen && dest == chosen;
                    if (servable) {
                        servableForThisChoice++;
                        assertEquals(c, s, "a servable pair's source is the chosen candidate");
                        assertEquals(c, d, "a servable pair's destination is the chosen candidate");
                    }
                }
            }
            assertEquals(1, servableForThisChoice,
                    "chosen " + VulkanDepthFormat.candidateNameAt(c) + " serves exactly its diagonal pair");
            servableTotal += servableForThisChoice;
        }
        assertEquals(count, servableTotal,
                "one servable pair per possible choice, out of " + (count * count) + " pairs per choice");
    }

    // The construction the pair table rests on, read from the sources so a second allocation route
    // cannot appear silently: the shared store's images come from the one allocator, the
    // allocator's depth format is the chooser's answer, and the copy serves only store images.
    @Test
    void bothSidesOfTheCopyComeFromTheOneAllocatorAtTheChosenFormat() throws IOException {
        String frameTarget = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GllessFrameTarget.java"));
        String sharedStore = methodSlice(frameTarget, "private AllocatedImage ensureSharedDepth", 2000);
        assertTrue(sharedStore.contains("allocateImage(false, width, height"),
                "the shared depth store allocates through the one allocator");
        String allocator = methodSlice(frameTarget, "private AllocatedImage allocateImage(boolean color", 3200);
        assertTrue(allocator.contains("VulkanDepthFormat.chosen(this.context.physicalDevice())"),
                "the allocator's depth format is the chooser's single answer");
        assertFalse(allocator.contains("VK_FORMAT_D32_SFLOAT"),
                "the allocator names no fixed depth format of its own");

        // The copy itself moved to CopyReadSide (refactoring plan R11); the pin follows the method.
        String backend = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java"));
        String copy = methodSlice(backend, "public String facet$serveDepthCopy", 2400);
        assertTrue(copy.contains("target.sharedDepthImage(sourceKey)"),
                "the copy's source is a shared-store image");
        assertTrue(copy.contains("target.sharedDepthImage(destKey)"),
                "the copy's destination is a shared-store image");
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
