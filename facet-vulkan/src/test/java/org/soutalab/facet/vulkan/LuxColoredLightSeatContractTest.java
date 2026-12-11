package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.terrain.lane1.LightGridBuilder;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Colored Lux integration seat contracts (q-facet-v041-0062): the
 * FacetBackend contract carries the coloured-light seat as a default
 * method, the adapter keeps an owned copy of what is published, and the
 * records merge into the Lane 1 frame preparation's light list (the grid
 * seat Facet's own dynamic lights feed) as PointLights mapped from record
 * offsets 0..7 - world position, radius, colour, intensity.
 * <p>
 * Execution form: the default seat, the adapter's copy/clamp/clear
 * behaviour and the PointLight append the merge uses are driven directly.
 * The merge seat inside frame preparation itself needs a live frame/device
 * and Lux installed and is structural, documented here per AGENTS.md.
 */
class LuxColoredLightSeatContractTest {

    @Test
    void backendDeclaresTheColoredLightSeatAsADefault() {
        FacetBackend backend = new FacetBackend() {
            @Override public String getName() { return "test"; }
            @Override public void updateTimings() { }
            @Override public String getTransferQueueDebugString() { return ""; }
            @Override public void delete() { }
        };
        // The default backend keeps no seat and ignores publishes,
        // including a null / zero-count clear.
        backend.facet$setColoredLightSources(new float[8], 1);
        backend.facet$setColoredLightSources(null, 0);
    }

    @Test
    void adapterCopiesPublishesAndClampsThem() throws Exception {
        VulkanBackendAdapter adapter = TestInstances.allocate(VulkanBackendAdapter.class);
        setField(adapter, "coloredLightSources", new float[0]);

        float[] packed = {
                1.0f, 2.0f, 3.0f, 9.0f, 0.25f, 0.5f, 0.75f, 1.5f,
                4.0f, 5.0f, 6.0f, 7.0f, 1.0f, 0.0f, 0.0f, 2.0f};
        adapter.facet$setColoredLightSources(packed, 2);
        assertEquals(2, getField(adapter, "coloredLightCount"));
        assertArrayEquals(packed, (float[]) getField(adapter, "coloredLightSources"));

        // The adapter keeps an owned copy, never the caller's array:
        // the caller reusing its array next frame cannot rewrite the seat.
        packed[0] = 99.0f;
        assertEquals(1.0f, ((float[]) getField(adapter, "coloredLightSources"))[0]);

        // An over-large count clamps to the records actually supplied.
        adapter.facet$setColoredLightSources(new float[8], 5);
        assertEquals(1, getField(adapter, "coloredLightCount"));

        // A zero count clears the seat, so a supplier that stops
        // publishing takes its lights with it.
        adapter.facet$setColoredLightSources(packed, 0);
        assertEquals(0, getField(adapter, "coloredLightCount"));
        adapter.facet$setColoredLightSources(null, 3);
        assertEquals(0, getField(adapter, "coloredLightCount"));
    }

    @Test
    void mergeMapsRecordOffsetsToTheGridPointLight() throws Exception {
        // One published record, merged the way frame preparation merges it:
        // offsets 0..2 world position, 3 radius, 4..7 colour and intensity.
        float[] colored = {10.0f, 64.0f, -5.0f, 12.0f, 0.2f, 0.4f, 0.6f, 1.25f};
        List<LightGridBuilder.PointLight> lights = new ArrayList<>();
        Method append = VulkanBackendAdapter.class.getDeclaredMethod("appendPrepareLight",
                List.class, int.class, double.class, double.class, double.class,
                float.class, float.class, float.class, float.class, float.class);
        append.setAccessible(true);
        int slot = (Integer) append.invoke(null, lights, 0,
                (double) colored[0], (double) colored[1], (double) colored[2], colored[3],
                colored[4], colored[5], colored[6], colored[7]);

        assertEquals(1, slot);
        assertEquals(1, lights.size(), "the merge builds grid PointLights");
        LightGridBuilder.PointLight light = lights.get(0);
        assertEquals(10.0, light.x());
        assertEquals(64.0, light.y());
        assertEquals(-5.0, light.z());
        assertEquals(12.0f, light.radius());
        assertEquals(0.2f, light.red());
        assertEquals(0.4f, light.green());
        assertEquals(0.6f, light.blue());
        assertEquals(1.25f, light.intensity());
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object getField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }
}
