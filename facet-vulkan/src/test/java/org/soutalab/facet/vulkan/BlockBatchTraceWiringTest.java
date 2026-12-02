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
 * parse, the seat sits at the head of the Lane 2 receive funnel behind an
 * {@code if (BlockBatchTrace.ENABLED)} guard - so a run without the switch pays one
 * static-final boolean read and nothing else - and the noting helper is a pure
 * observation: it reads the state mirror's live stack top and the dirty flag, and
 * never refreshes the mirror or consumes the flag, so arming the trace cannot move
 * the behaviour it exists to observe.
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
                "boolean submitGeometryBatch(");
        assertTrue(helper.contains("formatId != VulkanImmediateFormats.BLOCK"),
                "the trace covers the BLOCK format only");
        assertTrue(helper.contains("!this.worldPassActive"),
                "the trace covers the world pass only");
        assertTrue(helper.contains("vertexCount <= 0"),
                "an empty batch carries no placement to observe");
        assertTrue(helper.contains("BlockBatchTrace.noteBlockBatch("),
                "the helper must hand the arrival to the trace");
    }

    @Test void helperObservesTheMirrorWithoutRefreshingIt() throws IOException {
        String recorder = read(RECORDER);
        String helper = slice(recorder, "private void facet$traceBlockBatch(",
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

    @Test void recorderTouchesTheTraceOnlyAtTheGuardedSeatAndTheHelper() throws IOException {
        String recorder = read(RECORDER);
        assertEquals(2, occurrences(recorder, "BlockBatchTrace."),
                "the gate read at the seat and the note call in the helper are the only touches");
    }
}
