package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StaticCullReuseGateTest {

    private static FrustumPlanes frustumWithOffset(float d) {
        return FrustumPlanes.of(new float[]{
                1, 0, 0, d,
                -1, 0, 0, d,
                0, 1, 0, d,
                0, -1, 0, d,
                0, 0, 1, d,
                0, 0, -1, d
        });
    }

    @Test
    void reusesCompletedSlotWhenFrustumOnlyKeyMatches() {
        StaticCullReuseGate gate = new StaticCullReuseGate(2);
        CameraSection cam = CameraSection.of(new CameraPose(10.25, 64.5, -3.75, 0f, 0f));
        FrustumPlanes frustum = frustumWithOffset(128.0f);

        assertFalse(gate.canReuse(0, 1L, 50, cam, frustum, true, false, 0));
        gate.recordDispatch(0, 1L, 50, cam, frustum, true, false);
        gate.recordDispatch(1, 1L, 50, cam, frustum, true, false);

        assertTrue(gate.canReuse(0, 1L, 50, cam, frustum, true, false, 0));
        assertTrue(gate.canReuse(1, 1L, 50, cam, frustum, true, false, 0));
        assertEquals(2L, gate.reuseHits());
        assertEquals(2L, gate.dispatchesRecorded());
    }

    @Test
    void invalidatesOnAnyStateOrBoxQueryChange() {
        StaticCullReuseGate gate = new StaticCullReuseGate(2);
        CameraSection cam = CameraSection.of(new CameraPose(10.25, 64.5, -3.75, 0f, 0f));
        FrustumPlanes frustum = frustumWithOffset(128.0f);
        gate.recordDispatch(0, 5L, 40, cam, frustum, false, false);

        // Generation moved
        assertFalse(gate.canReuse(0, 6L, 40, cam, frustum, false, false, 0));
        // Section count changed
        assertFalse(gate.canReuse(0, 5L, 41, cam, frustum, false, false, 0));
        // Camera moved by sub-block fraction
        assertFalse(gate.canReuse(0, 5L, 40, CameraSection.of(new CameraPose(10.26, 64.5, -3.75, 0f, 0f)), frustum, false, false, 0));
        // Frustum changed
        assertFalse(gate.canReuse(0, 5L, 40, cam, frustumWithOffset(129.0f), false, false, 0));
        // Entity/BE occlusion boxes present
        assertFalse(gate.canReuse(0, 5L, 40, cam, frustum, false, false, 1));
        // Reset clears all slots
        gate.reset();
        assertFalse(gate.canReuse(0, 5L, 40, cam, frustum, false, false, 0));
    }

    @Test
    void hiZReuseRequiresZeroOccludedDrainVerification() {
        StaticCullReuseGate gate = new StaticCullReuseGate(2);
        CameraSection cam = CameraSection.of(new CameraPose(0.0, 70.0, 0.0, 0f, 0f));
        FrustumPlanes frustum = frustumWithOffset(128.0f);

        gate.recordDispatch(0, 1L, 100, cam, frustum, true, true);
        // Before drain verification, Hi-Z reuse is conservatively blocked
        assertFalse(gate.canReuse(0, 1L, 100, cam, frustum, true, true, 0));

        // Non-zero occluded count keeps reuse blocked (a moving entity could uncover terrain)
        gate.onHiZDrain(0, 12);
        assertFalse(gate.canReuse(0, 1L, 100, cam, frustum, true, true, 0));

        // Zero occluded count proves every frustum-visible section survived -> safe to reuse
        gate.onHiZDrain(0, 0);
        assertTrue(gate.canReuse(0, 1L, 100, cam, frustum, true, true, 0));
    }
}
