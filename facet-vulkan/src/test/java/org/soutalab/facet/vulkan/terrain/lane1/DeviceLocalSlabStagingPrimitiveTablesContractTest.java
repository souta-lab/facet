package org.soutalab.facet.vulkan.terrain.lane1;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Perf seat 77 under #1822: the transient staging ledger of a device-local
 * slab space is keyed primitively. On the staged profile (discrete GPU
 * without ReBAR) every terrain upload range runs {@code segment()} then
 * {@code flushRange()}, and both probed boxed {@code HashMap<Long, ...>}
 * tables by slab offset - a Long box for the offset on every file, probe
 * and remove, plus a boxed address value and a boxed retired list. The
 * answers must stay exact: a stored address is never 0 ({@code segment()}
 * throws when the allocation returns 0), so 0 is the absent answer
 * put/remove hand back where the boxed tables answered null - a
 * re-segmented range retires its earlier chunk, a flush frees exactly the
 * chunk it uploaded, and close frees what is still filed plus the retired.
 * Construction needs a live device, so the table shapes are pinned by
 * declared type and the sentinel answers executed on the tables themselves.
 */
class DeviceLocalSlabStagingPrimitiveTablesContractTest {

    @Test
    void stagingTablesArePrimitiveKeyed() throws Exception {
        Field addresses = DeviceLocalSlabSpace.class.getDeclaredField("stagingAddresses");
        assertEquals(Long2LongOpenHashMap.class, addresses.getType(),
                "stagingAddresses must be primitive keyed and valued");
        Field segments = DeviceLocalSlabSpace.class.getDeclaredField("stagingSegments");
        assertEquals(Long2ObjectOpenHashMap.class, segments.getType(),
                "stagingSegments must be primitive keyed");
        Field retired = DeviceLocalSlabSpace.class.getDeclaredField("retiredAddresses");
        assertEquals(LongArrayList.class, retired.getType(),
                "retiredAddresses must hold primitive addresses");
    }

    @Test
    void zeroIsTheExactAbsentAnswerForAddresses() {
        // Slab offsets far outside the Long cache, chunk addresses non-zero
        // by construction (segment throws on a 0 allocation).
        long offsetA = 0x0000_0003_0000_0000L;
        long offsetB = 0x0000_0007_FFFF_FFF0L;
        long chunkA = 0x0000_7F00_1234_5000L;
        long chunkA2 = 0x0000_7F00_1234_6000L;
        long chunkB = 0x0000_7F00_1234_7000L;

        Long2LongOpenHashMap addresses = new Long2LongOpenHashMap();
        // First filing of a range: no earlier chunk to retire.
        assertEquals(0L, addresses.put(offsetA, chunkA));
        assertEquals(0L, addresses.put(offsetB, chunkB));
        // Re-segmented before its flush: put hands back the earlier chunk,
        // which is exactly the address retired for close().
        assertEquals(chunkA, addresses.put(offsetA, chunkA2));
        // Flush removes and frees exactly the filed chunk; a second remove
        // of the same offset answers absent, so nothing is freed twice.
        assertEquals(chunkA2, addresses.remove(offsetA));
        assertEquals(0L, addresses.remove(offsetA));
        assertEquals(chunkB, addresses.remove(offsetB));
        assertEquals(0, addresses.size());
    }

    @Test
    void segmentTableAnswersNullForUnfiledOffsets() {
        long offset = 0x0000_0005_0000_0010L;
        Long2ObjectOpenHashMap<Object> segments = new Long2ObjectOpenHashMap<>();
        Object chunk = new Object();
        // flushRange probes by offset and falls back to the shadow when the
        // answer is null; filing and removing must keep that exact.
        assertEquals(null, segments.get(offset));
        segments.put(offset, chunk);
        assertEquals(chunk, segments.get(offset));
        assertEquals(chunk, segments.remove(offset));
        assertEquals(null, segments.get(offset));
    }
}
