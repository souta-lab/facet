package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A frozen view is its pose and frustum together. {@code captureFrom}
 * builds a {@link PackTerrainSnapshot.ViewSnapshot} only when the world
 * holds both halves - a view the world does not hold yet stays a null
 * {@code ViewSnapshot} on the snapshot - and the snapshot driver refuses
 * a view missing either half at draw time. The half-built pair must
 * refuse where it is frozen, by name, instead of travelling to the pack
 * worker. {@code shadowDistance} and {@code frameId} stay unjudged: the
 * main view carries 0 and a world that has not presented yet reports
 * frameId -1.
 */
class PackTerrainViewSnapshotFrozenEntryContractTest {

    private static FrustumPlanes frustum() {
        float[] planes = new float[24];
        for (int i = 3; i < 24; i += 4) {
            planes[i] = 100000;
        }
        return FrustumPlanes.of(planes);
    }

    @Test
    void aViewWithoutItsPoseRefusesByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new PackTerrainSnapshot.ViewSnapshot(null, frustum(), 0.0f, 1L));
        assertEquals("pose", e.getMessage());
    }

    @Test
    void aViewWithoutItsFrustumRefusesByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new PackTerrainSnapshot.ViewSnapshot(
                        new CameraPose(8.0, 8.0, 8.0, 0.0f, 0.0f), null, 32.0f, 1L));
        assertEquals("frustum", e.getMessage());
    }

    @Test
    void aWholeViewFreezesAsBuilt() {
        CameraPose pose = new CameraPose(8.0, 8.0, 8.0, 0.0f, 0.0f);
        FrustumPlanes frustum = frustum();
        var main = new PackTerrainSnapshot.ViewSnapshot(pose, frustum, 0.0f, -1L);
        assertSame(pose, main.pose());
        assertSame(frustum, main.frustum());
        assertEquals(0.0f, main.shadowDistance());
        assertEquals(-1L, main.frameId());
        var shadow = new PackTerrainSnapshot.ViewSnapshot(pose, frustum, 128.0f, 5L);
        assertEquals(128.0f, shadow.shadowDistance());
        assertEquals(5L, shadow.frameId());
    }
}
