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
 * Source contracts for R-360's BLOCK batch trace: the gate is the tree's one boolean
 * parse, both seats sit behind an {@code if (BlockBatchTrace.ENABLED)} guard - the
 * funnel seat at the head of the Lane 2 receive funnel, the retained seat at the
 * head of the retained submission - so a run without the switch pays one
 * static-final boolean read per seat and nothing else, and both noting helpers are
 * pure observations: they read the state mirror's live stack top and the dirty
 * flag, and never refresh the mirror or consume the flag, so arming the trace
 * cannot move the behaviour it exists to observe. The two helpers divide the
 * arrivals between them - the funnel covers the world pass, the retained seat
 * covers retained geometry submitted outside it - so each BLOCK arrival is noted
 * exactly once and the line states which side of the pass boundary it was on.
 */
class BlockBatchTraceWiringTest {

    private static final String TRACE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BlockBatchTrace.java";
    private static final String RECORDER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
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

    /** The source between two markers, so a pin can speak about one method's body. */
    private static String slice(String text, String startMarker, String endMarker) {
        int start = text.indexOf(startMarker);
        assertTrue(start >= 0, "start marker missing: " + startMarker);
        int end = text.indexOf(endMarker, start + startMarker.length());
        assertTrue(end > start, "end marker missing after start: " + endMarker);
        return text.substring(start, end);
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + needle.length())) {
            count++;
        }
        return count;
    }

    @Test void gateIsTheSharedBooleanParse() throws IOException {
        String trace = read(TRACE);
        assertTrue(trace.contains(
                "public static final boolean ENABLED = DebugProps.bool(\"facet.debug.blockBatchTrace\");"),
                "the gate must resolve through DebugProps under facet.debug.blockBatchTrace");
    }

    @Test void seatIsGuardedAtTheFunnelHeadAheadOfTheCapture() throws IOException {
        String recorder = read(RECORDER);
        String funnel = slice(recorder, "boolean submitGeometryBatch(",
                "facet$captureLane2Input(formatId, vertexAddress, vertexCount, drawMode);");
        assertTrue(funnel.contains("if (BlockBatchTrace.ENABLED) {"),
                "the funnel head must guard the trace on the gate");
        assertTrue(funnel.contains(
                "facet$traceBlockBatch(formatId, vertexCount, drawMode, retained != null);"),
                "the funnel head must note the batch before the capture registration");
    }

    @Test void helperFiltersOnBlockWorldPassAndVertices() throws IOException {
        String recorder = read(RECORDER);
        String helper = slice(recorder, "private void facet$traceBlockBatch(",
                "private void facet$traceRetainedBlockBatch(");
        assertTrue(helper.contains("formatId != VulkanImmediateFormats.BLOCK"),
                "the trace covers the BLOCK format only");
        assertTrue(helper.contains("!this.worldPassActive"),
                "the funnel helper covers the world pass only");
        assertTrue(helper.contains("vertexCount <= 0"),
                "an empty batch carries no placement to observe");
        assertTrue(helper.contains("BlockBatchTrace.noteBlockBatch("),
                "the helper must hand the arrival to the trace");
        assertTrue(helper.contains("this.matricesDirty, true)"),
                "the funnel seat states worldPass=1 on its lines");
    }

    @Test void helperObservesTheMirrorWithoutRefreshingIt() throws IOException {
        String recorder = read(RECORDER);
        String helper = slice(recorder, "private void facet$traceBlockBatch(",
                "private void facet$traceRetainedBlockBatch(");
        assertTrue(helper.contains(
                "peekMatrix(Lane2ImmediateState.MATRIX_MODE_MODELVIEW)"),
                "the translation is read from the state mirror the batch is placed with");
        assertTrue(helper.contains("modelView[12]") && helper.contains("modelView[13]")
                && helper.contains("modelView[14]"),
                "the noted translation is elements 12..14 of that modelView");
        assertTrue(helper.contains("this.matricesDirty"),
                "the mirror's dirty flag at arrival is part of the record");
        assertFalse(helper.contains("captureGlMatrices"),
                "the trace must not refresh the mirror it observes");
        assertFalse(helper.contains("matricesDirty = false"),
                "the trace must not consume the dirty flag it observes");
    }

    @Test void retainedSeatIsGuardedAtTheRetainedSubmissionHead() throws IOException {
        String recorder = read(RECORDER);
        String seat = slice(recorder,
                "public boolean submitRetainedGeometry(NativeGeometryBuffer geometry, int drawMode) {",
                "if (geometry.vertexCount() == 0)");
        assertTrue(seat.contains("if (BlockBatchTrace.ENABLED) {"),
                "the retained seat must guard the trace on the gate");
        assertTrue(seat.contains("facet$traceRetainedBlockBatch(geometry, drawMode);"),
                "the retained seat must note the arrival before any early return below it");
    }

    @Test void retainedHelperFiltersOnBlockOutOfPassAndVertices() throws IOException {
        String recorder = read(RECORDER);
        String helper = slice(recorder, "private void facet$traceRetainedBlockBatch(",
                "boolean submitGeometryBatch(");
        assertTrue(helper.contains("geometry.formatId() != VulkanImmediateFormats.BLOCK"),
                "the retained seat covers the BLOCK format only");
        assertTrue(helper.contains("|| this.worldPassActive"),
                "the retained seat covers only arrivals outside the world pass - "
                        + "the funnel helper owns the in-pass ones");
        assertTrue(helper.contains("geometry.vertexCount() <= 0"),
                "an empty buffer carries no placement to observe");
        assertTrue(helper.contains("BlockBatchTrace.noteBlockBatch("),
                "the helper must hand the arrival to the trace");
        assertTrue(helper.contains("drawMode, true,"),
                "the retained seat states retained=1 on its lines");
        assertTrue(helper.contains("this.matricesDirty, false)"),
                "the retained seat states worldPass=0 on its lines");
    }

    @Test void retainedHelperObservesTheMirrorWithoutRefreshingIt() throws IOException {
        String recorder = read(RECORDER);
        String helper = slice(recorder, "private void facet$traceRetainedBlockBatch(",
                "boolean submitGeometryBatch(");
        assertTrue(helper.contains(
                "peekMatrix(Lane2ImmediateState.MATRIX_MODE_MODELVIEW)"),
                "the translation is read from the state mirror the batch is placed with");
        assertTrue(helper.contains("modelView[12]") && helper.contains("modelView[13]")
                && helper.contains("modelView[14]"),
                "the noted translation is elements 12..14 of that modelView");
        assertTrue(helper.contains("this.matricesDirty"),
                "the mirror's dirty flag at arrival is part of the record");
        assertFalse(helper.contains("captureGlMatrices"),
                "the trace must not refresh the mirror it observes");
        assertFalse(helper.contains("matricesDirty = false"),
                "the trace must not consume the dirty flag it observes");
    }

    @Test void recorderTouchesTheTraceOnlyAtTheTwoGuardedSeatsAndTheirHelpers() throws IOException {
        String recorder = read(RECORDER);
        assertEquals(4, occurrences(recorder, "BlockBatchTrace."),
                "the gate reads at the two seats and the note calls in the two helpers "
                        + "are the only touches");
    }
}
