package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Cache keys distinguish the frame's provisional and latched attachment formats. */
class ImmediateBranchPassKeyContractTest {
    private static final long PROVISIONAL_TARGET = Lane2ImmediateRecorder.facet$immediateTargetKey(
            org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM, 1, org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT_S8_UINT);
    private static final long CURRENT_TARGET = Lane2ImmediateRecorder.facet$immediateTargetKey(
            org.lwjgl.vulkan.VK10.VK_FORMAT_B8G8R8A8_UNORM, 1, org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT_S8_UINT);

    private static final String BACKEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";
    private static final String CONTEXT =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java";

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

    /** An entry built under one pass never answers under another, in any branch family. */
    @Test
    void anEntryBuiltUnderOnePassNeverAnswersUnderAnother() {
        long key = 123456789L;
        for (int format : new int[] {1, 2, 5}) {
            assertNotEquals(
                    Lane2ImmediateRecorder.facet$immediateBranchKey(format, key, PROVISIONAL_TARGET),
                    Lane2ImmediateRecorder.facet$immediateBranchKey(format, key, CURRENT_TARGET),
                    "format " + format + ": the provisional window's entry must not read as the"
                            + " latched pass' entry");
        }
    }

    /** The hit path is unchanged in shape: the same pass, format and state read the same entry. */
    @Test
    void theSamePassAndStateReadTheSameEntry() {
        long key = 987654321L;
        for (int format : new int[] {1, 2, 5}) {
            assertEquals(
                    Lane2ImmediateRecorder.facet$immediateBranchKey(format, key, CURRENT_TARGET),
                    Lane2ImmediateRecorder.facet$immediateBranchKey(format, key, CURRENT_TARGET));
        }
    }

    /** Folding the pass in must not merge states the state key kept apart. */
    @Test
    void differentStatesStaySeparatedUnderOnePass() {
        assertNotEquals(
                Lane2ImmediateRecorder.facet$immediateBranchKey(2, 111L, CURRENT_TARGET),
                Lane2ImmediateRecorder.facet$immediateBranchKey(2, 222L, CURRENT_TARGET));
    }

    /**
     * The fold runs under the line bit, saved and restored the way {@code facet$pipelineKey}
     * folds: a line batch keeps its flag (and its cache), a triangle batch never gains it.
     */
    @Test
    void theLineBitSurvivesThePassFold() {
        long line = 424242L | Lane2ImmediateRecorder.LINE_KEY_BIT;
        long foldedLine = Lane2ImmediateRecorder.facet$immediateBranchKey(1, line, CURRENT_TARGET);
        assertTrue((foldedLine & Lane2ImmediateRecorder.LINE_KEY_BIT) != 0,
                "a line batch's branch key keeps the line bit");
        long foldedTriangle = Lane2ImmediateRecorder.facet$immediateBranchKey(1, 424242L, CURRENT_TARGET);
        assertFalse((foldedTriangle & Lane2ImmediateRecorder.LINE_KEY_BIT) != 0,
                "a triangle batch's branch key never gains the line bit");
        assertNotEquals(foldedLine, foldedTriangle,
                "the line and triangle entries stay separate under one pass");
    }

    /** The target key packs and unpacks losslessly, field by field. */
    @Test
    void theTargetKeyPacksAndUnpacksLosslessly() {
        for (int colorCount = 1; colorCount <= 8; colorCount++) {
            long target = Lane2ImmediateRecorder.facet$immediateTargetKey(
                    44, colorCount, 126);
            assertEquals(44, Lane2ImmediateRecorder.facet$targetColorFormat(target));
            assertEquals(colorCount, Lane2ImmediateRecorder.facet$targetColorCount(target));
            assertEquals(126, Lane2ImmediateRecorder.facet$targetDepthFormat(target));
        }
        // Each field moves the key on its own: no field aliases another.
        long base = Lane2ImmediateRecorder.facet$immediateTargetKey(44, 1, 126);
        assertNotEquals(base, Lane2ImmediateRecorder.facet$immediateTargetKey(45, 1, 126));
        assertNotEquals(base, Lane2ImmediateRecorder.facet$immediateTargetKey(44, 2, 126));
        assertNotEquals(base, Lane2ImmediateRecorder.facet$immediateTargetKey(44, 1, 127));
        assertNotEquals(base, Lane2ImmediateRecorder.facet$immediateTargetKey(44, 1, 0),
                "a depthless target is a different pass from a depth target");
    }

    /** Every accept-path flag bit survives the fold, alone and combined, and none is invented. */
    @Test
    void everyFlagBitSurvivesThePassFold() {
        long[] flags = {Lane2ImmediateRecorder.LINE_KEY_BIT,
                Lane2ImmediateRecorder.POINT_KEY_BIT,
                Lane2ImmediateRecorder.ITEM_LIGHTMAP_KEY_BIT};
        for (int mask = 0; mask < 8; mask++) {
            long key = 424242L;
            for (int bit = 0; bit < flags.length; bit++) {
                if ((mask & (1 << bit)) != 0) {
                    key |= flags[bit];
                }
            }
            long folded = Lane2ImmediateRecorder.facet$immediateBranchKey(2, key, CURRENT_TARGET);
            assertEquals(key & Lane2ImmediateRecorder.KEY_FLAG_BITS,
                    folded & Lane2ImmediateRecorder.KEY_FLAG_BITS,
                    "flag mask " + mask + " must survive the fold exactly");
        }
    }

    /** The particle family's blend fold keeps it apart from the same key in another family. */
    @Test
    void theParticleFoldSeparatesFromOtherFamilies() {
        long key = 777001L;
        long particle = Lane2ImmediateRecorder.facet$immediateBranchKey(
                VulkanImmediateFormats.PARTICLE, key, CURRENT_TARGET);
        for (int format : new int[] {1, 2, 4, 8}) {
            assertNotEquals(particle,
                    Lane2ImmediateRecorder.facet$immediateBranchKey(format, key, CURRENT_TARGET),
                    "format " + format + " must not read the particle entry");
        }
        assertEquals(particle, Lane2ImmediateRecorder.facet$immediateBranchKey(
                VulkanImmediateFormats.PARTICLE, key, CURRENT_TARGET),
                "the particle fold is deterministic");
        assertNotEquals(particle, Lane2ImmediateRecorder.facet$immediateBranchKey(
                VulkanImmediateFormats.PARTICLE, key, PROVISIONAL_TARGET),
                "the particle entry is still pass-keyed");
    }

    /** The standard key follows the batch's lit bit and keeps its flag bits. */
    @Test
    void theStandardKeyFollowsLitAndFlags() throws Exception {
        Lane2ImmediateRecorder recorder = TestInstances.allocate(Lane2ImmediateRecorder.class);
        int[] litState = new int[16];
        litState[8] = 1;
        int[] unlitState = new int[16];
        long flagged = 12345L | Lane2ImmediateRecorder.LINE_KEY_BIT;
        // ITEM carries a normal: lit and unlit standards are different entries.
        long litStandard = recorder.facet$immediateStandardKey(4, flagged, litState);
        long unlitStandard = recorder.facet$immediateStandardKey(4, flagged, unlitState);
        assertNotEquals(litStandard, unlitStandard,
                "a lit batch must not be served the unlit standard (BH-29)");
        assertTrue((litStandard & Lane2ImmediateRecorder.LINE_KEY_BIT) != 0,
                "the standard key keeps the batch's flag bits");
        assertTrue((unlitStandard & Lane2ImmediateRecorder.LINE_KEY_BIT) != 0);
        // A family without a normal ignores the lit seat entirely.
        assertEquals(recorder.facet$immediateStandardKey(2, flagged, litState),
                recorder.facet$immediateStandardKey(2, flagged, unlitState),
                "a normal-less family's standard does not split on lighting");
        // A short state array cannot claim lit either.
        assertEquals(unlitStandard,
                recorder.facet$immediateStandardKey(4, flagged, new int[4]),
                "a truncated state reads as unlit, never throws");
    }

    /**
     * Every branch cache read - the resolver's exact read, its standard (fallback) read and the
     * synchronous build path - goes through the one pass-keyed shape, so no read can hand back
     * an entry another pass built.
     */
    @Test
    void everyBranchCacheReadUsesThePassKeyedShape() throws IOException {
        String source = read(BACKEND);
        assertTrue(source.contains("static long facet$immediateBranchKey(int format, long key, long targetKey)"),
                "the branch key takes the render pass");
        assertEquals(0, count(source, "facet$immediateBranchKey(format, key)"),
                "no two-argument branch key read remains");
        int resolve = source.indexOf("Object facet$resolveImmediatePipeline");
        int prewarm = source.indexOf("void facet$requestImmediatePipelinePrewarm", resolve);
        assertTrue(resolve >= 0 && prewarm > resolve, "the resolver body is present");
        String body = source.substring(resolve, prewarm);
        assertTrue(body.contains("long branchKey = facet$immediateBranchKey(format, key, targetKey);"),
                "the resolver's exact read is pass-keyed");
        assertTrue(body.contains("facet$immediateStandardKey(format, key, state), targetKey)"),
                "the resolver's standard (fallback) read is pass-keyed with the same shape");
    }

    /**
     * The instrument the verification leg reads (seat record section 6.3): the frame format
     * decision's move is printed once, from the one latch helper both latch paths route through,
     * so a leg can establish the session's latched format and whether a provisional window
     * existed at all.
     */
    @Test
    void theFormatMoveIsPrintedOnceAtTheLatch() throws IOException {
        String source = read(CONTEXT);
        assertEquals(1, count(source, "System.out.println(\"[Facet] FACET_FRAME_FORMAT_MOVED"),
                "the move is printed at exactly one site");
        assertEquals(1, count(source, "facet$latchFrameColorFormat(decided)"),
                "the decision's own latch routes through the helper");
        assertEquals(1, count(source, "facet$latchFrameColorFormat(format)"),
                "the frame target's note routes through the same helper");
        int helper = source.indexOf("private void facet$latchFrameColorFormat(int decided)");
        assertTrue(helper >= 0, "the latch helper is present");
        assertTrue(source.substring(helper, helper + 600).contains("FACET_FRAME_FORMAT_MOVED"),
                "the print sits inside the latch helper");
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
