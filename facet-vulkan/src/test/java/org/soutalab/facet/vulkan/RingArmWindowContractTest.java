package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.soutalab.facet.vulkan.hal.LinearRingAllocator;

/**
 * The shared ring arm's records window, pinned at the layers a CPU gate can reach.
 * The allocator partition itself is executed directly (issue #451): a window
 * allocator over the head and a general allocator floored past it must never
 * hand out the same byte, across resets and deferred resets. The remaining
 * pins are structural: the arm/ring wiring needs a device and validation to
 * reproduce at runtime, so which seat reserves, clamps and refuses is pinned
 * in the house source-contract style.
 * <p>
 * The arm's defect was a declaration shape: the store's binding 0 descriptor named the
 * whole slot buffer of the shared ring (base 0, range = the slot's capacity), so every
 * records slice past the slot's first - the common case, since the ring's bump cursor is
 * shared with the geometry - broke VUID-vkCmdBindDescriptorSets-pDescriptorSets-01979's
 * base + dynamic offset + range sum. The fix reserves the head of every slot as the
 * records' own window and confines the arm's slices to it. Three wirings carry it:
 * (1) the arm's source reserves the window on the ring and reports the window - not the
 * slot - as its capacity, because the descriptor write reads its range from there;
 * (2) the ring clamps the window to at most half a slot, the bound the descriptor sum
 * needs, and refuses records allocations for a slot whose partition has not taken effect
 * rather than handing out bytes another tenant may still hold; (3) the dedicated pool's
 * source is untouched - the default path must not grow a window it never uses.
 */
class RingArmWindowContractTest {

    private static final String STORE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/InstanceDataStore.java";
    private static final String RING =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/hal/FrameLinearRing.java";
    private static final String ALLOCATOR =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/hal/LinearRingAllocator.java";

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
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    /** The source between two markers, for reading one nested class of a file at a time. */
    private static String slice(String source, String from, String to) {
        int start = source.indexOf(from);
        assertTrue(start >= 0, "marker not found: " + from);
        int end = to == null ? source.length() : source.indexOf(to, start + from.length());
        assertTrue(end > start, "end marker not found after " + from + ": " + to);
        return source.substring(start, end);
    }

    /**
     * The body of the method whose declaration contains {@code signature}, from its opening
     * brace to the matching close. Strings, char literals and comments are skipped while
     * matching, so braces inside them cannot end the body early.
     */
    private static String methodBody(String source, String signature) {
        int at = source.indexOf(signature);
        assertTrue(at >= 0, "declaration not found: " + signature);
        int open = source.indexOf('{', at);
        assertTrue(open >= 0, "no body opens after: " + signature);
        int depth = 0;
        int i = open;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (c == '"' || c == '\'') {
                i = skipLiteral(source, i, c);
            } else if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '/') {
                int end = source.indexOf('\n', i);
                i = end < 0 ? source.length() : end;
            } else if (c == '/' && i + 1 < source.length() && source.charAt(i + 1) == '*') {
                int end = source.indexOf("*/", i + 2);
                i = end < 0 ? source.length() : end + 2;
            } else if (c == '{') {
                depth++;
                i++;
            } else if (c == '}') {
                depth--;
                i++;
                if (depth == 0) {
                    return source.substring(open, i);
                }
            } else {
                i++;
            }
        }
        throw new IllegalStateException("unbalanced braces after: " + signature);
    }

    private static int skipLiteral(String source, int start, char quote) {
        int i = start + 1;
        while (i < source.length()) {
            char c = source.charAt(i);
            if (c == '\\') {
                i += 2;
            } else if (c == quote) {
                return i + 1;
            } else {
                i++;
            }
        }
        return source.length();
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        int at = 0;
        while ((at = text.indexOf(needle, at)) >= 0) {
            count++;
            at += needle.length();
        }
        return count;
    }

    @Test
    @DisplayName("executed: the window and the floored general allocator never share a byte")
    void thePartitionNeverSharesBytes() {
        long slot = 4096L;
        long window = slot / 2L;
        LinearRingAllocator records = new LinearRingAllocator(window);
        LinearRingAllocator general = new LinearRingAllocator(slot);
        general.reserveHead(window);
        assertEquals(window, general.floor(), "the general cursor floors at the window's end");
        for (int round = 0; round < 3; round++) {
            long recordSlice = records.alloc(512L, 256L);
            long generalSlice = general.alloc(512L, 256L);
            assertTrue(recordSlice >= 0L && recordSlice + 512L <= window,
                    "records slices stay inside the window");
            assertTrue(generalSlice >= window && generalSlice + 512L <= slot,
                    "general slices stay past the window");
            records.reset();
            general.reset();
            assertEquals(0L, records.used(), "the window rewinds to its own base");
            assertEquals(0L, general.used(), "the general allocator rewinds to the floor");
            assertEquals(window, general.alloc(16L, 1L),
                    "after reset the first general slice lands exactly on the floor,"
                            + " never inside the window");
            general.reset();
        }
    }

    @Test
    @DisplayName("executed: reserving over live slices is refused, and a deferred reset still lands on the floor")
    void reserveRefusalsAndDeferredReset() {
        LinearRingAllocator general = new LinearRingAllocator(4096L);
        general.alloc(256L, 1L);
        assertThrows(IllegalStateException.class, () -> general.reserveHead(1024L),
                "a head may not be reserved over slices still handed out");
        general.reset();
        assertThrows(IllegalArgumentException.class, () -> general.reserveHead(-1L));
        assertThrows(IllegalArgumentException.class, () -> general.reserveHead(4096L),
                "the reservation must leave room for the general tenants");
        general.reserveHead(1024L);
        general.hold();
        long held = general.alloc(256L, 1L);
        assertEquals(1024L, held);
        general.reset();
        assertTrue(general.resetDeferred(), "a reset under a hold is remembered, not applied");
        assertThrows(IllegalStateException.class, () -> general.reserveHead(2048L),
                "no re-partition while a reset is deferred");
        long after = general.alloc(256L, 1L);
        assertTrue(after > held, "slices keep bumping past the held ones, never over them");
        general.release();
        assertEquals(0L, general.used(), "the last release applies the deferred reset");
        assertEquals(1024L, general.alloc(16L, 1L),
                "the deferred reset returns to the floor, not to zero");
    }

    @Test
    @DisplayName("executed: a half-slot window leaves the descriptor sum inside the slot")
    void halfSlotWindowArithmetic() {
        // The VUID sum the clamp protects: base + dynamic offset + range, with the
        // offset bounded by the window and the range equal to the window.
        for (long slot : new long[]{1024L, 4096L, 1L << 20, (1L << 20) + 512L}) {
            long window = Math.min(1L << 20, slot / 2L);
            long worstOffset = window - 256L;
            assertTrue(worstOffset + window <= slot,
                    "offset + range stays inside a " + slot + "-byte slot");
            LinearRingAllocator records = new LinearRingAllocator(window);
            assertEquals(-1L, records.alloc(window + 1L, 1L),
                    "a records slice larger than the window is refused, not spilled");
            assertEquals(0L, records.alloc(window, 1L),
                    "a records slice of exactly the window fits at its base");
        }
    }

    @Test
    @DisplayName("the shared arm's source reserves the ring's records window and reports it as its capacity")
    void theSharedSourceReservesTheWindow() throws IOException {
        String source = read(STORE);
        String arm = slice(source, "class FrameLinearRingSource", "class RecordsRingSource");
        assertTrue(arm.contains("ring.reserveRecordsWindow(RecordsRing.defaultRegionBytes())"),
                "the arm sizes its window like a dedicated-pool region and lets the ring clamp it");
        assertEquals(1, occurrences(source, "reserveRecordsWindow("),
                "the reservation is the shared arm's alone; the dedicated source must not grow one");
        String capacity = methodBody(arm, "public long slotCapacity(int slot)");
        assertTrue(capacity.contains("return this.windowBytes;"),
                "the descriptor write reads its range from slotCapacity: on this arm that must be"
                        + " the window's size, not the slot's - a whole-slot range is the violation");
        String alloc = methodBody(arm, "public long alloc(int slot, long size, long alignment)");
        assertTrue(alloc.contains("return this.ring.allocRecords(slot, size, alignment);"),
                "the arm's slices are carved from the window alone, never from the general bump"
                        + " the geometry tenants share");
        String used = methodBody(arm, "public long usedBytes(int slot)");
        assertTrue(used.contains("return this.ring.recordsUsed(slot);"),
                "the arm's usage counter reads the window's cursor, not the shared slot cursor");
    }

    @Test
    @DisplayName("the dedicated pool's source keeps its own region arithmetic, window-free")
    void theDedicatedSourceIsUntouched() throws IOException {
        String source = read(STORE);
        String dedicated = slice(source, "class RecordsRingSource", "private final RingSource ring;");
        String capacity = methodBody(dedicated, "public long slotCapacity(int slot)");
        assertTrue(capacity.contains("return this.pool.slotCapacity(slot);"),
                "the default path's range is still its pool region");
        String alloc = methodBody(dedicated, "public long alloc(int slot, long size, long alignment)");
        assertTrue(alloc.contains("return this.pool.alloc(slot, size, alignment);"),
                "the default path's slices still come from the pool");
        String base = methodBody(dedicated, "public long descriptorBase(int slot)");
        assertTrue(base.contains("slot * this.pool.slotCapacity(slot)"),
                "the default path's window base is still its region base");
    }

    @Test
    @DisplayName("the ring clamps the window to half a slot and refuses records until a partition takes effect")
    void theRingClampsAndRefusesUntilActive() throws IOException {
        String ring = read(RING);
        String reserve = methodBody(ring, "public long reserveRecordsWindow(long windowBytes)");
        assertTrue(reserve.contains("Math.min(windowBytes, this.allocators[0].capacity() / 2L)"),
                "the window is at most half the slot: base + dynamic offset + range needs the"
                        + " window twice over inside the buffer");
        String alloc = methodBody(ring, "public long allocRecords(int slot, long size, long alignment)");
        assertTrue(alloc.contains("!this.windowActive[slot]"),
                "a slot whose partition has not taken effect refuses records rather than handing"
                        + " out bytes another tenant may still hold");
        String reset = methodBody(ring, "public void reset(int slot)");
        assertTrue(reset.contains("this.windowAllocators[slot].reset();"),
                "the window rewinds at the slot's reset seat, the one gate its slices answer to");
        assertTrue(reset.contains("activateWindowIfReady(slot);"),
                "a reset that leaves the slot empty is a seat where a pending partition takes effect");
        String release = methodBody(ring, "public void release(int slot)");
        assertTrue(release.contains("activateWindowIfReady(slot);"),
                "the last hold release can apply the deferred reset a partition was waiting for");
    }

    @Test
    @DisplayName("the allocator's reset returns to the reserved floor, so general slices never enter the window")
    void theAllocatorResetReturnsToTheFloor() throws IOException {
        String allocator = read(ALLOCATOR);
        String apply = methodBody(allocator, "private void applyReset()");
        assertTrue(apply.contains("this.cursor = this.floor;"),
                "an applied reset - immediate or deferred to the last release - returns the"
                        + " general cursor to the floor, never into the reserved window");
        String reserve = methodBody(allocator, "public void reserveHead(long bytes)");
        assertTrue(reserve.contains("this.holds > 0") && reserve.contains("this.resetDeferred"),
                "a head is only reserved while nothing is handed out: reserving over live slices"
                        + " would hand their bytes to two owners");
    }
}
