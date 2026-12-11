package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The batch sink's push read, pinned by source reading in the house style (see
 * {@link BindlessArrayWiringTest}): a batch entry whose family reads part of its fragment
 * input from the push range is pushed its own record's bytes, read on the host at draw
 * time. The records live in the draw-record store's own home - the dedicated records pool
 * since the ring records separation - so the read must take the record's address from the
 * store. Computing the address in the frame ring's mapping at the store's offset reads
 * geometry bytes as the fragment's tint, alpha reference and fog: that was the
 * panel-background defect (the video-settings dirt bands sampled the right texture with
 * the right index and still presented saturated garbage colours that changed from run to
 * run, because the frame ring's content at the bogus address did). The behaviour that can
 * run headless - the store's address naming the written record and following a slice
 * growth - lives in {@code InstanceDataStoreTest}; what only exists as a connection
 * between the sink and the store is pinned here.
 * <p>
 * Execution conversion (issue #451): the push read itself is executed against a real
 * {@link InstanceDataStore} over an in-memory ring whose slice sits past earlier
 * tenants - the bytes at {@code recordAddress(firstInstance)} are the written record's
 * bytes, the descriptor dynamic offset names the same slice from the window base, and
 * a selection with no slice reads as address zero. Which seat in the recorder performs
 * the read stays a documented structural pin.
 */
class BatchSinkPushReadWiringTest {

    private static final String BACKEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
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
        return direct;
    }

    private static int occurrences(String source, String needle) {
        int count = 0;
        for (int at = source.indexOf(needle); at >= 0; at = source.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
    }

    /** The sink pushes bytes read through the store's own record address. */
    @Test
    void sinkReadsThePushThroughTheStore() throws IOException {
        String backend = read(BACKEND);
        assertTrue(backend.contains("drawRecords.recordAddress(firstInstance)"),
                "the batch sink reads an entry's push bytes from the store's record address");
    }

    /** An in-memory ring: one slot, bump allocation past whatever earlier tenants took. */
    private static final class TestRing implements InstanceDataStore.RingSource {
        private ByteBuffer memory = MemoryUtil.memAlloc(1 << 20);
        private long cursor;

        void consume(long bytes) {
            cursor += bytes;
        }

        @Override public int slots() { return 1; }
        @Override public long slotCapacity(int slot) { return 1 << 20; }

        @Override
        public long alloc(int slot, long size, long alignment) {
            long mask = alignment - 1L;
            long offset = (cursor + mask) & ~mask;
            if (offset + size > (1 << 20)) {
                return -1L;
            }
            cursor = offset + size;
            return offset;
        }

        @Override
        public long mappedAddress(int slot, long offset) {
            return MemoryUtil.memAddress(memory) + offset;
        }

        @Override public long buffer(int slot) { return 0L; }
        @Override public long descriptorBase(int slot) { return 0L; }
        @Override public String kind() { return "test"; }
        @Override public long usedBytes(int slot) { return cursor; }
        @Override public void beginSlot(int slot) { }

        @Override
        public void delete() {
            if (memory != null) {
                MemoryUtil.memFree(memory);
                memory = null;
            }
        }
    }

    private static ByteBuffer pushBlock(int marker) {
        ByteBuffer block = ByteBuffer.allocateDirect(InstanceDataStore.RECORD_BYTES);
        for (int i = 0; i < block.capacity(); i++) {
            block.put(i, (byte) marker);
        }
        return block;
    }

    /** The sink's push read, executed: recordAddress names the written record's bytes. */
    @Test
    void pushReadReturnsTheWrittenRecordsBytes() {
        TestRing ring = new TestRing();
        InstanceDataStore store = new InstanceDataStore(ring, 1L);
        // Earlier tenants push the slice away from the region base, so an address
        // computed from the base - or in another ring's home - misses the record.
        ring.consume(4096L);
        store.selectSlot(0);
        assertEquals(0, store.record(pushBlock(0x2A), -1));
        assertEquals(1, store.record(pushBlock(0x35), 9));

        long first = store.recordAddress(0);
        long second = store.recordAddress(1);
        assertEquals(ring.mappedAddress(0, store.descriptorDynamicOffset()), first,
                "descriptor base + dynamic offset names the slice the host read uses");
        assertEquals(first + InstanceDataStore.RECORD_BYTES, second);
        for (int i = 0; i < InstanceDataStore.RECORD_BYTES; i++) {
            assertEquals(0x2A, MemoryUtil.memGetByte(first + i) & 0xFF,
                    "every push byte of the first record reads back at byte " + i);
        }
        assertEquals(0x35, MemoryUtil.memGetByte(second) & 0xFF);
        assertEquals(9, Float.floatToRawIntBits(MemoryUtil.memGetFloat(second + 216)),
                "the bindless index rides the record at its shader offset");
        store.delete();
        ring.delete();
    }

    /** A selection that never got a slice has no record address to push from. */
    @Test
    void pushReadIsZeroWhenTheSelectionHasNoSlice() {
        TestRing ring = new TestRing();
        // Earlier tenants leave less than the initial slice demand, so the
        // selection's slice allocation fails and it stays sliceless.
        ring.consume((1 << 20) - 1024L);
        InstanceDataStore store = new InstanceDataStore(ring, 1L);
        store.selectSlot(0);
        assertEquals(0L, store.recordAddress(0));
        assertEquals(-1L, store.descriptorDynamicOffset(),
                "no slice keeps the -1 dynamic offset a bind must not supply");
        store.delete();
        ring.delete();
    }

    /**
     * The store's dynamic offset belongs to descriptor binds (its set names the store's own
     * buffer, so the offset is at home there) and to nothing else: every remaining use in
     * the backend is a {@code vkCmdBindDescriptorSets} dynamic offset. A fourth use - the
     * sink's old host-side address computation in the frame ring - is the defect coming
     * back. (The count was four until the legacy-zero refactor removed the unreachable
     * isolation-quad draw, which held one of the bind uses.)
     */
    @Test
    void dynamicOffsetIsOnlyABindOffset() throws IOException {
        String backend = read(BACKEND);
        assertEquals(3, occurrences(backend, "drawRecords.descriptorDynamicOffset()"),
                "the dynamic offset is read only for descriptor binds");
        assertEquals(3, occurrences(backend, "descriptorDynamicOffset()"),
                "no other receiver reads a dynamic offset in the backend");
    }
}
