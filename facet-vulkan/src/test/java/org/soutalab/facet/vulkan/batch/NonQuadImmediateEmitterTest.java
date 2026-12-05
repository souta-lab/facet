package org.soutalab.facet.vulkan.batch;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the non-quad emitter's issue forms (Stage 5 stage 6 slice S6-a): which modes draw
 * non-indexed, which write which index expansion into the ring, and how staging failure is
 * reported. The expected sequences are the accept path's own expansions, read back out of
 * the staged ring bytes.
 */
class NonQuadImmediateEmitterTest {

    private static final int STRIDE = 8;

    /** Vertex data whose every byte names its position, so staged copies can be checked verbatim. */
    private static ByteBuffer vertices(int count) {
        ByteBuffer data = ByteBuffer.allocateDirect(count * STRIDE);
        for (int i = 0; i < count * STRIDE; i++) {
            data.put(i, (byte) (i + 1));
        }
        data.position(0);
        data.limit(count * STRIDE);
        return data;
    }

    private static int stagedIndex(DirectStagingRing ring, long indexOffset, int i) {
        ByteBuffer buffer = ring.buffer();
        return buffer.order(ByteOrder.LITTLE_ENDIAN).getInt((int) indexOffset + i * 4);
    }

    private static void assertVertexBytesCopied(DirectStagingRing ring, long offset, int count) {
        ByteBuffer buffer = ring.buffer();
        for (int i = 0; i < count * STRIDE; i++) {
            assertEquals((byte) (i + 1), buffer.get((int) offset + i), "byte " + i);
        }
    }

    @Test
    void trianglesAreStagedNonIndexed() {
        DirectStagingRing ring = new DirectStagingRing(1, 1 << 16);
        NonQuadImmediateEmitter emitter = new NonQuadImmediateEmitter(ring);
        NonQuadImmediateEmitter.Emission emission = emitter.stage(vertices(6), 6, STRIDE, GL11.GL_TRIANGLES);
        assertFalse(emission.indexed());
        assertEquals(-1L, emission.indexOffset);
        assertEquals(0, emission.indexCount);
        assertEquals(6, emission.vertexCount);
        assertEquals(0L, emission.vertexOffset);
        assertVertexBytesCopied(ring, emission.vertexOffset, 6);
        // Nothing but the vertex bytes was reserved.
        assertEquals(6L * STRIDE, ring.usedInCurrentSlot());
    }

    @Test
    void linesAreStagedNonIndexed() {
        DirectStagingRing ring = new DirectStagingRing(1, 1 << 16);
        NonQuadImmediateEmitter emitter = new NonQuadImmediateEmitter(ring);
        NonQuadImmediateEmitter.Emission emission = emitter.stage(vertices(4), 4, STRIDE, GL11.GL_LINES);
        assertFalse(emission.indexed());
        assertEquals(0, emission.indexCount);
        assertVertexBytesCopied(ring, emission.vertexOffset, 4);
    }

    @Test
    void triangleStripWritesTheStripExpansionBesideTheVertices() {
        DirectStagingRing ring = new DirectStagingRing(1, 1 << 16);
        NonQuadImmediateEmitter emitter = new NonQuadImmediateEmitter(ring);
        NonQuadImmediateEmitter.Emission emission = emitter.stage(vertices(5), 5, STRIDE, GL11.GL_TRIANGLE_STRIP);
        assertTrue(emission.indexed());
        assertEquals(9, emission.indexCount);
        int[] expected = {0, 1, 2, 2, 1, 3, 2, 3, 4};
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], stagedIndex(ring, emission.indexOffset, i), "index " + i);
        }
        assertVertexBytesCopied(ring, emission.vertexOffset, 5);
    }

    @Test
    void triangleFanWritesTheFanExpansion() {
        DirectStagingRing ring = new DirectStagingRing(1, 1 << 16);
        NonQuadImmediateEmitter emitter = new NonQuadImmediateEmitter(ring);
        NonQuadImmediateEmitter.Emission emission = emitter.stage(vertices(5), 5, STRIDE, GL11.GL_TRIANGLE_FAN);
        assertEquals(9, emission.indexCount);
        int[] expected = {0, 1, 2, 0, 2, 3, 0, 3, 4};
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], stagedIndex(ring, emission.indexOffset, i), "index " + i);
        }
    }

    @Test
    void polygonWritesTheFanExpansion() {
        DirectStagingRing ring = new DirectStagingRing(1, 1 << 16);
        NonQuadImmediateEmitter emitter = new NonQuadImmediateEmitter(ring);
        NonQuadImmediateEmitter.Emission emission = emitter.stage(vertices(4), 4, STRIDE, GL11.GL_POLYGON);
        assertEquals(6, emission.indexCount);
        int[] expected = {0, 1, 2, 0, 2, 3};
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], stagedIndex(ring, emission.indexOffset, i), "index " + i);
        }
    }

    @Test
    void lineStripWritesSegmentIndices() {
        DirectStagingRing ring = new DirectStagingRing(1, 1 << 16);
        NonQuadImmediateEmitter emitter = new NonQuadImmediateEmitter(ring);
        NonQuadImmediateEmitter.Emission emission = emitter.stage(vertices(4), 4, STRIDE, GL11.GL_LINE_STRIP);
        assertEquals(6, emission.indexCount);
        int[] expected = {0, 1, 1, 2, 2, 3};
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], stagedIndex(ring, emission.indexOffset, i), "index " + i);
        }
    }

    @Test
    void lineLoopClosesTheLoop() {
        DirectStagingRing ring = new DirectStagingRing(1, 1 << 16);
        NonQuadImmediateEmitter emitter = new NonQuadImmediateEmitter(ring);
        NonQuadImmediateEmitter.Emission emission = emitter.stage(vertices(4), 4, STRIDE, GL11.GL_LINE_LOOP);
        assertEquals(8, emission.indexCount);
        int[] expected = {0, 1, 1, 2, 2, 3, 3, 0};
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], stagedIndex(ring, emission.indexOffset, i), "index " + i);
        }
    }

    /** Vertices of {@code alphas.length} at a 4-byte stride whose byte 3 is the named alpha. */
    private static ByteBuffer verticesWithAlpha(int... alphas) {
        ByteBuffer data = ByteBuffer.allocateDirect(alphas.length * 4);
        for (int i = 0; i < alphas.length; i++) {
            data.put(i * 4 + 3, (byte) alphas[i]);
        }
        data.position(0);
        data.limit(alphas.length * 4);
        return data;
    }

    @Test
    void lineStripStagingDropsFadeOutSegments() {
        DirectStagingRing ring = new DirectStagingRing(1, 1 << 16);
        NonQuadImmediateEmitter emitter = new NonQuadImmediateEmitter(ring);
        // 102 -> 102 keeps, 102 -> 0 is the fade-out pen move and drops, 0 -> 102 fades in
        // and keeps: the staged expansion is the two real segments only.
        NonQuadImmediateEmitter.Emission emission =
                emitter.stage(verticesWithAlpha(102, 102, 0, 102), 4, 4, GL11.GL_LINE_STRIP, 3);
        assertEquals(4, emission.indexCount);
        int[] expected = {0, 1, 2, 3};
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], stagedIndex(ring, emission.indexOffset, i), "index " + i);
        }
    }

    @Test
    void lineStripStagingWithoutAnAlphaOffsetKeepsEverySegment() {
        DirectStagingRing ring = new DirectStagingRing(1, 1 << 16);
        NonQuadImmediateEmitter emitter = new NonQuadImmediateEmitter(ring);
        NonQuadImmediateEmitter.Emission emission =
                emitter.stage(verticesWithAlpha(102, 102, 0, 102), 4, 4, GL11.GL_LINE_STRIP, -1);
        assertEquals(6, emission.indexCount);
        int[] expected = {0, 1, 1, 2, 2, 3};
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], stagedIndex(ring, emission.indexOffset, i), "index " + i);
        }
    }

    @Test
    void lineLoopStagingDropsAFadingClosingSegment() {
        DirectStagingRing ring = new DirectStagingRing(1, 1 << 16);
        NonQuadImmediateEmitter emitter = new NonQuadImmediateEmitter(ring);
        // The closing segment runs v3 -> v0 (102 -> 0) and drops; the rest of the loop stays.
        NonQuadImmediateEmitter.Emission emission =
                emitter.stage(verticesWithAlpha(0, 102, 102, 102), 4, 4, GL11.GL_LINE_LOOP, 3);
        assertEquals(6, emission.indexCount);
        int[] expected = {0, 1, 1, 2, 2, 3};
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], stagedIndex(ring, emission.indexOffset, i), "index " + i);
        }
    }

    @Test
    void aStripWhoseSegmentsAllFadeOutStagesNothing() {
        DirectStagingRing ring = new DirectStagingRing(1, 1 << 16);
        NonQuadImmediateEmitter emitter = new NonQuadImmediateEmitter(ring);
        // Nothing to stage: the caller delegates to the direct draw, whose mesh stream holds
        // no indices for this group either.
        assertNull(emitter.stage(verticesWithAlpha(102, 0), 2, 4, GL11.GL_LINE_STRIP, 3));
        assertEquals(0L, ring.usedInCurrentSlot(), "a refused staging reserves nothing");
    }

    @Test
    void quadStripWritesTheQuadPatternExpansion() {
        DirectStagingRing ring = new DirectStagingRing(1, 1 << 16);
        NonQuadImmediateEmitter emitter = new NonQuadImmediateEmitter(ring);
        NonQuadImmediateEmitter.Emission emission = emitter.stage(vertices(6), 6, STRIDE, GL11.GL_QUAD_STRIP);
        assertEquals(12, emission.indexCount);
        int[] expected = {0, 1, 3, 0, 3, 2, 2, 3, 5, 2, 5, 4};
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], stagedIndex(ring, emission.indexOffset, i), "index " + i);
        }
    }

    /** A ring that delegates everything but hides its address, forcing the scratch path. */
    private static final class AddresslessRing implements StagingRing {
        private final DirectStagingRing delegate;

        AddresslessRing(DirectStagingRing delegate) {
            this.delegate = delegate;
        }

        @Override
        public int slotCount() {
            return this.delegate.slotCount();
        }

        @Override
        public long slotCapacity() {
            return this.delegate.slotCapacity();
        }

        @Override
        public int currentSlot() {
            return this.delegate.currentSlot();
        }

        @Override
        public long allocate(int size, int alignment) {
            return this.delegate.allocate(size, alignment);
        }

        @Override
        public void write(long offset, ByteBuffer source) {
            this.delegate.write(offset, source);
        }

        @Override
        public void advanceFrame() {
            this.delegate.advanceFrame();
        }

        @Override
        public void selectSlot(int slot) {
            this.delegate.selectSlot(slot);
        }
    }

    @Test
    void directRingWritesAndTheScratchFallbackStageIdenticalBytes() {
        // The production-shaped ring (DirectStagingRing exposes its mapped address, so
        // the emitter generates the expansion straight into the ring) and a ring that
        // hides its address (the emitter composes in scratch and copies) must stage
        // byte-identical regions: the direct write is a placement change, not a
        // sequence change (q-facet-v040-0196).
        DirectStagingRing directBacking = new DirectStagingRing(1, 1 << 16);
        NonQuadImmediateEmitter direct = new NonQuadImmediateEmitter(directBacking);
        NonQuadImmediateEmitter.Emission directEmission =
                direct.stage(vertices(6), 6, STRIDE, GL11.GL_QUAD_STRIP);

        DirectStagingRing fallbackBacking = new DirectStagingRing(1, 1 << 16);
        NonQuadImmediateEmitter fallback =
                new NonQuadImmediateEmitter(new AddresslessRing(fallbackBacking));
        NonQuadImmediateEmitter.Emission fallbackEmission =
                fallback.stage(vertices(6), 6, STRIDE, GL11.GL_QUAD_STRIP);

        assertEquals(directEmission.vertexOffset, fallbackEmission.vertexOffset);
        assertEquals(directEmission.indexOffset, fallbackEmission.indexOffset);
        assertEquals(directEmission.indexCount, fallbackEmission.indexCount);
        long staged = directBacking.usedInCurrentSlot();
        assertEquals(staged, fallbackBacking.usedInCurrentSlot());
        for (int i = 0; i < staged; i++) {
            assertEquals(directBacking.buffer().get(i), fallbackBacking.buffer().get(i),
                    "byte " + i);
        }
    }

    @Test
    void residentStripReusesVertAndIndexReservations() {
        ByteBuffer verts = vertices(5);
        DirectStagingRing ring = new DirectStagingRing(1, 5 * STRIDE + 9 * 4);
        NonQuadImmediateEmitter emitter = new NonQuadImmediateEmitter(ring);
        long vertexOffset = ring.allocate(5 * STRIDE, STRIDE);
        ring.write(vertexOffset, verts);
        NonQuadImmediateEmitter.Emission withIndices =
                emitter.stageResident(verts, 5, STRIDE, GL11.GL_TRIANGLE_STRIP, -1, vertexOffset);
        assertEquals(vertexOffset, withIndices.vertexOffset);
        assertEquals(5 * STRIDE, withIndices.indexOffset);
        assertEquals(9, withIndices.indexCount);
        NonQuadImmediateEmitter.Emission resident = emitter.residentMesh(GL11.GL_TRIANGLE_STRIP,
                vertexOffset, 5, withIndices.indexOffset, withIndices.indexCount);
        assertEquals(withIndices.vertexOffset, resident.vertexOffset);
        assertEquals(withIndices.indexOffset, resident.indexOffset);
        assertEquals(withIndices.indexCount, resident.indexCount);
        assertEquals(5 * STRIDE + 9 * 4, ring.usedInCurrentSlot());
    }

    @Test
    void emissionsFollowEachOtherInTheRing() {
        DirectStagingRing ring = new DirectStagingRing(1, 1 << 16);
        NonQuadImmediateEmitter emitter = new NonQuadImmediateEmitter(ring);
        NonQuadImmediateEmitter.Emission first = emitter.stage(vertices(3), 3, STRIDE, GL11.GL_TRIANGLES);
        NonQuadImmediateEmitter.Emission second = emitter.stage(vertices(4), 4, STRIDE, GL11.GL_LINE_STRIP);
        assertEquals(0L, first.vertexOffset);
        // The second emission starts right behind the first's vertices, aligned to its stride.
        assertEquals(3L * STRIDE, second.vertexOffset);
        assertEquals(3L * STRIDE + 4L * STRIDE, second.indexOffset);
        assertVertexBytesCopied(ring, second.vertexOffset, 4);
    }

    @Test
    void aFullRingRefusesStagingWithoutEmitting() {
        DirectStagingRing ring = new DirectStagingRing(1, 64);
        NonQuadImmediateEmitter emitter = new NonQuadImmediateEmitter(ring);
        // 16 vertices at 8 bytes do not fit a 64-byte slot.
        assertNull(emitter.stage(vertices(16), 16, STRIDE, GL11.GL_TRIANGLES));
    }

    @Test
    void aRingThatFitsVerticesButNotIndicesRefusesStaging() {
        DirectStagingRing ring = new DirectStagingRing(1, 5 * STRIDE + 8);
        NonQuadImmediateEmitter emitter = new NonQuadImmediateEmitter(ring);
        // 5 strip vertices fit (40 bytes) but their 9 indices (36 bytes) do not.
        assertNull(emitter.stage(vertices(5), 5, STRIDE, GL11.GL_TRIANGLE_STRIP));
    }

    @Test
    void quadsAreRefused() {
        NonQuadImmediateEmitter emitter = new NonQuadImmediateEmitter(new DirectStagingRing(1, 1 << 16));
        assertThrows(IllegalArgumentException.class,
                () -> emitter.stage(vertices(4), 4, STRIDE, GL11.GL_QUADS));
    }

    @Test
    void modesWithoutAnExpansionAreRefused() {
        NonQuadImmediateEmitter emitter = new NonQuadImmediateEmitter(new DirectStagingRing(1, 1 << 16));
        int unknownMode = 0x7FFF;
        assertThrows(IllegalArgumentException.class,
                () -> emitter.stage(vertices(4), 4, STRIDE, unknownMode));
        assertFalse(NonQuadImmediateEmitter.isNonQuadMode(unknownMode));
        assertFalse(NonQuadImmediateEmitter.isNonQuadMode(GL11.GL_QUADS));
        assertTrue(NonQuadImmediateEmitter.isNonQuadMode(GL11.GL_TRIANGLE_STRIP));
    }

    @Test
    void pointsAreStagedNonIndexed() {
        DirectStagingRing ring = new DirectStagingRing(1, 1 << 16);
        NonQuadImmediateEmitter emitter = new NonQuadImmediateEmitter(ring);
        NonQuadImmediateEmitter.Emission emission = emitter.stage(vertices(3), 3, STRIDE, GL11.GL_POINTS);
        assertFalse(emission.indexed());
        assertEquals(-1L, emission.indexOffset);
        assertEquals(0, emission.indexCount);
        assertEquals(3, emission.vertexCount);
        assertVertexBytesCopied(ring, emission.vertexOffset, 3);
        // Nothing but the vertex bytes was reserved.
        assertEquals(3L * STRIDE, ring.usedInCurrentSlot());
        assertTrue(NonQuadImmediateEmitter.isNonQuadMode(GL11.GL_POINTS));
        assertTrue(NonQuadImmediateEmitter.isNonIndexedMode(GL11.GL_POINTS));
    }

    @Test
    void mismatchedVertexDataIsRefused() {
        NonQuadImmediateEmitter emitter = new NonQuadImmediateEmitter(new DirectStagingRing(1, 1 << 16));
        assertThrows(IllegalArgumentException.class,
                () -> emitter.stage(vertices(3), 4, STRIDE, GL11.GL_TRIANGLES));
    }
}
