package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.lane2.Lane2ImmediateState;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R-360: the four builders of {@link Lane2ImmediateRecorder}'s shared {@code matrixScratch} each write only a
 * subset of the sixteen elements, so a builder that does not start from zero inherits the previous builder's
 * residue. The measured case: the GUI's {@code glOrtho(0, W, H, 0, 1000, 3000)} leaves [12]=-1, [13]=+1 and
 * [15]=+1 in the scratch, {@code applyDerivedProjection} wrote only {0,5,10,11,14} over it, and the polluted
 * projection divided Alex's first-person right arm by {@code w = -z + 1} into the middle-left of the screen
 * whenever fp2's {@code gluPerspective} redirect removed the {@code perspective()} call that used to overwrite
 * the whole matrix (DIAG-R360-SEAT-2026-12-02). The fill was gated on a bisect switch whose default covered
 * only {@code perspective} and {@code ortho}; the fix makes every builder zero the scratch unconditionally and
 * retires the switch. These pins hold the builders to the sixteen-element contract at the mirror level; the
 * GPU-side acceptance is the fp2 leg, not this file.
 */
class ProjectionScratchContractTest {

    /** The GUI ortho whose residue is the measured pollutant: [12]=-1, [13]=+1, [15]=+1 in the scratch. */
    private static void guiOrtho(Lane2ImmediateRecorder recorder) {
        recorder.ortho(0, 427, 240, 0, 1000, 3000);
    }

    @Test
    void derivedProjectionAfterGuiOrthoCarriesNoOrthoResidue() {
        Lane2ImmediateRecorder recorder = new Lane2ImmediateRecorder(null, null, null);
        guiOrtho(recorder);
        recorder.applyDerivedProjection(70.0F, 1280.0F / 720.0F, 0.05F, 271.5F);
        float[] p = recorder.immediateState.matrix(Lane2ImmediateState.MATRIX_MODE_PROJECTION);
        assertEquals(0.0f, p[12], 0.0f, "the ortho's x term of w must not survive into the world projection");
        assertEquals(0.0f, p[13], 0.0f, "the ortho's y term of w must not survive into the world projection");
        assertEquals(0.0f, p[15], 0.0f, "a perspective projection's [15] is 0; the ortho's 1 must not survive");
        assertEquals(-1.0f, p[11], 0.0f, "the perspective z term of w");
        for (int i = 0; i < 16; i++) {
            if (i == 0 || i == 5 || i == 10 || i == 11 || i == 14) {
                continue;
            }
            assertEquals(0.0f, p[i], 0.0f, "element [" + i + "] is written by neither builder and must be zero");
        }
    }

    @Test
    void frustumAfterGuiOrthoCarriesNoOrthoResidue() {
        Lane2ImmediateRecorder recorder = new Lane2ImmediateRecorder(null, null, null);
        guiOrtho(recorder);
        // frustum() multiplies its built matrix into the projection stack; reset that stack to the identity so
        // the mirrored projection afterwards is the built matrix itself, scratch residue and all.
        recorder.immediateState.matrixMode(Lane2ImmediateState.MATRIX_MODE_PROJECTION);
        recorder.immediateState.loadIdentity();
        recorder.frustum(-1.0, 1.0, -1.0, 1.0, 0.05, 271.5);
        float[] p = recorder.immediateState.matrix(Lane2ImmediateState.MATRIX_MODE_PROJECTION);
        assertEquals(0.0f, p[12], 0.0f, "the ortho's x term of w must not survive into the frustum");
        assertEquals(0.0f, p[13], 0.0f, "the ortho's y term of w must not survive into the frustum");
        assertEquals(0.0f, p[15], 0.0f, "a frustum's [15] is 0; the ortho's 1 must not survive");
        assertEquals(-1.0f, p[11], 0.0f, "the frustum z term of w");
        for (int i = 0; i < 16; i++) {
            if (i == 0 || i == 5 || i == 8 || i == 9 || i == 10 || i == 11 || i == 14) {
                continue;
            }
            assertEquals(0.0f, p[i], 0.0f, "element [" + i + "] is written by neither builder and must be zero");
        }
    }

    @Test
    void orthoAfterPerspectiveCarriesNoPerspectiveResidue() {
        Lane2ImmediateRecorder recorder = new Lane2ImmediateRecorder(null, null, null);
        recorder.immediateState.matrixMode(Lane2ImmediateState.MATRIX_MODE_PROJECTION);
        recorder.perspective(70.0f, 16.0f / 9.0f, 0.05f, 1000.0f);
        guiOrtho(recorder);
        float[] p = recorder.immediateState.matrix(Lane2ImmediateState.MATRIX_MODE_PROJECTION);
        assertEquals(0.0f, p[11], 0.0f,
                "an ortho's [11] is 0; the perspective's -1 turns the GUI's w into 1 - z and collapses its quads");
        assertEquals(1.0f, p[15], 0.0f, "the ortho's own [15]");
    }

    @Test
    void derivedProjectionMarksTheMatricesDirty() {
        Lane2ImmediateRecorder recorder = new Lane2ImmediateRecorder(null, null, null);
        recorder.matricesDirty = false;
        recorder.applyDerivedProjection(70.0F, 1280.0F / 720.0F, 0.05F, 271.5F);
        assertTrue(recorder.matricesDirty,
                "a projection installed by applyDerivedProjection must reach the snapshot refresh");
    }

    @Test
    void refusedDerivedProjectionChangesNoStateAndOwesNoDirty() {
        Lane2ImmediateRecorder recorder = new Lane2ImmediateRecorder(null, null, null);
        recorder.matricesDirty = false;
        recorder.applyDerivedProjection(0.0F, 1280.0F / 720.0F, 0.05F, 271.5F);
        assertFalse(recorder.matricesDirty, "a refused projection installs nothing");
    }
}
