package org.soutalab.facet.glcompat.backend;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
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
import org.soutalab.facet.vulkan.GlsmBufferState;

/**
 * The mirror shadow's differential sync (shadow-diff-sync ruling, candidate A,
 * 2026-12-01). Before it, every generation bump - one same-size
 * {@code glBufferSubData} included - re-adopted wholesale: full shadow realloc,
 * the old sink copy retired, a fresh sink buffer at the full size, a full copy.
 * The pins: a same-size sub-write repairs in place (sink identity stable, only
 * the dirty range's bytes move, in the shadow and in the sink copy alike); a
 * respec reallocates with the full new content; the realloc's sink capacity
 * grows geometrically; and an unmap flush marks the whole buffer dirty, so map
 * writes the recorder never saw as ranges still reach the adoption.
 * <p>
 * The WAR boundary the ruling names is pinned in its structural form: in-place
 * repair happens only on the same-size, no-respec path, and any redefinition
 * retires the sink copy. No per-frame form exists on current main - the sink's
 * buffer operations expose no frame query and keep no per-buffer draw stamp,
 * and the executor's swap seat is a no-op - so the in-place path follows the
 * store's own partial-update convention (bufferSubDataImpl writes sub-ranges
 * into a live sink buffer the same way), recorded in
 * SHADOW-DIFF-SYNC-FIX-2026-12-01.md.
 * <p>
 * Issue #451 conversion: the dirty-envelope/generation bookkeeping, shrink
 * respec and cumulative repair are executed below; the one remaining pin is
 * structural - the raw dispatch route to the record flush is code shape,
 * per AGENTS.md.
 */
final class DirectGlMirrorDiffSyncContractTest {

    private static final int GL_ARRAY_BUFFER = 0x8892;
    private static final int GL_FLOAT = 0x1406;
    private static final int GL_TRIANGLES = 0x0004;
    private static final int GL_VERTEX_SHADER = 0x8B31;
    private static final int GL_FRAGMENT_SHADER = 0x8B30;
    private static final int GL_LINK_STATUS = 0x8B82;

    /** Ids far outside every counter in play: never gen'd through the store. */
    private static final int DIFF_VBO = 1_700_301;
    private static final int GROWTH_VBO = 1_700_302;
    private static final int UNMAP_VBO = 1_700_303;
    private static final int RESPEC_VBO = 1_700_304;

    private static DirectGlExecutor executorWith(FakeSink sink) {
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        return executor;
    }

    private static int linkProgram(DirectGlExecutor executor) {
        int program = executor.createProgram();
        int vs = executor.createShader(GL_VERTEX_SHADER);
        executor.shaderSource(vs, """
                #version 120
                attribute vec3 position;
                void main() { gl_Position = vec4(position, 1.0); }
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

    /** Writes bytes exactly where the raw-LWJGL route writes them: the capture mirror (a respec). */
    private static void mirrorUpload(int name, ByteBuffer bytes) {
        BufferStorageRecord.current().bufferDataFor(name, bytes.remaining(), MemoryUtil.memAddress(bytes));
    }

    /** One canonical VBO geometry over the mirror name: a single interleaved buffer, drawn unindexed. */
    private static void bindCanonicalGeometry(DirectGlExecutor executor, int mirrorName) {
        int vao = executor.genVertexArrays();
        executor.bindVertexArray(vao);
        executor.bindBuffer(GL_ARRAY_BUFFER, mirrorName);
        executor.vertexAttribPointer(0, 3, GL_FLOAT, false, 12, 0);
        executor.enableVertexAttribArray(0);
    }

    @Test
    void sameSizeSubWriteRepairsInPlaceWithoutRealloc() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        executor.useProgram(linkProgram(executor));
        bindCanonicalGeometry(executor, DIFF_VBO);
        mirrorUpload(DIFF_VBO, positionBytes(8));

        executor.drawArrays(GL_TRIANGLES, 0, 3);
        assertEquals(0, executor.droppedDraws(), "the adoption draw submits");
        assertEquals(1, sink.draws.size());
        VertexBindingSpan adopted = sink.draws.get(0).vertices();
        long sinkId = adopted.bufferHandle();
        ByteBuffer sinkBytes = sink.bufferBytes.get(sinkId);
        assertEquals(96, sinkBytes.capacity(), "the first sink allocation is the exact size");
        assertEquals(51f, sinkBytes.getFloat(60), "vertex 5 lands in the sink copy at adoption");
        long buffersCreatedAtAdoption = sink.nextBuffer;

        // A same-size sub-write through the mirror, recorded with its range - the
        // pair of operations the capture route's sub-data handler performs.
        ByteBuffer storage = GlsmBufferState.current().storage(DIFF_VBO);
        storage.putFloat(60, 999f);
        storage.putFloat(64, 998f);
        storage.putFloat(68, 997f);
        GlsmBufferState.current().noteStorageWrite(DIFF_VBO, 60L, 12L);

        executor.drawArrays(GL_TRIANGLES, 0, 3);
        assertEquals(0, executor.droppedDraws());
        assertEquals(2, sink.draws.size());
        VertexBindingSpan repaired = sink.draws.get(1).vertices();
        assertEquals(sinkId, repaired.bufferHandle(),
                "a same-size repair keeps the sink buffer: no retire, no realloc");
        assertEquals(buffersCreatedAtAdoption, sink.nextBuffer,
                "no new sink buffer was created for the repair");
        ByteBuffer after = sink.bufferBytes.get(sinkId);
        assertEquals(999f, after.getFloat(60), "the dirty range's bytes moved in the sink copy");
        assertEquals(998f, after.getFloat(64));
        assertEquals(997f, after.getFloat(68));
        assertEquals(1f, after.getFloat(0), "bytes outside the dirty range are untouched");
        assertEquals(71f, after.getFloat(84), "vertex 7, past the range, keeps its adopted bytes");
    }

    @Test
    void respecReallocatesAtTheNewSizeWithFullContent() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        executor.useProgram(linkProgram(executor));
        bindCanonicalGeometry(executor, RESPEC_VBO);
        mirrorUpload(RESPEC_VBO, positionBytes(8));

        executor.drawArrays(GL_TRIANGLES, 0, 3);
        long adoptedId = sink.draws.get(0).vertices().bufferHandle();

        // A respec to 12 vertices: the redefinition retires the old sink copy and
        // allocates afresh, sized geometrically from the previous capacity.
        mirrorUpload(RESPEC_VBO, positionBytes(12));
        executor.drawArrays(GL_TRIANGLES, 0, 3);
        assertEquals(0, executor.droppedDraws());
        assertEquals(2, sink.draws.size());
        VertexBindingSpan grown = sink.draws.get(1).vertices();
        assertNotEquals(adoptedId, grown.bufferHandle(),
                "a respec takes the retire path: the sink copy is a fresh buffer");
        assertTrue(!sink.bufferBytes.containsKey(adoptedId), "the retired sink buffer is destroyed");
        ByteBuffer bytes = sink.bufferBytes.get(grown.bufferHandle());
        assertEquals(192, bytes.capacity(),
                "geometric sizing: max(144, min(2 * 96, 2 * 144)) = 192");
        assertEquals(111f, bytes.getFloat(132), "the grown content is exact at the logical size");
        assertEquals(113f, bytes.getFloat(140));
    }

    @Test
    void growthSequenceSizesSinkCopiesGeometrically() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        executor.useProgram(linkProgram(executor));
        bindCanonicalGeometry(executor, GROWTH_VBO);

        int[] sizes = {96, 144, 216, 324};
        int[] capacities = {96, 192, 384, 648};
        long previousId = -1L;
        for (int step = 0; step < sizes.length; step++) {
            int vertices = sizes[step] / 12;
            mirrorUpload(GROWTH_VBO, positionBytes(vertices));
            executor.drawArrays(GL_TRIANGLES, 0, 3);
            assertEquals(0, executor.droppedDraws(), "growth step " + step + " submits");
            VertexBindingSpan span = sink.draws.get(step).vertices();
            assertNotEquals(previousId, span.bufferHandle(),
                    "each respec in the sequence reallocates (step " + step + ")");
            previousId = span.bufferHandle();
            ByteBuffer bytes = sink.bufferBytes.get(span.bufferHandle());
            assertEquals(capacities[step], bytes.capacity(),
                    "step " + step + ": capacity follows max(size, min(2 * previous, 2 * size))");
            assertTrue(bytes.capacity() >= sizes[step] && bytes.capacity() <= 2L * sizes[step],
                    "the pad is capped at the live size");
            int lastVertex = vertices - 1;
            assertEquals(lastVertex * 10f + 1f, bytes.getFloat(lastVertex * 12),
                    "content is exact at the logical size on step " + step);
            assertEquals(lastVertex * 10f + 3f, bytes.getFloat(lastVertex * 12 + 8));
        }
    }

    @Test
    void unmapFlushMarksTheWholeBufferDirty() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        executor.useProgram(linkProgram(executor));
        bindCanonicalGeometry(executor, UNMAP_VBO);
        mirrorUpload(UNMAP_VBO, positionBytes(8));

        executor.drawArrays(GL_TRIANGLES, 0, 3);
        assertEquals(1, sink.draws.size());
        long sinkId = sink.draws.get(0).vertices().bufferHandle();
        assertEquals(1f, sink.bufferBytes.get(sinkId).getFloat(0));

        // Map writes land in the storage with no record at all; the unmap is their
        // only flush point, and it must mark the whole buffer dirty - a ranged
        // record here would miss every byte the mapping touched.
        ByteBuffer storage = GlsmBufferState.current().storage(UNMAP_VBO);
        storage.putFloat(0, 555f);
        storage.putFloat(84, 777f);
        assertTrue(BufferStorageRecord.unmap(UNMAP_VBO), "the mirror unmap answers true");

        executor.drawArrays(GL_TRIANGLES, 0, 3);
        assertEquals(0, executor.droppedDraws());
        assertEquals(2, sink.draws.size());
        assertEquals(sinkId, sink.draws.get(1).vertices().bufferHandle(),
                "the flush repair is same-size: the sink copy is repaired, not reallocated");
        ByteBuffer after = sink.bufferBytes.get(sinkId);
        assertEquals(555f, after.getFloat(0), "the flush carried the map write at the buffer's head");
        assertEquals(777f, after.getFloat(84), "and at its tail: the dirty range was the whole buffer");
    }

    /**
     * The raw dispatch's unmap routes mirror names through the same record the
     * static route uses - the alignment the ruling ordered. The dispatch method
     * itself needs the installed capture entry to drive, so the wiring is pinned
     * in source; the behaviour it wires to is pinned by
     * {@link #unmapFlushMarksTheWholeBufferDirty}.
     */
    @Test
    void theRawDispatchUnmapSharesTheRecordsFlush() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java"))
                .replace("\r\n", "\n");
        int unmapStart = source.indexOf("private long unmapBuffer(GlFn fn, long[] c)");
        assertTrue(unmapStart >= 0, "the raw dispatch unmap exists");
        int unmapEnd = source.indexOf("private void bufferData(GlFn fn, long[] c)", unmapStart);
        assertTrue(unmapEnd > unmapStart, "the raw dispatch unmap's end is found");
        String unmap = source.substring(unmapStart, unmapEnd);
        assertTrue(unmap.contains("BufferStorageRecord.unmap(name)"),
                "a mirror name's unmap goes through the record that records the flush");
    }


    // ------------------------------------------------------------ execution

    @Test
    void dirtyEnvelopeGrowsToCoverRangedWritesAndFullWritesWin() {
        int name = 1_700_305;
        GlsmBufferState state = GlsmBufferState.current();
        state.removeStorage(name);
        assertEquals(0, state.generation(name), "no writes recorded yet");
        assertNull(state.consumeDirtyRange(name), "no envelope before any write");

        state.noteStorageWrite(name, 60L, 12L);
        state.noteStorageWrite(name, 12L, 12L);
        state.noteStorageWrite(name, 48L, 12L);
        assertEquals(3, state.generation(name), "every ranged write advances the generation");
        assertArrayEquals(new long[] {12L, 72L}, state.consumeDirtyRange(name),
                "the envelope is the union span of the ranged writes");
        assertNull(state.consumeDirtyRange(name), "consumption clears the envelope");

        state.noteStorageWrite(name, 24L, 12L);
        state.noteStorageWrite(name);
        assertArrayEquals(new long[] {0L, -1L}, state.consumeDirtyRange(name),
                "an unnamed-extent write makes the whole buffer dirty");
        state.noteStorageWrite(name, 24L, 0L);
        assertArrayEquals(new long[] {0L, -1L}, state.consumeDirtyRange(name),
                "a zero-length ranged write is treated as unnamed, never as empty");
        state.removeStorage(name);
        assertEquals(0, state.generation(name), "removal forgets the generation");
    }

    @Test
    void shrinkRespecReallocatesAndCarriesTheSmallerContent() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        executor.useProgram(linkProgram(executor));
        int vbo = 1_700_306;
        bindCanonicalGeometry(executor, vbo);
        mirrorUpload(vbo, positionBytes(12));
        executor.drawArrays(GL_TRIANGLES, 0, 3);
        long adoptedId = sink.draws.get(0).vertices().bufferHandle();
        assertEquals(144, sink.bufferBytes.get(adoptedId).capacity());

        mirrorUpload(vbo, positionBytes(4));
        executor.drawArrays(GL_TRIANGLES, 0, 3);
        assertEquals(0, executor.droppedDraws());
        long shrunkId = sink.draws.get(1).vertices().bufferHandle();
        assertNotEquals(adoptedId, shrunkId, "a shrink is still a respec: fresh sink copy");
        assertTrue(!sink.bufferBytes.containsKey(adoptedId), "the old copy is retired");
        ByteBuffer bytes = sink.bufferBytes.get(shrunkId);
        assertTrue(bytes.capacity() >= 48 && bytes.capacity() <= 96,
                "capacity covers the new size, padded at most to twice it: " + bytes.capacity());
        assertEquals(31f, bytes.getFloat(36), "the smaller content is exact");
        assertEquals(33f, bytes.getFloat(44));
    }

    @Test
    void successiveRepairsAccumulateInTheSameSinkCopy() {
        FakeSink sink = new FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        executor.useProgram(linkProgram(executor));
        int vbo = 1_700_307;
        bindCanonicalGeometry(executor, vbo);
        mirrorUpload(vbo, positionBytes(8));
        executor.drawArrays(GL_TRIANGLES, 0, 3);
        long sinkId = sink.draws.get(0).vertices().bufferHandle();

        ByteBuffer storage = GlsmBufferState.current().storage(vbo);
        storage.putFloat(0, 101f);
        GlsmBufferState.current().noteStorageWrite(vbo, 0L, 4L);
        executor.drawArrays(GL_TRIANGLES, 0, 3);
        storage.putFloat(84, 202f);
        GlsmBufferState.current().noteStorageWrite(vbo, 84L, 4L);
        executor.drawArrays(GL_TRIANGLES, 0, 3);

        assertEquals(3, sink.draws.size());
        assertEquals(sinkId, sink.draws.get(2).vertices().bufferHandle(),
                "both repairs stay in place");
        ByteBuffer after = sink.bufferBytes.get(sinkId);
        assertEquals(101f, after.getFloat(0), "the first repair survives the second");
        assertEquals(202f, after.getFloat(84), "the second repair lands");
        assertEquals(41f, after.getFloat(48), "untouched middle bytes keep adopted values");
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
