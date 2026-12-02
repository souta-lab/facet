package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract test for R-160: once a frame hits {@code SeatCloseReason.ABANDON},
 * subsequent window flushes within the same frame must be suppressed so
 * {@code Lane2ImmediateRecorder} cannot enter a per-window reset/begin recording burst.
 */
class AbandonedFrameFlushGuardContractTest {

    @Test
    void abandonedFrameSuppressesSubsequentWindowFlushesInSameFrame() throws Exception {
        String source = Files.readString(
                Path.of("src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java"),
                StandardCharsets.UTF_8);
        assertTrue(source.contains("long abandonedFrameId = Long.MIN_VALUE;"),
                "Lane2ImmediateRecorder must track abandonedFrameId");
        assertTrue(source.contains("if (this.abandonedFrameId == this.frame.frameId && this.frame.frameId != 0L) return;"),
                "flushImmediateWindow must short-circuit when the active frame was already abandoned");
        int firstSet = source.indexOf("this.abandonedFrameId = this.frame.frameId;");
        int secondSet = source.indexOf("this.abandonedFrameId = this.frame.frameId;", firstSet + 1);
        assertTrue(firstSet > 0 && secondSet > firstSet,
                "both SeatCloseReason.ABANDON exit paths must record abandonedFrameId");
    }
}
