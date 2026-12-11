package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source pins for the R-125 discriminator instruments (R125-SAMPLING-DIAGNOSIS-2026-11-29
 * section 4): the three presentation-time readings ride seats that only exist in the
 * live frame path - the draw stage's emission loop, the frontend's descriptor writes
 * and cull readback, the census print seat - and the poison door fires from the atlas
 * refresh after the establishment mark. A refactor that drops one of these notes
 * silently blinds the discriminator, so each seat is pinned here. The
 * census instrument itself (watch gate, issued-command and atlas-bind
 * notes, summary rendering) is executed below; only the live-frame wiring
 * seats remain structural pins, per AGENTS.md.
 */
class R125DiscriminatorWiringTest {

    private static final Path SOURCE_ROOT = locateSourceRoot();

    private static final String DRAW_STAGE =
            "org/soutalab/facet/vulkan/terrain/lane1/TerrainDrawStage.java";
    private static final String FRONTEND =
            "org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java";
    private static final String STORE =
            "org/soutalab/facet/vulkan/terrain/lane1/TerrainSectionStore.java";
    private static final String DIAGNOSTICS = "org/soutalab/facet/vulkan/BackendDiagnostics.java";
    private static final String ADAPTER = "org/soutalab/facet/vulkan/VulkanBackendAdapter.java";
    private static final String READ_SIDE = "org/soutalab/facet/vulkan/CopyReadSide.java";

    private static Path locateSourceRoot() {
        Path dir = Path.of("").toAbsolutePath();
        for (int i = 0; i < 8 && dir != null; i++) {
            Path candidate = dir.resolve("src/main/java");
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("src/main/java not found above the working directory");
    }

    private static String read(String relative) throws IOException {
        return Files.readString(SOURCE_ROOT.resolve(relative));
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

    private static String slice(String text, String startMarker, String endMarker) {
        int start = text.indexOf(startMarker);
        int end = text.indexOf(endMarker, start + startMarker.length());
        assertTrue(start >= 0, "start marker not found: " + startMarker);
        assertTrue(end > start, "end marker not found after start: " + endMarker);
        return text.substring(start, end);
    }

    @Test
    void watchSpecParsingSkipsMalformedEntries() {
        // Pure parse only: mutating the live watch list here would race
        // SectionQuadCensusTest's own watch-list tests in a parallel run.
        java.util.List<Long> parsed =
                SectionQuadCensus.parseWatched("9101,4,-9102; bogus; 1,2; 9103, 5, 6 ;x,y,z");
        assertEquals(2, parsed.size());
        assertEquals(SectionQuadCensus.key(9101, 4, -9102), parsed.get(0).longValue());
        assertEquals(SectionQuadCensus.key(9103, 5, 6), parsed.get(1).longValue());
        assertTrue(SectionQuadCensus.parseWatched(null).isEmpty());
        assertTrue(SectionQuadCensus.parseWatched("").isEmpty());
        assertTrue(SectionQuadCensus.parseWatched("1,2,3,4").isEmpty());
    }

    @Test
    void issuedCommandsReplacePerLayerAndStream() throws Exception {
        // Unique, unwatched coordinates: recording must not disturb the
        // summary readings SectionQuadCensusTest asserts for its sections.
        SectionQuadCensus.noteIssuedCommand(9201, 7, 9202, 2, 0, 100, 40, 1, false);
        SectionQuadCensus.noteIssuedCommand(9201, 7, 9202, 2, 1, 200, 9, 1, false);
        SectionQuadCensus.noteIssuedCommand(9201, 7, 9202, 2, 0, 300, 41, 0, true);
        java.lang.reflect.Field commandsField =
                SectionQuadCensus.class.getDeclaredField("COMMANDS");
        commandsField.setAccessible(true);
        java.util.Map<?, ?> commands = (java.util.Map<?, ?>) commandsField.get(null);
        java.util.Map<?, ?> mine =
                (java.util.Map<?, ?>) commands.get(SectionQuadCensus.key(9201, 7, 9202));
        assertEquals(2, mine.size(), "axis and general streams keep separate entries");
        long[] axis = (long[]) mine.get(4);
        assertEquals(300L, axis[0], "the later frame's issuance replaces the axis entry");
        assertEquals(41L, axis[1]);
        assertEquals(0L, axis[2]);
        long[] general = (long[]) mine.get(5);
        assertEquals(200L, general[0]);
        assertEquals(9L, general[1]);
    }

    @Test
    void aggregationKeyPacksTextureAndCellWithoutOverlap() {
        long key = SectionQuadCensus.aggKey(7, 3, 5);
        assertEquals(7, (int) (key >> 32));
        assertEquals(3, (int) key & 0xFFFF);
        assertEquals(5, (int) key >>> 16);
        assertTrue(SectionQuadCensus.aggKey(7, 3, 5) != SectionQuadCensus.aggKey(7, 5, 3));
        assertTrue(SectionQuadCensus.key(1, 2, 3) != SectionQuadCensus.key(3, 2, 1));
    }

    @Test
    void drawStageNotesTheIssuedCommandForBothStreams() throws IOException {
        String pass = slice(read(DRAW_STAGE),
                "public void recordTerrainPass(VulkanCommandStream cmd",
                "private void emit(");
        assertEquals(7, occurrences(pass, "noteIssuedCommand("),
                "the axis (face-culled runs + full range), general range, and BH-02 in-section plan"
                        + " emissions all note the issued commands, plus the opaque plan replay's"
                        + " axis and general notes (q-facet-v040-0705)");
        assertTrue(pass.contains("SectionQuadCensus.isWatched("),
                "the capture is gated on the watch list, not paid per section");
    }

    @Test
    void storeReReadsTheRangeTheCurrentDescriptorPointsAt() throws IOException {
        String capture = slice(read(STORE),
                "public synchronized boolean capturePresentedSlab(",
                "public synchronized LayerRange[] layerRanges(");
        assertTrue(capture.contains("resident.desc.axisSlabOffset()"), capture);
        assertTrue(capture.contains("resident.desc.axisQuadCount()"), capture);
        assertTrue(capture.contains("SectionQuadCensus.notePresentedSlab("), capture);
    }

    @Test
    void frontendRecordsBindsObservedPairsAndTheCullReadback() throws IOException {
        String frontend = read(FRONTEND);
        String pass = slice(frontend,
                "public synchronized void recordPass(",
                "public synchronized void recordCullDispatch(");
        assertTrue(pass.contains("SectionQuadCensus.noteAtlasObserved(atlasView, atlasKey)"), pass);
        String writes = slice(frontend,
                "private void writeImageDescriptors(int slot",
                "private long createSampler(");
        assertTrue(writes.contains("SectionQuadCensus.noteAtlasBind("), writes);
        String dispatch = slice(frontend,
                "public synchronized void recordCullDispatch(",
                "private void captureIssuedCullCommands(int slot)");
        assertTrue(dispatch.contains("captureIssuedCullCommands(slot)"), dispatch);
        String refresh = slice(frontend,
                "public void refreshPresentedSlabReadings()",
                "public synchronized void recordPass(");
        assertTrue(refresh.contains("capturePresentedSlab("), refresh);
    }

    @Test
    void printSeatRefreshesThePresentedReadingBeforePrinting() throws IOException {
        String diagnostics = read(DIAGNOSTICS);
        int seat = diagnostics.indexOf("private String textureCensusSummary()");
        int refresh = diagnostics.indexOf("refreshPresentedSlabReadings()", seat);
        int print = diagnostics.indexOf("SectionQuadCensus.summary()", seat);
        assertTrue(seat >= 0 && refresh > seat && print > refresh,
                "seat=" + seat + " refresh=" + refresh + " print=" + print);
    }

    @Test
    void adapterHandsThePassTheAtlasKey() throws IOException {
        assertTrue(read(ADAPTER).contains("this.atlasTexture.key()"),
                "the pass must be handed the atlas key (view + generation), not the view alone");
    }

    @Test
    void poisonDoorFiresAfterTheEstablishmentMark() throws IOException {
        String readSide = read(READ_SIDE);
        int mark = readSide.indexOf("AtlasWriteJournal.markEstablished();");
        int fire = readSide.indexOf("AtlasWriteJournal.firePoisonIfArmed(image, atlasId, frame.frameId);");
        assertTrue(mark >= 0 && fire > mark, "mark=" + mark + " fire=" + fire);
    }
}
