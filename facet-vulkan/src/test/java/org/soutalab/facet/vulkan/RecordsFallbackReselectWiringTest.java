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
 * The records fallback reselection's wiring, pinned by source reading in the house style
 * (see {@link FallbackWiringContractTest}): the seats live inside device-bound methods a
 * device-less test cannot drive, so the wiring is what a test can hold; the store's
 * behaviour is pinned behaviourally in {@link InstanceDataStoreTest}.
 * <p>
 * The defect (overall audit 11, SOL-4 finding 1): the ring separation's landing record
 * promised that on records-pool exhaustion the caller's direct path keeps the drawing
 * alive, but every direct twin draw wrote its record into the same selection the store
 * had just refused, so an exhausted window lost its direct groups with its batched ones.
 * The fix routes the three drain fallbacks' records through a helper that takes the
 * store's fallback selection on refusal, and gives the capture seat the same retry
 * behind a segment flush. The store is also executed directly below over an
 * in-memory ring; the remaining source pins are structural (device-bound
 * seats), documented here per AGENTS.md.
 */
class RecordsFallbackReselectWiringTest {

    private static final String BACKEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";
    private static final String STORE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/InstanceDataStore.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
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
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    private static int count(String text, String needle) {
        int found = 0;
        int from = 0;
        while ((from = text.indexOf(needle, from)) >= 0) {
            found++;
            from += needle.length();
        }
        return found;
    }

    @Test
    void theThreeDrainFallbacksRecordThroughTheReselectingHelper() throws IOException {
        String backend = read(BACKEND);
        // The particle fallback, the generalized quad draw and the non-quad emitter each
        // take their record through the one helper; no drain seat writes a record behind
        // its back in the pre-fix form, which dropped the group on the very refusal the
        // capture had just taken.
        assertEquals(3, count(backend, "facet$recordForDirectDraw(push)"),
                "particle, quad and non-quad drain fallbacks record through the helper");
        assertEquals(0, count(backend,
                        "this.drawRecords == null ? -1 : this.drawRecords.record(push, -1)"),
                "the pre-fix drain form is gone from all three branches");
    }

    @Test
    void theCaptureRetryFlushesTheSegmentBeforeReselecting() throws IOException {
        String backend = read(BACKEND);
        // The reselection replaces the selection the open segment's entries will bind at
        // their flush, so the capture seat's retry must stand after a flush of that
        // segment - the order the method's own mid-flush retry already uses.
        int capture = backend.indexOf("boolean facet$tryCaptureBatchGroup");
        int flush = backend.indexOf("facet$flushBatchSegment();", capture);
        int reselect = backend.indexOf("this.drawRecords.reselectFallback()", capture);
        assertTrue(capture >= 0 && flush > capture && reselect > flush,
                "inside the capture, a segment flush precedes the fallback reselection");
    }

    @Test
    void theDropAndFallbackCountingSeatsAreUnchanged() throws IOException {
        String backend = read(BACKEND);
        // The pass shape rulings D-8/D-9 are stated over these counters (the batcher's
        // droppedCaptures against the wiring's fallback count, with droppedDraws counted
        // at its seats): the fix rescues a refused group before any counter moves - a
        // rescued group is captured or drawn, never counted - so the counters keep
        // their seats and their meanings, and the identity's terms are untouched.
        assertEquals(2, count(backend, "batchFallbackGroups++"),
                "the wiring's fallback counter still increments at its two capture seats");
        assertEquals(4, count(backend, "batchDroppedDraws++"),
                "the dropped-draw counter still increments at its four seats"
                        + " (the three drain fallbacks and the batch sink's texture drop)");
    }

    @Test
    void theStoreOffersTheFallbackSelection() throws IOException {
        String store = read(STORE);
        assertTrue(store.contains("boolean reselectFallback()"),
                "the store offers the fallback reselection the drain's seats call");
        assertTrue(store.contains("private static final int FALLBACK_RECORDS = 16;"),
                "the fallback selection asks a per-group handful of records, not a window's slice");
    }

    @Test
    void theFallbackSelectionServesItsHandfulAndReselectsCleanly() {
        // 32 KiB region: too small for the window's 64 KiB initial slice,
        // roomy for the fallback's 16-record handful.
        java.nio.ByteBuffer memory = org.lwjgl.system.MemoryUtil.memAlloc(32 << 10);
        long[] cursor = {0L};
        InstanceDataStore.RingSource ring = new InstanceDataStore.RingSource() {
            public int slots() { return 1; }
            public long slotCapacity(int slot) { return 32L << 10; }
            public long alloc(int slot, long size, long alignment) {
                long offset = (cursor[0] + alignment - 1L) & ~(alignment - 1L);
                if (offset + size > (32L << 10)) {
                    return -1L;
                }
                cursor[0] = offset + size;
                return offset;
            }
            public long mappedAddress(int slot, long offset) {
                return org.lwjgl.system.MemoryUtil.memAddress(memory) + offset;
            }
            public long buffer(int slot) { return 100L; }
            public long descriptorBase(int slot) { return 0L; }
            public String kind() { return "test-fallback"; }
            public long usedBytes(int slot) { return cursor[0]; }
            public void beginSlot(int slot) { }
            public void delete() { }
        };
        InstanceDataStore store = new InstanceDataStore(ring, 1L);
        try {
            store.selectSlot(0);
            java.nio.ByteBuffer push = java.nio.ByteBuffer.allocateDirect(256);
            assertEquals(-1, store.record(push, -1),
                    "the window selection refused, so its record refuses");
            assertTrue(store.reselectFallback());
            for (int i = 0; i < 16; i++) {
                assertEquals(i, store.record(push, -1),
                        "the fallback handful serves record " + i);
            }
            assertEquals(16, store.count());
            // Reselecting again carves a fresh handful: the count restarts
            // and records keep landing instead of refusing.
            assertTrue(store.reselectFallback());
            assertEquals(0, store.count());
            assertEquals(0, store.record(push, -1));
            assertEquals(17L, store.recordsWritten());
            assertFalse(store.selectFailures(0) > 1L,
                    "successful reselections add no selection failures");
        } finally {
            store.delete();
            org.lwjgl.system.MemoryUtil.memFree(memory);
        }
    }
}
