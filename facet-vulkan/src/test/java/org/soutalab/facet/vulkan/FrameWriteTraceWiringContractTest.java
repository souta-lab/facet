package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The frame-write trace wiring contract (q-facet-v040-0421, stage 3 of the
 * VUID-vkCmdDraw-None-09600 hunt): every {@code vkUpdateDescriptorSets} call site in the
 * vulkan module passes its writes through {@link VulkanDescriptorWrites#noteFrameImage}
 * first, and the frame target registers the frame images' views where their identity is
 * decided: at creation for the owned image and at borrow confirmation for swapchain images
 * (stage 5, q-facet-v040-0428 - stage 4 proved the publish-time seat blind in LEG667).
 * <p>
 * The bounded descWriteCensus sample erased the writer twice (LEG661, LEG665): the
 * violation survived while no censused write touched the frame image. This trace is the
 * discriminating instrument for the remaining hypothesis - a descriptor set cached from
 * frame 0 - so its coverage must be total, not sampled: a single unwired call site is
 * exactly the hole the writer hid in twice. Source-shape pins in the neighbouring
 * contract tests' style: they prove the wiring, not a frame; the validation leg is the
 * measurement.
 */
class FrameWriteTraceWiringContractTest {

    @Test
    void everyDescriptorUpdateCallSiteIsFrameTraceWired() throws IOException {
        Path mainRoot = findRepoFile("facet-vulkan/src/main/java/org/soutalab/facet/vulkan");
        int sites = 0;
        try (Stream<Path> walk = Files.walk(mainRoot)) {
            for (Path file : walk.filter(p -> p.toString().endsWith(".java")).toList()) {
                if (file.getFileName().toString().equals("VulkanDescriptorWrites.java")) {
                    continue;
                }
                String source = Files.readString(file);
                int updates = countCallSites(source);
                if (updates == 0) {
                    continue;
                }
                sites += updates;
                int traces = countOccurrences(source, "VulkanDescriptorWrites.noteFrameImage(");
                assertEquals(updates, traces,
                        file.getFileName() + ": every vkUpdateDescriptorSets call must be preceded"
                                + " by a frame-write trace of the same buffer");
            }
        }
        assertTrue(sites >= 30, "the trace covers the known descriptor update call sites, found " + sites);
    }

    @Test
    void theFrameTargetRegistersTheOwnedImageAtCreation() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GllessFrameTarget.java"));
        int create = source.indexOf("public static GllessFrameTarget create(");
        assertTrue(create >= 0, "the frame target creation is present");
        int register = source.indexOf(
                "VulkanDescriptorWrites.noteFrameImageIdentity(color.image, color.view)", create);
        assertTrue(register > create,
                "creating the frame target registers its owned colour image/view for the trace");
    }

    @Test
    void theFrameTargetRegistersEachBorrowedImageAtBorrowConfirmation() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GllessFrameTarget.java"));
        int borrow = source.indexOf("public boolean borrowNextPresentImage(");
        assertTrue(borrow >= 0, "the borrow entry point is present");
        int register = source.indexOf(
                "VulkanDescriptorWrites.noteFrameImageIdentity(borrowed.image(), borrowed.view())", borrow);
        assertTrue(register > borrow,
                "a confirmed borrow registers the borrowed swapchain image/view for the trace");
    }

    @Test
    void thePublishPathNoLongerRegistersFrameIdentity() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java"));
        assertTrue(!source.contains("noteFrameImageIdentity"),
                "stage 5 moved registration off the publish path (stage 4 proved it blind in LEG667)");
    }

    @Test
    void theRegistryKeepsEveryRegisteredFrameImage() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorWrites.java"));
        assertTrue(source.contains("FRAME_IMAGES.put(view, image)"),
                "registration accumulates identities keyed by view, so a swapchain generation's"
                        + " alternating images stay registered together");
        assertTrue(source.contains("FRAME_IMAGES.get(info.imageView())"),
                "the trace matches a write's view against the accumulated identities");
    }

    @Test
    void theFrameTracePrintsOutsideTheCensusSampleCap() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorWrites.java"));
        int method = source.indexOf("public static void noteFrameImage(VkWriteDescriptorSet.Buffer");
        assertTrue(method >= 0, "the frame-write trace entry point is present");
        int methodEnd = source.indexOf("\n    /**", method);
        String body = source.substring(method, methodEnd > method ? methodEnd : source.length());
        assertTrue(body.contains("FACET_DESC_FRAME_WRITE"), "the trace prints its own tag");
        assertTrue(!body.contains("printed >=") && !body.contains("framePrinted >="),
                "the frame trace must not hide behind a sample cap - that is the failure it exists to fix");
    }

    /** Counts non-comment {@code vkUpdateDescriptorSets(} call sites in one source file. */
    private static int countCallSites(String source) {
        int count = 0;
        for (String line : source.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("//") || trimmed.startsWith("*")) {
                continue;
            }
            count += countOccurrences(line, "vkUpdateDescriptorSets(");
        }
        return count;
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        for (int i = text.indexOf(needle); i >= 0; i = text.indexOf(needle, i + needle.length())) {
            count++;
        }
        return count;
    }

    private static Path findRepoFile(String relative) {
        Path dir = Paths.get("").toAbsolutePath();
        for (int i = 0; i < 8 && dir != null; i++) {
            Path candidate = dir.resolve(relative);
            if (Files.exists(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("repo file not found from the test working directory: " + relative);
    }
}
