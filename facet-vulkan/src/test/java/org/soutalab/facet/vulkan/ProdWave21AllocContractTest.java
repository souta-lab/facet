/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.terrain.lane1.LightGridBuilder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Equivalence contracts for the prodwave21 allocation levers (q-facet-v040-0780,
 * DS-PRODWAVE19-OUT candidates 5/6/7): the pooled PointLight carrier keeps the
 * record's value semantics, the lane-1 frontend routes its per-frame segments
 * through the cached mapped() helper, and the backend adapter caches the
 * per-pass ActiveRenderTargets record keyed on its six defining values.
 *
 * <p>Structural seat: the mapped()-cache routing and adapter cache-key pins
 * below read source text because both seats need a live Vulkan device /
 * mapped buffers to execute; that shape is the contract there. The segment
 * sizes and pooled-light semantics those pins rely on are executed directly.
 */
class ProdWave21AllocContractTest {

    @Test
    void pointLightSetRewritesAllFieldsAndKeepsValueEquality() {
        LightGridBuilder.PointLight light =
                new LightGridBuilder.PointLight(1, 2, 3, 4f, 0.1f, 0.2f, 0.3f, 0.4f);
        light.set(8, 64, 8, 12f, 1f, 0.5f, 0.25f, 2f);
        assertEquals(8.0, light.x());
        assertEquals(64.0, light.y());
        assertEquals(8.0, light.z());
        assertEquals(12f, light.radius());
        assertEquals(1f, light.red());
        assertEquals(0.5f, light.green());
        assertEquals(0.25f, light.blue());
        assertEquals(2f, light.intensity());
        LightGridBuilder.PointLight same =
                new LightGridBuilder.PointLight(8, 64, 8, 12f, 1f, 0.5f, 0.25f, 2f);
        assertEquals(same, light);
        assertEquals(same.hashCode(), light.hashCode());
    }

    @Test
    void segmentSizesMatchTheMappedCacheContract() {
        assertEquals(2048, LightGridBuilder.UBO_BYTES);
        assertEquals(16384, LightGridBuilder.CLUSTER_MASK_BYTES);
        assertTrue(LightGridBuilder.UBO_BYTES > 0 && LightGridBuilder.CLUSTER_MASK_BYTES > 0);
    }

    @Test
    void pooledLightReuseAcrossFramesKeepsNoStaleFields() {
        java.util.List<LightGridBuilder.PointLight> lights = new java.util.ArrayList<>();
        lights.add(new LightGridBuilder.PointLight(1, 2, 3, 4f, 1f, 0f, 0f, 1f));
        lights.add(new LightGridBuilder.PointLight(5, 6, 7, 8f, 0f, 1f, 0f, 1f));
        // Next frame: one light, rewritten in place, list truncated.
        lights.get(0).set(10, 20, 30, 6f, 0f, 0f, 1f, 3f);
        while (lights.size() > 1) {
            lights.remove(lights.size() - 1);
        }
        assertEquals(1, lights.size());
        assertEquals(new LightGridBuilder.PointLight(10, 20, 30, 6f, 0f, 0f, 1f, 3f), lights.get(0));
    }

    @Test
    void frontendRoutesPerFrameSegmentsThroughMappedCache() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java"));
        assertTrue(source.contains("mapped(lightBuffers[slot], LightGridBuilder.UBO_BYTES)"),
                "light segment goes through the cached mapped() helper");
        assertTrue(source.contains("mapped(maskBuffers[slot], LightGridBuilder.CLUSTER_MASK_BYTES)"),
                "mask segment goes through the cached mapped() helper");
        assertTrue(source.contains("mapped(fogBuffers[kind], FOG_BYTES)"),
                "fog segments go through the cached mapped() helper");
    }

    @Test
    void adapterCachesRenderTargetsAndPoolsLights() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java"));
        assertTrue(source.contains("this.cachedColorView != colorView"),
                "the render-target cache is keyed on the color view");
        assertTrue(source.contains("lights.get(slot).set(x, y, z, radius, red, green, blue, intensity)"),
                "pooled lights are rewritten in place");
        assertTrue(source.contains("while (lights.size() > slot)"),
                "the pooled list is truncated to the frame's light count");
    }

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
