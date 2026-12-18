package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract test for the #1494 K9 draw census source ({@link DrawCounters#totalDraws()}).
 *
 * <p>The shape itself is the contract here: K9 (Discrim1494PresentProbe) reads
 * {@code totalDraws()} as "draws recorded inside a borrow pass", so every lane's
 * real draw emission seat must increment the counters. Before this wiring the
 * only increment site in the tree was one VulkanDynamicMesh path, so
 * {@code totalDraws()} stayed 0 through whole legs whose borrow passes were
 * full of Lane 2 / Lane 3 draws, and seat H' could never be judged. The census
 * assertions below pin the wiring at the emission seats; the delta assertions
 * execute the production counters directly (no device required).
 */
class DrawCountersTotalWiringContractTest {

    private static String read(String relative) throws IOException {
        Path p = Path.of("facet-vulkan/src/main/java/org/soutalab/facet/vulkan", relative);
        if (!Files.exists(p)) {
            p = Path.of("src/main/java/org/soutalab/facet/vulkan", relative);
        }
        return Files.readString(p);
    }

    @Test
    void totalDrawsSumsEveryForm() {
        long before = DrawCounters.totalDraws();
        DrawCounters.noteIndexed();
        DrawCounters.noteNonIndexed();
        DrawCounters.noteIndirect();
        assertEquals(before + 3L, DrawCounters.totalDraws());
    }

    @Test
    void lane2EmissionSeatsFeedTheTotal() throws IOException {
        String lane2 = read("Lane2ImmediateRecorder.java");
        assertTrue(lane2.contains("DrawCounters.noteIndexed()"),
                "Lane 2 indexed emission feeds totalDraws");
        assertTrue(lane2.contains("DrawCounters.noteNonIndexed()"),
                "Lane 2 non-indexed emission feeds totalDraws");
        assertTrue(lane2.contains("DrawCounters.noteIndirect()"),
                "Lane 2 indirect emission feeds totalDraws");
    }

    @Test
    void lane3EmissionSeatsFeedTheTotal() throws IOException {
        String sink = read("VulkanDirectGlSink.java");
        assertTrue(sink.contains("DrawCounters.noteIndexed()"),
                "Lane 3 indexed emission feeds totalDraws");
        assertTrue(sink.contains("DrawCounters.noteNonIndexed()"),
                "Lane 3 non-indexed emission feeds totalDraws");
    }
}
