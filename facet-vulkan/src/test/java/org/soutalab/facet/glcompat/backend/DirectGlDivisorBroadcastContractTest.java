package org.soutalab.facet.glcompat.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.glcompat.VertexBindingSpan;
import org.soutalab.facet.glcompat.backend.DirectGlDropCensus.Reason;
import org.soutalab.facet.glcompat.capture.ModProfileCensus;

/**
 * The divisor-broadcast contract behind fp2's (B2) (LEG-FP2-63-DISCRIM-2026-12-02,
 * derivation in FIX-FP2-B2-BINDING-2026-12-02): fp2's render index configures
 * attribute 0 of every level VAO from a small per-level positions table as an
 * integer vec4 with divisor 1 - a per-instance attribute whose element the
 * indirect command's baseInstance selects - while attributes 1+ ride the bake
 * arena per-vertex. The divisor call itself (GL33.glVertexAttribDivisor) used
 * to have no route through the GL-less surface, so the backend recorded the
 * attribute as per-vertex and the repack bounds-checked it over the command's
 * bake-arena vertex range (millions) against the positions table's shadow
 * (64 KiB): every far tile was refused as an indirect extent skip.
 * <p>
 * The pinned shape: with the divisor recorded, an instanceCount == 1 draw
 * materializes the selected element as a constant (broadcast) column in the
 * repacked stream - the value every vertex reads in GL - so a command whose
 * per-vertex range is legitimately large assembles as long as the selected
 * element is inside the attribute's own extent. An element past that extent
 * is refused and counted exactly as before (an indirect extent skip, no
 * Breach). A multi-instance draw carrying a divisor attribute stays refused:
 * per-instance stepping is not expressible in a per-vertex stream.
 * <p>
 * <p>
 * The selected element follows the GL 4.6 definition - floor(instance /
 * divisor) + baseinstance, where instance is the instance's ordinal within
 * the draw - so the single instance a broadcast serves reads the base
 * instance itself, at any divisor. The original tests are the divisor-1
 * regression pin (the spec reading and a divided-base-instance reading
 * coincide at divisor 1, which is why fp2 never exposed the difference);
 * the divisor 2 / 3 tests pin the general form, including the bounds check
 * judging the spec element rather than a divided one.
 * <p>
 * The geometry is the fp2 shape shrunk: a 4-slot positions table (16 bytes
 * per slot), an 8-vertex arena pair behind it, indices {0,1,2}.
 */
final class DirectGlDivisorBroadcastContractTest {

    private static final int GL_ARRAY_BUFFER = 0x8892;
    private static final int GL_ELEMENT_ARRAY_BUFFER = 0x8893;
    private static final int GL_DRAW_INDIRECT_BUFFER = 0x8F3F;
    private static final int GL_STATIC_DRAW = 0x88E4;
    private static final int GL_FLOAT = 0x1406;
    private static final int GL_INT = 0x1404;
    private static final int GL_UNSIGNED_INT = 0x1405;
    private static final int GL_TRIANGLES = 0x0004;
    private static final int GL_VERTEX_SHADER = 0x8B31;
    private static final int GL_FRAGMENT_SHADER = 0x8B30;
    private static final int GL_LINK_STATUS = 0x8B82;

    /** Slots in the positions table; slot k holds (1000+k, 2000+k, 3000+k, 4000+k). */
    private static final int SLOTS = 4;
    /** Packed stream stride: slot(16) + vec3 slot(12) + vec2 slot(8). */
    private static final int PACKED_STRIDE = 36;

    private static DirectGlExecutor executorWith(DirectGlExecutorTest.FakeSink sink) {
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        return executor;
    }

    private static int linkProgram(DirectGlExecutor executor) {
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
                uniform sampler2D tex;
                void main() { gl_FragColor = texture2D(tex, vec2(0.5)); }
                """);
        executor.attachShader(program, fs);
        executor.linkProgram(program);
        Assumptions.assumeTrue(executor.getProgrami(program, GL_LINK_STATUS) == 1,
                "shader compiler unavailable or translator refused in this JVM");
        return program;
    }

    /** The fp2 shape: divisor-1 ivec4 positions table + per-vertex vec3/vec2 arena, indices {0,1,2}. */
    private static void bindFp2Shape(DirectGlExecutor executor) {
        bindFp2Shape(executor, 1);
    }

    /** The fp2 shape with the positions table's attribute divisor set to {@code divisor}. */
    private static void bindFp2Shape(DirectGlExecutor executor, int divisor) {
        int vao = executor.genVertexArrays();
        executor.bindVertexArray(vao);
        int positions = executor.genBuffers();
        executor.bindBuffer(GL_ARRAY_BUFFER, positions);
        ByteBuffer positionData = ByteBuffer.allocateDirect(SLOTS * 16).order(ByteOrder.nativeOrder());
        for (int k = 0; k < SLOTS; k++) {
            positionData.putInt(k * 16, 1000 + k);
            positionData.putInt(k * 16 + 4, 2000 + k);
            positionData.putInt(k * 16 + 8, 3000 + k);
            positionData.putInt(k * 16 + 12, 4000 + k);
        }
        executor.bufferData(GL_ARRAY_BUFFER, positionData, GL_STATIC_DRAW);
        executor.vertexAttribIPointer(0, 4, GL_INT, 16, 0);
        executor.enableVertexAttribArray(0);
        executor.vertexAttribDivisor(0, divisor);
        int arena = executor.genBuffers();
        executor.bindBuffer(GL_ARRAY_BUFFER, arena);
        ByteBuffer arenaData = ByteBuffer.allocateDirect(8 * 12).order(ByteOrder.nativeOrder());
        for (int v = 0; v < 8; v++) {
            arenaData.putFloat(v * 12, v * 10f + 1f);
            arenaData.putFloat(v * 12 + 4, v * 10f + 2f);
            arenaData.putFloat(v * 12 + 8, v * 10f + 3f);
        }
        executor.bufferData(GL_ARRAY_BUFFER, arenaData, GL_STATIC_DRAW);
        executor.vertexAttribPointer(1, 3, GL_FLOAT, false, 12, 0);
        executor.enableVertexAttribArray(1);
        int texcoords = executor.genBuffers();
        executor.bindBuffer(GL_ARRAY_BUFFER, texcoords);
        ByteBuffer texcoordData = ByteBuffer.allocateDirect(8 * 8).order(ByteOrder.nativeOrder());
        for (int v = 0; v < 8; v++) {
            texcoordData.putFloat(v * 8, v + 0.5f);
            texcoordData.putFloat(v * 8 + 4, v + 0.25f);
        }
        executor.bufferData(GL_ARRAY_BUFFER, texcoordData, GL_STATIC_DRAW);
        executor.vertexAttribPointer(2, 2, GL_FLOAT, false, 8, 0);
        executor.enableVertexAttribArray(2);
        int element = executor.genBuffers();
        executor.bindBuffer(GL_ELEMENT_ARRAY_BUFFER, element);
        ByteBuffer indexData = ByteBuffer.allocateDirect(3 * 4).order(ByteOrder.nativeOrder());
        indexData.putInt(0, 0);
        indexData.putInt(4, 1);
        indexData.putInt(8, 2);
        executor.bufferData(GL_ELEMENT_ARRAY_BUFFER, indexData, GL_STATIC_DRAW);
    }

    private static void putElementsCommand(ByteBuffer commands, int at, int count, int instanceCount,
                                           int firstIndex, int baseVertex, int baseInstance) {
        commands.putInt(at, count);
        commands.putInt(at + 4, instanceCount);
        commands.putInt(at + 8, firstIndex);
        commands.putInt(at + 12, baseVertex);
        commands.putInt(at + 16, baseInstance);
    }

    private static void bindCommands(DirectGlExecutor executor, ByteBuffer commands) {
        int buffer = executor.genBuffers();
        executor.bindBuffer(GL_DRAW_INDIRECT_BUFFER, buffer);
        executor.bufferData(GL_DRAW_INDIRECT_BUFFER, commands, GL_STATIC_DRAW);
    }

    /**
     * Asserts the streamed span carries, at every vertex, the broadcast element
     * of the positions table in slot 0's column and the per-vertex arena values
     * (shifted by baseVertex) in the other two.
     */
    private static void assertStream(DirectGlExecutorTest.FakeSink sink, int slot, int baseVertex) {
        assertEquals(1, sink.draws.size(), "the draw submits exactly once");
        VertexBindingSpan span = sink.draws.get(0).vertices();
        assertEquals(PACKED_STRIDE, span.strideBytes(), "the packed stride covers all three columns");
        assertEquals(3, span.vertexCount(), "the span holds the draw's vertex range");
        ByteBuffer stream = sink.bufferBytes.get(span.bufferHandle());
        long base = span.offsetBytes();
        for (int v = 0; v < 3; v++) {
            long at = base + (long) v * PACKED_STRIDE;
            assertEquals(1000 + slot, stream.getInt((int) at),
                    "vertex " + v + " reads the selected element's x");
            assertEquals(2000 + slot, stream.getInt((int) at + 4),
                    "vertex " + v + " reads the selected element's y");
            assertEquals(3000 + slot, stream.getInt((int) at + 8),
                    "vertex " + v + " reads the selected element's z");
            assertEquals(4000 + slot, stream.getInt((int) at + 12),
                    "vertex " + v + " reads the selected element's level");
            int arenaVertex = baseVertex + v;
            assertEquals(arenaVertex * 10f + 1f, stream.getFloat((int) at + 16),
                    "vertex " + v + " keeps its own arena x");
            assertEquals(arenaVertex * 10f + 2f, stream.getFloat((int) at + 20),
                    "vertex " + v + " keeps its own arena y");
            assertEquals(arenaVertex * 10f + 3f, stream.getFloat((int) at + 24),
                    "vertex " + v + " keeps its own arena z");
            assertEquals(arenaVertex + 0.5f, stream.getFloat((int) at + 28),
                    "vertex " + v + " keeps its own texcoord u");
            assertEquals(arenaVertex + 0.25f, stream.getFloat((int) at + 32),
                    "vertex " + v + " keeps its own texcoord v");
        }
    }

    @Test
    void indirectCommandBroadcastsTheSelectedElementAndDraws() {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        executor.useProgram(linkProgram(executor));
        bindFp2Shape(executor);
        long skipsBefore = DirectGlDropCensus.indirectExtentSkips();
        ModProfileCensus.resetForTest();
        ModProfileCensus.noteFiring("fp2-opengl45");
        try {
            // baseVertex 5 puts the per-vertex range at arena vertices 5, 6, 7;
            // baseInstance 3 selects the last positions slot. Before the fix the
            // divisor was unrecorded, so attribute 0 was bounds-checked as a
            // per-vertex attribute over vertices 5..7 against the 64-byte table
            // and the command was refused as an indirect extent skip.
            ByteBuffer commands = ByteBuffer.allocateDirect(20).order(ByteOrder.nativeOrder());
            putElementsCommand(commands, 0, 3, 1, 0, 5, 3);
            bindCommands(executor, commands);

            executor.multiDrawElementsIndirect(GL_TRIANGLES, GL_UNSIGNED_INT, 0L, 1, 20);

            assertEquals(0, executor.droppedDraws(),
                    "an in-extent divisor command is not dropped");
            assertEquals(skipsBefore, DirectGlDropCensus.indirectExtentSkips(),
                    "no extent skip is counted for a draw that assembled");
            assertEquals(0, ModProfileCensus.breachCount());
            assertStream(sink, 3, 5);
        } finally {
            ModProfileCensus.resetForTest();
        }
    }

    @Test
    void indirectCommandPastThePositionsExtentStillSkips() {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        executor.useProgram(linkProgram(executor));
        bindFp2Shape(executor);
        long skipsBefore = DirectGlDropCensus.indirectExtentSkips();
        long repackBefore = DirectGlDropCensus.count(Reason.REPACK_FAILED);
        ModProfileCensus.resetForTest();
        ModProfileCensus.noteFiring("fp2-opengl45");
        try {
            // baseInstance 4 is one past the table's 4 slots: the selected
            // element is genuinely out of range, so the refusal stands - as the
            // same indirect extent skip, with no Breach.
            ByteBuffer commands = ByteBuffer.allocateDirect(20).order(ByteOrder.nativeOrder());
            putElementsCommand(commands, 0, 3, 1, 0, 5, 4);
            bindCommands(executor, commands);

            executor.multiDrawElementsIndirect(GL_TRIANGLES, GL_UNSIGNED_INT, 0L, 1, 20);

            assertEquals(0, sink.draws.size(), "the refused command submits nothing");
            assertEquals(1, executor.droppedDraws(), "the draw is still dropped");
            assertEquals(skipsBefore + 1, DirectGlDropCensus.indirectExtentSkips(),
                    "an out-of-extent element counts as the same skip as before");
            assertEquals(repackBefore, DirectGlDropCensus.count(Reason.REPACK_FAILED),
                    "no repack_failed is charged for an indirect refusal");
            assertEquals(0, ModProfileCensus.breachCount(),
                    "an indirect extent refusal charges no profile Breach");
        } finally {
            ModProfileCensus.resetForTest();
        }
    }

    @Test
    void directDrawBroadcastsElementZero() {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        executor.useProgram(linkProgram(executor));
        bindFp2Shape(executor);
        ModProfileCensus.resetForTest();
        try {
            // A direct draw has firstInstance 0, so the divisor attribute reads
            // element 0 constantly - the broadcast supplies exactly that.
            executor.drawElementsBaseVertex(GL_TRIANGLES, 3, GL_UNSIGNED_INT, 0L, 5);

            assertEquals(0, executor.droppedDraws(), "the direct draw is not dropped");
            assertStream(sink, 0, 5);
        } finally {
            ModProfileCensus.resetForTest();
        }
    }

    @Test
    void multiInstanceDrawWithDivisorAttribStaysRefused() {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        executor.useProgram(linkProgram(executor));
        bindFp2Shape(executor);
        long refusedBefore = DirectGlDropCensus.count(Reason.INSTANCED_DRAW_REFUSED);
        ModProfileCensus.resetForTest();
        ModProfileCensus.noteFiring("fp2-opengl45");
        try {
            // Two instances would need the attribute to step per instance; a
            // per-vertex stream cannot express that, so the refusal stands.
            ByteBuffer commands = ByteBuffer.allocateDirect(20).order(ByteOrder.nativeOrder());
            putElementsCommand(commands, 0, 3, 2, 0, 5, 0);
            bindCommands(executor, commands);

            executor.multiDrawElementsIndirect(GL_TRIANGLES, GL_UNSIGNED_INT, 0L, 1, 20);

            assertEquals(0, sink.draws.size(), "the refused command submits nothing");
            assertEquals(1, executor.droppedDraws());
            assertEquals(refusedBefore + 1, DirectGlDropCensus.count(Reason.INSTANCED_DRAW_REFUSED),
                    "the multi-instance divisor shape keeps its refusal reason");
        } finally {
            ModProfileCensus.resetForTest();
        }
    }

    @Test
    void divisorElementIndexAddsTheBaseInstanceAfterTheDivision() {
        // The GL 4.6 form: floor(instance / divisor) + baseinstance, instance
        // the draw-relative ordinal. The base instance is never divided.
        assertEquals(3, DirectGlDrawAssembler.divisorElementIndex(3, 0, 2),
                "the single broadcast instance reads the base instance itself");
        assertEquals(3, DirectGlDrawAssembler.divisorElementIndex(3, 1, 2));
        assertEquals(4, DirectGlDrawAssembler.divisorElementIndex(3, 2, 2));
        assertEquals(4, DirectGlDrawAssembler.divisorElementIndex(3, 3, 2));
        assertEquals(2, DirectGlDrawAssembler.divisorElementIndex(2, 0, 3));
        assertEquals(2, DirectGlDrawAssembler.divisorElementIndex(2, 2, 3));
        assertEquals(3, DirectGlDrawAssembler.divisorElementIndex(2, 3, 3));
        assertEquals(1, DirectGlDrawAssembler.divisorElementIndex(0, 5, 3));
        assertEquals(11, DirectGlDrawAssembler.divisorElementIndex(7, 4, 1),
                "divisor 1 keeps the pre-fix reading: every instance steps");
        assertEquals(0, DirectGlDrawAssembler.divisorElementIndex(0, 0, 1),
                "the direct-draw shape (base instance 0) reads element 0");
    }

    @Test
    void indirectCommandWithDivisorTwoBroadcastsTheBaseInstanceElement() {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        executor.useProgram(linkProgram(executor));
        bindFp2Shape(executor, 2);
        long skipsBefore = DirectGlDropCensus.indirectExtentSkips();
        ModProfileCensus.resetForTest();
        ModProfileCensus.noteFiring("fp2-opengl45");
        try {
            // GL 4.6: the single instance (ordinal 0) reads element
            // floor(0 / 2) + baseInstance = 3. Dividing the base instance
            // instead would read element 1 - in extent, so the draw would
            // silently present the wrong slot's values.
            ByteBuffer commands = ByteBuffer.allocateDirect(20).order(ByteOrder.nativeOrder());
            putElementsCommand(commands, 0, 3, 1, 0, 5, 3);
            bindCommands(executor, commands);

            executor.multiDrawElementsIndirect(GL_TRIANGLES, GL_UNSIGNED_INT, 0L, 1, 20);

            assertEquals(0, executor.droppedDraws(),
                    "an in-extent divisor command is not dropped");
            assertEquals(skipsBefore, DirectGlDropCensus.indirectExtentSkips(),
                    "no extent skip is counted for a draw that assembled");
            assertEquals(0, ModProfileCensus.breachCount());
            assertStream(sink, 3, 5);
        } finally {
            ModProfileCensus.resetForTest();
        }
    }

    @Test
    void indirectCommandWithDivisorThreeBroadcastsTheBaseInstanceElement() {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        executor.useProgram(linkProgram(executor));
        bindFp2Shape(executor, 3);
        long skipsBefore = DirectGlDropCensus.indirectExtentSkips();
        ModProfileCensus.resetForTest();
        ModProfileCensus.noteFiring("fp2-opengl45");
        try {
            // Element floor(0 / 3) + 2 = 2; a divided base instance would
            // read element 0.
            ByteBuffer commands = ByteBuffer.allocateDirect(20).order(ByteOrder.nativeOrder());
            putElementsCommand(commands, 0, 3, 1, 0, 5, 2);
            bindCommands(executor, commands);

            executor.multiDrawElementsIndirect(GL_TRIANGLES, GL_UNSIGNED_INT, 0L, 1, 20);

            assertEquals(0, executor.droppedDraws(),
                    "an in-extent divisor command is not dropped");
            assertEquals(skipsBefore, DirectGlDropCensus.indirectExtentSkips(),
                    "no extent skip is counted for a draw that assembled");
            assertEquals(0, ModProfileCensus.breachCount());
            assertStream(sink, 2, 5);
        } finally {
            ModProfileCensus.resetForTest();
        }
    }

    @Test
    void indirectCommandWithDivisorThreePastTheSpecElementStillSkips() {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        executor.useProgram(linkProgram(executor));
        bindFp2Shape(executor, 3);
        long skipsBefore = DirectGlDropCensus.indirectExtentSkips();
        long repackBefore = DirectGlDropCensus.count(Reason.REPACK_FAILED);
        ModProfileCensus.resetForTest();
        ModProfileCensus.noteFiring("fp2-opengl45");
        try {
            // The spec element is floor(0 / 3) + 4 = 4, one past the table's
            // 4 slots, so the refusal stands. A divided base instance
            // (floor(4 / 3) = 1) would pass the bounds check and draw the
            // wrong element instead.
            ByteBuffer commands = ByteBuffer.allocateDirect(20).order(ByteOrder.nativeOrder());
            putElementsCommand(commands, 0, 3, 1, 0, 5, 4);
            bindCommands(executor, commands);

            executor.multiDrawElementsIndirect(GL_TRIANGLES, GL_UNSIGNED_INT, 0L, 1, 20);

            assertEquals(0, sink.draws.size(), "the refused command submits nothing");
            assertEquals(1, executor.droppedDraws(), "the draw is still dropped");
            assertEquals(skipsBefore + 1, DirectGlDropCensus.indirectExtentSkips(),
                    "an out-of-extent spec element counts as the same skip as before");
            assertEquals(repackBefore, DirectGlDropCensus.count(Reason.REPACK_FAILED),
                    "no repack_failed is charged for an indirect refusal");
            assertEquals(0, ModProfileCensus.breachCount(),
                    "an indirect extent refusal charges no profile Breach");
        } finally {
            ModProfileCensus.resetForTest();
        }
    }
}
