package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.state.LightStateRegister;
import org.soutalab.facet.glcompat.recording.CommandRecorder;

/**
 * The glprobe seat-A contract (R-117, discriminator verdicts 2026-11-29: branch alpha):
 * a display list's baked VBOs are built at glEndList time, and the builder's buffer
 * generation and uploads must execute against the resource store - while the list is
 * still being recorded, the recording context claims those calls as list content and
 * they never reach the store, so the playback VAO names a buffer with no record and
 * every draw on it falls at the assembler's attrib_buffer_unready gate. The indexed
 * batch build in the same function already paused the recording for its setup; the
 * VBO build now takes the same precaution.
 * <p>
 * Scope of this pin, honestly stated: a geometry-bearing list cannot be compiled or
 * replayed in this test JVM (the tessellator's vertex-format machinery issues raw
 * LWJGL calls and aborts the JVM without the transformer's trampoline - see the
 * scope note on Lane3WiringDrawTest), so the end-to-end form (compile a list with
 * geometry, read the store, replay through the assembler) is verified by the glprobe
 * reproof leg. What is pinned here is the mechanism the fix stands on - the record
 * mode is COMPILE while a list is open and NONE while paused, which is the state the
 * dispatch keys its record-versus-execute decision off - and, in source form, the
 * seat itself: the builder call inside glEndListBody sits in a pause/resume
 * try/finally, mirroring the indexed build below it. The store half of the seat (a
 * buffer fed through the executor holds a record and a shadow, read back without the
 * draw gate's lazy sync) is pinned by GlProbeDiscriminatorLogTest.
 * <p>
 * Execution half: the pause/resume mechanism itself is driven directly below
 * (both record modes, nested pauses, pausing with no list open). The source
 * pin is the structural remainder per AGENTS.md: the builder seat inside
 * {@code glEndListBody} is code shape a headless test cannot observe.
 */
final class DisplayListBufferBuildPauseContractTest {

    private static final int GL_COMPILE = 0x1300;
    private static final int GL_COMPILE_AND_EXECUTE = 0x1301;

    private LightStateRegister register;

    @BeforeEach
    void attach() {
        this.register = new LightStateRegister();
        DirectGlDispatcher.attachRegister(this.register);
    }

    @AfterEach
    void detach() {
        DisplayListManager.abortIfLeaked();
        DirectGlDispatcher.attachRegister(null);
        this.register.close();
    }

    @Test
    void recordModeIsCompileWhileOpenAndNoneWhilePaused() {
        assertEquals(DisplayListManager.RecordMode.NONE, DisplayListManager.getRecordMode(),
                "no list open: nothing is being recorded");

        DisplayListManager.glNewList(21, GL_COMPILE);
        try {
            assertEquals(DisplayListManager.RecordMode.COMPILE, DisplayListManager.getRecordMode(),
                    "an open list records: the dispatch claims GL calls as list content");
            assertTrue(DisplayListManager.isRecording());

            CommandRecorder paused = DisplayListManager.pauseRecording();
            assertEquals(DisplayListManager.RecordMode.NONE, DisplayListManager.getRecordMode(),
                    "paused: calls execute against the store instead of entering the list");
            assertFalse(DisplayListManager.isRecording(),
                    "paused: the manager reports no live recording");

            DisplayListManager.resumeRecording(paused);
            assertEquals(DisplayListManager.RecordMode.COMPILE, DisplayListManager.getRecordMode(),
                    "resumed: the same recorder is live again");
            assertTrue(DisplayListManager.isRecording());
        } finally {
            DisplayListManager.glEndList();
        }
        assertEquals(DisplayListManager.RecordMode.NONE, DisplayListManager.getRecordMode(),
                "after glEndList the recording is over");
    }

    @Test
    void pausingWithNoListOpenHandsBackNothingAndResumingNullStaysIdle() {
        assertNull(DisplayListManager.pauseRecording(),
                "no list open: there is no recorder to pause");
        assertEquals(DisplayListManager.RecordMode.NONE, DisplayListManager.getRecordMode());
        DisplayListManager.resumeRecording(null);
        assertEquals(DisplayListManager.RecordMode.NONE, DisplayListManager.getRecordMode(),
                "resuming the null a no-op pause handed back does not invent a recording");
        assertFalse(DisplayListManager.isRecording());
    }

    @Test
    void aSecondPauseHandsBackNullAndTheFirstRecorderStillResumes() {
        DisplayListManager.glNewList(22, GL_COMPILE);
        try {
            CommandRecorder paused = DisplayListManager.pauseRecording();
            assertNull(DisplayListManager.pauseRecording(),
                    "already paused: a nested pause (the indexed build's, say) finds no live recorder");
            assertEquals(DisplayListManager.RecordMode.NONE, DisplayListManager.getRecordMode());
            DisplayListManager.resumeRecording(paused);
            assertEquals(DisplayListManager.RecordMode.COMPILE, DisplayListManager.getRecordMode(),
                    "the first pause's recorder is the one that resumes");
            CommandRecorder again = DisplayListManager.pauseRecording();
            assertSame(paused, again, "pause/resume cycles hand back the same recorder, not a fresh one");
            DisplayListManager.resumeRecording(again);
        } finally {
            DisplayListManager.glEndList();
        }
    }

    @Test
    void compileAndExecutePausesAndResumesToItsOwnMode() {
        DisplayListManager.glNewList(23, GL_COMPILE_AND_EXECUTE);
        try {
            assertEquals(DisplayListManager.RecordMode.COMPILE_AND_EXECUTE,
                    DisplayListManager.getRecordMode());
            assertTrue(DisplayListManager.isCompileAndExecute());
            CommandRecorder paused = DisplayListManager.pauseRecording();
            assertEquals(DisplayListManager.RecordMode.NONE, DisplayListManager.getRecordMode(),
                    "paused compile-and-execute also executes against the store");
            assertFalse(DisplayListManager.isRecording());
            DisplayListManager.resumeRecording(paused);
            assertEquals(DisplayListManager.RecordMode.COMPILE_AND_EXECUTE,
                    DisplayListManager.getRecordMode(),
                    "resume restores compile-and-execute, not plain compile");
        } finally {
            DisplayListManager.glEndList();
        }
        assertEquals(DisplayListManager.RecordMode.NONE, DisplayListManager.getRecordMode());
    }

    @Test
    void bufferBuildIsPausedInSource() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/DisplayListManager.java"));
        String body = methodBody(source, "private static void glEndListBody()");

        int builderSeat = body.indexOf("new DisplayListVBOBuilder().addDraws(accumulatedDraws).build()");
        assertTrue(builderSeat >= 0, "glEndListBody builds the baked VBOs from the accumulated draws");

        int pauseSeat = body.indexOf("pauseRecording()");
        assertTrue(pauseSeat >= 0 && pauseSeat < builderSeat,
                "the recording is paused before the buffer build runs");
        int finallySeat = body.indexOf("finally", builderSeat);
        int resumeSeat = body.indexOf("resumeRecording(", builderSeat);
        assertTrue(finallySeat > builderSeat && resumeSeat > finallySeat,
                "the pause is released in a finally after the build, so a failing build cannot leak it");

        int indexedSeat = body.indexOf("indexedBuilder.build()");
        assertTrue(indexedSeat > resumeSeat,
                "the indexed build keeps its own pause below the buffer build (the mirrored form)");
        assertEquals(2, countOccurrences(body, "pauseRecording()"),
                "exactly the two builds in glEndListBody pause the recording");
        assertEquals(2, countOccurrences(body, "resumeRecording("),
                "each pause is paired with a resume");
    }

    // -- helpers ----------------------------------------------------------------

    /** The text of one method: from its signature to the next method's signature at the same indent. */
    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "method not found: " + signature);
        int end = source.indexOf("\n    private static ", start + signature.length());
        assertTrue(end > start, "method end not found: " + signature);
        return source.substring(start, end);
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        for (int i = text.indexOf(needle); i >= 0; i = text.indexOf(needle, i + needle.length())) {
            count++;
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
