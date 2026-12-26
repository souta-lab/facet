package org.soutalab.facet.vulkan;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DS-perf appends P-9 / P-14 seats: the frame-prepare scratch is hoisted to
 * fields (no per-frame allocation) and the batch binding maps are
 * primitive-keyed (no boxed lookup), so a future edit that restores the
 * per-frame allocation or the boxed map fails here instead of silently
 * reintroducing the cost.
 *
 * <p>Execution conversion (issue #451): the hoisted fields' declared types and
 * finality are asserted reflectively and the primitive-keyed map seat is
 * executed directly. The frame-prepare and batch-capture entries themselves
 * need a live device, so which scratch they read stays a documented
 * structural pin.
 */
class DsPerfAppendsSeatPinTest {

    @Test
    void prepareScratchFieldsAreFinalAndPrimitive() throws Exception {
        Field gathered = VulkanBackendAdapter.class.getDeclaredField("prepareGathered");
        assertEquals(float[].class, gathered.getType(),
                "the gathered-lights scratch is a primitive float array");
        assertTrue(Modifier.isFinal(gathered.getModifiers()),
                "the gathered-lights array is allocated once, as a final field");
        Field lights = VulkanBackendAdapter.class.getDeclaredField("prepareLights");
        assertEquals(ArrayList.class, lights.getType(),
                "the prepare light list is a hoisted field");
        assertTrue(Modifier.isFinal(lights.getModifiers()),
                "the prepare light list is allocated once, as a final field");
        assertEquals(64, DynamicLightService.MAX_LIGHTS,
                "the gathered array is sized 4 floats per light for every light");
    }

    @Test
    void batchBindingMapFieldsArePrimitiveKeyed() throws Exception {
        for (String name : new String[] {"batchTwinBindings", "batchTextureBindings"}) {
            Field field = Lane2ImmediateRecorder.class.getDeclaredField(name);
            assertEquals(Int2ObjectOpenHashMap.class, field.getType(),
                    name + " is keyed by primitive int, never boxed Integer");
            assertTrue(Modifier.isFinal(field.getModifiers()),
                    name + " is allocated once, as a final field");
        }
    }

    @Test
    void primitiveKeyedMapSeatRoundTripsByIntKey() {
        Int2ObjectOpenHashMap<String> bindings = new Int2ObjectOpenHashMap<>();
        String twin = "twin";
        bindings.put(7, twin);
        bindings.put(0, "zero");
        assertSame(twin, bindings.get(7));
        assertEquals("zero", bindings.get(0), "key 0 is a real binding, not an absence");
        assertNull(bindings.get(8), "an unbound key reads as absent");
        assertTrue(bindings.containsKey(7));
        bindings.clear();
        assertNull(bindings.get(7), "clearing the segment drops every binding");
    }

    @Test
    void prepareFrameScratchIsHoistedToFields() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java"));
        assertTrue(source.contains("private final float[] prepareGathered"),
                "the gathered-lights array is a hoisted field");
        assertTrue(source.contains("service.gatherLights(this.prepareGathered, cameraX, cameraY, cameraZ)"),
                "the prepare entry reuses the hoisted array");
        assertTrue(source.contains("this.prepareLights"),
                "the prepare entry reuses the hoisted light list");
        assertFalse(source.contains("float[] gathered = new float[4 * DynamicLightService.MAX_LIGHTS];"),
                "no per-frame gathered array allocation remains");
    }

    @Test
    void batchBindingMapsArePrimitiveKeyed() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java"));
        assertTrue(source.contains("Int2ObjectOpenHashMap<BatchTwinBinding> batchTwinBindings"),
                "the twin binding map is int-keyed");
        assertTrue(source.contains("Int2ObjectOpenHashMap<BatchTextureBinding> batchTextureBindings"),
                "the texture binding map is int-keyed");
        assertFalse(source.contains("batchTwinBindings.get(Integer.valueOf"),
                "no boxed lookup remains on the twin binding map");
        assertFalse(source.contains("batchTextureBindings.get(Integer.valueOf"),
                "no boxed lookup remains on the texture binding map");
        assertFalse(source.contains("batchTwinBindings.put(Integer.valueOf"),
                "no boxed insertion remains on the twin binding map");
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }
}
