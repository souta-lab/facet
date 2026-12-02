package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.glcompat.gtnh.lwjgl2.memory.MemoryUtilities;
import org.soutalab.facet.glcompat.gtnh.lwjgl2.memory.Pointer;

/**
 * Equivalence contract for the FFM implementation of the LWJGL2 {@link MemoryUtilities}. The class used to be
 * implemented on {@code sun.misc.Unsafe} memory-access methods (JEP 471, deprecated for removal); these tests pin
 * the observable semantics that the replacement must preserve: raw-address accessors (including unaligned
 * addresses), the C allocator contract, buffer wrapping/duplication/slicing over raw addresses, bulk copy/set, and
 * the text codecs.
 */
class MemoryUtilitiesFfmContractTest {

    @Test
    void rawAccessorsRoundTripAllTypes() {
        long address = MemoryUtilities.nmemAllocChecked(64);
        try {
            MemoryUtilities.memPutByte(address, (byte) 0xAB);
            MemoryUtilities.memPutShort(address + 8, (short) 0xBEEF);
            MemoryUtilities.memPutInt(address + 16, 0xDEADBEEF);
            MemoryUtilities.memPutLong(address + 24, 0x1122334455667788L);
            MemoryUtilities.memPutFloat(address + 32, 1.5f);
            MemoryUtilities.memPutDouble(address + 40, -2.25d);
            MemoryUtilities.memPutAddress(address + 48, 0x0102030405060708L);
            MemoryUtilities.memPutCLong(address + 56, 0x0A0B0C0D0E0F1011L);

            assertEquals((byte) 0xAB, MemoryUtilities.memGetByte(address));
            assertTrue(MemoryUtilities.memGetBoolean(address));
            assertEquals((short) 0xBEEF, MemoryUtilities.memGetShort(address + 8));
            assertEquals(0xDEADBEEF, MemoryUtilities.memGetInt(address + 16));
            assertEquals(0x1122334455667788L, MemoryUtilities.memGetLong(address + 24));
            assertEquals(1.5f, MemoryUtilities.memGetFloat(address + 32));
            assertEquals(-2.25d, MemoryUtilities.memGetDouble(address + 40));
            assertEquals(0x0102030405060708L, MemoryUtilities.memGetAddress(address + 48));
            // C long is 4 bytes on Windows (LLP64): the value round-trips truncated there.
            long expectedCLong = Pointer.CLONG_SIZE == 8
                    ? 0x0A0B0C0D0E0F1011L
                    : (long) (int) 0x0A0B0C0D0E0F1011L;
            assertEquals(expectedCLong, MemoryUtilities.memGetCLong(address + 56));
        } finally {
            MemoryUtilities.nmemFree(address);
        }
    }

    @Test
    void rawAccessorsTolerateUnalignedAddresses() {
        long address = MemoryUtilities.nmemAllocChecked(64);
        try {
            // Unsafe accessors never required alignment; the FFM form must not either.
            // (Offsets are unaligned but non-overlapping, so no write clobbers another value.)
            MemoryUtilities.memPutShort(address + 1, (short) 0x1234);
            MemoryUtilities.memPutInt(address + 3, 0x0BADF00D);
            MemoryUtilities.memPutLong(address + 9, 0x1122334455667788L);
            MemoryUtilities.memPutFloat(address + 19, 3.25f);
            MemoryUtilities.memPutDouble(address + 25, 6.5d);

            assertEquals((short) 0x1234, MemoryUtilities.memGetShort(address + 1));
            assertEquals(0x0BADF00D, MemoryUtilities.memGetInt(address + 3));
            assertEquals(0x1122334455667788L, MemoryUtilities.memGetLong(address + 9));
            assertEquals(3.25f, MemoryUtilities.memGetFloat(address + 19));
            assertEquals(6.5d, MemoryUtilities.memGetDouble(address + 25));
        } finally {
            MemoryUtilities.nmemFree(address);
        }
    }

    @Test
    void allocationsAreMallocAligned() {
        long first = MemoryUtilities.nmemAllocChecked(1);
        long second = MemoryUtilities.nmemAllocChecked(3);
        try {
            assertEquals(0L, first & 15L);
            assertEquals(0L, second & 15L);
            assertNotEquals(first, second);
        } finally {
            MemoryUtilities.nmemFree(first);
            MemoryUtilities.nmemFree(second);
        }
    }

    @Test
    void callocReturnsZeroedMemory() {
        long address = MemoryUtilities.nmemCallocChecked(16, 8);
        try {
            for (int i = 0; i < 128; i++) {
                assertEquals((byte) 0, MemoryUtilities.memGetByte(address + i));
            }
            MemoryUtilities.memPutLong(address + 120, 42L);
            assertEquals(42L, MemoryUtilities.memGetLong(address + 120));
        } finally {
            MemoryUtilities.nmemFree(address);
        }
    }

    @Test
    void reallocGrowsShrinksAndHandlesNull() {
        long grown = MemoryUtilities.nmemReallocChecked(MemoryUtilities.NULL, 16);
        MemoryUtilities.memPutLong(grown, 0x1122334455667788L);
        MemoryUtilities.memPutLong(grown + 8, 0x99AABBCCDDEEF00L);

        long bigger = MemoryUtilities.nmemReallocChecked(grown, 4096);
        assertEquals(0x1122334455667788L, MemoryUtilities.memGetLong(bigger));
        assertEquals(0x99AABBCCDDEEF00L, MemoryUtilities.memGetLong(bigger + 8));

        long smaller = MemoryUtilities.nmemReallocChecked(bigger, 8);
        try {
            assertEquals(0x1122334455667788L, MemoryUtilities.memGetLong(smaller));
        } finally {
            MemoryUtilities.nmemFree(smaller);
        }
    }

    @Test
    void reallocFailureKeepsTheOriginalBlock() {
        long address = MemoryUtilities.nmemAllocChecked(32);
        try {
            MemoryUtilities.memPutLong(address, 7L);
            long result = MemoryUtilities.nmemRealloc(address, Long.MAX_VALUE >> 1);
            assertEquals(MemoryUtilities.NULL, result);
            assertEquals(7L, MemoryUtilities.memGetLong(address));
        } finally {
            MemoryUtilities.nmemFree(address);
        }
    }

    @Test
    void freeIgnoresNullAndForeignAddresses() {
        MemoryUtilities.nmemFree(MemoryUtilities.NULL);

        // A buffer that did not come from this allocator must survive a stray free by address:
        // the FFM allocator only releases blocks it owns (the Unsafe form freed blindly).
        ByteBuffer direct = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder());
        long address = MemoryUtilities.memAddress0(direct);
        assertNotEquals(0L, address);
        MemoryUtilities.nmemFree(address);
        direct.putInt(0, 1234);
        assertEquals(1234, direct.getInt(0));
    }

    @Test
    void memByteBufferWrapsAllocatorMemory() {
        long address = MemoryUtilities.nmemAllocChecked(32);
        try {
            MemoryUtilities.memPutInt(address + 4, 0x0C0FFEE0);
            ByteBuffer buffer = MemoryUtilities.memByteBuffer(address, 32);
            assertTrue(buffer.isDirect());
            assertEquals(ByteOrder.nativeOrder(), buffer.order());
            assertEquals(32, buffer.capacity());
            assertEquals(address, MemoryUtilities.memAddress0(buffer));
            assertEquals(0x0C0FFEE0, buffer.getInt(4));

            buffer.putInt(8, 0x12345678);
            assertEquals(0x12345678, MemoryUtilities.memGetInt(address + 8));
        } finally {
            MemoryUtilities.nmemFree(address);
        }
    }

    @Test
    void typedBufferWrapsUseElementCapacities() {
        IntBuffer ints = MemoryUtilities.memAllocInt(4);
        try {
            assertEquals(4, ints.capacity());
            long base = MemoryUtilities.memAddress0(ints);
            assertNotEquals(0L, base);
            ints.put(2, 0x55667788);
            assertEquals(0x55667788, MemoryUtilities.memGetInt(base + 8L));
            assertEquals(base + 8L, MemoryUtilities.memAddress(ints, 2));
        } finally {
            MemoryUtilities.memFree(ints);
        }
    }

    @Test
    void memAddressArithmeticForViewsAndHeapBuffers() {
        ByteBuffer direct = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder());
        long base = MemoryUtilities.memAddress0(direct);
        assertNotEquals(0L, base);

        direct.position(8);
        ByteBuffer slice = direct.slice();
        assertEquals(base + 8L, MemoryUtilities.memAddress0(slice));
        assertEquals(base + 8L, MemoryUtilities.memAddress(slice));

        // The base address must not move with the position (MemorySegment.ofBuffer
        // reports the start of the remaining window, not the base).
        direct.position(12);
        assertEquals(base, MemoryUtilities.memAddress0(direct));
        assertEquals(base + 12L, MemoryUtilities.memAddress(direct));

        IntBuffer intView = direct.asIntBuffer();
        assertEquals(base + 12L, MemoryUtilities.memAddress0(intView));
        intView.position(2);
        assertEquals(base + 12L, MemoryUtilities.memAddress0(intView));
        assertEquals(base + 20L, MemoryUtilities.memAddress(intView));

        ByteBuffer heap = ByteBuffer.allocate(64);
        assertEquals(0L, MemoryUtilities.memAddress0(heap));
    }

    @Test
    void memDuplicatePreservesStateAndSharesContent() {
        ByteBuffer source = MemoryUtilities.memAlloc(32);
        try {
            source.putInt(0, 0x11223344);
            source.position(4);
            source.mark();
            source.position(12);
            source.limit(24);

            ByteBuffer duplicate = MemoryUtilities.memDuplicate(source);
            assertEquals(12, duplicate.position());
            assertEquals(24, duplicate.limit());
            assertEquals(32, duplicate.capacity());
            assertEquals(source.order(), duplicate.order());
            assertEquals(MemoryUtilities.memAddress0(source), MemoryUtilities.memAddress0(duplicate));

            duplicate.reset();
            assertEquals(4, duplicate.position());

            duplicate.putInt(0, 0x55667788);
            assertEquals(0x55667788, source.getInt(0));
        } finally {
            MemoryUtilities.memFree(source);
        }
    }

    @Test
    void memSliceMatchesThePositionWindow() {
        ByteBuffer source = MemoryUtilities.memAlloc(32);
        try {
            for (int i = 0; i < 32; i++) {
                source.put(i, (byte) i);
            }
            source.position(5);
            source.limit(20);

            ByteBuffer slice = MemoryUtilities.memSlice(source);
            assertEquals(15, slice.capacity());
            assertEquals(0, slice.position());
            assertEquals(MemoryUtilities.memAddress(source), MemoryUtilities.memAddress0(slice));
            assertEquals((byte) 5, slice.get(0));
            assertEquals((byte) 19, slice.get(14));

            ByteBuffer window = MemoryUtilities.memSlice(source, 3, 4);
            assertEquals(4, window.capacity());
            assertEquals((byte) 8, window.get(0));
            assertEquals(
                    MemoryUtilities.memAddress0(source) + 8L, MemoryUtilities.memAddress0(window));

            assertThrows(IllegalArgumentException.class, () -> MemoryUtilities.memSlice(source, -1, 4));
            assertThrows(IllegalArgumentException.class, () -> MemoryUtilities.memSlice(source, 3, 100));
        } finally {
            MemoryUtilities.memFree(source);
        }
    }

    @Test
    void memSetAndMemCopyCoverLoopFillAndOverlap() {
        long address = MemoryUtilities.nmemAllocChecked(1024);
        try {
            // Small, aligned: the Java loop path.
            MemoryUtilities.memSet(address, 0x5A, 100);
            // Large: the bulk fill path.
            MemoryUtilities.memSet(address + 128, 0xA5, 512);
            // Unaligned start: falls to the bulk fill path as well.
            MemoryUtilities.memSet(address + 641, 0x3C, 100);
            for (int i = 0; i < 100; i++) {
                assertEquals((byte) 0x5A, MemoryUtilities.memGetByte(address + i));
            }
            for (int i = 0; i < 512; i++) {
                assertEquals((byte) 0xA5, MemoryUtilities.memGetByte(address + 128 + i));
            }
            for (int i = 0; i < 100; i++) {
                assertEquals((byte) 0x3C, MemoryUtilities.memGetByte(address + 641 + i));
            }

            // Overlapping copy must behave like memmove.
            for (int i = 0; i < 64; i++) {
                MemoryUtilities.memPutByte(address + i, (byte) i);
            }
            MemoryUtilities.memCopy(address, address + 4, 32);
            for (int i = 0; i < 32; i++) {
                assertEquals((byte) i, MemoryUtilities.memGetByte(address + 4 + i));
            }
        } finally {
            MemoryUtilities.nmemFree(address);
        }
    }

    @Test
    void bufferCopyAndSetVariantsWork() {
        ByteBuffer source = MemoryUtilities.memAlloc(16);
        ByteBuffer target = MemoryUtilities.memAlloc(16);
        try {
            MemoryUtilities.memSet(source, 0x11);
            MemoryUtilities.memCopy(source, target);
            for (int i = 0; i < 16; i++) {
                assertEquals((byte) 0x11, target.get(i));
            }
            IntBuffer ints = MemoryUtilities.memAllocInt(4);
            try {
                MemoryUtilities.memSet(ints, 0x22);
                assertEquals((byte) 0x22, MemoryUtilities.memGetByte(MemoryUtilities.memAddress(ints)));
            } finally {
                MemoryUtilities.memFree(ints);
            }
        } finally {
            MemoryUtilities.memFree(source);
            MemoryUtilities.memFree(target);
        }
    }

    @Test
    void textCodecsRoundTrip() {
        ByteBuffer ascii = MemoryUtilities.memASCII("Facet-123", true);
        try {
            // The address form decodes up to the null terminator; the buffer form decodes
            // remaining() bytes verbatim (the legacy contract of both overloads).
            assertEquals("Facet-123", MemoryUtilities.memASCII(MemoryUtilities.memAddress(ascii)));
            assertEquals(9, MemoryUtilities.memByteBufferNT1(MemoryUtilities.memAddress(ascii)).capacity());
        } finally {
            MemoryUtilities.memFree(ascii);
        }

        String japanese = "影パック互換";
        ByteBuffer utf8 = MemoryUtilities.memUTF8(japanese, true);
        try {
            // The address forms decode up to the null terminator (the buffer forms decode
            // remaining() bytes verbatim, terminator included, as in the legacy contract).
            assertEquals(japanese, MemoryUtilities.memUTF8(MemoryUtilities.memAddress(utf8)));
        } finally {
            MemoryUtilities.memFree(utf8);
        }

        ByteBuffer utf16 = MemoryUtilities.memUTF16(japanese, true);
        try {
            assertEquals(japanese, MemoryUtilities.memUTF16(MemoryUtilities.memAddress(utf16)));
        } finally {
            MemoryUtilities.memFree(utf16);
        }
    }

    @Test
    void pageSizeIsAPowerOfTwo() {
        int pageSize = MemoryUtilities.PAGE_SIZE;
        assertTrue(0 < pageSize);
        assertEquals(0, pageSize & (pageSize - 1));
    }
}
