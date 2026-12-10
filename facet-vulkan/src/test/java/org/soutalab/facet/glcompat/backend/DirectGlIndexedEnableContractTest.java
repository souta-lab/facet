package org.soutalab.facet.glcompat.backend;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry;

/**
 * The indexed-enable contract (q-1164): {@code glEnablei}/{@code glDisablei}/
 * {@code glIsEnabledi} carry a draw-buffer index, and every route used to drop
 * it - native capture broadcast an index-1 enable onto the scalar state, the
 * backend recorded index 0 where no draw reads it, and the executor's query
 * answered false for enables its own record held. Buffer 0 is the attachment
 * the sink draws, so index 0 seats the scalar record; later buffers record
 * beside it and answer from their own record only.
 */
class DirectGlIndexedEnableContractTest {

    private static final int GL_BLEND = 0x0BE2;

    @Test
    void backendIndexZeroSeatsTheScalarEnable() {
        DirectGlExecutor executor = new DirectGlExecutor();
        DirectGlStateTracker tracker = new DirectGlRuntime().stateTracker;

        tracker.enablei(GL_BLEND, 0);
        executor.enablei(GL_BLEND, 0);
        assertTrue(tracker.enabledCaps.contains(GL_BLEND),
                "enablei(buffer 0) must reach the scalar enable draws read");
        assertTrue(executor.isEnabledIndexed(GL_BLEND, 0));
        assertFalse(executor.isEnabledIndexed(GL_BLEND, 1));

        tracker.disablei(GL_BLEND, 0);
        executor.disablei(GL_BLEND, 0);
        assertFalse(tracker.enabledCaps.contains(GL_BLEND));
        assertFalse(executor.isEnabledIndexed(GL_BLEND, 0));
    }

    @Test
    void backendIndexPastZeroRecordsWithoutBroadcasting() {
        DirectGlExecutor executor = new DirectGlExecutor();
        DirectGlStateTracker tracker = new DirectGlRuntime().stateTracker;

        tracker.enablei(GL_BLEND, 1);
        executor.enablei(GL_BLEND, 1);
        assertFalse(tracker.enabledCaps.contains(GL_BLEND),
                "enablei(buffer 1) must not turn blend on for buffer 0");
        assertTrue(executor.isEnabledIndexed(GL_BLEND, 1),
                "the query must answer from the indexed record, not deny it");
        assertFalse(executor.isEnabledIndexed(GL_BLEND, 0));

        executor.enable(GL_BLEND);
        assertTrue(executor.isEnabledIndexed(GL_BLEND, 0),
                "a scalar enable seats buffer 0's indexed query");
    }

    @Test
    void captureIndexPastZeroDoesNotBroadcastOntoScalar() {
        DirectGlCaptureEntry.setCapabilityIndexed(GL_BLEND, 0, false);
        DirectGlCaptureEntry.setCapabilityIndexed(GL_BLEND, 1, false);
        try {
            DirectGlCaptureEntry.setCapabilityIndexed(GL_BLEND, 1, true);
            assertFalse(DirectGlCaptureEntry.sharedEnabled(GL_BLEND),
                    "capture enablei(buffer 1) must not broadcast onto the scalar state");
            assertTrue(DirectGlCaptureEntry.sharedEnabledIndexed(GL_BLEND, 1));
            assertFalse(DirectGlCaptureEntry.sharedEnabledIndexed(GL_BLEND, 0));

            DirectGlCaptureEntry.setCapabilityIndexed(GL_BLEND, 0, true);
            assertTrue(DirectGlCaptureEntry.sharedEnabled(GL_BLEND),
                    "capture enablei(buffer 0) seats the scalar record");
            assertTrue(DirectGlCaptureEntry.sharedEnabledIndexed(GL_BLEND, 0));
        } finally {
            DirectGlCaptureEntry.setCapabilityIndexed(GL_BLEND, 0, false);
            DirectGlCaptureEntry.setCapabilityIndexed(GL_BLEND, 1, false);
        }
    }
}
