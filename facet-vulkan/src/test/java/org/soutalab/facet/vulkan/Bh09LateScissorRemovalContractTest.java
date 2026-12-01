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
 * {@code v040/bh09-rule-removal}). Pinned by source reading in the house style (see
 * {@link PackWindowWiringCensusTest}), plus one behavioural test of the counter that
 * stays behind.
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
    void theDrawAppliesOnlyTheGroupsOwnCapturedClip() throws IOException {
        // The other end of the chain: the draw reads the group's own fields and applies
        // the clip only when the group carries an enabled one. A group that opened with
        // the scissor disabled therefore reaches the draw unclipped however the live
        // scissor moved afterwards - the sidebar-label draw sequence cannot lose its
        // group to a rectangle it was never offered under.
        // The draw seat (facet$setGroupViewport) lives on the GL-state forwarder since
        // the monolith split (Phase A3); the pinned body text is unchanged.
        String recorder = read(VULKAN + "Lane2GlStateForwarder.java");
        assertTrue(recorder.contains("int[] clip = group.scissorBox;"),
                "the draw reads the group's captured rectangle");
        assertTrue(recorder.contains("boolean clipEnabled = group.scissorEnabled;"),
                "the draw reads the group's captured enable");
        assertTrue(recorder.contains("if (clip != null && clipEnabled)"),
                "the clip is applied only for a group that carries an enabled one");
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
