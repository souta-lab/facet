package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link GlComputeLimits#publish} froze its two work-group triples unguarded: a null
 * triple died with an unnamed {@link NullPointerException}, a short triple with an
 * unnamed {@link ArrayIndexOutOfBoundsException}, and a longer array was silently
 * truncated to its first three values. The documented contract is the device's
 * maxComputeWorkGroupCount / maxComputeWorkGroupSize x/y/z triples, so anything else
 * is refused by name, before the published snapshot is touched.
 */
class GlComputeLimitsPublishTripleContractTest {

    private static final int WORK_GROUP_COUNT = 0x91BE;
    private static final int WORK_GROUP_SIZE = 0x91BF;

    @AfterEach
    void unpublish() {
        GlComputeLimits.unpublish();
    }

    private static void publishSynthetic() {
        GlComputeLimits.publish(
                new int[]{11, 22, 33},
                new int[]{256, 128, 64},
                512, 49152, 14, 96, 32, 24);
    }

    @Test
    void nullWorkGroupCountIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () ->
                GlComputeLimits.publish(null, new int[]{256, 128, 64}, 512, 49152, 14, 96, 32, 24));
        assertTrue(e.getMessage().contains("workGroupCount"), e.getMessage());
    }

    @Test
    void nullWorkGroupSizeIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () ->
                GlComputeLimits.publish(new int[]{11, 22, 33}, null, 512, 49152, 14, 96, 32, 24));
        assertTrue(e.getMessage().contains("workGroupSize"), e.getMessage());
    }

    @Test
    void shortTripleIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () ->
                GlComputeLimits.publish(new int[]{11, 22}, new int[]{256, 128, 64},
                        512, 49152, 14, 96, 32, 24));
        assertTrue(e.getMessage().contains("workGroupCount"), e.getMessage());
    }

    @Test
    void longerThanTripleIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () ->
                GlComputeLimits.publish(new int[]{11, 22, 33}, new int[]{256, 128, 64, 32},
                        512, 49152, 14, 96, 32, 24));
        assertTrue(e.getMessage().contains("workGroupSize"), e.getMessage());
    }

    @Test
    void refusedPublishLeavesPreviousSnapshotAnswering() {
        publishSynthetic();
        assertThrows(IllegalArgumentException.class, () ->
                GlComputeLimits.publish(new int[]{1}, new int[]{256, 128, 64},
                        512, 49152, 14, 96, 32, 24));
        assertEquals(11, GlComputeLimits.answer(WORK_GROUP_COUNT, 0));
        assertEquals(33, GlComputeLimits.answer(WORK_GROUP_COUNT, 2));
        assertEquals(64, GlComputeLimits.answer(WORK_GROUP_SIZE, 2));
    }

    @Test
    void exactTriplesStillPublish() {
        publishSynthetic();
        assertEquals(11, GlComputeLimits.answer(WORK_GROUP_COUNT, 0));
        assertEquals(22, GlComputeLimits.answer(WORK_GROUP_COUNT, 1));
        assertEquals(33, GlComputeLimits.answer(WORK_GROUP_COUNT, 2));
        assertEquals(256, GlComputeLimits.answer(WORK_GROUP_SIZE, 0));
        assertEquals(128, GlComputeLimits.answer(WORK_GROUP_SIZE, 1));
        assertEquals(64, GlComputeLimits.answer(WORK_GROUP_SIZE, 2));
    }
}
