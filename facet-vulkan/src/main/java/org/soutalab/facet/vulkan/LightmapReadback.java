package org.soutalab.facet.vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.vulkan.hal.SlabAllocator;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.HashMap;
import java.util.Map;

import static org.lwjgl.vulkan.VK10.VK_ACCESS_SHADER_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_TRANSFER_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_TRANSFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED;
import static org.lwjgl.vulkan.VK10.VK_SHARING_MODE_EXCLUSIVE;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
import static org.lwjgl.vulkan.VK10.VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;

/**
 * The lightmap readback: the third seat of the R-287 distant-blackening
 * discrimination, the one the light-chain dump's own record named as the
 * next step (records IMPL-LIGHTCHAIN-DUMP-2026-12-02 and
 * LEG-LIGHTCHAIN-DISCRIM-2-2026-12-02). The second discrimination leg
 * excluded the (b) location-2 conversion and the (c) unit-1 binding by
 * measurement - the right 16x16 R8G8B8A8_UNORM mirror is bound at unit 1,
 * full - and the (a) in_light values did not take the "the values are
 * black" form. What no seat had ever read is the bound mirror's texel
 * content and the texel footprint the in_light values actually name.
 * This instrument reads both:
 *
 * <ul>
 *   <li>{@code FACET_LIGHTMAP_READBACK} - a texel census of the mirror
 *       bound at the target unit, taken by an asynchronous device
 *       readback: a copy recorded into the probe's own one-shot command
 *       buffer, submitted through the context's deferred-submit path
 *       behind every submission the guest already made (so it observes
 *       exactly the content the frame's draws sample), and harvested
 *       through the context's retired-cleanup queue once a later
 *       submission's completion proves the copy executed. The
 *       presentation path never waits: no synchronous
 *       {@code facet$readLevel}-style submit-and-wait anywhere. The
 *       census names the extent, format, generation and write count of
 *       the mirror read, the black-texel count and fraction, per-channel
 *       min/max/mean over the stored channels, and an FNV-1a hash of the
 *       texel bytes;</li>
 *   <li>{@code FACET_LIGHTMAP_READBACK_GRID} - the full texel grid (the
 *       stored R,G channel pair per texel, one line per row) when the
 *       mirror is small enough (at most {@value #GRID_MAX_TEXELS}
 *       texels), so a leg can overlay the sampled footprint by eye;</li>
 *   <li>{@code FACET_LIGHTMAP_READBACK_VS_CAPTURE} - the written-vs-read
 *       correspondence: the guest's own filed upload for the same GL
 *       texture name (the texture capture store's read-only duplicate,
 *       snapshotted at trigger time) compared texel by texel against the
 *       device readback - equal count, the largest absolute channel
 *       difference, and the first differing texel with both values. A
 *       mirror whose device content equals the filed upload was written
 *       correctly; a divergence names the seat between the guest's
 *       upload and the sampled texels;</li>
 *   <li>the sampling side's half lives in {@link LightChainDump}:
 *       {@code FACET_LIGHTCHAIN_UV} prints, per in_light draw, the texel
 *       footprint the vertex values name under the direct (u, v) mapping
 *       against the extent this class's registry records for the
 *       program's bound unit - the mask a leg ANDs against the grid
 *       above.</li>
 * </ul>
 *
 * <p>Seats: the sink's two sampler seats the second discrimination leg
 * proved the target family passes - {@code submitDraw}'s resolved
 * sampler seat and the executor's {@code setProgramSamplerTextures} push
 * seat. Both resolve the target unit's mirror and hand it to the probe
 * behind {@code if (LightmapReadback.ENABLED)} guards; the sink filter
 * is the <b>sink program handle</b> (the push seat's program argument is
 * one already; the submitDraw seat passes {@code state.programHandle()}),
 * the numbering the predecessor leg's disclosure established for sink
 * seats. A read triggers only when the (program, unit, GL name, image,
 * generation, level-0 write count) key changes, so a steady lightmap is
 * read once per content change, and a process-wide read bound
 * ({@code -Dfacet.debug.lightmapReadbackLimit}, default
 * {@value #DEFAULT_MAX_READS}) caps the total, the first refusal past it
 * printing one {@code FACET_LIGHTMAP_READBACK_CAP} line. A mirror whose
 * tracked level-0 layout is not shader-read-only, whose format is not a
 * four-byte form this census reads, or whose extent exceeds the texel
 * bound gets a {@code FACET_LIGHTMAP_READBACK_FORM} line naming the
 * form instead of a census - the form is the finding, never silence.
 * One honest limit: the readback is queue-ordered behind submissions
 * made before the trigger, and pending patch batches inside the texture
 * are flushed first (the {@code facet$readLevel} discipline); it is not
 * ordered against the frame batch the triggering draw itself joins,
 * which is exactly the content that batch will sample.
 *
 * <p>Switches: {@code -Dfacet.debug.lightmapReadback=true} (default
 * off). While off, each seat pays one read of the static-final
 * {@link #ENABLED} - nothing is resolved, recorded or copied inside the
 * guards. That shape is pinned by {@code LightmapReadbackWiringTest}.
 * The UV footprint line additionally needs the light-chain dump armed
 * (its assembler seat builds the line); a readback leg arms both.
 */
public final class LightmapReadback {

    /** The gate: one static-final boolean read at each seat while off. */
    public static final boolean ENABLED = DebugProps.bool("facet.debug.lightmapReadback");

    /** The sink program handle the readback narrows to; -1 (unset) reads every program's unit. */
    static final long TARGET_PROGRAM = Long.getLong("facet.debug.lightmapReadbackProgram", -1L);

    /** The sampler unit the readback watches; unit 1 is the lightmap seat in the target family. */
    public static final int TARGET_UNIT = Integer.getInteger("facet.debug.lightmapReadbackUnit", 1);

    /** The read bound every run before the limit property existed was capped by. */
    static final int DEFAULT_MAX_READS = 32;

    static final int MAX_READS = Math.max(1,
            Integer.getInteger("facet.debug.lightmapReadbackLimit", DEFAULT_MAX_READS));

    /** The largest mirror (in texels) one read stages; larger mirrors get the form line. */
    static final int MAX_TEXELS = 4096;

    /** The largest mirror (in texels) whose full grid prints beside the census. */
    static final int GRID_MAX_TEXELS = 256;

    private LightmapReadback() {
    }

    /** Whether the sink-handle filter accepts this program (unset accepts all). */
    static boolean accepts(long sinkProgram) {
        return TARGET_PROGRAM < 0L || TARGET_PROGRAM == sinkProgram;
    }

    // -- the bound-extent registry (the UV footprint's other half) ------------

    private static final Map<Long, int[]> BOUND_EXTENTS = new HashMap<>();

    private static long extentKey(long sinkProgram, int unit) {
        return (sinkProgram << 6) | (unit & 63L);
    }

    /**
     * Records the extent of the mirror currently bound at one unit of one
     * program, from the sink's sampler seats. Called only while armed;
     * the map write happens only when the extent actually changes.
     */
    public static void noteBoundUnitExtent(long sinkProgram, int unit, int width, int height) {
        long key = extentKey(sinkProgram, unit);
        int[] current = BOUND_EXTENTS.get(key);
        if (current == null || current[0] != width || current[1] != height) {
            BOUND_EXTENTS.put(key, new int[]{width, height});
        }
    }

    /** The recorded extent {width, height} for a program's unit, or null when no seat named one. */
    public static int[] boundUnitExtent(long sinkProgram, int unit) {
        int[] extent = BOUND_EXTENTS.get(extentKey(sinkProgram, unit));
        return extent == null ? null : extent.clone();
    }

    // -- the texel census (pure; the probe and the tests share it) -----------

    /**
     * A census over RGBA8 texels: how many texels are black (stored R, G
     * and B all zero, alpha ignored - a lightmap's alpha carries no light),
     * the per-channel min/max/sum over the four stored channels, and an
     * FNV-1a hash of the texel bytes.
     */
    public record TexelCensus(int texels, int black, int[] min, int[] max, long[] sum, long fnv) {
    }

    /** Censuses {@code texels} RGBA8 texels from {@code bytes} (absolute reads; the buffer is not moved). */
    public static TexelCensus censusTexels(ByteBuffer bytes, int texels) {
        int[] min = {255, 255, 255, 255};
        int[] max = {0, 0, 0, 0};
        long[] sum = new long[4];
        int black = 0;
        for (int t = 0; t < texels; t++) {
            int at = t * 4;
            int r = bytes.get(at) & 0xFF;
            int g = bytes.get(at + 1) & 0xFF;
            int b = bytes.get(at + 2) & 0xFF;
            int a = bytes.get(at + 3) & 0xFF;
            if ((r | g | b) == 0) {
                black++;
            }
            int[] channels = {r, g, b, a};
            for (int c = 0; c < 4; c++) {
                min[c] = Math.min(min[c], channels[c]);
                max[c] = Math.max(max[c], channels[c]);
                sum[c] += channels[c];
            }
        }
        ByteBuffer view = bytes.duplicate();
        view.position(0);
        view.limit(texels * 4);
        long fnv = AtlasRectHashCensus.fnv1a(view, view.remaining());
        return new TexelCensus(texels, black, min, max, sum, fnv);
    }

    /**
     * The texel-wise comparison of a device readback against the guest's
     * filed upload: how many texels were compared, how many are exactly
     * equal on all four channels, the largest absolute channel difference,
     * and the first differing texel index with both texels' channels
     * (null arrays when every compared texel is equal).
     */
    public record CaptureDiff(int compared, int equal, int maxAbsDiff, int firstDiffTexel,
                              int[] deviceTexel, int[] captureTexel) {
    }

    /** Compares {@code texels} RGBA8 texels of two buffers texel by texel (absolute reads). */
    public static CaptureDiff diffCapture(ByteBuffer device, ByteBuffer capture, int texels) {
        int equal = 0;
        int maxAbsDiff = 0;
        int firstDiff = -1;
        int[] deviceTexel = null;
        int[] captureTexel = null;
        for (int t = 0; t < texels; t++) {
            int at = t * 4;
            int[] d = new int[4];
            int[] c = new int[4];
            boolean same = true;
            for (int ch = 0; ch < 4; ch++) {
                d[ch] = device.get(at + ch) & 0xFF;
                c[ch] = capture.get(at + ch) & 0xFF;
                int diff = Math.abs(d[ch] - c[ch]);
                if (diff != 0) {
                    same = false;
                    maxAbsDiff = Math.max(maxAbsDiff, diff);
                }
            }
            if (same) {
                equal++;
            } else if (firstDiff < 0) {
                firstDiff = t;
                deviceTexel = d;
                captureTexel = c;
            }
        }
        return new CaptureDiff(texels, equal, maxAbsDiff, firstDiff, deviceTexel, captureTexel);
    }

    // -- line builders --------------------------------------------------------

    static String censusLine(long sinkProgram, int unit, long glId, long image, long generation,
                             long writes, int width, int height, int format, TexelCensus census,
                             int dropped) {
        StringBuilder text = new StringBuilder(320);
        text.append("[Facet] FACET_LIGHTMAP_READBACK prog=").append(sinkProgram)
                .append(" unit=").append(unit)
                .append(" gl=").append(glId)
                .append(" image=0x").append(Long.toHexString(image))
                .append(" gen=").append(generation)
                .append(" writes=").append(writes)
                .append(" size=").append(width).append('x').append(height)
                .append(" fmt=").append(LightChainDump.formatName(format)).append('(').append(format).append(')')
                .append(" texels=").append(census.texels())
                .append(" black=").append(census.black())
                .append(" blackFrac=").append(census.texels() == 0 ? "0"
                        : Double.toString((double) census.black() / census.texels()));
        text.append(" min=(").append(channels(census.min())).append(')')
                .append(" max=(").append(channels(census.max())).append(')')
                .append(" mean=(");
        for (int c = 0; c < 4; c++) {
            if (c > 0) {
                text.append(',');
            }
            text.append(census.texels() == 0 ? "0"
                    : Double.toString((double) census.sum()[c] / census.texels()));
        }
        text.append(')')
                .append(" fnv=0x").append(Long.toHexString(census.fnv()))
                .append(" dropped=").append(dropped);
        return text.toString();
    }

    /** One grid row: the stored R,G pair of every texel in row {@code y}, as two hex digits each. */
    static String gridLine(long sinkProgram, long glId, ByteBuffer bytes, int width, int y) {
        StringBuilder text = new StringBuilder(96 + width * 4);
        text.append("[Facet] FACET_LIGHTMAP_READBACK_GRID prog=").append(sinkProgram)
                .append(" gl=").append(glId)
                .append(" row=").append(y)
                .append(" rg=");
        for (int x = 0; x < width; x++) {
            int at = (y * width + x) * 4;
            appendHex2(text, bytes.get(at) & 0xFF);
            appendHex2(text, bytes.get(at + 1) & 0xFF);
        }
        return text.toString();
    }

    static String diffLine(long sinkProgram, long glId, CaptureDiff diff) {
        StringBuilder text = new StringBuilder(256);
        text.append("[Facet] FACET_LIGHTMAP_READBACK_VS_CAPTURE prog=").append(sinkProgram)
                .append(" gl=").append(glId)
                .append(" capture=present compared=").append(diff.compared())
                .append(" eq=").append(diff.equal())
                .append(" maxAbsDiff=").append(diff.maxAbsDiff());
        if (diff.firstDiffTexel() >= 0) {
            text.append(" firstDiffTexel=").append(diff.firstDiffTexel())
                    .append(" dev=(").append(channels(diff.deviceTexel())).append(')')
                    .append(" cap=(").append(channels(diff.captureTexel())).append(')');
        }
        return text.toString();
    }

    static String formLine(long sinkProgram, int unit, long glId, String form, String detail) {
        return "[Facet] FACET_LIGHTMAP_READBACK_FORM prog=" + sinkProgram
                + " unit=" + unit
                + " gl=" + glId
                + " form=" + form
                + (detail == null ? "" : " detail=" + detail);
    }

    private static String channels(int[] values) {
        StringBuilder text = new StringBuilder(16);
        for (int c = 0; c < values.length; c++) {
            if (c > 0) {
                text.append(',');
            }
            text.append(values[c]);
        }
        return text.toString();
    }

    private static void appendHex2(StringBuilder text, int value) {
        text.append(Character.forDigit((value >> 4) & 0xF, 16));
        text.append(Character.forDigit(value & 0xF, 16));
    }

    /** Whether the census reads this VkFormat's texels as four stored bytes per texel. */
    static boolean supportedFormat(int format) {
        return format == VK10.VK_FORMAT_R8G8B8A8_UNORM
                || format == VK10.VK_FORMAT_R8G8B8A8_SRGB
                || format == VK10.VK_FORMAT_B8G8R8A8_UNORM
                || format == VK10.VK_FORMAT_B8G8R8A8_SRGB;
    }

    /**
     * The readback probe: one instance owned by the sink, created lazily
     * at the first armed seat and destroyed at the sink's DirectGl
     * teardown. Holds a ring of staging slots inside one host-visible
     * slab buffer; a slot is in flight from the deferred submission of
     * its copy until the retired-cleanup harvest reads it, so the ring
     * absorbs the frames between the copy's submission and its proven
     * completion without ever blocking a seat.
     */
    public static final class Probe {

        private static final int SLOTS = 4;
        private static final long SLOT_BYTES = (long) MAX_TEXELS * 4L;

        private final VulkanContext context;
        private final Slot[] slots = new Slot[SLOTS];
        private final Map<Long, String> lastKeys = new HashMap<>();
        private long buffer;
        private SlabAllocator.SlabAllocation allocation;
        private long mappedAddress;
        private int readsIssued;
        private int dropped;
        private boolean capMarked;
        private boolean destroyed;

        private static final class Slot {
            final int index;
            boolean inFlight;
            long sinkProgram;
            int unit;
            long glId;
            int width;
            int height;
            byte[] capture;
            int captureWidth;
            int captureHeight;

            Slot(int index) {
                this.index = index;
            }
        }

        public Probe(VulkanContext context) {
            this.context = context;
            for (int i = 0; i < SLOTS; i++) {
                this.slots[i] = new Slot(i);
            }
        }

        /**
         * Considers one bound mirror at one program's target unit: when
         * the mirror's content key changed and the read budget and a
         * staging slot allow, records the asynchronous readback. Never
         * throws into the frame path - a failure becomes the form line.
         */
        public void consider(long sinkProgram, int unit, long glId, VulkanGlTexture texture) {
            if (this.destroyed || texture == null || unit != TARGET_UNIT || !accepts(sinkProgram)) {
                return;
            }
            long image = texture.image();
            int width = texture.width();
            int height = texture.height();
            if (image == VK10.VK_NULL_HANDLE || width <= 0 || height <= 0) {
                return;
            }
            long generation = texture.facet$generation();
            long writes = texture.facet$levelWrites(0);
            String key = glId + "/" + image + "/" + generation + "/" + writes
                    + "/" + width + "x" + height + "/" + texture.format();
            long keySlot = extentKey(sinkProgram, unit);
            if (key.equals(this.lastKeys.get(keySlot))) {
                return;
            }
            long texels = (long) width * (long) height;
            if (texels > MAX_TEXELS) {
                this.lastKeys.put(keySlot, key);
                emit(formLine(sinkProgram, unit, glId, "toolarge",
                        "size=" + width + "x" + height + " maxTexels=" + MAX_TEXELS));
                return;
            }
            int format = texture.format();
            if (!supportedFormat(format)) {
                this.lastKeys.put(keySlot, key);
                emit(formLine(sinkProgram, unit, glId, "format",
                        "fmt=" + LightChainDump.formatName(format) + "(" + format + ")"));
                return;
            }
            int layout = texture.facet$levelLayout(0);
            if (layout != VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
                this.lastKeys.put(keySlot, key);
                emit(formLine(sinkProgram, unit, glId, "layout",
                        "layout=" + VulkanGlTexture.facet$layoutName(layout)));
                return;
            }
            if (this.readsIssued >= MAX_READS) {
                if (!this.capMarked) {
                    this.capMarked = true;
                    emit("[Facet] FACET_LIGHTMAP_READBACK_CAP limit=" + MAX_READS);
                }
                return;
            }
            Slot slot = null;
            for (Slot candidate : this.slots) {
                if (!candidate.inFlight) {
                    slot = candidate;
                    break;
                }
            }
            if (slot == null) {
                this.dropped++;
                return;
            }
            try {
                // The readback observes the newest writes: a patch batch
                // still held inside the texture is submitted first, the
                // facet$readLevel discipline; the copy itself queues
                // behind every submission made so far.
                texture.facet$flushDeferredPatches();
                int[] captureExtent = new int[2];
                ByteBuffer captured = VulkanTextureRegistry.captureStore()
                        .textureUploadRgba8((int) glId, 0, captureExtent);
                byte[] captureBytes = null;
                if (captured != null) {
                    ByteBuffer view = captured.duplicate();
                    captureBytes = new byte[view.remaining()];
                    view.get(captureBytes);
                }
                if (!ensureStaging()) {
                    this.lastKeys.put(keySlot, key);
                    emit(formLine(sinkProgram, unit, glId, "nostaging", null));
                    return;
                }
                recordCopy(texture, image, width, height, slot.index * SLOT_BYTES);
                slot.inFlight = true;
                slot.sinkProgram = sinkProgram;
                slot.unit = unit;
                slot.glId = glId;
                slot.width = width;
                slot.height = height;
                slot.capture = captureBytes;
                slot.captureWidth = captureExtent[0];
                slot.captureHeight = captureExtent[1];
                this.lastKeys.put(keySlot, key);
                this.readsIssued++;
                final Slot harvestSlot = slot;
                final long harvestImage = image;
                final long harvestGeneration = generation;
                final long harvestWrites = writes;
                final int harvestFormat = format;
                this.context.facet$retireCleanup("lightmap readback harvest",
                        () -> harvest(harvestSlot, harvestImage, harvestGeneration, harvestWrites, harvestFormat));
            } catch (Throwable failure) {
                this.lastKeys.put(keySlot, key);
                emit(formLine(sinkProgram, unit, glId, "failed",
                        failure.getClass().getSimpleName()));
            }
        }

        /** Records the copy into the probe's own one-shot buffer and submits it deferred. */
        private void recordCopy(VulkanGlTexture texture, long image, int width, int height, long slotOffset) {
            VkCommandBuffer commandBuffer = this.context.beginCommands();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack)
                        .sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                        .oldLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                        .newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                        .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .image(image)
                        .srcAccessMask(VK_ACCESS_SHADER_READ_BIT)
                        .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
                barrier.subresourceRange()
                        .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                        .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
                VK10.vkCmdPipelineBarrier(commandBuffer,
                        VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                        0, null, null, barrier);
                BackendCallCounters.noteBarrier();
                VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack)
                        .bufferOffset(slotOffset)
                        .bufferRowLength(0)
                        .bufferImageHeight(0);
                region.imageSubresource()
                        .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                        .mipLevel(0).baseArrayLayer(0).layerCount(1);
                region.imageOffset().set(0, 0, 0);
                region.imageExtent().set(width, height, 1);
                VK10.vkCmdCopyImageToBuffer(commandBuffer, image,
                        VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, this.buffer, region);
                barrier.oldLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                        .newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                        .srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT)
                        .dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
                VK10.vkCmdPipelineBarrier(commandBuffer,
                        VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                        0, null, null, barrier);
                BackendCallCounters.noteBarrier();
            }
            this.context.facet$submitDeferred(commandBuffer, 0L);
            this.context.facet$flushBatchedSubmits();
        }

        /**
         * Reads one harvested slot: the retired-cleanup queue runs this
         * only after a submission sequence past the copy's own has
         * completed, and the deferred batch was queued ahead of that
         * sequence, so the staging bytes are the copy's result. The
         * slab is host-coherent by construction, so no invalidate is
         * owed. Never throws - the slot frees either way.
         */
        private void harvest(Slot slot, long image, long generation, long writes, int format) {
            try {
                if (!slot.inFlight || this.mappedAddress == 0L) {
                    return;
                }
                int texels = slot.width * slot.height;
                ByteBuffer bytes = MemoryUtil.memByteBuffer(
                        this.mappedAddress + slot.index * SLOT_BYTES, texels * 4);
                TexelCensus census = censusTexels(bytes, texels);
                emit(censusLine(slot.sinkProgram, slot.unit, slot.glId, image, generation, writes,
                        slot.width, slot.height, format, census, this.dropped));
                if (texels <= GRID_MAX_TEXELS) {
                    for (int y = 0; y < slot.height; y++) {
                        emit(gridLine(slot.sinkProgram, slot.glId, bytes, slot.width, y));
                    }
                }
                if (slot.capture == null) {
                    emit("[Facet] FACET_LIGHTMAP_READBACK_VS_CAPTURE prog=" + slot.sinkProgram
                            + " gl=" + slot.glId + " capture=absent");
                } else if (slot.captureWidth != slot.width || slot.captureHeight != slot.height) {
                    emit("[Facet] FACET_LIGHTMAP_READBACK_VS_CAPTURE prog=" + slot.sinkProgram
                            + " gl=" + slot.glId + " capture=extent-mismatch capSize="
                            + slot.captureWidth + "x" + slot.captureHeight);
                } else {
                    CaptureDiff diff = diffCapture(bytes, ByteBuffer.wrap(slot.capture), texels);
                    emit(diffLine(slot.sinkProgram, slot.glId, diff));
                }
            } catch (Throwable failure) {
                try {
                    emit(formLine(slot.sinkProgram, slot.unit, slot.glId, "harvest-failed",
                            failure.getClass().getSimpleName()));
                } catch (Throwable ignored) {
                    // A diagnostic must not break the frame it measures, even while failing.
                }
            } finally {
                slot.inFlight = false;
                slot.capture = null;
            }
        }

        /** Creates the staging buffer and its slab allocation on first use. */
        private boolean ensureStaging() {
            if (this.buffer != 0L) {
                return true;
            }
            VkDevice device = this.context.device();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkBufferCreateInfo createInfo = VkBufferCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO)
                        .size(SLOTS * SLOT_BYTES)
                        .usage(VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                        .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
                LongBuffer pBuffer = stack.mallocLong(1);
                check(VK10.vkCreateBuffer(device, createInfo, null, pBuffer),
                        "create lightmap readback staging buffer");
                long created = pBuffer.get(0);
                VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
                VK10.vkGetBufferMemoryRequirements(device, created, requirements);
                SlabAllocator allocator = this.context.facet$hostVisibleSlabs(requirements.memoryTypeBits());
                SlabAllocator.SlabAllocation createdAllocation =
                        allocator.allocate(requirements.size(), requirements.alignment());
                allocator.bindBuffer(created, createdAllocation);
                this.buffer = created;
                this.allocation = createdAllocation;
                this.mappedAddress = allocator.mappedAddress(createdAllocation);
                return true;
            } catch (Throwable failure) {
                return false;
            }
        }

        /** Destroys the staging buffer at the sink's teardown; the slab range returns deferred. */
        public void destroy() {
            this.destroyed = true;
            if (this.buffer == 0L) {
                return;
            }
            long handle = this.buffer;
            SlabAllocator.SlabAllocation held = this.allocation;
            this.buffer = 0L;
            this.allocation = null;
            this.mappedAddress = 0L;
            if (this.context.facet$recordingOpen()) {
                this.context.facet$retireSlabBuffer(handle, held, "lightmap.readback");
                return;
            }
            VK10.vkDestroyBuffer(this.context.device(), handle, null);
            if (held != null) {
                held.owner().release(held, this.context.facet$slabReleaseValue());
            }
        }

        private static void emit(String line) {
            System.out.println(line);
        }

        private static void check(int result, String operation) {
            if (result != VK_SUCCESS) {
                throw new IllegalStateException(operation + " failed with VkResult " + result);
            }
        }
    }
}
