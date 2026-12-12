package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The two silent publication drops the mirror-fallback slice left as remainders (DS census
 * Q1): the extra-slot publication's early return and the swapchain publication's argument
 * guard. Both dropped a publication with no counter and no name - the first while every
 * sibling refusal in its family names itself, the second while its caller reports the
 * publication as made.
 * <ul>
 *   <li>The pure decisions {@link Lane2ImmediateRecorder#facet$slotPublishRefusalReason} and
 *   {@link PresentSwapchain#facet$publishFrameTextureRefusal} are pinned over their truth
 *   tables, including the arm order (the source guard's own order) and the pass case.</li>
 *   <li>The wiring is pinned at both seats: the guards derive their reasons from the pure
 *   decisions, the counts are taken, the old silent guard forms are gone, and both tallies
 *   ride both verification lines beside {@code prepareDescriptorFailures}.</li>
 * </ul>
 * Whether a real modpack run exercises either refusal is a leg question; this test pins
 * only the decisions and the wiring.
 * <p>
 * Structural seats (per AGENTS.md): the wiring pins (guards deriving from the
 * pure decisions, tallies riding the verification lines) sit inside
 * device-bound methods with no device-free execution seat, so they stay by
 * source shape. The decisions themselves are executed exhaustively below.
 */
class SilentPublicationGuardsContractTest {

    private static final String ROOT = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";
    private static final String RECORDER = ROOT + "Lane2ImmediateRecorder.java";
    private static final String SWAPCHAIN = ROOT + "PresentSwapchain.java";
    private static final String DIAGNOSTICS = ROOT + "BackendDiagnostics.java";

    @Test
    void slotDecisionPassesForAnExtraSlotWithAnOffTarget() {
        assertNull(Lane2ImmediateRecorder.facet$slotPublishRefusalReason(true, 1),
                "an extra slot with a GL-less off-target present: the publication proceeds");
        assertNull(Lane2ImmediateRecorder.facet$slotPublishRefusalReason(true, 4),
                "any positive slot is an extra slot");
    }

    @Test
    void slotDecisionNamesANonpositiveSlot() {
        assertEquals("slot-nonpositive",
                Lane2ImmediateRecorder.facet$slotPublishRefusalReason(true, 0),
                "slot 0 is the slot-0 method's own case, not this one's");
        assertEquals("slot-nonpositive",
                Lane2ImmediateRecorder.facet$slotPublishRefusalReason(true, -2),
                "a negative slot is no slot at all");
    }

    @Test
    void slotDecisionNamesAMissingOffTargetFirst() {
        assertEquals("slot-offtarget-null",
                Lane2ImmediateRecorder.facet$slotPublishRefusalReason(false, 1),
                "no GL-less off-target: the chain pair the slot's image lives on does not exist");
        assertEquals("slot-offtarget-null",
                Lane2ImmediateRecorder.facet$slotPublishRefusalReason(false, 0),
                "the guard's own order: the missing target is named before the slot is judged");
    }

    @Test
    void publishDecisionPassesForAUsablePublication() {
        assertNull(PresentSwapchain.facet$publishFrameTextureRefusal(7, 0x1234L, 256, 256),
                "a named texture over a real image at a real extent: the publication proceeds");
    }

    @Test
    void publishDecisionNamesEachUnusableArgument() {
        assertEquals("name-zero",
                PresentSwapchain.facet$publishFrameTextureRefusal(0, 0x1234L, 256, 256),
                "name 0 is GL's no-texture; no door offers it");
        assertEquals("image-zero",
                PresentSwapchain.facet$publishFrameTextureRefusal(7, 0L, 256, 256),
                "both recorder doors refuse an image of 0 loudly before this guard");
        assertEquals("extent-nonpositive",
                PresentSwapchain.facet$publishFrameTextureRefusal(7, 0x1234L, 0, 256),
                "an unresolved extent resolved to an unsized target is a legitimate arrival");
        assertEquals("extent-nonpositive",
                PresentSwapchain.facet$publishFrameTextureRefusal(7, 0x1234L, 256, -1),
                "a negative height is as unusable as a zero width");
        assertEquals("name-zero",
                PresentSwapchain.facet$publishFrameTextureRefusal(0, 0L, 0, 0),
                "the guard's own order: the name is judged first");
    }

    @Test
    void slotDecisionIsExhaustiveOverItsTruthTable() {
        for (boolean hasOffTarget : new boolean[]{false, true}) {
            for (int slot = -3; slot <= 3; slot++) {
                String expected = !hasOffTarget ? "slot-offtarget-null"
                        : slot <= 0 ? "slot-nonpositive" : null;
                assertEquals(expected,
                        Lane2ImmediateRecorder.facet$slotPublishRefusalReason(hasOffTarget, slot),
                        "hasOffTarget=" + hasOffTarget + " slot=" + slot);
            }
        }
        assertNull(Lane2ImmediateRecorder.facet$slotPublishRefusalReason(
                true, Integer.MAX_VALUE), "the largest slot is still an extra slot");
        assertEquals("slot-nonpositive", Lane2ImmediateRecorder
                .facet$slotPublishRefusalReason(true, Integer.MIN_VALUE));
    }

    @Test
    void publishDecisionIsExhaustiveOverItsTruthTable() {
        for (int name : new int[]{0, 1, -1}) {
            for (long image : new long[]{0L, 1L, -1L}) {
                for (int width : new int[]{-1, 0, 1}) {
                    for (int height : new int[]{-1, 0, 1}) {
                        String expected = name == 0 ? "name-zero"
                                : image == 0L ? "image-zero"
                                : width <= 0 || height <= 0 ? "extent-nonpositive" : null;
                        assertEquals(expected, PresentSwapchain
                                        .facet$publishFrameTextureRefusal(name, image, width, height),
                                "name=" + name + " image=" + image
                                        + " extent=" + width + "x" + height);
                    }
                }
            }
        }
        assertNull(PresentSwapchain.facet$publishFrameTextureRefusal(
                Integer.MAX_VALUE, Long.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE),
                "extreme but usable arguments still publish");
    }

    @Test
    void slotGateDerivesCountsAndNamesItsRefusal() throws IOException {
        String recorder = read(RECORDER);
        assertTrue(recorder.contains("facet$slotPublishRefusalReason(offTarget != null, slot)"),
                "the extra-slot gate must derive its refusal from the pure decision");
        assertTrue(recorder.contains("this.slotPublishRefusals++"),
                "the extra-slot gate must count its refusals");
        assertFalse(recorder.contains("if (offTarget == null || slot <= 0)"),
                "the silent early return must not survive beside the counted form");
    }

    @Test
    void swapchainGuardDerivesAndReportsItsRefusal() throws IOException {
        String swapchain = read(SWAPCHAIN);
        assertTrue(swapchain.contains(
                        "facet$publishFrameTextureRefusal(glTextureName, image, width, height)"),
                "the swapchain guard must derive its refusal from the pure decision");
        assertTrue(swapchain.contains(
                        "funnel.facet$notePublishFrameTextureRefusal(glTextureName, image, width, height, refusal)"),
                "the swapchain guard must report the refusal to the recorder's tally");
        assertFalse(swapchain.contains(
                        "if (glTextureName == 0 || image == 0L || width <= 0 || height <= 0)"),
                "the silent argument guard must not survive beside the counted form");
        assertTrue(read(RECORDER).contains("FACET_PUBLISH_FRAME_TEXTURE_REFUSED"),
                "the note method must name the refusal in the log");
    }

    @Test
    void bothTalliesRideBothVerificationLines() throws IOException {
        String recorder = read(RECORDER);
        assertTrue(recorder.contains("slotPublishRefusals=\" + this.slotPublishRefusals"),
                "the recorder's verification line must carry the slot tally");
        assertTrue(recorder.contains(
                        "publishFrameTextureRefusals=\" + this.publishFrameTextureRefusals"),
                "the recorder's verification line must carry the swapchain tally");
        String diagnostics = read(DIAGNOSTICS);
        assertTrue(diagnostics.contains("slotPublishRefusals=\" + funnel.slotPublishRefusals"),
                "the backend verification line must carry the slot tally");
        assertTrue(diagnostics.contains(
                        "publishFrameTextureRefusals=\" + funnel.publishFrameTextureRefusals"),
                "the backend verification line must carry the swapchain tally");
    }

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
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
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }
}
