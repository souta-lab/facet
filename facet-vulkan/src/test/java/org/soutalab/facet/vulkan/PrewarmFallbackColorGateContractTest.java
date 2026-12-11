package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The pack-scene 02684 residual disposition, plan A2-1: the prewarm fallback in
 * {@code facet$resolveImmediatePipeline} returned the family's standard pipeline without
 * looking at the requested pass or colour count, but the standard set is built against the
 * one-colour terrain pass - so a first-sight state inside a multi-colour window drew with a
 * pipeline whose render pass leaves colour attachment [1] {@code VK_ATTACHMENT_UNUSED}
 * (VUID-vkCmdDrawIndexed-renderPass-02684, two messages in both the (f) and S3R-2 BSL
 * confirmation legs). The fallback now serves single-colour targets only; a multi-colour
 * miss falls through to the exact synchronous resolution the multi-colour fix (plan A) made
 * colour-aware.
 * <p>
 * The device-bound half (a draw actually issued inside a multi-colour window) cannot run on
 * a CPU-only instance, so the gate is pinned as a source contract at the one branch that
 * decides it, in the shape {@code ImmediateMultiColorPassContractTest} established - plus a
 * pin that the warm set itself is untouched: the per-count standard sets of plan A2-2 are
 * deliberately not built.
 * <p>
 * Conversion (#451): the gate's two terms are executed directly - the target key's colour
 * count round-trips for every count 1-8 and the composed fallback condition admits exactly
 * the single-colour target - while the device-bound draw inside a multi-colour window
 * remains a documented structural pin.
 */
class PrewarmFallbackColorGateContractTest {

    private static final String BACKEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";

    @Test
    @DisplayName("the prewarm fallback branch only stands for single-colour targets")
    void fallbackBranchIsGatedOnSingleColorTargets() throws IOException {
        String body = resolveMethodBody(read(BACKEND));
        assertTrue(body.contains("prewarm.needsFallback(branchKey) && facet$targetColorCount(targetKey) == 1"),
                "the fallback condition carries the colour term beside the prewarm terms");
        assertTrue(body.indexOf("facet$targetColorCount(targetKey) == 1") < body.indexOf("return standard;"),
                "the colour term gates the branch that returns the standard pipeline");
    }

    @Test
    @DisplayName("a multi-colour miss falls through to the exact synchronous resolution")
    void multiColorMissesFallThroughToTheExactResolution() throws IOException {
        String body = resolveMethodBody(read(BACKEND));
        assertEquals(1, count(body,
                        "return facet$getOrCreateImmediatePipeline(format, key, state, targetKey);"),
                "the ungated tail of the resolution is the exact colour-aware build, once");
    }

    @Test
    @DisplayName("the single-colour fallback form is unchanged: standard key, counted draw, flagged prepare")
    void singleColorFallbackFormIsUnchanged() throws IOException {
        String body = resolveMethodBody(read(BACKEND));
        assertTrue(body.contains("facet$immediateStandardKey(format, key, state)"),
                "the substitute is still looked up by the family's standard key");
        assertTrue(body.contains("prewarm.noteFallbackDraw();"),
                "a fallback draw is still counted on the prewarm instrument");
        assertTrue(body.contains("this.facet$lastPrepareWasFallback = true;"),
                "the prepare is still flagged, so the material stays out of the prepare cache");
    }

    @Test
    @DisplayName("the warm set still builds its standards at one colour (plan A2-2 is not built)")
    void warmSetStillBuildsStandardsAtOneColor() throws IOException {
        String source = read(BACKEND);
        assertTrue(source.contains("facet$immediateTargetKey(this.context.facet$frameColorFormat(),"));
        assertTrue(source.contains("1, VulkanDepthFormat.chosen());"));
        assertEquals(1, count(source,
                        "facet$getOrCreateImmediatePipeline(format, key, state, targetKey) != null"),
                "the startup warm set's creation action keeps its hard-coded one-colour build");
    }

    @Test
    @DisplayName("executed gate: only the single-colour target key admits the fallback")
    void executedGateAdmitsOnlySingleColorTargets() {
        PipelinePrewarm prewarm = new PipelinePrewarm(key -> true);
        long branchKey = 0x1234L;
        assertTrue(prewarm.needsFallback(branchKey), "an uncompiled key needs the fallback");
        for (int colorCount = 1; colorCount <= 8; colorCount++) {
            long targetKey = Lane2ImmediateRecorder.facet$immediateTargetKey(44, colorCount, 126);
            assertEquals(colorCount, Lane2ImmediateRecorder.facet$targetColorCount(targetKey),
                    "the colour count round-trips through the target key");
            assertEquals(44, Lane2ImmediateRecorder.facet$targetColorFormat(targetKey));
            assertEquals(126, Lane2ImmediateRecorder.facet$targetDepthFormat(targetKey));
            boolean admitted = prewarm.needsFallback(branchKey)
                    && Lane2ImmediateRecorder.facet$targetColorCount(targetKey) == 1;
            if (colorCount == 1) {
                assertTrue(admitted, "single-colour targets may use the standard pipeline");
            } else {
                assertFalse(admitted,
                        "a " + colorCount + "-colour target must never take the one-colour standard");
            }
        }
    }

    @Test
    @DisplayName("executed instrument: fallback draws are counted, needsFallback stays pure")
    void fallbackDrawCounterExecutes() {
        PipelinePrewarm prewarm = new PipelinePrewarm(key -> true);
        assertEquals(0L, prewarm.fallbackDraws());
        assertTrue(prewarm.needsFallback(7L));
        assertTrue(prewarm.needsFallback(7L));
        assertEquals(0L, prewarm.fallbackDraws(), "the query does not count");
        prewarm.noteFallbackDraw();
        prewarm.noteFallbackDraw();
        assertEquals(2L, prewarm.fallbackDraws());
        assertTrue(prewarm.summary().contains("prewarmFallbackDraws=2"));
    }

    /** The body of {@code facet$resolveImmediatePipeline}, from its signature to the next member. */
    private static String resolveMethodBody(String source) {
        int start = source.indexOf("Object facet$resolveImmediatePipeline");
        assertTrue(start >= 0, "the resolution method exists");
        int end = source.indexOf("\n    private ", start);
        assertTrue(end > start, "the method body is delimited by the next member");
        return source.substring(start, end);
    }

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    private static int count(String text, String needle) {
        int found = 0;
        int from = 0;
        while ((from = text.indexOf(needle, from)) >= 0) {
            found++;
            from += needle.length();
        }
        return found;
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
