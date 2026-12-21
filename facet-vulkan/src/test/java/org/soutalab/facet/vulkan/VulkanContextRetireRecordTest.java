package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.util.Arrays;

import org.junit.jupiter.api.Test;

/**
 * The H3 handle-carrying retirement record (NEON-FINALFORM 問4-H3): the
 * compiled pack graph retires its variant pool only when a retirement
 * names a view a live variant references, so retirements record their
 * handle, and the executor drains them under a watermark that never
 * advances past a record the drain did not observe. The record lives on
 * the context beside the coarse retire generation; these tests exercise
 * it on a bare context, whose retire fields need no device.
 */
class VulkanContextRetireRecordTest {

    private static VulkanContext bareContext() throws Exception {
        Constructor<VulkanContext> ctor = VulkanContext.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        return ctor.newInstance();
    }

    @Test
    void handledRetirementsDrainByHandle() throws Exception {
        VulkanContext context = bareContext();
        context.noteImageViewRetired(111L);
        context.noteImageViewRetired(222L);
        VulkanContext.RetiredViews drained = context.drainRetiredViews(0L);
        long[] handles = drained.handles().clone();
        Arrays.sort(handles);
        assertArrayEquals(new long[]{111L, 222L}, handles);
        assertFalse(drained.unattributed());
        assertTrue(drained.watermark() > 0L);
        VulkanContext.RetiredViews again = context.drainRetiredViews(drained.watermark());
        assertEquals(0, again.handles().length, "drained records stay drained");
        assertEquals(drained.watermark(), again.watermark());
    }

    @Test
    void unattributedRetirementsDegradeTheDrain() throws Exception {
        VulkanContext context = bareContext();
        context.noteImageViewRetired();
        VulkanContext.RetiredViews drained = context.drainRetiredViews(0L);
        assertTrue(drained.unattributed(),
                "a retirement without a handle reports as unattributed");
        assertEquals(0, drained.handles().length);
        context.noteImageViewRetired(0L);
        VulkanContext.RetiredViews zero = context.drainRetiredViews(drained.watermark());
        assertTrue(zero.unattributed(), "a zero handle degrades to the unattributed form");
    }

    @Test
    void watermarkNeverSkipsAnUnseenRecord() throws Exception {
        VulkanContext context = bareContext();
        context.noteImageViewRetired(111L);
        VulkanContext.RetiredViews first = context.drainRetiredViews(0L);
        context.noteImageViewRetired(333L);
        VulkanContext.RetiredViews second = context.drainRetiredViews(first.watermark());
        assertArrayEquals(new long[]{333L}, second.handles(),
                "a record landing after a drain arrives in the next one, never skipped");
        assertTrue(second.watermark() > first.watermark());
    }
}
