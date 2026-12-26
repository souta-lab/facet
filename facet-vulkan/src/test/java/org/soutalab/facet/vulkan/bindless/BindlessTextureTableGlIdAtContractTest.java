package org.soutalab.facet.vulkan.bindless;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@code glIdAt} is the slot-indexed read of the frozen bindless table. Its sibling
 * lookups ({@code slotOf}, {@code handleOf}, {@code completeDeferredRelease}) all
 * refuse an out-of-table handle/name gracefully; {@code glIdAt} indexed the slot
 * array unchecked, so a slot outside {@code [0, capacity)} died as an unnamed
 * array-index error instead of resolving to -1 like a free slot.
 */
class BindlessTextureTableGlIdAtContractTest {

    @Test
    void inRangeSlotsReadBackExactlyAsBefore() {
        BindlessTextureTable table = new BindlessTextureTable(4);
        assertEquals(-1, table.glIdAt(0));
        assertEquals(-1, table.glIdAt(3));
        int handle = table.register(100);
        assertEquals(0, table.slotOf(handle));
        assertEquals(100, table.glIdAt(0));
        table.release(100);
        assertEquals(-1, table.glIdAt(0));
    }

    @Test
    void slotsOutsideTheTableResolveToMinusOne() {
        BindlessTextureTable table = new BindlessTextureTable(4);
        table.register(100);
        assertEquals(-1, table.glIdAt(-1));
        assertEquals(-1, table.glIdAt(4));
        // A capped Tier 1 table: slots up to the fixed CAPACITY are still outside it.
        assertEquals(-1, table.glIdAt(BindlessTextureTable.CAPACITY - 1));
        assertEquals(-1, table.glIdAt(BindlessTextureTable.CAPACITY));
        assertEquals(-1, table.glIdAt(Integer.MIN_VALUE));
        assertEquals(-1, table.glIdAt(Integer.MAX_VALUE));
        // The refusal changes nothing.
        assertEquals(1, table.size());
        assertEquals(100, table.glIdAt(0));
    }

    @Test
    void fullCapacityTableRefusesOnlyOutsideItsOwnRange() {
        BindlessTextureTable table = new BindlessTextureTable();
        table.register(7);
        assertEquals(7, table.glIdAt(0));
        assertEquals(-1, table.glIdAt(BindlessTextureTable.CAPACITY - 1));
        assertEquals(-1, table.glIdAt(BindlessTextureTable.CAPACITY));
        assertEquals(-1, table.glIdAt(-1));
    }
}
