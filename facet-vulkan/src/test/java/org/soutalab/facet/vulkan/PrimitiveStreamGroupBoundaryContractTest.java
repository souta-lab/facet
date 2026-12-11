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
 * <p>
 * The two predicate terms are structural (the merge decision sits inside Vulkan
 * recording, so its seat is a code-shape contract per AGENTS.md); the classification
 * and every stream mode's seam behaviour are executed directly in this class.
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

    @Test
    @DisplayName("classification is exhaustive over the GL primitive modes and refuses the rest")
    void streamModeClassificationIsExhaustive() {
        // GL11 mode values 0..9: only the six continuous streams classify.
        boolean[] expected = {false, false, true, true, false, true, true, false, true, true};
        for (int mode = 0; mode < expected.length; mode++) {
            assertEquals(expected[mode], VulkanImmediateDrawer.isPrimitiveStreamMode(mode),
                    "GL mode " + mode + " misclassified");
        }
        assertFalse(VulkanImmediateDrawer.isPrimitiveStreamMode(-1));
        assertFalse(VulkanImmediateDrawer.isPrimitiveStreamMode(10));
        assertFalse(VulkanImmediateDrawer.isPrimitiveStreamMode(Integer.MAX_VALUE));
    }

    @Test
    @DisplayName("line strip and loop expanded over joined batches draw the seam; per batch they cannot")
    void joinedLineExpansionDrawsTheSeam() {
        int[] joinedStrip = expand(GL11.GL_LINE_STRIP, 10, 0);
        assertTrue(hasSegment(joinedStrip, 4, 5),
                "the joined strip draws the seam segment between the two batches");
        int[] firstStrip = expand(GL11.GL_LINE_STRIP, 5, 0);
        int[] secondStrip = expand(GL11.GL_LINE_STRIP, 5, 5);
        assertFalse(hasSegment(firstStrip, 4, 5), "the first strip alone has no seam segment");
        assertFalse(hasSegment(secondStrip, 4, 5), "the second strip alone has no seam segment");
        assertEquals(firstStrip.length + secondStrip.length + 2, joinedStrip.length,
                "joining adds exactly the one seam segment");
        // A loop joins worse: the seam segment plus a closing segment from the second
        // batch's last vertex back to the first batch's first.
        int[] joinedLoop = expand(GL11.GL_LINE_LOOP, 10, 0);
        assertTrue(hasSegment(joinedLoop, 4, 5), "the joined loop draws the seam segment");
        assertTrue(hasSegment(joinedLoop, 9, 0),
                "the joined loop closes from the second batch back to the first batch's hub");
        int[] firstLoop = expand(GL11.GL_LINE_LOOP, 5, 0);
        assertTrue(hasSegment(firstLoop, 4, 0), "a single loop closes on its own first vertex");
        assertFalse(hasSegment(firstLoop, 9, 0), "a single loop never reaches the other batch");
    }

    @Test
    @DisplayName("quad strip and polygon joined expansions bridge; independent modes concatenate cleanly")
    void joinedQuadStripAndPolygonBridge() {
        int[] joinedQuadStrip = expand(GL11.GL_QUAD_STRIP, 12, 0);
        assertTrue(hasMixedTriangle(joinedQuadStrip, 6),
                "the joined quad strip must contain a triangle spanning the seam");
        assertFalse(hasMixedTriangle(expand(GL11.GL_QUAD_STRIP, 6, 0), 6));
        assertFalse(hasMixedTriangle(expand(GL11.GL_QUAD_STRIP, 6, 6), 6));
        int[] joinedPolygon = expand(GL11.GL_POLYGON, 10, 0);
        assertTrue(hasMixedTriangle(joinedPolygon, 5),
                "the joined polygon fans the second batch around the first hub");
        // Independent modes: the joined expansion is exactly the concatenation.
        for (int mode : new int[] {GL11.GL_TRIANGLES, GL11.GL_LINES, GL11.GL_POINTS, GL11.GL_QUADS}) {
            int[] joined = expand(mode, 12, 0);
            // Quads need a multiple of four per batch; use 8+4 there, 6+6 elsewhere.
            int firstCount = mode == GL11.GL_QUADS ? 8 : 6;
            int[] first = expand(mode, firstCount, 0);
            int[] second = expand(mode, 12 - firstCount, firstCount);
            assertEquals(first.length + second.length, joined.length,
                    "mode " + mode + " concatenation adds no indices");
            for (int i = 0; i < first.length; i++) {
                assertEquals(first[i], joined[i], "mode " + mode + " first half verbatim");
            }
            for (int i = 0; i < second.length; i++) {
                assertEquals(second[i], joined[first.length + i],
                        "mode " + mode + " second half verbatim");
            }
        }
    }

    /** {@return whether the index pairs contain the segment {@code a}-{@code b} in order}. */
    private static boolean hasSegment(int[] indices, int a, int b) {
        for (int i = 0; i + 1 < indices.length; i += 2) {
            if (indices[i] == a && indices[i + 1] == b) {
                return true;
            }
        }
        return false;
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
