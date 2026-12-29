package org.soutalab.facet.vulkan.terrain.lane1;

import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Perf seat 103 (#1822): Lane 1's terrain pipeline table is probed per
 * terrain pass per frame through the reusable {@code pipelineLookup} key.
 * The key was already allocation-free, but the table was a boxed
 * {@code HashMap<PipelineKey, Long>}, so every hit unboxed the retained
 * handle. Now the table is a primitive {@link Object2LongOpenHashMap}; the
 * stored key is the {@code copy()} snapshot the probe's next {@code set}
 * cannot move, exactly as before.
 */
class Lane1PipelineProbeContractTest {

    @Test
    void tableIsPrimitiveValued() throws Exception {
        Field field = Lane1TerrainFrontend.class.getDeclaredField("pipelines");
        assertEquals(Object2LongOpenHashMap.class, field.getType(),
                "pipelines answers a primitive long, no boxed Long per pass");
    }

    @Test
    void probeHitsOnlyItsExactSnapshot() {
        Object2LongOpenHashMap<Lane1TerrainFrontend.PipelineKey> table =
                new Object2LongOpenHashMap<>();
        Lane1TerrainFrontend.PipelineKey probe =
                new Lane1TerrainFrontend.PipelineKey(0, 0, 0, false, false, false);

        probe.set(44, 126, 1, false, false, false);
        assertEquals(0L, table.getLong(probe), "absent answers 0");
        assertFalse(table.containsKey(probe));

        table.put(probe.copy(), 0x1234L);
        probe.set(44, 126, 1, false, false, false);
        assertEquals(0x1234L, table.getLong(probe),
                "the same colour/depth/kind/general/reversed/noDynLight hits through the reused probe");
        probe.set(43, 126, 1, false, false, false);
        assertEquals(0L, table.getLong(probe), "colour format separates");
        probe.set(44, 125, 1, false, false, false);
        assertEquals(0L, table.getLong(probe), "depth format separates");
        probe.set(44, 126, 2, false, false, false);
        assertEquals(0L, table.getLong(probe), "pass kind separates");
        probe.set(44, 126, 1, true, false, false);
        assertEquals(0L, table.getLong(probe), "general separates");
        probe.set(44, 126, 1, false, true, false);
        assertEquals(0L, table.getLong(probe), "reversed depth separates");
        probe.set(44, 126, 1, false, false, true);
        assertEquals(0L, table.getLong(probe), "no-dynamic-light separates");
        probe.set(44, 126, 1, false, false, false);
        assertEquals(0x1234L, table.getLong(probe),
                "re-setting the probe never moved the stored snapshot");
    }

    @Test
    void cachedZeroStaysDistinguishableFromAbsent() {
        // 0 is VK_NULL_HANDLE as well as the absent answer; the lookup's
        // containsKey second probe on a 0 answer is what keeps a cached 0
        // cached, exactly as the boxed null check kept it.
        Object2LongOpenHashMap<Lane1TerrainFrontend.PipelineKey> table =
                new Object2LongOpenHashMap<>();
        Lane1TerrainFrontend.PipelineKey probe =
                new Lane1TerrainFrontend.PipelineKey(44, 126, 1, false, false, false);
        table.put(probe.copy(), 0L);
        assertEquals(0L, table.getLong(probe));
        assertTrue(table.containsKey(probe), "a cached 0 is present, not absent");
        probe.set(44, 126, 1, true, false, false);
        assertFalse(table.containsKey(probe));
    }

    @Test
    void probeEqualityIsFieldForField() {
        Lane1TerrainFrontend.PipelineKey base =
                new Lane1TerrainFrontend.PipelineKey(44, 126, 1, false, true, false);
        Lane1TerrainFrontend.PipelineKey probe =
                new Lane1TerrainFrontend.PipelineKey(0, 0, 0, false, false, false);
        probe.set(44, 126, 1, false, true, false);
        assertEquals(base, probe);
        assertEquals(base.hashCode(), probe.hashCode());
        assertEquals(base, base.copy());
        assertNotEquals(base,
                new Lane1TerrainFrontend.PipelineKey(44, 126, 1, false, false, false));
        assertNotEquals(base, null);
    }
}
