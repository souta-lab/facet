package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R-118: the diagonal black wedge on GUI screens was two font TRIANGLE_STRIP runs - a tab
 * label of 34 vertices and an upper text of 22 - concatenated in one Lane 2 immediate group
 * and drawn by the non-quad path's whole-list re-expansion as ONE strip, so the two triangles
 * spanning the seam (33 to 34) bridged the band between the runs and picked up font-atlas ink
 * through their interpolated UVs. Neither run was at fault: FontBatch inserts a degenerate
 * separator pair between its appends and the capture does the same inside a segment, so the
 * bare seam existed only between batches inside the group's mesh.
 * <p>
 * The fix is a group-boundary rule, not a separator: a primitive-stream mode (strip, fan,
 * polygon, quad strip, line strip, line loop) is one continuous stream over its vertex list,
 * so the accept path's merge predicates - fast and slow - refuse to append a stream-mode
 * batch to a group that already holds a batch. A group's vertex list is then always a single
 * primitive stream, and the draw side's whole-list re-expansion stays faithful for every
 * mode, including the fan and line modes a separator pair cannot repair (a fan re-expanded
 * over a joined list fans the second batch around the FIRST batch's hub vertex; a line strip
 * draws the seam segment outright). These tests pin the mode classification, the bridging
 * mechanism itself at the emitter, and the two predicate terms in the source.
 */
class PrimitiveStreamGroupBoundaryContractTest {

    private static final String ROOT = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";
    private static final String BACKEND = ROOT + "Lane2ImmediateRecorder.java";

    private static final String FAST_TERM =
            "&& !(VulkanImmediateDrawer.isPrimitiveStreamMode(drawMode) && this.currentGroupBatches > 0)";
    private static final String SLOW_TERM =
            "|| (VulkanImmediateDrawer.isPrimitiveStreamMode(drawMode) && this.currentGroupBatches > 0)";

    @Test
    @DisplayName("the stream modes are exactly the continuous ones")
    void streamModeClassification() {
        assertTrue(VulkanImmediateDrawer.isPrimitiveStreamMode(GL11.GL_TRIANGLE_STRIP));
        assertTrue(VulkanImmediateDrawer.isPrimitiveStreamMode(GL11.GL_TRIANGLE_FAN));
        assertTrue(VulkanImmediateDrawer.isPrimitiveStreamMode(GL11.GL_POLYGON));
        assertTrue(VulkanImmediateDrawer.isPrimitiveStreamMode(GL11.GL_QUAD_STRIP));
        assertTrue(VulkanImmediateDrawer.isPrimitiveStreamMode(GL11.GL_LINE_STRIP));
        assertTrue(VulkanImmediateDrawer.isPrimitiveStreamMode(GL11.GL_LINE_LOOP));
        // Independent primitives per fixed-size group of vertices: concatenation is faithful.
        assertFalse(VulkanImmediateDrawer.isPrimitiveStreamMode(GL11.GL_QUADS));
        assertFalse(VulkanImmediateDrawer.isPrimitiveStreamMode(GL11.GL_TRIANGLES));
        assertFalse(VulkanImmediateDrawer.isPrimitiveStreamMode(GL11.GL_LINES));
        assertFalse(VulkanImmediateDrawer.isPrimitiveStreamMode(GL11.GL_POINTS));
        assertFalse(VulkanImmediateDrawer.isPrimitiveStreamMode(0));
    }

    @Test
    @DisplayName("a strip expanded over two joined batches bridges the seam; per batch it cannot")
    void joinedStripExpansionBridgesTheSeam() {
        // The R-118 shape: a 34-vertex label run followed by a 22-vertex text run.
        int[] joined = expand(GL11.GL_TRIANGLE_STRIP, 56, 0);
        assertTrue(hasMixedTriangle(joined, 34),
                "the whole-list expansion must contain a triangle spanning vertices 33/34 - "
                        + "this is the bridging the group-boundary term exists to prevent");
        int[] first = expand(GL11.GL_TRIANGLE_STRIP, 34, 0);
        int[] second = expand(GL11.GL_TRIANGLE_STRIP, 22, 34);
        assertFalse(hasMixedTriangle(first, 34), "the first run alone spans no seam");
        assertFalse(hasMixedTriangle(second, 34), "the second run alone spans no seam");
        // With one batch per group the whole-list expansion IS the per-batch expansion.
        assertEquals(first.length + second.length, joined.length - 6,
                "the joined expansion adds exactly the two bridging triangles (6 indices)");
    }

    @Test
    @DisplayName("a fan expanded over two joined batches fans the second around the first hub")
    void joinedFanExpansionStealsTheHub() {
        int[] joined = expand(GL11.GL_TRIANGLE_FAN, 10, 0);
        assertTrue(hasMixedTriangle(joined, 5),
                "the joined fan must contain a triangle mixing both batches (hub theft)");
        int[] first = expand(GL11.GL_TRIANGLE_FAN, 5, 0);
        int[] second = expand(GL11.GL_TRIANGLE_FAN, 5, 5);
        assertFalse(hasMixedTriangle(first, 5), "the first fan alone spans no seam");
        assertFalse(hasMixedTriangle(second, 5), "the second fan alone spans no seam");
    }

    @Test
    @DisplayName("both merge predicates carry the stream-boundary term")
    void bothPredicatesCarryTheTerm() throws IOException {
        String backend = read(BACKEND);
        assertEquals(1, occurrences(backend, FAST_TERM),
                "the fast-merge predicate carries the stream-boundary term exactly once");
        assertEquals(1, occurrences(backend, SLOW_TERM),
                "the slow split predicate carries the stream-boundary term exactly once");
        assertEquals(1, occurrences(backend, "this.mergeRefusal(\"stream-boundary\");"),
                "the merge census names the refusal exactly once");
        assertTrue(backend.indexOf(FAST_TERM) < backend.indexOf(SLOW_TERM),
                "the fast predicate is decided before the slow path opens");
    }

    /** {@return whether any index triple touches both sides of the vertex boundary}. */
    private static boolean hasMixedTriangle(int[] indices, int boundary) {
        for (int i = 0; i + 2 < indices.length; i += 3) {
            int low = Math.min(indices[i], Math.min(indices[i + 1], indices[i + 2]));
            int high = Math.max(indices[i], Math.max(indices[i + 1], indices[i + 2]));
            if (low < boundary && high >= boundary) {
                return true;
            }
        }
        return false;
    }

    /** Expands through the emitter into native scratch memory and reads the sequence back. */
    private static int[] expand(int glMode, int vertexCount, int baseVertex) {
        int count = TopologyIndexEmitter.indexCount(glMode, vertexCount);
        assertTrue(count >= 0, "mode " + glMode + " count " + vertexCount + " was refused");
        long address = MemoryUtil.nmemAlloc(Math.max(count, 1) * 4L);
        try {
            int written = TopologyIndexEmitter.writeIndices(glMode, vertexCount, baseVertex, address);
            assertEquals(count, written, "written count disagrees with indexCount");
            int[] result = new int[count];
            for (int i = 0; i < count; i++) {
                result[i] = MemoryUtil.memGetInt(address + (long) i * 4L);
            }
            return result;
        } finally {
            MemoryUtil.nmemFree(address);
        }
    }

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    private static int occurrences(String source, String needle) {
        int count = 0;
        for (int at = source.indexOf(needle); at >= 0; at = source.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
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
}
