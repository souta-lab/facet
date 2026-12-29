package org.soutalab.facet.glcompat.hooks;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.soutalab.facet.glcompat.DisplayListManager;
import org.soutalab.facet.glcompat.GLStateManager;
import org.soutalab.facet.glcompat.recording.CommandRecorder;

import java.util.function.BooleanSupplier;

/** Drains deferred geometry before changing state that is not stored with each batch. */
public final class BatchStateGuard {
    public static Runnable flush;
    /** Drains deferred geometry before the host submits a blended immediate draw. */
    public static Runnable drawFlush;
    /** Host predicate: whether the current draw may be batched, so a program change has to wait. */
    public static volatile BooleanSupplier batchingAllowed = () -> false;
    private static int suspended;

    private BatchStateGuard() {}

    public static void suspend() { suspended++; }
    public static void resume() { suspended--; }
    public static boolean isSuspended() { return suspended != 0; }

    /** Whether the renderer currently in control defers its draws into a batch. */
    public static boolean isBatching() { return batchingAllowed.getAsBoolean(); }

    /** Whether a deferred-geometry drain is installed at all (the common case is none). */
    public static boolean hasFlush() { return flush != null; }

    public static void beforeChange() {
        run(flush);
    }

    /** Lets the host submit deferred geometry before an immediate draw. */
    public static void beforeDraw() {
        run(drawFlush);
    }

    private static void run(Runnable action) {
        if (action == null || suspended != 0 || !GLStateManager.isMainThread()
            || DisplayListManager.getRecordMode() == DisplayListManager.RecordMode.COMPILE) return;
        final CommandRecorder recorder = DisplayListManager.isRecording() ? DisplayListManager.pauseRecording() : null;
        suspend();
        try {
            action.run();
        } finally {
            resume();
            if (recorder != null) DisplayListManager.resumeRecording(recorder);
        }
    }
}
