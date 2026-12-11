package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.soutalab.facet.core.shader.Lane2CaptureLedger;
import org.soutalab.facet.vulkan.FramePassTimings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The capture-branch registration of refused model lists (fix for
 * DIAG-HAND-MISSING-2026-12-02): while a Lane 2 capture is open, a display
 * list's native draw cannot run, and the GL replay it used to fall back to
 * never passes the immediate capture seat - so the branch in
 * {@code facet$drawModelList} registers the list's captured mesh into the open
 * capture itself and reports the draw as served, and the capture seat
 * classifies a list drawn inside the hand section as a HAND input. These pins
 * hold that shape (registration attempted before the counted refusal, the
 * seat's section classification, the native path outside a capture untouched)
 * so a later refactor cannot quietly return model draws to the fallback that
 * registers nothing.
 * <p>
 * Execution half (issue #451): the section brackets the seat classifies by
 * are driven directly (hand and block-entity depths open, nest and close
 * independently), and the three input kinds are distinct ledger values.
 * The registration-order pins remain structural: the capture seat is
 * device-bound code shape, documented here per AGENTS.md.
 */
class ModelCaptureRegistrationContractTest {

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        if (Files.isRegularFile(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Path.of("facet-vulkan").resolve(direct));
    }

    private static String modelReplay() throws IOException {
        return source("org/soutalab/facet/vulkan/ModelReplay.java");
    }

    @Test
    void captureBranchRegistersBeforeItRefuses() throws IOException {
        String replay = modelReplay();
        int seat = replay.indexOf("boolean facet$drawModelList(");
        assertTrue(seat >= 0, "model draw seat not found");
        assertTrue(replay.contains(
                        "listId > 0 && b.frame.captureActive() && b.targetRegistry.currentIsMain()"),
                "the capture branch still keys on an open capture on the main target");
        int registration = replay.indexOf("facet$registerCapturedModelList(listId, boundTextureId)", seat);
        int counted = replay.indexOf("lane2ModelCaptureRegistrations++", seat);
        int refusal = replay.indexOf("lane2ModelDrawRefusals++", seat);
        assertTrue(registration > seat && counted > registration && refusal > counted,
                "the branch attempts the capture registration, counts it, and only"
                        + " then falls back to the counted refusal");
        assertTrue(replay.substring(counted, refusal).contains("return true;"),
                "a registered list is reported as served, so the caller cancels"
                        + " the GL replay and the geometry cannot be drawn twice");
    }

    @Test
    void registrationResolvesTheMeshAndHandsTheSeatTheNativeForms() throws IOException {
        String replay = modelReplay();
        int seat = replay.indexOf("private boolean facet$registerCapturedModelList(");
        assertTrue(seat >= 0, "registration helper not found");
        String helper = replay.substring(seat, replay.indexOf(
                "private boolean facet$captureModelInput(", seat));
        assertTrue(helper.contains("modelGeometry.meshFor(listId)"),
                "the registration resolves the list's captured mesh");
        assertTrue(helper.contains("VulkanModelQuadCapture.quadsForList(listId) > 0")
                        && helper.contains("b.facet$buildModelMeshes()"),
                "a list captured after the table was built gets the same bounded"
                        + " rebuild the native path performs");
        assertTrue(helper.contains("b.facet$supplyMirrorForModel(boundTextureId)"),
                "the replay texture gets the native path's one-attempt mirror supply");
        assertTrue(helper.contains("modelViewRelativizer.makeRelative(modelViewNow, listId)"),
                "the seat is handed the relativised model view");
        assertTrue(helper.contains("return facet$captureModelInput(mesh, texture,"
                        + " projectionNow, modelViewNow,"),
                "R-358: the capture seat receives raw OpenGL projectionNow (not depth-remapped)"
                        + " so PackFrameExecutor applies remapClipDepth exactly once");
    }

    @Test
    void captureSeatClassifiesTheHandSectionAsHand() throws IOException {
        String replay = modelReplay();
        int seat = replay.indexOf("private boolean facet$captureModelInput(");
        assertTrue(seat >= 0, "model capture seat not found");
        int kind = replay.indexOf("InputKind kind =", seat);
        assertTrue(kind > seat, "kind derivation not found");
        String derivation = replay.substring(kind, kind + 700);
        int hand = derivation.indexOf("FramePassTimings.handSectionActive()");
        int blockEntities = derivation.indexOf("FramePassTimings.blockEntitiesSectionActive()");
        assertTrue(hand >= 0 && blockEntities > hand,
                "the hand section is read ahead of the block-entity section");
        assertTrue(derivation.contains("InputKind.HAND")
                        && derivation.contains("InputKind.TESR")
                        && derivation.contains("InputKind.MODEL"),
                "the seat classifies hand, block-entity and plain model sections");
        assertTrue(replay.substring(seat).contains("return session.capture("),
                "the seat reports whether the session took the input");
    }

    @Test
    void outsideACaptureTheNativePathIsUntouched() throws IOException {
        String replay = modelReplay();
        assertTrue(replay.contains("facet$enqueueModelMesh(mesh, texture, state, key,"
                        + " projectionRemapped, projectionNow, modelViewNow,"),
                "the native enqueue still serves draws outside the capture branch with both projections");
        int enqueue = replay.indexOf("boolean facet$enqueueModelMesh(");
        assertTrue(enqueue >= 0, "model enqueue seat not found");
        assertTrue(replay.indexOf(
                        "facet$captureModelInput(mesh, texture, rawProjection, modelView,"
                                + " combineColor, lightCoord);", enqueue) > enqueue,
                "R-358: enqueue passes rawProjection to the capture seat");
    }

    @Test
    void registrationCounterIsWiredToTheDiagnostics() throws IOException {
        String recorder = source("org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java");
        assertTrue(recorder.contains("long lane2ModelCaptureRegistrations;")
                        && recorder.contains("long lane2ModelCaptureRegistrations()"),
                "the recorder carries the registration counter and its read");
        String diagnostics = source("org/soutalab/facet/vulkan/BackendDiagnostics.java");
        assertTrue(diagnostics.contains(
                        "\" lane2ModelCaptureRegistrations=\" + funnel.lane2ModelCaptureRegistrations()"),
                "the verify summary reports registrations beside the refusals");
    }

    @Test
    void handAndBlockEntitySectionsOpenNestAndCloseIndependently() {
        assertFalse(FramePassTimings.handSectionActive());
        assertFalse(FramePassTimings.blockEntitiesSectionActive());
        FramePassTimings.begin("hand");
        try {
            assertTrue(FramePassTimings.handSectionActive());
            assertFalse(FramePassTimings.blockEntitiesSectionActive(),
                    "the hand bracket alone does not open the block-entity section");
            FramePassTimings.begin("blockEntities");
            try {
                assertTrue(FramePassTimings.handSectionActive());
                assertTrue(FramePassTimings.blockEntitiesSectionActive());
                // Nested hand bracket: one close leaves the section open.
                FramePassTimings.begin("hand");
                FramePassTimings.end("hand");
                assertTrue(FramePassTimings.handSectionActive());
            } finally {
                FramePassTimings.end("blockEntities");
            }
            assertFalse(FramePassTimings.blockEntitiesSectionActive());
            assertTrue(FramePassTimings.handSectionActive(),
                    "closing blockEntities does not disturb the hand section");
        } finally {
            FramePassTimings.end("hand");
        }
        assertFalse(FramePassTimings.handSectionActive());
    }

    @Test
    void theThreeCaptureInputKindsAreDistinctLedgerValues() {
        assertNotEquals(Lane2CaptureLedger.InputKind.HAND, Lane2CaptureLedger.InputKind.TESR);
        assertNotEquals(Lane2CaptureLedger.InputKind.HAND, Lane2CaptureLedger.InputKind.MODEL);
        assertNotEquals(Lane2CaptureLedger.InputKind.TESR, Lane2CaptureLedger.InputKind.MODEL);
        assertEquals(3, java.util.stream.Stream.of(
                        Lane2CaptureLedger.InputKind.HAND,
                        Lane2CaptureLedger.InputKind.TESR,
                        Lane2CaptureLedger.InputKind.MODEL)
                .distinct().count());
    }
}
