package org.soutalab.facet.vulkan.terrain.lane1;

import org.soutalab.facet.core.frame.FrustumPlanes;

/**
 * Per-frame-slot reuse gate for static-camera GPU terrain culling (inspired by Meshelium's
 * phase-B CPU skip).
 *
 * <p>Each ring slot owns its own {@code cullCommands[slot]} and {@code cullCounters[slot]}
 * buffers. When a frame re-acquires a completed slot whose prior cull dispatch ran for the
 * exact bit-identical {@code (storeGeneration, descCount, cameraSection, frustum, twoStage,
 * hiZActive, fogCull)} state — the fogCull words (tuple validity, fog-end bits, fog mode,
 * fog shape) are cull-shader inputs, so a fog change alone can change which sections the
 * dispatch keeps — and either Hi-Z was inactive (frustum-only) or the prior Hi-Z drain
 * occluded zero sections (every frustum-visible section survived, so no section can be hidden
 * behind a moved entity) — the slot's existing indirect command and counter buffers are
 * mathematically identical to re-running the compute cull and can be reused directly.
 */
final class StaticCullReuseGate {

    private static final int FRUSTUM_FLOATS = FrustumPlanes.PLANE_COUNT * 4;

    private static final class SlotState {
        boolean valid;
        long storeGeneration;
        int descCount;
        int camSecX;
        int camSecY;
        int camSecZ;
        int camFracXBits;
        int camFracYBits;
        int camFracZBits;
        final int[] frustumBits = new int[FRUSTUM_FLOATS];
        boolean twoStage;
        boolean hiZActive;
        boolean fogValid;
        int fogEndBits;
        int fogMode;
        int fogShape;
        boolean zeroOccludedVerified;
    }

    private final SlotState[] slots;
    private long reuseHits;
    private long dispatchesRecorded;

    StaticCullReuseGate(int frameSlots) {
        this.slots = new SlotState[Math.max(1, frameSlots)];
        for (int i = 0; i < this.slots.length; i++) {
            this.slots[i] = new SlotState();
        }
    }

    /**
     * Records the completed Hi-Z drain result for {@code slot}. Only slots whose prior Hi-Z
     * dispatch occluded zero sections are eligible for static reuse while Hi-Z is active.
     */
    void onHiZDrain(int slot, int gpuOccluded) {
        if (slot < 0 || slot >= slots.length) {
            return;
        }
        slots[slot].zeroOccludedVerified = (gpuOccluded == 0);
    }

    /**
     * Returns whether {@code slot}'s already-populated indirect command/counter buffers can be
     * reused without re-dispatching the GPU terrain cull shader.
     */
    boolean canReuse(int slot, long storeGeneration, int descCount,
                     CameraSection cameraSection, FrustumPlanes frustum,
                     boolean twoStage, boolean hiZActive,
                     boolean fogValid, int fogEndBits, int fogMode, int fogShape,
                     int boxCount) {
        if (slot < 0 || slot >= slots.length || boxCount > 0
                || cameraSection == null || frustum == null || descCount <= 0) {
            return false;
        }
        SlotState s = slots[slot];
        if (!s.valid) {
            return false;
        }
        if (hiZActive && !s.zeroOccludedVerified) {
            return false;
        }
        if (s.storeGeneration != storeGeneration
                || s.descCount != descCount
                || s.twoStage != twoStage
                || s.hiZActive != hiZActive
                || s.fogValid != fogValid
                || s.fogEndBits != fogEndBits
                || s.fogMode != fogMode
                || s.fogShape != fogShape
                || s.camSecX != cameraSection.x()
                || s.camSecY != cameraSection.y()
                || s.camSecZ != cameraSection.z()
                || s.camFracXBits != Float.floatToRawIntBits(cameraSection.fracX())
                || s.camFracYBits != Float.floatToRawIntBits(cameraSection.fracY())
                || s.camFracZBits != Float.floatToRawIntBits(cameraSection.fracZ())) {
            return false;
        }
        int idx = 0;
        for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
            for (int c = 0; c < 4; c++) {
                if (s.frustumBits[idx++] != Float.floatToRawIntBits(frustum.coefficient(plane, c))) {
                    return false;
                }
            }
        }
        reuseHits++;
        return true;
    }

    /** Records that {@code slot} just dispatched a fresh GPU cull for the given key. */
    void recordDispatch(int slot, long storeGeneration, int descCount,
                        CameraSection cameraSection, FrustumPlanes frustum,
                        boolean twoStage, boolean hiZActive,
                        boolean fogValid, int fogEndBits, int fogMode, int fogShape) {
        if (slot < 0 || slot >= slots.length || cameraSection == null || frustum == null) {
            return;
        }
        SlotState s = slots[slot];
        s.valid = true;
        s.storeGeneration = storeGeneration;
        s.descCount = descCount;
        s.camSecX = cameraSection.x();
        s.camSecY = cameraSection.y();
        s.camSecZ = cameraSection.z();
        s.camFracXBits = Float.floatToRawIntBits(cameraSection.fracX());
        s.camFracYBits = Float.floatToRawIntBits(cameraSection.fracY());
        s.camFracZBits = Float.floatToRawIntBits(cameraSection.fracZ());
        int idx = 0;
        for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
            for (int c = 0; c < 4; c++) {
                s.frustumBits[idx++] = Float.floatToRawIntBits(frustum.coefficient(plane, c));
            }
        }
        s.twoStage = twoStage;
        s.hiZActive = hiZActive;
        s.fogValid = fogValid;
        s.fogEndBits = fogEndBits;
        s.fogMode = fogMode;
        s.fogShape = fogShape;
        // Frustum-only culls never depend on Hi-Z depth; Hi-Z culls must be verified on drain.
        s.zeroOccludedVerified = !hiZActive;
        dispatchesRecorded++;
    }

    /**
     * Invalidates one slot: its buffers were overwritten by a dispatch this gate did not
     * record (e.g. the pack dual cull), so the recorded key and any zero-occluded
     * verification no longer describe the slot's contents and reuse must not be granted
     * until a fresh {@link #recordDispatch} re-keys the slot.
     */
    void invalidate(int slot) {
        if (slot < 0 || slot >= slots.length) {
            return;
        }
        slots[slot].valid = false;
        slots[slot].zeroOccludedVerified = false;
    }

    /** Invalidates all slots (e.g., on world reset or store switch). */
    void reset() {
        for (SlotState s : slots) {
            s.valid = false;
            s.zeroOccludedVerified = false;
        }
    }

    long reuseHits() {
        return reuseHits;
    }

    long dispatchesRecorded() {
        return dispatchesRecorded;
    }
}
