package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.SamplerParams;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * The #1822 next69 contract for {@code VulkanDirectGlSink.samplerFor}'s key seat.
 * {@code samplerFor} runs once per sampler seat of every {@code resolveSamplers} call -
 * on every draw and compute dispatch carrying samplers - and it allocated a fresh
 * {@code SamplerKey} record on every call, only to look it up in the sampler cache and
 * (on a hit) discard it. The seat now resolves through a single-slot memo: the key is
 * refilled through {@code facet$reuseSamplerKey}, and a key that comes back identical
 * to the memo's returns the memoised sampler with no allocation and no map lookup.
 * <p>
 * The reuse is equivalence-only: {@code SamplerKey} is a record, so a kept key is
 * equal by value to a fresh one, and its only consumers are the memo comparison and
 * the cache lookup, both value-based. The cache never evicts (entries are destroyed
 * with the sink), so a memoised sampler stays valid for the sink's whole life. The
 * execution tests drive the production helper directly. One assertion set is a source
 * pin, and says so per AGENTS.md: that {@code samplerFor} itself routes through the
 * helper and the memo fast path is a wiring shape no device-free execution can
 * observe (the entry point needs a live device and bound textures), so the shape
 * itself is the contract there.
 */
class SamplerKeyMemoContractTest {

    private static final Path SOURCE_ROOT = locateSourceRoot();

    private static Path locateSourceRoot() {
        Path dir = Path.of("").toAbsolutePath();
        for (int i = 0; i < 8 && dir != null; i++) {
            Path candidate = dir.resolve("src/main/java");
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("src/main/java not found above the working directory");
    }

    private static String read(String relative) throws IOException {
        return Files.readString(SOURCE_ROOT.resolve(relative)).replace("\r\n", "\n");
    }

    private static final SamplerParams PARAMS = SamplerParams.DEFAULT;
    private static final SamplerParams OTHER_PARAMS =
            new SamplerParams(false, true, true, true, 0x2901, 0x2901, 0x2901);
    private static final int LOD = 3;

    @Test
    void emptyMemoAllocatesTheResolvedValues() {
        var made = VulkanDirectGlSink.facet$reuseSamplerKey(null, PARAMS, LOD, 0, true);
        var fresh = VulkanDirectGlSink.facet$reuseSamplerKey(null, PARAMS, LOD, 0, true);
        assertEquals(fresh, made);
        assertNotSame(fresh, made, "an empty memo must allocate a fresh key");
    }

    @Test
    void unchangedSeatKeepsItsKey() {
        var prev = VulkanDirectGlSink.facet$reuseSamplerKey(null, PARAMS, LOD, 0, true);
        var kept = VulkanDirectGlSink.facet$reuseSamplerKey(prev, PARAMS, LOD, 0, true);
        assertSame(prev, kept, "an unchanged seat must not allocate a fresh key");
    }

    @Test
    void equalByValueParamsKeepTheKey() {
        var prev = VulkanDirectGlSink.facet$reuseSamplerKey(null, PARAMS, LOD, 0, false);
        SamplerParams equalCopy = new SamplerParams(PARAMS.magLinear(), PARAMS.minLinear(),
                PARAMS.mipmapEnabled(), PARAMS.mipmapLinear(), PARAMS.wrapS(), PARAMS.wrapT(),
                PARAMS.wrapR());
        var kept = VulkanDirectGlSink.facet$reuseSamplerKey(prev, equalCopy, LOD, 0, false);
        assertSame(prev, kept, "record equality is by value, so an equal copy keeps the key");
    }

    @Test
    void anyChangedComponentAllocatesAFreshKey() {
        var prev = VulkanDirectGlSink.facet$reuseSamplerKey(null, PARAMS, LOD, 0, true);
        var byParams = VulkanDirectGlSink.facet$reuseSamplerKey(prev, OTHER_PARAMS, LOD, 0, true);
        assertNotSame(prev, byParams, "changed params must allocate a fresh key");
        assertEquals(VulkanDirectGlSink.facet$reuseSamplerKey(null, OTHER_PARAMS, LOD, 0, true), byParams);
        var byLod = VulkanDirectGlSink.facet$reuseSamplerKey(prev, PARAMS, LOD + 1, 0, true);
        assertNotSame(prev, byLod, "a changed LOD cap must allocate a fresh key");
        assertEquals(VulkanDirectGlSink.facet$reuseSamplerKey(null, PARAMS, LOD + 1, 0, true), byLod);
        var byBase = VulkanDirectGlSink.facet$reuseSamplerKey(prev, PARAMS, LOD, 2, true);
        assertNotSame(prev, byBase, "a changed base level must allocate a fresh key");
        assertEquals(VulkanDirectGlSink.facet$reuseSamplerKey(null, PARAMS, LOD, 2, true), byBase);
        var byLinear = VulkanDirectGlSink.facet$reuseSamplerKey(prev, PARAMS, LOD, 0, false);
        assertNotSame(prev, byLinear, "a changed device fact must allocate a fresh key");
        assertEquals(VulkanDirectGlSink.facet$reuseSamplerKey(null, PARAMS, LOD, 0, false), byLinear);
    }

    @Test
    void samplerForRoutesThroughTheMemo() throws IOException {
        String source = read("org/soutalab/facet/vulkan/VulkanDirectGlSink.java");
        int helperCalls = source.split("facet\\$reuseSamplerKey\\(this\\.samplerKeyMemo", -1).length - 1;
        assertEquals(1, helperCalls, "samplerFor must refill its key through the memo helper");
        int keyNews = source.split("new SamplerKey\\(rec\\.samplerParams", -1).length - 1;
        assertEquals(0, keyNews, "samplerFor must not allocate a key directly any more");
    }
}
