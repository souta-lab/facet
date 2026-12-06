/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkBufferMemoryBarrier2;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkQueueFamilyProperties;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.core.FacetDebugFlags;
import org.soutalab.facet.core.shader.GlVertexLayout;
import org.soutalab.facet.core.shader.Lane2CaptureLedger;
import org.soutalab.facet.core.shader.PackVertexRepack;
import org.soutalab.facet.vulkan.SpirvShaders;
import org.soutalab.facet.vulkan.VulkanContext;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.lwjgl.vulkan.VK13.*;

/**
 * GPU compute vertex repacker for Lane 2 captured draws ({@code pack_vertex_repack.comp}).
 *
 * <p>Runs once per frame outside any render pass (at the head of {@link PackFrameExecutor#executeFrame}
 * right after the capture session is bound). All eligible Lane 2 draws (default: expanded vertex
 * count &gt;= {@value #DEFAULT_MIN_EXPANDED_VERTICES} and attribute count &lt;= {@value #MAX_ATTRIBUTES})
 * have their raw captured bytes copied once into a per-slot host-visible SSBO (with intra-frame
 * byte-exact deduplication so duplicate submissions such as vanilla fancy clouds' two passes
 * share one upload and one compute dispatch), then a single compute pipeline expands and converts
 * every vertex in parallel into a {@code DEVICE_LOCAL} output vertex buffer followed by a single
 * {@code COMPUTE_SHADER -> VERTEX_ATTRIBUTE_INPUT} barrier.
 *
 * <p>Bit-equivalence with {@link PackVertexRepack} is preserved across all 12 {@link GlVertexLayout}
 * formats, all 6 triangle-expandable draw modes, and all 10 Iris/GL semantics (including quad
 * {@code mc_midTexCoord} centroids, Gram-Schmidt {@code at_tangent} with fallback, and bit-exact
 * integer {@code mc_Entity}). Small draws or unsupported configurations fall back transparently
 * to CPU {@link PackVertexRepack#repackExpandedInto}.
 */
final class PackGpuVertexRepack implements AutoCloseable {

    static final int MAX_ATTRIBUTES = 12;
    static final int JOB_STRIDE_BYTES = 144;
    static final int DEFAULT_MIN_EXPANDED_VERTICES = 64;
    /** Opt-in growth and descriptor-update trace switch for tail spike correlation (q-0417 / q-0482). */
    public static final String GROWTH_LOG_PROPERTY = "facet.debug.packRepackGrowthLog";
    private static final int MAX_RECENT_GROWTH_EVENTS = 256;
    private static final long INITIAL_RAW_BYTES = 4L * 1024L * 1024L;
    private static final long INITIAL_OUT_BYTES = 16L * 1024L * 1024L;
    private static final int INITIAL_MAX_JOBS = 256;

    // Semantic ordinals matching pack_vertex_repack.comp
    static final int SEM_POSITION     = 0;
    static final int SEM_COLOR        = 1;
    static final int SEM_TEXCOORD     = 2;
    static final int SEM_LIGHTMAP     = 3;
    static final int SEM_NORMAL       = 4;
    static final int SEM_MID_TEXCOORD = 5;
    static final int SEM_ENTITY_ID    = 6;
    static final int SEM_ENTITY_INFO  = 7;
    static final int SEM_TANGENT      = 8;
    static final int SEM_UNKNOWN      = 9;

    static final int SCALAR_FLOAT = 0;
    static final int SCALAR_UINT  = 1;
    static final int SCALAR_SINT  = 2;

    record PreparedDraw(long buffer, long offset, int expandedVertexCount) {
    }

    /** Recorded slot buffer capacity growth event for tail-spike correlation. */
    record GrowthEvent(long frameId, long frameSerial, int slot, String kind,
                       long oldBytes, long newBytes, long needBytes, long allocNanos) {
    }

    private record DedupKey(int fastHash, int byteLength, int formatId, int drawMode,
                            int entityId, int attrHash,
                            List<PackVertexRepack.Attribute> attributes,
                            float[] constColor, float[] constTex, float[] constLightmap,
                            byte[] bytes) {
        @Override
        public int hashCode() {
            return fastHash;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof DedupKey other)) return false;
            return fastHash == other.fastHash
                    && byteLength == other.byteLength
                    && formatId == other.formatId
                    && drawMode == other.drawMode
                    && entityId == other.entityId
                    && attrHash == other.attrHash
                    && floatArrayEquals(constColor, other.constColor)
                    && floatArrayEquals(constTex, other.constTex)
                    && floatArrayEquals(constLightmap, other.constLightmap)
                    && attributes.equals(other.attributes)
                    && Arrays.equals(bytes, other.bytes);
        }
    }

    private record RetiredBuffer(PackGpuBuffer buffer, long retiredAtFrame) {
    }

    private static final class SlotResources {
        PackGpuBuffer rawBuffer;
        PackGpuBuffer jobBuffer;
        PackGpuBuffer outBuffer;
        long descriptorSet;
        boolean descriptorDirty = true;
    }

    private final VulkanContext context;
    private final int framesInFlight;
    private final int minExpandedVertices;
    private final boolean hostVisibleOutput;
    private final boolean growthLogEnabled;
    private final boolean available;

    private long setLayout;
    private long pipelineLayout;
    private long pipeline;
    private long descriptorPool;
    private SlotResources[] slots;
    private final List<RetiredBuffer> retired = new ArrayList<>();
    private long frameSerial;

    // Per-frame lookup: (inputId -> PreparedDraw) for main & shadow program names.
    // Most inputs use one program name; key by (inputId, programName) via nested map or compound key.
    private final Map<Long, PreparedDraw> preparedMain = new HashMap<>(64);
    private final Map<Long, PreparedDraw> preparedShadow = new HashMap<>(64);
    private final Map<DedupKey, PreparedDraw> frameDedup = new HashMap<>(64);
    private final int[] jobExpandedCounts = new int[4096];

    // Telemetry
    private long dispatchedJobs;
    private long deduplicatedDraws;
    private long dispatchedVertices;
    private long growthEvents;
    private long rawGrowths;
    private long jobGrowths;
    private long outGrowths;
    private long descriptorUpdates;
    private final List<GrowthEvent> recentGrowthEvents = new ArrayList<>();

    static boolean isEnabledByProperty() {
        String prop = System.getProperty("facet.pack.gpuVertexRepack", "true");
        return !"false".equalsIgnoreCase(prop);
    }

    static boolean isGrowthLogEnabledByProperty() {
        return DebugProps.bool(GROWTH_LOG_PROPERTY)
                || FacetDebugFlags.probeBool(GROWTH_LOG_PROPERTY);
    }

    PackGpuVertexRepack(VulkanContext context, int framesInFlight) {
        this(context, framesInFlight, DEFAULT_MIN_EXPANDED_VERTICES, false,
                isGrowthLogEnabledByProperty());
    }

    PackGpuVertexRepack(VulkanContext context, int framesInFlight,
                        int minExpandedVertices, boolean hostVisibleOutput) {
        this(context, framesInFlight, minExpandedVertices, hostVisibleOutput,
                isGrowthLogEnabledByProperty());
    }

    PackGpuVertexRepack(VulkanContext context, int framesInFlight,
                        int minExpandedVertices, boolean hostVisibleOutput,
                        boolean growthLogEnabled) {
        this.context = context;
        this.framesInFlight = Math.max(1, framesInFlight);
        this.minExpandedVertices = Math.max(1, minExpandedVertices);
        this.hostVisibleOutput = hostVisibleOutput;
        this.growthLogEnabled = growthLogEnabled;
        boolean ok = false;
        if (context != null && isEnabledByProperty() && supportsCompute(context)) {
            try {
                initPipelineAndDescriptors();
                ok = true;
            } catch (RuntimeException | LinkageError ignored) {
                destroyResources();
                ok = false;
            }
        }
        this.available = ok;
        if (this.growthLogEnabled) {
            System.out.println(formatGrowthLogArmedLine(this.available, this.framesInFlight));
        }
    }

    boolean isAvailable() {
        return available;
    }

    private static boolean supportsCompute(VulkanContext ctx) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer count = stack.ints(0);
            vkGetPhysicalDeviceQueueFamilyProperties(ctx.physicalDevice(), count, null);
            int n = count.get(0);
            if (n <= 0) return false;
            VkQueueFamilyProperties.Buffer families = VkQueueFamilyProperties.calloc(n, stack);
            vkGetPhysicalDeviceQueueFamilyProperties(ctx.physicalDevice(), count, families);
            int family = ctx.queueFamilyIndex();
            return family >= 0 && family < n
                    && (families.get(family).queueFlags() & VK_QUEUE_COMPUTE_BIT) != 0;
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private void initPipelineAndDescriptors() {
        VkDevice device = context.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer handle = stack.mallocLong(1);
            VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(3, stack);
            for (int i = 0; i < 3; i++) {
                bindings.get(i)
                        .binding(i)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .descriptorCount(1)
                        .stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            }
            VkDescriptorSetLayoutCreateInfo dslInfo = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType$Default()
                    .pBindings(bindings);
            check(vkCreateDescriptorSetLayout(device, dslInfo, null, handle),
                    "create pack vertex repack descriptor set layout");
            this.setLayout = handle.get(0);

            VkPushConstantRange.Buffer pushRange = VkPushConstantRange.calloc(1, stack);
            pushRange.get(0)
                    .stageFlags(VK_SHADER_STAGE_COMPUTE_BIT)
                    .offset(0)
                    .size(4);
            VkPipelineLayoutCreateInfo plInfo = VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType$Default()
                    .pSetLayouts(stack.longs(this.setLayout))
                    .pPushConstantRanges(pushRange);
            check(vkCreatePipelineLayout(device, plInfo, null, handle),
                    "create pack vertex repack pipeline layout");
            this.pipelineLayout = handle.get(0);

            ByteBuffer spirv = SpirvShaders.load("pack_vertex_repack.comp");
            long module = 0L;
            try {
                VkShaderModuleCreateInfo smInfo = VkShaderModuleCreateInfo.calloc(stack)
                        .sType$Default()
                        .pCode(spirv);
                check(vkCreateShaderModule(device, smInfo, null, handle),
                        "create pack vertex repack shader module");
                module = handle.get(0);

                VkComputePipelineCreateInfo.Buffer cpInfo = VkComputePipelineCreateInfo.calloc(1, stack);
                cpInfo.get(0).sType$Default().layout(this.pipelineLayout);
                cpInfo.get(0).stage().sType$Default()
                        .stage(VK_SHADER_STAGE_COMPUTE_BIT)
                        .module(module)
                        .pName(stack.UTF8("main"));
                check(vkCreateComputePipelines(device, VK_NULL_HANDLE, cpInfo, null, handle),
                        "create pack vertex repack compute pipeline");
                this.pipeline = handle.get(0);
            } finally {
                if (module != 0L) {
                    vkDestroyShaderModule(device, module, null);
                }
                MemoryUtil.memFree(spirv);
            }

            VkDescriptorPoolSize.Buffer poolSize = VkDescriptorPoolSize.calloc(1, stack);
            poolSize.get(0)
                    .type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(3 * framesInFlight);
            VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType$Default()
                    .maxSets(framesInFlight)
                    .pPoolSizes(poolSize);
            check(vkCreateDescriptorPool(device, poolInfo, null, handle),
                    "create pack vertex repack descriptor pool");
            this.descriptorPool = handle.get(0);

            this.slots = new SlotResources[framesInFlight];
            LongBuffer setLayouts = stack.mallocLong(framesInFlight);
            for (int i = 0; i < framesInFlight; i++) {
                setLayouts.put(i, this.setLayout);
            }
            LongBuffer sets = stack.mallocLong(framesInFlight);
            VkDescriptorSetAllocateInfo allocInfo = VkDescriptorSetAllocateInfo.calloc(stack)
                    .sType$Default()
                    .descriptorPool(this.descriptorPool)
                    .pSetLayouts(setLayouts);
            check(vkAllocateDescriptorSets(device, allocInfo, sets),
                    "allocate pack vertex repack descriptor sets");

            for (int i = 0; i < framesInFlight; i++) {
                SlotResources sr = new SlotResources();
                sr.descriptorSet = sets.get(i);
                sr.rawBuffer = new PackGpuBuffer(context.physicalDevice(), device,
                        INITIAL_RAW_BYTES, PackGpuBuffer.USAGE_STORAGE);
                sr.jobBuffer = new PackGpuBuffer(context.physicalDevice(), device,
                        (long) INITIAL_MAX_JOBS * JOB_STRIDE_BYTES, PackGpuBuffer.USAGE_STORAGE);
                sr.outBuffer = allocateOutBuffer(INITIAL_OUT_BYTES);
                sr.descriptorDirty = true;
                this.slots[i] = sr;
            }
        }
    }

    private PackGpuBuffer allocateOutBuffer(long sizeBytes) {
        int usage = PackGpuBuffer.USAGE_STORAGE | PackGpuBuffer.USAGE_VERTEX;
        if (hostVisibleOutput) {
            return new PackGpuBuffer(context.physicalDevice(), context.device(), sizeBytes, usage);
        }
        return PackGpuBuffer.deviceLocal(context.physicalDevice(), context.device(), sizeBytes, usage);
    }

    void beginFrame() {
        frameSerial++;
        preparedMain.clear();
        preparedShadow.clear();
        frameDedup.clear();
        retired.removeIf(r -> {
            if (frameSerial - r.retiredAtFrame() > framesInFlight) {
                r.buffer().close();
                return true;
            }
            return false;
        });
    }

    PreparedDraw lookup(long inputId, boolean shadow) {
        return shadow ? preparedShadow.get(inputId) : preparedMain.get(inputId);
    }

    /**
     * Scans the sealed capture session, stages eligible raw vertices, dispatches the compute
     * repacker for all unique jobs in one batch, and issues one COMPUTE -> VERTEX_INPUT barrier.
     */
    void prepareAndDispatch(VkCommandBuffer cmd, int slot,
                            Lane2CaptureSession session,
                            Function<String, List<PackVertexRepack.Attribute>> attributeLookup,
                            boolean includeShadow) {
        prepareAndDispatch(cmd, slot, frameSerial + 1L, session, attributeLookup, includeShadow);
    }

    /**
     * Scans the sealed capture session, stages eligible raw vertices, dispatches the compute
     * repacker for all unique jobs in one batch, and issues one COMPUTE -> VERTEX_INPUT barrier.
     */
    void prepareAndDispatch(VkCommandBuffer cmd, int slot, long frameId,
                            Lane2CaptureSession session,
                            Function<String, List<PackVertexRepack.Attribute>> attributeLookup,
                            boolean includeShadow) {
        beginFrame();
        if (!available || session == null) {
            return;
        }
        List<Lane2CaptureLedger.Input> inputs = session.ledger().inputs();
        if (inputs.isEmpty()) {
            return;
        }

        // Pass 1: collect eligible draws & compute exact byte requirements.
        long totalRawBytes = 0L;
        long totalOutBytes = 0L;
        int jobCount = 0;

        // Temporary per-frame plan lists (avoid allocating objects per draw where possible)
        int slotIndex = Math.floorMod(slot, framesInFlight);
        SlotResources sr = slots[slotIndex];

        // First measure total required buffer capacities so we can grow before writing.
        // We track unique jobs using frameDedup in a second pass after ensuring capacity.
        for (int i = 0; i < inputs.size(); i++) {
            Lane2CaptureLedger.Input input = inputs.get(i);
            Lane2CaptureSession.Payload payload = session.payload(input.id());
            if (payload == null || payload.vertices() == null) {
                continue;
            }
            int vCount = payload.vertexCount();
            if (vCount <= 0) {
                continue;
            }
            if (!input.shadowOnly() && input.programName() != null) {
                List<PackVertexRepack.Attribute> attrs = attributeLookup.apply(input.programName());
                if (isEligible(payload, attrs)) {
                    totalRawBytes += align4(payload.vertices().length);
                    totalOutBytes += align16(PackVertexRepack.expandedByteSize(
                            payload.drawMode(), vCount, attrs));
                    jobCount++;
                }
            }
            if (includeShadow && (input.castsShadow() || input.shadowOnly())
                    && input.shadowProgramName() != null) {
                List<PackVertexRepack.Attribute> attrs = attributeLookup.apply(input.shadowProgramName());
                if (isEligible(payload, attrs)) {
                    totalRawBytes += align4(payload.vertices().length);
                    totalOutBytes += align16(PackVertexRepack.expandedByteSize(
                            payload.drawMode(), vCount, attrs));
                    jobCount++;
                }
            }
        }
        if (jobCount == 0) {
            return;
        }

        ensureSlotCapacity(sr, slotIndex, frameId, totalRawBytes, jobCount, totalOutBytes);
        if (sr.descriptorDirty) {
            long t0 = growthLogEnabled ? System.nanoTime() : 0L;
            updateSlotDescriptors(sr);
            sr.descriptorDirty = false;
            descriptorUpdates++;
            if (growthLogEnabled) {
                long updateUs = (System.nanoTime() - t0) / 1_000L;
                System.out.println(formatDescriptorUpdateLine(
                        frameId, frameSerial, slotIndex, updateUs, descriptorUpdates));
            }
        }

        // Pass 2: deduplicate, copy raw bytes, write RepackJob structs.
        MemorySegment rawSeg = sr.rawBuffer.mapped();
        MemorySegment jobSeg = sr.jobBuffer.mapped();
        long outBufHandle = sr.outBuffer.bufferHandle();

        long rawCursor = 0L;
        long outCursor = 0L;
        int actualJobs = 0;

        for (int i = 0; i < inputs.size(); i++) {
            Lane2CaptureLedger.Input input = inputs.get(i);
            Lane2CaptureSession.Payload payload = session.payload(input.id());
            if (payload == null || payload.vertices() == null) {
                continue;
            }
            if (!input.shadowOnly() && input.programName() != null) {
                List<PackVertexRepack.Attribute> attrs = attributeLookup.apply(input.programName());
                if (isEligible(payload, attrs) && actualJobs < jobExpandedCounts.length) {
                    long[] cursors = enqueueOrDedup(input.id(), false, payload, attrs,
                            rawSeg, jobSeg, outBufHandle, rawCursor, outCursor, actualJobs);
                    rawCursor = cursors[0];
                    outCursor = cursors[1];
                    actualJobs = (int) cursors[2];
                }
            }
            if (includeShadow && (input.castsShadow() || input.shadowOnly())
                    && input.shadowProgramName() != null) {
                List<PackVertexRepack.Attribute> attrs = attributeLookup.apply(input.shadowProgramName());
                if (isEligible(payload, attrs) && actualJobs < jobExpandedCounts.length) {
                    long[] cursors = enqueueOrDedup(input.id(), true, payload, attrs,
                            rawSeg, jobSeg, outBufHandle, rawCursor, outCursor, actualJobs);
                    rawCursor = cursors[0];
                    outCursor = cursors[1];
                    actualJobs = (int) cursors[2];
                }
            }
        }

        if (actualJobs == 0) {
            return;
        }

        // Pass 3: record compute dispatches + single barrier2.
        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, this.pipeline);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, this.pipelineLayout,
                    0, stack.longs(sr.descriptorSet), null);
            IntBuffer pushBuf = stack.mallocInt(1);
            for (int j = 0; j < actualJobs; j++) {
                int expanded = jobExpandedCounts[j];
                pushBuf.put(0, j);
                vkCmdPushConstants(cmd, this.pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, pushBuf);
                int groups = (expanded + 63) >>> 6;
                vkCmdDispatch(cmd, groups, 1, 1);
                dispatchedVertices += expanded;
            }
            dispatchedJobs += actualJobs;

            VkBufferMemoryBarrier2.Buffer barrier = VkBufferMemoryBarrier2.calloc(1, stack);
            barrier.get(0)
                    .sType$Default()
                    .srcStageMask(VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT)
                    .srcAccessMask(VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT)
                    .dstStageMask(VK_PIPELINE_STAGE_2_VERTEX_ATTRIBUTE_INPUT_BIT)
                    .dstAccessMask(VK_ACCESS_2_VERTEX_ATTRIBUTE_READ_BIT)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .buffer(outBufHandle)
                    .offset(0L)
                    .size(outCursor);
            VkDependencyInfo dep = VkDependencyInfo.calloc(stack)
                    .sType$Default()
                    .pBufferMemoryBarriers(barrier);
            vkCmdPipelineBarrier2(cmd, dep);
            org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();
        }
    }

    private final long[] cursorScratch = new long[3];

    private long[] enqueueOrDedup(long inputId, boolean shadow,
                                  Lane2CaptureSession.Payload payload,
                                  List<PackVertexRepack.Attribute> attrs,
                                  MemorySegment rawSeg, MemorySegment jobSeg,
                                  long outBufHandle,
                                  long rawCursor, long outCursor, int actualJobs) {
        byte[] bytes = payload.vertices();
        PackVertexRepack.DrawConstants c = payload.constants();
        float[] cc = c != null ? c.color() : null;
        float[] ct = c != null ? c.texCoord() : null;
        float[] cl = c != null ? c.lightmap() : null;
        int attrHash = attrs.hashCode();
        int fastHash = computeFastHash(bytes, payload.formatId(), payload.drawMode(),
                payload.entityId(), cc, ct, cl, attrHash);
        DedupKey key = new DedupKey(fastHash, bytes.length, payload.formatId(),
                payload.drawMode(), payload.entityId(), attrHash, attrs, cc, ct, cl, bytes);
        PreparedDraw existing = frameDedup.get(key);
        if (existing != null) {
            if (shadow) {
                preparedShadow.put(inputId, existing);
            } else {
                preparedMain.put(inputId, existing);
            }
            deduplicatedDraws++;
            cursorScratch[0] = rawCursor;
            cursorScratch[1] = outCursor;
            cursorScratch[2] = actualJobs;
            return cursorScratch;
        }

        int vCount = payload.vertexCount();
        int expanded = PackVertexRepack.topologyVertexCount(payload.drawMode(), vCount);
        int outStrideBytes = PackVertexRepack.expandedStrideBytes(attrs);
        long outByteSize = (long) outStrideBytes * expanded;

        long srcOffset = rawCursor;
        MemorySegment.copy(MemorySegment.ofArray(bytes), 0L, rawSeg, srcOffset, bytes.length);
        rawCursor += align4(bytes.length);

        long dstOffset = outCursor;
        outCursor += align16(outByteSize);

        writeJob(jobSeg, (long) actualJobs * JOB_STRIDE_BYTES,
                (int) (srcOffset >>> 2), (int) (dstOffset >>> 2),
                vCount, expanded, payload.formatId(), payload.drawMode(),
                payload.entityId(), outStrideBytes >>> 2, attrs, c);

        jobExpandedCounts[actualJobs] = expanded;
        PreparedDraw prepared = new PreparedDraw(outBufHandle, dstOffset, expanded);
        frameDedup.put(key, prepared);
        if (shadow) {
            preparedShadow.put(inputId, prepared);
        } else {
            preparedMain.put(inputId, prepared);
        }

        cursorScratch[0] = rawCursor;
        cursorScratch[1] = outCursor;
        cursorScratch[2] = actualJobs + 1;
        return cursorScratch;
    }

    /**
     * Single-job dispatch helper for contract/equivalence tests (readback verification).
     */
    byte[] dispatchSingleForTest(VkCommandBuffer cmd, int slot,
                                 byte[] source, int formatId, int vertexCount,
                                 int drawMode, List<PackVertexRepack.Attribute> attrs,
                                 int entityId, PackVertexRepack.DrawConstants constants) {
        if (!available || !hostVisibleOutput) {
            throw new IllegalStateException("GPU vertex repack test mode unavailable");
        }
        int expanded = PackVertexRepack.topologyVertexCount(drawMode, vertexCount);
        int outStrideBytes = PackVertexRepack.expandedStrideBytes(attrs);
        long outByteSize = (long) outStrideBytes * expanded;
        if (expanded <= 0 || outStrideBytes <= 0) {
            return new byte[0];
        }
        int slotIndex = Math.floorMod(slot, framesInFlight);
        SlotResources sr = slots[slotIndex];
        ensureSlotCapacity(sr, slotIndex, frameSerial, align4(source.length), 1, align16(outByteSize));
        if (sr.descriptorDirty) {
            updateSlotDescriptors(sr);
            sr.descriptorDirty = false;
            descriptorUpdates++;
        }
        MemorySegment.copy(MemorySegment.ofArray(source), 0L, sr.rawBuffer.mapped(), 0L, source.length);
        writeJob(sr.jobBuffer.mapped(), 0L, 0, 0, vertexCount, expanded,
                formatId, drawMode, entityId, outStrideBytes >>> 2, attrs, constants);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, this.pipeline);
            vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, this.pipelineLayout,
                    0, stack.longs(sr.descriptorSet), null);
            vkCmdPushConstants(cmd, this.pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, stack.ints(0));
            vkCmdDispatch(cmd, (expanded + 63) >>> 6, 1, 1);

            VkBufferMemoryBarrier2.Buffer barrier = VkBufferMemoryBarrier2.calloc(1, stack);
            barrier.get(0)
                    .sType$Default()
                    .srcStageMask(VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT)
                    .srcAccessMask(VK_ACCESS_2_SHADER_STORAGE_WRITE_BIT)
                    .dstStageMask(VK_PIPELINE_STAGE_2_HOST_BIT)
                    .dstAccessMask(VK_ACCESS_2_HOST_READ_BIT)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .buffer(sr.outBuffer.bufferHandle())
                    .offset(0L)
                    .size(outByteSize);
            VkDependencyInfo dep = VkDependencyInfo.calloc(stack)
                    .sType$Default()
                    .pBufferMemoryBarriers(barrier);
            vkCmdPipelineBarrier2(cmd, dep);
            org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();
        }
        return new byte[(int) outByteSize];
    }

    void readBackSingleForTest(int slot, byte[] dst) {
        SlotResources sr = slots[Math.floorMod(slot, framesInFlight)];
        MemorySegment.copy(sr.outBuffer.mapped(), 0L, MemorySegment.ofArray(dst), 0L, dst.length);
    }

    boolean isEligible(Lane2CaptureSession.Payload payload,
                       List<PackVertexRepack.Attribute> attrs) {
        if (attrs == null || attrs.isEmpty() || attrs.size() > MAX_ATTRIBUTES) {
            return false;
        }
        GlVertexLayout.Layout layout = GlVertexLayout.layout(payload.formatId());
        if (layout == null || (layout.strideBytes() & 3) != 0) {
            return false;
        }
        int vCount = payload.vertexCount();
        if (vCount <= 0 || payload.vertices().length < (long) layout.strideBytes() * vCount) {
            return false;
        }
        int expanded = PackVertexRepack.topologyVertexCount(payload.drawMode(), vCount);
        if (expanded < minExpandedVertices) {
            return false;
        }
        return PackVertexRepack.expandedStrideBytes(attrs) > 0;
    }

    static void writeJob(MemorySegment jobSeg, long base,
                         int srcWordOffset, int dstWordOffset,
                         int vertexCount, int expandedCount,
                         int formatId, int drawMode, int entityId,
                         int outStrideWords,
                         List<PackVertexRepack.Attribute> attrs,
                         PackVertexRepack.DrawConstants constants) {
        jobSeg.set(ValueLayout.JAVA_INT, base + 0, srcWordOffset);
        jobSeg.set(ValueLayout.JAVA_INT, base + 4, dstWordOffset);
        jobSeg.set(ValueLayout.JAVA_INT, base + 8, vertexCount);
        jobSeg.set(ValueLayout.JAVA_INT, base + 12, expandedCount);
        jobSeg.set(ValueLayout.JAVA_INT, base + 16, formatId);
        jobSeg.set(ValueLayout.JAVA_INT, base + 20, drawMode);
        jobSeg.set(ValueLayout.JAVA_INT, base + 24, entityId);
        jobSeg.set(ValueLayout.JAVA_INT, base + 28, outStrideWords);
        jobSeg.set(ValueLayout.JAVA_INT, base + 32, attrs.size());
        jobSeg.set(ValueLayout.JAVA_INT, base + 36, 0);
        jobSeg.set(ValueLayout.JAVA_INT, base + 40, 0);
        jobSeg.set(ValueLayout.JAVA_INT, base + 44, 0);

        // constColor (offset 48)
        float[] cc = constants != null ? constants.color() : null;
        if (cc != null) {
            jobSeg.set(ValueLayout.JAVA_FLOAT, base + 48, cc.length > 0 ? cc[0] : 0.0f);
            jobSeg.set(ValueLayout.JAVA_FLOAT, base + 52, cc.length > 1 ? cc[1] : 0.0f);
            jobSeg.set(ValueLayout.JAVA_FLOAT, base + 56, cc.length > 2 ? cc[2] : 0.0f);
            jobSeg.set(ValueLayout.JAVA_FLOAT, base + 60, cc.length > 3 ? cc[3] : 1.0f);
        } else {
            jobSeg.set(ValueLayout.JAVA_FLOAT, base + 48, 1.0f);
            jobSeg.set(ValueLayout.JAVA_FLOAT, base + 52, 1.0f);
            jobSeg.set(ValueLayout.JAVA_FLOAT, base + 56, 1.0f);
            jobSeg.set(ValueLayout.JAVA_FLOAT, base + 60, 1.0f);
        }

        // constTexCoord (offset 64)
        float[] ct = constants != null ? constants.texCoord() : null;
        if (ct != null) {
            jobSeg.set(ValueLayout.JAVA_FLOAT, base + 64, ct.length > 0 ? ct[0] : 0.0f);
            jobSeg.set(ValueLayout.JAVA_FLOAT, base + 68, ct.length > 1 ? ct[1] : 0.0f);
        } else {
            jobSeg.set(ValueLayout.JAVA_FLOAT, base + 64, 0.0f);
            jobSeg.set(ValueLayout.JAVA_FLOAT, base + 68, 0.0f);
        }
        jobSeg.set(ValueLayout.JAVA_FLOAT, base + 72, 0.0f);
        jobSeg.set(ValueLayout.JAVA_FLOAT, base + 76, 1.0f);

        // constLightmap (offset 80)
        float[] cl = constants != null ? constants.lightmap() : null;
        if (cl != null) {
            jobSeg.set(ValueLayout.JAVA_FLOAT, base + 80, cl.length > 0 ? cl[0] : 0.0f);
            jobSeg.set(ValueLayout.JAVA_FLOAT, base + 84, cl.length > 1 ? cl[1] : 0.0f);
        } else {
            jobSeg.set(ValueLayout.JAVA_FLOAT, base + 80, 0.0f);
            jobSeg.set(ValueLayout.JAVA_FLOAT, base + 84, 0.0f);
        }
        jobSeg.set(ValueLayout.JAVA_FLOAT, base + 88, 0.0f);
        jobSeg.set(ValueLayout.JAVA_FLOAT, base + 92, 1.0f);

        // attrMeta[12] (offset 96)
        for (int i = 0; i < MAX_ATTRIBUTES; i++) {
            int meta = 0;
            if (i < attrs.size()) {
                PackVertexRepack.Attribute a = attrs.get(i);
                int sem = resolveSemanticOrdinal(a);
                int scalar = switch (a.scalar()) {
                    case FLOAT -> SCALAR_FLOAT;
                    case UINT -> SCALAR_UINT;
                    case SINT -> SCALAR_SINT;
                };
                int comps = Math.max(1, Math.min(a.components(), 4));
                meta = (sem << 8) | (scalar << 4) | comps;
            }
            jobSeg.set(ValueLayout.JAVA_INT, base + 96 + (long) i * 4, meta);
        }
    }

    static int resolveSemanticOrdinal(PackVertexRepack.Attribute attr) {
        String name = attr.name();
        if (name != null) {
            int byName = switch (name) {
                case "iris_Vertex", "gl_Vertex", "vaPosition" -> SEM_POSITION;
                case "iris_Color", "gl_Color", "vaColor" -> SEM_COLOR;
                case "iris_MultiTexCoord0", "gl_MultiTexCoord0", "vaUV0", "vaUV" -> SEM_TEXCOORD;
                case "iris_MultiTexCoord1", "gl_MultiTexCoord1", "vaUV1" -> SEM_LIGHTMAP;
                case "iris_Normal", "gl_Normal", "vaNormal" -> SEM_NORMAL;
                case "mc_midTexCoord" -> SEM_MID_TEXCOORD;
                case "mc_Entity" -> SEM_ENTITY_ID;
                case "iris_Entity", "iris_InstEntity" -> SEM_ENTITY_INFO;
                case "at_tangent", "iris_Tangent" -> SEM_TANGENT;
                default -> SEM_UNKNOWN;
            };
            if (byName != SEM_UNKNOWN) {
                return byName;
            }
        }
        return switch (attr.location()) {
            case 0 -> SEM_POSITION;
            case 1 -> SEM_COLOR;
            case 2 -> SEM_TEXCOORD;
            case 3 -> SEM_LIGHTMAP;
            case 4 -> SEM_NORMAL;
            case 5 -> SEM_MID_TEXCOORD;
            case 6 -> SEM_ENTITY_ID;
            case 10 -> SEM_ENTITY_INFO;
            case 13 -> SEM_TANGENT;
            default -> SEM_UNKNOWN;
        };
    }

    private void ensureSlotCapacity(SlotResources sr, int slotIndex, long frameId,
                                    long needRaw, int needJobs, long needOut) {
        VkPhysicalDevice phys = context.physicalDevice();
        VkDevice device = context.device();
        if (needRaw > sr.rawBuffer.sizeBytes()) {
            long oldSize = sr.rawBuffer.sizeBytes();
            long t0 = growthLogEnabled ? System.nanoTime() : 0L;
            retired.add(new RetiredBuffer(sr.rawBuffer, frameSerial));
            long nextSize = nextPow2(Math.max(needRaw, oldSize * 2L));
            sr.rawBuffer = new PackGpuBuffer(phys, device, nextSize, PackGpuBuffer.USAGE_STORAGE);
            sr.descriptorDirty = true;
            long allocNanos = growthLogEnabled ? (System.nanoTime() - t0) : 0L;
            recordGrowthEvent(frameId, slotIndex, "raw", oldSize, nextSize, needRaw, allocNanos);
        }
        long needJobBytes = (long) Math.max(1, needJobs) * JOB_STRIDE_BYTES;
        if (needJobBytes > sr.jobBuffer.sizeBytes()) {
            long oldSize = sr.jobBuffer.sizeBytes();
            long t0 = growthLogEnabled ? System.nanoTime() : 0L;
            retired.add(new RetiredBuffer(sr.jobBuffer, frameSerial));
            long nextSize = nextPow2(Math.max(needJobBytes, oldSize * 2L));
            sr.jobBuffer = new PackGpuBuffer(phys, device, nextSize, PackGpuBuffer.USAGE_STORAGE);
            sr.descriptorDirty = true;
            long allocNanos = growthLogEnabled ? (System.nanoTime() - t0) : 0L;
            recordGrowthEvent(frameId, slotIndex, "job", oldSize, nextSize, needJobBytes, allocNanos);
        }
        if (needOut > sr.outBuffer.sizeBytes()) {
            long oldSize = sr.outBuffer.sizeBytes();
            long t0 = growthLogEnabled ? System.nanoTime() : 0L;
            retired.add(new RetiredBuffer(sr.outBuffer, frameSerial));
            long nextSize = nextPow2(Math.max(needOut, oldSize * 2L));
            sr.outBuffer = allocateOutBuffer(nextSize);
            sr.descriptorDirty = true;
            long allocNanos = growthLogEnabled ? (System.nanoTime() - t0) : 0L;
            recordGrowthEvent(frameId, slotIndex, "out", oldSize, nextSize, needOut, allocNanos);
        }
    }

    void recordGrowthEvent(long frameId, int slotIndex, String kind,
                           long oldBytes, long newBytes, long needBytes, long allocNanos) {
        growthEvents++;
        switch (kind) {
            case "raw" -> rawGrowths++;
            case "job" -> jobGrowths++;
            case "out" -> outGrowths++;
            default -> {
            }
        }
        GrowthEvent event = new GrowthEvent(
                frameId, frameSerial, slotIndex, kind, oldBytes, newBytes, needBytes, allocNanos);
        if (recentGrowthEvents.size() >= MAX_RECENT_GROWTH_EVENTS) {
            recentGrowthEvents.remove(0);
        }
        recentGrowthEvents.add(event);
        if (growthLogEnabled) {
            System.out.println(formatGrowthEventLine(event, growthEvents));
        }
    }

    static String formatGrowthLogArmedLine(boolean available, int framesInFlight) {
        return "[Facet] FACET_PACK_REPACK_GROWTH_ARMED available=" + available
                + " framesInFlight=" + framesInFlight
                + " initialRawBytes=" + INITIAL_RAW_BYTES
                + " initialJobBytes=" + ((long) INITIAL_MAX_JOBS * JOB_STRIDE_BYTES)
                + " initialOutBytes=" + INITIAL_OUT_BYTES;
    }

    static String formatGrowthEventLine(GrowthEvent event, long totalGrowths) {
        return "[Facet] FACET_PACK_REPACK_GROWTH frame=" + event.frameId()
                + " serial=" + event.frameSerial()
                + " slot=" + event.slot()
                + " kind=" + event.kind()
                + " oldBytes=" + event.oldBytes()
                + " newBytes=" + event.newBytes()
                + " needBytes=" + event.needBytes()
                + " allocUs=" + (event.allocNanos() / 1_000L)
                + " totalGrowths=" + totalGrowths;
    }

    static String formatDescriptorUpdateLine(long frameId, long frameSerial, int slotIndex,
                                             long updateUs, long totalUpdates) {
        return "[Facet] FACET_PACK_REPACK_DESC_UPDATE frame=" + frameId
                + " serial=" + frameSerial
                + " slot=" + slotIndex
                + " updateUs=" + updateUs
                + " totalUpdates=" + totalUpdates;
    }

    private void updateSlotDescriptors(SlotResources sr) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorBufferInfo.Buffer bufInfos = VkDescriptorBufferInfo.calloc(3, stack);
            bufInfos.get(0).buffer(sr.rawBuffer.bufferHandle()).offset(0L).range(VK_WHOLE_SIZE);
            bufInfos.get(1).buffer(sr.jobBuffer.bufferHandle()).offset(0L).range(VK_WHOLE_SIZE);
            bufInfos.get(2).buffer(sr.outBuffer.bufferHandle()).offset(0L).range(VK_WHOLE_SIZE);

            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(3, stack);
            for (int i = 0; i < 3; i++) {
                writes.get(i)
                        .sType$Default()
                        .dstSet(sr.descriptorSet)
                        .dstBinding(i)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .descriptorCount(1)
                        .pBufferInfo(bufInfos.slice(i, 1));
            }
            vkUpdateDescriptorSets(context.device(), writes, null);
        }
    }

    long dispatchedJobs() {
        return dispatchedJobs;
    }

    long deduplicatedDraws() {
        return deduplicatedDraws;
    }

    long dispatchedVertices() {
        return dispatchedVertices;
    }

    long growthEvents() {
        return growthEvents;
    }

    long rawGrowths() {
        return rawGrowths;
    }

    long jobGrowths() {
        return jobGrowths;
    }

    long outGrowths() {
        return outGrowths;
    }

    long descriptorUpdates() {
        return descriptorUpdates;
    }

    boolean isGrowthLogEnabled() {
        return growthLogEnabled;
    }

    List<GrowthEvent> recentGrowthEvents() {
        return List.copyOf(recentGrowthEvents);
    }

    @Override
    public void close() {
        destroyResources();
    }

    private void destroyResources() {
        if (slots != null) {
            for (SlotResources sr : slots) {
                if (sr != null) {
                    if (sr.rawBuffer != null) sr.rawBuffer.close();
                    if (sr.jobBuffer != null) sr.jobBuffer.close();
                    if (sr.outBuffer != null) sr.outBuffer.close();
                }
            }
            slots = null;
        }
        for (RetiredBuffer r : retired) {
            r.buffer().close();
        }
        retired.clear();
        if (context != null && context.device() != null) {
            VkDevice device = context.device();
            if (pipeline != 0L) {
                vkDestroyPipeline(device, pipeline, null);
                pipeline = 0L;
            }
            if (pipelineLayout != 0L) {
                vkDestroyPipelineLayout(device, pipelineLayout, null);
                pipelineLayout = 0L;
            }
            if (descriptorPool != 0L) {
                vkDestroyDescriptorPool(device, descriptorPool, null);
                descriptorPool = 0L;
            }
            if (setLayout != 0L) {
                vkDestroyDescriptorSetLayout(device, setLayout, null);
                setLayout = 0L;
            }
        }
    }

    private static long align4(long v) {
        return (v + 3L) & ~3L;
    }

    private static long align16(long v) {
        return (v + 15L) & ~15L;
    }

    private static long nextPow2(long v) {
        long p = 1L;
        while (p < v && p > 0L) {
            p <<= 1;
        }
        return p > 0L ? p : v;
    }

    private static void check(int result, String what) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(what + " failed: " + result);
        }
    }

    private static int computeFastHash(byte[] bytes, int formatId, int drawMode, int entityId,
                                       float[] constColor, float[] constTex, float[] constLightmap,
                                       int attrHash) {
        long h = 0x9E3779B97F4A7C15L;
        h = mix(h ^ bytes.length);
        h = mix(h ^ ((long) formatId << 32) ^ (drawMode & 0xFFFFFFFFL));
        h = mix(h ^ ((long) entityId << 32) ^ (attrHash & 0xFFFFFFFFL));
        h = mixFloats(h, constColor);
        h = mixFloats(h, constTex);
        h = mixFloats(h, constLightmap);
        int len = bytes.length;
        if (len > 0) {
            h = hashSlice(h, bytes, 0, Math.min(len, 64));
            if (len > 96) {
                h = hashSlice(h, bytes, (len >>> 1) - 16, 32);
                h = hashSlice(h, bytes, len - 32, 32);
            } else if (len > 64) {
                h = hashSlice(h, bytes, 64, len - 64);
            }
        }
        return (int) (h ^ (h >>> 32));
    }

    private static long hashSlice(long h, byte[] b, int off, int count) {
        int end = off + count;
        int i = off;
        while (i + 8 <= end) {
            long word = ((long) b[i] & 0xFFL)
                    | (((long) b[i + 1] & 0xFFL) << 8)
                    | (((long) b[i + 2] & 0xFFL) << 16)
                    | (((long) b[i + 3] & 0xFFL) << 24)
                    | (((long) b[i + 4] & 0xFFL) << 32)
                    | (((long) b[i + 5] & 0xFFL) << 40)
                    | (((long) b[i + 6] & 0xFFL) << 48)
                    | (((long) b[i + 7] & 0xFFL) << 56);
            h = mix(h ^ word);
            i += 8;
        }
        while (i < end) {
            h = mix(h ^ ((long) b[i] & 0xFFL));
            i++;
        }
        return h;
    }

    private static long mixFloats(long h, float[] arr) {
        if (arr == null) return mix(h ^ 0x55AA55AAL);
        h = mix(h ^ arr.length);
        for (float f : arr) {
            h = mix(h ^ (Float.floatToRawIntBits(f) & 0xFFFFFFFFL));
        }
        return h;
    }

    private static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static boolean floatArrayEquals(float[] a, float[] b) {
        if (a == b) return true;
        if (a == null || b == null || a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) {
            if (Float.floatToRawIntBits(a[i]) != Float.floatToRawIntBits(b[i])) return false;
        }
        return true;
    }
}
