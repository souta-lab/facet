package org.soutalab.facet.glcompat.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import org.soutalab.facet.core.glcompat.VertexBindingSpan;
import org.soutalab.facet.glcompat.backend.DirectGlExecutorTest.FakeSink;
import org.soutalab.facet.vulkan.BufferStorageRecord;

/**
 * The draw gate's sink-sync restriction (shadow-diff-sync amendment, lead 4,
 * 2026-12-01): the gate used to call {@code ensureBufferInSink} for every
 * resolved attribute before the canonical/repack split, so a non-canonical
 * draw created a full sink copy of every source buffer - a copy the repack
 * never binds, since it copies the draw's range out of the store's shadows
 * into the stream ring. For fp2's 41 MB bake storage that pointless copy was
 * the allocation that crashed rerun #13. The pins: a repack draw submits and
 * creates no sink copy of any source buffer; a canonical draw still gets its
 * sink copy at the gate; and the wiring (shadow readiness for all attributes,
 * the sink sync only on the canonical branch and the element seat) holds in
 * source.
 * <p>
 * Conversion (#451): the canonical indexed seat is executed below too - its
 * element buffer gets a sink copy at the gate while the repack path creates
 * none. The remaining source pin covers the gate wiring shape, per AGENTS.md.
 */
final class DirectGlDrawAssemblerSinkGateContractTest {

    private static final int GL_ARRAY_BUFFER = 0x8892;
    private static final int GL_ELEMENT_ARRAY_BUFFER = 0x8893;
    private static final int GL_STATIC_DRAW = 0x88E4;
    private static final int GL_FLOAT = 0x1406;
    private static final int GL_UNSIGNED_INT = 0x1405;
    private static final int GL_TRIANGLES = 0x0004;
    private static final int GL_VERTEX_SHADER = 0x8B31;
    private static final int GL_FRAGMENT_SHADER = 0x8B30;
    private static final int GL_LINK_STATUS = 0x8B82;

    /** An id far outside every counter in play: never gen'd through the store. */
    private static final int REPACK_VBO = 1_700_401;
    private static final int CANONICAL_VBO = 1_700_402;

    private static DirectGlExecutor executorWith(FakeSink sink) {
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        return executor;
    }

    /** The refresh test's program shape (vec2 declared) for the repack geometry. */
    private static int linkProgram(DirectGlExecutor executor) {
        return linkProgram(executor, "vec2");
    }

    private static int linkProgram(DirectGlExecutor executor, String positionType) {
        int program = executor.createProgram();
        int vs = executor.createShader(GL_VERTEX_SHADER);
        String widen = "vec3".equals(positionType) ? "vec4(position, 1.0)" : "vec4(position, 0.0, 1.0)";
        executor.shaderSource(vs, """
                #version 120
                attribute %s position;
                void main() { gl_Position = %s; }
                """.formatted(positionType, widen));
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

    /** {@code vertices} vec3 vertices in the refresh test's pattern: vertex v reads (10v+1, 10v+2, 10v+3). */
    private static ByteBuffer positionBytes(int vertices) {
        ByteBuffer data = ByteBuffer.allocateDirect(vertices * 12).order(ByteOrder.nativeOrder());
        for (int v = 0; v < vertices; v++) {
            data.putFloat(v * 12, v * 10f + 1f);
            data.putFloat(v * 12 + 4, v * 10f + 2f);
            data.putFloat(v * 12 + 8, v * 10f + 3f);
        }
        data.position(0);
        return data;
    }

    /** Writes bytes exactly where the raw-LWJGL route writes them: the capture mirror. */
    private static void mirrorUpload(int name, ByteBuffer bytes) {
        BufferStorageRecord.current().bufferDataFor(name, bytes.remaining(), MemoryUtil.memAddress(bytes));
    }

    @Test
    void repackDrawCreatesNoSinkCopyOfItsSourceBuffers() {
        FakeSink sink = new FakeSink();
        // The store-owned uploads happen before the sink connects, so they hold
        // shadows only: any sink copy of them at the draw can only be the gate's
        // doing (an upload with a sink connected syncs eagerly, by design).
        DirectGlExecutor executor = new DirectGlExecutor();
        // The refresh test's split geometry: two buffers force the repack path.
        int vao = executor.genVertexArrays();
        executor.bindVertexArray(vao);
        executor.bindBuffer(GL_ARRAY_BUFFER, REPACK_VBO);
        executor.vertexAttribPointer(0, 3, GL_FLOAT, false, 12, 0);
        executor.enableVertexAttribArray(0);
        int texcoords = executor.genBuffers();
        executor.bindBuffer(GL_ARRAY_BUFFER, texcoords);
        ByteBuffer texcoordData = ByteBuffer.allocateDirect(64 * 8).order(ByteOrder.nativeOrder());
        for (int v = 0; v < 64; v++) {
            texcoordData.putFloat(v * 8, v + 0.5f);
            texcoordData.putFloat(v * 8 + 4, v + 0.25f);
        }
        executor.bufferData(GL_ARRAY_BUFFER, texcoordData, GL_STATIC_DRAW);
        executor.vertexAttribPointer(1, 2, GL_FLOAT, false, 8, 0);
        executor.enableVertexAttribArray(1);
        int element = executor.genBuffers();
        executor.bindBuffer(GL_ELEMENT_ARRAY_BUFFER, element);
        ByteBuffer indexData = ByteBuffer.allocateDirect(3 * 4).order(ByteOrder.nativeOrder());
        indexData.putInt(0, 0);
        indexData.putInt(4, 1);
        indexData.putInt(8, 2);
        executor.bufferData(GL_ELEMENT_ARRAY_BUFFER, indexData, GL_STATIC_DRAW);

        executor.setSink(sink);
        executor.useProgram(linkProgram(executor));
        mirrorUpload(REPACK_VBO, positionBytes(8));
        executor.drawElementsBaseVertex(GL_TRIANGLES, 3, GL_UNSIGNED_INT, 0L, 5);
        assertEquals(0, executor.droppedDraws(), "the repack draw submits from the shadows");
        assertEquals(1, sink.draws.size());
        VertexBindingSpan span = sink.draws.get(0).vertices();
        ByteBuffer streamed = sink.bufferBytes.get(span.bufferHandle());
        int streamBase = (int) span.offsetBytes();
        assertEquals(51f, streamed.getFloat(streamBase),
                "the repacked span carries source vertex 5 out of the shadow");

        for (ByteBuffer sinkBuffer : sink.bufferBytes.values()) {
            assertFalse(sinkBuffer.capacity() == 96,
                    "no sink copy of the 96-byte mirror attribute buffer was created");
            assertFalse(sinkBuffer.capacity() == 512,
                    "no sink copy of the 512-byte texcoord buffer was created");
            assertFalse(sinkBuffer.capacity() == 12,
                    "no sink copy of the 12-byte element buffer was created on the repack path");
        }
    }

    @Test
    void canonicalDrawStillGetsItsSinkCopyAtTheGate() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        executor.useProgram(linkProgram(executor, "vec3"));
        int vao = executor.genVertexArrays();
        executor.bindVertexArray(vao);
        executor.bindBuffer(GL_ARRAY_BUFFER, CANONICAL_VBO);
        executor.vertexAttribPointer(0, 3, GL_FLOAT, false, 12, 0);
        executor.enableVertexAttribArray(0);

        mirrorUpload(CANONICAL_VBO, positionBytes(8));
        executor.drawArrays(GL_TRIANGLES, 0, 3);
        assertEquals(0, executor.droppedDraws(), "the canonical draw submits");
        assertEquals(1, sink.draws.size());
        VertexBindingSpan span = sink.draws.get(0).vertices();
        ByteBuffer sinkCopy = sink.bufferBytes.get(span.bufferHandle());
        assertEquals(96, sinkCopy.capacity(),
                "the canonical span binds the source buffer's own sink copy, created at the gate");
        assertEquals(51f, sinkCopy.getFloat(60), "the sink copy holds the adopted bytes");
    }

    @Test
    void canonicalIndexedDrawSyncsItsElementBufferAtTheGate() {
        FakeSink sink = new FakeSink();
        // Uploads before the sink connects hold shadows only, so any sink
        // copy at the draw is the gate's doing.
        DirectGlExecutor executor = new DirectGlExecutor();
        int vao = executor.genVertexArrays();
        executor.bindVertexArray(vao);
        executor.bindBuffer(GL_ARRAY_BUFFER, CANONICAL_VBO);
        executor.vertexAttribPointer(0, 3, GL_FLOAT, false, 12, 0);
        executor.enableVertexAttribArray(0);
        int element = executor.genBuffers();
        executor.bindBuffer(GL_ELEMENT_ARRAY_BUFFER, element);
        ByteBuffer indexData = ByteBuffer.allocateDirect(3 * 4).order(ByteOrder.nativeOrder());
        indexData.putInt(0, 0);
        indexData.putInt(4, 1);
        indexData.putInt(8, 2);
        executor.bufferData(GL_ELEMENT_ARRAY_BUFFER, indexData, GL_STATIC_DRAW);

        executor.setSink(sink);
        executor.useProgram(linkProgram(executor, "vec3"));
        mirrorUpload(CANONICAL_VBO, positionBytes(8));
        executor.drawElements(GL_TRIANGLES, 3, GL_UNSIGNED_INT, 0L);
        assertEquals(0, executor.droppedDraws(), "the canonical indexed draw submits");
        assertEquals(1, sink.draws.size());
        boolean elementCopy = false;
        boolean vertexCopy = false;
        for (ByteBuffer sinkBuffer : sink.bufferBytes.values()) {
            elementCopy |= sinkBuffer.capacity() == 12
                    && sinkBuffer.getInt(0) == 0 && sinkBuffer.getInt(4) == 1
                    && sinkBuffer.getInt(8) == 2;
            vertexCopy |= sinkBuffer.capacity() == 96;
        }
        assertTrue(elementCopy,
                "the canonical indexed path syncs the element buffer at its own seat");
        assertTrue(vertexCopy, "the canonical span binds the source buffer's sink copy");
    }

    /** The wiring in source: shadow readiness for all, sink sync only where a span binds it. */
    @Test
    void theGateSyncsOnlyWhereASpanBindsTheSinkCopy() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/DirectGlDrawAssembler.java"))
                .replace("\r\n", "\n");
        assertFalse(source.contains("ensureBufferInSink(attrib.buffer())"),
                "the per-attribute sink sync at the gate is gone");
        assertTrue(source.contains("recordWithShadow(attrib.buffer())"),
                "the gate reads each attribute's shadow readiness instead");
        assertTrue(source.contains("ensureBufferInSink(attribs.get(0).buffer())"),
                "the canonical branch syncs the one buffer its span binds");
        assertTrue(source.contains("ensureBufferInSink(vao.elementBuffer)"),
                "the canonical indexed path still syncs the element buffer at its own seat");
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
