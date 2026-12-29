package org.soutalab.facet.vulkan.terrain.lane4;

import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Perf seat 102 (#1822): Lane 4's vanilla and pack pipeline tables are probed
 * per LOD pass per frame. They were boxed {@code HashMap<Key, Long>} tables
 * whose lookup allocated a fresh record key and unboxed the retained
 * {@code Long} on every pass. Now one reusable probe key per table answers
 * the hit path against a primitive {@link Object2LongOpenHashMap}; the stored
 * key is a snapshot the probe's next {@code set} cannot move.
 */
class Lane4PipelineProbeContractTest {

    @Test
    void tablesArePrimitiveValued() throws Exception {
        for (String name : new String[] {"vanillaPipelines", "packPipelines"}) {
            Field field = Lane4LodFrontend.class.getDeclaredField(name);
            assertEquals(Object2LongOpenHashMap.class, field.getType(),
                    name + " answers a primitive long, no boxed Long per pass");
        }
    }

    @Test
    void vanillaProbeHitsOnlyItsExactSnapshot() {
        Object2LongOpenHashMap<Lane4LodFrontend.VanillaPipelineKey> table =
                new Object2LongOpenHashMap<>();
        Lane4LodFrontend.VanillaPipelineKey probe = new Lane4LodFrontend.VanillaPipelineKey();

        probe.set(44, 126, false, true);
        assertEquals(0L, table.getLong(probe), "absent answers 0");
        assertFalse(table.containsKey(probe));

        table.put(probe.snapshot(), 0x1234L);
        assertEquals(0x1234L, table.getLong(probe.set(44, 126, false, true)),
                "the same colour/depth/blend/convention hits through the reused probe");
        assertEquals(0L, table.getLong(probe.set(43, 126, false, true)), "colour format separates");
        assertEquals(0L, table.getLong(probe.set(44, 125, false, true)), "depth format separates");
        assertEquals(0L, table.getLong(probe.set(44, 126, true, true)), "blend separates");
        assertEquals(0L, table.getLong(probe.set(44, 126, false, false)), "depth convention separates");
        assertEquals(0x1234L, table.getLong(probe.set(44, 126, false, true)),
                "re-setting the probe never moved the stored snapshot");
    }

    @Test
    void packProbeHitsOnlyItsExactSnapshot() {
        Object2LongOpenHashMap<Lane4LodFrontend.PackPipelineKey> table =
                new Object2LongOpenHashMap<>();
        Lane4LodFrontend.PackPipelineKey probe = new Lane4LodFrontend.PackPipelineKey();

        probe.set(44, true);
        assertEquals(0L, table.getLong(probe), "absent answers 0");
        table.put(probe.snapshot(), 0x5678L);
        assertEquals(0x5678L, table.getLong(probe.set(44, true)));
        assertEquals(0L, table.getLong(probe.set(44, false)), "blend separates");
        assertEquals(0L, table.getLong(probe.set(43, true)), "colour format separates");
        assertEquals(0x5678L, table.getLong(probe.set(44, true)),
                "re-setting the probe never moved the stored snapshot");
    }

    @Test
    void cachedZeroStaysDistinguishableFromAbsent() {
        // 0 is VK_NULL_HANDLE as well as the absent answer; the lookup's
        // containsKey second probe is what keeps a cached 0 cached, exactly
        // as the boxed computeIfAbsent kept it.
        Object2LongOpenHashMap<Lane4LodFrontend.PackPipelineKey> table =
                new Object2LongOpenHashMap<>();
        Lane4LodFrontend.PackPipelineKey probe = new Lane4LodFrontend.PackPipelineKey().set(44, false);
        table.put(probe.snapshot(), 0L);
        assertEquals(0L, table.getLong(probe));
        assertTrue(table.containsKey(probe), "a cached 0 is present, not absent");
        assertFalse(table.containsKey(probe.set(44, true)));
    }

    @Test
    void probeEqualityIsFieldForField() {
        Lane4LodFrontend.VanillaPipelineKey base =
                new Lane4LodFrontend.VanillaPipelineKey(44, 126, false, true);
        assertEquals(base, new Lane4LodFrontend.VanillaPipelineKey().set(44, 126, false, true));
        assertEquals(base.hashCode(),
                new Lane4LodFrontend.VanillaPipelineKey().set(44, 126, false, true).hashCode());
        assertNotEquals(base, new Lane4LodFrontend.VanillaPipelineKey(44, 126, false, false));
        assertNotEquals(base, new Lane4LodFrontend.PackPipelineKey(44, false),
                "the two tables' keys never compare equal across kinds");
        assertNotEquals(base, null);
    }
}
