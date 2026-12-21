package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A block change that removes an occluder at a section border must pull
 * occluded block entities in the neighbouring sections due for a retest,
 * not only those in the changed section itself (issue #429 section 1:
 * block entities retest on nearby block changes). Subjects two sections
 * away keep their cadence, and no verdict changes without a retest.
 */
class OcclusionNeighborhoodWakeContractTest {

    private static long blockEntityKey(int x, int y, int z) {
        return OcclusionCullManager.BLOCK_ENTITY_KEY_BIT
                | ((long) (x & 0x3FFFFFF) << 38)
                | ((long) (y & 0xFFF) << 26)
                | (z & 0x3FFFFFFL);
    }

    private static MemorySegment directSegment(int bytes) {
        return MemorySegment.ofBuffer(
                ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN));
    }

    private static void stageAndDrainOccluded(OcclusionCullManager mgr) {
        int pending = mgr.pendingBoxCount();
        if (pending <= 0) {
            return;
        }
        MemorySegment dstBoxes =
                directSegment(OcclusionCullManager.BOX_RECORD_BYTES * pending);
        long[] slotKeys = new long[pending];
        int staged = mgr.stageBoxQueries(dstBoxes, slotKeys, 0.0, 64.0, 0.0);
        MemorySegment zeroBits = directSegment((int) OcclusionCullManager.BOX_BITS_BYTES);
        mgr.drainBoxVisibility(zeroBits, slotKeys, staged);
    }

    private static boolean query(OcclusionCullManager mgr, long key, int x, int y, int z) {
        return mgr.queryBoxVisible(key, x, y, z, x + 1.0, y + 2.0, z + 1.0,
                0.0, 0.0, 0.0);
    }

    @Test
    void neighborhoodChangeWakesAdjacentSectionsOnly() {
        // Changed section (20, 4, 20). Subjects: same section, +x/+y/+z and
        // diagonal neighbours, one two sections away, one in negative
        // sections for the sign-extension path.
        int[][] positions = {
                {320, 64, 320},   // section (20, 4, 20) - same
                {336, 64, 320},   // section (21, 4, 20) - +x neighbour
                {320, 80, 320},   // section (20, 5, 20) - +y neighbour
                {320, 64, 336},   // section (20, 4, 21) - +z neighbour
                {336, 80, 336},   // section (21, 5, 21) - diagonal neighbour
                {352, 64, 320},   // section (22, 4, 20) - two sections away
                {-320, 64, -320}, // section (-20, 4, -20) - negative sections
        };
        long[] keys = new long[positions.length];
        for (int i = 0; i < positions.length; i++) {
            keys[i] = blockEntityKey(positions[i][0], positions[i][1], positions[i][2]);
        }

        OcclusionCullManager mgr = new OcclusionCullManager();
        // Cull every subject, then advance to a quiet frame where nobody is
        // due, so any test after the note is the note's doing alone.
        long frame = 1L;
        boolean quiet = false;
        while (frame <= 80L && !quiet) {
            mgr.onFrameBegin(frame, true, false, 0.0, 64.0, 0.0);
            for (int i = 0; i < keys.length; i++) {
                query(mgr, keys[i], positions[i][0], positions[i][1], positions[i][2]);
            }
            if (mgr.pendingBoxCount() == 0 && frame > 20L) {
                quiet = true;
            } else {
                stageAndDrainOccluded(mgr);
                frame++;
            }
        }
        assertTrue(quiet, "a quiet frame with nobody due is reached");
        for (int i = 0; i < keys.length; i++) {
            assertFalse(query(mgr, keys[i], positions[i][0], positions[i][1], positions[i][2]),
                    "subject " + i + " is culled before the note");
        }
        assertEquals(0, mgr.pendingBoxCount(), "nobody is due on the quiet frame");

        mgr.noteNeighborhoodChanged(20, 4, 20);
        for (int i = 0; i < keys.length; i++) {
            assertFalse(query(mgr, keys[i], positions[i][0], positions[i][1], positions[i][2]),
                    "the verdict itself only changes through a retest, never through the note");
        }
        assertEquals(5, mgr.pendingBoxCount(),
                "same-section and neighbouring-section subjects wake; "
                        + "the subject two sections away and the distant one do not");
        stageAndDrainOccluded(mgr);

        // The negative-section subject wakes from a diagonally adjacent
        // changed section once it is quiet again.
        frame++;
        quiet = false;
        while (frame <= 160L && !quiet) {
            mgr.onFrameBegin(frame, true, false, 0.0, 64.0, 0.0);
            query(mgr, keys[6], positions[6][0], positions[6][1], positions[6][2]);
            if (mgr.pendingBoxCount() == 0) {
                quiet = true;
            } else {
                stageAndDrainOccluded(mgr);
                frame++;
            }
        }
        assertTrue(quiet, "the negative-section subject goes quiet again");
        mgr.noteNeighborhoodChanged(-19, 5, -21);
        assertFalse(query(mgr, keys[6], positions[6][0], positions[6][1], positions[6][2]));
        assertEquals(1, mgr.pendingBoxCount(),
                "a diagonally neighbouring change wakes the negative-section subject");
    }
}
