package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.soutalab.facet.core.shader.TerrainFetchBuffers;
import org.soutalab.facet.shader.transform.FacetTerrainFetch;

import java.lang.reflect.Method;

/**
 * The K-11 contract (bug-scout sweep 6): the U-2 resolution stamp must fold
 * every component of the write it stands for. The terrain fetch write in
 * {@code resolveWrites} carries both halves of a
 * {@code TerrainFetchBuffers.BufferRange} - the buffer handle and the range
 * (the full buffer capacity the descriptor covers) - but the stamp
 * originally folded only {@code .buffer()} for all five fetch ranges. A
 * capacity-only change (same handle, re-declared range) would then leave
 * the stamp untouched and the cached snapshot would keep serving the stale
 * range. The stamp is private and device-bound in shape, so the fold is
 * pinned in source form, in the manner of
 * {@link PackSsboArenaContractTest}.
 * <p>
 * Execution half: the fetch-range selection the write and stamp both read is
 * driven directly below (every accessor, both quad streams, the rects
 * default), with the {@code BufferRange} value contract that makes a
 * capacity-only change a distinct range. The source pin is the structural
 * remainder per AGENTS.md: {@code resolutionStamp} itself needs a live
 * executor/device state to fold.
 */
class PackResolutionStampRangeContractTest {

    private static final String ROOT = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";
    private static final String EXECUTOR = ROOT + "pack/PackFrameExecutor.java";

    private static final String[] FETCH_ACCESSORS = {
            "descs", "axisQuads", "generalQuads", "auxColumn", "textureRects"
    };

    @Test
    @DisplayName("fetch write: resolveWrites carries the range alongside the handle")
    void fetchWriteCarriesRange() throws IOException {
        String body = methodBody(read(EXECUTOR),
                "private List<PackDescriptorManager.Write> resolveWrites(");
        assertTrue(body.contains(
                        ".setStorageBuffer(binding.binding(), range.buffer(), 0L, range.range())"),
                "the fetch write is built from both halves of the BufferRange");
    }

    @Test
    @DisplayName("stamp: every fetch range folds its range next to its buffer handle")
    void stampFoldsFetchRanges() throws IOException {
        String body = methodBody(read(EXECUTOR), "private long resolutionStamp(");
        for (String accessor : FETCH_ACCESSORS) {
            int buffer = body.indexOf("fetchBuffers." + accessor + "().buffer()");
            assertTrue(buffer >= 0, "the stamp folds the " + accessor + " handle");
            int range = body.indexOf("fetchBuffers." + accessor + "().range()");
            assertTrue(range > buffer,
                    "the stamp folds the " + accessor + " range right after its handle");
        }
    }

    @Test
    @DisplayName("fetchRange: every fetch name selects its own buffer range")
    void fetchRangeSelectsEveryAccessor() throws Exception {
        TerrainFetchBuffers buffers = buffers(1024L);
        assertSame(buffers.descs(), fetchRange(buffers, FacetTerrainFetch.DESCS_NAME, false));
        assertSame(buffers.descs(), fetchRange(buffers, FacetTerrainFetch.DESCS_NAME, true),
                "the descriptor range does not depend on the quad stream");
        assertSame(buffers.axisQuads(), fetchRange(buffers, FacetTerrainFetch.QUADS_NAME, false),
                "the axis program reads the axis quad slab");
        assertSame(buffers.generalQuads(), fetchRange(buffers, FacetTerrainFetch.QUADS_NAME, true),
                "the general program reads the general quad slab");
        assertSame(buffers.auxColumn(), fetchRange(buffers, FacetTerrainFetch.AUX_NAME, false));
        assertSame(buffers.textureRects(), fetchRange(buffers, FacetTerrainFetch.RECTS_NAME, false));
        assertSame(buffers.textureRects(), fetchRange(buffers, "anything-else", true),
                "an unrecognised fetch name falls to the texture-rect table, never null");
    }

    @Test
    @DisplayName("BufferRange: a capacity-only change is a distinct range with the same handle")
    void capacityOnlyChangeIsDistinct() {
        TerrainFetchBuffers.BufferRange before = new TerrainFetchBuffers.BufferRange(77L, 1024L);
        TerrainFetchBuffers.BufferRange grown = new TerrainFetchBuffers.BufferRange(77L, 2048L);
        assertEquals(before.buffer(), grown.buffer(), "same handle");
        assertNotEquals(before, grown,
                "the range half distinguishes them, which is why the stamp must fold it");
        assertEquals(1024L, before.range());
        assertEquals(2048L, grown.range());
        assertThrows(IllegalArgumentException.class,
                () -> new TerrainFetchBuffers.BufferRange(0L, 1024L),
                "a null handle is refused at construction");
        assertThrows(IllegalArgumentException.class,
                () -> new TerrainFetchBuffers.BufferRange(77L, 0L),
                "a non-positive range is refused at construction");
        assertThrows(NullPointerException.class,
                () -> new TerrainFetchBuffers(null, before, before, before, before),
                "every fetch range must be supplied");
    }

    @Test
    @DisplayName("stamp fold shape: folding handle then range separates capacity-only changes")
    void foldSeparatesCapacityOnlyChanges() {
        long stampBefore = fold(buffers(1024L));
        long stampSame = fold(buffers(1024L));
        long stampGrown = fold(buffers(2048L));
        assertEquals(stampBefore, stampSame, "identical fetch state folds identically");
        assertNotEquals(stampBefore, stampGrown,
                "a capacity-only change moves the fold when range follows handle");
    }

    private static TerrainFetchBuffers buffers(long range) {
        return new TerrainFetchBuffers(
                new TerrainFetchBuffers.BufferRange(11L, range),
                new TerrainFetchBuffers.BufferRange(22L, range),
                new TerrainFetchBuffers.BufferRange(33L, range),
                new TerrainFetchBuffers.BufferRange(44L, range),
                new TerrainFetchBuffers.BufferRange(55L, range));
    }

    /** The production fold order for the fetch half: handle, then range, per accessor. */
    private static long fold(TerrainFetchBuffers fetchBuffers) {
        long stamp = 1L;
        stamp = stamp * 31 + fetchBuffers.descs().buffer();
        stamp = stamp * 31 + fetchBuffers.descs().range();
        stamp = stamp * 31 + fetchBuffers.axisQuads().buffer();
        stamp = stamp * 31 + fetchBuffers.axisQuads().range();
        stamp = stamp * 31 + fetchBuffers.generalQuads().buffer();
        stamp = stamp * 31 + fetchBuffers.generalQuads().range();
        stamp = stamp * 31 + fetchBuffers.auxColumn().buffer();
        stamp = stamp * 31 + fetchBuffers.auxColumn().range();
        stamp = stamp * 31 + fetchBuffers.textureRects().buffer();
        stamp = stamp * 31 + fetchBuffers.textureRects().range();
        return stamp;
    }

    private static TerrainFetchBuffers.BufferRange fetchRange(
            TerrainFetchBuffers buffers, String name, boolean generalStream) throws Exception {
        Method method = PackFrameExecutor.class.getDeclaredMethod(
                "fetchRange", TerrainFetchBuffers.class, String.class, boolean.class);
        method.setAccessible(true);
        return (TerrainFetchBuffers.BufferRange) method.invoke(null, buffers, name, generalStream);
    }

    // ------------------------------------------------------------ source helpers

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    /** The body of one method: from its signature to the method-closing brace line after it. */
    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "the method exists: " + signature);
        int end = source.indexOf("\n    }\n", start);
        assertTrue(end > start, "the method body closes: " + signature);
        return source.substring(start, end);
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
        Path fromNested = Paths.get("../..").resolve(repoRelative);
        if (Files.exists(fromNested)) {
            return fromNested;
        }
        return direct;
    }
}
