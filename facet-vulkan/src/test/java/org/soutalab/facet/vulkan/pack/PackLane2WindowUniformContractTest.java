package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.PackDrawData;
import org.soutalab.facet.core.shader.PackStageSlice;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Lane 2 window uniform contract of hunt bundle L-E (ledger R-201):
 *
 * <ul>
 *   <li><b>O-4</b> - a window's per-draw patch must never write the named frame
 *       uniforms ({@code gbufferModelView}, {@code gbufferProjection},
 *       {@code shadowModelView} and their inverses): those keep the frame
 *       supply's global meaning in every slice (the {@code PackStageSlice}
 *       contract), and per-draw values belong only in the {@code iris_*} alias
 *       seats. The shadow window still composes its model view from the
 *       slice's named values - it reads them, it no longer overwrites them.</li>
 *   <li><b>S-4</b> - the per-draw record a window patches starts from the
 *       window's own stage slice (SHADOW for the shadow window, GBUFFER for
 *       the main windows), not always the gbuffer slice, so the fields a
 *       patch does not touch carry the right stage's values. (In the P0-4
 *       form the record is the draw SSBO's, initialised field by field from
 *       that stage segment; before P0-4 it was a whole-block copy of it.)</li>
 *   <li><b>D-5</b> - the Lane 2 capture stamps each draw with its own captured
 *       light-map coordinate (the group supply's read, without its statistic)
 *       and with the innermost open entity-id bracket's id, instead of the
 *       hardcoded full-bright pair and entity id 0. The bracket stack itself
 *       is pinned behaviourally below.</li>
 * </ul>
 *
 * The window/executor/capture seats sit inside Vulkan recording, so their
 * shape is pinned at the source seams, in the idiom of
 * {@link PackDescriptorSupplyContractTest}; the bracket stack itself is a
 * pure class, pinned by behaviour in {@code EntityIdStackTest}.
 * <p>
 * Issue #451 conversion: the record layout the patch writes through
 * ({@link PackDrawData}) and the stage-slice set are executed below - the
 * alias seats are per-draw fields and the named frame uniforms are not, by
 * construction. The remaining pins are structural: the patch, record
 * initialisation and capture seats sit inside Vulkan recording, so their
 * wiring shape is the contract, per AGENTS.md.
 */
class PackLane2WindowUniformContractTest {

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        String text = Files.isRegularFile(direct)
                ? Files.readString(direct)
                : Files.readString(Path.of("facet-vulkan").resolve(direct));
        return text.replace("\r\n", "\n");
    }

    /** The body of one method: from its declaration marker to the next marker. */
    private static String bodyBetween(String text, String startMarker, String endMarker) {
        int start = text.indexOf(startMarker);
        assertTrue(start >= 0, "marker not found: " + startMarker);
        int end = text.indexOf(endMarker, start + startMarker.length());
        assertTrue(end > start, "end marker not found after: " + startMarker);
        return text.substring(start, end);
    }

    // ------------------------------------------------------------ O-4

    @Test
    void theWindowPatchNeverWritesNamedFrameUniforms() throws IOException {
        String windows = source("org/soutalab/facet/vulkan/pack/PackLane2Windows.java");
        String patch = bodyBetween(windows,
                "private void patchUniforms(", "private void writeNormalMatrix(");
        for (String named : new String[]{"gbufferModelView", "gbufferModelViewInverse",
                "gbufferProjection", "gbufferProjectionInverse",
                "shadowModelView", "shadowModelViewInverse"}) {
            assertFalse(patch.contains("writeMatrix(record, \"" + named + "\"")
                            || patch.contains("writeMatrix(frame, \"" + named + "\""),
                    "the window patch writes the named frame uniform " + named
                            + ": a draw's transform reaches every program reading the"
                            + " frame value (hunt L-E O-4)");
        }
        assertTrue(patch.contains("writeMatrix(record, OFF_MODEL_VIEW,"),
                "the per-draw model view no longer lands in its alias seat");
        assertTrue(patch.contains("writeMatrix(record, OFF_MODEL_VIEW_INVERSE,"),
                "the per-draw model view inverse no longer lands in its alias seat");
        assertTrue(patch.contains("writeNormalMatrix(record, OFF_NORMAL_MATRIX,"),
                "the per-draw normal matrix no longer lands in its alias seat");
        assertTrue(patch.contains("writeMatrix(record, OFF_PROJECTION,"),
                "the per-draw projection no longer lands in its alias seat");
        assertTrue(patch.contains("readMatrix(frame, \"shadowModelView\",")
                        && patch.contains("readMatrix(frame, \"gbufferModelViewInverse\"")
                        && patch.contains("readMatrix(frame, \"gbufferModelView\","),
                "the shadow composition no longer reads the frame block's named views");
    }

    // ------------------------------------------------------------ S-4

    @Test
    void theWindowDrawRecordStartsFromTheWindowsOwnStageSlice() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertTrue(executor.contains("nextWindowDraw(int slot, PackStageSlice stageSlice)"),
                "nextWindowDraw takes no stage slice: the record's source is fixed"
                        + " (hunt L-E S-4)");
        String draw = bodyBetween(executor,
                "WindowDraw nextWindowDraw(", "WindowStagingLease stageWindowVertices(");
        assertTrue(draw.contains("uniforms.stageSegment(slot, stageSlice)"),
                "the window record is not initialised from the window's stage segment");
        assertFalse(draw.contains("uniforms.slotSegment(slot)"),
                "the window record is still initialised from the gbuffer slot segment");
        String windows = source("org/soutalab/facet/vulkan/pack/PackLane2Windows.java");
        assertTrue(windows.contains("shadow ? PackStageSlice.SHADOW : PackStageSlice.GBUFFER"),
                "the windows do not ask for their own stage slice");
    }

    // ------------------------------------------------------------ D-5 capture supply

    // The capture seat's body extraction below keys on its current signature:
    // since final-form Step 4 it returns the capture's form (0 = not captured,
    // 1 = legacy, 2 = exclusive ring) instead of void, so the caller can keep a
    // ring-captured batch off the fixed path. The D-5 stamps it reads are the
    // same in both branches - the exclusive registration passes them to the
    // ring's SoA, the legacy one to the payload.

    @Test
    void theCaptureStampsTheDrawsOwnLightmapAndEntityId() throws IOException {
        String recorder = source("org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java");
        String capture = bodyBetween(recorder,
                "private int facet$captureLane2Input(", "private boolean facet$holdForCapture()");
        assertTrue(capture.contains("facet$lightmapForCapture()"),
                "the capture does not read the draw's captured light-map coordinate");
        assertTrue(capture.contains("facet$currentEntityId()"),
                "the capture does not read the open entity-id bracket");
        assertFalse(capture.contains("textureSampler, 0, constants"),
                "the capture payload still carries the hardcoded entity id 0 (hunt L-E D-5)");
        String model = source("org/soutalab/facet/vulkan/ModelReplay.java");
        assertTrue(model.contains("b.facet$currentEntityId()"),
                "the model capture does not read the funnel's entity-id bracket");
    }

    // ------------------------------------------------- currentRenderedItemId

    @Test
    void theCaptureStampsTheOpenRenderedItemBracket() throws IOException {
        String recorder = source("org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java");
        String capture = bodyBetween(recorder,
                "private int facet$captureLane2Input(", "private boolean facet$holdForCapture()");
        assertTrue(capture.contains("facet$currentRenderedItemId()"),
                "the capture does not read the open rendered-item bracket:"
                        + " currentRenderedItemId stays the frame constant -1");
        String backend = source("org/soutalab/facet/vulkan/FacetBackend.java");
        assertTrue(backend.contains("default void pushCurrentRenderedItemId(int itemId)")
                        && backend.contains("default void popCurrentRenderedItemId()"),
                "the backend carries no rendered-item bracket");
        String adapter = source("org/soutalab/facet/vulkan/VulkanBackendAdapter.java");
        assertTrue(adapter.contains("this.funnel.pushCurrentRenderedItemId(itemId)")
                        && adapter.contains("this.funnel.popCurrentRenderedItemId()"),
                "the adapter does not delegate the rendered-item bracket to the funnel");
    }

    @Test
    void theWindowPatchWritesThePayloadsRenderedItemId() throws IOException {
        String windows = source("org/soutalab/facet/vulkan/pack/PackLane2Windows.java");
        String patch = bodyBetween(windows,
                "private void patchUniforms(", "private void writeNormalMatrix(");
        // Zero-copy read migration (ffstep4-consumers-1208): the patch takes
        // the draw's facts as parameters; the caller sources the rendered
        // item id from the one-shot drawFacts snapshot (e266b resolveInputFacts,
        // same ring/payload stores). H5 (q-facet-v040-0892) unified the
        // two stores behind that view - inputRenderedItemId reads the ring
        // entry or the heap payload in place - so the payload branch and its
        // materialization are gone from the windows.
        assertTrue(patch.contains(
                        "writeInt(record, OFF_CURRENT_RENDERED_ITEM_ID, renderedItemId)"),
                "the window patch does not write the draw's captured rendered item id:"
                        + " the hand draws keep the frame block's -1");
        assertTrue(windows.contains("drawRenderedItemId = drawFacts.renderedItemId"),
                "the window draw does not source the rendered item id from the capture");
        assertFalse(windows.contains("session.payload("),
                "the window draw materializes a capture payload again:"
                        + " H5 removed every payload() consumer from the windows");
    }

    // ------------------------------------------------------- entity overlay

    /**
     * The hurt flash's supply chain, seat by seat: both capture seats read
     * the texture-environment combine constant into the draw constants'
     * overlay, the model seat no longer hands that constant over as the
     * draw's colour (the modulator's seat), and the window patch lands the
     * overlay in the record's entityColor field. Break any seat and a hurt
     * entity under a pack renders untinted while every other seat still
     * looks fed - the shape of the original report.
     */
    @Test
    void theHurtOverlayReachesTheDrawRecordsEntityColorSeat() throws IOException {
        String windows = source("org/soutalab/facet/vulkan/pack/PackLane2Windows.java");
        String patch = bodyBetween(windows,
                "private void patchUniforms(", "private void writeNormalMatrix(");
        assertTrue(patch.contains("writeVec4(record, OFF_ENTITY_COLOR,"),
                "the window patch never lands the overlay in the entityColor seat");
        // Zero-copy read migration (ffstep4-consumers-1208): the patch reads
        // the overlay off its constants parameter; the caller sources the
        // constants from the one-shot drawFacts snapshot (e266b resolveInputFacts,
        // same ring/payload stores). H5 (q-facet-v040-0892) unified
        // the two stores behind that view - inputConstants reads the ring
        // entry or the heap payload in place - so the payload branch and its
        // materialization are gone from the windows.
        assertTrue(patch.contains("constants.overlay()"),
                "the window patch does not read the captured overlay");
        assertTrue(windows.contains("srcConstants = drawFacts.constants"),
                "the window draw does not source the draw constants from the capture");
        assertFalse(windows.contains("session.payload("),
                "the window draw materializes a capture payload again:"
                        + " H5 removed every payload() consumer from the windows");
        String model = source("org/soutalab/facet/vulkan/ModelReplay.java");
        assertTrue(model.contains("lightmap, overlay"),
                "the model capture seat does not hand its combine over as the overlay");
        assertFalse(model.contains("? new float[]{combineColor[0], combineColor[1],"
                        + " combineColor[2], combineColor[3]}"),
                "the model capture seat is handing the combine over as the colour again");
        String recorder = source("org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java");
        String capture = bodyBetween(recorder,
                "private int facet$captureLane2Input(", "private boolean facet$holdForCapture()");
        assertTrue(capture.contains("NativeTextureEnvironment.current().combinedColor()"),
                "the immediate capture seat does not read the combine constant");
    }

    @Test
    void theCaptureLightmapReadCarriesNoStatistic() throws IOException {
        String readSide = source("org/soutalab/facet/vulkan/CopyReadSide.java");
        assertTrue(readSide.contains("facet$lightmapForCapture()"),
                "the statistics-free capture read is missing");
        int notes = readSide.split("noteLightmapFullBrightGroups\\(\\)", -1).length - 1;
        assertEquals(1, notes,
                "the full-bright group statistic is noted outside the group supply:"
                        + " a captured draw would be counted twice (hunt L-E D-5)");
    }


    // ------------------------------------------------------------ execution

    @Test
    void aliasSeatsArePerDrawFieldsAndNamedFrameUniformsAreNot() {
        for (String alias : new String[]{"iris_ModelViewMatrix", "iris_ModelViewMatrixInverse",
                "iris_NormalMatrix", "iris_ProjectionMatrix", "iris_ProjectionMatrixInverse",
                "currentRenderedItemId", "entityColor"}) {
            assertTrue(PackDrawData.isDrawField(alias),
                    "the per-draw alias seat is a record field: " + alias);
            assertEquals(PackDrawData.field(alias).offsetBytes(), PackDrawData.offsetOf(alias),
                    "the field table and the offset switch agree for " + alias);
        }
        for (String named : new String[]{"gbufferModelView", "gbufferModelViewInverse",
                "gbufferProjection", "gbufferProjectionInverse",
                "shadowModelView", "shadowModelViewInverse"}) {
            assertFalse(PackDrawData.isDrawField(named),
                    "a named frame uniform is never a per-draw record field (O-4): " + named);
            assertEquals(-1, PackDrawData.offsetOf(named),
                    "and has no record offset to write through: " + named);
        }
        assertFalse(PackDrawData.isDrawField(null), "null is not a draw field");
        assertEquals(-1, PackDrawData.offsetOf(null), "null has no record offset");
        assertEquals(-1, PackDrawData.offsetOf("noSuchUniform"), "unknown names have no offset");
    }

    @Test
    void recordFieldsAreDistinctAndFitTheStride() {
        boolean[] covered = new boolean[PackDrawData.STRIDE_BYTES];
        for (PackDrawData.Field field : PackDrawData.FIELDS) {
            assertTrue(field.offsetBytes() >= 0
                            && field.offsetBytes() + field.sizeBytes() <= PackDrawData.STRIDE_BYTES,
                    field.planName() + " fits the draw record stride");
            for (int i = field.offsetBytes(); i < field.offsetBytes() + field.sizeBytes(); i++) {
                assertFalse(covered[i],
                        field.planName() + " overlaps another field at byte " + i);
                covered[i] = true;
            }
        }
        assertEquals(9, PackDrawData.FIELDS.size(), "nine per-draw fields ride the record");
    }

    @Test
    void stageSlicesAreTheThreeDistinctStageViews() {
        assertEquals(3, PackStageSlice.values().length, "gbuffer, shadow and fullscreen slices");
        assertTrue(PackStageSlice.SHADOW != PackStageSlice.GBUFFER,
                "the shadow window's slice is not the gbuffer slice (S-4)");
        assertTrue(PackStageSlice.FULLSCREEN != PackStageSlice.GBUFFER
                        && PackStageSlice.FULLSCREEN != PackStageSlice.SHADOW,
                "the fullscreen slice is its own stage view");
    }
}
