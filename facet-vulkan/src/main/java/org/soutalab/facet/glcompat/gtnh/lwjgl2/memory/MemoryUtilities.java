/*
 * Copyright LWJGL. All rights reserved. License terms: https://www.lwjgl.org/license
 */
package org.soutalab.facet.glcompat.gtnh.lwjgl2.memory;
/*
 * Minimal subset carried into facet from GTNHLib (LGPL-3.0),
 * GTNewHorizons/GTNHLib, as vendored by Actinium-Dev/Actinium @ ce77eed9.
 * Only the types the converted GLSM front references are carried; the library
 * as a whole is NOT imported. See THIRD_PARTY_NOTICES.md.
 */


import static org.soutalab.facet.glcompat.gtnh.lwjgl2.memory.Pointer.BITS32;
import static org.soutalab.facet.glcompat.gtnh.lwjgl2.memory.Pointer.BITS64;
import static org.soutalab.facet.glcompat.gtnh.lwjgl2.memory.Pointer.CLONG_SIZE;
import static org.soutalab.facet.glcompat.gtnh.lwjgl2.memory.Pointer.POINTER_SHIFT;
import static java.lang.Character.isHighSurrogate;
import static java.lang.Character.toCodePoint;
import static java.lang.Math.min;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.Buffer;
import java.nio.BufferOverflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.CharBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.ShortBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.PointerBuffer;

/**
 * This class provides functionality for managing native memory.
 *
 * <p>
 * All methods in this class are implemented on the Foreign Function &amp; Memory API ({@link MemorySegment}). Raw
 * addresses are reinterpreted as native segments, allocations are backed by per-allocation {@link Arena} instances
 * tracked by address, and buffer views are created through the public {@link MemorySegment#asByteBuffer()} and
 * {@link Buffer} view operations, so no {@code sun.misc.Unsafe} access is required.
 * </p>
 *
 * <p>
 * Method names in this class are prefixed with {@code mem} to avoid ambiguities when used with static imports.
 * </p>
 *
 * <h3>Text encoding/decoding</h3>
 *
 * Three codecs are available, each with a different postfix:
 * <ul>
 * <li>UTF16 - Direct mapping of 2 bytes to Java char and vice versa</li>
 * <li>UTF8 - custom UTF-8 codec without intermediate allocations</li>
 * <li>ASCII - Not the original 7bit ASCII, but any character set with a single byte encoding (ISO 8859-1, Windows-1252,
 * etc.)</li>
 * </ul>
 *
 * <p>
 * The codec implementations do no codepoint validation, for improved performance. Therefore, if malformed input or
 * unmappable characters are expected, the JDK {@link CharsetEncoder}/{@link CharsetDecoder} classes should be used
 * instead. Methods in bindings that accept/return {@code CharSequence}/{@code String} also support {@code ByteBuffer},
 * so custom codecs can be used if necessary.
 * </p>
 */
public final class MemoryUtilities {

    /**
     * Returns true if the specified integer {@code value} is a power-of-two number.
     *
     * @param value the value to test
     *
     * @return true if the value if a power-of-two number.
     */
    public static boolean mathIsPoT(int value) {
        return Integer.bitCount(value) == 1;
    }

    /**
     * Rounds the specified integer {@code value} up to the next power-of-two number. The returned value will be equal
     * to {@code value} if it already is a power-of-two number.
     *
     * @param value the value to round-up. Must be a number between {@code 1} and <code>1 &lt;&lt; 30</code>.
     *
     * @return the power-of-two rounded value
     */
    public static int mathRoundPoT(int value) {
        return 1 << (32 - Integer.numberOfLeadingZeros(value - 1));
    }

    public static boolean mathHasZeroByte(int value) {
        return ((value - 0x01010101) & ~value & 0x80808080) != 0;
    }

    public static boolean mathHasZeroByte(long value) {
        return ((value - 0x0101010101010101L) & ~value & 0x8080808080808080L) != 0L;
    }

    public static boolean mathHasZeroShort(int value) {
        return ((value - 0x00010001) & ~value & 0x80008000) != 0;
    }

    public static boolean mathHasZeroShort(long value) {
        return ((value - 0x0001000100010001L) & ~value & 0x8000800080008000L) != 0L;
    }

    /** Alias for the null pointer address. */
    public static final long NULL = 0L;

    /** The memory page size, in bytes. This value is always a power-of-two. */
    public static final int PAGE_SIZE;

    /** The cache-line size, in bytes. This value is always a power-of-two. */
    public static final int CACHE_LINE_SIZE;

    static final int ARRAY_TLC_SIZE = 8192;

    static final ThreadLocal<byte[]> ARRAY_TLC_BYTE = ThreadLocal.withInitial(() -> new byte[ARRAY_TLC_SIZE]);
    static final ThreadLocal<char[]> ARRAY_TLC_CHAR = ThreadLocal.withInitial(() -> new char[ARRAY_TLC_SIZE]);

    static final ByteOrder NATIVE_ORDER = ByteOrder.nativeOrder();

    static {
        PAGE_SIZE = queryPageSize();
        CACHE_LINE_SIZE = 64;
    }

    /**
     * Returns the operating system memory page size. {@code sun.misc.Unsafe.pageSize()} is not part of the JEP 471
     * memory-access deprecations, but the Unsafe instance itself is gone from this class, so the value is read from
     * the C library's {@code getpagesize()} through an FFM downcall. Where that symbol does not exist (Windows), the
     * page size is 4096 on every supported architecture, which is also the fallback for any lookup failure.
     */
    private static int queryPageSize() {
        try {
            Linker linker = Linker.nativeLinker();
            MemorySegment getpagesize = linker.defaultLookup().find("getpagesize").orElse(null);
            if (getpagesize != null) {
                MethodHandle handle = linker.downcallHandle(
                        getpagesize, FunctionDescriptor.of(ValueLayout.JAVA_INT));
                int pageSize = (int) handle.invokeExact();
                if (0 < pageSize && (pageSize & (pageSize - 1)) == 0) {
                    return pageSize;
                }
            }
        } catch (Throwable ignored) {
            // Fall through to the architectural constant below.
        }
        return 4096;
    }

    /**
     * Reinterprets the raw native address as a native memory segment of the given byte size. The returned segment is
     * not attached to any lifetime: the memory it covers stays owned by whoever allocated it, exactly as with the raw
     * pointer access this replaces.
     */
    private static MemorySegment rawSegment(long address, long byteSize) {
        return MemorySegment.ofAddress(address).reinterpret(byteSize);
    }

    /**
     * Returns the base address of the specified buffer, or 0 for heap buffers (which have no native address).
     *
     * <p>
     * {@link MemorySegment#ofBuffer} models the buffer's remaining window {@code [position, limit)}, so the
     * segment's address is the base address shifted by the current position; the shift is subtracted back out here.
     * </p>
     */
    private static long baseAddress(Buffer buffer) {
        if (!buffer.isDirect()) {
            return 0L;
        }
        int elementSize;
        if (buffer instanceof ByteBuffer) {
            elementSize = 1;
        } else if (buffer instanceof ShortBuffer || buffer instanceof CharBuffer) {
            elementSize = 2;
        } else if (buffer instanceof IntBuffer || buffer instanceof FloatBuffer) {
            elementSize = 4;
        } else if (buffer instanceof LongBuffer || buffer instanceof DoubleBuffer) {
            elementSize = 8;
        } else {
            return MemorySegment.ofBuffer(buffer).address();
        }
        return MemorySegment.ofBuffer(buffer).address() - (long) buffer.position() * elementSize;
    }

    private static final StdlibAllocator ALLOC = new StdlibAllocator();

    /**
     * The standard C allocator contract (malloc/calloc/realloc/free over raw addresses), backed by FFM arenas. Each
     * allocation lives in its own shared {@link Arena}, registered by base address so that {@code free} and
     * {@code realloc} can find it from the raw pointer alone, mirroring the C semantics this class exposes. Arena
     * segments are zero-initialized on allocation, which is why {@code calloc} needs no explicit fill.
     */
    private static final class StdlibAllocator implements MemoryAllocator {

        /** Alignment of every allocation, matching the malloc guarantee on 64-bit platforms. */
        private static final long ALLOCATION_ALIGNMENT = 16L;

        private record Allocation(Arena arena, MemorySegment segment) {}

        private final ConcurrentHashMap<Long, Allocation> live = new ConcurrentHashMap<>();

        @Override
        public long malloc(long size) {
            Allocation allocation = allocate(size);
            return allocation == null ? NULL : allocation.segment().address();
        }

        private Allocation allocate(long size) {
            Arena arena = Arena.ofShared();
            MemorySegment segment;
            try {
                segment = arena.allocate(Math.max(size, 1L), ALLOCATION_ALIGNMENT);
            } catch (Throwable t) {
                try {
                    arena.close();
                } catch (Throwable ignored) {}
                return null;
            }
            Allocation allocation = new Allocation(arena, segment);
            live.put(segment.address(), allocation);
            return allocation;
        }

        @Override
        public long calloc(long num, long size) {
            final long totalSize = Math.multiplyExact(num, size);
            return malloc(totalSize);
        }

        @Override
        public long realloc(long ptr, long size) {
            if (ptr == NULL) {
                return malloc(size);
            }
            if (size == 0L) {
                free(ptr);
                return NULL;
            }
            Allocation old = live.get(ptr);
            if (old == null) {
                throw new IllegalArgumentException("Pointer was not allocated by this allocator: " + ptr);
            }
            Allocation fresh = allocate(size);
            if (fresh == null) {
                return NULL;
            }
            MemorySegment.copy(
                    old.segment(), 0L, fresh.segment(), 0L, Math.min(old.segment().byteSize(), size));
            free(ptr);
            return fresh.segment().address();
        }

        @Override
        public void free(long ptr) {
            if (ptr == NULL) {
                return;
            }
            Allocation allocation = live.remove(ptr);
            if (allocation != null) {
                allocation.arena().close();
            }
        }
    }

    private MemoryUtilities() {}

    /*
     * ------------------------------------- ------------------------------------- EXPLICIT MEMORY MANAGEMENT API
     * ------------------------------------- -------------------------------------
     */

    /**
     * The interface implemented by the memory allocator used by the explicit memory management API ({@link #memAlloc},
     * {@link #memFree}, etc).
     */
    public interface MemoryAllocator {

        /** Called by {@link MemoryUtilities#memAlloc}. */
        long malloc(long size);

        /** Called by {@link MemoryUtilities#memCalloc}. */
        long calloc(long num, long size);

        /** Called by {@link MemoryUtilities#memRealloc}. */
        long realloc(long ptr, long size);

        /** Called by {@link MemoryUtilities#memFree}. */
        void free(long ptr);
    }

    /**
     * Returns the {@link MemoryAllocator} instance used internally by the explicit memory management API
     * ({@link #memAlloc}, {@link #memFree}, etc).
     *
     * <p>
     * Allocations made through the returned instance will not be tracked for memory leaks, even if is enabled. This can
     * be useful for {@code static final} allocations that live throughout the application's lifetime and will never be
     * freed until the process is terminated. Normally such allocations would be reported as memory leaks by the debug
     * allocator.
     * </p>
     *
     * <p>
     * The expectation is that this method will rarely be used, so it does not have the {@code mem} prefix to avoid
     * pollution of auto-complete lists.
     * </p>
     *
     * @return the {@link MemoryAllocator} instance
     */
    public static MemoryAllocator getAllocator() {
        return ALLOC;
    }

    /**
     * Returns the {@link MemoryAllocator} instance used internally by the explicit memory management API
     * ({@link #memAlloc}, {@link #memFree}, etc).
     *
     * @param tracked whether allocations will be tracked for memory leaks, if is enabled.
     *
     * @return the {@link MemoryAllocator} instance
     */
    public static MemoryAllocator getAllocator(boolean tracked) {
        return ALLOC;
    }

    // --- [ memAlloc ] ---

    /**
     * Unsafe version of {@link #memAlloc}. May return {@link #NULL} if {@code size} is zero or the allocation failed.
     */
    public static long nmemAlloc(long size) {
        return ALLOC.malloc(size);
    }

    /**
     * Unsafe version of {@link #memAlloc} that checks the returned pointer.
     *
     * @return a pointer to the memory block allocated by the function on success. This pointer will never be
     *         {@link #NULL}, even if {@code size} is zero.
     *
     * @throws OutOfMemoryError if the function failed to allocate the requested block of memory
     */
    public static long nmemAllocChecked(long size) {
        long address = nmemAlloc(size != 0 ? size : 1L);
        if (address == NULL) {
            throw new OutOfMemoryError();
        }
        return address;
    }

    private static long getAllocationSize(int elements, int elementShift) {
        return Integer.toUnsignedLong(elements) << elementShift;
    }

    /**
     * The standard C malloc function.
     *
     * <p>
     * Allocates a block of {@code size} bytes of memory, returning a pointer to the beginning of the block. The content
     * of the newly allocated block of memory is not initialized, remaining with indeterminate values.
     * </p>
     *
     * <p>
     * Memory allocated with this method must be freed with {@link #memFree}.
     * </p>
     *
     * @param size the size of the memory block to allocate, in bytes. If {@code size} is zero, the returned pointer
     *             shall not be dereferenced.
     *
     * @return on success, a pointer to the memory block allocated by the function
     *
     * @throws OutOfMemoryError if the function failed to allocate the requested block of memory
     */
    public static ByteBuffer memAlloc(int size) {
        return wrapBufferByte(nmemAllocChecked(size), size);
    }

    /**
     * ShortBuffer version of {@link #memAlloc}.
     *
     * @param size the number of short values to allocate.
     */
    public static ShortBuffer memAllocShort(int size) {
        return wrapBufferShort(nmemAllocChecked(getAllocationSize(size, 1)), size);
    }

    /**
     * IntBuffer version of {@link #memAlloc}.
     *
     * @param size the number of int values to allocate.
     */
    public static IntBuffer memAllocInt(int size) {
        return wrapBufferInt(nmemAllocChecked(getAllocationSize(size, 2)), size);
    }

    /**
     * FloatBuffer version of {@link #memAlloc}.
     *
     * @param size the number of float values to allocate.
     */
    public static FloatBuffer memAllocFloat(int size) {
        return wrapBufferFloat(nmemAllocChecked(getAllocationSize(size, 2)), size);
    }

    /**
     * LongBuffer version of {@link #memAlloc}.
     *
     * @param size the number of long values to allocate.
     */
    public static LongBuffer memAllocLong(int size) {
        return wrapBufferLong(nmemAllocChecked(getAllocationSize(size, 3)), size);
    }

    /**
     * DoubleBuffer version of {@link #memAlloc}.
     *
     * @param size the number of double values to allocate.
     */
    public static DoubleBuffer memAllocDouble(int size) {
        return wrapBufferDouble(nmemAllocChecked(getAllocationSize(size, 3)), size);
    }

    /**
     * PointerBuffer version of {@link #memAlloc}.
     *
     * @param size the number of pointer values to allocate.
     */
    public static PointerBuffer memAllocPointer(int size) {
        return PointerBufferCompat.create(memAlloc(Math.toIntExact(getAllocationSize(size, POINTER_SHIFT))));
    }

    /** Unsafe version of {@link #memFree}. */
    public static void nmemFree(long ptr) {
        ALLOC.free(ptr);
    }

    /**
     * The standard C free function.
     *
     * <p>
     * A block of memory previously allocated by a call to {@link #memAlloc}, {@link #memCalloc} or {@link #memRealloc}
     * is deallocated, making it available again for further allocations.
     * </p>
     *
     * @param ptr pointer to a memory block previously allocated with {@link #memAlloc}, {@link #memCalloc} or
     *            {@link #memRealloc}. If {@code ptr} does not point to a block of memory allocated with the above
     *            functions, it causes undefined behavior. If {@code ptr} is a {@link #NULL} pointer, the function does
     *            nothing.
     */
    public static void memFree(@Nullable Buffer ptr) {
        if (ptr != null) {
            nmemFree(memAddress0(ptr));
        }
    }

    /** {@code ByteBuffer} version of {@link #memFree(Buffer)}. */
    public static void memFree(@Nullable ByteBuffer ptr) {
        if (ptr != null) {
            nmemFree(memAddress0(ptr));
        }
    }

    /** {@code ShortBuffer} version of {@link #memFree(Buffer)}. */
    public static void memFree(@Nullable ShortBuffer ptr) {
        if (ptr != null) {
            nmemFree(memAddress0(ptr));
        }
    }

    /** {@code CharBuffer} version of {@link #memFree(Buffer)}. */
    public static void memFree(@Nullable CharBuffer ptr) {
        if (ptr != null) {
            nmemFree(memAddress0(ptr));
        }
    }

    /** {@code IntBuffer} version of {@link #memFree(Buffer)}. */
    public static void memFree(@Nullable IntBuffer ptr) {
        if (ptr != null) {
            nmemFree(memAddress0(ptr));
        }
    }

    /** {@code LongBuffer} version of {@link #memFree(Buffer)}. */
    public static void memFree(@Nullable LongBuffer ptr) {
        if (ptr != null) {
            nmemFree(memAddress0(ptr));
        }
    }

    /** {@code FloatBuffer} version of {@link #memFree(Buffer)}. */
    public static void memFree(@Nullable FloatBuffer ptr) {
        if (ptr != null) {
            nmemFree(memAddress0(ptr));
        }
    }

    /** {@code DoubleBuffer} version of {@link #memFree(Buffer)}. */
    public static void memFree(@Nullable DoubleBuffer ptr) {
        if (ptr != null) {
            nmemFree(memAddress0(ptr));
        }
    }

    // --- [ memCalloc ] ---

    /**
     * Unsafe version of {@link #memCalloc}. May return {@link #NULL} if {@code num} or {@code size} are zero or the
     * allocation failed.
     */
    public static long nmemCalloc(long num, long size) {
        return ALLOC.calloc(num, size);
    }

    /**
     * Unsafe version of {@link #memCalloc} that checks the returned pointer.
     *
     * @return a pointer to the memory block allocated by the function on success. This pointer will never be
     *         {@link #NULL}, even if {@code num} or {@code size} are zero.
     *
     * @throws OutOfMemoryError if the function failed to allocate the requested block of memory
     */
    public static long nmemCallocChecked(long num, long size) {
        if (num == 0L || size == 0L) {
            num = 1L;
            size = 1L;
        }

        long address = nmemCalloc(num, size);
        if (address == NULL) {
            throw new OutOfMemoryError();
        }
        return address;
    }

    /**
     * The standard C calloc function.
     *
     * <p>
     * Allocates a block of memory for an array of {@code num} elements, each of them {@code size} bytes long, and
     * initializes all its bits to zero. The effective result is the allocation of a zero-initialized memory block of
     * {@code (num*size)} bytes.
     * </p>
     *
     * <p>
     * Memory allocated with this method must be freed with {@link #memFree}.
     * </p>
     *
     * @param num  the number of elements to allocate.
     * @param size the size of each element. If {@code size} is zero, the return value depends on the particular library
     *             implementation (it may or may not be a null pointer), but the returned pointer shall not be
     *             dereferenced.
     *
     * @return on success, a pointer to the memory block allocated by the function
     *
     * @throws OutOfMemoryError if the function failed to allocate the requested block of memory
     */
    public static ByteBuffer memCalloc(int num, int size) {
        return wrapBufferByte(nmemCallocChecked(num, size), num * size);
    }

    /**
     * Alternative version of {@link #memCalloc}.
     *
     * @param num the number of bytes to allocate.
     */
    public static ByteBuffer memCalloc(int num) {
        return wrapBufferByte(nmemCallocChecked(num, 1), num);
    }

    /**
     * ShortBuffer version of {@link #memCalloc}.
     *
     * @param num the number of short values to allocate.
     */
    public static ShortBuffer memCallocShort(int num) {
        return wrapBufferShort(nmemCallocChecked(num, 2), num);
    }

    /**
     * IntBuffer version of {@link #memCalloc}.
     *
     * @param num the number of int values to allocate.
     */
    public static IntBuffer memCallocInt(int num) {
        return wrapBufferInt(nmemCallocChecked(num, 4), num);
    }

    /**
     * FloatBuffer version of {@link #memCalloc}.
     *
     * @param num the number of float values to allocate.
     */
    public static FloatBuffer memCallocFloat(int num) {
        return wrapBufferFloat(nmemCallocChecked(num, 4), num);
    }

    /**
     * LongBuffer version of {@link #memCalloc}.
     *
     * @param num the number of long values to allocate.
     */
    public static LongBuffer memCallocLong(int num) {
        return wrapBufferLong(nmemCallocChecked(num, 8), num);
    }

    /**
     * DoubleBuffer version of {@link #memCalloc}.
     *
     * @param num the number of double values to allocate.
     */
    public static DoubleBuffer memCallocDouble(int num) {
        return wrapBufferDouble(nmemCallocChecked(num, 8), num);
    }

    /**
     * PointerBuffer version of {@link #memCalloc}.
     *
     * @param num the number of pointer values to allocate.
     */
    public static PointerBuffer memCallocPointer(int num) {
        return PointerBufferCompat.create(memCalloc(Math.toIntExact(getAllocationSize(num, POINTER_SHIFT))));
    }

    // --- [ memRealloc] ---

    /**
     * Unsafe version of {@link #memRealloc}. May return {@link #NULL} if {@code size} is zero or the allocation failed.
     */
    public static long nmemRealloc(long ptr, long size) {
        return ALLOC.realloc(ptr, size);
    }

    /**
     * Unsafe version of {@link #memRealloc} that checks the returned pointer.
     *
     * @return a pointer to the memory block reallocated by the function on success. This pointer will never be
     *         {@link #NULL}, even if {@code size} is zero.
     *
     * @throws OutOfMemoryError if the function failed to allocate the requested block of memory
     */
    public static long nmemReallocChecked(long ptr, long size) {
        long address = nmemRealloc(ptr, size != 0 ? size : 1L);
        if (address == NULL) {
            throw new OutOfMemoryError();
        }
        return address;
    }

    private static <T extends Buffer> T realloc(@Nullable T old_p, T new_p, int size) {
        if (old_p != null) {
            new_p.position(min(old_p.position(), size));
        }
        return new_p;
    }

    /**
     * The standard C realloc function.
     *
     * <p>
     * Changes the size of the memory block pointed to by {@code ptr}. The function may move the memory block to a new
     * location (whose address is returned by the function). The content of the memory block is preserved up to the
     * lesser of the new and old sizes, even if the block is moved to a new location. If the new size is larger, the
     * value of the newly allocated portion is indeterminate.
     * </p>
     *
     * <p>
     * The memory address used is always the address at the start of {@code ptr}, so the current position of {@code ptr}
     * does not need to be set to 0 for this function to work. The current position is preserved, even if the memory
     * block is moved to a new location, unless {@code size} is less than the current position in which case position
     * will be equal to capacity. The limit is set to the capacity, and the mark is discarded.
     * </p>
     *
     * @param ptr  a pointer to a memory block previously allocated with {@link #memAlloc}, {@link #memCalloc} or
     *             {@link #memRealloc}. Alternatively, this can be a {@link #NULL} pointer, in which case a new block is
     *             allocated (as if {@link #memAlloc} was called).
     * @param size the new size for the memory block, in bytes.
     *
     * @return a pointer to the reallocated memory block, which may be either the same as {@code ptr} or a new location
     *
     * @throws OutOfMemoryError if the function failed to allocate the requested block of memory. The memory block
     *                          pointed to by argument {@code ptr} is not deallocated (it is still valid, and with its
     *                          contents unchanged).
     */
    public static ByteBuffer memRealloc(@Nullable ByteBuffer ptr, int size) {
        return realloc(
                ptr,
                memByteBuffer(nmemReallocChecked(ptr == null ? NULL : memAddress0(ptr), size), size),
                size);
    }

    /**
     * ShortBuffer version of {@link #memRealloc}.
     *
     * @param size the number of short values to allocate.
     */
    public static ShortBuffer memRealloc(@Nullable ShortBuffer ptr, int size) {
        return realloc(
                ptr,
                memShortBuffer(
                        nmemReallocChecked(
                                ptr == null ? NULL : memAddress0(ptr),
                                getAllocationSize(size, 1)),
                        size),
                size);
    }

    /**
     * IntBuffer version of {@link #memRealloc}.
     *
     * @param size the number of int values to allocate.
     */
    public static IntBuffer memRealloc(@Nullable IntBuffer ptr, int size) {
        return realloc(
                ptr,
                memIntBuffer(
                        nmemReallocChecked(
                                ptr == null ? NULL : memAddress0(ptr),
                                getAllocationSize(size, 2)),
                        size),
                size);
    }

    /**
     * LongBuffer version of {@link #memRealloc}.
     *
     * @param size the number of long values to allocate.
     */
    public static LongBuffer memRealloc(@Nullable LongBuffer ptr, int size) {
        return realloc(
                ptr,
                memLongBuffer(
                        nmemReallocChecked(
                                ptr == null ? NULL : memAddress0(ptr),
                                getAllocationSize(size, 3)),
                        size),
                size);
    }

    /**
     * FloatBuffer version of {@link #memRealloc}.
     *
     * @param size the number of float values to allocate.
     */
    public static FloatBuffer memRealloc(@Nullable FloatBuffer ptr, int size) {
        return realloc(
                ptr,
                memFloatBuffer(
                        nmemReallocChecked(
                                ptr == null ? NULL : memAddress0(ptr),
                                getAllocationSize(size, 2)),
                        size),
                size);
    }

    /**
     * DoubleBuffer version of {@link #memRealloc}.
     *
     * @param size the number of double values to allocate.
     */
    public static DoubleBuffer memRealloc(@Nullable DoubleBuffer ptr, int size) {
        return realloc(
                ptr,
                memDoubleBuffer(
                        nmemReallocChecked(
                                ptr == null ? NULL : memAddress0(ptr),
                                getAllocationSize(size, 3)),
                        size),
                size);
    }

    /**
     * PointerBuffer version of {@link #memRealloc}.
     *
     * @param size the number of pointer values to allocate.
     */
    public static PointerBuffer memRealloc(@Nullable PointerBuffer ptr, int size) {
        // return PointerBufferCompat.create(memCalloc(Math.toIntExact(getAllocationSize(num, POINTER_SHIFT))));

        PointerBuffer buffer = memPointerBuffer(
                nmemReallocChecked(ptr == null ? NULL : memAddress(ptr), getAllocationSize(size, POINTER_SHIFT)),
                size);
        if (ptr != null) {
            buffer.position(min(ptr.position(), size));
        }
        return buffer;
    }

    /*
     * ------------------------------------- ------------------------------------- BUFFER MANAGEMENT API
     * ------------------------------------- -------------------------------------
     */

    // --- [ memAddress0 ] ---

    /**
     * Returns the memory address of the specified buffer. [INTERNAL USE ONLY]
     *
     * @param buffer the buffer
     *
     * @return the memory address
     */
    public static long memAddress0(Buffer buffer) {
        return baseAddress(buffer);
    }

    /** {@code ByteBuffer} version of {@link #memAddress0(Buffer)}. */
    public static long memAddress0(ByteBuffer buffer) {
        return baseAddress(buffer);
    }

    /** {@code ShortBuffer} version of {@link #memAddress0(Buffer)}. */
    public static long memAddress0(ShortBuffer buffer) {
        return baseAddress(buffer);
    }

    /** {@code CharBuffer} version of {@link #memAddress0(Buffer)}. */
    public static long memAddress0(CharBuffer buffer) {
        return baseAddress(buffer);
    }

    /** {@code IntBuffer} version of {@link #memAddress0(Buffer)}. */
    public static long memAddress0(IntBuffer buffer) {
        return baseAddress(buffer);
    }

    /** {@code LongBuffer} version of {@link #memAddress0(Buffer)}. */
    public static long memAddress0(LongBuffer buffer) {
        return baseAddress(buffer);
    }

    /** {@code FloatBuffer} version of {@link #memAddress0(Buffer)}. */
    public static long memAddress0(FloatBuffer buffer) {
        return baseAddress(buffer);
    }

    /** {@code DoubleBuffer} version of {@link #memAddress0(Buffer)}. */
    public static long memAddress0(DoubleBuffer buffer) {
        return baseAddress(buffer);
    }

    // --- [ Buffer address ] ---

    /**
     * Returns the memory address at the current position of the specified buffer. This is effectively a pointer value
     * that can be used in native function calls.
     *
     * @param buffer the buffer
     *
     * @return the memory address
     */
    public static long memAddress(ByteBuffer buffer) {
        return buffer.position() + memAddress0(buffer);
    }

    /**
     * Returns the memory address at the specified position of the specified buffer.
     *
     * @param buffer   the buffer
     * @param position the buffer position
     *
     * @return the memory address
     *
     * @see #memAddress(ByteBuffer)
     */
    public static long memAddress(ByteBuffer buffer, int position) {
        Objects.requireNonNull(buffer);
        return memAddress0(buffer) + Integer.toUnsignedLong(position);
    }

    private static long address(int position, int elementShift, long address) {
        return address + ((position & 0xFFFF_FFFFL) << elementShift);
    }

    /** ShortBuffer version of {@link #memAddress(ByteBuffer)}. */
    public static long memAddress(ShortBuffer buffer) {
        return address(buffer.position(), 1, memAddress0(buffer));
    }

    /** ShortBuffer version of {@link #memAddress(ByteBuffer, int)}. */
    public static long memAddress(ShortBuffer buffer, int position) {
        Objects.requireNonNull(buffer);
        return address(position, 1, memAddress0(buffer));
    }

    /** CharBuffer version of {@link #memAddress(ByteBuffer)}. */
    public static long memAddress(CharBuffer buffer) {
        return address(buffer.position(), 1, memAddress0(buffer));
    }

    /** CharBuffer version of {@link #memAddress(ByteBuffer, int)}. */
    public static long memAddress(CharBuffer buffer, int position) {
        Objects.requireNonNull(buffer);
        return address(position, 1, memAddress0(buffer));
    }

    /** IntBuffer version of {@link #memAddress(ByteBuffer)}. */
    public static long memAddress(IntBuffer buffer) {
        return address(buffer.position(), 2, memAddress0(buffer));
    }

    /** IntBuffer version of {@link #memAddress(ByteBuffer, int)}. */
    public static long memAddress(IntBuffer buffer, int position) {
        Objects.requireNonNull(buffer);
        return address(position, 2, memAddress0(buffer));
    }

    /** FloatBuffer version of {@link #memAddress(ByteBuffer)}. */
    public static long memAddress(FloatBuffer buffer) {
        return address(buffer.position(), 2, memAddress0(buffer));
    }

    /** FloatBuffer version of {@link #memAddress(ByteBuffer, int)}. */
    public static long memAddress(FloatBuffer buffer, int position) {
        Objects.requireNonNull(buffer);
        return address(position, 2, memAddress0(buffer));
    }

    /** LongBuffer version of {@link #memAddress(ByteBuffer)}. */
    public static long memAddress(LongBuffer buffer) {
        return address(buffer.position(), 3, memAddress0(buffer));
    }

    /** LongBuffer version of {@link #memAddress(ByteBuffer, int)}. */
    public static long memAddress(LongBuffer buffer, int position) {
        Objects.requireNonNull(buffer);
        return address(position, 3, memAddress0(buffer));
    }

    /** DoubleBuffer version of {@link #memAddress(ByteBuffer)}. */
    public static long memAddress(DoubleBuffer buffer) {
        return address(buffer.position(), 3, memAddress0(buffer));
    }

    /** DoubleBuffer version of {@link #memAddress(ByteBuffer, int)}. */
    public static long memAddress(DoubleBuffer buffer, int position) {
        Objects.requireNonNull(buffer);
        return address(position, 3, memAddress0(buffer));
    }

    /** PointerBuffer version of {@link #memAddress(ByteBuffer)}. */
    public static long memAddress(PointerBuffer buffer) {
        return address(buffer.position(), POINTER_SHIFT, PointerBufferCompat.baseAddress(buffer));
    }

    /** PointerBuffer version of {@link #memAddress(ByteBuffer, int)}. */
    public static long memAddress(PointerBuffer buffer, int position) {
        Objects.requireNonNull(buffer);
        return address(position, POINTER_SHIFT, PointerBufferCompat.baseAddress(buffer));
    }

    /** Polymorphic version of {@link #memAddress(ByteBuffer)}. */
    public static long memAddress(Buffer buffer) {
        int elementShift;
        if (buffer instanceof ByteBuffer) {
            elementShift = 0;
        } else if (buffer instanceof ShortBuffer || buffer instanceof CharBuffer) {
            elementShift = 1;
        } else if (buffer instanceof IntBuffer || buffer instanceof FloatBuffer) {
            elementShift = 2;
        } else {
            elementShift = 3;
        }
        return address(buffer.position(), elementShift, baseAddress(buffer));
    }

    // --- [ Buffer address - Safe ] ---

    /** Null-safe version of {@link #memAddress(ByteBuffer)}. Returns {@link #NULL} if the specified buffer is null. */
    public static long memAddressSafe(@Nullable ByteBuffer buffer) {
        return buffer == null ? NULL : memAddress0(buffer) + buffer.position();
    }

    /** ShortBuffer version of {@link #memAddressSafe(ByteBuffer)}. */
    public static long memAddressSafe(@Nullable ShortBuffer buffer) {
        return buffer == null ? NULL : address(buffer.position(), 1, memAddress0(buffer));
    }

    /** CharBuffer version of {@link #memAddressSafe(ByteBuffer)}. */
    public static long memAddressSafe(@Nullable CharBuffer buffer) {
        return buffer == null ? NULL : address(buffer.position(), 1, memAddress0(buffer));
    }

    /** IntBuffer version of {@link #memAddressSafe(ByteBuffer)}. */
    public static long memAddressSafe(@Nullable IntBuffer buffer) {
        return buffer == null ? NULL : address(buffer.position(), 2, memAddress0(buffer));
    }

    /** FloatBuffer version of {@link #memAddressSafe(ByteBuffer)}. */
    public static long memAddressSafe(@Nullable FloatBuffer buffer) {
        return buffer == null ? NULL : address(buffer.position(), 2, memAddress0(buffer));
    }

    /** LongBuffer version of {@link #memAddressSafe(ByteBuffer)}. */
    public static long memAddressSafe(@Nullable LongBuffer buffer) {
        return buffer == null ? NULL : address(buffer.position(), 3, memAddress0(buffer));
    }

    /** DoubleBuffer version of {@link #memAddressSafe(ByteBuffer)}. */
    public static long memAddressSafe(@Nullable DoubleBuffer buffer) {
        return buffer == null ? NULL : address(buffer.position(), 3, memAddress0(buffer));
    }

    /** Pointer version of {@link #memAddressSafe(ByteBuffer)}. */
    public static long memAddressSafe(@Nullable Pointer pointer) {
        return pointer == null ? NULL : pointer.address();
    }

    // --- [ Buffer allocation ] ---

    /**
     * Creates a new direct ByteBuffer that starts at the specified memory address and has the specified capacity. The
     * returned ByteBuffer instance will be set to the native {@link ByteOrder}.
     *
     * @param address  the starting memory address
     * @param capacity the buffer capacity
     *
     * @return the new ByteBuffer
     */
    public static ByteBuffer memByteBuffer(long address, int capacity) {
        if (address == 0L) {
            throw new IllegalArgumentException("Null pointer");
        }
        return wrapBufferByte(address, capacity);
    }

    /**
     * Like {@link #memByteBuffer(long, int) memByteBuffer}, but returns {@code null} if {@code address} is
     * {@link #NULL}.
     */
    public static @Nullable ByteBuffer memByteBufferSafe(long address, int capacity) {
        return address == NULL ? null : wrapBufferByte(address, capacity);
    }

    /**
     * Creates a {@link ByteBuffer} instance as a view of the specified {@link ShortBuffer} between its current position
     * and limit.
     *
     * <p>
     * This operation is the inverse of {@link ByteBuffer#asShortBuffer()}. The returned {@code ByteBuffer} instance
     * will be set to the native {@link ByteOrder}.
     * </p>
     *
     * @param buffer the source buffer
     *
     * @return the {@code ByteBuffer} view
     */
    public static ByteBuffer memByteBuffer(ShortBuffer buffer) {
        return wrapBufferByte(memAddress(buffer), buffer.remaining() << 1);
    }

    /**
     * Creates a {@link ByteBuffer} instance as a view of the specified {@link CharBuffer} between its current position
     * and limit.
     *
     * <p>
     * This operation is the inverse of {@link ByteBuffer#asCharBuffer()}. The returned {@code ByteBuffer} instance will
     * be set to the native {@link ByteOrder}.
     * </p>
     *
     * @param buffer the source buffer
     *
     * @return the {@code ByteBuffer} view
     */
    public static ByteBuffer memByteBuffer(CharBuffer buffer) {
        return wrapBufferByte(memAddress(buffer), buffer.remaining() << 1);
    }

    /**
     * Creates a {@link ByteBuffer} instance as a view of the specified {@link IntBuffer} between its current position
     * and limit.
     *
     * <p>
     * This operation is the inverse of {@link ByteBuffer#asIntBuffer()}. The returned {@code ByteBuffer} instance will
     * be set to the native {@link ByteOrder}.
     * </p>
     *
     * @param buffer the source buffer
     *
     * @return the {@code ByteBuffer} view
     */
    public static ByteBuffer memByteBuffer(IntBuffer buffer) {
        return wrapBufferByte(memAddress(buffer), buffer.remaining() << 2);
    }

    /**
     * Creates a {@link ByteBuffer} instance as a view of the specified {@link LongBuffer} between its current position
     * and limit.
     *
     * <p>
     * This operation is the inverse of {@link ByteBuffer#asLongBuffer()}. The returned {@code ByteBuffer} instance will
     * be set to the native {@link ByteOrder}.
     * </p>
     *
     * @param buffer the source buffer
     *
     * @return the {@code ByteBuffer} view
     */
    public static ByteBuffer memByteBuffer(LongBuffer buffer) {
        return wrapBufferByte(memAddress(buffer), buffer.remaining() << 3);
    }

    /**
     * Creates a {@link ByteBuffer} instance as a view of the specified {@link FloatBuffer} between its current position
     * and limit.
     *
     * <p>
     * This operation is the inverse of {@link ByteBuffer#asFloatBuffer()}. The returned {@code ByteBuffer} instance
     * will be set to the native {@link ByteOrder}.
     * </p>
     *
     * @param buffer the source buffer
     *
     * @return the {@code ByteBuffer} view
     */
    public static ByteBuffer memByteBuffer(FloatBuffer buffer) {
        return wrapBufferByte(memAddress(buffer), buffer.remaining() << 2);
    }

    /**
     * Creates a {@link ByteBuffer} instance as a view of the specified {@link DoubleBuffer} between its current
     * position and limit.
     *
     * <p>
     * This operation is the inverse of {@link ByteBuffer#asDoubleBuffer()}. The returned {@code ByteBuffer} instance
     * will be set to the native {@link ByteOrder}.
     * </p>
     *
     * @param buffer the source buffer
     *
     * @return the {@code ByteBuffer} view
     */
    public static ByteBuffer memByteBuffer(DoubleBuffer buffer) {
        return wrapBufferByte(memAddress(buffer), buffer.remaining() << 3);
    }

    /**
     * Creates a new direct ShortBuffer that starts at the specified memory address and has the specified capacity.
     *
     * <p>
     * The {@code address} specified must be aligned to 2 bytes. If not, use
     * {@code memByteBuffer(address, capacity * 2).asShortBuffer()}.
     * </p>
     *
     * @param address  the starting memory address
     * @param capacity the buffer capacity
     *
     * @return the new ShortBuffer
     */
    public static ShortBuffer memShortBuffer(long address, int capacity) {
        if (address == 0L) {
            throw new IllegalArgumentException("Null pointer");
        }
        return wrapBufferShort(address, capacity);
    }

    /** Like {@link #memShortBuffer}, but returns {@code null} if {@code address} is {@link #NULL}. */
    public static @Nullable ShortBuffer memShortBufferSafe(long address, int capacity) {
        return address == NULL ? null : wrapBufferShort(address, capacity);
    }

    /**
     * Creates a new direct CharBuffer that starts at the specified memory address and has the specified capacity.
     *
     * <p>
     * The {@code address} specified must be aligned to 2 bytes. If not, use
     * {@code memByteBuffer(address, capacity * 2).asCharBuffer()}.
     * </p>
     *
     * @param address  the starting memory address
     * @param capacity the buffer capacity
     *
     * @return the new CharBuffer
     */
    public static CharBuffer memCharBuffer(long address, int capacity) {
        if (address == 0L) {
            throw new IllegalArgumentException("Null pointer");
        }
        return wrapBufferChar(address, capacity);
    }

    /** Like {@link #memCharBuffer}, but returns {@code null} if {@code address} is {@link #NULL}. */
    public static @Nullable CharBuffer memCharBufferSafe(long address, int capacity) {
        return address == NULL ? null : wrapBufferChar(address, capacity);
    }

    /**
     * Creates a new direct IntBuffer that starts at the specified memory address and has the specified capacity.
     *
     * <p>
     * The {@code address} specified must be aligned to 4 bytes. If not, use
     * {@code memByteBuffer(address, capacity * 4).asIntBuffer()}.
     * </p>
     *
     * @param address  the starting memory address
     * @param capacity the buffer capacity
     *
     * @return the new IntBuffer
     */
    public static IntBuffer memIntBuffer(long address, int capacity) {
        if (address == 0L) {
            throw new IllegalArgumentException("Null pointer");
        }
        return wrapBufferInt(address, capacity);
    }

    /** Like {@link #memIntBuffer}, but returns {@code null} if {@code address} is {@link #NULL}. */
    public static @Nullable IntBuffer memIntBufferSafe(long address, int capacity) {
        return address == NULL ? null : wrapBufferInt(address, capacity);
    }

    /**
     * Creates a new direct LongBuffer that starts at the specified memory address and has the specified capacity.
     *
     * <p>
     * The {@code address} specified must be aligned to 8 bytes. If not, use
     * {@code memByteBuffer(address, capacity * 8).asLongBuffer()}.
     * </p>
     *
     * @param address  the starting memory address
     * @param capacity the buffer capacity
     *
     * @return the new LongBuffer
     */
    public static LongBuffer memLongBuffer(long address, int capacity) {
        if (address == 0L) {
            throw new IllegalArgumentException("Null pointer");
        }
        return wrapBufferLong(address, capacity);
    }

    /** Like {@link #memLongBuffer}, but returns {@code null} if {@code address} is {@link #NULL}. */
    public static @Nullable LongBuffer memLongBufferSafe(long address, int capacity) {
        return address == NULL ? null : wrapBufferLong(address, capacity);
    }

    /**
     * Creates a new direct FloatBuffer that starts at the specified memory address and has the specified capacity.
     *
     * <p>
     * The {@code address} specified must be aligned to 4 bytes. If not, use
     * {@code memByteBuffer(address, capacity * 4).asFloatBuffer()}.
     * </p>
     *
     * @param address  the starting memory address
     * @param capacity the buffer capacity
     *
     * @return the new FloatBuffer
     */
    public static FloatBuffer memFloatBuffer(long address, int capacity) {
        if (address == 0L) {
            throw new IllegalArgumentException("Null pointer");
        }
        return wrapBufferFloat(address, capacity);
    }

    /** Like {@link #memFloatBuffer}, but returns {@code null} if {@code address} is {@link #NULL}. */
    public static @Nullable FloatBuffer memFloatBufferSafe(long address, int capacity) {
        return address == NULL ? null : wrapBufferFloat(address, capacity);
    }

    /**
     * Creates a new direct DoubleBuffer that starts at the specified memory address and has the specified capacity.
     *
     * <p>
     * The {@code address} specified must be aligned to 8 bytes. If not, use
     * {@code memByteBuffer(address, capacity * 8).asDoubleBuffer()}.
     * </p>
     *
     * @param address  the starting memory address
     * @param capacity the buffer capacity
     *
     * @return the new DoubleBuffer
     */
    public static DoubleBuffer memDoubleBuffer(long address, int capacity) {
        if (address == 0L) {
            throw new IllegalArgumentException("Null pointer");
        }
        return wrapBufferDouble(address, capacity);
    }

    /** Like {@link #memDoubleBuffer}, but returns {@code null} if {@code address} is {@link #NULL}. */
    public static @Nullable DoubleBuffer memDoubleBufferSafe(long address, int capacity) {
        return address == NULL ? null : wrapBufferDouble(address, capacity);
    }

    /**
     * Creates a new PointerBuffer that starts at the specified memory address and has the specified capacity.
     *
     * <p>
     * The {@code address} specified must be aligned to the pointer size. If not, use
     * {@code PointerBuffer.create(memByteBuffer(address, capacity *
     * POINTER_SIZE))}.
     * </p>
     *
     * @param address  the starting memory address
     * @param capacity the buffer capacity
     *
     * @return the new PointerBuffer
     */
    public static PointerBuffer memPointerBuffer(long address, int capacity) {
        if (address == 0L) {
            throw new IllegalArgumentException("Null pointer");
        }
        return PointerBufferCompat.create(memByteBuffer(address, capacity));
    }

    /** Like {@link #memPointerBuffer}, but returns {@code null} if {@code address} is {@link #NULL}. */
    public static @Nullable PointerBuffer memPointerBufferSafe(long address, int capacity) {
        return address == NULL ? null : PointerBufferCompat.create(memByteBuffer(address, capacity));
    }

    // --- [ Buffer duplication ] ---

    /**
     * Duplicates the specified buffer. The returned buffer will have the same {@link ByteOrder} as the source buffer.
     *
     * <p>
     * This method should be preferred over {@link ByteBuffer#duplicate} because it has a much shorter call chain. Long
     * call chains may fail to inline due to JVM limits, disabling important optimizations (e.g. scalar replacement via
     * Escape Analysis).
     * </p>
     *
     * @param buffer the buffer to duplicate
     *
     * @return the duplicated buffer
     */
    public static ByteBuffer memDuplicate(ByteBuffer buffer) {
        // Buffer.duplicate() resets the byte order to BIG_ENDIAN; the duplicated buffer must keep the source order.
        return buffer.duplicate().order(buffer.order());
    }

    /**
     * Duplicates the specified buffer.
     *
     * <p>
     * This method should be preferred over {@link ShortBuffer#duplicate} because it has a much shorter call chain. Long
     * call chains may fail to inline due to JVM limits, disabling important optimizations (e.g. scalar replacement via
     * Escape Analysis).
     * </p>
     *
     * @param buffer the buffer to duplicate
     *
     * @return the duplicated buffer
     */
    public static ShortBuffer memDuplicate(ShortBuffer buffer) {
        return buffer.duplicate();
    }

    /**
     * Duplicates the specified buffer.
     *
     * <p>
     * This method should be preferred over {@link CharBuffer#duplicate} because it has a much shorter call chain. Long
     * call chains may fail to inline due to JVM limits, disabling important optimizations (e.g. scalar replacement via
     * Escape Analysis).
     * </p>
     *
     * @param buffer the buffer to duplicate
     *
     * @return the duplicated buffer
     */
    public static CharBuffer memDuplicate(CharBuffer buffer) {
        return buffer.duplicate();
    }

    /**
     * Duplicates the specified buffer.
     *
     * <p>
     * This method should be preferred over {@link IntBuffer#duplicate} because it has a much shorter call chain. Long
     * call chains may fail to inline due to JVM limits, disabling important optimizations (e.g. scalar replacement via
     * Escape Analysis).
     * </p>
     *
     * @param buffer the buffer to duplicate
     *
     * @return the duplicated buffer
     */
    public static IntBuffer memDuplicate(IntBuffer buffer) {
        return buffer.duplicate();
    }

    /**
     * Duplicates the specified buffer.
     *
     * <p>
     * This method should be preferred over {@link LongBuffer#duplicate} because it has a much shorter call chain. Long
     * call chains may fail to inline due to JVM limits, disabling important optimizations (e.g. scalar replacement via
     * Escape Analysis).
     * </p>
     *
     * @param buffer the buffer to duplicate
     *
     * @return the duplicated buffer
     */
    public static LongBuffer memDuplicate(LongBuffer buffer) {
        return buffer.duplicate();
    }

    /**
     * Duplicates the specified buffer.
     *
     * <p>
     * This method should be preferred over {@link FloatBuffer#duplicate} because it has a much shorter call chain. Long
     * call chains may fail to inline due to JVM limits, disabling important optimizations (e.g. scalar replacement via
     * Escape Analysis).
     * </p>
     *
     * @param buffer the buffer to duplicate
     *
     * @return the duplicated buffer
     */
    public static FloatBuffer memDuplicate(FloatBuffer buffer) {
        return buffer.duplicate();
    }

    /**
     * Duplicates the specified buffer.
     *
     * <p>
     * This method should be preferred over {@link DoubleBuffer#duplicate} because it has a much shorter call chain.
     * Long call chains may fail to inline due to JVM limits, disabling important optimizations (e.g. scalar replacement
     * via Escape Analysis).
     * </p>
     *
     * @param buffer the buffer to duplicate
     *
     * @return the duplicated buffer
     */
    public static DoubleBuffer memDuplicate(DoubleBuffer buffer) {
        return buffer.duplicate();
    }

    // --- [ Buffer slicing ] ---

    /**
     * Slices the specified buffer. The returned buffer will have the same {@link ByteOrder} as the source buffer.
     *
     * <p>
     * This method should be preferred over {@link ByteBuffer#slice} because it has a much shorter call chain. Long call
     * chains may fail to inline due to JVM limits, disabling important optimizations (e.g. scalar replacement via
     * Escape Analysis).
     * </p>
     *
     * @param buffer the buffer to slice
     *
     * @return the sliced buffer
     */
    public static ByteBuffer memSlice(ByteBuffer buffer) {
        return buffer.slice().order(buffer.order());
    }

    /**
     * Slices the specified buffer.
     *
     * <p>
     * This method should be preferred over {@link ShortBuffer#slice} because it has a much shorter call chain. Long
     * call chains may fail to inline due to JVM limits, disabling important optimizations (e.g. scalar replacement via
     * Escape Analysis).
     * </p>
     *
     * @param buffer the buffer to slice
     *
     * @return the sliced buffer
     */
    public static ShortBuffer memSlice(ShortBuffer buffer) {
        return buffer.slice();
    }

    /**
     * Slices the specified buffer.
     *
     * <p>
     * This method should be preferred over {@link CharBuffer#slice} because it has a much shorter call chain. Long call
     * chains may fail to inline due to JVM limits, disabling important optimizations (e.g. scalar replacement via
     * Escape Analysis).
     * </p>
     *
     * @param buffer the buffer to slice
     *
     * @return the sliced buffer
     */
    public static CharBuffer memSlice(CharBuffer buffer) {
        return buffer.slice();
    }

    /**
     * Slices the specified buffer.
     *
     * <p>
     * This method should be preferred over {@link IntBuffer#slice} because it has a much shorter call chain. Long call
     * chains may fail to inline due to JVM limits, disabling important optimizations (e.g. scalar replacement via
     * Escape Analysis).
     * </p>
     *
     * @param buffer the buffer to slice
     *
     * @return the sliced buffer
     */
    public static IntBuffer memSlice(IntBuffer buffer) {
        return buffer.slice();
    }

    /**
     * Slices the specified buffer.
     *
     * <p>
     * This method should be preferred over {@link LongBuffer#slice} because it has a much shorter call chain. Long call
     * chains may fail to inline due to JVM limits, disabling important optimizations (e.g. scalar replacement via
     * Escape Analysis).
     * </p>
     *
     * @param buffer the buffer to slice
     *
     * @return the sliced buffer
     */
    public static LongBuffer memSlice(LongBuffer buffer) {
        return buffer.slice();
    }

    /**
     * Slices the specified buffer.
     *
     * <p>
     * This method should be preferred over {@link FloatBuffer#slice} because it has a much shorter call chain. Long
     * call chains may fail to inline due to JVM limits, disabling important optimizations (e.g. scalar replacement via
     * Escape Analysis).
     * </p>
     *
     * @param buffer the buffer to slice
     *
     * @return the sliced buffer
     */
    public static FloatBuffer memSlice(FloatBuffer buffer) {
        return buffer.slice();
    }

    /**
     * Slices the specified buffer.
     *
     * <p>
     * This method should be preferred over {@link DoubleBuffer#slice} because it has a much shorter call chain. Long
     * call chains may fail to inline due to JVM limits, disabling important optimizations (e.g. scalar replacement via
     * Escape Analysis).
     * </p>
     *
     * @param buffer the buffer to slice
     *
     * @return the sliced buffer
     */
    public static DoubleBuffer memSlice(DoubleBuffer buffer) {
        return buffer.slice();
    }

    /**
     * Returns a slice of the specified buffer between {@code (buffer.position() + offset)} and
     * {@code (buffer.position() + offset + capacity)}. The returned buffer will have the same {@link ByteOrder} as the
     * original buffer.
     *
     * <p>
     * The position and limit of the original buffer are preserved after a call to this method.
     * </p>
     *
     * @param buffer   the buffer to slice
     * @param offset   the slice offset, it must be &le; {@code buffer.remaining()}
     * @param capacity the slice length, it must be &le; {@code buffer.capacity() - (buffer.position() + offset)}
     *
     * @return the sliced buffer
     */
    public static ByteBuffer memSlice(ByteBuffer buffer, int offset, int capacity) {
        int position = buffer.position() + offset;
        if (offset < 0 || buffer.limit() < position) {
            throw new IllegalArgumentException();
        }
        if (capacity < 0 || buffer.capacity() - position < capacity) {
            throw new IllegalArgumentException();
        }
        ByteBuffer duplicate = buffer.duplicate();
        duplicate.position(position);
        duplicate.limit(position + capacity);
        return duplicate.slice().order(buffer.order());
    }

    /**
     * Returns a slice of the specified buffer between {@code (buffer.position() + offset)} and
     * {@code (buffer.position() + offset + capacity)}.
     *
     * <p>
     * The position and limit of the original buffer are preserved after a call to this method.
     * </p>
     *
     * @param buffer   the buffer to slice
     * @param offset   the slice offset, it must be &le; {@code buffer.remaining()}
     * @param capacity the slice length, it must be &le; {@code buffer.capacity() - (buffer.position() + offset)}
     *
     * @return the sliced buffer
     */
    public static ShortBuffer memSlice(ShortBuffer buffer, int offset, int capacity) {
        int position = buffer.position() + offset;
        if (offset < 0 || buffer.limit() < position) {
            throw new IllegalArgumentException();
        }
        if (capacity < 0 || buffer.capacity() - position < capacity) {
            throw new IllegalArgumentException();
        }
        ShortBuffer duplicate = buffer.duplicate();
        duplicate.position(position);
        duplicate.limit(position + capacity);
        return duplicate.slice();
    }

    /**
     * Returns a slice of the specified buffer between {@code (buffer.position() + offset)} and
     * {@code (buffer.position() + offset + capacity)}.
     *
     * <p>
     * The position and limit of the original buffer are preserved after a call to this method.
     * </p>
     *
     * @param buffer   the buffer to slice
     * @param offset   the slice offset, it must be &le; {@code buffer.remaining()}
     * @param capacity the slice length, it must be &le; {@code buffer.capacity() - (buffer.position() + offset)}
     *
     * @return the sliced buffer
     */
    public static CharBuffer memSlice(CharBuffer buffer, int offset, int capacity) {
        int position = buffer.position() + offset;
        if (offset < 0 || buffer.limit() < position) {
            throw new IllegalArgumentException();
        }
        if (capacity < 0 || buffer.capacity() - position < capacity) {
            throw new IllegalArgumentException();
        }
        CharBuffer duplicate = buffer.duplicate();
        duplicate.position(position);
        duplicate.limit(position + capacity);
        return duplicate.slice();
    }

    /**
     * Returns a slice of the specified buffer between {@code (buffer.position() + offset)} and
     * {@code (buffer.position() + offset + capacity)}.
     *
     * <p>
     * The position and limit of the original buffer are preserved after a call to this method.
     * </p>
     *
     * @param buffer   the buffer to slice
     * @param offset   the slice offset, it must be &le; {@code buffer.remaining()}
     * @param capacity the slice length, it must be &le; {@code buffer.capacity() - (buffer.position() + offset)}
     *
     * @return the sliced buffer
     */
    public static IntBuffer memSlice(IntBuffer buffer, int offset, int capacity) {
        int position = buffer.position() + offset;
        if (offset < 0 || buffer.limit() < position) {
            throw new IllegalArgumentException();
        }
        if (capacity < 0 || buffer.capacity() - position < capacity) {
            throw new IllegalArgumentException();
        }
        IntBuffer duplicate = buffer.duplicate();
        duplicate.position(position);
        duplicate.limit(position + capacity);
        return duplicate.slice();
    }

    /**
     * Returns a slice of the specified buffer between {@code (buffer.position() + offset)} and
     * {@code (buffer.position() + offset + capacity)}.
     *
     * <p>
     * The position and limit of the original buffer are preserved after a call to this method.
     * </p>
     *
     * @param buffer   the buffer to slice
     * @param offset   the slice offset, it must be &le; {@code buffer.remaining()}
     * @param capacity the slice length, it must be &le; {@code buffer.capacity() - (buffer.position() + offset)}
     *
     * @return the sliced buffer
     */
    public static LongBuffer memSlice(LongBuffer buffer, int offset, int capacity) {
        int position = buffer.position() + offset;
        if (offset < 0 || buffer.limit() < position) {
            throw new IllegalArgumentException();
        }
        if (capacity < 0 || buffer.capacity() - position < capacity) {
            throw new IllegalArgumentException();
        }
        LongBuffer duplicate = buffer.duplicate();
        duplicate.position(position);
        duplicate.limit(position + capacity);
        return duplicate.slice();
    }

    /**
     * Returns a slice of the specified buffer between {@code (buffer.position() + offset)} and
     * {@code (buffer.position() + offset + capacity)}.
     *
     * <p>
     * The position and limit of the original buffer are preserved after a call to this method.
     * </p>
     *
     * @param buffer   the buffer to slice
     * @param offset   the slice offset, it must be &le; {@code buffer.remaining()}
     * @param capacity the slice length, it must be &le; {@code buffer.capacity() - (buffer.position() + offset)}
     *
     * @return the sliced buffer
     */
    public static FloatBuffer memSlice(FloatBuffer buffer, int offset, int capacity) {
        int position = buffer.position() + offset;
        if (offset < 0 || buffer.limit() < position) {
            throw new IllegalArgumentException();
        }
        if (capacity < 0 || buffer.capacity() - position < capacity) {
            throw new IllegalArgumentException();
        }
        FloatBuffer duplicate = buffer.duplicate();
        duplicate.position(position);
        duplicate.limit(position + capacity);
        return duplicate.slice();
    }

    /**
     * Returns a slice of the specified buffer between {@code (buffer.position() + offset)} and
     * {@code (buffer.position() + offset + capacity)}.
     *
     * <p>
     * The position and limit of the original buffer are preserved after a call to this method.
     * </p>
     *
     * @param buffer   the buffer to slice
     * @param offset   the slice offset, it must be &le; {@code buffer.remaining()}
     * @param capacity the slice length, it must be &le; {@code buffer.capacity() - (buffer.position() + offset)}
     *
     * @return the sliced buffer
     */
    public static DoubleBuffer memSlice(DoubleBuffer buffer, int offset, int capacity) {
        int position = buffer.position() + offset;
        if (offset < 0 || buffer.limit() < position) {
            throw new IllegalArgumentException();
        }
        if (capacity < 0 || buffer.capacity() - position < capacity) {
            throw new IllegalArgumentException();
        }
        DoubleBuffer duplicate = buffer.duplicate();
        duplicate.position(position);
        duplicate.limit(position + capacity);
        return duplicate.slice();
    }

    // --- [ memset ] ---

    /**
     * Sets all bytes in a specified block of memory to a fixed value (usually zero).
     *
     * @param ptr   the starting memory address
     * @param value the value to set (memSet will convert it to unsigned byte)
     */
    public static void memSet(ByteBuffer ptr, int value) {
        memSet(memAddress(ptr), value, ptr.remaining());
    }

    /**
     * Sets all bytes in a specified block of memory to a fixed value (usually zero).
     *
     * @param ptr   the starting memory address
     * @param value the value to set (memSet will convert it to unsigned byte)
     */
    public static void memSet(ShortBuffer ptr, int value) {
        memSet(memAddress(ptr), value, (ptr.remaining() & 0xFFFF_FFFFL) << 1);
    }

    /**
     * Sets all bytes in a specified block of memory to a fixed value (usually zero).
     *
     * @param ptr   the starting memory address
     * @param value the value to set (memSet will convert it to unsigned byte)
     */
    public static void memSet(CharBuffer ptr, int value) {
        memSet(memAddress(ptr), value, (ptr.remaining() & 0xFFFF_FFFFL) << 1);
    }

    /**
     * Sets all bytes in a specified block of memory to a fixed value (usually zero).
     *
     * @param ptr   the starting memory address
     * @param value the value to set (memSet will convert it to unsigned byte)
     */
    public static void memSet(IntBuffer ptr, int value) {
        memSet(memAddress(ptr), value, (ptr.remaining() & 0xFFFF_FFFFL) << 2);
    }

    /**
     * Sets all bytes in a specified block of memory to a fixed value (usually zero).
     *
     * @param ptr   the starting memory address
     * @param value the value to set (memSet will convert it to unsigned byte)
     */
    public static void memSet(LongBuffer ptr, int value) {
        memSet(memAddress(ptr), value, (ptr.remaining() & 0xFFFF_FFFFL) << 3);
    }

    /**
     * Sets all bytes in a specified block of memory to a fixed value (usually zero).
     *
     * @param ptr   the starting memory address
     * @param value the value to set (memSet will convert it to unsigned byte)
     */
    public static void memSet(FloatBuffer ptr, int value) {
        memSet(memAddress(ptr), value, (ptr.remaining() & 0xFFFF_FFFFL) << 2);
    }

    /**
     * Sets all bytes in a specified block of memory to a fixed value (usually zero).
     *
     * @param ptr   the starting memory address
     * @param value the value to set (memSet will convert it to unsigned byte)
     */
    public static void memSet(DoubleBuffer ptr, int value) {
        memSet(memAddress(ptr), value, (ptr.remaining() & 0xFFFF_FFFFL) << 3);
    }

    // --- [ memcpy ] ---

    /**
     * Sets all bytes in a specified block of memory to a copy of another block.
     *
     * @param src the source memory address
     * @param dst the destination memory address
     */
    public static void memCopy(ByteBuffer src, ByteBuffer dst) {
        memCopy(memAddress(src), memAddress(dst), src.remaining());
    }

    /**
     * Sets all bytes in a specified block of memory to a copy of another block.
     *
     * @param src the source memory address
     * @param dst the destination memory address
     */
    public static void memCopy(ShortBuffer src, ShortBuffer dst) {
        memCopy(memAddress(src), memAddress(dst), (src.remaining() & 0xFFFF_FFFFL) << 1);
    }

    /**
     * Sets all bytes in a specified block of memory to a copy of another block.
     *
     * @param src the source memory address
     * @param dst the destination memory address
     */
    public static void memCopy(CharBuffer src, CharBuffer dst) {
        memCopy(memAddress(src), memAddress(dst), (src.remaining() & 0xFFFF_FFFFL) << 1);
    }

    /**
     * Sets all bytes in a specified block of memory to a copy of another block.
     *
     * @param src the source memory address
     * @param dst the destination memory address
     */
    public static void memCopy(IntBuffer src, IntBuffer dst) {
        memCopy(memAddress(src), memAddress(dst), (src.remaining() & 0xFFFF_FFFFL) << 2);
    }

    /**
     * Sets all bytes in a specified block of memory to a copy of another block.
     *
     * @param src the source memory address
     * @param dst the destination memory address
     */
    public static void memCopy(LongBuffer src, LongBuffer dst) {
        memCopy(memAddress(src), memAddress(dst), (src.remaining() & 0xFFFF_FFFFL) << 3);
    }

    /**
     * Sets all bytes in a specified block of memory to a copy of another block.
     *
     * @param src the source memory address
     * @param dst the destination memory address
     */
    public static void memCopy(FloatBuffer src, FloatBuffer dst) {
        memCopy(memAddress(src), memAddress(dst), (src.remaining() & 0xFFFF_FFFFL) << 2);
    }

    /**
     * Sets all bytes in a specified block of memory to a copy of another block.
     *
     * @param src the source memory address
     * @param dst the destination memory address
     */
    public static void memCopy(DoubleBuffer src, DoubleBuffer dst) {
        memCopy(memAddress(src), memAddress(dst), (src.remaining() & 0xFFFF_FFFFL) << 3);
    }

    /*
     * ------------------------------------- ------------------------------------- RAW MEMORY ACCESS API
     * ------------------------------------- -------------------------------------
     */

    private static final int FILL_PATTERN_32 = Integer.divideUnsigned(-1, 255);
    private static final long FILL_PATTERN_64 = Long.divideUnsigned(-1L, 255L);

    /**
     * Sets all bytes in a specified block of memory to a fixed value (usually zero).
     *
     * @param ptr   the starting memory address
     * @param value the value to set (memSet will convert it to unsigned byte)
     * @param bytes the number of bytes to set
     */
    public static void memSet(long ptr, int value, long bytes) {
        /*
         * - A bulk segment fill is slow at small sizes. - A custom Java loop is fastest at small sizes,
         * approximately up to 256 bytes. - The segment fill becomes fastest at bigger sizes, when its fixed cost
         * becomes negligible.
         */

        if (bytes < 256L) {
            int p = (int) ptr;
            if (BITS64) {
                if ((p & 7) == 0) {
                    memSet64(ptr, value, (int) bytes & 0xFF);
                    return;
                }
            } else {
                if ((p & 3) == 0) {
                    memSet32(p, value, (int) bytes & 0xFF);
                    return;
                }
            }
        }
        rawSegment(ptr, bytes).fill((byte) (value & 0xFF));
    }

    private static void memSet64(long ptr, int value, int bytes) {
        MemorySegment segment = rawSegment(ptr, bytes);
        int aligned = bytes & ~7;

        // Aligned body
        long valuel = (value & 0xFF) * FILL_PATTERN_64;
        for (int i = 0; i < aligned; i += 8) {
            segment.set(ValueLayout.JAVA_LONG_UNALIGNED, i, valuel);
        }

        // Unaligned tail
        byte valueb = (byte) (value & 0xFF);
        for (int i = aligned; i < bytes; i++) {
            segment.set(ValueLayout.JAVA_BYTE, i, valueb);
        }
    }

    private static void memSet32(int ptr, int value, int bytes) {
        MemorySegment segment = rawSegment(Integer.toUnsignedLong(ptr), bytes);
        int aligned = bytes & ~3;

        // Aligned body
        int vi = (value & 0xFF) * FILL_PATTERN_32;
        for (int i = 0; i < aligned; i += 4) {
            segment.set(ValueLayout.JAVA_INT_UNALIGNED, i, vi);
        }

        // Unaligned tail
        byte vb = (byte) (value & 0xFF);
        for (int i = aligned; i < bytes; i++) {
            segment.set(ValueLayout.JAVA_BYTE, i, vb);
        }
    }

    /**
     * Sets all bytes in a specified block of memory to a copy of another block.
     *
     * @param src   the source memory address
     * @param dst   the destination memory address
     * @param bytes the number of bytes to copy
     */
    public static void memCopy(long src, long dst, long bytes) {
        MemorySegment.copy(rawSegment(src, bytes), 0L, rawSegment(dst, bytes), 0L, bytes);
    }

    static void memCopyAligned64(long src, long dst, int bytes) {
        MemorySegment source = rawSegment(src, bytes);
        MemorySegment target = rawSegment(dst, bytes);
        int aligned = bytes & ~7;

        // Aligned body
        for (int i = 0; i < aligned; i += 8) {
            target.set(
                    ValueLayout.JAVA_LONG_UNALIGNED, i, source.get(ValueLayout.JAVA_LONG_UNALIGNED, i));
        }

        // Unaligned tail
        for (int i = aligned; i < bytes; i++) {
            target.set(ValueLayout.JAVA_BYTE, i, source.get(ValueLayout.JAVA_BYTE, i));
        }
    }

    static void memCopyAligned32(int src, int dst, int bytes) {
        MemorySegment source = rawSegment(Integer.toUnsignedLong(src), bytes);
        MemorySegment target = rawSegment(Integer.toUnsignedLong(dst), bytes);
        int aligned = bytes & ~3;

        // Aligned body
        for (int i = 0; i < aligned; i += 4) {
            target.set(ValueLayout.JAVA_INT_UNALIGNED, i, source.get(ValueLayout.JAVA_INT_UNALIGNED, i));
        }

        // Unaligned tail
        for (int i = aligned; i < bytes; i++) {
            target.set(ValueLayout.JAVA_BYTE, i, source.get(ValueLayout.JAVA_BYTE, i));
        }
    }

    public static boolean memGetBoolean(long ptr) {
        return rawSegment(ptr, 1L).get(ValueLayout.JAVA_BYTE, 0L) != 0;
    }

    public static byte memGetByte(long ptr) {
        return rawSegment(ptr, 1L).get(ValueLayout.JAVA_BYTE, 0L);
    }

    public static short memGetShort(long ptr) {
        return rawSegment(ptr, 2L).get(ValueLayout.JAVA_SHORT_UNALIGNED, 0L);
    }

    public static int memGetInt(long ptr) {
        return rawSegment(ptr, 4L).get(ValueLayout.JAVA_INT_UNALIGNED, 0L);
    }

    public static long memGetLong(long ptr) {
        return rawSegment(ptr, 8L).get(ValueLayout.JAVA_LONG_UNALIGNED, 0L);
    }

    public static float memGetFloat(long ptr) {
        return rawSegment(ptr, 4L).get(ValueLayout.JAVA_FLOAT_UNALIGNED, 0L);
    }

    public static double memGetDouble(long ptr) {
        return rawSegment(ptr, 8L).get(ValueLayout.JAVA_DOUBLE_UNALIGNED, 0L);
    }

    public static long memGetCLong(long ptr) {
        return CLONG_SIZE == 8 ? memGetLong(ptr) : memGetInt(ptr);
    }

    public static long memGetAddress(long ptr) {
        return BITS64 ? memGetLong(ptr) : memGetInt(ptr) & 0xFFFF_FFFFL;
    }

    public static void memPutByte(long ptr, byte value) {
        rawSegment(ptr, 1L).set(ValueLayout.JAVA_BYTE, 0L, value);
    }

    public static void memPutShort(long ptr, short value) {
        rawSegment(ptr, 2L).set(ValueLayout.JAVA_SHORT_UNALIGNED, 0L, value);
    }

    public static void memPutInt(long ptr, int value) {
        rawSegment(ptr, 4L).set(ValueLayout.JAVA_INT_UNALIGNED, 0L, value);
    }

    public static void memPutLong(long ptr, long value) {
        rawSegment(ptr, 8L).set(ValueLayout.JAVA_LONG_UNALIGNED, 0L, value);
    }

    public static void memPutFloat(long ptr, float value) {
        rawSegment(ptr, 4L).set(ValueLayout.JAVA_FLOAT_UNALIGNED, 0L, value);
    }

    public static void memPutDouble(long ptr, double value) {
        rawSegment(ptr, 8L).set(ValueLayout.JAVA_DOUBLE_UNALIGNED, 0L, value);
    }

    public static void memPutCLong(long ptr, long value) {
        if (CLONG_SIZE == 8) {
            memPutLong(ptr, value);
        } else {
            memPutInt(ptr, (int) value);
        }
    }

    public static void memPutAddress(long ptr, long value) {
        if (BITS64) {
            memPutLong(ptr, value);
        } else {
            memPutInt(ptr, (int) value);
        }
    }

    /*
     * ------------------------------------- ------------------------------------- JNI UTILITIES API
     * ------------------------------------- -------------------------------------
     */

    /**
     * Returns the object that the specified global reference points to.
     *
     * @param globalRef the global reference
     * @param <T>       the object type
     *
     * @return the object pointed to by {@code globalRef}
     */
    public static native <T> T memGlobalRefToObject(long globalRef);

    /*
     * ------------------------------------- ------------------------------------- TEXT ENCODING API
     * ------------------------------------- -------------------------------------
     */

    private static int write8(long target, int offset, int value) {
        rawSegment(target + Integer.toUnsignedLong(offset), 1L).set(ValueLayout.JAVA_BYTE, 0L, (byte) value);
        return offset + 1;
    }

    private static int write8Safe(long target, int offset, int maxLength, int value) {
        if (offset == maxLength) {
            throw new BufferOverflowException();
        }
        rawSegment(target + Integer.toUnsignedLong(offset), 1L).set(ValueLayout.JAVA_BYTE, 0L, (byte) value);
        return offset + 1;
    }

    private static int write16(long target, int offset, char value) {
        rawSegment(target + Integer.toUnsignedLong(offset), 2L)
                .set(ValueLayout.JAVA_SHORT_UNALIGNED, 0L, (short) value);
        return offset + 2;
    }

    /**
     * Returns a ByteBuffer containing the specified text ASCII encoded and null-terminated.
     *
     * @param text the text to encode
     *
     * @return the encoded text. The returned buffer must be deallocated manually with {@link #memFree}.
     *
     * @throws BufferOverflowException if more than {@link Integer#MAX_VALUE} bytes are required to encode the text.
     */
    public static ByteBuffer memASCII(CharSequence text) {
        return memASCII(text, true);
    }

    /** Like {@link #memASCII(CharSequence) memASCII}, but returns {@code null} if {@code text} is {@code null}. */
    public static @Nullable ByteBuffer memASCIISafe(@Nullable CharSequence text) {
        return text == null ? null : memASCII(text, true);
    }

    /**
     * Returns a {@link ByteBuffer} containing the specified text ASCII encoded and optionally null-terminated.
     *
     * @param text           the text to encode
     * @param nullTerminated if true, the text will be terminated with a '\0'.
     *
     * @return the encoded text. The returned buffer must be deallocated manually with {@link #memFree}.
     *
     * @throws BufferOverflowException if more than {@link Integer#MAX_VALUE} bytes are required to encode the text.
     */
    public static ByteBuffer memASCII(CharSequence text, boolean nullTerminated) {
        int length = memLengthASCII(text, nullTerminated);
        long target = nmemAlloc(length);
        if (target == NULL) {
            throw new OutOfMemoryError();
        }
        encodeASCIIUnsafe(text, nullTerminated, target);
        return wrapBufferByte(target, length);
    }

    /**
     * Like {@link #memASCII(CharSequence, boolean) memASCII}, but returns {@code null} if {@code text} is {@code null}.
     */
    public static @Nullable ByteBuffer memASCIISafe(@Nullable CharSequence text, boolean nullTerminated) {
        return text == null ? null : memASCII(text, nullTerminated);
    }

    /**
     * Encodes and optionally null-terminates the specified text using ASCII encoding. The encoded text is stored in the
     * specified {@link ByteBuffer}, at the current buffer position. The current buffer position is not modified by this
     * operation.
     *
     * @param text           the text to encode
     * @param nullTerminated if true, the text will be terminated with a '\0'
     * @param target         the buffer where the encoded text should be stored
     *
     * @return the number of bytes of the encoded string
     *
     * @throws BufferOverflowException if more than {@code target.remaining()} bytes are required to encode the text.
     */
    public static int memASCII(CharSequence text, boolean nullTerminated, ByteBuffer target) {
        if (target.remaining() < memLengthASCII(text, nullTerminated)) {
            throw new BufferOverflowException();
        }
        long address = memAddress(target);
        return encodeASCIIUnsafe(text, nullTerminated, address);
    }

    /**
     * Encodes and optionally null-terminates the specified text using ASCII encoding. The encoded text is stored in the
     * specified {@link ByteBuffer} at the specified {@code position} offset. The current buffer position is not
     * modified by this operation.
     *
     * @param text           the text to encode
     * @param nullTerminated if true, the text will be terminated with a '\0'.
     * @param offset         the buffer position to which the string will be encoded
     *
     * @return the number of bytes of the encoded string
     *
     * @throws BufferOverflowException if more than {@code target.capacity() - offset} bytes are required to encode the
     *                                 text.
     */
    public static int memASCII(CharSequence text, boolean nullTerminated, ByteBuffer target, int offset) {
        if (target.capacity() - offset < memLengthASCII(text, nullTerminated)) {
            throw new BufferOverflowException();
        }
        return encodeASCIIUnsafe(text, nullTerminated, memAddress(target, offset));
    }

    static int encodeASCIIUnsafe(CharSequence text, boolean nullTerminated, long target) {
        int i = 0, len = text.length();

        while (i < len) {
            i = write8(target, i, text.charAt(i));
        }

        if (nullTerminated) {
            i = write8(target, i, 0);
        }

        return i;
    }

    /**
     * Returns the number of bytes required to encode the specified text in the ASCII encoding.
     *
     * @param value          the text to encode
     * @param nullTerminated if true, add the number of bytes required for null-termination
     *
     * @return the number of bytes
     *
     * @throws BufferOverflowException if more than {@link Integer#MAX_VALUE} bytes are required to encode the text.
     */
    public static int memLengthASCII(CharSequence value, boolean nullTerminated) {
        int len = value.length() + (nullTerminated ? 1 : 0);
        if (len < 0) {
            throw new BufferOverflowException();
        }
        return len;
    }

    /**
     * Returns a ByteBuffer containing the specified text UTF-8 encoded and null-terminated.
     *
     * @param text the text to encode
     *
     * @return the encoded text. The returned buffer must be deallocated manually with {@link #memFree}.
     *
     * @throws BufferOverflowException if more than {@link Integer#MAX_VALUE} bytes are required to encode the text.
     */
    public static ByteBuffer memUTF8(CharSequence text) {
        return memUTF8(text, true);
    }

    /** Like {@link #memUTF8(CharSequence) memUTF8}, but returns {@code null} if {@code text} is {@code null}. */
    public static @Nullable ByteBuffer memUTF8Safe(@Nullable CharSequence text) {
        return text == null ? null : memUTF8(text, true);
    }

    /**
     * Returns a ByteBuffer containing the specified text UTF-8 encoded and optionally null-terminated.
     *
     * @param text           the text to encode
     * @param nullTerminated if true, the text will be terminated with a '\0'.
     *
     * @return the encoded text. The returned buffer must be deallocated manually with {@link #memFree}.
     *
     * @throws BufferOverflowException if more than {@link Integer#MAX_VALUE} bytes are required to encode the text.
     */
    public static ByteBuffer memUTF8(CharSequence text, boolean nullTerminated) {
        int length = memLengthUTF8(text, nullTerminated);
        long target = nmemAlloc(length);
        if (target == NULL) {
            throw new OutOfMemoryError();
        }
        encodeUTF8Unsafe(text, nullTerminated, target);
        return wrapBufferByte(target, length);
    }

    /**
     * Like {@link #memUTF8(CharSequence, boolean) memUTF8}, but returns {@code null} if {@code text} is {@code null}.
     */
    public static @Nullable ByteBuffer memUTF8Safe(@Nullable CharSequence text, boolean nullTerminated) {
        return text == null ? null : memUTF8(text, nullTerminated);
    }

    /**
     * Encodes and optionally null-terminates the specified text using UTF-8 encoding. The encoded text is stored in the
     * specified {@link ByteBuffer}, at the current buffer position. The current buffer position is not modified by this
     * operation.
     *
     * @param text           the text to encode
     * @param nullTerminated if true, the text will be terminated with a '\0'.
     * @param target         the buffer in which to store the encoded text
     *
     * @return the number of bytes of the encoded string
     *
     * @throws BufferOverflowException if more than {@code target.remaining} bytes are required to encode the text.
     */
    public static int memUTF8(CharSequence text, boolean nullTerminated, ByteBuffer target) {
        if (target.remaining() < memLengthASCII(text, nullTerminated)) {
            throw new BufferOverflowException();
        }
        return encodeUTF8Safe(text, nullTerminated, memAddress(target), target.remaining());
    }

    /**
     * Encodes and optionally null-terminates the specified text using UTF-8 encoding. The encoded text is stored in the
     * specified {@link ByteBuffer}, at the specified {@code position} offset. The current buffer position is not
     * modified by this operation.
     *
     * @param text           the text to encode
     * @param nullTerminated if true, the text will be terminated with a '\0'.
     * @param target         the buffer in which to store the encoded text
     * @param offset         the buffer position to which the string will be encoded
     *
     * @return the number of bytes of the encoded string
     *
     * @throws BufferOverflowException if more than {@code target.capacity() - offset} bytes are required to encode the
     *                                 text.
     */
    public static int memUTF8(CharSequence text, boolean nullTerminated, ByteBuffer target, int offset) {
        if (target.capacity() - offset < memLengthASCII(text, nullTerminated)) {
            throw new BufferOverflowException();
        }
        return encodeUTF8Safe(text, nullTerminated, memAddress(target, offset), target.capacity() - offset);
    }

    static int encodeUTF8Unsafe(CharSequence text, boolean nullTerminated, long target) {
        int p = 0, i = 0, len = text.length();

        while (i < len) {
            char c = text.charAt(i++);
            if (c < 0x80) {
                p = write8(target, p, c);
            } else {
                int cp = c;
                if (c < 0x800) {
                    p = write8(target, p, 0xC0 | cp >> 6);
                } else {
                    if (!isHighSurrogate(c)) {
                        p = write8(target, p, 0xE0 | cp >> 12);
                    } else {
                        cp = toCodePoint(c, text.charAt(i++));

                        p = write8(target, p, 0xF0 | cp >> 18);
                        p = write8(target, p, 0x80 | cp >> 12 & 0x3F);
                    }
                    p = write8(target, p, 0x80 | cp >> 6 & 0x3F);
                }
                p = write8(target, p, 0x80 | cp & 0x3F);
            }
        }

        if (nullTerminated) {
            p = write8(target, p, 0);
        }

        return p;
    }

    static int encodeUTF8Safe(CharSequence text, boolean nullTerminated, long target, int maxLength) {
        int p = 0, i = 0, length = text.length();

        // ASCII fast path
        while (i < length) {
            char c = text.charAt(i);
            if (0x80 <= c) {
                break;
            }
            p = write8(target, p, c); // have already checked that text.length() <= maxLength
            i++;
        }

        // Slow path
        while (i < length) {
            char c = text.charAt(i++);
            if (c < 0x80) {
                p = write8Safe(target, p, maxLength, c);
            } else {
                int cp = c;
                if (c < 0x800) {
                    p = write8Safe(target, p, maxLength, 0xC0 | cp >> 6);
                } else {
                    if (!isHighSurrogate(c)) {
                        p = write8Safe(target, p, maxLength, 0xE0 | cp >> 12);
                    } else {
                        cp = toCodePoint(c, text.charAt(i++));

                        p = write8Safe(target, p, maxLength, 0xF0 | cp >> 18);
                        p = write8Safe(target, p, maxLength, 0x80 | cp >> 12 & 0x3F);
                    }
                    p = write8Safe(target, p, maxLength, 0x80 | cp >> 6 & 0x3F);
                }
                p = write8Safe(target, p, maxLength, 0x80 | cp & 0x3F);
            }
        }

        if (nullTerminated) {
            p = write8Safe(target, p, maxLength, 0);
        }

        return p;
    }

    /**
     * Returns the number of bytes required to encode the specified text in the UTF-8 encoding.
     *
     * @param value          the text to encode
     * @param nullTerminated if true, add the number of bytes required for null-termination
     *
     * @return the number of bytes
     *
     * @throws BufferOverflowException if more than {@link Integer#MAX_VALUE} bytes are required to encode the text.
     */
    public static int memLengthUTF8(CharSequence value, boolean nullTerminated) {
        int len = value.length();
        int bytes = len + (nullTerminated ? 1 : 0); // start with 1:1

        for (int i = 0; i < len; i++) {
            char c = value.charAt(i);

            if (c < 0x80) {
                // 1 input char -> 1 output byte
            } else {
                if (c < 0x800) {
                    // c <= 127: 0 (1 input char -> 1 output byte)
                    // c >= 128: 1 (1 input char -> 2 output bytes)
                    bytes += (0x7F - c) >>> 31;
                } else {
                    // non-high-surrogate: 1 input char -> 3 output bytes
                    // surrogate-pair: 2 input chars -> 4 output bytes
                    bytes += 2;
                    if (isHighSurrogate(c)) {
                        i++;
                    }
                }
                if (bytes < 0) {
                    throw new BufferOverflowException();
                }
            }
        }

        if (bytes < 0) {
            throw new BufferOverflowException();
        }

        return bytes;
    }

    /**
     * Returns a ByteBuffer containing the specified text UTF-16 encoded and null-terminated.
     *
     * @param text the text to encode
     *
     * @return the encoded text. The returned buffer must be deallocated manually with {@link #memFree}.
     *
     * @throws BufferOverflowException if more than {@link Integer#MAX_VALUE} bytes are required to encode the text.
     */
    public static ByteBuffer memUTF16(CharSequence text) {
        return memUTF16(text, true);
    }

    /** Like {@link #memUTF16(CharSequence) memUTF16}, but returns {@code null} if {@code text} is {@code null}. */
    public static @Nullable ByteBuffer memUTF16Safe(@Nullable CharSequence text) {
        return text == null ? null : memUTF16(text, true);
    }

    /**
     * Returns a ByteBuffer containing the specified text UTF-16 encoded and optionally null-terminated.
     *
     * @param text           the text to encode
     * @param nullTerminated if true, the text will be terminated with a '\0'.
     *
     * @return the encoded text. The returned buffer must be deallocated manually with {@link #memFree}.
     *
     * @throws BufferOverflowException if more than {@link Integer#MAX_VALUE} bytes are required to encode the text.
     */
    public static ByteBuffer memUTF16(CharSequence text, boolean nullTerminated) {
        int length = memLengthUTF16(text, nullTerminated);
        long target = nmemAlloc(length);
        if (target == NULL) {
            throw new OutOfMemoryError();
        }
        encodeUTF16Unsafe(text, nullTerminated, target);
        return wrapBufferByte(target, length);
    }

    /**
     * Like {@link #memUTF16(CharSequence, boolean) memUTF16}, but returns {@code null} if {@code text} is {@code null}.
     */
    public static @Nullable ByteBuffer memUTF16Safe(@Nullable CharSequence text, boolean nullTerminated) {
        return text == null ? null : memUTF16(text, nullTerminated);
    }

    /**
     * Encodes and optionally null-terminates the specified text using UTF-16 encoding. The encoded text is stored in
     * the specified {@link ByteBuffer}, at the current buffer position. The current buffer position is not modified by
     * this operation. The {@code target} buffer is assumed to have enough remaining space to store the encoded text.
     *
     * @param text           the text to encode
     * @param nullTerminated if true, the text will be terminated with a '\0'.
     * @param target         the buffer in which to store the encoded text
     *
     * @return the number of bytes of the encoded string
     *
     * @throws BufferOverflowException if more than {@code target.remaining()} bytes are required to encode the text.
     */
    public static int memUTF16(CharSequence text, boolean nullTerminated, ByteBuffer target) {
        if (target.remaining() < memLengthUTF16(text, nullTerminated)) {
            throw new BufferOverflowException();
        }
        long address = memAddress(target);
        return encodeUTF16Unsafe(text, nullTerminated, address);
    }

    /**
     * Encodes and optionally null-terminates the specified text using UTF-16 encoding. The encoded text is stored in
     * the specified {@link ByteBuffer} at the specified {@code position} offset. The current buffer position is not
     * modified by this operation. The {@code target} buffer is assumed to have enough remaining space to store the
     * encoded text.
     *
     * @param text           the text to encode
     * @param nullTerminated if true, the text will be terminated with a '\0'.
     * @param target         the buffer in which to store the encoded text
     * @param offset         the buffer position to which the string will be encoded
     *
     * @return the number of bytes of the encoded string
     *
     * @throws BufferOverflowException if more than {@code target.capacity() - offset} bytes are required to encode the
     *                                 text.
     */
    public static int memUTF16(CharSequence text, boolean nullTerminated, ByteBuffer target, int offset) {
        if (target.capacity() - offset < memLengthUTF16(text, nullTerminated)) {
            throw new BufferOverflowException();
        }
        long address = memAddress(target, offset);
        return encodeUTF16Unsafe(text, nullTerminated, address);
    }

    static int encodeUTF16Unsafe(CharSequence text, boolean nullTerminated, long target) {
        int p = 0, i = 0, len = text.length();

        while (i < len) {
            p = write16(target, p, text.charAt(i++));
        }

        if (nullTerminated) {
            p = write16(target, p, '\0');
        }

        return p;
    }

    /**
     * Returns the number of bytes required to encode the specified text in the UTF-16 encoding.
     *
     * @param value          the text to encode
     * @param nullTerminated if true, add the number of bytes required for null-termination
     *
     * @return the number of bytes
     */
    public static int memLengthUTF16(CharSequence value, boolean nullTerminated) {
        int len = value.length() + (nullTerminated ? 1 : 0);
        if (len < 0 || 0x3FFFFFFF < len) {
            throw new BufferOverflowException();
        }
        return len << 1;
    }

    /*
     * ------------------------------------- ------------------------------------- TEXT DECODING API
     * ------------------------------------- -------------------------------------
     */

    private static int memLengthNT1(long address, int maxLength) {
        if (address == 0L) {
            throw new IllegalArgumentException("Null pointer");
        }
        MemorySegment segment = rawSegment(address, maxLength);
        return BITS64 ? strlen64NT1(segment, address, maxLength) : strlen32NT1(segment, address, maxLength);
    }

    private static int strlen64NT1(MemorySegment segment, long address, int maxLength) {
        int i = 0;

        if (8 <= maxLength) {
            int misalignment = (int) address & 7;
            if (misalignment != 0) {
                // Align to 8 bytes
                for (int len = 8 - misalignment; i < len; i++) {
                    if (segment.get(ValueLayout.JAVA_BYTE, i) == 0) {
                        return i;
                    }
                }
            }

            // Aligned longs for performance
            for (; i <= maxLength - 8; i += 8) {
                if (mathHasZeroByte(segment.get(ValueLayout.JAVA_LONG_UNALIGNED, i))) {
                    break;
                }
            }
        }

        // Tail
        for (; i < maxLength; i++) {
            if (segment.get(ValueLayout.JAVA_BYTE, i) == 0) {
                break;
            }
        }

        return i;
    }

    private static int strlen32NT1(MemorySegment segment, long address, int maxLength) {
        int i = 0;

        if (4 <= maxLength) {
            int misalignment = (int) address & 3;
            if (misalignment != 0) {
                // Align to 4 bytes
                for (int len = 4 - misalignment; i < len; i++) {
                    if (segment.get(ValueLayout.JAVA_BYTE, i) == 0) {
                        return i;
                    }
                }
            }

            // Aligned ints for performance
            for (; i <= maxLength - 4; i += 4) {
                if (mathHasZeroByte(segment.get(ValueLayout.JAVA_INT_UNALIGNED, i))) {
                    break;
                }
            }
        }

        // Tail
        for (; i < maxLength; i++) {
            if (segment.get(ValueLayout.JAVA_BYTE, i) == 0) {
                break;
            }
        }

        return i;
    }

    /**
     * Calculates the length, in bytes, of the null-terminated string that starts at the current position of the
     * specified buffer. A single \0 character will terminate the string. The returned length will NOT include the \0
     * byte.
     *
     * <p>
     * This method is useful for reading ASCII and UTF8 encoded text.
     * </p>
     *
     * @param buffer the buffer containing the null-terminated string
     *
     * @return the string length, in bytes
     */
    public static int memLengthNT1(ByteBuffer buffer) {
        return memLengthNT1(memAddress(buffer), buffer.remaining());
    }

    private static int memLengthNT2(long address, int maxLength) {
        if (address == 0L) {
            throw new IllegalArgumentException("Null pointer");
        }
        MemorySegment segment = rawSegment(address, maxLength);
        return BITS64 ? strlen64NT2(segment, address, maxLength) : strlen32NT2(segment, address, maxLength);
    }

    private static int strlen64NT2(MemorySegment segment, long address, int maxLength) {
        int i = 0;

        if (8 <= maxLength) {
            int misalignment = (int) address & 7;
            if (misalignment != 0) {
                // Align to 8 bytes
                for (int len = 8 - misalignment; i < len; i += 2) {
                    if (segment.get(ValueLayout.JAVA_SHORT_UNALIGNED, i) == 0) {
                        return i;
                    }
                }
            }

            // Aligned longs for performance
            for (; i <= maxLength - 8; i += 8) {
                if (mathHasZeroShort(segment.get(ValueLayout.JAVA_LONG_UNALIGNED, i))) {
                    break;
                }
            }
        }

        // Tail
        for (; i < maxLength; i += 2) {
            if (segment.get(ValueLayout.JAVA_SHORT_UNALIGNED, i) == 0) {
                break;
            }
        }

        return i;
    }

    private static int strlen32NT2(MemorySegment segment, long address, int maxLength) {
        int i = 0;

        if (4 <= maxLength) {
            int misalignment = (int) address & 3;
            if (misalignment != 0) {
                // Align to 4 bytes
                for (int len = 4 - misalignment; i < len; i += 2) {
                    if (segment.get(ValueLayout.JAVA_SHORT_UNALIGNED, i) == 0) {
                        return i;
                    }
                }
            }

            // Aligned longs for performance
            while (i <= maxLength - 4) {
                if (mathHasZeroShort(segment.get(ValueLayout.JAVA_INT_UNALIGNED, i))) {
                    break;
                }
                i += 4;
            }
        }

        // Tail
        for (; i < maxLength; i += 2) {
            if (segment.get(ValueLayout.JAVA_SHORT_UNALIGNED, i) == 0) {
                break;
            }
        }

        return i;
    }

    /**
     * Calculates the length, in bytes, of the null-terminated string that starts at the current position of the
     * specified buffer. Two \0 characters will terminate the string. The returned buffer will NOT include the \0 bytes.
     *
     * <p>
     * This method is useful for reading UTF16 encoded text.
     * </p>
     *
     * @param buffer the buffer containing the null-terminated string
     *
     * @return the string length, in bytes
     */
    public static int memLengthNT2(ByteBuffer buffer) {
        return memLengthNT2(memAddress(buffer), buffer.remaining());
    }

    /**
     * Creates a new direct ByteBuffer that starts at the specified memory address and has capacity equal to the
     * null-terminated string starting at that address. A single \0 character will terminate the string. The returned
     * buffer will NOT include the \0 byte.
     *
     * <p>
     * This method is useful for reading ASCII and UTF8 encoded text.
     * </p>
     *
     * @param address the starting memory address
     *
     * @return the new ByteBuffer
     */
    public static ByteBuffer memByteBufferNT1(long address) {
        return memByteBuffer(address, memLengthNT1(address, Integer.MAX_VALUE));
    }

    /**
     * Creates a new direct ByteBuffer that starts at the specified memory address and has capacity equal to the
     * null-terminated string starting at that address, up to a maximum of {@code maxLength} bytes. A single \0
     * character will terminate the string. The returned buffer will NOT include the \0 byte.
     *
     * <p>
     * This method is useful for reading ASCII and UTF8 encoded text.
     * </p>
     *
     * @param address   the starting memory address
     * @param maxLength the maximum string length, in bytes
     *
     * @return the new ByteBuffer
     */
    public static ByteBuffer memByteBufferNT1(long address, int maxLength) {
        return memByteBuffer(address, memLengthNT1(address, maxLength));
    }

    /**
     * Like {@link #memByteBufferNT1(long) memByteBufferNT1}, but returns {@code null} if {@code address} is
     * {@link #NULL}.
     */
    public static @Nullable ByteBuffer memByteBufferNT1Safe(long address) {
        return address == NULL ? null : memByteBuffer(address, memLengthNT1(address, Integer.MAX_VALUE));
    }

    /**
     * Like {@link #memByteBufferNT1(long, int) memByteBufferNT1}, but returns {@code null} if {@code address} is
     * {@link #NULL}.
     */
    public static @Nullable ByteBuffer memByteBufferNT1Safe(long address, int maxLength) {
        return address == NULL ? null : memByteBuffer(address, memLengthNT1(address, maxLength));
    }

    /**
     * Creates a new direct ByteBuffer that starts at the specified memory address and has capacity equal to the
     * null-terminated string starting at that address. Two \0 characters will terminate the string. The returned buffer
     * will NOT include the \0 bytes.
     *
     * <p>
     * This method is useful for reading UTF16 encoded text.
     * </p>
     *
     * @param address the starting memory address
     *
     * @return the new ByteBuffer
     */
    public static ByteBuffer memByteBufferNT2(long address) {
        return memByteBufferNT2(address, Integer.MAX_VALUE - 1);
    }

    /**
     * Creates a new direct ByteBuffer that starts at the specified memory address and has capacity equal to the
     * null-terminated string starting at that address, up to a maximum of {@code maxLength} bytes. Two \0 characters
     * will terminate the string. The returned buffer will NOT include the \0 bytes.
     *
     * <p>
     * This method is useful for reading UTF16 encoded text.
     * </p>
     *
     * @param address the starting memory address
     *
     * @return the new ByteBuffer
     */
    public static ByteBuffer memByteBufferNT2(long address, int maxLength) {
        return memByteBuffer(address, memLengthNT2(address, maxLength));
    }

    /**
     * Like {@link #memByteBufferNT2(long) memByteBufferNT2}, but returns {@code null} if {@code address} is
     * {@link #NULL}.
     */
    public static @Nullable ByteBuffer memByteBufferNT2Safe(long address) {
        return address == NULL ? null : memByteBufferNT2(address, Integer.MAX_VALUE - 1);
    }

    /**
     * Like {@link #memByteBufferNT2(long, int) memByteBufferNT2}, but returns {@code null} if {@code address} is
     * {@link #NULL}.
     */
    public static @Nullable ByteBuffer memByteBufferNT2Safe(long address, int maxLength) {
        return address == NULL ? null : memByteBufferNT2(address, maxLength);
    }

    /**
     * Converts the null-terminated ASCII encoded string at the specified memory address to a {@link String}.
     *
     * @param address the string memory address
     *
     * @return the decoded {@link String}
     */
    public static String memASCII(long address) {
        return memASCII(address, memLengthNT1(address, Integer.MAX_VALUE));
    }

    /**
     * Converts the ASCII encoded string at the specified memory address to a {@link String}.
     *
     * @param address the string memory address
     * @param length  the number of bytes to decode
     *
     * @return the decoded {@link String}
     */
    @SuppressWarnings("deprecation")
    public static String memASCII(long address, int length) {
        if (length <= 0) {
            return "";
        }

        byte[] ascii = length <= ARRAY_TLC_SIZE ? ARRAY_TLC_BYTE.get() : new byte[length];
        memByteBuffer(address, length).get(ascii, 0, length);
        return new String(ascii, 0, 0, length);
    }

    /**
     * Decodes the bytes with index {@code [position(), position()+remaining()}) in {@code buffer}, as an ASCII string.
     *
     * <p>
     * The current {@code position} and {@code limit} of the specified {@code buffer} are not affected by this
     * operation.
     * </p>
     *
     * @param buffer the {@link ByteBuffer} to decode
     *
     * @return the decoded {@link String}
     */
    public static String memASCII(ByteBuffer buffer) {
        return memASCII(memAddress(buffer), buffer.remaining());
    }

    /** Like {@link #memASCII(long) memASCII}, but returns {@code null} if {@code address} is {@link #NULL}. */
    public static @Nullable String memASCIISafe(long address) {
        return address == NULL ? null : memASCII(address, memLengthNT1(address, Integer.MAX_VALUE));
    }

    /** Like {@link #memASCII(long, int) memASCII}, but returns {@code null} if {@code address} is {@link #NULL}. */
    public static @Nullable String memASCIISafe(long address, int length) {
        return address == NULL ? null : memASCII(address, length);
    }

    /** Like {@link #memASCII(ByteBuffer) memASCII}, but returns {@code null} if {@code buffer} is {@code null}. */
    public static @Nullable String memASCIISafe(@Nullable ByteBuffer buffer) {
        return buffer == null ? null : memASCII(memAddress(buffer), buffer.remaining());
    }

    /**
     * Decodes the bytes with index {@code [position(), position()+length}) in {@code buffer}, as an ASCII string.
     *
     * <p>
     * The current {@code position} and {@code limit} of the specified {@code buffer} are not affected by this
     * operation.
     * </p>
     *
     * @param buffer the {@link ByteBuffer} to decode
     * @param length the number of bytes to decode
     *
     * @return the decoded {@link String}
     */
    public static String memASCII(ByteBuffer buffer, int length) {
        return memASCII(memAddress(buffer), length);
    }

    /**
     * Decodes the bytes with index {@code [offset, offset+length}) in {@code buffer}, as an ASCII string.
     *
     * <p>
     * The current {@code position} and {@code limit} of the specified {@code buffer} are not affected by this
     * operation.
     * </p>
     *
     * @param buffer the {@link ByteBuffer} to decode
     * @param length the number of bytes to decode
     * @param offset the offset at which to start decoding.
     *
     * @return the decoded {@link String}
     */
    public static String memASCII(ByteBuffer buffer, int length, int offset) {
        return memASCII(memAddress(buffer, offset), length);
    }

    /**
     * Converts the null-terminated UTF-8 encoded string at the specified memory address to a {@link String}.
     *
     * @param address the string memory address
     *
     * @return the decoded {@link String}
     */
    public static String memUTF8(long address) {
        return decodeUTF8(address, memLengthNT1(address, Integer.MAX_VALUE));
    }

    /**
     * Converts the UTF-8 encoded string at the specified memory address to a {@link String}.
     *
     * @param address the string memory address
     * @param length  the number of bytes to decode
     *
     * @return the decoded {@link String}
     */
    public static String memUTF8(long address, int length) {
        return decodeUTF8(address, length);
    }

    /**
     * Decodes the bytes with index {@code [position(), position()+remaining()}) in {@code buffer}, as a UTF-8 string.
     *
     * <p>
     * The current {@code position} and {@code limit} of the specified {@code buffer} are not affected by this
     * operation.
     * </p>
     *
     * @param buffer the {@link ByteBuffer} to decode
     *
     * @return the decoded {@link String}
     */
    public static String memUTF8(ByteBuffer buffer) {
        return decodeUTF8(memAddress(buffer), buffer.remaining());
    }

    /** Like {@link #memUTF8(long) memUTF8}, but returns {@code null} if {@code address} is {@link #NULL}. */
    public static @Nullable String memUTF8Safe(long address) {
        return address == NULL ? null
                : decodeUTF8(address, memLengthNT1(address, Integer.MAX_VALUE));
    }

    /** Like {@link #memUTF8(long, int) memUTF8}, but returns {@code null} if {@code address} is {@link #NULL}. */
    public static @Nullable String memUTF8Safe(long address, int length) {
        return address == NULL ? null : decodeUTF8(address, length);
    }

    /** Like {@link #memUTF8(ByteBuffer) memUTF8}, but returns {@code null} if {@code buffer} is {@code null}. */
    public static @Nullable String memUTF8Safe(@Nullable ByteBuffer buffer) {
        return buffer == null ? null : decodeUTF8(memAddress(buffer), buffer.remaining());
    }

    /**
     * Decodes the bytes with index {@code [position(), position()+length}) in {@code buffer}, as a UTF-8 string.
     *
     * <p>
     * The current {@code position} and {@code limit} of the specified {@code buffer} are not affected by this
     * operation.
     * </p>
     *
     * @param buffer the {@link ByteBuffer} to decode
     * @param length the number of bytes to decode
     *
     * @return the decoded {@link String}
     */
    public static String memUTF8(ByteBuffer buffer, int length) {
        return decodeUTF8(memAddress(buffer), length);
    }

    /**
     * Decodes the bytes with index {@code [offset, offset+length}) in {@code buffer}, as a UTF-8 string.
     *
     * <p>
     * The current {@code position} and {@code limit} of the specified {@code buffer} are not affected by this
     * operation.
     * </p>
     *
     * @param buffer the {@link ByteBuffer} to decode
     * @param length the number of bytes to decode
     * @param offset the offset at which to start decoding.
     *
     * @return the decoded {@link String}
     */
    public static String memUTF8(ByteBuffer buffer, int length, int offset) {
        return decodeUTF8(memAddress(buffer, offset), length);
    }

    /**
     * Converts the null-terminated UTF-16 encoded string at the specified memory address to a {@link String}.
     *
     * @param address the string memory address
     *
     * @return the decoded {@link String}
     */
    public static String memUTF16(long address) {
        return memUTF16(address, memLengthNT2(address, Integer.MAX_VALUE - 1) >> 1);
    }

    /**
     * Converts the UTF-16 encoded string at the specified memory address to a {@link String}.
     *
     * @param address the string memory address
     * @param length  the number of characters to decode
     *
     * @return the decoded {@link String}
     */
    public static String memUTF16(long address, int length) {
        if (length <= 0) {
            return "";
        }

        char[] chars = length <= ARRAY_TLC_SIZE ? ARRAY_TLC_CHAR.get() : new char[length];
        memCharBuffer(address, length).get(chars, 0, length);
        return new String(chars, 0, length);
    }

    /**
     * Decodes the bytes with index {@code [position(), position()+remaining()}) in {@code buffer}, as a UTF-16 string.
     *
     * <p>
     * The current {@code position} and {@code limit} of the specified {@code buffer} are not affected by this
     * operation.
     * </p>
     *
     * @param buffer the {@link ByteBuffer} to decode
     *
     * @return the decoded {@link String}
     */
    public static String memUTF16(ByteBuffer buffer) {
        return memUTF16(memAddress(buffer), buffer.remaining() >> 1);
    }

    /** Like {@link #memUTF16(long) memUTF16}, but returns {@code null} if {@code address} is {@link #NULL}. */
    public static @Nullable String memUTF16Safe(long address) {
        return address == NULL ? null : memUTF16(address, memLengthNT2(address, Integer.MAX_VALUE - 1) >> 1);
    }

    /** Like {@link #memUTF16(long, int) memUTF16}, but returns {@code null} if {@code address} is {@link #NULL}. */
    public static @Nullable String memUTF16Safe(long address, int length) {
        return address == NULL ? null : memUTF16(address, length);
    }

    /** Like {@link #memUTF16(ByteBuffer) memUTF16}, but returns {@code null} if {@code buffer} is {@code null}. */
    public static @Nullable String memUTF16Safe(@Nullable ByteBuffer buffer) {
        return buffer == null ? null : memUTF16(memAddress(buffer), buffer.remaining() >> 1);
    }

    /**
     * Decodes the bytes with index {@code [position(), position()+(length*2)}) in {@code buffer}, as a UTF-16 string.
     *
     * <p>
     * The current {@code position} and {@code limit} of the specified {@code buffer} are not affected by this
     * operation.
     * </p>
     *
     * @param buffer the {@link ByteBuffer} to decode
     * @param length the number of characters to decode
     *
     * @return the decoded {@link String}
     */
    public static String memUTF16(ByteBuffer buffer, int length) {
        return memUTF16(memAddress(buffer), length);
    }

    /**
     * Decodes the bytes with index {@code [offset, offset+(length*2)}) in {@code buffer}, as a UTF-16 string.
     *
     * <p>
     * The current {@code position} and {@code limit} of the specified {@code buffer} are not affected by this
     * operation.
     * </p>
     *
     * @param buffer the {@link ByteBuffer} to decode
     * @param length the number of characters to decode
     * @param offset the offset at which to start decoding, in bytes.
     *
     * @return the decoded {@link String}
     */
    public static String memUTF16(ByteBuffer buffer, int length, int offset) {
        return memUTF16(memAddress(buffer, offset), length);
    }

    // -------------------------------------------------
    // -------------------------------------------------
    // -------------------------------------------------

    static ByteBuffer wrapBufferByte(long address, int capacity) {
        return rawSegment(address, capacity).asByteBuffer().order(NATIVE_ORDER);
    }

    static ShortBuffer wrapBufferShort(long address, int capacity) {
        return rawSegment(address, (long) capacity << 1).asByteBuffer().order(NATIVE_ORDER).asShortBuffer();
    }

    static CharBuffer wrapBufferChar(long address, int capacity) {
        return rawSegment(address, (long) capacity << 1).asByteBuffer().order(NATIVE_ORDER).asCharBuffer();
    }

    static IntBuffer wrapBufferInt(long address, int capacity) {
        return rawSegment(address, (long) capacity << 2).asByteBuffer().order(NATIVE_ORDER).asIntBuffer();
    }

    static LongBuffer wrapBufferLong(long address, int capacity) {
        return rawSegment(address, (long) capacity << 3).asByteBuffer().order(NATIVE_ORDER).asLongBuffer();
    }

    static FloatBuffer wrapBufferFloat(long address, int capacity) {
        return rawSegment(address, (long) capacity << 2).asByteBuffer().order(NATIVE_ORDER).asFloatBuffer();
    }

    static DoubleBuffer wrapBufferDouble(long address, int capacity) {
        return rawSegment(address, (long) capacity << 3).asByteBuffer().order(NATIVE_ORDER).asDoubleBuffer();
    }

    private static String decodeUTF8(long source, int length) {
        if (length <= 0) {
            return "";
        }

        MemorySegment segment = rawSegment(source, length);
        char[] string = length <= ARRAY_TLC_SIZE ? ARRAY_TLC_CHAR.get() : new char[length];

        int i = 0, position = 0;

        while (position < length) {
            char c;

            int b0 = segment.get(ValueLayout.JAVA_BYTE, position++) & 0xFF;
            if (b0 < 0x80) {
                c = (char) b0;
            } else {
                int b1 = segment.get(ValueLayout.JAVA_BYTE, position++) & 0x3F;
                if ((b0 & 0xE0) == 0xC0) {
                    c = (char) (((b0 & 0x1F) << 6) | b1);
                } else {
                    int b2 = segment.get(ValueLayout.JAVA_BYTE, position++) & 0x3F;
                    if ((b0 & 0xF0) == 0xE0) {
                        c = (char) (((b0 & 0x0F) << 12) | (b1 << 6) | b2);
                    } else {
                        int b3 = segment.get(ValueLayout.JAVA_BYTE, position++) & 0x3F;
                        int cp = ((b0 & 0x07) << 18) | (b1 << 12) | (b2 << 6) | b3;

                        if (i < length) {
                            string[i++] = (char) ((cp >>> 10) + 0xD7C0);
                        }
                        c = (char) ((cp & 0x3FF) + 0xDC00);
                    }
                }
            }
            if (i < length) {
                string[i++] = c;
            }
        }

        return new String(string, 0, Math.min(i, length));
    }

}

