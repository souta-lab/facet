package org.soutalab.facet.vulkan.bindless;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * perfnext census #11: {@link BindlessDeferredReleaseQueue} kept its two parallel ledgers in
 * {@code ArrayList<Integer>} / {@code ArrayList<Long>}, so every deferred release (texture-destroy
 * path) paid an {@code Integer} and a {@code Long} box and every drain scan unboxed both. The
 * ledgers are now primitive fastutil lists. The semantics that must not move are: the
 * (handle, retireAtValue) pair stays aligned, a drain scans the whole queue (an out-of-order low
 * stamp is not stranded behind a high one), entries above the completion value stay queued in
 * order, and a fully drained queue is empty.
 */
class BindlessDeferredReleasePrimitiveContractTest {

    private static Object fieldOf(Object target, String name) throws Exception {
        Field field = BindlessDeferredReleaseQueue.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    @Test
    @DisplayName("both deferred-release ledgers are primitive lists")
    void ledgersArePrimitiveLists() throws Exception {
        BindlessDeferredReleaseQueue queue = new BindlessDeferredReleaseQueue();
        assertTrue(fieldOf(queue, "handles") instanceof IntArrayList,
                "handles must be a primitive int list");
        assertTrue(fieldOf(queue, "retireAtValues") instanceof LongArrayList,
                "retireAtValues must be a primitive long list");
    }

    @Test
    @DisplayName("a partial drain keeps the surviving pair aligned and in order")
    void partialDrainKeepsPairsAligned() throws Exception {
        BindlessTextureTable table = new BindlessTextureTable();
        BindlessDeferredReleaseQueue queue = new BindlessDeferredReleaseQueue();
        table.register(100);
        table.register(200);
        table.register(300);
        assertTrue(queue.defer(table, 100, 50L));
        assertTrue(queue.defer(table, 200, 5L));
        assertTrue(queue.defer(table, 300, 60L));
        // Only the out-of-order low stamp (200 @ 5) is due; the other two stay queued.
        assertEquals(1, queue.drain(table, 5L, () -> 5L));
        assertEquals(2, queue.pending());
        IntArrayList handles = (IntArrayList) fieldOf(queue, "handles");
        LongArrayList values = (LongArrayList) fieldOf(queue, "retireAtValues");
        assertEquals(2, handles.size());
        assertEquals(2, values.size());
        assertEquals(50L, values.getLong(0));
        assertEquals(60L, values.getLong(1));
        // The surviving handles still complete against their own stamps, not each other's.
        assertEquals(0, queue.drain(table, 49L, () -> 49L));
        assertEquals(1, queue.drain(table, 50L, () -> 50L));
        assertEquals(1, queue.drain(table, 60L, () -> 60L));
        assertEquals(0, queue.pending());
        assertEquals(0, table.retiringCount());
    }
}
