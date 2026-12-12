package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The deferred model-run flush and the command state it draws under (slice
 * {@code v040/model-list-recorder-fix}).
 *
 * <p>The defect family: a model run is accounted as drawn when its group is queued
 * ({@code ModelReplay.facet$drawModelRun} sets the group's viewport, scissor and zero depth bias,
 * then holds the run back for merging), but the indirect draw itself is deferred to
 * {@code facet$flushPendingModelRun}, and a batch segment flushed in between re-issues its donor's
 * viewport, scissor and depth bias ({@code BatchDrawSink.bindState}). {@code VulkanModelInstances.draw}
 * issues none of those, so the run rasterized under whatever the segment left behind - the BH-09 shape
 * (state read at the wrong time) one stage later, in the presentation of the run rather than in its
 * recording. The 2026-11-29 entity/TE legs measured the accounting blind spot that hid this class:
 * {@code appended == modelDraws} with every discard counter at zero while most model parts were missing
 * from the frame, and the flush's own tally ({@code modelRunsDrawn}/{@code modelRunsMerged}) was never
 * printed, and its silent drop branch counted nothing.
 *
 * <p>The fix, pinned here: the pending run carries its first group's viewport/scissor as values, the
 * flush re-issues them (through the same rectangle arithmetic the group path uses) and re-zeroes the
 * depth bias immediately before the draw, the flush's drop branch counts into {@code modelRunDropped},
 * and the verification summary prints the run tally beside the drop counter.
 *
 * <p>Execution tests drive the shared rectangle arithmetic directly, including its
 * allocation-free into-form; the flush/install wiring seats are device-bound, so those
 * remain structural source pins per AGENTS.md.
 */
class ModelRunFlushStateContractTest {

    private static final String VULKAN =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";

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
        return direct;
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        int at = 0;
        while ((at = text.indexOf(needle, at)) >= 0) {
            count++;
            at += needle.length();
        }
        return count;
    }

    // --- The shared rectangle arithmetic, asserted without a device. ---

    @Test
    void fullViewportWithoutClipIsItsOwnScissor() {
        assertArrayEquals(new int[] {0, 0, 1280, 720, 0, 0, 1280, 720},
                Lane2ImmediateRecorder.facet$viewportScissorRect(
                        new int[] {0, 0, 1280, 720}, null, false, 1280, 720));
    }

    @Test
    void oversizeGuiViewportIsClippedToTheDrawable() {
        // The GUI stage really does ask for 1281 columns on a 1280 target.
        assertArrayEquals(new int[] {0, 0, 1280, 720, 0, 0, 1280, 720},
                Lane2ImmediateRecorder.facet$viewportScissorRect(
                        new int[] {0, 0, 1281, 720}, null, false, 1280, 720));
    }

    @Test
    void partiallyOffDrawableViewportKeepsOnlyTheIntersection() {
        assertArrayEquals(new int[] {0, 0, 90, 80, 0, 0, 90, 80},
                Lane2ImmediateRecorder.facet$viewportScissorRect(
                        new int[] {-10, -20, 100, 100}, null, false, 1280, 720));
    }

    @Test
    void fullyOffDrawableViewportIsAZeroExtentAtItsOrigin() {
        int[] rect = Lane2ImmediateRecorder.facet$viewportScissorRect(
                new int[] {2000, 0, 100, 100}, null, false, 1280, 720);
        assertEquals(0, rect[2]);
        assertEquals(0, rect[3]);
        assertEquals(0, rect[6]);
        assertEquals(0, rect[7]);
    }

    @Test
    void capturedClipIntersectsWithoutAYFlip() {
        // The measured BH-09 probe case: a GL box (0,276,639,84) on a 1280x720 target applies as rows
        // 276..359 of the shared image, unchanged - the flipped conversion applied 0,360 and the quad
        // vanished.
        assertArrayEquals(new int[] {0, 0, 1280, 720, 0, 276, 639, 84},
                Lane2ImmediateRecorder.facet$viewportScissorRect(
                        new int[] {0, 0, 1280, 720}, new int[] {0, 276, 639, 84}, true, 1280, 720));
    }

    @Test
    void clipIsIntersectedWithTheViewportNotJustClampedToTheDrawable() {
        assertArrayEquals(new int[] {100, 100, 200, 200, 100, 100, 50, 200},
                Lane2ImmediateRecorder.facet$viewportScissorRect(
                        new int[] {100, 100, 200, 200}, new int[] {0, 0, 150, 400}, true, 1280, 720));
    }

    @Test
    void disjointClipIsAZeroExtentScissor() {
        int[] rect = Lane2ImmediateRecorder.facet$viewportScissorRect(
                new int[] {0, 0, 100, 100}, new int[] {500, 500, 10, 10}, true, 1280, 720);
        assertEquals(0, rect[6]);
        assertEquals(0, rect[7]);
    }

    @Test
    void disabledClipLeavesTheScissorOnTheViewport() {
        assertArrayEquals(new int[] {10, 20, 300, 200, 10, 20, 300, 200},
                Lane2ImmediateRecorder.facet$viewportScissorRect(
                        new int[] {10, 20, 300, 200}, new int[] {0, 0, 5, 5}, false, 1280, 720));
    }

    @Test
    void shadowSizedViewportOnItsOwnAreaIsUnchanged() {
        assertArrayEquals(new int[] {0, 0, 2048, 2048, 0, 0, 2048, 2048},
                Lane2ImmediateRecorder.facet$viewportScissorRect(
                        new int[] {0, 0, 2048, 2048}, null, false, 2048, 2048));
    }

    // --- The wiring: the flush re-issues the run's own state and counts its drops. ---

    @Test
    void flushReissuesThePendingRunsOwnState() throws IOException {
        String recorder = read(VULKAN + "Lane2ImmediateRecorder.java");
        assertTrue(recorder.contains(
                "facet$viewportScissorRect(this.pendingModelViewportValues"), 
                "the deferred flush must recompute the pending run's rectangle from its captured values");
        // Issued from exactly two seats: the group path and the deferred model-run flush.
        assertEquals(2, occurrences(recorder, "facet$issueViewportScissor(rect);"));
        // And the depth bias drawModelRun zeroed at queue time is re-zeroed at the flush, after any
        // intervening batch segment re-issued its donor's bias.
        int flushAt = recorder.indexOf("void facet$flushPendingModelRun()");
        int drawAt = recorder.indexOf("this.modelInstances.draw(", flushAt);
        int biasAt = recorder.indexOf("vkCmdSetDepthBias(this.frame.commandBuffer, 0.0F, 0.0F, 0.0F);", flushAt);
        assertTrue(flushAt >= 0 && biasAt > flushAt && biasAt < drawAt,
                "the flush must re-zero the depth bias before the draw");
    }

    @Test
    void installCapturesTheRunsViewportAndScissor() throws IOException {
        String replay = read(VULKAN + "ModelReplay.java");
        assertTrue(replay.contains("b.pendingModelViewportValues = group.viewportValues;"));
        assertTrue(replay.contains("b.pendingModelScissorBox = group.scissorBox;"));
        assertTrue(replay.contains("b.pendingModelScissorEnabled = group.scissorEnabled;"));
    }

    @Test
    void flushDropIsCountedAndTheRunTallyIsPrinted() throws IOException {
        String recorder = read(VULKAN + "Lane2ImmediateRecorder.java");
        int flushAt = recorder.indexOf("void facet$flushPendingModelRun()");
        int dropAt = recorder.indexOf("this.modelRunDropped++;", flushAt);
        int drawAt = recorder.indexOf("this.modelInstances.draw(", flushAt);
        assertTrue(flushAt >= 0 && dropAt > flushAt && dropAt < drawAt,
                "a run lost at the deferred flush must be counted before the draw seat");
        String diagnostics = read(VULKAN + "BackendDiagnostics.java");
        assertTrue(diagnostics.contains("\" modelRunsDrawn=\" + funnel.modelRunsDrawn"));
        assertTrue(diagnostics.contains("\" modelRunsMerged=\" + funnel.modelRunsMerged"));
    }

    @Test
    void intoFormWritesTheCallersArrayAndReturnsIt() {
        int[] out = new int[8];
        int[] rect = Lane2ImmediateRecorder.facet$viewportScissorRectInto(
                new int[] {10, 20, 300, 200}, new int[] {0, 0, 150, 400}, true, 1280, 720, out);
        assertSame(out, rect, "the flush path reuses its scratch array, no per-flush allocation");
        assertArrayEquals(new int[] {10, 20, 300, 200, 10, 20, 140, 200}, out);
    }

    @Test
    void clipWithNegativeOriginIntersectsFromTheViewportEdge() {
        assertArrayEquals(new int[] {0, 0, 1280, 720, 0, 0, 50, 50},
                Lane2ImmediateRecorder.facet$viewportScissorRect(
                        new int[] {0, 0, 1280, 720}, new int[] {-50, -50, 100, 100}, true, 1280, 720));
    }

    @Test
    void zeroExtentViewportIsEmptyOnBothAxes() {
        assertArrayEquals(new int[] {100, 0, 0, 0, 100, 0, 0, 0},
                Lane2ImmediateRecorder.facet$viewportScissorRect(
                        new int[] {100, 100, 0, 50}, null, false, 1280, 720));
    }

    @Test
    void clipTouchingTheViewportEdgeIsDisjoint() {
        // A clip starting exactly at the viewport's far edge shares no column with it:
        // the scissor collapses to zero on both axes, not a one-axis sliver.
        assertArrayEquals(new int[] {0, 0, 100, 100, 100, 0, 0, 0},
                Lane2ImmediateRecorder.facet$viewportScissorRect(
                        new int[] {0, 0, 100, 100}, new int[] {100, 0, 10, 10}, true, 1280, 720));
    }
}
