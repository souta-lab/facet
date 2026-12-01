package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The batch-identity contract of NEON-PORTAL-B2-RULING-2026-11-30 section 4.2: inside
 * the animation batch {@code beginAnimationUploads} opened, the id that call was handed
 * is the authoritative filing name for {@code announceAnimatedUpload} - an interposed
 * binding change cannot move the patch to another texture's mirror - and outside a
 * batch the binding is the target, exactly as before. The recorder is constructed bare
 * (the batch bookkeeping under test precedes any device work) and its batch fields are
 * driven directly, the same state {@code beginAnimationUploads} leaves behind; the
 * registry side of the announce needs a live device and is not what this contract pins.
 * The batch pair itself lives on the recorder's texture-mirror coordinator since the
 * monolith split (Phase A4); the contract it pins is unchanged.
 */
class Lane2AnimationBatchContractTest {

    private static Lane2ImmediateRecorder recorderInBatch(int glTextureId) {
        Lane2ImmediateRecorder recorder = new Lane2ImmediateRecorder(null, null, null);
        recorder.textureMirrorCoordinator.animationBatchTexture = VulkanGlTexture.uncreatedForTest();
        recorder.textureMirrorCoordinator.animationBatchGlId = glTextureId;
        return recorder;
    }

    @Test
    void batchIdWinsOverAnInterposedBinding() {
        Lane2ImmediateRecorder recorder = recorderInBatch(13);
        // Inside the batch, a bindTexture2d(99) - on any unit - leaves the ledger
        // reading 99; the announce is still filed under the batch's atlas, 13.
        assertEquals(13, recorder.animationAnnounceTarget(99));
        assertEquals(13, recorder.animationAnnounceTarget(13));
        assertEquals(13, recorder.animationAnnounceTarget(0));
    }

    @Test
    void outsideABatchTheBindingIsTheTarget() {
        Lane2ImmediateRecorder recorder = new Lane2ImmediateRecorder(null, null, null);
        assertEquals(99, recorder.animationAnnounceTarget(99));
        assertEquals(13, recorder.animationAnnounceTarget(13));
    }

    @Test
    void aBatchTextureWithoutAnIdDoesNotAuthorise() {
        // The pair is set together by begin and cleared together by end; a texture
        // without its id (the pre-fix state shape) must not change the target.
        Lane2ImmediateRecorder recorder = new Lane2ImmediateRecorder(null, null, null);
        recorder.textureMirrorCoordinator.animationBatchTexture = VulkanGlTexture.uncreatedForTest();
        assertEquals(99, recorder.animationAnnounceTarget(99));
    }

    @Test
    void nestedBeginKeepsTheOuterBatchIdentity() {
        Lane2ImmediateRecorder recorder = recorderInBatch(13);
        VulkanGlTexture outer = recorder.textureMirrorCoordinator.animationBatchTexture;
        recorder.beginAnimationUploads(7);
        assertEquals(13, recorder.textureMirrorCoordinator.animationBatchGlId);
        assertEquals(outer, recorder.textureMirrorCoordinator.animationBatchTexture);
    }

    @Test
    void endClearsTheBatchIdentityAndTheBindingRulesAgain() {
        Lane2ImmediateRecorder recorder = recorderInBatch(13);
        recorder.endAnimationUploads();
        assertNull(recorder.textureMirrorCoordinator.animationBatchTexture);
        assertEquals(0, recorder.textureMirrorCoordinator.animationBatchGlId);
        // After the end, announces read the binding again.
        assertEquals(99, recorder.animationAnnounceTarget(99));
    }
}
