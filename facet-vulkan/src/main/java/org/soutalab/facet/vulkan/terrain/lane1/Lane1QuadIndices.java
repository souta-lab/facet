package org.soutalab.facet.vulkan.terrain.lane1;

import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.soutalab.facet.vulkan.VulkanBuffer;
import org.soutalab.facet.vulkan.VulkanContext;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;

/**
 * Reusable triangle-list indices for one terrain stream. Draws start at index zero and
 * shift the pattern to the slab range with vertexOffset, so capacity follows the largest
 * individual draw. Keeping each stream's original triangle order preserves the winding,
 * diagonal and provoking vertices in both the built-in and pack shaders.
 *
 * <p>Index width (q-facet-v040-0194): while the stream's largest draw fits in 16 bits
 * ({@link #UINT16_MAX_QUADS} quads, 65,536 vertices), the pattern is stored as
 * {@code VK_INDEX_TYPE_UINT16} and the per-quad index read halves from 24 B to 12 B.
 * The width follows the peak request monotonically: the first request past the 16-bit
 * limit rebuilds the pattern as {@code VK_INDEX_TYPE_UINT32} with the grown capacity,
 * and the stream stays 32-bit from then on, so no draw can ever address past the
 * pattern the width in force covers.
 */
final class Lane1QuadIndices {
    /** The largest draw a 16-bit pattern can address: 65,536 vertices at 4 per quad. */
    static final int UINT16_MAX_QUADS = 65_536 / 4;

    private final VulkanContext context;
    private final boolean general;
    private VulkanBuffer buffer;
    private int capacity;
    private boolean sixteenBit = true;

    Lane1QuadIndices(VulkanContext context, boolean general) {
        this.context = context;
        this.general = general;
    }

    /** Whether a stream whose largest draw is {@code peakQuads} quads runs 16-bit. */
    static boolean sixteenBitForPeak(int peakQuads) {
        return peakQuads <= UINT16_MAX_QUADS;
    }

    void ensureCapacity(int quads) {
        boolean nextSixteenBit = sixteenBit && sixteenBitForPeak(quads);
        if (buffer != null && quads <= capacity && nextSixteenBit == sixteenBit) {
            return;
        }
        int newCapacity = nextSixteenBit
                ? UINT16_MAX_QUADS
                : Math.max(1024, Math.max(quads, capacity * 2));
        int indexCount = newCapacity * 6;
        long bytes = (long) indexCount * (nextSixteenBit ? Short.BYTES : Integer.BYTES);
        VulkanBuffer replacement = new VulkanBuffer(context, bytes, VK10.VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
        try (Arena staging = Arena.ofConfined()) {
            MemorySegment pattern = staging.allocate(
                    nextSixteenBit ? ValueLayout.JAVA_SHORT : ValueLayout.JAVA_INT, indexCount);
            if (nextSixteenBit) {
                fill16(pattern.asByteBuffer().order(ByteOrder.nativeOrder()).asShortBuffer(),
                        newCapacity, general);
            } else {
                fill(pattern.asByteBuffer().order(ByteOrder.nativeOrder()).asIntBuffer(),
                        newCapacity, general);
            }
            replacement.write(0, pattern.address(), bytes);
        } catch (RuntimeException | Error failure) {
            replacement.delete();
            throw failure;
        }
        VulkanBuffer previous = buffer;
        buffer = replacement;
        capacity = newCapacity;
        sixteenBit = nextSixteenBit;
        if (previous != null) {
            context.facet$retireCleanup("lane1.quadIndices", previous::delete);
        }
    }

    static void fill(IntBuffer indices, int quads, boolean general) {
        int secondTriangleFirst = general ? 0 : 2;
        int secondTriangleSecond = general ? 2 : 1;
        for (int quad = 0; quad < quads; quad++) {
            int base = quad * 4;
            indices.put(base).put(base + 1).put(base + 2);
            indices.put(base + secondTriangleFirst).put(base + secondTriangleSecond).put(base + 3);
        }
    }

    static void fill16(ShortBuffer indices, int quads, boolean general) {
        int secondTriangleFirst = general ? 0 : 2;
        int secondTriangleSecond = general ? 2 : 1;
        for (int quad = 0; quad < quads; quad++) {
            int base = quad * 4;
            indices.put((short) base).put((short) (base + 1)).put((short) (base + 2));
            indices.put((short) (base + secondTriangleFirst))
                    .put((short) (base + secondTriangleSecond)).put((short) (base + 3));
        }
    }

    void bind(VkCommandBuffer commandBuffer) {
        VK10.vkCmdBindIndexBuffer(commandBuffer, buffer.buffer(), 0L,
                sixteenBit ? VK10.VK_INDEX_TYPE_UINT16 : VK10.VK_INDEX_TYPE_UINT32);
    }

    long bufferHandle() {
        return buffer == null ? VK10.VK_NULL_HANDLE : buffer.buffer();
    }

    int indexType() {
        return sixteenBit ? VK10.VK_INDEX_TYPE_UINT16 : VK10.VK_INDEX_TYPE_UINT32;
    }

    void delete() {
        if (buffer != null) {
            buffer.delete();
            buffer = null;
            capacity = 0;
        }
    }
}
