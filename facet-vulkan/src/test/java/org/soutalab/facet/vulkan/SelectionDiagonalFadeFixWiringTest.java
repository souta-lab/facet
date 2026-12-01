package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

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
    private static final String BATCH_EMITTER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2BatchEmitter.java";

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
        String recorder = read(BATCH_EMITTER);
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
