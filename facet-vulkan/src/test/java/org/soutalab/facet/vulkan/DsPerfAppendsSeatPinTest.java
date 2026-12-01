package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DS-perf appends P-9 / P-14 seat pins: the two seats whose behavior cannot be
 * exercised without a live device (the frame-prepare scratch hoist and the batch
 * binding maps) are pinned in their implemented form, so a future edit that
 * restores the per-frame allocation or the boxed map fails here instead of
 * silently reintroducing the cost.
 */
class DsPerfAppendsSeatPinTest {

    @Test
    void prepareFrameScratchIsHoistedToFields() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java"));
        assertTrue(source.contains("private final float[] prepareGathered"),
                "the gathered-lights array is a hoisted field");
        assertTrue(source.contains("float[] gathered = this.prepareGathered;"),
                "the prepare entry reuses the hoisted array");
        assertTrue(source.contains("this.prepareLights"),
                "the prepare entry reuses the hoisted light list");
        assertFalse(source.contains("float[] gathered = new float[4 * DynamicLightService.MAX_LIGHTS];"),
                "no per-frame gathered array allocation remains");
    }

    @Test
    void batchBindingMapsArePrimitiveKeyed() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2BatchEmitter.java"));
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
