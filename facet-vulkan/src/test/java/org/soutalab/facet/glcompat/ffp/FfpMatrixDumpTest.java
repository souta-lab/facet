package org.soutalab.facet.glcompat.ffp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The glprobe seat-C matrix dump: passed FFP draws present with an identity MVP, and
 * the split between "the tracked stacks are identity" (a) and "the generation gate
 * kept the program's initial MVP" (b) turns on one frame of per-draw readings -
 * tracked model-view / projection, the MVP the program actually holds, the current
 * colour, the program id. These tests pin the line's shape (an uploaded MVP prints
 * its 16 values; a program never sent one says {@code none} and falls back to the
 * separately uploaded halves so the two shapes stay distinguishable), the frame
 * window and line budget that bound the dump, the uploaded-MVP stash, and - in
 * source form - the hook seats: the stash is fed where {@link Uniforms} actually
 * sends each matrix, the draw note sits after the generation gate, and the frame
 * clock advances from {@code ShaderManager.endFrame}.
 * <p>
 * Structural pin note (AGENTS.md): the hook-seat source pin covers device-bound
 * Uniforms/ShaderManager seats; the dump behaviour they feed - disarmed
 * recording, stash copy isolation and LRU refresh, multi-frame windows and the
 * remaining line shapes - is executed directly here.
 */
final class FfpMatrixDumpTest {

    private static final float[] IDENTITY = {
            1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};

    @AfterEach
    void disarm() {
        FfpMatrixDump.setEnabledForTest(false);
        FfpMatrixDump.resetForTest();
    }

    @Test
    void lineCarriesTheUploadedMvpValues() {
        float[] mvp = IDENTITY.clone();
        mvp[12] = -3.5f;

        String line = FfpMatrixDump.formatLine(412, 7, true,
                1f, 0f, 0f, 1f, IDENTITY, IDENTITY, mvp, null, null);

        assertTrue(line.contains("FACET_GLPROBE_FFP_MATRIX frame=412 prog=7 uploaded=true"),
                "the line names its frame, program and whether this draw re-sent the matrices: " + line);
        assertTrue(line.contains("color=1.0,0.0,0.0,1.0"), "the current colour is on the line: " + line);
        assertTrue(line.contains("trackedMv=[1.0,0.0,0.0,0.0,0.0,1.0,0.0,0.0,0.0,0.0,1.0,0.0,0.0,0.0,0.0,1.0]"),
                "the tracked model-view prints all 16 values: " + line);
        assertTrue(line.contains("uploadedMvp=[1.0,0.0,0.0,0.0,0.0,1.0,0.0,0.0,0.0,0.0,1.0,0.0,-3.5,0.0,0.0,1.0]"),
                "the uploaded MVP prints all 16 values: " + line);
        assertFalse(line.contains("uploadedMv="), "no separate halves are printed beside an MVP: " + line);
    }

    @Test
    void lineWithoutAnUploadedMvpSaysNoneAndFallsBackToTheHalves() {
        String line = FfpMatrixDump.formatLine(9, 3, false,
                0f, 1f, 0f, 1f, IDENTITY, IDENTITY, null, IDENTITY, null);

        assertTrue(line.contains("uploaded=false"),
                "a gate-kept draw says so - that flag is branch (b)'s signature: " + line);
        assertTrue(line.contains("uploadedMvp=none"),
                "a program never sent an MVP says none, not an invented identity: " + line);
        assertTrue(line.contains("uploadedMv=[1.0,0.0,0.0,0.0,"),
                "the separately uploaded model-view is carried as the fallback: " + line);
        assertTrue(line.contains("uploadedProj=none"),
                "a half that was never sent says none too: " + line);
    }

    @Test
    void frameWindowOpensAndClosesAroundTheArmedFrames() {
        FfpMatrixDump.resetForTest();
        FfpMatrixDump.setEnabledForTest(true);
        FfpMatrixDump.setWindowForTest(2, 1);

        assertFalse(FfpMatrixDump.inWindowForTest(), "frame 0 is before the window");
        FfpMatrixDump.noteFrameEnd();
        assertFalse(FfpMatrixDump.inWindowForTest(), "frame 1 is still before the window");
        FfpMatrixDump.noteFrameEnd();
        assertEquals(2, FfpMatrixDump.frameForTest());
        assertTrue(FfpMatrixDump.inWindowForTest(), "frame 2 is the armed frame");
        FfpMatrixDump.noteFrameEnd();
        assertFalse(FfpMatrixDump.inWindowForTest(), "a one-frame window closes after its frame");
    }

    @Test
    void frameClockDoesNotAdvanceWhileDisarmed() {
        FfpMatrixDump.resetForTest();
        FfpMatrixDump.setEnabledForTest(false);

        FfpMatrixDump.noteFrameEnd();

        assertEquals(0, FfpMatrixDump.frameForTest(),
                "the window counts frames of the armed run only");
    }

    @Test
    void lineBudgetBoundsTheDumpInsideTheWindow() {
        FfpMatrixDump.resetForTest();
        FfpMatrixDump.setEnabledForTest(true);
        FfpMatrixDump.setWindowForTest(0, 1);

        for (int i = 0; i < FfpMatrixDump.MAX_LINES; i++) {
            assertTrue(FfpMatrixDump.claimLine(), "line " + i + " is inside the budget");
        }
        assertFalse(FfpMatrixDump.claimLine(), "the budget is exhausted at the bound");
        assertEquals(FfpMatrixDump.MAX_LINES, FfpMatrixDump.linesForTest());
    }

    @Test
    void noLineIsClaimedOutsideTheWindow() {
        FfpMatrixDump.resetForTest();
        FfpMatrixDump.setEnabledForTest(true);
        FfpMatrixDump.setWindowForTest(5, 1);

        assertFalse(FfpMatrixDump.claimLine(), "before the window no line is claimed");
        assertEquals(0, FfpMatrixDump.linesForTest(), "an unclaimed line spends no budget");
    }

    @Test
    void defaultLineCapIsThePrePropertyCap() {
        assertEquals(64, FfpMatrixDump.DEFAULT_MAX_LINES,
                "the default is the cap every run before the property existed was bounded by");
        assertEquals(FfpMatrixDump.DEFAULT_MAX_LINES, FfpMatrixDump.MAX_LINES,
                "with the property unset the cap resolves to the default");
    }

    @Test
    void capInsideTheWindowIsMarkedOnce() {
        FfpMatrixDump.resetForTest();
        FfpMatrixDump.setEnabledForTest(true);
        FfpMatrixDump.setWindowForTest(0, 1);

        String out = captureStdout(() -> {
            for (int i = 0; i < FfpMatrixDump.MAX_LINES; i++) {
                assertTrue(FfpMatrixDump.claimLine(), "line " + i + " is inside the budget");
            }
            assertFalse(FfpMatrixDump.claimLine(), "the first claim past the cap is refused");
            assertFalse(FfpMatrixDump.claimLine(), "further claims past the cap are refused too");
        });

        assertTrue(FfpMatrixDump.capMarkedForTest(), "the cap was marked");
        assertEquals(1, occurrences(out, "FACET_GLPROBE_FFP_MATRIX_CAP limit=" + FfpMatrixDump.MAX_LINES),
                "exactly one cap marker is printed, however many claims were refused: " + out);
    }

    @Test
    void aClaimRefusedByTheWindowMarksNoCap() {
        FfpMatrixDump.resetForTest();
        FfpMatrixDump.setEnabledForTest(true);
        FfpMatrixDump.setWindowForTest(5, 1);

        String out = captureStdout(() -> assertFalse(FfpMatrixDump.claimLine()));

        assertFalse(FfpMatrixDump.capMarkedForTest(),
                "a window refusal is not a cap event - the dump was not truncated, it was not open");
        assertEquals(0, occurrences(out, "FACET_GLPROBE_FFP_MATRIX_CAP"),
                "no marker is printed for a window refusal");
    }

    @Test
    void uploadedMvpIsStashedPerProgram() {
        FfpMatrixDump.resetForTest();
        FfpMatrixDump.setEnabledForTest(true);
        Matrix4f mvp = new Matrix4f().translate(1f, 2f, 3f);

        assertNull(FfpMatrixDump.uploadedMvpForTest(7), "nothing is stashed before an upload");
        FfpMatrixDump.noteUploadedMvp(7, mvp);

        float[] stashed = FfpMatrixDump.uploadedMvpForTest(7);
        assertEquals(1f, stashed[12], "the stash holds the uploaded values, x translation at [12]");
        assertEquals(2f, stashed[13]);
        assertEquals(3f, stashed[14]);
        assertNull(FfpMatrixDump.uploadedMvpForTest(8), "the stash is per program");
    }

    @Test
    void stashEvictsLeastRecentlyUploadedPastTheCapInsteadOfRefusing() {
        FfpMatrixDump.resetForTest();
        FfpMatrixDump.setEnabledForTest(true);
        Matrix4f mvp = new Matrix4f().translate(4f, 5f, 6f);

        for (int program = 0; program <= FfpMatrixDump.MAX_PROGRAMS; program++) {
            FfpMatrixDump.noteUploadedMvp(program, mvp);
        }

        assertNull(FfpMatrixDump.uploadedMvpForTest(0),
                "the least recently uploaded program is evicted once the cap is passed");
        float[] newest = FfpMatrixDump.uploadedMvpForTest(FfpMatrixDump.MAX_PROGRAMS);
        assertEquals(4f, newest[12],
                "a program past the cap still records its upload - never a false none");
    }

    @Test
    void disarmedUploadNotesStashNothing() {
        FfpMatrixDump.resetForTest();
        FfpMatrixDump.setEnabledForTest(false);
        assertFalse(FfpMatrixDump.enabled());
        Matrix4f mvp = new Matrix4f().translate(1f, 2f, 3f);
        FfpMatrixDump.noteUploadedMvp(7, mvp);
        FfpMatrixDump.noteUploadedModelView(7, mvp);
        FfpMatrixDump.noteUploadedProjection(7, mvp);
        assertNull(FfpMatrixDump.uploadedMvpForTest(7),
                "a disarmed dump records no uploads - arming later starts from a clean stash");
        FfpMatrixDump.setEnabledForTest(true);
        assertTrue(FfpMatrixDump.enabled());
        assertNull(FfpMatrixDump.uploadedMvpForTest(7));
    }

    @Test
    void stashCopiesTheMatrixAndReuploadOverwrites() {
        FfpMatrixDump.resetForTest();
        FfpMatrixDump.setEnabledForTest(true);
        Matrix4f mvp = new Matrix4f().translate(1f, 2f, 3f);
        FfpMatrixDump.noteUploadedMvp(7, mvp);
        mvp.translate(10f, 0f, 0f);
        assertEquals(1f, FfpMatrixDump.uploadedMvpForTest(7)[12],
                "the stash holds the values at upload time, not the live matrix");
        FfpMatrixDump.noteUploadedMvp(7, new Matrix4f().translate(-4f, 0f, 0f));
        assertEquals(-4f, FfpMatrixDump.uploadedMvpForTest(7)[12],
                "a re-upload replaces the program's stashed MVP");
    }

    @Test
    void reuploadRefreshesEvictionOrder() {
        FfpMatrixDump.resetForTest();
        FfpMatrixDump.setEnabledForTest(true);
        Matrix4f mvp = new Matrix4f();
        for (int program = 0; program < FfpMatrixDump.MAX_PROGRAMS; program++) {
            FfpMatrixDump.noteUploadedMvp(program, mvp);
        }
        FfpMatrixDump.noteUploadedMvp(0, mvp);
        FfpMatrixDump.noteUploadedMvp(FfpMatrixDump.MAX_PROGRAMS, mvp);
        assertNull(FfpMatrixDump.uploadedMvpForTest(1),
                "program 1 is now the least recently uploaded and is evicted");
        assertTrue(FfpMatrixDump.uploadedMvpForTest(0) != null,
                "the refreshed program survives the eviction its re-upload deferred");
    }

    @Test
    void multiFrameWindowBoundariesAreHalfOpen() {
        FfpMatrixDump.resetForTest();
        FfpMatrixDump.setEnabledForTest(true);
        FfpMatrixDump.setWindowForTest(1, 3);
        assertFalse(FfpMatrixDump.inWindowForTest(), "frame 0 is before [1,4)");
        FfpMatrixDump.noteFrameEnd();
        assertTrue(FfpMatrixDump.inWindowForTest(), "frame 1 opens the window");
        FfpMatrixDump.noteFrameEnd();
        FfpMatrixDump.noteFrameEnd();
        assertEquals(3, FfpMatrixDump.frameForTest());
        assertTrue(FfpMatrixDump.inWindowForTest(), "frame 3 is the last armed frame");
        FfpMatrixDump.noteFrameEnd();
        assertFalse(FfpMatrixDump.inWindowForTest(), "frame 4 is past the half-open window");
    }

    @Test
    void lineShapesForBothHalvesAndForNothingUploaded() {
        String both = FfpMatrixDump.formatLine(1, 2, true,
                0f, 0f, 0f, 1f, IDENTITY, IDENTITY, null, IDENTITY, IDENTITY);
        assertTrue(both.contains("uploadedMvp=none"), both);
        assertTrue(both.contains("uploadedMv=[1.0,"), both);
        assertTrue(both.contains("uploadedProj=[1.0,"), both);
        String nothing = FfpMatrixDump.formatLine(1, 2, false,
                0f, 0f, 0f, 1f, null, null, null, null, null);
        assertTrue(nothing.contains("trackedMv=none"), nothing);
        assertTrue(nothing.contains("trackedProj=none"), nothing);
        assertTrue(nothing.contains("uploadedMvp=none"), nothing);
        assertFalse(nothing.contains("uploadedMv="),
                "no halves were sent, so no halves are printed: " + nothing);
    }

    @Test
    void hookSeatsAreWiredInSource() throws IOException {
        String uniforms = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/Uniforms.java"));
        assertTrue(uniforms.contains("FfpMatrixDump.noteUploadedMvp(program.getProgramId(), mvpMatrix);"),
                "the MVP stash is fed at the seat that actually sends the MVP");
        assertTrue(uniforms.contains("FfpMatrixDump.noteUploadedModelView(program.getProgramId(), mv);")
                        && uniforms.contains("FfpMatrixDump.noteUploadedProjection(program.getProgramId(), proj);"),
                "the separate matrix uploads feed the stash too");
        int gateSeat = uniforms.indexOf("uploaded.markTextureMatrixUploaded(texMatGen);");
        int drawSeat = uniforms.indexOf("FfpMatrixDump.noteDraw(program.getProgramId(), mvChanged || projChanged);");
        assertTrue(gateSeat >= 0 && drawSeat > gateSeat,
                "the draw note is read after the generation gate has had its say");

        String shaderManager = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/ShaderManager.java"));
        assertTrue(shaderManager.contains("FfpMatrixDump.noteFrameEnd();"),
                "the frame clock advances from the FFP layer's frame end");
    }

    // -- helpers ----------------------------------------------------------------

    private static String captureStdout(Runnable body) {
        PrintStream original = System.out;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
        try {
            body.run();
        } finally {
            System.setOut(original);
        }
        return buffer.toString(StandardCharsets.UTF_8);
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

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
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
}
