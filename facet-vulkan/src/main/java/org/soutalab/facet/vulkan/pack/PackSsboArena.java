/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import org.soutalab.facet.shader.model.ShaderStorageInfo;
import org.soutalab.facet.shader.shaderpack.FilledIndirectPointer;
import org.soutalab.facet.shader.shaderpack.IndirectPointer;
import org.soutalab.facet.vulkan.VulkanContext;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The pack's shader storage buffers: one GPU buffer per {@code bufferObject.<index>} declared
 * in shaders.properties, sized absolutely or relative to the view extent. This is also the
 * resolution seat for {@link FilledIndirectPointer}: the pack model deliberately shipped the
 * record without a factory because resolution belongs to the renderer's own buffer
 * allocation - here, a declared index becomes an arena slot with a real {@code VkBuffer}, and
 * a filled pointer is that slot plus the pack-declared byte offset, ready for
 * {@code vkCmdDispatchIndirect}.
 */
final class PackSsboArena implements AutoCloseable {

    /** Size for an indirect pointer whose buffer index the pack never declared. */
    private static final long UNDECLARED_BUFFER_BYTES = 4096L;

    private final VulkanContext context;
    private final Map<Integer, PackGpuBuffer> buffers = new LinkedHashMap<>();
    private final Map<Integer, ShaderStorageInfo> declared;
    /** The view extent the live buffers were sized for; -1 while nothing is allocated. */
    private int allocatedWidth = -1;
    private int allocatedHeight = -1;
    /**
     * Buffers created since the last drain whose contents still owe their
     * zero initialisation: the arena's buffers are device-local (audit row
     * S2), so the zero a pack reads for a fresh buffer is a recorded
     * {@code vkCmdFillBuffer}, not a host write - the executor drains this
     * list into the frame's command buffer before any pass can read the
     * arena (see {@link #drainPendingZeroFills()}).
     */
    private final List<PendingZeroFill> pendingZeroFills = new ArrayList<>();

    /** One buffer whose zero initialisation has not been recorded yet. */
    record PendingZeroFill(long buffer, long sizeBytes) {
    }

    PackSsboArena(VulkanContext context, Int2ObjectMap<ShaderStorageInfo> bufferObjects) {
        this.context = context;
        this.declared = new LinkedHashMap<>();
        if (bufferObjects != null) {
            bufferObjects.forEach((index, info) -> declared.put(index, info));
        }
    }

    /** Creates (or recreates, on resize) every declared buffer. Contents do not survive a resize. */
    void allocate(int viewWidth, int viewHeight) {
        close();
        for (Map.Entry<Integer, ShaderStorageInfo> entry : declared.entrySet()) {
            buffers.put(entry.getKey(), create(entry.getValue(), viewWidth, viewHeight));
        }
        allocatedWidth = viewWidth;
        allocatedHeight = viewHeight;
    }

    /** Whether the live buffers were allocated for exactly this view extent. */
    boolean allocatedFor(int viewWidth, int viewHeight) {
        return allocatedWidth == viewWidth && allocatedHeight == viewHeight;
    }

    /**
     * The byte size of one declared buffer at a view extent. A relative declaration
     * scales with the view: {@code size} elements of {@code (viewWidth * scaleX)} by
     * {@code (viewHeight * scaleY)} - the declared size is a factor of the scaled
     * extent, not a bystander to it. Every buffer is at least 16 bytes.
     */
    static long sizeBytes(ShaderStorageInfo info, int viewWidth, int viewHeight) {
        if (!info.relative()) {
            return Math.max(16L, info.size());
        }
        return Math.max(16L, (long) info.size()
                * Math.max(1L, (long) (viewWidth * info.scaleX()))
                * Math.max(1L, (long) (viewHeight * info.scaleY())));
    }

    private PackGpuBuffer create(ShaderStorageInfo info, int viewWidth, int viewHeight) {
        long sizeBytes = sizeBytes(info, viewWidth, viewHeight);
        PackGpuBuffer buffer = PackGpuBuffer.deviceLocal(context.physicalDevice(),
                context.device(), sizeBytes,
                PackGpuBuffer.USAGE_STORAGE | PackGpuBuffer.USAGE_INDIRECT);
        pendingZeroFills.add(new PendingZeroFill(buffer.bufferHandle(), sizeBytes));
        return buffer;
    }

    /**
     * The zero fills owed for buffers created since the last drain, clearing
     * the debt: the executor records them (with the ordering barrier) into a
     * command buffer no pass has read the arena through yet. An empty list
     * is the steady state - fills are owed only on the frames that allocate
     * (the first frame, a resize, an undeclared index's scratch slot).
     */
    List<PendingZeroFill> drainPendingZeroFills() {
        if (pendingZeroFills.isEmpty()) {
            return List.of();
        }
        List<PendingZeroFill> drained = List.copyOf(pendingZeroFills);
        pendingZeroFills.clear();
        return drained;
    }

    /**
     * Resolves a pack-declared indirect pointer against this arena: the returned pointer's
     * buffer index names an arena slot that exists (an undeclared index gets a scratch slot),
     * and its offset is the pack-declared byte offset into that slot.
     */
    FilledIndirectPointer fill(IndirectPointer pointer, int viewWidth, int viewHeight) {
        int index = pointer.buffer();
        if (!buffers.containsKey(index)) {
            PackGpuBuffer scratch = PackGpuBuffer.deviceLocal(context.physicalDevice(),
                    context.device(), UNDECLARED_BUFFER_BYTES,
                    PackGpuBuffer.USAGE_STORAGE | PackGpuBuffer.USAGE_INDIRECT);
            pendingZeroFills.add(new PendingZeroFill(
                    scratch.bufferHandle(), UNDECLARED_BUFFER_BYTES));
            buffers.put(index, scratch);
        }
        return new FilledIndirectPointer(index, pointer.offset());
    }

    /** The VkBuffer handle of an arena slot, or 0 when the slot does not exist. */
    long bufferHandle(int index) {
        PackGpuBuffer buffer = buffers.get(index);
        return buffer == null ? 0L : buffer.bufferHandle();
    }

    @Override
    public void close() {
        for (PackGpuBuffer buffer : buffers.values()) {
            buffer.close();
        }
        buffers.clear();
        // The destroyed buffers owe no fills any more; a fill recorded for a
        // destroyed handle would be a use-after-free at the recording seat.
        pendingZeroFills.clear();
        allocatedWidth = -1;
        allocatedHeight = -1;
    }
}
