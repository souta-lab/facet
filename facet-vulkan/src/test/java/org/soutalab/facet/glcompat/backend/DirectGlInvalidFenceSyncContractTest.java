package org.soutalab.facet.glcompat.backend;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * glFenceSync accepts only GL_SYNC_GPU_COMMANDS_COMPLETE as the
 * condition and no flags; an unrecognised condition generates
 * GL_INVALID_ENUM, nonzero flags generate GL_INVALID_VALUE, and
 * both return NULL without minting a sync object. The tracker
 * minted a live sync for any garbage, so glIsSync answered true
 * for it and waits reported it signaled. The one valid form
 * stays legal.
 */
class DirectGlInvalidFenceSyncContractTest {

    private static final int GL_SYNC_GPU_COMMANDS_COMPLETE = 0x9117;
    private static final int GL_INVALID_ENUM = 0x0500;
    private static final int GL_INVALID_VALUE = 0x0501;
    private static final int GL_NO_ERROR = 0;

    private static DirectGlStateTracker freshTracker() {
        return new DirectGlRuntime().stateTracker;
    }

    @Test
    void invalidConditionAndFlagsAreRefusedWithoutMinting() {
        DirectGlStateTracker tracker = freshTracker();
        assertEquals(GL_NO_ERROR, tracker.getError());
        for (int bad : new int[] {0, 0x9116, 0x9118, 0x0404, -1}) {
            assertEquals(0L, tracker.fenceSync(bad, 0),
                    "invalid condition returns NULL");
            assertEquals(GL_INVALID_ENUM, tracker.getError());
            assertEquals(GL_NO_ERROR, tracker.getError(), "error is read-and-clear");
        }
        for (int flags : new int[] {1, 2, -1, Integer.MIN_VALUE}) {
            assertEquals(0L, tracker.fenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, flags),
                    "nonzero flags return NULL");
            assertEquals(GL_INVALID_VALUE, tracker.getError());
            assertEquals(GL_NO_ERROR, tracker.getError(), "error is read-and-clear");
        }
    }

    @Test
    void validFenceSyncStaysLegal() {
        DirectGlStateTracker tracker = freshTracker();
        long first = tracker.fenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        long second = tracker.fenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        assertNotEquals(0L, first);
        assertNotEquals(0L, second);
        assertNotEquals(first, second, "each valid fence mints its own sync");
        assertEquals(GL_NO_ERROR, tracker.getError());
        tracker.deleteSync(first);
        tracker.deleteSync(second);
    }
}
