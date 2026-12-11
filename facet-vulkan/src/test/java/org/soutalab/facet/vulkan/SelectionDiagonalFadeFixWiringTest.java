package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source contracts for the fade-out remedy (R-134): the rule lives in
 * {@link TopologyIndexEmitter}'s alpha-aware expansion, and every seat that turns a line
 * strip/loop into segments must run it with the same alpha bytes, or the seats disagree on
 * the segment set and a group draws differently depending on the form that issues it. The
 * seats are device-bound methods, so - like {@link LineStreamDumpWiringTest} - these pins are
 * by source shape: the accept count reads the offered block's alphas at the layout's offset,
 * the mesh append reserves and writes by that same count, the retained build applies the
 * rule to its source, and the non-quad re-expansion reads the group's own layout.
 * The rule itself and the layout alpha offsets are executed below; the
 * device-bound seat wiring remains a structural source pin per AGENTS.md.
 */
class SelectionDiagonalFadeFixWiringTest {

    private static final String RECORDER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";
    private static final String MESH =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDynamicMesh.java";
    private static final String CACHE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/RetainedGeometryCache.java";
    private static final String EMITTER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/batch/NonQuadImmediateEmitter.java";

    private static String read(String repoRelative) throws IOException {
        // Whitespace-collapsed, so a pin survives a call being wrapped across lines.
        return Files.readString(findRepoFile(repoRelative)).replaceAll("\\s+", " ");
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
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }

    @Test
    void alphaOffsetsMatchTheLayouts() {
        assertEquals(15, VulkanImmediateFormats.alphaOffset(VulkanImmediateFormats.POSITION_COLOR));
        assertEquals(15, VulkanImmediateFormats.alphaOffset(VulkanImmediateFormats.BLOCK));
        assertEquals(15, VulkanImmediateFormats.alphaOffset(VulkanImmediateFormats.ITEM));
        assertEquals(15,
                VulkanImmediateFormats.alphaOffset(VulkanImmediateFormats.POSITION_COLOR_TEXGEN));
        assertEquals(23, VulkanImmediateFormats.alphaOffset(VulkanImmediateFormats.POSITION_TEX_COLOR));
        assertEquals(23, VulkanImmediateFormats.alphaOffset(VulkanImmediateFormats.PARTICLE));
        assertEquals(23, VulkanImmediateFormats.alphaOffset(
                VulkanImmediateFormats.POSITION_TEX_COLOR_NORMAL));
        // Layouts with no colour element cannot fade.
        assertEquals(-1, VulkanImmediateFormats.alphaOffset(VulkanImmediateFormats.POSITION));
        assertEquals(-1, VulkanImmediateFormats.alphaOffset(VulkanImmediateFormats.POSITION_TEX));
        assertEquals(-1, VulkanImmediateFormats.alphaOffset(999));
    }

    @Test
    void nativeAlphaReadsTheOfferedBlockAtTheLayoutOffset() {
        int stride = 16;
        int offset = VulkanImmediateFormats.alphaOffset(VulkanImmediateFormats.POSITION_COLOR);
        ByteBuffer block = MemoryUtil.memAlloc(stride * 4);
        try {
            int[] alphas = {0, 102, 102, 0};
            for (int i = 0; i < alphas.length; i++) {
                block.put(i * stride + offset, (byte) alphas[i]);
            }
            TopologyIndexEmitter.VertexAlpha alpha = TopologyIndexEmitter.nativeAlpha(
                    MemoryUtil.memAddress(block), stride, offset);
            for (int i = 0; i < alphas.length; i++) {
                assertEquals(alphas[i], alpha.alphaAt(i));
            }
            // Strip 0->102 (fade-in, kept), 102->102 (kept), 102->0 (fade-out, dropped).
            assertEquals(4, TopologyIndexEmitter.indexCount(GL11.GL_LINE_STRIP, 4, alpha));
            // Loop adds the closing 0->0 segment, which is kept: one more segment.
            assertEquals(6, TopologyIndexEmitter.indexCount(GL11.GL_LINE_LOOP, 4, alpha));
            // Non-line modes and a null alpha keep the classic count.
            assertEquals(TopologyIndexEmitter.indexCount(GL11.GL_LINES, 4),
                    TopologyIndexEmitter.indexCount(GL11.GL_LINES, 4, alpha));
            assertEquals(TopologyIndexEmitter.indexCount(GL11.GL_LINE_STRIP, 4),
                    TopologyIndexEmitter.indexCount(GL11.GL_LINE_STRIP, 4, null));
        } finally {
            MemoryUtil.memFree(block);
        }
    }

    @Test
    void writtenIndicesDropOnlyTheFadeOutSegment() {
        int[] alphas = {102, 102, 0, 102, 102};
        TopologyIndexEmitter.VertexAlpha alpha = i -> alphas[i];
        int count = TopologyIndexEmitter.indexCount(GL11.GL_LINE_STRIP, alphas.length, alpha);
        assertEquals(6, count);
        ByteBuffer dst = MemoryUtil.memAlloc(count * Integer.BYTES);
        try {
            int written = TopologyIndexEmitter.writeIndices(
                    GL11.GL_LINE_STRIP, alphas.length, 10, MemoryUtil.memAddress(dst), alpha);
            assertEquals(count, written);
            int[] indices = new int[count];
            for (int i = 0; i < count; i++) {
                indices[i] = dst.getInt(i * Integer.BYTES);
            }
            // 10-11 kept, 11-12 fade-out dropped, 12-13 fade-in kept, 13-14 kept.
            assertArrayEquals(new int[] {10, 11, 12, 13, 13, 14}, indices);
        } finally {
            MemoryUtil.memFree(dst);
        }
    }

    @Test
    void theAcceptCountReadsTheOfferedBlocksAlphas() throws IOException {
        String recorder = read(RECORDER);

        assertTrue(recorder.contains("VulkanImmediateFormats.alphaOffset(formatId)"),
                "the accept path names the batch layout's alpha offset");
        assertTrue(recorder.contains(
                        "TopologyIndexEmitter.nativeAlpha(vertexAddress, vertexStride, batchAlphaOffset)"),
                "the accept count is the alpha-aware count over the offered block itself");
        assertTrue(recorder.contains(
                        "mesh.copyVerticesExpanded(vertexAddress, vertexStride, vertexCount, drawMode, alphaOffset)"),
                "the append is handed the same offset the count was computed with");
    }

    @Test
    void theMeshReservesAndWritesByTheAlphaAwareCount() throws IOException {
        String mesh = read(MESH);

        assertTrue(mesh.contains("TopologyIndexEmitter.indexCount(glMode, count, alpha)"),
                "the streamed append sizes its reservation by the alpha-aware count");
        assertTrue(mesh.contains(
                        "TopologyIndexEmitter.writeIndices(glMode, count, baseVertex, indexTarget, alpha)"),
                "the streamed append writes through the alpha-aware expansion");
    }

    @Test
    void theRetainedBuildAppliesTheSameRule() throws IOException {
        String cache = read(CACHE);

        assertTrue(cache.contains("VulkanImmediateFormats.alphaOffset(source.formatId())"),
                "a retained line source expands with its layout's alpha offset named");
    }

    @Test
    void theNonQuadReExpansionReadsTheGroupsLayout() throws IOException {
        String recorder = read(RECORDER);
        String emitter = read(EMITTER);

        assertTrue(recorder.contains("VulkanImmediateFormats.alphaOffset(group.formatId)"),
                "the re-expansion is handed the group's own layout's alpha offset");
        assertTrue(emitter.contains("TopologyIndexEmitter.indexCount(drawMode, vertexCount, alpha)"),
                "the staging sizes itself by the alpha-aware count");
        assertTrue(emitter.contains(
                        "TopologyIndexEmitter.writeIndices(drawMode, vertexCount, 0,"
                                + " MemoryUtil.memAddress(scratch), alpha)"),
                "the staging writes through the alpha-aware expansion");
    }
}
