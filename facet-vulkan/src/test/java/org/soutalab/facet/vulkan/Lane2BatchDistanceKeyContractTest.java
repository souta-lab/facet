package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.batch.DrawSortKey;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Stage 3 of the translucent sorting ruling (Candidate A): the Lane 2 distance key of a
 * world-space ordered group is the 16-bit quantized squared distance from the camera to
 * the centroid of the group's geometry, carried into camera space by the group's
 * model-view - stage 1's representative point (the section centre) at group granularity.
 * These pins hold the pure half of the computation: the matrix form, the centroid, and
 * the stride/offset reading of the vertex stream.
 */
class Lane2BatchDistanceKeyContractTest {

    private static float[] identity() {
        float[] m = new float[16];
        m[0] = 1.0f;
        m[5] = 1.0f;
        m[10] = 1.0f;
        m[15] = 1.0f;
        return m;
    }

    /** A vertex stream of {@code stride}-byte vertices whose positions start at {@code offset}. */
    private static ByteBuffer vertices(int stride, int offset, float[][] positions) {
        ByteBuffer buffer = ByteBuffer.allocate(positions.length * stride);
        for (int i = 0; i < positions.length; i++) {
            int at = i * stride + offset;
            buffer.putFloat(at, positions[i][0]);
            buffer.putFloat(at + 4, positions[i][1]);
            buffer.putFloat(at + 8, positions[i][2]);
        }
        return buffer;
    }

    @Test
    void identityModelViewReadsTheCentroidDistance() {
        // A quad centred ten units in front of the camera: squared distance 100, key 25.
        ByteBuffer stream = vertices(16, 0, new float[][]{
                {-1, -1, -10}, {1, -1, -10}, {1, 1, -10}, {-1, 1, -10}});
        assertEquals(25, Lane2BatchEmitter.facet$batchDistanceKey(
                identity(), stream, 4, 16, 0));
    }

    @Test
    void translationMovesLocalGeometryToItsCameraDistance() {
        // Local vertices around the origin under a (3, 4, 0) translation: the camera-space
        // centroid is (3, 4, 0), squared distance 25, key 6.
        float[] modelView = identity();
        modelView[12] = 3.0f;
        modelView[13] = 4.0f;
        ByteBuffer stream = vertices(16, 0, new float[][]{{-1, 0, 0}, {1, 0, 0}});
        assertEquals(6, Lane2BatchEmitter.facet$batchDistanceKey(
                modelView, stream, 2, 16, 0));
    }

    @Test
    void rotationAppliesBeforeTheDistanceIsTaken() {
        // A 180-degree rotation about Y: the local centroid (5, 0, 0) lands at (-5, 0, 0).
        // The distance is the transformed point's, not the translation column's alone.
        float[] modelView = identity();
        modelView[0] = -1.0f;
        modelView[10] = -1.0f;
        ByteBuffer stream = vertices(16, 0, new float[][]{{4, 0, 0}, {6, 0, 0}});
        assertEquals(6, Lane2BatchEmitter.facet$batchDistanceKey(
                modelView, stream, 2, 16, 0));
    }

    @Test
    void cameraRelativeVerticesReadDirectlyUnderARotationOnlyMatrix() {
        // The particle population's form: vertices already in camera space, the matrix
        // carries no translation. Centroid (0, 0, -101): squared 10201, key 2550.
        ByteBuffer stream = vertices(16, 0, new float[][]{{0, 0, -100}, {0, 0, -102}});
        assertEquals(2550, Lane2BatchEmitter.facet$batchDistanceKey(
                identity(), stream, 2, 16, 0));
    }

    @Test
    void strideAndPositionOffsetAreRespected() {
        ByteBuffer stream = vertices(24, 8, new float[][]{{2, 0, 0}, {4, 0, 0}});
        assertEquals(2, Lane2BatchEmitter.facet$batchDistanceKey(
                identity(), stream, 2, 24, 8));
    }

    @Test
    void anEmptyStreamCarriesNoDistance() {
        assertEquals(DrawSortKey.NO_DISTANCE, Lane2BatchEmitter.facet$batchDistanceKey(
                identity(), ByteBuffer.allocate(0), 0, 16, 0));
    }
}
