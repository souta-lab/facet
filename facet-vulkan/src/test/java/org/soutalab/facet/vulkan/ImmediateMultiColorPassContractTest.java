package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Immediate pipeline preparation and blend state follow the target's dynamic attachment signature.
 * <p>
 * The prepare/dispatch wiring pins are structural (they sit inside device-bound recording paths with
 * no device-free seat, per AGENTS.md); the execution half drives the colour fold and the target-key
 * packing directly over their full input ranges.
 */
class ImmediateMultiColorPassContractTest {

    private static final String BACKEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";
    private static final String HOST =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateRecordsPipelines.java";
    private static final String[] PIPELINE_CLASSES = {
            "VulkanImmediateColourRecordsPipeline", "VulkanImmediateTextureRecordsPipeline",
            "VulkanImmediateBlockRecordsPipeline", "VulkanImmediateItemRecordsPipeline",
            "VulkanImmediateParticleRecordsPipeline"};

    @Test
    @DisplayName("the colour fold is the identity at one colour, for plain and line keys alike")
    void colorFoldIsIdentityAtOneColor() {
        long key = 0x1234_5678_9ABL;
        long lineKey = key | Lane2ImmediateRecorder.LINE_KEY_BIT;
        assertEquals(key, Lane2ImmediateRecorder.facet$pipelineColorKey(key, 1));
        assertEquals(key, Lane2ImmediateRecorder.facet$pipelineColorKey(key, 0),
                "an unrecorded count reads as one colour, never as a distinct key");
        assertEquals(lineKey, Lane2ImmediateRecorder.facet$pipelineColorKey(lineKey, 1));
    }

    @Test
    @DisplayName("the colour fold separates counts and keeps the line bit on its own side of the fold")
    void colorFoldSeparatesCountsAndPreservesTheLineBit() {
        long key = 0x1234_5678_9ABL;
        long two = Lane2ImmediateRecorder.facet$pipelineColorKey(key, 2);
        long three = Lane2ImmediateRecorder.facet$pipelineColorKey(key, 3);
        assertNotEquals(key, two, "a two-colour target must not share the one-colour key");
        assertNotEquals(two, three);
        assertEquals(two, Lane2ImmediateRecorder.facet$pipelineColorKey(key, 2), "the fold is stable");
        assertEquals(0L, two & Lane2ImmediateRecorder.LINE_KEY_BIT,
                "the fold must not set the line flag on a triangle batch");
        long lineKey = key | Lane2ImmediateRecorder.LINE_KEY_BIT;
        long foldedLine = Lane2ImmediateRecorder.facet$pipelineColorKey(lineKey, 2);
        assertEquals(Lane2ImmediateRecorder.LINE_KEY_BIT, foldedLine & Lane2ImmediateRecorder.LINE_KEY_BIT,
                "the fold must not clear the line flag on a line batch");
        assertNotEquals(two, foldedLine, "a line batch and a triangle batch stay apart at any count");
    }

    @Test
    @DisplayName("the colour fold composes with the class fold instead of replacing it")
    void colorFoldComposesWithTheClassFold() {
        long key = 0x1234_5678_9ABL;
        long classOnly = Lane2ImmediateRecorder.facet$pipelineKey(key, 1);
        long classAndColor = Lane2ImmediateRecorder.facet$pipelineColorKey(classOnly, 2);
        assertNotEquals(classOnly, classAndColor);
        assertNotEquals(Lane2ImmediateRecorder.facet$pipelineColorKey(key, 2), classAndColor,
                "class and count are separate axes of the same key");
    }

    @Test
    @DisplayName("prepare reads the count from the mod-program source and folds it into the key")
    void prepareReadsAndFoldsTheTargetColorCount() throws IOException {
        String source = read(BACKEND);
        assertTrue(source.contains("int targetColors = facet$currentTargetColors();"),
                "the count comes from the publication record, the same source mod programs read");
        assertTrue(source.contains("facet$pipelineColorKey(facet$pipelineKey(key, pairClass.ordinal()),"),
                "the count folds into the effective key beside the class, before any family cache sees it");
    }

    @Test
    void targetSignatureKeysPreparationAndPipelineResolution() throws IOException {
        String source = read(BACKEND);
        assertTrue(source.contains("facet$immediateTargetKey(pairClass.vkFormat(), targetColors, VulkanDepthFormat.chosen())"));
        assertTrue(source.contains("facet$prepareCacheHit(entry, targetKey,"));
        assertTrue(source.contains("facet$resolveImmediatePipeline(format, key, state, targetKey)"));
    }

    @Test
    @DisplayName("every immediate pipeline class replicates its blend state per colour attachment")
    void everyImmediateClassReplicatesItsBlendState() throws IOException {
        for (String name : PIPELINE_CLASSES) {
            String source = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/"
                    + name + ".java");
            assertEquals(1, count(source, "int blendCount = Math.max(1, this.colorAttachments);"),
                    name + ": the blend count is the pipeline's colour attachment count");
            assertEquals(1, count(source, "VkPipelineColorBlendAttachmentState.calloc(blendCount, stack)"),
                    name + ": the blend attachment buffer is sized by that count");
            assertEquals(0, count(source, "VkPipelineColorBlendAttachmentState.calloc(1, stack)"),
                    name + ": no fixed one-attachment blend state remains");
            assertTrue(source.contains("this.colorFormat, blendCount, this.depthFormat).address()"),
                    name + ": the dynamic attachment declaration matches the blend attachment count");
            assertTrue(source.contains("public int facet$colorAttachments()"),
                    name + ": the count is readable, so a record-reading twin can inherit it");
        }
    }

    @Test
    @DisplayName("the twins receive the colour count as a creation argument from the host dispatch")
    void twinsReceiveTheColorCountFromTheDispatch() throws IOException {
        // Stage 5 stage 6: there is no source pipeline to inherit from - the twins are the
        // only forms, and the host's creation dispatch hands every family the prepare's
        // target colour count as a creation argument, beside the record store's layout.
        String host = read(HOST);
        assertTrue(count(host, "recordsLayout, targetColors") >= 4,
                "the texture, item, block and colour factories all receive the count");
        assertTrue(host.contains("facet$recordsParticlePipeline(format, key, targetKey,"),
                "the particle family receives it through its dedicated accessor");
    }

    @Test
    @DisplayName("the colour fold separates every count and preserves flags for any base key")
    void colorFoldSeparatesEveryCountForAnyKey() {
        long[] keys = {0L, 1L, 0x1234_5678_9ABL, -1L, Long.MIN_VALUE,
                Lane2ImmediateRecorder.LINE_KEY_BIT, 0x7FFF_FFFF_FFFF_FFFFL};
        for (long key : keys) {
            java.util.Set<Long> seen = new java.util.HashSet<>();
            seen.add(Lane2ImmediateRecorder.facet$pipelineColorKey(key, 1));
            for (int count = 2; count <= 8; count++) {
                long folded = Lane2ImmediateRecorder.facet$pipelineColorKey(key, count);
                assertTrue(seen.add(folded),
                        "count " + count + " must not collide for key " + key);
                assertEquals(key & Lane2ImmediateRecorder.LINE_KEY_BIT,
                        folded & Lane2ImmediateRecorder.LINE_KEY_BIT,
                        "the line flag survives the fold at count " + count);
            }
            assertEquals(key, Lane2ImmediateRecorder.facet$pipelineColorKey(key, -3),
                    "a negative count reads as one colour, like zero");
        }
    }

    @Test
    @DisplayName("the target key packs and unpacks format, count and depth without cross-talk")
    void targetKeyRoundTripsEveryField() {
        int[] formats = {0, 37, 44, 97, Integer.MAX_VALUE, -1};
        int[] depths = {0, 124, 126, 130, 65535};
        for (int format : formats) {
            for (int depth : depths) {
                for (int count = 0; count <= 8; count++) {
                    long key = Lane2ImmediateRecorder.facet$immediateTargetKey(format, count, depth);
                    assertEquals(format, Lane2ImmediateRecorder.facet$targetColorFormat(key));
                    assertEquals(count, Lane2ImmediateRecorder.facet$targetColorCount(key));
                    assertEquals(depth, Lane2ImmediateRecorder.facet$targetDepthFormat(key));
                }
            }
        }
        assertNotEquals(Lane2ImmediateRecorder.facet$immediateTargetKey(44, 1, 126),
                Lane2ImmediateRecorder.facet$immediateTargetKey(44, 2, 126),
                "a two-colour target is a different preparation signature");
    }

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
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
