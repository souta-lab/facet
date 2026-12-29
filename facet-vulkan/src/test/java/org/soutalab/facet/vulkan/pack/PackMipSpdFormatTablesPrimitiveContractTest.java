package org.soutalab.facet.vulkan.pack;

import it.unimi.dsi.fastutil.ints.Int2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK13;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Perf seat 71 under #1822: {@code recordPass} reads the pipeline and
 * linear-filter tables on every SPD pass of every dirty mipmapped target, so
 * both tables are primitive fastutil maps keyed by the VkFormat instead of
 * boxed {@code HashMap}s. The answers must stay exact: an unrecorded format
 * is distinguishable from every recorded one, including a recorded
 * {@code VK_NULL_HANDLE} pipeline and a probed {@code false} linear filter.
 */
class PackMipSpdFormatTablesPrimitiveContractTest {

    private static Object table(PackMipSpd spd, String name) throws Exception {
        Field field = PackMipSpd.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(spd);
    }

    @Test
    void pipelineTableIsPrimitiveAndAbsentIsNotAHandle() throws Exception {
        // The constructor only stores the context; no device is touched here.
        PackMipSpd spd = new PackMipSpd(null);
        Object raw = table(spd, "pipelinesByFormat");
        assertTrue(raw instanceof Int2LongOpenHashMap,
                "pipelinesByFormat must be a primitive Int2Long table, was " + raw.getClass());
        Int2LongOpenHashMap pipelines = (Int2LongOpenHashMap) raw;
        int format = VK13.VK_FORMAT_R16G16B16A16_SFLOAT;
        assertEquals(-1L, pipelines.get(format), "unrecorded format answers the absent sentinel");
        pipelines.put(format, 0L);
        assertEquals(0L, pipelines.get(format),
                "a recorded VK_NULL_HANDLE still answers 0, not the absent sentinel");
        pipelines.put(format, 0x1234_5678L);
        assertEquals(0x1234_5678L, pipelines.get(format), "recorded handle answers whole");
        assertEquals(-1L, pipelines.get(VK13.VK_FORMAT_R8G8B8A8_UNORM),
                "a neighbouring unrecorded format stays absent");
    }

    @Test
    void linearFilterTableIsPrimitiveAndProbedFalseIsNotAbsent() throws Exception {
        PackMipSpd spd = new PackMipSpd(null);
        Object raw = table(spd, "linearFilterByFormat");
        assertTrue(raw instanceof Int2BooleanOpenHashMap,
                "linearFilterByFormat must be a primitive Int2Boolean table, was " + raw.getClass());
        Int2BooleanOpenHashMap linear = (Int2BooleanOpenHashMap) raw;
        int format = VK13.VK_FORMAT_R32G32B32A32_SFLOAT;
        assertFalse(linear.containsKey(format), "unprobed format is absent");
        linear.put(format, false);
        assertTrue(linear.containsKey(format), "a probed false is recorded, not absent");
        assertFalse(linear.get(format), "probed false answers false");
        linear.put(format, true);
        assertTrue(linear.get(format), "probed true answers true");
        assertFalse(linear.containsKey(VK13.VK_FORMAT_R8_UNORM),
                "a neighbouring unprobed format stays absent");
    }
}
