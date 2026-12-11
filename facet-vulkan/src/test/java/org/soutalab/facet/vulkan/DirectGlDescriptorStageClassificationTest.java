package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.glcompat.backend.DirectGlRefusalCensus;
import org.soutalab.facet.glcompat.backend.DirectGlRefusalCensus.Reason;

/**
 * Pins the classification of failures out of the sink's per-draw descriptor stage
 * (R-279). fp2 rerun #12 ended with {@code descriptor_exhausted=3} in the refusal
 * census; the run's own log showed all three were
 * {@code IllegalStateException: frame uniform ring exhausted} - the frame ring's
 * snapshot write failing, with no descriptor allocation involved. The catch-all at
 * both submission seats (graphics draw, compute dispatch) had named every failure
 * of the stage DESCRIPTOR_EXHAUSTED. The stage now classifies by the failure's own
 * seat: the snapshot failures are typed exceptions with their own reasons, and
 * DESCRIPTOR_EXHAUSTED is left to the Vulkan descriptor allocations themselves.
 *
 * <p>Issue #451 conversion: the classifier and census are executed; the one remaining
 * source pin is the banned-identifier check that no catch-all names DESCRIPTOR_EXHAUSTED
 * directly at a submission seat, a shape contract per AGENTS.md.
 * <p>This is a contract test, not evidence about rendering: the real-run
 * acceptance is an fp2 rerun whose census reads ring failures under
 * {@code frame_ring_exhausted}, registered separately.
 */
class DirectGlDescriptorStageClassificationTest {

    @Test
    void aRingFailureIsCountedAsFrameRingExhausted() {
        assertEquals(Reason.FRAME_RING_EXHAUSTED,
                VulkanDirectGlSink.descriptorStageReason(new VulkanDirectGlSink.FrameRingExhaustedException()));
    }

    @Test
    void anOversizedUniformBlockIsCountedAsTargetIncompatible() {
        assertEquals(Reason.TARGET_INCOMPATIBLE,
                VulkanDirectGlSink.descriptorStageReason(new VulkanDirectGlSink.UniformRangeExceededException()));
    }

    @Test
    void aVulkanDescriptorAllocationFailureStaysDescriptorExhausted() {
        // check() surfaces a failed vkAllocateDescriptorSets / vkCreateDescriptorPool
        // as a plain IllegalStateException naming the call and the Vulkan result.
        assertEquals(Reason.DESCRIPTOR_EXHAUSTED, VulkanDirectGlSink.descriptorStageReason(
                new IllegalStateException("vkAllocateDescriptorSets(converter) failed with Vulkan result -3")));
        assertEquals(Reason.DESCRIPTOR_EXHAUSTED, VulkanDirectGlSink.descriptorStageReason(
                new IllegalStateException("create converter sampler pool failed with Vulkan result -3")));
    }

    @Test
    void anyOtherFailureOfTheStageStaysDescriptorExhausted() {
        assertEquals(Reason.DESCRIPTOR_EXHAUSTED,
                VulkanDirectGlSink.descriptorStageReason(new RuntimeException("boom")));
        assertEquals(Reason.DESCRIPTOR_EXHAUSTED,
                VulkanDirectGlSink.descriptorStageReason(new LinkageError("boom")));
    }

    @Test
    void theSnapshotFailuresKeepTheirMessagesAndType() {
        // The detail string is what the census log names the seat by; the range
        // message is pinned verbatim by DirectGlUniformRangeContractTest as well.
        assertEquals("frame uniform ring exhausted",
                new VulkanDirectGlSink.FrameRingExhaustedException().getMessage());
        assertEquals("uniform block exceeds maxUniformBufferRange",
                new VulkanDirectGlSink.UniformRangeExceededException().getMessage());
        assertTrue(new VulkanDirectGlSink.FrameRingExhaustedException() instanceof IllegalStateException);
        assertTrue(new VulkanDirectGlSink.UniformRangeExceededException() instanceof IllegalStateException);
    }

    @Test
    void theCensusSummaryCarriesTheRingKey() {
        assertEquals("frame_ring_exhausted", Reason.FRAME_RING_EXHAUSTED.key());
        assertTrue(DirectGlRefusalCensus.refusalSummary().contains("frame_ring_exhausted="),
                "the verification line names the ring bucket beside the other reasons");
    }

    @Test
    void classifiedFailuresLandInTheirOwnCensusBuckets() {
        long ringBefore = DirectGlRefusalCensus.count(Reason.FRAME_RING_EXHAUSTED);
        long rangeBefore = DirectGlRefusalCensus.count(Reason.TARGET_INCOMPATIBLE);
        long descriptorBefore = DirectGlRefusalCensus.count(Reason.DESCRIPTOR_EXHAUSTED);
        // The compute seat's exact call shape, executed: classify, then note.
        var ring = new VulkanDirectGlSink.FrameRingExhaustedException();
        DirectGlRefusalCensus.note(VulkanDirectGlSink.descriptorStageReason(ring), ring.toString());
        var range = new VulkanDirectGlSink.UniformRangeExceededException();
        DirectGlRefusalCensus.note(VulkanDirectGlSink.descriptorStageReason(range), range.toString());
        assertEquals(ringBefore + 1, DirectGlRefusalCensus.count(Reason.FRAME_RING_EXHAUSTED),
                "a ring failure counts under frame_ring_exhausted, not descriptor_exhausted");
        assertEquals(rangeBefore + 1, DirectGlRefusalCensus.count(Reason.TARGET_INCOMPATIBLE),
                "a range failure counts under target_incompatible, not descriptor_exhausted");
        assertEquals(descriptorBefore, DirectGlRefusalCensus.count(Reason.DESCRIPTOR_EXHAUSTED),
                "neither snapshot failure inflates the descriptor bucket");
    }

    @Test
    void noCatchAllNamesDescriptorExhaustedDirectly() throws IOException {
        String sink = Files.readString(findMain("VulkanDirectGlSink.java"));
        assertFalse(sink.contains("refuseDraw(DESCRIPTOR_EXHAUSTED, failure.toString())"),
                "no catch-all names a stage failure descriptor_exhausted directly");
        assertFalse(sink.contains("note(DESCRIPTOR_EXHAUSTED, failure.toString())"),
                "no catch-all names a stage failure descriptor_exhausted directly");
    }

    private static Path findMain(String name) throws IOException {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        for (int depth = 0; depth < 4 && dir != null; depth++) {
            Path candidate = dir.resolve("src/main/java/org/soutalab/facet/vulkan").resolve(name);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            candidate = dir.resolve("facet-vulkan/src/main/java/org/soutalab/facet/vulkan").resolve(name);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        throw new IOException("source not found from " + System.getProperty("user.dir") + ": " + name);
    }
}
