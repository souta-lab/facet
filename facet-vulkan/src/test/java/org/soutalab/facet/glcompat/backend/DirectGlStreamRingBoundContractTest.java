package org.soutalab.facet.glcompat.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.glcompat.VertexBindingSpan;

/**
 * The stream rings' growth bound (the leg-fp2-b2-reaccept device loss,
 * 2026-12-02). The rings bump-allocate slices and never reuse them, and a
 * full ring was replaced by one of double the capacity with no bound: the
 * capacities walked up the powers of two until, in a scene whose draws the
 * B2 fix had just un-refused (fp2's far tiles, repacked every frame), a
 * growth asked the device for exactly 2^32 bytes - past
 * maxMemoryAllocationSize (2^32 - 4 on the measured RX 6400) - and the
 * device was lost at submit two frames later. The fix caps the growth at
 * STREAM_RING_MAX_BYTES (256 MiB): at the cap a full ring recycles at the
 * same size through the same deferred-free retirement growth already used.
 *
 * <p>The pins are two-layered. The arithmetic layer calls
 * {@link DirectGlDrawAssembler#freshStreamRingCapacity} across the boundary
 * matrix, including the incident's own input (a full 2^31 ring), and pins
 * that no capacity the growth can produce ever reaches 2^32. The drive
 * layer seeds a live assembler's vertex ring at that exact state through
 * the real draw path (the {@link DirectGlSinkSwapStreamContractTest}
 * harness shape) and pins that the next streamed draw recycles into a
 * fresh ring of exactly the capped size, with its bytes landed and the old
 * ring retired.
 */
final class DirectGlStreamRingBoundContractTest {

    private static final int GL_ARRAY_BUFFER = 0x8892;
    private static final int GL_ELEMENT_ARRAY_BUFFER = 0x8893;
    private static final int GL_STATIC_DRAW = 0x88E4;
    private static final int GL_FLOAT = 0x1406;
    private static final int GL_UNSIGNED_BYTE = 0x1401;
    private static final int GL_UNSIGNED_SHORT = 0x1403;
    private static final int GL_TRIANGLES = 0x0004;
    private static final int GL_VERTEX_SHADER = 0x8B31;
    private static final int GL_FRAGMENT_SHADER = 0x8B30;
    private static final int GL_LINK_STATUS = 0x8B82;

    /** STREAM_RING_MAX_BYTES in the assembler: the growth cap these pins hold. */
    private static final long RING_MAX = 1L << 28;
    /** STREAM_RING_MIN_BYTES in the assembler. */
    private static final long RING_MIN = 1L << 16;

    private static final short[] INDICES = {0, 1, 2, 2, 3, 0};

    @Test
    void ringGrowthIsBoundedAtTheCap() {
        // The floor and the slice-sized start are unchanged.
        assertEquals(RING_MIN, DirectGlDrawAssembler.freshStreamRingCapacity(0L, 1024L));
        assertEquals(1L << 20, DirectGlDrawAssembler.freshStreamRingCapacity(0L, 1L << 20));
        // Doubling below the cap is unchanged.
        assertEquals(2L << 20, DirectGlDrawAssembler.freshStreamRingCapacity(1L << 20, 1024L));
        assertEquals(RING_MAX, DirectGlDrawAssembler.freshStreamRingCapacity(RING_MAX / 2, 1024L));
        // At the cap the ring recycles at the cap instead of doubling.
        assertEquals(RING_MAX, DirectGlDrawAssembler.freshStreamRingCapacity(RING_MAX, 1024L));
        // The incident's input: a full 2^31 ring. The unbounded formula asked
        // for exactly 2^32 here; the bounded one settles at the cap.
        assertEquals(RING_MAX, DirectGlDrawAssembler.freshStreamRingCapacity(1L << 31, 1024L));
        // A ring an oversized slice sized settles back to the cap on its next
        // growth, while the oversized slice itself still sizes its own ring.
        assertEquals(RING_MAX, DirectGlDrawAssembler.freshStreamRingCapacity(300L << 20, 1024L));
        assertEquals(300L << 20, DirectGlDrawAssembler.freshStreamRingCapacity(0L, 300L << 20));
        assertEquals(300L << 20, DirectGlDrawAssembler.freshStreamRingCapacity(RING_MAX, 300L << 20));
    }

    @Test
    void ringGrowthNeverReachesTheDeviceAllocationWall() {
        // For every capacity a ring can actually hold (bounded by the slice
        // ceiling) and every servable slice, the growth's product stays below
        // 2^32 - the measured device's maxMemoryAllocationSize is 2^32 - 4,
        // so reaching 2^32 at all is the failure, not just exceeding it.
        long[] capacities = {0L, RING_MIN, 1L << 20, RING_MAX / 2, RING_MAX,
                300L << 20, 1L << 30, 1L << 31};
        long[] slices = {256L, 1024L, 1L << 20, RING_MAX, 300L << 20, (1L << 31) - 256};
        for (long capacity : capacities) {
            for (long slice : slices) {
                long fresh = DirectGlDrawAssembler.freshStreamRingCapacity(capacity, slice);
                assertTrue(fresh < (1L << 32),
                        "growth from capacity " + capacity + " for slice " + slice
                                + " must stay below 2^32, was " + fresh);
                assertTrue(fresh >= slice,
                        "the slice always fits its own ring");
            }
        }
    }

    @Test
    void aFullRingAtTheIncidentCapacityRecyclesAtTheCap() throws Exception {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        executor.useProgram(linkProgram(executor));
        bindParticleQuad(executor);

        executor.drawElements(GL_TRIANGLES, INDICES.length, GL_UNSIGNED_SHORT, 0L);
        assertEquals(0, executor.droppedDraws(), "the first draw is not dropped");
        assertEquals(1, sink.draws.size(), "exactly one draw reaches the sink");
        long firstRing = assemblerLong(executor, "streamVertexSinkId");
        assertTrue(firstRing != 0L, "the first draw streamed through the vertex ring");

        // Seed the incident's state: the vertex ring stands at 2^31, full.
        // The next slice forces a growth - the unbounded formula created a
        // 2^32 stream buffer here (past the device allocation limit).
        setAssemblerLong(executor, "streamVertexRingCapacity", 1L << 31);
        setAssemblerLong(executor, "streamVertexRingCursor", 1L << 31);

        executor.drawElements(GL_TRIANGLES, INDICES.length, GL_UNSIGNED_SHORT, 0L);
        assertEquals(0, executor.droppedDraws(), "the draw after the seeded growth is not dropped");
        assertEquals(2, sink.draws.size(), "the second draw reaches the sink");
        VertexBindingSpan span = sink.draws.get(1).vertices();
        long recycledRing = span.bufferHandle();
        assertTrue(recycledRing != firstRing, "the growth replaced the ring");
        assertEquals(0L, span.offsetBytes(), "the fresh ring's first slice sits at its start");
        ByteBuffer ringBytes = sink.bufferBytes.get(recycledRing);
        assertNotNull(ringBytes, "the sink holds the recycled ring");
        assertEquals(RING_MAX, ringBytes.capacity(),
                "the recycled ring is exactly the capped size, not 2^32");
        assertFalse(sink.bufferBytes.containsKey(firstRing),
                "the seeded ring was retired by the growth");
        // The draw's bytes landed in the recycled ring, intact.
        ByteBuffer source = particleVertices();
        for (int v = 0; v < 4; v++) {
            for (int i = 0; i < 24; i++) {
                assertEquals(source.get(v * 32 + i), ringBytes.get(v * 24 + i),
                        "vertex " + v + " packed byte " + i);
            }
        }
    }

    // -- helpers ----------------------------------------------------------------

    private static DirectGlDrawAssembler assembler(DirectGlExecutor executor) throws Exception {
        Field runtimeField = DirectGlExecutor.class.getDeclaredField("runtime");
        runtimeField.setAccessible(true);
        DirectGlRuntime runtime = (DirectGlRuntime) runtimeField.get(executor);
        return runtime.drawAssembler;
    }

    private static long assemblerLong(DirectGlExecutor executor, String fieldName) throws Exception {
        Field field = DirectGlDrawAssembler.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        return field.getLong(assembler(executor));
    }

    private static void setAssemblerLong(DirectGlExecutor executor, String fieldName, long value)
            throws Exception {
        Field field = DirectGlDrawAssembler.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        field.setLong(assembler(executor), value);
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

    /** The particle quad of {@link DirectGlSinkSwapStreamContractTest}: its non-canonical layout forces the repack. */
    private static void bindParticleQuad(DirectGlExecutor executor) {
        int vao = executor.genVertexArrays();
        executor.bindVertexArray(vao);
        int buffer = executor.genBuffers();
        executor.bindBuffer(GL_ARRAY_BUFFER, buffer);
        executor.bufferData(GL_ARRAY_BUFFER, particleVertices(), GL_STATIC_DRAW);
        executor.vertexAttribPointer(0, 3, GL_FLOAT, false, 32, 0);
        executor.enableVertexAttribArray(0);
        executor.vertexAttribPointer(1, 4, GL_UNSIGNED_BYTE, true, 32, 12);
        executor.enableVertexAttribArray(1);
        executor.vertexAttribPointer(2, 2, GL_FLOAT, false, 32, 16);
        executor.enableVertexAttribArray(2);

        int elements = executor.genBuffers();
        executor.bindBuffer(GL_ELEMENT_ARRAY_BUFFER, elements);
        ByteBuffer indices = ByteBuffer.allocateDirect(INDICES.length * 2)
                .order(ByteOrder.nativeOrder());
        indices.asShortBuffer().put(INDICES);
        executor.bufferData(GL_ELEMENT_ARRAY_BUFFER, indices, GL_STATIC_DRAW);
    }

    /** Four particle records of 32 bytes; the packed form is each record's first 24. */
    private static ByteBuffer particleVertices() {
        ByteBuffer particles = ByteBuffer.allocateDirect(4 * 32).order(ByteOrder.nativeOrder());
        for (int v = 0; v < 4; v++) {
            int base = v * 32;
            particles.putFloat(base, v * 10f + 1f);
            particles.putFloat(base + 4, v * 10f + 2f);
            particles.putFloat(base + 8, v * 10f + 3f);
            for (int c = 0; c < 4; c++) {
                particles.put(base + 12 + c, (byte) (v * 10 + 4 + c));
            }
            particles.putFloat(base + 16, v + 0.5f);
            particles.putFloat(base + 20, v + 0.25f);
            for (int p = 24; p < 32; p++) {
                particles.put(base + p, (byte) 0xEE);
            }
        }
        return particles;
    }
}
