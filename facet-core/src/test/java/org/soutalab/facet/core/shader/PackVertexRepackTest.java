package org.soutalab.facet.core.shader;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The vertex repack's contract: a captured GL quad stream expands to the pack ABI's
 * triangle list with the converter's attribute vocabulary resolved by name, lightmap
 * carried raw in Minecraft's light space, entity ids bit-exact in the integer seat,
 * and layouts or modes without a pack equivalent refused by name.
 */
class PackVertexRepackTest {

    private static final PackVertexRepack.Attribute VERTEX4 =
            new PackVertexRepack.Attribute("iris_Vertex", 4, PackVertexRepack.Scalar.FLOAT);
    private static final PackVertexRepack.Attribute COLOR4 =
            new PackVertexRepack.Attribute("iris_Color", 4, PackVertexRepack.Scalar.FLOAT);
    private static final PackVertexRepack.Attribute UV0 =
            new PackVertexRepack.Attribute("iris_MultiTexCoord0", 4, PackVertexRepack.Scalar.FLOAT);
    private static final PackVertexRepack.Attribute UV1 =
            new PackVertexRepack.Attribute("iris_MultiTexCoord1", 4, PackVertexRepack.Scalar.FLOAT);
    private static final PackVertexRepack.Attribute ENTITY_UINT =
            new PackVertexRepack.Attribute("mc_Entity", 1, PackVertexRepack.Scalar.UINT);
    private static final PackVertexRepack.DrawConstants NONE = PackVertexRepack.DrawConstants.NONE;

    /** One ITEM quad (format 4): pos3f, col4ub, tex2f, nrm3b + pad = 28 bytes. */
    private static byte[] itemQuad() {
        ByteBuffer buffer = ByteBuffer.allocate(28 * 4).order(ByteOrder.LITTLE_ENDIAN);
        float[][] pos = {{0f, 0f, 0f}, {1f, 0f, 0f}, {1f, 1f, 0f}, {0f, 1f, 0f}};
        float[][] uv = {{0f, 0f}, {1f, 0f}, {1f, 1f}, {0f, 1f}};
        for (int i = 0; i < 4; i++) {
            buffer.putFloat(pos[i][0]).putFloat(pos[i][1]).putFloat(pos[i][2]);
            buffer.put((byte) 255).put((byte) 128).put((byte) 0).put((byte) 255);
            buffer.putFloat(uv[i][0]).putFloat(uv[i][1]);
            buffer.put((byte) 0).put((byte) 0).put((byte) 127).put((byte) 0);
        }
        return buffer.array();
    }

    private static ByteBuffer out(PackVertexRepack.Result result) {
        return ByteBuffer.wrap(result.vertices()).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static final PackVertexRepack.Attribute TANGENT4 =
            new PackVertexRepack.Attribute("at_tangent", 4, PackVertexRepack.Scalar.FLOAT);

    /** ITEM vertices (format 4) from explicit corners: positions, uvs, normal bytes. */
    private static byte[] itemVertices(float[][] pos, float[][] uv, byte[][] nrm) {
        ByteBuffer buffer = ByteBuffer.allocate(28 * pos.length).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < pos.length; i++) {
            buffer.putFloat(pos[i][0]).putFloat(pos[i][1]).putFloat(pos[i][2]);
            buffer.put((byte) 255).put((byte) 255).put((byte) 255).put((byte) 255);
            buffer.putFloat(uv[i][0]).putFloat(uv[i][1]);
            buffer.put(nrm[i][0]).put(nrm[i][1]).put(nrm[i][2]).put((byte) 0);
        }
        return buffer.array();
    }

    /** The tangent of output vertex {@code vertex} of a tangent-only repack. */
    private static float[] tangentAt(PackVertexRepack.Result result, int vertex) {
        ByteBuffer out = out(result);
        int at = vertex * result.strideBytes();
        return new float[]{out.getFloat(at), out.getFloat(at + 4),
                out.getFloat(at + 8), out.getFloat(at + 12)};
    }

    private static void assertTangent(PackVertexRepack.Result result, int vertex,
                                      float x, float y, float z, float w) {
        float[] tangent = tangentAt(result, vertex);
        assertEquals(x, tangent[0], 1e-6f, "vertex " + vertex + " tangent x");
        assertEquals(y, tangent[1], 1e-6f, "vertex " + vertex + " tangent y");
        assertEquals(z, tangent[2], 1e-6f, "vertex " + vertex + " tangent z");
        assertEquals(w, tangent[3], 0.0f, "vertex " + vertex + " tangent w");
    }

    /** The standard CCW up face: positions on y=1, u along +X, v along +Z, normals +Y. */
    private static byte[] upFaceQuad(float[][] uv) {
        float[][] pos = {{0f, 1f, 0f}, {0f, 1f, 1f}, {1f, 1f, 1f}, {1f, 1f, 0f}};
        byte[][] nrm = {{0, 127, 0}, {0, 127, 0}, {0, 127, 0}, {0, 127, 0}};
        return itemVertices(pos, uv, nrm);
    }

    @Test
    void tangentOfStandardUpFaceCarriesPositiveHandedness() {
        // The ruling's section 3.3 example: the pre-fix code wrote w = -1 here
        // (it read the sign off the UV determinant, the negation of the rule).
        float[][] uv = {{0f, 0f}, {0f, 1f}, {1f, 1f}, {1f, 0f}};
        var result = PackVertexRepack.repackExpanded(upFaceQuad(uv), 4, 4,
                PackVertexRepack.GL_QUADS, List.of(TANGENT4), 0, NONE);
        assertNotNull(result);
        assertEquals(6, result.vertexCount());
        for (int v = 0; v < 6; v++) {
            assertTangent(result, v, 1f, 0f, 0f, 1f);
        }
    }

    @Test
    void tangentOfMirroredQuadFlipsDirectionAndHandedness() {
        float[][] uv = {{1f, 0f}, {1f, 1f}, {0f, 1f}, {0f, 0f}};
        var result = PackVertexRepack.repackExpanded(upFaceQuad(uv), 4, 4,
                PackVertexRepack.GL_QUADS, List.of(TANGENT4), 0, NONE);
        assertNotNull(result);
        for (int v = 0; v < 6; v++) {
            assertTangent(result, v, -1f, 0f, 0f, -1f);
        }
    }

    @Test
    void tangentIsComputedForTriangleModesNotTheConstantFallback() {
        // The pre-fix code returned the constant (1,0,0,1) for every non-quad mode.
        float[][] triPos = {{0f, 0f, 0f}, {0f, 0f, 1f}, {1f, 0f, 0f}};
        float[][] triUv = {{0f, 0f}, {1f, 0f}, {0f, 1f}};
        byte[][] triNrm = {{0, 127, 0}, {0, 127, 0}, {0, 127, 0}};
        var triangles = PackVertexRepack.repackExpanded(
                itemVertices(triPos, triUv, triNrm), 4, 3,
                PackVertexRepack.GL_TRIANGLES, List.of(TANGENT4), 0, NONE);
        assertNotNull(triangles);
        assertEquals(3, triangles.vertexCount());
        for (int v = 0; v < 3; v++) {
            assertTangent(triangles, v, 0f, 0f, 1f, -1f);
        }
        float[][] stripPos = {{0f, 0f, 0f}, {0f, 0f, 1f}, {1f, 0f, 0f}, {1f, 0f, 1f}};
        float[][] stripUv = {{0f, 0f}, {1f, 0f}, {0f, 1f}, {1f, 1f}};
        byte[][] stripNrm = {{0, 127, 0}, {0, 127, 0}, {0, 127, 0}, {0, 127, 0}};
        var strip = PackVertexRepack.repackExpanded(
                itemVertices(stripPos, stripUv, stripNrm), 4, 4,
                PackVertexRepack.GL_TRIANGLE_STRIP, List.of(TANGENT4), 0, NONE);
        assertNotNull(strip);
        assertEquals(6, strip.vertexCount());
        for (int v = 0; v < 6; v++) {
            assertTangent(strip, v, 0f, 0f, 1f, -1f);
        }
    }

    @Test
    void tangentFallbackIsNormalOrthogonalWhenNoUvCanCarryIt() {
        // POSITION_NORMAL (format 10) carries no UV field at all: the tangent is
        // the named fallback - a unit vector orthogonal to N = (1,0,0), where the
        // old constant (1,0,0,1) was parallel to N and normalised to NaN in the
        // packs' cross(T, N).
        ByteBuffer buffer = ByteBuffer.allocate(16 * 4).order(ByteOrder.LITTLE_ENDIAN);
        float[][] pos = {{0f, 0f, 0f}, {1f, 0f, 0f}, {1f, 1f, 0f}, {0f, 1f, 0f}};
        for (int i = 0; i < 4; i++) {
            buffer.putFloat(pos[i][0]).putFloat(pos[i][1]).putFloat(pos[i][2]);
            buffer.put((byte) 127).put((byte) 0).put((byte) 0).put((byte) 0);
        }
        var noUv = PackVertexRepack.repackExpanded(buffer.array(), 10, 4,
                PackVertexRepack.GL_QUADS, List.of(TANGENT4), 0, NONE);
        assertNotNull(noUv);
        for (int v = 0; v < 6; v++) {
            assertTangent(noUv, v, 0f, 1f, 0f, 1f);
            float[] tangent = tangentAt(noUv, v);
            // cross(T, N) for N = (1,0,0) is (0, -Tz, Ty): unit length, never zero.
            float crossLength = (float) Math.sqrt(
                    tangent[2] * tangent[2] + tangent[1] * tangent[1]);
            assertEquals(1.0f, crossLength, 1e-6f);
        }
        // Degenerate UVs (all four corners equal) take the same fallback.
        float[][] flatUv = {{0.25f, 0.25f}, {0.25f, 0.25f}, {0.25f, 0.25f}, {0.25f, 0.25f}};
        byte[][] xNrm = {{127, 0, 0}, {127, 0, 0}, {127, 0, 0}, {127, 0, 0}};
        var degenerate = PackVertexRepack.repackExpanded(
                itemVertices(pos, flatUv, xNrm), 4, 4,
                PackVertexRepack.GL_QUADS, List.of(TANGENT4), 0, NONE);
        assertNotNull(degenerate);
        for (int v = 0; v < 6; v++) {
            assertTangent(degenerate, v, 0f, 1f, 0f, 1f);
        }
    }

    @Test
    void tangentIsOrthogonalToSmoothVertexNormals() {
        // The ITEM quad in the XY plane with every vertex normal tilted off the
        // face normal: the raw UV tangent (1,0,0) is not orthogonal to the smooth
        // normal, so only the Gram-Schmidt form keeps dot(T, N) == 0.
        float[][] pos = {{0f, 0f, 0f}, {1f, 0f, 0f}, {1f, 1f, 0f}, {0f, 1f, 0f}};
        float[][] uv = {{0f, 0f}, {1f, 0f}, {1f, 1f}, {0f, 1f}};
        byte[][] nrm = {{38, 0, 127}, {38, 0, 127}, {38, 0, 127}, {38, 0, 127}};
        var result = PackVertexRepack.repackExpanded(
                itemVertices(pos, uv, nrm), 4, 4,
                PackVertexRepack.GL_QUADS, List.of(TANGENT4), 0, NONE);
        assertNotNull(result);
        float nx = 38 / 127.0f;
        float nz = 1.0f;
        float nLength = (float) Math.sqrt(nx * nx + nz * nz);
        nx /= nLength;
        nz /= nLength;
        for (int v = 0; v < 6; v++) {
            float[] tangent = tangentAt(result, v);
            float length = (float) Math.sqrt(tangent[0] * tangent[0]
                    + tangent[1] * tangent[1] + tangent[2] * tangent[2]);
            assertEquals(1.0f, length, 1e-5f, "vertex " + v + " unit tangent");
            float dot = tangent[0] * nx + tangent[2] * nz;
            assertEquals(0.0f, dot, 1e-5f, "vertex " + v + " tangent orthogonal to N");
            assertTrue(tangent[3] == 1.0f || tangent[3] == -1.0f);
            for (float component : tangent) {
                assertFalse(Float.isNaN(component));
            }
        }
    }

    @Test
    void quadExpandsToSixVerticesWithPackAttributeOrder() {
        var result = PackVertexRepack.repackExpanded(itemQuad(), 4, 4, 7,
                List.of(VERTEX4, COLOR4, UV0), 0, NONE);
        assertNotNull(result);
        assertEquals(6, result.vertexCount());
        assertEquals((4 + 4 + 4) * 4, result.strideBytes());
        ByteBuffer out = out(result);
        // Triangle (0,1,2): the second vertex is source vertex 1 at (1,0,0).
        int second = result.strideBytes();
        assertEquals(1.0f, out.getFloat(second), 0.0f);
        assertEquals(0.0f, out.getFloat(second + 4), 0.0f);
        // Colour normalises: 128/255 in the green channel of vertex 0.
        assertEquals(128 / 255.0f, out.getFloat(16 + 4), 1.0e-6f);
        // UV of vertex 0 is (0,0).
        assertEquals(0.0f, out.getFloat(32), 0.0f);
    }

    @Test
    void entityIdIsBitExactInTheUintSeat() {
        var result = PackVertexRepack.repackExpanded(itemQuad(), 4, 4, 7,
                List.of(VERTEX4, ENTITY_UINT), 0x01020304, NONE);
        assertNotNull(result);
        ByteBuffer out = out(result);
        for (int v = 0; v < result.vertexCount(); v++) {
            assertEquals(0x01020304, out.getInt(v * result.strideBytes() + 16));
        }
    }

    @Test
    void lightmapShortsTravelRawInMinecraftLightSpace() {
        // BLOCK format (3): pos3f, col4ub, tex2f, lm2s = 28 bytes; lightmap (240, 15).
        // The values travel raw (0..240): the lightmap texture matrix performs
        // the only normalisation (diagnosis T1-1 (1d)); the attribute's w is 1
        // so the matrix's bias column applies.
        ByteBuffer buffer = ByteBuffer.allocate(28 * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 4; i++) {
            buffer.putFloat(i).putFloat(0f).putFloat(0f);
            buffer.put((byte) 255).put((byte) 255).put((byte) 255).put((byte) 255);
            buffer.putFloat(0f).putFloat(0f);
            buffer.putShort((short) 240).putShort((short) 15);
        }
        var result = PackVertexRepack.repackExpanded(buffer.array(), 3, 4, 7,
                List.of(VERTEX4, UV1), 0, NONE);
        assertNotNull(result);
        ByteBuffer out = out(result);
        assertEquals(240.0f, out.getFloat(16), 0.0f);
        assertEquals(15.0f, out.getFloat(20), 0.0f);
        assertEquals(1.0f, out.getFloat(28), 0.0f);
    }

    @Test
    void lightmapConstantTravelsRawToo() {
        // ITEM format (4) carries no lightmap field, so the draw's constant is
        // the source; it travels in the same raw space as the per-vertex form.
        var constants = new PackVertexRepack.DrawConstants(null, null,
                new float[]{200.0f, 100.0f});
        var result = PackVertexRepack.repackExpanded(itemQuad(), 4, 4, 7,
                List.of(VERTEX4, UV1), 0, constants);
        assertNotNull(result);
        ByteBuffer out = out(result);
        assertEquals(200.0f, out.getFloat(16), 0.0f);
        assertEquals(100.0f, out.getFloat(20), 0.0f);
        assertEquals(1.0f, out.getFloat(28), 0.0f);
    }

    @Test
    void midTexCoordIsTheQuadCentroid() {
        var mid = new PackVertexRepack.Attribute("mc_midTexCoord", 2,
                PackVertexRepack.Scalar.FLOAT);
        var result = PackVertexRepack.repackExpanded(itemQuad(), 4, 4, 7,
                List.of(mid), 0, NONE);
        assertNotNull(result);
        ByteBuffer out = out(result);
        assertEquals(0.5f, out.getFloat(0), 0.0f);
        assertEquals(0.5f, out.getFloat(4), 0.0f);
    }

    @Test
    void quadStreamDropsTheIncompleteFinalQuadAndCountsTheTail() {
        // GL draws the complete quads of a QUADS stream and drops the incomplete
        // final one; the pre-fix code refused the whole draw (-1) whenever the
        // count was not a multiple of four (issue #435).
        assertEquals(6, PackVertexRepack.topologyVertexCount(7, 4));
        assertEquals(6, PackVertexRepack.topologyVertexCount(7, 6));
        assertEquals(12, PackVertexRepack.topologyVertexCount(7, 9));
        assertEquals(-1, PackVertexRepack.topologyVertexCount(7, 3));
        float[][] pos = {{0f, 0f, 0f}, {1f, 0f, 0f}, {1f, 1f, 0f}, {0f, 1f, 0f},
                {99f, 99f, 99f}, {98f, 98f, 98f}};
        float[][] uv = {{0f, 0f}, {1f, 0f}, {1f, 1f}, {0f, 1f}, {9f, 9f}, {9f, 9f}};
        byte[][] nrm = {{0, 0, 127}, {0, 0, 127}, {0, 0, 127}, {0, 0, 127},
                {0, 0, 127}, {0, 0, 127}};
        var result = PackVertexRepack.repackExpanded(itemVertices(pos, uv, nrm), 4, 6,
                PackVertexRepack.GL_QUADS, List.of(VERTEX4, COLOR4, UV0), 0, NONE);
        assertNotNull(result);
        // One complete quad expands to six vertices; the two tail vertices are
        // counted as dropped, not drawn and not a refusal.
        assertEquals(6, result.vertexCount());
        assertEquals(2, result.droppedTailVertices());
        // The emitted stream is byte-identical to the four-vertex draw of the
        // same quad: the tail leaves no trace in the output.
        float[][] quadPos = {{0f, 0f, 0f}, {1f, 0f, 0f}, {1f, 1f, 0f}, {0f, 1f, 0f}};
        float[][] quadUv = {{0f, 0f}, {1f, 0f}, {1f, 1f}, {0f, 1f}};
        byte[][] quadNrm = {{0, 0, 127}, {0, 0, 127}, {0, 0, 127}, {0, 0, 127}};
        var quadOnly = PackVertexRepack.repackExpanded(
                itemVertices(quadPos, quadUv, quadNrm), 4, 4,
                PackVertexRepack.GL_QUADS, List.of(VERTEX4, COLOR4, UV0), 0, NONE);
        assertNotNull(quadOnly);
        assertEquals(0, quadOnly.droppedTailVertices());
        assertArrayEquals(quadOnly.vertices(), result.vertices());
    }

    @Test
    void midTexCoordCentroidCoversTheCompleteQuadsOfATailedStream() {
        // The centroid condition follows the truncated range: a tailed quad
        // stream still reports the complete quad's centroid, unpolluted by the
        // dropped tail's coordinates (issue #435 acceptance).
        float[][] pos = {{0f, 0f, 0f}, {1f, 0f, 0f}, {1f, 1f, 0f}, {0f, 1f, 0f},
                {99f, 99f, 99f}, {98f, 98f, 98f}};
        float[][] uv = {{0f, 0f}, {1f, 0f}, {1f, 1f}, {0f, 1f}, {9f, 9f}, {9f, 9f}};
        byte[][] nrm = {{0, 0, 127}, {0, 0, 127}, {0, 0, 127}, {0, 0, 127},
                {0, 0, 127}, {0, 0, 127}};
        var mid = new PackVertexRepack.Attribute("mc_midTexCoord", 2,
                PackVertexRepack.Scalar.FLOAT);
        var result = PackVertexRepack.repackExpanded(itemVertices(pos, uv, nrm), 4, 6,
                PackVertexRepack.GL_QUADS, List.of(mid), 0, NONE);
        assertNotNull(result);
        ByteBuffer out = out(result);
        for (int v = 0; v < result.vertexCount(); v++) {
            assertEquals(0.5f, out.getFloat(v * result.strideBytes()), 0.0f);
            assertEquals(0.5f, out.getFloat(v * result.strideBytes() + 4), 0.0f);
        }
    }

    @Test
    void shortColourConstantsTakeTheGlDefaultFill() {
        // POSITION (format 7) carries no colour field, so the draw's constant is
        // the colour source. A constant with fewer than four components takes
        // GL's default fill (0, 0, 1) for the missing ones: the pre-fix copy left
        // alpha at the zero initialisation, so a three-component (RGB) constant
        // rendered fully transparent (issue #435).
        ByteBuffer buffer = ByteBuffer.allocate(12 * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 4; i++) {
            buffer.putFloat(i).putFloat(0f).putFloat(0f);
        }
        var rgb = new PackVertexRepack.DrawConstants(
                new float[]{0.25f, 0.5f, 0.75f}, null, null);
        var result = PackVertexRepack.repackExpanded(buffer.array(), 7, 4, 7,
                List.of(VERTEX4, COLOR4), 0, rgb);
        assertNotNull(result);
        ByteBuffer out = out(result);
        for (int v = 0; v < result.vertexCount(); v++) {
            int at = v * result.strideBytes() + 16;
            assertEquals(0.25f, out.getFloat(at), 0.0f);
            assertEquals(0.5f, out.getFloat(at + 4), 0.0f);
            assertEquals(0.75f, out.getFloat(at + 8), 0.0f);
            assertEquals(1.0f, out.getFloat(at + 12), 0.0f);
        }
        // The fill is (0, 0, 1), not all-ones: a two-component constant's blue
        // stays 0 while its alpha is 1.
        var rg = new PackVertexRepack.DrawConstants(new float[]{0.25f, 0.5f}, null, null);
        var twoComponent = PackVertexRepack.repackExpanded(buffer.array(), 7, 4, 7,
                List.of(VERTEX4, COLOR4), 0, rg);
        assertNotNull(twoComponent);
        ByteBuffer twoOut = out(twoComponent);
        assertEquals(0.0f, twoOut.getFloat(16 + 8), 0.0f);
        assertEquals(1.0f, twoOut.getFloat(16 + 12), 0.0f);
        // A full four-component constant is copied verbatim, alpha included.
        var rgba = new PackVertexRepack.DrawConstants(
                new float[]{0.25f, 0.5f, 0.75f, 0.125f}, null, null);
        var full = PackVertexRepack.repackExpanded(buffer.array(), 7, 4, 7,
                List.of(VERTEX4, COLOR4), 0, rgba);
        assertNotNull(full);
        assertEquals(0.125f, out(full).getFloat(16 + 12), 0.0f);
    }

    @Test
    void lineAndPointModesHaveNoPackEquivalent() {
        assertEquals(-1, PackVertexRepack.topologyVertexCount(1, 4));
        assertEquals(-1, PackVertexRepack.topologyVertexCount(0, 4));
        assertNull(PackVertexRepack.repackExpanded(itemQuad(), 4, 4, 1,
                List.of(VERTEX4), 0, NONE));
    }

    @Test
    void triangleStripAlternatesWinding() {
        // 4 strip vertices -> 2 triangles -> 6 output vertices; the second triangle
        // swaps its first two vertices under the strip's alternating order: (2,1,3).
        ByteBuffer buffer = ByteBuffer.allocate(12 * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 4; i++) {
            buffer.putFloat(i).putFloat(i * 10f).putFloat(0f);
        }
        var result = PackVertexRepack.repackExpanded(buffer.array(), 7, 4, 5,
                List.of(VERTEX4), 0, NONE);
        assertNotNull(result);
        assertEquals(6, result.vertexCount());
        ByteBuffer out = out(result);
        // Output vertices 3,4,5 are source vertices 2,1,3.
        assertEquals(2.0f, out.getFloat(3 * 16), 0.0f);
        assertEquals(1.0f, out.getFloat(4 * 16), 0.0f);
        assertEquals(10.0f, out.getFloat(4 * 16 + 4), 0.0f);
        assertEquals(3.0f, out.getFloat(5 * 16), 0.0f);
        assertTrue(result.filledMask() != 0L);
    }

    @Test
    void unknownAttributesAreCountedNotGuessed() {
        var alias = new PackVertexRepack.Attribute("vaPosition", 3,
                PackVertexRepack.Scalar.FLOAT);
        var result = PackVertexRepack.repackExpanded(itemQuad(), 4, 4, 7,
                List.of(alias, VERTEX4), 0, NONE);
        assertNotNull(result);
        assertEquals(0, result.unknownAttributes());
        // vaPosition is an alias of the position semantic, so both attributes fill.
        assertEquals(0b11L, result.filledMask());
        var weird = new PackVertexRepack.Attribute("custom_thing", 2,
                PackVertexRepack.Scalar.FLOAT);
        var result2 = PackVertexRepack.repackExpanded(itemQuad(), 4, 4, 7,
                List.of(weird), 0, NONE);
        assertNotNull(result2);
        assertEquals(1, result2.unknownAttributes());
        assertEquals(0L, result2.filledMask());
    }

    @Test
    void texCoordWIsOne() {
        // The vaUV0 seat: a vec4 texture coordinate whose source field is vec2
        // still carries w = 1, not the zero initialisation.
        var uv = new PackVertexRepack.Attribute("vaUV0", 4, PackVertexRepack.Scalar.FLOAT);
        var result = PackVertexRepack.repackExpanded(itemQuad(), 4, 4, 7,
                List.of(uv), 0, NONE);
        assertNotNull(result);
        ByteBuffer out = out(result);
        assertEquals(0.0f, out.getFloat(0), 0.0f);
        assertEquals(0.0f, out.getFloat(4), 0.0f);
        assertEquals(0.0f, out.getFloat(8), 0.0f);
        assertEquals(1.0f, out.getFloat(12), 0.0f);
    }

    @Test
    void irisEntityIsTheNormalisedInfoVector() {
        var info = new PackVertexRepack.Attribute("iris_Entity", 4,
                PackVertexRepack.Scalar.FLOAT);
        var result = PackVertexRepack.repackExpanded(itemQuad(), 4, 4, 7,
                List.of(info), 100, NONE);
        assertNotNull(result);
        assertEquals(0, result.unknownAttributes());
        ByteBuffer out = out(result);
        // The vertex stage decodes round(x * 65535); the id travels normalised,
        // and the ids the repack does not carry sit in the 65535 "none" seat (1.0).
        assertEquals(100 / 65535.0f, out.getFloat(0), 1.0e-9f);
        assertEquals(1.0f, out.getFloat(4), 0.0f);
        assertEquals(1.0f, out.getFloat(8), 0.0f);
        var none = PackVertexRepack.repackExpanded(itemQuad(), 4, 4, 7,
                List.of(info), -1, NONE);
        assertNotNull(none);
        assertEquals(1.0f, out(none).getFloat(0), 0.0f);
    }

    @Test
    void strippedNamesResolveThroughTheLocationContract() {
        // The production shape (T0-3): shaderc strips every name, so the reflected
        // attributes arrive as "" and identity comes from the location alone.
        List<PackVertexRepack.Attribute> stripped = List.of(
                new PackVertexRepack.Attribute("", 4, PackVertexRepack.Scalar.FLOAT, 0),
                new PackVertexRepack.Attribute("", 4, PackVertexRepack.Scalar.FLOAT, 1),
                new PackVertexRepack.Attribute("", 4, PackVertexRepack.Scalar.FLOAT, 2),
                new PackVertexRepack.Attribute("", 3, PackVertexRepack.Scalar.FLOAT, 4),
                new PackVertexRepack.Attribute("", 2, PackVertexRepack.Scalar.FLOAT, 5),
                new PackVertexRepack.Attribute("", 4, PackVertexRepack.Scalar.FLOAT, 10));
        var result = PackVertexRepack.repackExpanded(itemQuad(), 4, 4, 7,
                stripped, 100, NONE);
        assertNotNull(result);
        assertEquals(0, result.unknownAttributes());
        assertEquals(0b111111L, result.filledMask());
        ByteBuffer out = out(result);
        int stride = result.strideBytes();
        assertEquals((4 + 4 + 4 + 3 + 2 + 4) * 4, stride);
        // Second vertex is source vertex 1: position (1,0,0) at offset 0.
        assertEquals(1.0f, out.getFloat(stride), 0.0f);
        // Texture coordinate (location 2, offset 32): vertex 0 uv (0,0), w = 1.
        assertEquals(1.0f, out.getFloat(32 + 12), 0.0f);
        // mc_midTexCoord (location 5, offset 60): the quad centroid (0.5, 0.5).
        assertEquals(0.5f, out.getFloat(60), 0.0f);
        assertEquals(0.5f, out.getFloat(64), 0.0f);
        // iris_Entity (location 10, offset 68): the normalised id.
        assertEquals(100 / 65535.0f, out.getFloat(68), 1.0e-9f);
        // A location outside the contract is still counted, never guessed.
        var outside = PackVertexRepack.repackExpanded(itemQuad(), 4, 4, 7,
                List.of(new PackVertexRepack.Attribute("", 2,
                        PackVertexRepack.Scalar.FLOAT, 7)), 0, NONE);
        assertNotNull(outside);
        assertEquals(1, outside.unknownAttributes());
    }

    @Test
    void locationSixIsTheMcEntitySeat() {
        // The T0-2 freeze's third pin (mc_Entity -> 6 in the legacy numbering):
        // a name-stripped attribute known only by location 6 resolves to the
        // entity-id semantic and is filled from the same per-draw entityId the
        // name path uses - as a float for a float attribute, and bit-exact for
        // an integer one (an id above 2^24 would lose bits through the float).
        var asFloat = new PackVertexRepack.Attribute("", 4,
                PackVertexRepack.Scalar.FLOAT, 6);
        var result = PackVertexRepack.repackExpanded(itemQuad(), 4, 4, 7,
                List.of(asFloat), 100, NONE);
        assertNotNull(result);
        assertEquals(0, result.unknownAttributes());
        assertEquals(1L, result.filledMask());
        ByteBuffer out = out(result);
        assertEquals(100.0f, out.getFloat(0), 0.0f);
        assertEquals(0.0f, out.getFloat(4), 0.0f);
        int bigId = 0x1234567;
        var asInt = new PackVertexRepack.Attribute("", 1,
                PackVertexRepack.Scalar.SINT, 6);
        var intResult = PackVertexRepack.repackExpanded(itemQuad(), 4, 4, 7,
                List.of(asInt), bigId, NONE);
        assertNotNull(intResult);
        assertEquals(0, intResult.unknownAttributes());
        assertEquals(bigId, out(intResult).getInt(0));
    }

    @Test
    void matrixMultiplyAndInverseRoundTrip() {
        float[] translate = new float[16];
        PackMatrixMath.identity(translate);
        translate[12] = 3f;
        translate[13] = -2f;
        translate[14] = 5f;
        float[] scale = new float[16];
        PackMatrixMath.identity(scale);
        scale[0] = 2f;
        scale[5] = 4f;
        scale[10] = 0.5f;
        float[] product = new float[16];
        PackMatrixMath.multiply(translate, scale, product);
        float[] inverse = new float[16];
        assertTrue(PackMatrixMath.invert(product, inverse));
        float[] roundTrip = new float[16];
        PackMatrixMath.multiply(product, inverse, roundTrip);
        float[] identity = new float[16];
        PackMatrixMath.identity(identity);
        for (int i = 0; i < 16; i++) {
            assertEquals(identity[i], roundTrip[i], 1.0e-5f);
        }
        // A singular matrix reports false and degrades to the identity.
        float[] singularOut = new float[16];
        assertFalse(PackMatrixMath.invert(new float[16], singularOut));
        assertEquals(1.0f, singularOut[0], 0.0f);
    }

    @Test
    void midTexCoordCacheServesEachQuadItsOwnCentroid() {
        // Two quads with different UV extents (earlyS7 rank 7): the centroid is
        // computed once per quad, and every expanded vertex of a quad reads that
        // quad's value - the second quad must not inherit the first's cache entry.
        float[][] pos = {{0f, 0f, 0f}, {1f, 0f, 0f}, {1f, 1f, 0f}, {0f, 1f, 0f},
                {2f, 0f, 0f}, {3f, 0f, 0f}, {3f, 1f, 0f}, {2f, 1f, 0f}};
        float[][] uv = {{0f, 0f}, {1f, 0f}, {1f, 1f}, {0f, 1f},
                {0f, 0f}, {0.25f, 0f}, {0.25f, 0.5f}, {0f, 0.5f}};
        byte[][] nrm = {{0, 0, 127}, {0, 0, 127}, {0, 0, 127}, {0, 0, 127},
                {0, 0, 127}, {0, 0, 127}, {0, 0, 127}, {0, 0, 127}};
        var mid = new PackVertexRepack.Attribute("mc_midTexCoord", 2,
                PackVertexRepack.Scalar.FLOAT);
        var result = PackVertexRepack.repackExpanded(itemVertices(pos, uv, nrm), 4, 8,
                PackVertexRepack.GL_QUADS, List.of(mid), 0, NONE);
        assertNotNull(result);
        assertEquals(12, result.vertexCount());
        ByteBuffer out = out(result);
        for (int v = 0; v < 6; v++) {
            assertEquals(0.5f, out.getFloat(v * 8), 0.0f, "quad 0 vertex " + v);
            assertEquals(0.5f, out.getFloat(v * 8 + 4), 0.0f, "quad 0 vertex " + v);
        }
        for (int v = 6; v < 12; v++) {
            assertEquals(0.125f, out.getFloat(v * 8), 0.0f, "quad 1 vertex " + v);
            assertEquals(0.25f, out.getFloat(v * 8 + 4), 0.0f, "quad 1 vertex " + v);
        }
    }

    @Test
    void tangentStaysPerVertexUnderTheFrameCache() {
        // One triangle, three different smooth normals (earlyS7 rank 7): the cached
        // frame is shared, but the orthogonalisation runs per vertex, so the
        // tangents differ where the normals differ and agree exactly where they
        // agree. Raw frame: T = (1,0,0), B = (0,1,0); for N = (0,0,1) the tangent
        // is (1,0,0,-1); for the tilted N it is (Nz, 0, -Nx, -1).
        float[][] pos = {{0f, 0f, 0f}, {1f, 0f, 0f}, {0f, 1f, 0f}};
        float[][] uv = {{0f, 0f}, {1f, 0f}, {0f, 1f}};
        byte[][] nrm = {{0, 0, 127}, {64, 0, 110}, {0, 0, 127}};
        var result = PackVertexRepack.repackExpanded(itemVertices(pos, uv, nrm), 4, 3,
                PackVertexRepack.GL_TRIANGLES, List.of(TANGENT4), 0, NONE);
        assertNotNull(result);
        assertTangent(result, 0, 1f, 0f, 0f, -1f);
        float[] tilted = tangentAt(result, 1);
        assertEquals(0.8644f, tilted[0], 1e-3f);
        assertEquals(0.0f, tilted[1], 1e-6f);
        assertEquals(-0.5029f, tilted[2], 1e-3f);
        assertEquals(-1.0f, tilted[3], 0.0f);
        float[] first = tangentAt(result, 0);
        float[] third = tangentAt(result, 2);
        for (int c = 0; c < 4; c++) {
            assertEquals(first[c], third[c], 0.0f,
                    "same normal, same cached frame: bit-identical tangent");
        }
    }

    @Test
    void tangentRetryReadsTheOtherTriangleThroughTheFrameCache() {
        // Corner 1 repeats corner 0's UV, so triangle (0,1,2) has a degenerate UV
        // Jacobian: its first touch through the cache must read as "no frame"
        // (the pre-fix cache stored the degenerate marker but dereferenced the
        // null local - an NPE the fallback test caught), and the quad retry then
        // answers from triangle (0,2,3)'s frame: T = (1,0,0), B = (0,1,0) against
        // N = (0,0,1) gives (1,0,0,-1) at every expanded vertex.
        float[][] pos = {{0f, 0f, 0f}, {1f, 0f, 0f}, {1f, 1f, 0f}, {0f, 1f, 0f}};
        float[][] uv = {{0f, 0f}, {0f, 0f}, {1f, 1f}, {0f, 1f}};
        byte[][] nrm = {{0, 0, 127}, {0, 0, 127}, {0, 0, 127}, {0, 0, 127}};
        var result = PackVertexRepack.repackExpanded(itemVertices(pos, uv, nrm), 4, 4,
                PackVertexRepack.GL_QUADS, List.of(TANGENT4), 0, NONE);
        assertNotNull(result);
        for (int v = 0; v < 6; v++) {
            assertTangent(result, v, 1f, 0f, 0f, -1f);
        }
    }

    @Test
    void tangentWithoutVertexNormalsSharesTheGeometricFrame() {
        // POSITION_TEX (format 6) carries no normal field: every vertex of the
        // triangle falls back to the frame's geometric normal (0,0,1), so all
        // three tangents are the one frame value (1,0,0,-1).
        ByteBuffer buffer = ByteBuffer.allocate(20 * 3).order(ByteOrder.LITTLE_ENDIAN);
        float[][] pos = {{0f, 0f, 0f}, {1f, 0f, 0f}, {0f, 1f, 0f}};
        float[][] uv = {{0f, 0f}, {1f, 0f}, {0f, 1f}};
        for (int i = 0; i < 3; i++) {
            buffer.putFloat(pos[i][0]).putFloat(pos[i][1]).putFloat(pos[i][2]);
            buffer.putFloat(uv[i][0]).putFloat(uv[i][1]);
        }
        var result = PackVertexRepack.repackExpanded(buffer.array(), 6, 3,
                PackVertexRepack.GL_TRIANGLES, List.of(TANGENT4), 0, NONE);
        assertNotNull(result);
        for (int v = 0; v < 3; v++) {
            assertTangent(result, v, 1f, 0f, 0f, -1f);
        }
    }

    // -------------------------------------------- direct-write form (P0-4)

    @Test
    void repackIntoWritesTheArrayFormsBytesForAQuad() {
        List<PackVertexRepack.Attribute> attributes =
                List.of(VERTEX4, COLOR4, UV0, UV1, ENTITY_UINT);
        var result = PackVertexRepack.repackExpanded(itemQuad(), 4, 4,
                PackVertexRepack.GL_QUADS, attributes, 7, NONE);
        assertNotNull(result);
        long byteSize = PackVertexRepack.expandedByteSize(
                PackVertexRepack.GL_QUADS, 4, attributes);
        assertEquals(result.vertices().length, byteSize,
                "the precomputed size disagrees with the array form's output");
        byte[] target = new byte[Math.toIntExact(byteSize)];
        int written = PackVertexRepack.repackExpandedInto(itemQuad(), 4, 4,
                PackVertexRepack.GL_QUADS, attributes, 7, NONE,
                MemorySegment.ofArray(target), 0L);
        assertEquals(result.vertexCount(), written);
        assertArrayEquals(result.vertices(), target,
                "the direct write's bytes differ from the array form's");
    }

    @Test
    void repackIntoWritesTheArrayFormsBytesForTrianglesAtAnOffset() {
        float[][] pos = {{0f, 0f, 0f}, {1f, 0f, 0f}, {0f, 1f, 0f}};
        float[][] uv = {{0f, 0f}, {1f, 0f}, {0f, 1f}};
        byte[][] nrm = {{0, 0, 127}, {0, 0, 127}, {0, 0, 127}};
        byte[] source = itemVertices(pos, uv, nrm);
        List<PackVertexRepack.Attribute> attributes = List.of(VERTEX4, COLOR4, UV0);
        var result = PackVertexRepack.repackExpanded(source, 4, 3,
                PackVertexRepack.GL_TRIANGLES, attributes, -1, NONE);
        assertNotNull(result);
        byte[] target = new byte[result.vertices().length + 16];
        int written = PackVertexRepack.repackExpandedInto(source, 4, 3,
                PackVertexRepack.GL_TRIANGLES, attributes, -1, NONE,
                MemorySegment.ofArray(target), 16L);
        assertEquals(result.vertexCount(), written);
        for (int i = 0; i < 16; i++) {
            assertEquals(0, target[i], "the write escaped its offset at byte " + i);
        }
        assertArrayEquals(result.vertices(),
                java.util.Arrays.copyOfRange(target, 16, target.length),
                "the direct write at an offset differs from the array form");
    }

    @Test
    void repackIntoRefusesWhatTheArrayFormRefuses() {
        List<PackVertexRepack.Attribute> attributes = List.of(VERTEX4);
        MemorySegment room = MemorySegment.ofArray(new byte[4096]);
        // An unknown vertex format.
        assertEquals(-1, PackVertexRepack.repackExpandedInto(itemQuad(), 999, 4,
                PackVertexRepack.GL_QUADS, attributes, 0, NONE, room, 0L));
        // A draw mode with no triangle expansion.
        assertEquals(-1, PackVertexRepack.repackExpandedInto(itemQuad(), 4, 4,
                PackVertexRepack.GL_LINES, attributes, 0, NONE, room, 0L));
        assertEquals(-1L, PackVertexRepack.expandedByteSize(
                PackVertexRepack.GL_LINES, 4, attributes));
        // An attribute list that packs to nothing.
        assertEquals(-1, PackVertexRepack.repackExpandedInto(itemQuad(), 4, 4,
                PackVertexRepack.GL_QUADS, List.of(), 0, NONE, room, 0L));
        assertEquals(-1L, PackVertexRepack.expandedByteSize(
                PackVertexRepack.GL_QUADS, 4, List.of()));
        // A target too small for the expansion.
        long needed = PackVertexRepack.expandedByteSize(
                PackVertexRepack.GL_QUADS, 4, attributes);
        assertTrue(needed > 0);
        assertEquals(-1, PackVertexRepack.repackExpandedInto(itemQuad(), 4, 4,
                PackVertexRepack.GL_QUADS, attributes, 0, NONE,
                MemorySegment.ofArray(new byte[Math.toIntExact(needed) - 1]), 0L));
    }

    @Test
    void repackIntoReusableArrayMatchesTheArrayFormBitForBit() {
        // Issue #444: the caller-owned byte[] form must produce exactly the array
        // form's bytes - including the TANGENT seat, whose per-triangle frame is
        // now computed once per triangle into scratch - so a hot caller can keep
        // one buffer across draws instead of allocating per draw.
        float[][] uv = {{0f, 0f}, {0f, 1f}, {1f, 1f}, {1f, 0f}};
        byte[] source = upFaceQuad(uv);
        List<PackVertexRepack.Attribute> attributes =
                List.of(VERTEX4, COLOR4, UV0, TANGENT4);
        var result = PackVertexRepack.repackExpanded(source, 4, 4,
                PackVertexRepack.GL_QUADS, attributes, 7, NONE);
        assertNotNull(result);
        byte[] target = new byte[Math.toIntExact(PackVertexRepack.expandedByteSize(
                PackVertexRepack.GL_QUADS, 4, attributes)) + 8];
        int written = PackVertexRepack.repackExpandedInto(source, 4, 4,
                PackVertexRepack.GL_QUADS, attributes, 7, NONE, target, 8);
        assertEquals(result.vertexCount(), written);
        assertArrayEquals(result.vertices(),
                java.util.Arrays.copyOfRange(target, 8, target.length),
                "the reusable-array write differs from the array form");
        // A target one byte short is refused, exactly like the segment form.
        assertEquals(-1, PackVertexRepack.repackExpandedInto(source, 4, 4,
                PackVertexRepack.GL_QUADS, attributes, 7, NONE,
                new byte[target.length - 9], 8));
    }

    @Test
    void repeatedRepackCallsDoNotLeakThreadLocalScratchAcrossDraws() {
        var mid = new PackVertexRepack.Attribute("mc_midTexCoord", 2,
                PackVertexRepack.Scalar.FLOAT);
        List<PackVertexRepack.Attribute> fullAttrs =
                List.of(VERTEX4, COLOR4, UV0, mid, TANGENT4, ENTITY_UINT);
        float[][] uvA = {{0f, 0f}, {0f, 1f}, {1f, 1f}, {1f, 0f}};
        float[][] uvB = {{0.5f, 0.25f}, {0.5f, 0.75f}, {0.25f, 0.75f}, {0.25f, 0.25f}};
        byte[] quadA = upFaceQuad(uvA);
        byte[] quadB = upFaceQuad(uvB);

        var expectedA = PackVertexRepack.repackExpanded(quadA, 4, 4,
                PackVertexRepack.GL_QUADS, fullAttrs, 101, NONE);
        var expectedB = PackVertexRepack.repackExpanded(quadB, 4, 4,
                PackVertexRepack.GL_QUADS, fullAttrs, 202, NONE);
        assertNotNull(expectedA);
        assertNotNull(expectedB);

        byte[] targetA = new byte[expectedA.vertices().length];
        byte[] targetB = new byte[expectedB.vertices().length];
        for (int iter = 0; iter < 4; iter++) {
            assertEquals(6, PackVertexRepack.repackExpandedInto(quadA, 4, 4,
                    PackVertexRepack.GL_QUADS, fullAttrs, 101, NONE,
                    MemorySegment.ofArray(targetA), 0L));
            assertArrayEquals(expectedA.vertices(), targetA, "iter " + iter + " quadA");
            assertEquals(6, PackVertexRepack.repackExpandedInto(quadB, 4, 4,
                    PackVertexRepack.GL_QUADS, fullAttrs, 202, NONE,
                    MemorySegment.ofArray(targetB), 0L));
            assertArrayEquals(expectedB.vertices(), targetB, "iter " + iter + " quadB");
        }
    }
}
