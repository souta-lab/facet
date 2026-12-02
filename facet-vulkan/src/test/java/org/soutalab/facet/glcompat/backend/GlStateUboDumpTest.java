package org.soutalab.facet.glcompat.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.BlockBufferDesc;
import org.soutalab.facet.glcompat.backend.DirectGlExecutorTest.FakeSink;

/**
 * The GLSTATE UBO readout's contract (R-287 discrimination instrument,
 * DIAG-R287-PRESENTATION section 4): the decode reads the family's std140
 * member offsets in the shadow's own byte order and at the resolved offset,
 * not at zero; emission is change-only per (program, block), so the family's
 * tens of thousands of draws per frame print one line per distinct supply
 * state; the byte-less forms (the sink's zero stand-in, a materialised buffer
 * with no CPU shadow) print as themselves instead of as fabricated values;
 * and the seat wiring is proven end to end - a guest draw under a program
 * whose uniform block listens at point 0 produces the line from the crafted
 * buffer bytes, and an identical second draw produces none.
 */
final class GlStateUboDumpTest {

    private static final int GL_TRIANGLES = 0x0004;
    private static final int GL_ARRAY_BUFFER = 0x8892;
    private static final int GL_UNIFORM_BUFFER = 0x8A11;
    private static final int GL_FLOAT = 0x1406;
    private static final int GL_STATIC_DRAW = 0x88E4;
    private static final int GL_VERTEX_SHADER = 0x8B31;
    private static final int GL_FRAGMENT_SHADER = 0x8B30;
    private static final int GL_LINK_STATUS = 0x8B82;

    private static final String BLOCK_VERTEX = """
            #version 120
            attribute vec2 position;
            void main() { gl_Position = vec4(position, 0.0, 1.0); }
            """;

    private static final String GLSTATE_FRAGMENT = """
            #version 120
            layout(std140, binding = 0) uniform GLSTATE { vec4 fogColor; float fogEnd; };
            void main() { gl_FragColor = fogColor + vec4(fogEnd); }
            """;

    @AfterEach
    void disarm() {
        GlStateUboDump.setEnabledForTest(false);
        GlStateUboDump.resetForTest();
    }

    // -- the decode -------------------------------------------------------------

    /** A 256-byte shadow whose second half carries a crafted GLSTATE block. */
    private static ByteBuffer glstateShadow(float fogEnd) {
        ByteBuffer shadow = ByteBuffer.allocateDirect(256).order(ByteOrder.nativeOrder());
        var floats = shadow.asFloatBuffer();
        int base = 32; // the block sits at byte offset 128, not at zero
        floats.put(base + 0, 1.0f);   // mvp diagonal
        floats.put(base + 5, 1.0f);
        floats.put(base + 10, 1.0f);
        floats.put(base + 15, 1.0f);
        floats.put(base + 16, 100.0f); // position_floor
        floats.put(base + 17, 64.0f);
        floats.put(base + 18, -32.0f);
        floats.put(base + 20, 0.5f);   // position_fract
        floats.put(base + 21, 0.25f);
        floats.put(base + 22, 0.75f);
        floats.put(base + 24, 0.7f);   // fog color
        floats.put(base + 25, 0.8f);
        floats.put(base + 26, 0.9f);
        floats.put(base + 27, 1.0f);
        floats.put(base + 28, 0.0f);   // fog density
        floats.put(base + 29, 768.0f); // fog start
        floats.put(base + 30, fogEnd); // fog end
        floats.put(base + 31, 1.0f / 256.0f); // fog scale
        return shadow;
    }

    private static BlockBufferDesc desc(long sinkHandle, long offset) {
        return new BlockBufferDesc(0, sinkHandle, offset, -1L);
    }

    @Test
    void decodeReadsTheFogMembersAtTheLayoutOffsetsAndTheResolvedOffset() {
        GlStateUboDump.resetForTest();
        GlStateUboDump.setEnabledForTest(true);

        String out = captureStdout(() -> GlStateUboDump.noteBlock(
                36, 0, "GLSTATE", 19, new long[] {128L, 128L}, desc(4242L, 128L),
                glstateShadow(1024.0f)));

        assertEquals(1, GlStateUboDump.linesForTest());
        assertTrue(out.contains("FACET_GLSTATE_UBO prog=36 block=0 name=GLSTATE"),
                "the line names the program and block: " + out);
        assertTrue(out.contains("guestBuf=19"), "the guest buffer is named: " + out);
        assertTrue(out.contains("range=[128,128)"), "the indexed range is stated: " + out);
        assertTrue(out.contains("camFloor=(100.0,64.0,-32.0)"),
                "position_floor decodes from offset 64 of the block: " + out);
        assertTrue(out.contains("camFract=(0.5,0.25,0.75)"),
                "position_fract decodes from offset 80 of the block: " + out);
        assertTrue(out.contains("fogColor=(0.7,0.8,0.9,1.0)"),
                "the fog colour decodes from offset 96 of the block: " + out);
        assertTrue(out.contains("fogStart=768.0"), "fog start at offset 116: " + out);
        assertTrue(out.contains("fogEnd=1024.0"),
                "fog end at offset 120 - read at the resolved offset 128, not at zero: " + out);
        assertTrue(out.contains("fogScale=0.00390625"), "fog scale at offset 124: " + out);
        String hex = out.substring(out.indexOf("hex=") + 4).strip();
        assertEquals(256, hex.length(), "the full 128 bytes ride along as hex: " + out);
        String endBytes = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN
                ? "00008044" : "44800000";
        assertEquals(endBytes, hex.substring(240, 248),
                "the raw bytes at the fog-end offset are 1024.0f in the shadow's order: " + hex);
    }

    @Test
    void anUnchangedSupplyPrintsOnceAndAChangedBytePrintsAgain() {
        GlStateUboDump.resetForTest();
        GlStateUboDump.setEnabledForTest(true);
        ByteBuffer shadow = glstateShadow(1024.0f);

        String first = captureStdout(() -> {
            GlStateUboDump.noteBlock(36, 0, "GLSTATE", 19, null, desc(4242L, 128L), shadow);
            GlStateUboDump.noteBlock(36, 0, "GLSTATE", 19, null, desc(4242L, 128L), shadow);
            GlStateUboDump.noteBlock(36, 0, "GLSTATE", 19, null, desc(4242L, 128L), shadow);
        });
        assertEquals(1, GlStateUboDump.linesForTest(),
                "three draws under one supply state print one line");
        assertEquals(1, occurrences(first, "FACET_GLSTATE_UBO prog=36"));

        shadow.asFloatBuffer().put(32 + 30, 512.0f);
        String second = captureStdout(() ->
                GlStateUboDump.noteBlock(36, 0, "GLSTATE", 19, null, desc(4242L, 128L), shadow));
        assertEquals(2, GlStateUboDump.linesForTest(), "a rewritten fog end is a new state");
        assertTrue(second.contains("fogEnd=512.0"), "the new value is what prints: " + second);
    }

    // -- the byte-less forms ------------------------------------------------------

    @Test
    void theZeroStandinPrintsAsItself() {
        GlStateUboDump.resetForTest();
        GlStateUboDump.setEnabledForTest(true);

        String out = captureStdout(() -> GlStateUboDump.noteBlock(
                36, 0, "GLSTATE", 0, null, desc(0L, 0L), null));

        assertEquals(1, GlStateUboDump.linesForTest());
        assertTrue(out.contains("form=standin-zero"),
                "no buffer at the point means the shader reads zeros, stated as such: " + out);
        assertFalse(out.contains("hex="), "no bytes are fabricated for the stand-in: " + out);
    }

    @Test
    void aMaterialisedBufferWithoutAShadowPrintsAsItself() {
        GlStateUboDump.resetForTest();
        GlStateUboDump.setEnabledForTest(true);

        String out = captureStdout(() -> GlStateUboDump.noteBlock(
                36, 0, "GLSTATE", 19, null, desc(4242L, 0L), null));

        assertTrue(out.contains("form=no-shadow"),
                "a sink buffer with no CPU shadow at this seat is stated, not decoded: " + out);
        assertFalse(out.contains("fogEnd="), "no values are invented: " + out);
    }

    @Test
    void aShortShadowPrintsItsBytesWithoutTheDecode() {
        GlStateUboDump.resetForTest();
        GlStateUboDump.setEnabledForTest(true);
        ByteBuffer shortShadow = ByteBuffer.allocateDirect(100).order(ByteOrder.nativeOrder());

        String out = captureStdout(() -> GlStateUboDump.noteBlock(
                36, 0, "GLSTATE", 19, null, desc(4242L, 0L), shortShadow));

        assertTrue(out.contains("bytes=100"), "what is there is what prints: " + out);
        assertFalse(out.contains("fogEnd="),
                "under 128 bytes the layout decode does not run: " + out);
        String hex = out.substring(out.indexOf("hex=") + 4).strip();
        assertEquals(200, hex.length(), "the hex covers exactly the available bytes");
    }

    // -- the bound and the disarmed state -----------------------------------------

    @Test
    void defaultBoundIsThePrePropertyBound() {
        assertEquals(512, GlStateUboDump.DEFAULT_MAX_LINES);
        assertEquals(GlStateUboDump.DEFAULT_MAX_LINES, GlStateUboDump.MAX_LINES,
                "with the property unset the bound resolves to the default");
    }

    @Test
    void changedStatesStopAtTheBoundAndTheCapIsMarkedOnce() {
        GlStateUboDump.resetForTest();
        GlStateUboDump.setEnabledForTest(true);
        ByteBuffer shadow = glstateShadow(1024.0f);

        String out = captureStdout(() -> {
            for (int i = 0; i < GlStateUboDump.MAX_LINES + 3; i++) {
                shadow.asFloatBuffer().put(32, (float) i);
                GlStateUboDump.noteBlock(36, 0, "GLSTATE", 19, null, desc(4242L, 128L), shadow);
            }
        });

        assertEquals(GlStateUboDump.MAX_LINES, GlStateUboDump.linesForTest(),
                "distinct states stop at the bound");
        assertEquals(3, GlStateUboDump.suppressedForTest(),
                "the states past the bound are counted as suppressed");
        assertTrue(GlStateUboDump.capMarkedForTest(), "the cap was marked");
        assertEquals(1, occurrences(out, "FACET_GLSTATE_UBO_CAP limit=" + GlStateUboDump.MAX_LINES),
                "exactly one cap marker line is printed: " + out);
    }

    @Test
    void disarmedDumpPrintsAndMarksNothing() {
        GlStateUboDump.resetForTest();
        GlStateUboDump.setEnabledForTest(false);

        String out = captureStdout(() -> GlStateUboDump.noteBlock(
                36, 0, "GLSTATE", 19, null, desc(4242L, 128L), glstateShadow(1024.0f)));

        assertEquals(0, GlStateUboDump.linesForTest());
        assertEquals(0, GlStateUboDump.suppressedForTest());
        assertTrue(out.isEmpty(), "a disarmed dump is silent: " + out);
    }

    // -- the seat, end to end -------------------------------------------------------

    private static int link(DirectGlExecutor executor, String fragmentSource) {
        int program = executor.createProgram();
        int vs = executor.createShader(GL_VERTEX_SHADER);
        executor.shaderSource(vs, BLOCK_VERTEX);
        executor.attachShader(program, vs);
        int fs = executor.createShader(GL_FRAGMENT_SHADER);
        executor.shaderSource(fs, fragmentSource);
        executor.attachShader(program, fs);
        executor.linkProgram(program);
        Assumptions.assumeTrue(executor.getProgrami(program, GL_LINK_STATUS) == 1,
                "shader compiler unavailable or translator refused in this JVM");
        return program;
    }

    private static void drawOnce(DirectGlExecutor executor, int program) {
        int vbo = executor.genBuffers();
        executor.bindBuffer(GL_ARRAY_BUFFER, vbo);
        ByteBuffer vertices = ByteBuffer.allocateDirect(3 * 2 * 4).order(ByteOrder.nativeOrder());
        vertices.asFloatBuffer().put(new float[] {-1f, -1f, 1f, -1f, 0f, 1f});
        executor.bufferData(GL_ARRAY_BUFFER, vertices, GL_STATIC_DRAW);
        int vao = executor.genVertexArrays();
        executor.bindVertexArray(vao);
        executor.vertexAttribPointer(0, 2, GL_FLOAT, false, 8, 0);
        executor.enableVertexAttribArray(0);
        executor.useProgram(program);
        executor.drawArrays(GL_TRIANGLES, 0, 3);
    }

    @Test
    void aDrawUnderAPointZeroBlockPrintsTheCraftedValuesOnce() {
        DirectGlExecutor executor = new DirectGlExecutor();
        FakeSink sink = new FakeSink();
        executor.setSink(sink);
        int program = link(executor, GLSTATE_FRAGMENT);

        int ubo = executor.genBuffers();
        executor.bindBufferBase(GL_UNIFORM_BUFFER, 0, ubo);
        ByteBuffer block = ByteBuffer.allocateDirect(128).order(ByteOrder.nativeOrder());
        block.asFloatBuffer().put(30, 1024.0f);
        block.asFloatBuffer().put(29, 768.0f);
        executor.bufferData(GL_UNIFORM_BUFFER, block, GL_STATIC_DRAW);

        GlStateUboDump.resetForTest();
        GlStateUboDump.setEnabledForTest(true);
        String first = captureStdout(() -> drawOnce(executor, program));
        String second = captureStdout(() -> drawOnce(executor, program));

        assertTrue(first.contains("FACET_GLSTATE_UBO prog=" + program + " block=0 name=GLSTATE"),
                "the draw seat fires for the point-0 block: " + first);
        assertTrue(first.contains("fogEnd=1024.0"),
                "the crafted fog end is what the line reports: " + first);
        assertTrue(first.contains("fogStart=768.0"),
                "the crafted fog start is what the line reports: " + first);
        assertEquals(1, GlStateUboDump.linesForTest(),
                "the identical second draw adds no line");
        assertFalse(second.contains("FACET_GLSTATE_UBO prog="),
                "change-only emission holds at the seat too: " + second);
    }

    // -- helpers ----------------------------------------------------------------

    private static String captureStdout(Runnable body) {
        PrintStream original = System.out;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
        try {
            body.run();
        } finally {
            System.setOut(original);
        }
        return buffer.toString(StandardCharsets.UTF_8);
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        int at = 0;
        while ((at = text.indexOf(needle, at)) >= 0) {
            count++;
            at += needle.length();
        }
        return count;
    }
}
