package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.terrain.lane1.LightGridBuilder;

/**
 * Contract for the deferred Lane 1 op pools (#1822 next78): the production
 * helpers {@code facet$takePooledLane1Op}, {@code facet$takePooledLane1PassOp},
 * {@code facet$copyMatrix16Into} and {@code facet$fillPreparedLights} are
 * executed directly. Ops pooled under one packet slot are distinct from the
 * ops of another slot (packets for different slots can be in flight at once),
 * the same slot re-takes the same op, out-of-range slots and ordinals fall
 * back to fresh ops, the matrix copy reproduces {@code Arrays.copyOf}
 * semantics into the pooled array, and the lights refill writes this frame's
 * dynamic and coloured lights through pooled PointLights with no stale tail.
 * A marked source pin additionally covers the capture wiring, because the
 * shape of that wiring (pool take + full refill before addOp) is itself the
 * contract the slot-ownership proof rests on.
 */
class DeferredLane1OpPoolContractTest {

    @Test
    void prepOpsArePooledPerSlotAndDistinctAcrossSlots() {
        FullFrameRenderThread.Op[] pool = new FullFrameRenderThread.Op[4];
        FullFrameRenderThread.Op first = VulkanBackendAdapter.facet$takePooledLane1Op(
                pool, 1, FullFrameRenderThread.OP_LANE1_PREPARE_AND_CULL);
        FullFrameRenderThread.Op otherSlot = VulkanBackendAdapter.facet$takePooledLane1Op(
                pool, 2, FullFrameRenderThread.OP_LANE1_PREPARE_AND_CULL);
        assertNotSame(first, otherSlot);
        assertEquals(FullFrameRenderThread.OP_LANE1_PREPARE_AND_CULL, first.kind);
        assertSame(first, VulkanBackendAdapter.facet$takePooledLane1Op(
                pool, 1, FullFrameRenderThread.OP_LANE1_PREPARE_AND_CULL));
        // Out-of-range slots allocate and pool nothing.
        assertNotSame(VulkanBackendAdapter.facet$takePooledLane1Op(
                        pool, -1, FullFrameRenderThread.OP_LANE1_PREPARE_AND_CULL),
                VulkanBackendAdapter.facet$takePooledLane1Op(
                        pool, -1, FullFrameRenderThread.OP_LANE1_PREPARE_AND_CULL));
        assertNotSame(VulkanBackendAdapter.facet$takePooledLane1Op(
                        pool, 4, FullFrameRenderThread.OP_LANE1_PREPARE_AND_CULL),
                VulkanBackendAdapter.facet$takePooledLane1Op(
                        pool, 4, FullFrameRenderThread.OP_LANE1_PREPARE_AND_CULL));
    }

    @Test
    void passOpsArePooledPerSlotAndOrdinal() {
        FullFrameRenderThread.Op[][] pool = new FullFrameRenderThread.Op[4][3];
        FullFrameRenderThread.Op a = VulkanBackendAdapter.facet$takePooledLane1PassOp(pool, 0, 1);
        FullFrameRenderThread.Op b = VulkanBackendAdapter.facet$takePooledLane1PassOp(pool, 0, 2);
        FullFrameRenderThread.Op c = VulkanBackendAdapter.facet$takePooledLane1PassOp(pool, 1, 1);
        assertNotSame(a, b);
        assertNotSame(a, c);
        assertEquals(FullFrameRenderThread.OP_LANE1_PASS, a.kind);
        assertSame(a, VulkanBackendAdapter.facet$takePooledLane1PassOp(pool, 0, 1));
        assertNotSame(VulkanBackendAdapter.facet$takePooledLane1PassOp(pool, 0, 3),
                VulkanBackendAdapter.facet$takePooledLane1PassOp(pool, 0, 3));
        assertNotSame(VulkanBackendAdapter.facet$takePooledLane1PassOp(pool, -1, 0),
                VulkanBackendAdapter.facet$takePooledLane1PassOp(pool, -1, 0));
    }

    @Test
    void matrixCopyReproducesCopyOfSemanticsIntoThePooledArray() {
        float[] src = new float[16];
        for (int i = 0; i < 16; i++) {
            src[i] = i + 0.5f;
        }
        float[] dst = VulkanBackendAdapter.facet$copyMatrix16Into(null, src);
        assertEquals(16, dst.length);
        for (int i = 0; i < 16; i++) {
            assertEquals(src[i], dst[i]);
        }
        float[] shortSrc = {1f, 2f, 3f};
        float[] reused = VulkanBackendAdapter.facet$copyMatrix16Into(dst, shortSrc);
        assertSame(dst, reused);
        assertEquals(1f, reused[0]);
        assertEquals(3f, reused[2]);
        assertEquals(0f, reused[3]);
        assertEquals(0f, reused[15]);
        float[] longSrc = new float[20];
        longSrc[19] = 99f;
        longSrc[15] = 7f;
        VulkanBackendAdapter.facet$copyMatrix16Into(dst, longSrc);
        assertEquals(7f, dst[15]);
    }

    @Test
    void lightsRefillWritesBothSourcesAndDropsTheStaleTail() {
        List<LightGridBuilder.PointLight> lights = new ArrayList<>();
        float[] gathered = {
                1f, 2f, 3f, 15f,   // kept: level 15 -> strength 1
                4f, 5f, 6f, 0f,    // dropped: level 0
                7f, 8f, 9f, 7.5f,  // kept: strength 0.5 -> intensity 0.25
        };
        float[] colored = {
                10f, 11f, 12f, 3f, 0.1f, 0.2f, 0.3f, 0.4f,  // kept
                13f, 14f, 15f, 0f, 0.5f, 0.6f, 0.7f, 0.8f,  // dropped: radius 0
        };
        VulkanBackendAdapter.facet$fillPreparedLights(lights, gathered, 3, 100.0, 200.0, 300.0,
                colored, 2);
        assertEquals(3, lights.size());
        LightGridBuilder.PointLight dyn0 = lights.get(0);
        assertEquals(101.0, dyn0.x());
        assertEquals(202.0, dyn0.y());
        assertEquals(303.0, dyn0.z());
        // The reach is the light level itself, and the negative red tells the shader to raise the
        // block light like a placed torch instead of adding a colour.
        assertEquals(15f, dyn0.radius());
        assertEquals(-1f, dyn0.red());
        assertEquals(0f, dyn0.green());
        assertEquals(0f, dyn0.blue());
        assertEquals(1f, dyn0.intensity());
        LightGridBuilder.PointLight dyn1 = lights.get(1);
        assertEquals(107.0, dyn1.x());
        assertEquals(7.5f, dyn1.radius());
        assertEquals(-1f, dyn1.red());
        assertEquals(0.25f, dyn1.intensity());
        LightGridBuilder.PointLight col = lights.get(2);
        assertEquals(10.0, col.x());
        assertEquals(3f, col.radius());
        assertEquals(0.2f, col.green());

        // A smaller next frame re-arms the same instances and drops the tail.
        VulkanBackendAdapter.facet$fillPreparedLights(lights, gathered, 1, 0.0, 0.0, 0.0,
                null, 0);
        assertEquals(1, lights.size());
        assertSame(dyn0, lights.get(0));
        assertEquals(1.0, lights.get(0).x());
        // An empty frame leaves an empty list, not the previous frame's lights.
        VulkanBackendAdapter.facet$fillPreparedLights(lights, null, 0, 0.0, 0.0, 0.0, null, 0);
        assertTrue(lights.isEmpty());
    }

    private static String readAdapterSource() throws Exception {
        Path direct = Path.of("src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java");
        if (Files.exists(direct)) {
            return Files.readString(direct).replace("\r\n", "\n");
        }
        return Files.readString(Path.of("facet-vulkan").resolve(direct)).replace("\r\n", "\n");
    }

    @Test
    void captureSeatTakesPooledOpsAndRefillsBeforeAddOp() throws Exception {
        String source = readAdapterSource();
        assertTrue(source.contains("facet$takePooledLane1Op(\n                    this.lane1PrepOpPool, packetSlot"),
                "prep op must come from the per-slot pool");
        assertTrue(source.contains("facet$copyMatrix16Into(prepOp.projection, projection)"),
                "projection must be copied into the pooled op's array");
        assertTrue(source.contains("facet$fillPreparedLights(prepOp.lights,"),
                "lights must be refilled through the pooled fill");
        assertTrue(source.contains("facet$takePooledLane1PassOp(\n                this.lane1PassOpPool,"),
                "pass op must come from the per-slot/ordinal pool");
    }

    /** A frame recorded on the calling thread and one captured for the render thread carry the same lights. */
    @Test
    void bothPrepareSeatsFillTheirLightsThroughTheSameMethod() throws Exception {
        String source = readAdapterSource();
        String direct = source.substring(source.indexOf("    void facet$lane1PrepareFrame("));
        direct = direct.substring(0, direct.indexOf("frontend.prepareFrame("));
        assertTrue(direct.contains("facet$fillPreparedLights(lights,"),
                "the calling thread's prepare must use the shared fill");
        assertFalse(direct.contains("appendPrepareLight("),
                "the calling thread's prepare must not build light records of its own");
    }
}
