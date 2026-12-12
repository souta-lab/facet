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
 * The two remainders the Q1 silent-rows slice named and left as found: the depth twin's
 * argument guard and the registry's null-wrapper return under both publication methods.
 * <ul>
 *   <li>The pure decision {@link PresentSwapchain#facet$publishFrameDepthTextureRefusal}
 *   is pinned over its truth table, including the arm order (the source guard's own
 *   order) and the pass case. Every arm can only arrive past the recorder depth door's
 *   own loud refusals, so each is an internal inconsistency, counted as a refusal.</li>
 *   <li>The wiring is pinned at both seats: the depth guard derives its reason from the
 *   pure decision and reports it, the old silent guard form is gone, both null-wrapper
 *   returns report through the registry-refusal note, and both tallies ride both
 *   verification lines.</li>
 * </ul>
 * Whether a real modpack run exercises either refusal is a leg question; this test pins
 * only the decision and the wiring. The wiring pins are structural (the publication seats are
 * device-bound, per AGENTS.md); the execution half exhausts the pure decision's truth table.
 */
class SilentDepthPublicationContractTest {

    private static final String ROOT = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";
    private static final String RECORDER = ROOT + "Lane2ImmediateRecorder.java";
    private static final String SWAPCHAIN = ROOT + "PresentSwapchain.java";
    private static final String DIAGNOSTICS = ROOT + "BackendDiagnostics.java";

    @Test
    void depthDecisionPassesForAUsablePublication() {
        assertNull(PresentSwapchain.facet$publishFrameDepthTextureRefusal(
                        7, 0x1234L, 0x5678L, 0x20000000000L, 256, 256),
                "a named depth texture over a real image and view, under a synthesized key,"
                        + " at a real extent: the publication proceeds");
    }

    @Test
    void depthDecisionNamesEachUnusableArgument() {
        assertEquals("name-zero",
                PresentSwapchain.facet$publishFrameDepthTextureRefusal(
                        0, 0x1234L, 0x5678L, 0x20000000000L, 256, 256),
                "name 0 is GL's no-texture; both depth entries require a recorded identity"
                        + " or a store hit for the name");
        assertEquals("image-zero",
                PresentSwapchain.facet$publishFrameDepthTextureRefusal(
                        7, 0L, 0x5678L, 0x20000000000L, 256, 256),
                "the depth door refuses an image of 0 loudly before this guard");
        assertEquals("view-zero",
                PresentSwapchain.facet$publishFrameDepthTextureRefusal(
                        7, 0x1234L, 0L, 0x20000000000L, 256, 256),
                "the depth door refuses a view of 0 loudly before this guard");
        assertEquals("depthkey-zero",
                PresentSwapchain.facet$publishFrameDepthTextureRefusal(
                        7, 0x1234L, 0x5678L, 0L, 256, 256),
                "the door's key is rawColorTextureIdentity, a synthesized identity that is"
                        + " never zero - this arm is impossible by construction");
        assertEquals("extent-nonpositive",
                PresentSwapchain.facet$publishFrameDepthTextureRefusal(
                        7, 0x1234L, 0x5678L, 0x20000000000L, 0, 256),
                "the door checks the extent record exists, not its positivity; a nonpositive"
                        + " extent beside a live image is a store-record divergence");
        assertEquals("extent-nonpositive",
                PresentSwapchain.facet$publishFrameDepthTextureRefusal(
                        7, 0x1234L, 0x5678L, 0x20000000000L, 256, -1),
                "a negative height is as unusable as a zero width");
    }

    @Test
    void depthDecisionKeepsTheSourceGuardsArmOrder() {
        assertEquals("name-zero",
                PresentSwapchain.facet$publishFrameDepthTextureRefusal(0, 0L, 0L, 0L, 0, 0),
                "the guard's own order: the name is judged first");
        assertEquals("depthkey-zero",
                PresentSwapchain.facet$publishFrameDepthTextureRefusal(
                        7, 0x1234L, 0x5678L, 0L, 0, 0),
                "the guard's own order: the key is judged before the extent");
    }

    @Test
    void depthDecisionExhaustsEveryZeroCombinationInArmOrder() {
        String[] arms = {"name-zero", "image-zero", "view-zero", "depthkey-zero",
                "extent-nonpositive"};
        for (int mask = 0; mask < 32; mask++) {
            int name = (mask & 1) == 0 ? 7 : 0;
            long image = (mask & 2) == 0 ? 0x1234L : 0L;
            long view = (mask & 4) == 0 ? 0x5678L : 0L;
            long key = (mask & 8) == 0 ? 0x20000000000L : 0L;
            int width = (mask & 16) == 0 ? 256 : 0;
            String expected = null;
            for (int arm = 0; arm < arms.length; arm++) {
                if ((mask & (1 << arm)) != 0) {
                    expected = arms[arm];
                    break;
                }
            }
            assertEquals(expected, PresentSwapchain.facet$publishFrameDepthTextureRefusal(
                            name, image, view, key, width, 256),
                    "mask " + mask + " names its first failing arm");
        }
        // Negative handles and extents: only zero is refused for identities, any
        // nonpositive extent is refused, and a 1x1 publication passes.
        assertNull(PresentSwapchain.facet$publishFrameDepthTextureRefusal(
                -1, -1L, -1L, -1L, 1, 1));
        assertEquals("extent-nonpositive", PresentSwapchain.facet$publishFrameDepthTextureRefusal(
                7, 1L, 1L, 1L, -256, 256));
        assertEquals("extent-nonpositive", PresentSwapchain.facet$publishFrameDepthTextureRefusal(
                7, 1L, 1L, 1L, 256, Integer.MIN_VALUE));
        assertNull(PresentSwapchain.facet$publishFrameDepthTextureRefusal(
                Integer.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE,
                Integer.MAX_VALUE, Integer.MAX_VALUE));
    }

    @Test
    void depthGuardDerivesAndReportsItsRefusal() throws IOException {
        String swapchain = read(SWAPCHAIN);
        assertTrue(swapchain.contains(
                        "facet$publishFrameDepthTextureRefusal(glTextureName, image, view, depthKey, width, height)"),
                "the depth guard must derive its refusal from the pure decision");
        assertTrue(swapchain.contains(
                        "funnel.facet$notePublishFrameDepthTextureRefusal(glTextureName, image, width, height, refusal)"),
                "the depth guard must report the refusal to the recorder's tally");
        assertFalse(swapchain.contains(
                        "if (glTextureName == 0 || image == 0L || view == 0L || depthKey == 0L"
                                + " || width <= 0 || height <= 0)"),
                "the silent argument guard must not survive beside the counted form");
        assertTrue(read(RECORDER).contains("FACET_PUBLISH_FRAME_DEPTH_TEXTURE_REFUSED"),
                "the note method must name the refusal in the log");
    }

    @Test
    void registryRefusalsAreReportedUnderBothPublications() throws IOException {
        String swapchain = read(SWAPCHAIN);
        assertTrue(swapchain.contains(
                        "funnel.facet$notePublishRegistryRefusal(glTextureName, image, width, height, false)"),
                "the colour publication must report a null wrapper instead of returning in silence");
        assertTrue(swapchain.contains(
                        "funnel.facet$notePublishRegistryRefusal(glTextureName, image, width, height, true)"),
                "the depth publication must report a null wrapper instead of returning in silence");
        assertTrue(read(RECORDER).contains("FACET_PUBLISH_REGISTRY_REFUSED"),
                "the note method must name the refusal in the log");
    }

    @Test
    void bothTalliesRideBothVerificationLines() throws IOException {
        String recorder = read(RECORDER);
        assertTrue(recorder.contains(
                        "publishFrameDepthTextureRefusals=\" + this.publishFrameDepthTextureRefusals"),
                "the recorder's verification line must carry the depth-guard tally");
        assertTrue(recorder.contains("publishRegistryRefusals=\" + this.publishRegistryRefusals"),
                "the recorder's verification line must carry the registry tally");
        String diagnostics = read(DIAGNOSTICS);
        assertTrue(diagnostics.contains(
                        "publishFrameDepthTextureRefusals=\" + funnel.publishFrameDepthTextureRefusals"),
                "the backend verification line must carry the depth-guard tally");
        assertTrue(diagnostics.contains("publishRegistryRefusals=\" + funnel.publishRegistryRefusals"),
                "the backend verification line must carry the registry tally");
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
