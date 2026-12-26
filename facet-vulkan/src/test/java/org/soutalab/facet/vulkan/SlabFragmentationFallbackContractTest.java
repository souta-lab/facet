package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source contracts for the fragmentation fallback in {@link org.soutalab.facet.vulkan.hal.SlabAllocator}
 * (fp2 rerun #13 seat, 2026-12-01) - the halves a device-less test cannot exercise directly. The gate's
 * truth table and the ledger figures it reads are pinned by {@code SlabFragmentationFallbackTest}; what
 * remains is the wiring: the fallback is consulted only after the collect-on-allocate retry has run, it
 * serves through the allocator's existing dedicated-slab path, and the exhaustion refusal behind it is
 * unchanged. The second half pins the sink sync's write shape: the store still writes the whole shadow
 * into the sink buffer in a single write at offset zero, so the bytes a draw reads are the shadow's
 * bytes exactly - the sync's allocation size is the only thing that moved (geometric growth sizing,
 * shadow-diff-sync amendment 2026-12-01), never what is written. The third pin is the large-request
 * pre-route the same ruling added at allocate's entrance. The allocate/sync seats are
 * device-bound, so their ordering pins remain structural per AGENTS.md; the gate, pre-route
 * threshold and sink growth sizing below execute directly.
 */
class SlabFragmentationFallbackContractTest {

    /** The fallback sits between the collect-on-allocate retry and the out-of-memory throw. */
    @Test
    void theFallbackIsConsultedAfterTheRetryAndBeforeTheThrow() throws IOException {
        String source = readSource(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/hal/SlabAllocator.java"));
        int allocateStart = source.indexOf("public synchronized SlabAllocation allocate(long sizeBytes, long alignment)");
        assertTrue(allocateStart >= 0, "the allocate entry exists");
        int allocateEnd = source.indexOf("public void bindBuffer(", allocateStart);
        assertTrue(allocateEnd > allocateStart, "the allocate entry's end is found");
        String allocate = source.substring(allocateStart, allocateEnd);
        int retry = allocate.indexOf("pooled = collectAndRetry(sizeBytes, alignment);");
        assertTrue(retry >= 0, "the collect-on-allocate retry runs on a ledger refusal");
        int gate = allocate.indexOf("servesViaDedicatedSlab(this.pool.freeBytes(), "
                + "this.pool.largestFreeRun(),");
        assertTrue(gate > retry, "the fragmentation gate is consulted after the retry");
        int serve = allocate.indexOf("return allocateOversized(pagedSize);", gate);
        assertTrue(serve > gate, "a fragmentation refusal is served by the dedicated-slab path");
        int refusal = allocate.indexOf("throw new IllegalStateException(\"SlabAllocator is out of memory: "
                + "pool \" + this.name");
        assertTrue(refusal > serve,
                "the exhaustion refusal still stands behind the fallback, naming its pool");
    }

    /** The gate is exactly the two-figure test: free bytes cover the request, no single run does. */
    @Test
    void theGateIsExactlyTheTwoFigureTest() throws IOException {
        String source = readSource(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/hal/SlabAllocator.java"));
        assertTrue(source.contains("return ordinaryFreeBytes >= pagedSizeBytes "
                        + "&& ordinaryLargestFreeRun < pagedSizeBytes;"),
                "the gate compares the ledger's free bytes and largest free run against the request, "
                        + "with no size threshold or second condition");
    }

    /** The sink sync's write shape: one buffer, the whole shadow, one write at offset zero. */
    @Test
    void theSinkSyncStillWritesTheWholeShadowInOneWrite() throws IOException {
        String source = readSource(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/DirectGlResourceStore.java"));
        int syncStart = source.indexOf("private void syncBufferToSink(DirectGlRecords.Buffer rec)");
        assertTrue(syncStart >= 0, "the sink sync exists");
        int syncEnd = source.indexOf("private void retireSinkCopy(", syncStart);
        assertTrue(syncEnd > syncStart, "the sink sync's end is found");
        String sync = source.substring(syncStart, syncEnd);
        assertTrue(sync.contains("createBuffer(allocationSize, 0)"),
                "the sink buffer is created at the geometric allocation size");
        assertTrue(sync.contains("sinkAllocationSize(rec, rec.shadow.capacity())"),
                "the allocation size is the geometric growth of the shadow's size");
        assertTrue(sync.contains("rec.sinkCapacity = allocationSize;"),
                "the allocation's capacity is recorded for the next growth step");
        assertTrue(sync.contains("writeBuffer(rec.sinkId, 0L, MemorySegment.ofBuffer(view))"),
                "the whole shadow is still written in one write at offset zero - no chunked sync");
    }

    /**
     * The pre-route sits at allocate's entrance: after the over-slab branch, ahead of the
     * ordinary ledger attempt and of the fragmentation fallback, which remains the
     * safety net for sub-threshold requests.
     */
    @Test
    void thePreRouteSitsAtTheEntranceAheadOfTheLedgerAndTheFallback() throws IOException {
        String source = readSource(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/hal/SlabAllocator.java"));
        int allocateStart = source.indexOf("public synchronized SlabAllocation allocate(long sizeBytes, long alignment)");
        assertTrue(allocateStart >= 0, "the allocate entry exists");
        int allocateEnd = source.indexOf("public void bindBuffer(", allocateStart);
        assertTrue(allocateEnd > allocateStart, "the allocate entry's end is found");
        String allocate = source.substring(allocateStart, allocateEnd);
        int oversized = allocate.indexOf("if (pagedSize > this.slabSizeBytes)");
        assertTrue(oversized >= 0, "the over-slab branch stands at the entrance");
        int preRoute = allocate.indexOf("routesDirectlyToDedicatedSlab(pagedSize, this.slabSizeBytes)");
        assertTrue(preRoute > oversized, "the pre-route follows the over-slab branch");
        int preRouteServe = allocate.indexOf("return allocateOversized(pagedSize);", preRoute);
        assertTrue(preRouteServe > preRoute, "the pre-route serves through the dedicated-slab path");
        int ledger = allocate.indexOf("this.pool.allocate(sizeBytes, alignment)");
        assertTrue(ledger > preRouteServe,
                "the ordinary ledger is consulted only after the pre-route declined");
        int gate = allocate.indexOf("servesViaDedicatedSlab(this.pool.freeBytes(), "
                + "this.pool.largestFreeRun(),");
        assertTrue(gate > ledger, "the fragmentation fallback still stands behind the ledger attempt");
    }

    /** Source reads are line-ending normalised, so the contracts hold on a CRLF checkout as well. */
    private static String readSource(Path file) throws IOException {
        return Files.readString(file).replace("\r\n", "\n");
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

    private static boolean gate(long free, long largestRun, long paged) throws Exception {
        java.lang.reflect.Method m = org.soutalab.facet.vulkan.hal.SlabAllocator.class
                .getDeclaredMethod("servesViaDedicatedSlab", long.class, long.class, long.class);
        m.setAccessible(true);
        return (Boolean) m.invoke(null, free, largestRun, paged);
    }

    private static boolean preRoute(long paged, long slab) throws Exception {
        java.lang.reflect.Method m = org.soutalab.facet.vulkan.hal.SlabAllocator.class
                .getDeclaredMethod("routesDirectlyToDedicatedSlab", long.class, long.class);
        m.setAccessible(true);
        return (Boolean) m.invoke(null, paged, slab);
    }

    @Test
    void theGateServesOnlyFragmentationRefusals() throws Exception {
        assertTrue(gate(100, 60, 100), "free bytes cover the request, no run does: fragmentation");
        assertTrue(gate(101, 99, 100), "one byte short in the largest run still fragments");
        assertFalse(gate(99, 60, 100), "free bytes short is exhaustion, not fragmentation");
        assertFalse(gate(100, 100, 100), "a run that fits is served by the ledger, no fallback");
        assertFalse(gate(0, 0, 100), "an empty pool refuses loudly");
        assertFalse(gate(1000, 1000, 100), "plenty of room never reaches the fallback");
    }

    @Test
    void thePreRouteThresholdIsAQuarterSlab() throws Exception {
        long slab = 64L * 1024 * 1024;
        assertFalse(preRoute(slab / 4 - 1, slab), "just under a quarter slab uses the ledger");
        assertTrue(preRoute(slab / 4, slab), "at a quarter slab the request routes directly");
        assertTrue(preRoute(slab, slab), "a whole-slab request routes directly");
        assertFalse(preRoute(0, slab), "an empty request never pre-routes");
    }

    @Test
    void theSinkAllocationGrowsGeometricallyButNeverBelowTheShadow() throws Exception {
        Class<?> bufferClass = Class.forName(
                "org.soutalab.facet.glcompat.backend.DirectGlRecords$Buffer");
        Object rec = TestInstances.allocate(bufferClass);
        java.lang.reflect.Field capacity = bufferClass.getDeclaredField("sinkCapacity");
        capacity.setAccessible(true);
        java.lang.reflect.Method size = Class.forName(
                        "org.soutalab.facet.glcompat.backend.DirectGlResourceStore")
                .getDeclaredMethod("sinkAllocationSize", bufferClass, long.class);
        size.setAccessible(true);
        capacity.setLong(rec, 0L);
        assertEquals(100L, size.invoke(null, rec, 100L),
                "the first allocation is exactly the shadow size");
        capacity.setLong(rec, 100L);
        assertEquals(200L, size.invoke(null, rec, 150L),
                "growth doubles the previous capacity, covering the new shadow with headroom");
        capacity.setLong(rec, 100L);
        assertEquals(120L, size.invoke(null, rec, 60L),
                "a smaller shadow keeps geometric headroom from the previous capacity");
    }
}
