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
 * R-162: the republish half of the first-sample bootstrap.
 * The first-publication routes initialize a chain pair image before handing it to a sampler
 * ({@code initializeChainPairForSampling} for slot 0, {@code initializeExtraColorIfUndefined}
 * for the extra slots), but the two seats that <em>re</em>publish a name after its pair was
 * recreated - the stale-name prune and the chain-output sync in {@code PresentSwapchain} -
 * re-pointed the name at the fresh image and marked the new wrapper as a pair image without any
 * transition. A recreated pair is born in {@code UNDEFINED} and a pair wrapper's descriptor
 * declares {@code GENERAL}, so the first sample draw over the republished name tripped
 * VUID-vkCmdDraw-None-09600 - the startup-window residue (five hits on one handle while the
 * loading screen's own framebuffer pair was recreated ahead of any draw into it, on a jar whose
 * standard scenes were already clean).
 * <p>
 * Execution half (issue #451): the initialization rule is swept over every layout value, not
 * sampled. The wiring pins below are structural seats per AGENTS.md: call order inside the
 * republish seats is a device-bound shape no headless run can observe.
 * <p>
 * What these tests prove: the decision table of the initialization rule, and the wiring - both
 * republish seats run the bootstrap before they re-point the name, the extra-slot publication
 * seat falls back to the same bootstrap when it has no recording seat, and the first-publication
 * routes are unchanged. They prove nothing about a frame: a green test here is not evidence
 * that a leg samples a transitioned image (that reading belongs to a validation leg).
 */
class RepublishSamplingInitContractTest {

    @Test
    void anUntouchedPairImageNeedsTheBootstrap() {
        // The recreated pair's state: no submitted command buffer has ever transitioned the
        // fresh image, whatever slot of the pair it fills.
        assertTrue(GllessFrameTarget.facet$chainPairColorSamplingInitNeeded(
                        org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED),
                "an image born in UNDEFINED must be initialized before a sampler is handed it");
    }

    @Test
    void aTransitionedPairImageNeedsNoBootstrap() {
        // The republish of a living image: any recorded layout is proof a transition already
        // happened. The rule is equality with UNDEFINED, not "not GENERAL" - the steady state
        // (the pair's own GENERAL) pays no submission and records no barrier.
        assertFalse(GllessFrameTarget.facet$chainPairColorSamplingInitNeeded(
                        org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL),
                "the pair's resting layout is a transitioned image");
        assertFalse(GllessFrameTarget.facet$chainPairColorSamplingInitNeeded(
                        org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL),
                "an attached layout is a transitioned image");
        assertFalse(GllessFrameTarget.facet$chainPairColorSamplingInitNeeded(
                        org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL),
                "a mid-clear layout is still a transitioned image");
        assertFalse(GllessFrameTarget.facet$chainPairColorSamplingInitNeeded(
                        org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL),
                "a sampled layout is a transitioned image");
    }


    @Test
    void theRuleFiresForUndefinedAndNothingElse() {
        for (int layout = -64; layout <= 4096; layout++) {
            assertEquals(layout == org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED,
                    GllessFrameTarget.facet$chainPairColorSamplingInitNeeded(layout),
                    "layout " + layout + " needs the bootstrap exactly when it is UNDEFINED");
        }
        assertFalse(GllessFrameTarget.facet$chainPairColorSamplingInitNeeded(Integer.MAX_VALUE));
        assertFalse(GllessFrameTarget.facet$chainPairColorSamplingInitNeeded(Integer.MIN_VALUE));
    }

    @Test
    void theRuleIsPureAndRepeatable() {
        for (int i = 0; i < 100; i++) {
            assertTrue(GllessFrameTarget.facet$chainPairColorSamplingInitNeeded(
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED));
            assertFalse(GllessFrameTarget.facet$chainPairColorSamplingInitNeeded(
                    org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL));
        }
    }

    /** The slot-wise bootstrap is guarded by the rule and completes its own submission. */
    @Test
    void theBootstrapIsGuardedByTheRuleAndSubmitsOnItsOwn() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GllessFrameTarget.java"));
        int method = source.indexOf("public void initializeChainPairColorForSampling(long identity, int slot) {");
        assertTrue(method >= 0, "the slot-wise bootstrap is a frame target method");
        int methodEnd = source.indexOf("\n    }", method);
        assertTrue(methodEnd > method, "the bootstrap body is delimited");
        String body = source.substring(method, methodEnd);
        assertTrue(body.contains("initializeChainPairForSampling(identity);"),
                "slot 0 delegates to the established first-publication bootstrap");
        int guard = body.indexOf("facet$chainPairColorSamplingInitNeeded(pair.extraColorLayoutAt(slot))");
        assertTrue(guard >= 0, "the extra-slot guard is the pinned rule, read from the tracked layout");
        int begin = body.indexOf("this.context.beginCommands()");
        assertTrue(begin > guard,
                "the guard stands before any submission: a transitioned image records nothing");
        assertTrue(body.contains("initializeExtraColorIfUndefined(identity, slot, command);"),
                "the extra slot's transition is the established in-buffer initialization, re-seated");
        assertTrue(body.contains(
                        "this.context.endCommands(command, \"initialize recreated framebuffer slot before republish\")"),
                "the bootstrap's submission completes before the caller republishes");
    }

    /** The prune republishes a recreated pair's name only after the bootstrap. */
    @Test
    void thePruneInitializesBeforeItRepublishes() throws IOException {
        String source = presentSource();
        int method = source.indexOf("void facet$pruneStalePublishedNames() {");
        assertTrue(method >= 0, "the prune is present");
        int methodEnd = source.indexOf("\n    }", method);
        assertTrue(methodEnd > method, "the prune body is delimited");
        String body = source.substring(method, methodEnd);
        int init = body.indexOf("offTarget.initializeChainPairColorForSampling(owner,");
        assertTrue(init >= 0, "the prune runs the bootstrap for the name's owner and slot");
        int publish = body.indexOf("publishExternalImage(name, live,");
        assertTrue(publish > init,
                "the bootstrap completes before the name is re-pointed at the fresh image");
        assertEquals(1, body.split("initializeChainPairColorForSampling", -1).length - 1,
                "one bootstrap call in the prune: the colour republish (the depth republish "
                        + "already refuses an UNDEFINED image instead)");
    }

    /** The chain-output sync follows the same discipline when it follows a recreation. */
    @Test
    void theSyncInitializesBeforeItRepublishes() throws IOException {
        String source = presentSource();
        int method = source.indexOf("void facet$syncPublishedChainOutput(long identity, long chainPairColorImage) {");
        assertTrue(method >= 0, "the sync is present");
        int methodEnd = source.indexOf("\n    }", method);
        assertTrue(methodEnd > method, "the sync body is delimited");
        String body = source.substring(method, methodEnd);
        int init = body.indexOf("liveTarget.initializeChainPairColorForSampling(identity, nameSlot);");
        assertTrue(init >= 0, "the sync runs the bootstrap for the identity and the name's slot");
        int publish = body.indexOf("publishExternalImage(name,");
        assertTrue(publish > init,
                "the bootstrap completes before the name follows the recreated pair");
        assertTrue(body.indexOf("republished.notePairImage(true);") > publish,
                "the republished wrapper is still marked as a pair image, after the bootstrap");
        assertEquals(2, source.split("initializeChainPairColorForSampling", -1).length - 1,
                "two bootstrap call sites in the present path: the prune and the sync");
    }

    /** The first-publication routes keep their established bootstraps, and the slot seat falls back. */
    @Test
    void theFirstPublicationRoutesAreUnchangedAndTheSlotSeatFallsBack() throws IOException {
        String source = recorderSource();
        int branch = source.indexOf("if (\"chain-pair\".equals(route)) {");
        assertTrue(branch >= 0, "the chain-pair publication branch is present");
        int branchEnd = source.indexOf("this.owner.facet$publishFrameTexture", branch);
        assertTrue(branchEnd > branch, "the branch publishes at its end");
        String body = source.substring(branch, branchEnd);
        assertTrue(body.contains("offTarget.initializeChainPairForSampling(identity);"),
                "the first publication still initializes slot 0 before publishing");

        int seat = source.indexOf("boolean facet$publishFramebufferColorTextureAt(");
        assertTrue(seat >= 0, "the extra-slot publication seat is present");
        int seatEnd = source.indexOf("\n    }", seat);
        assertTrue(seatEnd > seat, "the seat body is delimited");
        String seatBody = source.substring(seat, seatEnd);
        int inBuffer = seatBody.indexOf(
                "offTarget.initializeExtraColorIfUndefined(identity, slot, this.frame.commandBuffer);");
        assertTrue(inBuffer >= 0,
                "the seat still initializes into the frame's command buffer when it has a recording seat");
        int fallback = seatBody.indexOf("offTarget.initializeChainPairColorForSampling(identity, slot);");
        assertTrue(fallback > inBuffer,
                "with no recording seat the seat falls back to the own-submission bootstrap "
                        + "instead of publishing over an untouched slot");
        assertTrue(seatBody.contains("} else if (image != 0L && view != 0L) {"),
                "the fallback stands only where an image exists to publish");
        assertEquals(1, source.split("initializeChainPairColorForSampling", -1).length - 1,
                "one bootstrap call site in the recorder: the slot seat's fallback");
    }

    private static String presentSource() throws IOException {
        return Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java"));
    }

    private static String recorderSource() throws IOException {
        return Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java"));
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
