package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The sibling families' half of the draw-side eviction guard, pinned as a source contract beside
 * {@link EvictedDescriptorRebuildTest} for the same reason: the failure needs a device-bound allocation
 * sequence to reproduce at runtime.
 * <p>
 * The item, block and particle pipelines keep the textured family's cache shape - a bounded
 * {@code setsByTextureView} map, eldest eviction on a miss, retirement into the completion-gated free that
 * counts recorded uses only - but the landed guard asked the question only of
 * {@code VulkanImmediateTextureRecordsPipeline}, so a queued sibling group whose set was evicted with its texture
 * key unchanged still bound the freed set. These assertions pin the repair's pieces: each sibling pipeline
 * answers the still-cached query from its own cache map, the draw loop admits the sibling case to the same
 * {@code evicted} term (with the pair key those caches are keyed by, recomputed from the wrappers current
 * at the draw), and the rebuild branch can actually rebuild a block or particle group instead of falling
 * through to the refusal it used for every non-texture family.
 * <p>
 * The draw-loop/rebuild pins below are structural (the failure needs a
 * device-bound allocation sequence, so seat wiring is a code-shape contract
 * per AGENTS.md); each sibling's still-cached query itself is executed
 * directly against its own cache map in this class.
 */
class SiblingEvictedDescriptorRebuildTest {

    private static String source(String file) throws IOException {
        return Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/" + file));
    }

    private static String backendSource() throws IOException {
        return source("Lane2ImmediateRecorder.java");
    }

    @Test
    void eachSiblingPipelineAnswersStillCachedFromItsOwnCacheMap() throws IOException {
        String[] pipelines = {
                "VulkanImmediateItemRecordsPipeline.java",
                "VulkanImmediateBlockRecordsPipeline.java",
                "VulkanImmediateParticleRecordsPipeline.java",
        };
        for (String pipeline : pipelines) {
            String source = source(pipeline);
            int method = source.indexOf("public boolean facet$setStillCached(long set, long key)");
            assertTrue(method >= 0, pipeline + " exposes the still-cached query");
            int body = source.indexOf("return set != 0L && this.setsByTextureView.get(key) == set;", method);
            assertTrue(body > method,
                    pipeline + " answers the query by comparing the set against its own cache map's entry");
        }
    }

    @Test
    void drawLoopAdmitsTheSiblingCaseToTheSameEvictedTerm() throws IOException {
        String source = backendSource();
        int evicted = source.indexOf("boolean evicted = !forced && currentTexture != null");
        assertTrue(evicted >= 0, "the draw loop computes the eviction case");
        // R-383: the evicted term is the shared query alone - the textured family is asked inside
        // it now (under its own keying), not by a separate inline term beside it.
        int siblingQuery = source.indexOf("facet$siblingSetEvicted(prepared, currentTexture)", evicted);
        assertTrue(siblingQuery > evicted,
                "the sibling families' case is admitted to the same evicted term");
        int branch = source.indexOf(
                "if (currentTexture != null && (forced || evicted || currentTexture.key() != prepared.textureKey))",
                siblingQuery);
        assertTrue(branch > siblingQuery, "the eviction case reaches the rebuild branch beside the moved-key case");
    }

    @Test
    void siblingQueryUsesEachFamilysCacheKey() throws IOException {
        String source = backendSource();
        int helper = source.indexOf(
                "boolean facet$siblingSetEvicted(PreparedImmediate prepared, VulkanGlTexture currentTexture)");
        assertTrue(helper >= 0, "the sibling eviction query exists");
        int pairKey = source.indexOf("(currentTexture.key() * 31L) + lightmapKey", helper);
        assertTrue(pairKey > helper,
                "the pair key the sibling caches are keyed by is recomputed from the current wrappers");
        int item = source.indexOf("itemPipeline.facet$setStillCached(prepared.descriptor, cacheKey)", helper);
        assertTrue(item > helper, "the item family is asked with its variant's key (pair when lit, plain when not)");
        int block = source.indexOf("blockPipeline.facet$setStillCached(prepared.descriptor,", helper);
        assertTrue(block > helper, "the block family is asked with its pair key");
        int particle = source.indexOf("particlePipeline.facet$setStillCached(prepared.descriptor,", helper);
        assertTrue(particle > helper, "the particle family is asked with its pair key");
    }

    @Test
    void rebuildBranchCanRebuildBlockAndParticleGroups() throws IOException {
        String source = backendSource();
        int dispatch = source.indexOf("} else if (prepared.pipeline instanceof VulkanImmediateItemRecordsPipeline itemPipeline) {");
        assertTrue(dispatch >= 0, "the rebuild dispatch is present");
        int block = source.indexOf("blockPipeline.descriptorSetFor(currentTexture, this.lightmapTexture)", dispatch);
        assertTrue(block > dispatch, "a block group is rebuilt with its texture and the light map");
        int particle = source.indexOf("particlePipeline.descriptorSetFor(currentTexture, this.lightmapTexture)", dispatch);
        assertTrue(particle > dispatch, "a particle group is rebuilt with its texture and the light map");
    }

    /** Executed: each sibling answers still-cached from its own map, incl. eviction and zero. */
    @Test
    void stillCachedQueryExecutesAgainstEachSiblingsOwnMap() throws Exception {
        long textureKey = 0xABCDEFL;
        long lightmapKey = 0x1234L;
        long pairKey = (textureKey * 31L) + lightmapKey;
        long set = 0xFEEDL;
        Object[] pipelines = {
                TestInstances.allocate(VulkanImmediateItemRecordsPipeline.class),
                TestInstances.allocate(VulkanImmediateBlockRecordsPipeline.class),
                TestInstances.allocate(VulkanImmediateParticleRecordsPipeline.class),
        };
        for (Object pipeline : pipelines) {
            it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap cache =
                    new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();
            java.lang.reflect.Field field =
                    pipeline.getClass().getDeclaredField("setsByTextureView");
            field.setAccessible(true);
            field.set(pipeline, cache);
            java.lang.reflect.Method query = pipeline.getClass()
                    .getMethod("facet$setStillCached", long.class, long.class);
            // Empty cache: nothing is still cached, and the zero set never is.
            assertFalse((Boolean) query.invoke(pipeline, set, pairKey));
            assertFalse((Boolean) query.invoke(pipeline, 0L, pairKey));
            cache.put(pairKey, set);
            assertTrue((Boolean) query.invoke(pipeline, set, pairKey),
                    pipeline.getClass().getSimpleName() + " answers from its own map");
            // Wrong key (plain texture key instead of the pair key) and wrong set both miss.
            assertFalse((Boolean) query.invoke(pipeline, set, textureKey));
            assertFalse((Boolean) query.invoke(pipeline, set + 1, pairKey));
            assertFalse((Boolean) query.invoke(pipeline, 0L, pairKey));
            // Eviction: once the entry leaves the map the same set/key pair is evicted.
            cache.remove(pairKey);
            assertFalse((Boolean) query.invoke(pipeline, set, pairKey));
            // Replacement under the same key: the old set is evicted, the new one is cached.
            cache.put(pairKey, set + 7);
            assertFalse((Boolean) query.invoke(pipeline, set, pairKey));
            assertTrue((Boolean) query.invoke(pipeline, set + 7, pairKey));
        }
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
