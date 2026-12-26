/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.vulkan.DirectGlFrameBridge;
import org.soutalab.facet.vulkan.FrameCoordinator;

import static org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;

/**
 * Immutable per-frame snapshot of the main-target depth-seed inputs (P-4).
 *
 * <p>Previously {@link PackFrameExecutor#recordPackDepthSeedToMainTarget} polled live static
 * state ({@link FrameCoordinator#hasHeldLane3EntriesAny()},
 * {@link FrameCoordinator#mainTargetBorrowedAny()},
 * {@link DirectGlFrameBridge#mainTargets()}, {@link DirectGlFrameBridge#mainImages()}) at the
 * tail of {@code executeFrame}. Capturing this snapshot once on the main thread before handing
 * the packet to the pack worker removes all live static reads from the worker thread and makes
 * the same-frame Lane 3 overlay happens-before dependency explicit via
 * {@link #requiresSynchronousDrain()}.
 */
public record PackDepthSeedSnapshot(
        boolean needed,
        ActiveRenderTargets mainTargets,
        DirectGlFrameBridge.MainImages mainImages,
        boolean mainTargetBorrowed) {

    /**
     * A snapshot that is not needed must carry nothing: {@link #NONE} is the only
     * not-needed shape {@link #captureCurrent()} builds. A not-needed snapshot that
     * still carries targets, images or a borrowed flag disagrees with itself, and
     * the disagreement is not inert — the executor reads {@code mainTargetBorrowed}
     * for its fullscreen-chain cache key whether or not the seed is needed, while
     * the targets and images are silently dropped. Refuse that shape by name.
     * A needed snapshot may still carry null targets/images: that is the held
     * Lane 3 frame whose bridge is unbound, and {@link #hasValidTarget()} is the
     * guard readers check before any layout transition.
     */
    public PackDepthSeedSnapshot {
        if (!needed && (mainTargets != null || mainImages != null || mainTargetBorrowed)) {
            throw new IllegalArgumentException(
                    "a depth-seed snapshot that is not needed must carry no mainTargets, "
                            + "mainImages or mainTargetBorrowed: mainTargets=" + mainTargets
                            + ", mainImages=" + mainImages
                            + ", mainTargetBorrowed=" + mainTargetBorrowed);
        }
    }

    /** Snapshot for frames with no held Lane 3 DirectGL overlay entries (normal frames). */
    public static final PackDepthSeedSnapshot NONE =
            new PackDepthSeedSnapshot(false, null, null, false);

    /**
     * Captures the current frame's depth-seed state on the main thread.
     * Normal vanilla / BSL / Complementary frames without held Lane 3 draws return {@link #NONE}.
     */
    public static PackDepthSeedSnapshot captureCurrent() {
        boolean heldLane3 = FrameCoordinator.hasHeldLane3EntriesAny();
        if (!heldLane3) {
            return NONE;
        }
        return new PackDepthSeedSnapshot(
                true,
                DirectGlFrameBridge.mainTargets(),
                DirectGlFrameBridge.mainImages(),
                FrameCoordinator.mainTargetFlipLatchedAny());
    }

    /**
     * Whether this snapshot carries valid main-target depth attachments so recording the depth
     * seed will actually execute rather than performing a wasted layout transition.
     */
    public boolean hasValidTarget() {
        return needed
                && mainTargets != null
                && mainTargets.depthAttachment() != null
                && mainTargets.width() > 0
                && mainTargets.height() > 0
                && mainImages != null
                && mainImages.depthImage() != VK_NULL_HANDLE;
    }

    /**
     * Whether the frame requires a synchronous worker drain before {@code settleCapture} emits
     * held Lane 3 DirectGL overlay draws onto the main target.
     */
    public boolean requiresSynchronousDrain() {
        return needed;
    }
}
