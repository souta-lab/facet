package org.soutalab.facet.glcompat.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.glcompat.VertexBindingSpan;

/**
 * R-263 remainder contracts (the BH11 findings the first fix wave did not
 * close): BH11-5 a guest's own mip levels and glGenerateMipmap fell on the
 * floor between the store and the sink; BH11-6 the generic vertex attribute
 * values were recorded with the wrong fill and never read, so a declared
 * input no array feeds read an undefined value; BH11-7 glPrimitiveRestartIndex
 * was an empty body and restart never split a strip; BH11-9 / candidate C2
 * 1D/3D and compressed texture content dropped silently; candidate C1 the
 * unconverted packed pixel types passed through byte-for-byte, rotating the
 * channels of the non-REV 8_8_8_8 forms; candidate C3 an overlapping
 * same-buffer copyBufferSubData copied through an alias of its destination.
 */
final class DirectGlR263ContractTest {

    private static final int GL_ARRAY_BUFFER = 0x8892;
    private static final int GL_ELEMENT_ARRAY_BUFFER = 0x8893;
    private static final int GL_COPY_READ_BUFFER = 0x8F36;
    private static final int GL_COPY_WRITE_BUFFER = 0x8F37;
    private static final int GL_STATIC_DRAW = 0x88E4;
    private static final int GL_FLOAT = 0x1406;
    private static final int GL_UNSIGNED_BYTE = 0x1401;
    private static final int GL_UNSIGNED_SHORT = 0x1403;
    private static final int GL_UNSIGNED_INT_8_8_8_8 = 0x8035;
    private static final int GL_UNSIGNED_INT_8_8_8_8_REV = 0x8367;
    private static final int GL_UNSIGNED_INT_2_10_10_10_REV = 0x8368;
    private static final int GL_TRIANGLES = 0x0004;
    private static final int GL_TRIANGLE_STRIP = 0x0005;
    private static final int GL_TEXTURE_2D = 0x0DE1;
    private static final int GL_TEXTURE_3D = 0x806F;
    private static final int GL_TEXTURE_MAX_LEVEL = 0x813D;
    private static final int GL_TEXTURE_BASE_LEVEL = 0x813C;
    private static final int GL_PRIMITIVE_RESTART = 0x8F9D;
    private static final int GL_PRIMITIVE_RESTART_FIXED_INDEX = 0x8D69;
    private static final int GL_RGBA = 0x1908;
    private static final int GL_BGRA = 0x80E1;
    private static final int GL_COMPRESSED_RGBA_S3TC_DXT1 = 0x83F1;
    private static final int GL_VERTEX_SHADER = 0x8B31;
    private static final int GL_FRAGMENT_SHADER = 0x8B30;
    private static final int GL_LINK_STATUS = 0x8B82;

    // -- BH11-5 ---------------------------------------------------------------------

    @Test
    void mipLevelTexImageReachesTheSinkWithItsLevel() {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWithSink(sink);
        int texture = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_2D, texture);
        executor.texImage2D(GL_TEXTURE_2D, 0, GL_RGBA, 8, 8, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                directBytes(new byte[8 * 8 * 4]));

        executor.texImage2D(GL_TEXTURE_2D, 1, GL_RGBA, 4, 4, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                directBytes(new byte[4 * 4 * 4]));

        assertTrue(sink.textureWrites.stream().anyMatch(write -> write[1] == 1
                        && write[4] == 4 && write[5] == 4 && write[6] == 4L * 4 * 4),
                "the level-1 image reaches the sink as a level-1 write, not silence");
    }

    @Test
    void mipLevelTexSubImageReachesTheSinkWithItsOffsets() {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWithSink(sink);
        int texture = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_2D, texture);
        executor.texImage2D(GL_TEXTURE_2D, 0, GL_RGBA, 8, 8, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                directBytes(new byte[8 * 8 * 4]));

        executor.texSubImage2D(GL_TEXTURE_2D, 1, 1, 2, 2, 2, GL_RGBA, GL_UNSIGNED_BYTE,
                directBytes(new byte[2 * 2 * 4]));

        assertTrue(sink.textureWrites.stream().anyMatch(write -> write[1] == 1
                        && write[2] == 1 && write[3] == 2 && write[4] == 2 && write[5] == 2),
                "the level-1 sub-image keeps its level and its own offsets");
    }

    @Test
    void generateMipmapForwardsToTheSinkTexture() {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWithSink(sink);
        int texture = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_2D, texture);
        executor.texImage2D(GL_TEXTURE_2D, 0, GL_RGBA, 8, 8, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                directBytes(new byte[8 * 8 * 4]));
        long sinkId = sink.textureSizes.keySet().iterator().next();

        executor.generateMipmap(GL_TEXTURE_2D);
        executor.generateTextureMipmap(texture);

        assertEquals(java.util.List.of(sinkId, sinkId), sink.mipmapGenerations,
                "both generateMipmap forms reach the sink texture");
    }

    @Test
    void textureMaxLevelForwardsAndSurvivesCreation() {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWithSink(sink);
        int texture = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_2D, texture);
        // Set before the sink texture exists: creation must apply the recorded cap.
        executor.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 3);
        executor.texImage2D(GL_TEXTURE_2D, 0, GL_RGBA, 8, 8, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                directBytes(new byte[8 * 8 * 4]));
        long sinkId = sink.textureSizes.keySet().iterator().next();
        assertEquals(3, sink.textureMaxLevels.get(sinkId),
                "a MAX_LEVEL recorded before creation is applied at creation");

        executor.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 1);
        assertEquals(1, sink.textureMaxLevels.get(sinkId),
                "and a later set forwards straight to the live sink texture");
    }

    @Test
    void textureBaseLevelForwardsAndSurvivesCreation() {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWithSink(sink);
        int texture = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_2D, texture);
        // Set before the sink texture exists: creation must apply the recorded base.
        executor.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_BASE_LEVEL, 2);
        executor.texImage2D(GL_TEXTURE_2D, 0, GL_RGBA, 8, 8, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                directBytes(new byte[8 * 8 * 4]));
        long sinkId = sink.textureSizes.keySet().iterator().next();
        assertEquals(2, sink.textureBaseLevels.get(sinkId),
                "a BASE_LEVEL recorded before creation is applied at creation");

        executor.texParameteri(GL_TEXTURE_2D, GL_TEXTURE_BASE_LEVEL, 1);
        assertEquals(1, sink.textureBaseLevels.get(sinkId),
                "and a later set forwards straight to the live sink texture");

        executor.textureParameteri(texture, GL_TEXTURE_2D, GL_TEXTURE_BASE_LEVEL, 3);
        assertEquals(3, sink.textureBaseLevels.get(sinkId),
                "the DSA spelling forwards too");
    }

    // -- BH11-6 ---------------------------------------------------------------------

    @Test
    void genericAttribValueFillsAnUnfedDeclaredInput() {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWithTwoAttribProgram(sink);
        bindPositionArray(executor);
        executor.vertexAttrib4f(1, 0.25f, 0.5f, 0.75f, 1.0f);

        executor.drawArrays(GL_TRIANGLES, 0, 3);

        assertEquals(0, executor.droppedDraws(), "the draw is served");
        assertEquals(1, sink.draws.size());
        VertexBindingSpan span = sink.draws.get(0).vertices();
        assertEquals(2, span.attribs().length,
                "the layout describes the generic-fed input beside the array-fed one");
        assertEquals(0, span.attribs()[0].location());
        assertEquals(1, span.attribs()[1].location());
        assertEquals(24, span.strideBytes(), "vec2 slot (8) + vec4 slot (16)");
        ByteBuffer bytes = sink.bufferBytes.get(span.bufferHandle());
        int base = (int) span.offsetBytes();
        for (int v = 0; v < 3; v++) {
            assertEquals(0.25f, bytes.getFloat(base + v * 24 + 8), "vertex " + v + " red");
            assertEquals(0.5f, bytes.getFloat(base + v * 24 + 12), "vertex " + v + " green");
            assertEquals(0.75f, bytes.getFloat(base + v * 24 + 16), "vertex " + v + " blue");
            assertEquals(1.0f, bytes.getFloat(base + v * 24 + 20), "vertex " + v + " alpha");
        }
    }

    @Test
    void genericAttrib2fFillsUnnamedComponentsFromTheDefault() {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWithTwoAttribProgram(sink);
        bindPositionArray(executor);
        executor.vertexAttrib2f(1, 0.5f, 0.25f);

        executor.drawArrays(GL_TRIANGLES, 0, 3);

        assertEquals(1, sink.draws.size());
        VertexBindingSpan span = sink.draws.get(0).vertices();
        ByteBuffer bytes = sink.bufferBytes.get(span.bufferHandle());
        int base = (int) span.offsetBytes();
        assertEquals(0.5f, bytes.getFloat(base + 8));
        assertEquals(0.25f, bytes.getFloat(base + 12));
        assertEquals(0.0f, bytes.getFloat(base + 16), "the unnamed z fills with 0");
        assertEquals(1.0f, bytes.getFloat(base + 20), "the unnamed w fills with 1");
    }

    @Test
    void unfedDeclaredInputDefaultsToTheGlGenericDefault() {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWithTwoAttribProgram(sink);
        bindPositionArray(executor);

        executor.drawArrays(GL_TRIANGLES, 0, 3);

        assertEquals(1, sink.draws.size());
        VertexBindingSpan span = sink.draws.get(0).vertices();
        ByteBuffer bytes = sink.bufferBytes.get(span.bufferHandle());
        int base = (int) span.offsetBytes();
        assertEquals(0.0f, bytes.getFloat(base + 8));
        assertEquals(0.0f, bytes.getFloat(base + 12));
        assertEquals(0.0f, bytes.getFloat(base + 16));
        assertEquals(1.0f, bytes.getFloat(base + 20),
                "GL's initial generic value is (0, 0, 0, 1), not zero-filled");
    }

    @Test
    void drawWithNoArraysAtAllDrawsOnGenericColumns() {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        int program = executor.createProgram();
        int vs = executor.createShader(GL_VERTEX_SHADER);
        executor.shaderSource(vs, """
                #version 120
                attribute vec4 color;
                varying vec4 vColor;
                void main() { vColor = color; gl_Position = vec4(0.0, 0.0, 0.0, 1.0); }
                """);
        executor.attachShader(program, vs);
        int fs = executor.createShader(GL_FRAGMENT_SHADER);
        executor.shaderSource(fs, """
                #version 120
                varying vec4 vColor;
                void main() { gl_FragColor = vColor; }
                """);
        executor.attachShader(program, fs);
        executor.linkProgram(program);
        Assumptions.assumeTrue(executor.getProgrami(program, GL_LINK_STATUS) == 1,
                "shader compiler unavailable or translator refused in this JVM");
        executor.useProgram(program);
        int vao = executor.genVertexArrays();
        executor.bindVertexArray(vao);
        executor.vertexAttrib4f(0, 0.3f, 0.6f, 0.9f, 1.0f);

        executor.drawArrays(GL_TRIANGLES, 0, 3);

        assertEquals(1, sink.draws.size(),
                "a draw whose inputs are all generic still draws (it used to drop as NO_ATTRIBS)");
        VertexBindingSpan span = sink.draws.get(0).vertices();
        assertEquals(1, span.attribs().length);
        assertEquals(16, span.strideBytes());
        ByteBuffer bytes = sink.bufferBytes.get(span.bufferHandle());
        int base = (int) span.offsetBytes();
        for (int v = 0; v < 3; v++) {
            assertEquals(0.3f, bytes.getFloat(base + v * 16), "vertex " + v + " red");
            assertEquals(0.6f, bytes.getFloat(base + v * 16 + 4), "vertex " + v + " green");
            assertEquals(0.9f, bytes.getFloat(base + v * 16 + 8), "vertex " + v + " blue");
        }
    }

    // -- BH11-7 ---------------------------------------------------------------------

    @Test
    void primitiveRestartSplitsAnIndexedStrip() {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWithProgram(sink);
        bindStrip(executor, new short[] {0, 1, 2, 7, 3, 4, 5, 6}, 8);
        executor.enable(GL_PRIMITIVE_RESTART);
        executor.primitiveRestartIndex(7);

        executor.drawElements(GL_TRIANGLE_STRIP, 8, GL_UNSIGNED_SHORT, 0L);

        assertEquals(2, sink.draws.size(), "the strip submits once per segment");
        assertEquals(3, sink.draws.get(0).command().indexCount());
        assertEquals(4, sink.draws.get(1).command().indexCount());
        assertStreamedIndices(sink, sink.draws.get(0), new int[] {0, 1, 2});
        assertStreamedIndices(sink, sink.draws.get(1), new int[] {3, 4, 5, 6});
    }

    @Test
    void primitiveRestartDisabledDrawsTheStripWhole() {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWithProgram(sink);
        bindStrip(executor, new short[] {0, 1, 2, 7, 3, 4, 5, 6}, 8);
        executor.primitiveRestartIndex(7);

        executor.drawElements(GL_TRIANGLE_STRIP, 8, GL_UNSIGNED_SHORT, 0L);

        assertEquals(1, sink.draws.size(),
                "without the cap the restart value is an ordinary index");
        assertEquals(8, sink.draws.get(0).command().indexCount());
    }

    @Test
    void primitiveRestartSplitsAnUnindexedStrip() {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWithProgram(sink);
        int vao = executor.genVertexArrays();
        executor.bindVertexArray(vao);
        int buffer = executor.genBuffers();
        executor.bindBuffer(GL_ARRAY_BUFFER, buffer);
        executor.bufferData(GL_ARRAY_BUFFER,
                ByteBuffer.allocateDirect(8 * 8).order(ByteOrder.nativeOrder()), GL_STATIC_DRAW);
        executor.vertexAttribPointer(0, 2, GL_FLOAT, false, 8, 0);
        executor.enableVertexAttribArray(0);
        executor.enable(GL_PRIMITIVE_RESTART);
        executor.primitiveRestartIndex(4);

        executor.drawArrays(GL_TRIANGLE_STRIP, 0, 8);

        assertEquals(2, sink.draws.size(), "the implicit index splits the range");
        assertEquals(4, sink.draws.get(0).command().vertexCount());
        assertEquals(0, sink.draws.get(0).command().firstVertex());
        assertEquals(3, sink.draws.get(1).command().vertexCount());
        assertEquals(5, sink.draws.get(1).command().firstVertex());
    }

    @Test
    void fixedRestartIndexSplitsOnTheAllOnesValue() {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWithProgram(sink);
        bindStrip(executor, new short[] {0, 1, 2, -1, 3, 4, 5}, 6);
        executor.enable(GL_PRIMITIVE_RESTART_FIXED_INDEX);
        // A stored value that disagrees: the fixed cap must ignore it.
        executor.primitiveRestartIndex(2);

        executor.drawElements(GL_TRIANGLE_STRIP, 7, GL_UNSIGNED_SHORT, 0L);

        assertEquals(2, sink.draws.size(),
                "the fixed cap restarts on 0xFFFF for a uint16 index, not the stored value");
        assertStreamedIndices(sink, sink.draws.get(0), new int[] {0, 1, 2});
        assertStreamedIndices(sink, sink.draws.get(1), new int[] {3, 4, 5});
    }

    private static void assertStreamedIndices(DirectGlExecutorTest.FakeSink sink,
                                              DirectGlExecutorTest.FakeSink.Draw draw,
                                              int[] expected) {
        ByteBuffer streamed = sink.bufferBytes.get(draw.indices().bufferHandle());
        int base = (int) draw.indices().offsetBytes();
        assertEquals(expected.length, draw.indices().indexCount());
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], streamed.getShort(base + i * 2) & 0xFFFF,
                    "streamed index " + i);
        }
    }

    /** A VAO with one vec2 array and the given uint16 element buffer. */
    private static void bindStrip(DirectGlExecutor executor, short[] indices, int vertices) {
        int vao = executor.genVertexArrays();
        executor.bindVertexArray(vao);
        int buffer = executor.genBuffers();
        executor.bindBuffer(GL_ARRAY_BUFFER, buffer);
        executor.bufferData(GL_ARRAY_BUFFER,
                ByteBuffer.allocateDirect(vertices * 8).order(ByteOrder.nativeOrder()),
                GL_STATIC_DRAW);
        executor.vertexAttribPointer(0, 2, GL_FLOAT, false, 8, 0);
        executor.enableVertexAttribArray(0);
        int elements = executor.genBuffers();
        executor.bindBuffer(GL_ELEMENT_ARRAY_BUFFER, elements);
        ByteBuffer elementBytes = ByteBuffer.allocateDirect(indices.length * 2)
                .order(ByteOrder.nativeOrder());
        elementBytes.asShortBuffer().put(indices);
        executor.bufferData(GL_ELEMENT_ARRAY_BUFFER, elementBytes, GL_STATIC_DRAW);
    }

    // -- BH11-9 / C2 ------------------------------------------------------------------

    @Test
    void texImage3DContentDropIsCounted() {
        DirectGlExecutor executor = new DirectGlExecutor();
        long before = DirectGlRefusalCensus.count(
                DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE);

        executor.texImage3D(GL_TEXTURE_3D, 0, GL_RGBA, 4, 4, 4, 0, GL_RGBA,
                GL_UNSIGNED_BYTE, directBytes(new byte[4 * 4 * 4 * 4]));

        assertEquals(before + 1, DirectGlRefusalCensus.count(
                        DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE),
                "a 3D upload's content loss is a census number, not silence");
    }

    @Test
    void texSubImage1DContentDropIsCounted() {
        DirectGlExecutor executor = new DirectGlExecutor();
        long before = DirectGlRefusalCensus.count(
                DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE);

        executor.texSubImage1D(GL_TEXTURE_2D, 0, 0, 4, GL_RGBA, GL_UNSIGNED_BYTE,
                directBytes(new byte[4 * 4]));

        assertEquals(before + 1, DirectGlRefusalCensus.count(
                        DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE));
    }

    @Test
    void compressedTexImageContentDropIsCounted() {
        DirectGlExecutor executor = new DirectGlExecutor();
        int texture = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_2D, texture);
        long before = DirectGlRefusalCensus.count(
                DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE);

        executor.compressedTexImage2D(GL_TEXTURE_2D, 0, GL_COMPRESSED_RGBA_S3TC_DXT1, 4, 4, 0,
                directBytes(new byte[8]));

        assertEquals(before + 1, DirectGlRefusalCensus.count(
                        DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE),
                "a compressed upload's content loss is a census number, not silence");
        assertEquals(4, executor.getTexLevelParameteri(GL_TEXTURE_2D, 0, 0x1000),
                "its dimensions still record");
    }

    // -- C1 ---------------------------------------------------------------------------

    @Test
    void rgbaPacked8888NonRevUnrotates() {
        DirectGlRuntime runtime = new DirectGlRuntime();
        // Memory order for (RGBA, UNSIGNED_INT_8_8_8_8) is A,B,G,R per pixel.
        ByteBuffer out = runtime.resourceStore.toRgba(1, 1, GL_RGBA,
                GL_UNSIGNED_INT_8_8_8_8, directBytes(new byte[] {0x44, 0x33, 0x22, 0x11}));
        assertEquals((byte) 0x11, out.get(0), "red comes from the word's top byte");
        assertEquals((byte) 0x22, out.get(1));
        assertEquals((byte) 0x33, out.get(2));
        assertEquals((byte) 0x44, out.get(3));
    }

    @Test
    void bgraPacked8888NonRevUnrotates() {
        DirectGlRuntime runtime = new DirectGlRuntime();
        // Memory order for (BGRA, UNSIGNED_INT_8_8_8_8) is A,R,G,B per pixel.
        ByteBuffer out = runtime.resourceStore.toRgba(1, 1, GL_BGRA,
                GL_UNSIGNED_INT_8_8_8_8, directBytes(new byte[] {0x44, 0x11, 0x22, 0x33}));
        assertEquals((byte) 0x11, out.get(0));
        assertEquals((byte) 0x22, out.get(1));
        assertEquals((byte) 0x33, out.get(2));
        assertEquals((byte) 0x44, out.get(3));
    }

    @Test
    void rgbaPacked8888RevPassesThrough() {
        DirectGlRuntime runtime = new DirectGlRuntime();
        // Memory order for (RGBA, UNSIGNED_INT_8_8_8_8_REV) is R,G,B,A already.
        byte[] source = {0x11, 0x22, 0x33, 0x44};
        ByteBuffer out = runtime.resourceStore.toRgba(1, 1, GL_RGBA,
                GL_UNSIGNED_INT_8_8_8_8_REV, directBytes(source));
        for (int i = 0; i < source.length; i++) {
            assertEquals(source[i], out.get(i), "byte " + i + " is untouched");
        }
    }

    @Test
    void unconvertedPackedShapeIsCountedAndDropped() {
        DirectGlRuntime runtime = new DirectGlRuntime();
        long before = DirectGlRefusalCensus.count(
                DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE);

        ByteBuffer out = runtime.resourceStore.toRgba(1, 1, GL_RGBA,
                GL_UNSIGNED_INT_2_10_10_10_REV, directBytes(new byte[] {1, 2, 3, 4}));

        assertNull(out, "a packed 2_10_10_10 word is not four channel bytes");
        assertEquals(before + 1, DirectGlRefusalCensus.count(
                        DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE),
                "and the drop is counted instead of passing the word through as RGBA8");
    }

    // -- C3 ---------------------------------------------------------------------------

    @Test
    void overlappingSameBufferCopyReadsThePreCopyBytes() {
        DirectGlExecutor executor = executorWithSequenceBuffer();

        executor.copyBufferSubData(GL_COPY_READ_BUFFER, GL_COPY_WRITE_BUFFER, 0, 4, 8);

        ByteBuffer out = readSequence(executor);
        byte[] expected = {0, 1, 2, 3, 0, 1, 2, 3, 4, 5, 6, 7, 12, 13, 14, 15};
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], out.get(i),
                    "byte " + i + " (a front-to-back alias copy would repeat 0..3 at 8..11)");
        }
    }

    @Test
    void nonOverlappingSameBufferCopyStillCopies() {
        DirectGlExecutor executor = executorWithSequenceBuffer();

        executor.copyBufferSubData(GL_COPY_READ_BUFFER, GL_COPY_WRITE_BUFFER, 8, 0, 4);

        ByteBuffer out = readSequence(executor);
        byte[] expected = {8, 9, 10, 11, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15};
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], out.get(i), "byte " + i);
        }
    }

    /** One 16-byte buffer holding bytes 0..15, bound to array + copy read + copy write. */
    private static DirectGlExecutor executorWithSequenceBuffer() {
        DirectGlExecutor executor = new DirectGlExecutor();
        int buffer = executor.genBuffers();
        executor.bindBuffer(GL_ARRAY_BUFFER, buffer);
        byte[] sequence = new byte[16];
        for (int i = 0; i < sequence.length; i++) {
            sequence[i] = (byte) i;
        }
        executor.bufferData(GL_ARRAY_BUFFER, directBytes(sequence), GL_STATIC_DRAW);
        executor.bindBuffer(GL_COPY_READ_BUFFER, buffer);
        executor.bindBuffer(GL_COPY_WRITE_BUFFER, buffer);
        return executor;
    }

    private static ByteBuffer readSequence(DirectGlExecutor executor) {
        ByteBuffer out = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder());
        executor.getBufferSubData(GL_ARRAY_BUFFER, 0, out);
        return out;
    }

    // -- helpers ----------------------------------------------------------------------

    private static DirectGlExecutor executorWithSink(DirectGlExecutorTest.FakeSink sink) {
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        return executor;
    }

    private static ByteBuffer directBytes(byte[] bytes) {
        ByteBuffer buffer = ByteBuffer.allocateDirect(bytes.length).order(ByteOrder.nativeOrder());
        buffer.put(bytes).flip();
        return buffer;
    }

    /** A linked program with one vec2 attribute (location 0), used and ready to draw. */
    private static DirectGlExecutor executorWithProgram(DirectGlExecutorTest.FakeSink sink) {
        DirectGlExecutor executor = executorWithSink(sink);
        int program = executor.createProgram();
        int vs = executor.createShader(GL_VERTEX_SHADER);
        executor.shaderSource(vs, """
                #version 120
                attribute vec2 position;
                void main() { gl_Position = vec4(position, 0.0, 1.0); }
                """);
        executor.attachShader(program, vs);
        int fs = executor.createShader(GL_FRAGMENT_SHADER);
        executor.shaderSource(fs, """
                #version 120
                void main() { gl_FragColor = vec4(1.0); }
                """);
        executor.attachShader(program, fs);
        executor.linkProgram(program);
        Assumptions.assumeTrue(executor.getProgrami(program, GL_LINK_STATUS) == 1,
                "shader compiler unavailable or translator refused in this JVM");
        executor.useProgram(program);
        return executor;
    }

    /** A linked program with vec2 position (location 0) and vec4 color (location 1). */
    private static DirectGlExecutor executorWithTwoAttribProgram(
            DirectGlExecutorTest.FakeSink sink) {
        DirectGlExecutor executor = executorWithSink(sink);
        int program = executor.createProgram();
        int vs = executor.createShader(GL_VERTEX_SHADER);
        executor.shaderSource(vs, """
                #version 120
                attribute vec2 position;
                attribute vec4 color;
                varying vec4 vColor;
                void main() { vColor = color; gl_Position = vec4(position, 0.0, 1.0); }
                """);
        executor.attachShader(program, vs);
        int fs = executor.createShader(GL_FRAGMENT_SHADER);
        executor.shaderSource(fs, """
                #version 120
                varying vec4 vColor;
                void main() { gl_FragColor = vColor; }
                """);
        executor.attachShader(program, fs);
        executor.linkProgram(program);
        Assumptions.assumeTrue(executor.getProgrami(program, GL_LINK_STATUS) == 1,
                "shader compiler unavailable or translator refused in this JVM");
        executor.useProgram(program);
        return executor;
    }

    /** Binds a VAO whose only array is location 0: three vec2 positions. */
    private static void bindPositionArray(DirectGlExecutor executor) {
        int vao = executor.genVertexArrays();
        executor.bindVertexArray(vao);
        int buffer = executor.genBuffers();
        executor.bindBuffer(GL_ARRAY_BUFFER, buffer);
        ByteBuffer vertices = ByteBuffer.allocateDirect(3 * 8).order(ByteOrder.nativeOrder());
        vertices.asFloatBuffer().put(new float[] {0f, 0f, 1f, 0f, 0f, 1f});
        executor.bufferData(GL_ARRAY_BUFFER, vertices, GL_STATIC_DRAW);
        executor.vertexAttribPointer(0, 2, GL_FLOAT, false, 8, 0);
        executor.enableVertexAttribArray(0);
    }
}
