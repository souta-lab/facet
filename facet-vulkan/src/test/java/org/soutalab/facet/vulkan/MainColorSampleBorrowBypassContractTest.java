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
 * Blackness fix A: main-colour sampling against the Stage 1 present borrow.
 * The borrowed swapchain image is created without SAMPLED usage, and the
 * borrow bypass conditions originally covered only shader packs, adopted
 * post chains (ShaderGroup) and readbacks - so a chain that samples the
 * frame colour through {@code ModPrograms} (GTCEu's bloom) was handed the
 * borrowed image as a sampler input, and its blend-off pass into main
 * composited undefined content over the drawn world (VUID 00337/09600,
 * world-frame black fractions of 0.81-0.84 on the NH and SuSy legs).
 * The fix has three parts, and these contracts pin each one: the
 * publication entry for the {@code "frame-image"} route notes the demand
 * on a backend latch and refuses the one publication while a borrow is
 * live; the borrow decision bypasses on the latch from the next frame on;
 * and a mod-program pass into main is refused by the immediate path on
 * every frame - the closed frame included - whose inputs that frame are
 * only the chain's cleared intermediates. (That refusal used to sit in
 * the ModPrograms prepare; since its retirement in ruling step 5 the
 * offer site refuses any batch with a program bound, so the closed
 * frame's pass is refused by construction.) The publication, borrow-decision and offer
 * seats are device-bound, so their wiring pins remain structural per AGENTS.md; the latch
 * fields and the provenance scope below execute directly.
 */
class MainColorSampleBorrowBypassContractTest {

    /** The frame-image route notes the sampling demand and closes the live-borrow frame. */
    @Test
    void theFrameImageRouteNotesTheDemandAndClosesOverALiveBorrow() throws IOException {
        String source = backendSource();
        int branch = source.indexOf("if (\"frame-image\".equals(route)) {");
        assertTrue(branch >= 0, "the frame-image publication branch is present");
        int branchEnd = source.indexOf("image = this.frameTarget.colorImage();", branch);
        assertTrue(branchEnd > branch, "the branch resolves the frame image after the closure");
        String body = source.substring(branch, branchEnd);
        assertTrue(body.contains("this.mainColorSampled = true;"),
                "the route notes the main-sampling demand on the backend latch");
        assertTrue(body.contains("hasLivePresentBorrow()"),
                "the closure is conditioned on a live present borrow");
        int closed = body.indexOf("this.mainColorSampledBorrowClosedFrame = this.frame.frameId;");
        assertTrue(closed >= 0, "the closure records the frame it closed");
        assertTrue(body.indexOf("return false;", closed) > closed,
                "the publication is refused on the closed frame, after recording it");
    }

    /** The latch and the closed frame each have exactly one setting site: no path sets them halfway. */
    @Test
    void theLatchAndTheClosureEachHaveOneSettingSite() throws IOException {
        String source = backendSource();
        assertTrue(source.contains("boolean mainColorSampled;"),
                "the latch is a backend field beside the post chain executor");
        assertTrue(source.contains("long mainColorSampledBorrowClosedFrame = Long.MIN_VALUE;"),
                "the closed frame starts at the no-frame sentinel");
        assertEquals(1, source.split("this\\.mainColorSampled = true;", -1).length - 1,
                "one site notes the demand: the frame-image publication route");
        assertEquals(1, source.split("this\\.mainColorSampledBorrowClosedFrame = this\\.frame\\.frameId;", -1).length - 1,
                "one site records a closed frame: the live-borrow refusal in the same route");
    }

    /** The borrow decision bypasses on the latch, after the pre-existing conditions. */
    @Test
    void theBorrowDecisionBypassesOnTheLatch() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java"));
        int readback = source.indexOf("facet$noteBorrowBypass(\"readback\")");
        assertTrue(readback >= 0, "the readback bypass condition is present");
        int condition = source.indexOf("if (funnel.mainColorSampled) {");
        assertTrue(condition > readback,
                "the main-sampled condition follows the pre-existing bypass conditions");
        int noted = source.indexOf("facet$noteBorrowBypass(\"main-sampled\")", condition);
        assertTrue(noted > condition, "the bypass is noted under the main-sampled reason");
    }

    /**
     * A batch with a program bound is refused at the offer site, on the closed frame too -
     * scoped by provenance (audit #37 A中-1, ruling #19233): immediate batches and a mod's own
     * retained buffers are refused; the game's own retained buffers are served natively, so the
     * gate is no longer every program-bound batch.
     */
    @Test
    void theOfferSiteRefusesProgramBoundBatchesScopedByProvenance() throws IOException {
        String source = backendSource();
        assertTrue(source.contains("facet$recordCustomProgramRefusal(boundProgram, formatId, boundTexture)"),
                "the refusal is recorded at the offer site");
        assertTrue(source.contains(
                "if (boundProgram != 0 && (retained == null || retained.provenance() == DrawProvenance.MOD)) {"),
                "the refusal gates on a bound program, scoped to Lane 3's own batches by provenance");
        assertFalse(source.contains("facet$modPrepared"),
                "the retired ModPrograms prepare no longer sits in the draw path");
        assertFalse(source.contains("this.modPrograms"),
                "the ModPrograms seat itself is gone from the backend");
    }

    private static String backendSource() throws IOException {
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

    @Test
    void theLatchFieldsCarryTheDemandAndClosedFrame() throws Exception {
        Lane2ImmediateRecorder recorder = TestInstances.allocate(Lane2ImmediateRecorder.class);
        java.lang.reflect.Field latch = Lane2ImmediateRecorder.class
                .getDeclaredField("mainColorSampled");
        latch.setAccessible(true);
        java.lang.reflect.Field closed = Lane2ImmediateRecorder.class
                .getDeclaredField("mainColorSampledBorrowClosedFrame");
        closed.setAccessible(true);
        assertEquals(boolean.class, latch.getType(), "the demand latch is a plain boolean");
        assertEquals(long.class, closed.getType(), "the closed frame is a frame id");
        assertFalse(latch.getBoolean(recorder), "no demand noted yet");
        latch.setBoolean(recorder, true);
        closed.setLong(recorder, 4242L);
        assertTrue(latch.getBoolean(recorder), "the noted demand reads back for the borrow decision");
        assertEquals(4242L, closed.getLong(recorder),
                "the closed frame reads back for the refusal");
    }

    @Test
    void provenanceScopesTheRefusalToModBuffers() {
        assertEquals(3, DrawProvenance.values().length,
                "exactly vanilla, mod and unknown provenance exist");
        assertTrue(DrawProvenance.MOD != DrawProvenance.VANILLA,
                "a mod buffer is not the game's own buffer");
        assertTrue(DrawProvenance.UNKNOWN != DrawProvenance.MOD,
                "unclassifiable buffers take the vanilla-safe side, not the refusal side");
        for (DrawProvenance provenance : DrawProvenance.values()) {
            assertEquals(provenance, DrawProvenance.valueOf(provenance.name()),
                    provenance + " round-trips by name");
        }
    }
}
