package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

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
        assertTrue(patch.contains("writeMatrix(record, \"iris_ModelViewMatrix\""),
                "the per-draw model view no longer lands in its alias seat");
        assertTrue(patch.contains("writeMatrix(record, \"iris_ModelViewMatrixInverse\""),
                "the per-draw model view inverse no longer lands in its alias seat");
        assertTrue(patch.contains("writeNormalMatrix(record, \"iris_NormalMatrix\""),
                "the per-draw normal matrix no longer lands in its alias seat");
        assertTrue(patch.contains("writeMatrix(record, \"iris_ProjectionMatrix\""),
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

    @Test
    void theCaptureStampsTheDrawsOwnLightmapAndEntityId() throws IOException {
        String recorder = source("org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java");
        String capture = bodyBetween(recorder,
                "private void facet$captureLane2Input(", "private boolean facet$holdForCapture()");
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
                "private void facet$captureLane2Input(", "private boolean facet$holdForCapture()");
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
        assertTrue(patch.contains(
                        "writeInt(record, \"currentRenderedItemId\", payload.renderedItemId())"),
                "the window patch does not write the draw's captured rendered item id:"
                        + " the hand draws keep the frame block's -1");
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

}
