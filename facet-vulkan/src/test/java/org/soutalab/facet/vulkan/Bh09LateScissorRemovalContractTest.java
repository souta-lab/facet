package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BH-09's late scissor capture, removed (2026-11-29 ruling; slice
 * {@code v040/bh09-rule-removal}). The counter that stays behind and the draw
 * seat's rectangle rule are executed behaviourally; the group-close wiring is
 * pinned by source reading in the house style (see
 * {@link PackWindowWiringCensusTest}), because closing a group needs a live
 * recorder frame.
 *
 * <p>The defect: a group opened with the scissor disabled was re-read against the live
 * raster state when it closed, and if the game had enabled a scissor in between, the
 * group inherited that rectangle as its clip. The settings screen offers its sidebar
 * labels before enabling the pane's scissor, so the first pane batch to close the
 * still-open font group clipped every label away (the screen side was fixed in
 * 185bff804 by drawing the sidebar in the scissor-off part of the frame). The ruling
 * removes the engine rule itself: a group's clip is its open-time capture, always.
 * The {@code scissorLateCapturedGroups} counter stays as an instrument - it still
 * counts the groups that close into a scissor they did not open under, it just no
 * longer applies that scissor to them.
 */
class Bh09LateScissorRemovalContractTest {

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

    private static int occurrences(String source, String needle) {
        int count = 0;
        for (int at = source.indexOf(needle); at >= 0; at = source.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
    }

    @Test
    void theGroupClipIsTheOpenTimeCaptureOnly() throws IOException {
        String recorder = read(VULKAN + "Lane2ImmediateRecorder.java");
        assertTrue(recorder.contains("group.scissorBox = this.currentGroupScissor;"),
                "the closed group takes the rectangle captured when it opened");
        assertTrue(recorder.contains("group.scissorEnabled = this.currentGroupScissorEnabled;"),
                "the closed group takes the enable captured when it opened");
        assertFalse(recorder.contains("lateClip"),
                "the late live read at close is gone, not renamed");
    }

    @Test
    void theCloseCountsTheLateCaseWithoutReadingTheLiveScissor() throws IOException {
        String recorder = read(VULKAN + "Lane2ImmediateRecorder.java");
        int seat = recorder.indexOf("group.closedInGuiSection");
        assertTrue(seat >= 0, "the group-close seat is present");
        String closeWindow = recorder.substring(seat, Math.min(recorder.length(), seat + 6000));
        assertTrue(closeWindow.contains("noteScissorLateCapturedGroups()"),
                "the late case is still counted at the close");
        assertTrue(closeWindow.contains("group.scissorBox = this.currentGroupScissor;"),
                "the window reaches the clip assignment it guards");
        assertFalse(closeWindow.contains("scissorBoxScratch"),
                "no live scissor read at the close seat - counting must not become capture again");
        assertEquals(1, occurrences(recorder, "noteScissorLateCapturedGroups()"),
                "the counter has exactly one noting seat");
    }

    @Test
    void theDrawSeatFeedsTheGroupsOwnCaptureToTheRectangleRule() throws IOException {
        // Structural pin (exception under docs/test-contracts.md): the seat itself
        // issues vkCmdSetViewport/vkCmdSetScissor on a live frame command buffer, so
        // it cannot run without a device. What can run is the rectangle rule it feeds
        // - the tests below execute that rule directly. This pin only certifies the
        // wiring: the seat hands the rule the group's own open-time capture, never a
        // live re-read.
        String recorder = read(VULKAN + "Lane2ImmediateRecorder.java");
        int seat = recorder.indexOf("void facet$setGroupViewport(");
        assertTrue(seat >= 0, "the group viewport seat is present");
        String window = recorder.substring(seat,
                recorder.indexOf("facet$issueViewportScissor(rect);", seat));
        assertTrue(window.contains("int[] clip = group.scissorBox;"),
                "the draw reads the group's captured rectangle");
        assertTrue(window.contains("boolean clipEnabled = group.scissorEnabled;"),
                "the draw reads the group's captured enable");
        assertTrue(window.contains("facet$viewportScissorRectInto(viewport, clip, clipEnabled,"),
                "the seat delegates the rectangle to the shared pure rule");
    }

    @Test
    void aGroupThatOpenedScissorDisabledReachesTheDrawUnclipped() {
        // The other end of the chain, executed: the draw's rectangle rule receives
        // the group's captured enable, so a group that opened with the scissor
        // disabled is issued the full viewport rectangle even though a clip box was
        // captured later in the frame - the sidebar-label draw sequence cannot lose
        // its group to a rectangle it was never offered under.
        int[] rect = Lane2ImmediateRecorder.facet$viewportScissorRect(
                new int[] {0, 0, 854, 480}, new int[] {10, 20, 100, 50}, false, 854, 480);
        assertEquals(0, rect[4], "scissor x is the viewport's, not the late clip's");
        assertEquals(0, rect[5], "scissor y is the viewport's, not the late clip's");
        assertEquals(854, rect[6], "a disabled capture clips nothing horizontally");
        assertEquals(480, rect[7], "a disabled capture clips nothing vertically");
    }

    @Test
    void aGroupWithoutAClipBoxReachesTheDrawUnclipped() {
        int[] rect = Lane2ImmediateRecorder.facet$viewportScissorRect(
                new int[] {0, 0, 854, 480}, null, false, 854, 480);
        assertEquals(854, rect[6], "no clip box: the scissor is the viewport rectangle");
        assertEquals(480, rect[7], "no clip box: the scissor is the viewport rectangle");
    }

    @Test
    void anEnabledCaptureClipsTheDrawToTheIntersection() {
        int[] rect = Lane2ImmediateRecorder.facet$viewportScissorRect(
                new int[] {0, 0, 854, 480}, new int[] {800, 400, 100, 100}, true, 854, 480);
        assertEquals(800, rect[4], "the scissor starts at the captured box");
        assertEquals(400, rect[5], "the scissor starts at the captured box");
        assertEquals(54, rect[6], "the box is intersected with the viewport (854 - 800)");
        assertEquals(80, rect[7], "the box is intersected with the viewport (480 - 400)");
        int[] disjoint = Lane2ImmediateRecorder.facet$viewportScissorRect(
                new int[] {0, 0, 854, 480}, new int[] {900, 0, 10, 10}, true, 854, 480);
        assertEquals(0, disjoint[6], "a disjoint enabled clip becomes a zero extent: nothing rasterizes");
        assertEquals(0, disjoint[7], "a disjoint enabled clip becomes a zero extent: nothing rasterizes");
    }

    @Test
    void theLateCounterInstrumentSurvives() throws IOException {
        ImmediateStatistics statistics = new ImmediateStatistics();
        assertEquals(0, statistics.scissorLateCapturedGroups());
        statistics.noteScissorLateCapturedGroups();
        statistics.noteScissorLateCapturedGroups();
        assertEquals(2, statistics.scissorLateCapturedGroups(),
                "the counter still counts, it only stopped applying");
        String diagnostics = read(VULKAN + "BackendDiagnostics.java");
        assertTrue(diagnostics.contains("scissorLateCapturedGroups="),
                "the summary line still carries the counter");
    }
}
