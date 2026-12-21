package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StaticCullReuseGateTest {

    // Canonical fogCull key words: fog-end bits, fog mode, fog shape.
    private static final int FOG_END_BITS = Float.floatToRawIntBits(256.0f);
    private static final int FOG_MODE = 1;
    private static final int FOG_SHAPE = 0;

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

        assertFalse(gate.canReuse(0, 1L, 50, cam, frustum, true, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE, 0));
        gate.recordDispatch(0, 1L, 50, cam, frustum, true, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE);
        gate.recordDispatch(1, 1L, 50, cam, frustum, true, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE);

        assertTrue(gate.canReuse(0, 1L, 50, cam, frustum, true, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE, 0));
        assertTrue(gate.canReuse(1, 1L, 50, cam, frustum, true, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE, 0));
        assertEquals(2L, gate.reuseHits());
        assertEquals(2L, gate.dispatchesRecorded());
    }

    @Test
    void invalidatesOnAnyStateOrBoxQueryChange() {
        StaticCullReuseGate gate = new StaticCullReuseGate(2);
        CameraSection cam = CameraSection.of(new CameraPose(10.25, 64.5, -3.75, 0f, 0f));
        FrustumPlanes frustum = frustumWithOffset(128.0f);
        gate.recordDispatch(0, 5L, 40, cam, frustum, false, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE);

        // Generation moved
        assertFalse(gate.canReuse(0, 6L, 40, cam, frustum, false, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE, 0));
        // Section count changed
        assertFalse(gate.canReuse(0, 5L, 41, cam, frustum, false, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE, 0));
        // Camera moved by sub-block fraction
        assertFalse(gate.canReuse(0, 5L, 40, CameraSection.of(new CameraPose(10.26, 64.5, -3.75, 0f, 0f)), frustum, false, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE, 0));
        // Frustum changed
        assertFalse(gate.canReuse(0, 5L, 40, cam, frustumWithOffset(129.0f), false, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE, 0));
        // Entity/BE occlusion boxes present
        assertFalse(gate.canReuse(0, 5L, 40, cam, frustum, false, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE, 1));
        // Reset clears all slots
        gate.reset();
        assertFalse(gate.canReuse(0, 5L, 40, cam, frustum, false, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE, 0));
    }

    @Test
    void hiZReuseRequiresZeroOccludedDrainVerification() {
        StaticCullReuseGate gate = new StaticCullReuseGate(2);
        CameraSection cam = CameraSection.of(new CameraPose(0.0, 70.0, 0.0, 0f, 0f));
        FrustumPlanes frustum = frustumWithOffset(128.0f);

        gate.recordDispatch(0, 1L, 100, cam, frustum, true, true, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE);
        // Before drain verification, Hi-Z reuse is conservatively blocked
        assertFalse(gate.canReuse(0, 1L, 100, cam, frustum, true, true, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE, 0));

        // Non-zero occluded count keeps reuse blocked (a moving entity could uncover terrain)
        gate.onHiZDrain(0, 12);
        assertFalse(gate.canReuse(0, 1L, 100, cam, frustum, true, true, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE, 0));

        // Zero occluded count proves every frustum-visible section survived -> safe to reuse
        gate.onHiZDrain(0, 0);
        assertTrue(gate.canReuse(0, 1L, 100, cam, frustum, true, true, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE, 0));
    }

    @Test
    void fogChangeBlocksReuseAndSameFogReuses() {
        StaticCullReuseGate gate = new StaticCullReuseGate(2);
        CameraSection cam = CameraSection.of(new CameraPose(10.25, 64.5, -3.75, 0f, 0f));
        FrustumPlanes frustum = frustumWithOffset(128.0f);
        gate.recordDispatch(0, 1L, 50, cam, frustum, true, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE);

        // Identical fogCull words: reuse is granted.
        assertTrue(gate.canReuse(0, 1L, 50, cam, frustum, true, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE, 0));
        // Fog tuple became invalid (words zeroed, as the caller passes them).
        assertFalse(gate.canReuse(0, 1L, 50, cam, frustum, true, false, false, 0, 0, 0, 0));
        // Validity alone differs, even with the same words.
        assertFalse(gate.canReuse(0, 1L, 50, cam, frustum, true, false, false, FOG_END_BITS, FOG_MODE, FOG_SHAPE, 0));
        // Fog end moved.
        assertFalse(gate.canReuse(0, 1L, 50, cam, frustum, true, false, true,
                Float.floatToRawIntBits(128.0f), FOG_MODE, FOG_SHAPE, 0));
        // Fog mode changed.
        assertFalse(gate.canReuse(0, 1L, 50, cam, frustum, true, false, true, FOG_END_BITS, 0, FOG_SHAPE, 0));
        // Fog shape changed.
        assertFalse(gate.canReuse(0, 1L, 50, cam, frustum, true, false, true, FOG_END_BITS, FOG_MODE, 1, 0));
        // The recorded key is untouched by the blocked checks: same fog still reuses.
        assertTrue(gate.canReuse(0, 1L, 50, cam, frustum, true, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE, 0));
        assertEquals(2L, gate.reuseHits());
    }

    @Test
    void invalidateSlotBlocksReuseUntilRedispatch() {
        StaticCullReuseGate gate = new StaticCullReuseGate(2);
        CameraSection cam = CameraSection.of(new CameraPose(10.25, 64.5, -3.75, 0f, 0f));
        FrustumPlanes frustum = frustumWithOffset(128.0f);
        gate.recordDispatch(0, 1L, 50, cam, frustum, true, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE);
        gate.recordDispatch(1, 1L, 50, cam, frustum, true, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE);
        assertTrue(gate.canReuse(0, 1L, 50, cam, frustum, true, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE, 0));

        // A dispatch the gate did not record (pack dual cull) overwrote slot 0.
        gate.invalidate(0);
        assertFalse(gate.canReuse(0, 1L, 50, cam, frustum, true, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE, 0));
        // A later Hi-Z drain must not resurrect the invalidated slot.
        gate.onHiZDrain(0, 0);
        assertFalse(gate.canReuse(0, 1L, 50, cam, frustum, true, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE, 0));
        // Invalidation is per-slot: slot 1 still reuses.
        assertTrue(gate.canReuse(1, 1L, 50, cam, frustum, true, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE, 0));
        // Out-of-range slots are ignored.
        gate.invalidate(-1);
        gate.invalidate(2);
        assertTrue(gate.canReuse(1, 1L, 50, cam, frustum, true, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE, 0));

        // A fresh recorded dispatch re-keys slot 0 and reuse resumes.
        gate.recordDispatch(0, 1L, 50, cam, frustum, true, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE);
        assertTrue(gate.canReuse(0, 1L, 50, cam, frustum, true, false, true, FOG_END_BITS, FOG_MODE, FOG_SHAPE, 0));
    }
}
